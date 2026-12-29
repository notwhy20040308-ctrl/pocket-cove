import { versionedRead } from "../shared/versioned-read.mjs";
import { questionAnswerLookup } from "./question-answer.mjs";
import { queuedStartState } from "../../contracts/session-commands.mjs";
import { emptyTaskSnapshot } from "../../contracts/scheduled-tasks.mjs";
import { inboundAntigravityActivity, subagentCall } from "../history/subagent-call.mjs";
import { assignmentMessage, processMessage, stepCaption, subagentAssignments } from "./subagent-dispatch.mjs";
import { constants } from "node:fs";
import { access, stat } from "node:fs/promises";
import { dirname, join } from "node:path";
import { HttpError, createInFlightCoalescer, iso, message, summarize } from "../../shared/common.mjs";
import { timed } from "../../runtime/request-timing.mjs";
import { firstPrompt, logChanges, logPage, logRecentRecords, statLog, validateLogCursor } from "../history/log-feed.mjs";
import { createRawLineMatcher, scanJsonlBackwards } from "../history/log-search.mjs";
import { matchMessageForSearch } from "../../application/session-search.mjs";
import { antigravityActivityDetail, antigravityActivityDiff } from "../history/activity-detail.mjs";
import { mediaRecords } from "../history/media-record.mjs";
import { toolActivity } from "../history/tool-activity.mjs";
import { toolDisplay } from "../history/tool-display.mjs";
import { antigravityScheduleHistoryLog, antigravitySessionGoalHistoryLog, antigravityToolResult, antigravityTrace, foldTurn, progressLog } from "../history/run-trace.mjs";
import { readTurnTools } from "../history/tool-trace.mjs";
import { boundedStatusProgress } from "../history/status-progress.mjs";
import { cleared, missing, nativeId, registeredBridge, staleRunning, toolName } from "../shared/desktop.mjs";
import { antigravityAgentApi, antigravityUserBody, pocketAntigravityInput } from "./native.mjs";
import { antigravityPermissions } from "./permissions.mjs";
import { antigravitySessionCommands } from "./session-commands.mjs";
import { historyWatermarks } from "./history-watermarks.mjs";
import { directoryInventory } from "./directory-inventory.mjs";
import { antigravityTitles } from "./titles.mjs";
import { plannerMeta } from "./planner-phase.mjs";
import { hasCompletedCompact, nativeHistory as readNativeHistory, isNativeCursor, restoreCachedPhases } from "./native-history.mjs";
import { attachMessageTurn, exportedHistoryTurns } from "./history-turns.mjs";
import { antigravityReplyRepairs } from "./reply-repairs.mjs";
import { createAntigravityReadIndex } from "./read-index-source.mjs";
import { mergeCompaction, isCompactionWithinWindow } from "../../contracts/compaction-progress.mjs";
import { readAgyCompactionTail, readAgyBackgroundTasks } from "./sqlite-fallback.mjs";
import { activeScheduleTimers, mergeScheduleCandidates, unmatchedScheduleTasks } from "./wait-timers.mjs";
import { antigravityTrajectorySource, snapshotStamp } from "./trajectory-source.mjs";
import { checkHistoryCapacity, compactRecordAt, eventOffset, fullTranscriptReader, fullTranscriptStamp, needsFullContent, needsFullMedia, needsFullToolCalls, repairFingerprint, transcriptCursor, withPendingSteps } from "./full-transcript.mjs";
import { antigravityUserImages } from "./input-media.mjs";
import { activityOwner, running } from "../../application/run-progress.mjs";
import { matchesSessionFamily } from "../../contracts/session-family.mjs";

import { incompleteMediaSource, nativeUserImageSlots } from "../../contracts/rich-media-source.mjs";
import { incompleteTurnInput } from "../../contracts/turn-actions.mjs";

const statusBudget = 128 * 1024;
const listingWindowMs = 800;

export function collapseRolledBackMessages(messages, offsets) {
  if (!Array.isArray(messages) || messages.length <= 1) return { messages, offsets };
  const out = [];
  const outOffsets = Array.isArray(offsets) ? [] : undefined;
  const seenNonNumeric = new Map();
  const stepNum = id => {
    const m = /^ag-(\d+)$/.exec(id ?? "");
    return m ? Number(m[1]) : null;
  };
  for (let i = 0; i < messages.length; i++) {
    const msg = messages[i];
    const step = stepNum(msg?.id);
    if (step !== null) {
      // Append-only transcript.jsonl retains pre-rollback turns; when step_index repeats or
      // moves backwards, drop superseded dead-branch messages with step >= current step.
      for (let j = out.length - 1; j >= 0; j--) {
        const prevStep = stepNum(out[j]?.id);
        if (prevStep !== null && prevStep >= step) {
          out.splice(j, 1);
          outOffsets?.splice(j, 1);
        }
      }
      out.push(msg);
      if (outOffsets) outOffsets.push(offsets[i]);
    } else {
      const id = msg?.id;
      if (id && seenNonNumeric.has(id)) {
        const idx = out.findIndex(item => item?.id === id);
        if (idx >= 0) {
          out.splice(idx, 1);
          outOffsets?.splice(idx, 1);
        }
      }
      if (id) seenNonNumeric.set(id, true);
      out.push(msg);
      if (outOffsets) outOffsets.push(offsets[i]);
    }
  }
  return { messages: out, offsets: outOffsets };
}

function transcriptStatus(record) {
  const planner = record?.source === "MODEL" && record.type === "PLANNER_RESPONSE";
  if (planner && (record.tool_calls?.length || needsFullToolCalls(record))) return "running";
  if (record?.status !== "DONE") return;
  if (record.type === "USER_INPUT" && record.source === "USER_EXPLICIT") return "running";
  if (record.type === "ERROR_MESSAGE") return "error";
  if (planner && !record.tool_calls?.length && typeof record.content === "string" && record.content.trim()) return "idle";
}

function displayedStatus(status, updatedAt) {
  return status === "running" && staleRunning(Date.parse(updatedAt)) ? "unknown" : status ?? "unknown";
}

// Status frames forward the adapter's extensions and compare them between polls.
function statusExtensions(family, nativeExtensions) {
  return family.sessionKind === "primary"
    ? { ...nativeExtensions, subagentCount: family.subagentCount, activeSubagentCount: family.activeSubagentCount }
    : nativeExtensions;
}

function backgroundTaskHeadline(count) {
  return Number.isSafeInteger(count) && count > 0 ? "后台 " + count + " 个任务进行中" : "后台任务进行中";
}

function mergeBackgroundExtensions(extensions, bgTasks) {
  if (!Array.isArray(bgTasks) || !bgTasks.length) return extensions;
  return {
    ...extensions,
    backgroundActive: true,
    backgroundTaskCount: bgTasks.length,
    backgroundRevision: bgTasks.slice(0, 12).map(task => task.stepIndex).join(","),
  };
}

function backgroundTaskActivities(bgTasks) {
  if (!Array.isArray(bgTasks) || !bgTasks.length) return [];
  return bgTasks.map(task => ({
    id: "ag-bg:" + task.shortId,
    kind: "tool",
    toolKind: "background",
    name: task.toolName || "background_task",
    title: task.title || task.toolName || task.shortId,
    summary: "后台挂起 · " + task.shortId,
    ...(task.description ? { detailSummary: task.description } : {}),
    target: task.shortId,
    state: "running",
    ...(task.startedAt ? { at: task.startedAt } : {}),
  }));
}

function antigravityRecord(record, offset, decorate, child) {
  if (child?.dispatch && record?.step_index === 0 && record.type === "SYSTEM_MESSAGE" && record.source === "SYSTEM" &&
      record.status === "DONE") {
    const task = assignmentMessage(child.dispatch, record.created_at);
    if (task) return { message: task, status: "running" };
  }
  const status = transcriptStatus(record);
  const pocket = pocketAntigravityInput(record);
  const mail = inboundAntigravityActivity(record);
  if (mail && !pocket) return { activities: [{ ...mail, at: iso(record.created_at) }] };
  if (pocket) {
    const media = decorate?.(pocket.text, pocket.reference);
    const nativeImages = !media ? antigravityUserImages(record) : [];
    return {
      message: {
        ...message("ag-" + record.step_index, "user", media?.text ?? pocket.text, iso(record.created_at)),
        reference: pocket.reference,
        ...((needsFullContent(record) || needsFullMedia(record)) && { [incompleteTurnInput]: true }),
        ...(media ? { attachments: media.attachments } : {}),
        ...(nativeImages.length ? { [nativeUserImageSlots]: nativeImages } : {}),
      }, status: "running"
    };
  }
  const assistant = record?.source === "MODEL" && record.type === "PLANNER_RESPONSE";
  const activities = assistant && Array.isArray(record.tool_calls) && record.tool_calls.length
    ? record.tool_calls.slice(0, 32).map((call, index) => ({
      id: call?.id ?? call?.call_id ?? "ag-" + (record.step_index ?? offset) + "-" + index,
      ...toolActivity(call?.name, call?.args ?? call?.arguments ?? call?.parameters),
      subagentLink: subagentCall("antigravity", call?.name, call?.args ?? call?.arguments ?? call?.parameters),
      kind: "tool", name: toolName(call?.name), title: toolDisplay(call?.name, call?.arguments ?? call?.args ?? call?.parameters),
      state: "scheduled", at: iso(record.created_at),
    })) : undefined;
  const user = record?.source === "USER_EXPLICIT" && record.type === "USER_INPUT";
  const nativeImages = user && record.status === "DONE" ? antigravityUserImages(record) : [];
  const hasContent = typeof record.content === "string" && Boolean(record.content.trim());
  if ((!user && !assistant) || record.status !== "DONE" || (!hasContent && !nativeImages.length)) {
    const step = child && assistant && record.status === "DONE" && activities && processMessage(record.step_index ?? offset, record.created_at, record.tool_calls.slice(0, 32).map(call =>
      stepCaption(call?.name, call?.args ?? call?.arguments ?? call?.parameters)));
    return status || step ? { status, activities, ...(step && { message: step }) } : undefined;
  }
  const body = user ? antigravityUserBody(record) : record.content;
  const media = user ? decorate?.(body.replace(/^\[来自手机 AgentPocket\]\n/, "")) : undefined;
  const userImages = user && !media ? nativeImages : [];
  if (user && !body.trim() && !media && !userImages.length) {
    return status ? { status } : undefined;
  }
  const artifactRef = assistant && typeof record.artifact_id === "string" && /^[\w.-]{1,120}$/.test(record.artifact_id)
    ? record.artifact_id : undefined;
  return {
    message: {
      ...message("ag-" + (record.step_index ?? offset),
        user ? "user" : "assistant", media?.text ?? body, iso(record.created_at), "final",
        assistant ? plannerMeta(activities || needsFullToolCalls(record), true, artifactRef) : undefined),
      ...(assistant && needsFullContent(record) ? { [incompleteMediaSource]: true } : {}),
      ...(user && (needsFullContent(record) || needsFullMedia(record)) && { [incompleteTurnInput]: true }),
      ...(media ? { attachments: media.attachments } : {}),
      ...(userImages.length ? { [nativeUserImageSlots]: userImages } : {}),
    },
    status, activities
  };
}

// logPage walks backwards. A manual compact exports its acknowledgement as
// the following system checkpoint, without a planner reply. An automatic
// checkpoint in an ordinary user turn is not a terminal reply.
function transcriptStateReader(completed) {
  let checkpoint;
  return record => {
    if (record?.source === "SYSTEM" && record.type === "CHECKPOINT" && record.status === "DONE") {
      checkpoint = record.step_index;
    }
    const status = transcriptStatus(record);
    if (!status) return;
    if (record.type === "USER_INPUT" && Number.isSafeInteger(record.step_index) &&
        (antigravityUserBody(record) ?? "").trim() === "/compact") {
      const afterInput = record.step_index + 1;
      if (checkpoint === afterInput || completed(record.step_index)) {
        return { message: { status: "idle", idleConfirmed: true, at: iso(record.created_at) } };
      }
    }
    return { message: { status, at: iso(record.created_at) } };
  };
}

export function antigravityAdapter(config, files, hidden, modelProfiles, source = antigravityTrajectorySource(config), readIndex) {
  const indexed = readIndex?.mode === "index" || readIndex?.mode === "shadow"
    ? createAntigravityReadIndex(readIndex) : undefined;
  const ensureIndex = (row, child) => indexed.ensure(row, {
    projectMessage: (record, offset) => antigravityRecord(record, offset, undefined, child)?.message,
    hasFiles: Boolean(files), child,
  });
  const fullRecord = fullTranscriptReader(id => source.resolveFullTranscript(id));
  const replyRepairs = antigravityReplyRepairs(config.stateDir);
  const mediaRecord = mediaRecords((row, offset) =>
    ["USER_INPUT", "PLANNER_RESPONSE"].includes(row?.type) ? "ag-" + (row.step_index ?? offset) : undefined);
  const fullContent = async (id, record) => (await fullRecord(id, record))?.content;
  function restoreRecord(record, patch) {
    if (!patch) return record;
    const truncated_fields = Array.isArray(record.truncated_fields)
      ? record.truncated_fields.filter(field => !Object.hasOwn(patch, field)) : undefined;
    return { ...record, ...patch, truncated_fields };
  }
  const recordFor = (id, scope, { full = true, pending, terminalActivity, confirmExport = true, child, questions, turns } = {}) => {
    const decorate = files && ((text, reference) => files.desktop(scope, text, reference));
    return (record, offset) => {
      const qualify = async (entry, value) => {
        const turnId = await turns?.read(value, offset);
        if (!entry || !turnId) return entry;
        if (entry.message) entry.message = attachMessageTurn(entry.message, turnId);
        if (entry.activities) entry.activities = entry.activities.map(activity => ({ ...activity, turnId }));
        return entry;
      };
      const project = value => antigravityRecord(value, offset, decorate, child);
      const resolvedTurn = (entry, value) => turns && (entry?.message || entry?.activities)
        ? { resolve: () => qualify(entry, value) } : entry;
      const spawnReceipt = record.type === "INVOKE_SUBAGENT" || record.type === "GENERIC" &&
        (record.output != null || /(?:conversation|thread|agent)[_ ]?id/i.test(record.content?.slice?.(0, 512)));
      const result = (terminalActivity || spawnReceipt) && antigravityToolResult(record);
      const generic = questions && record?.type === "GENERIC" && Number.isSafeInteger(record.step_index);
      const terminal = (terminalActivity || result?.agent) && (result?.state === "returned" || result?.state === "failed");
      if (generic || terminal) {
        return { async resolve(findEarlier) {
          const message = generic ? await questions.read(record) : undefined;
          let activity;
          if (terminal && terminalActivity) activity = await terminalActivity(result, offset);
          else if (terminal && findEarlier) {
            const matching = row => antigravityTrace(row, 0)?.calls?.find(call =>
              result.id ? call.id === result.id : call.plannedIndex === result.index);
            const row = await findEarlier("invoke_subagent", candidate => matching(candidate)?.spawn);
            if (row) {
              const turn = foldTurn();
              turn.apply({ call: matching(row) });
              activity = turn.activityFor(result);
            }
          }
          if (message || activity) return qualify({ ...(message && { message }), ...(activity && { activities: [activity] }) }, record);
        } };
      }
      if (!full) return resolvedTurn(project(record), record);
      if (!needsFullContent(record) && !needsFullToolCalls(record) && !needsFullMedia(record)) {
        const entry = project(record);
        if (confirmExport && record.content?.trim?.() && entry?.message?.role === "assistant") replyRepairs.confirmExport(id, entry.message);
        return resolvedTurn(entry, record);
      }
      return { async resolve() {
        const patch = await fullRecord(id, record);
        const provisional = needsFullContent(record) && patch?.content === undefined;
        if (provisional) pending?.push(offset);
        const restored = restoreRecord(record, patch);
        const entry = await qualify(project(restored), restored);
        return provisional && entry?.message?.role === "assistant" ? { ...entry, provisional: true } : entry;
      } };
    };
  };
  const bridge = registeredBridge(config, "antigravity");
  const titles = antigravityTitles(config.antigravitySummaries ??
    join(dirname(config.antigravityBrain), "conversation_summaries.db"));
  const findAssignment = subagentAssignments(config.antigravityBrain, source);
  async function childContext(id) {
    const family = titles.families().get(id)?.family;
    if (family) return { family, dispatch: await findAssignment(id, family) };
  }
  const permissions = antigravityPermissions(config);
  const native = antigravityAgentApi(config.antigravityAgentApi ? {
    ...config.antigravityAgentApi,
    brainDir: config.antigravityBrain,
    configFile: config.configFile,
  } : undefined, modelProfiles, id => titles.activity(id), replyRepairs.remember, id => titles.workspace(id), () => permissions.toolConfig());
  const useNative = (id) => native.hasRegistered(id) || (!bridge.has(id) && native.has(id));
  const acceptsRunningQueue = () => false;
  const turnControl = {
    watch: (id) => native.watch(id),
    has: useNative,
    async activeTurn(id) {
      await get(id);
      return native.activeTurn(id);
    },
    canReconcile: useNative,
    canStartIdle: useNative,
    async prepareIdle(id, profile) {
      await get(id);
      try { return await native.prepareIdle(id, profile); }
      catch (error) {
        if (!["ANTIGRAVITY_IDLE_UNCONFIRMED", "ANTIGRAVITY_BRIDGE_OFFLINE"].includes(error.code)) throw error;
      }
    },
    async startIdle(id, text, _operationId, reference, selection, media) {
      const result = await native.startIdle(id, text, reference, selection, media);
      invalidateListing();
      return result;
    },
    async prepareSteer(id, expectedTurnId, context) {
      await get(id);
      const selection = await native.prepareSteer(id, expectedTurnId, context?.profile);
      return context?.strictTurnPin ? { ...selection, strictTurnPin: true } : selection;
    },
    prepareImages(_id, items, selection) {
      if (selection?.supportsImages !== false) return native.prepareImages(items, selection?.connection);
    },
    async steer(id, expectedTurnId, text, _operationId, reference, selection, media) {
      const result = await native.steer(id, expectedTurnId, text, reference, selection, media);
      invalidateListing();
      return result;
    },
  };
  const liveTrace = id => (record, offset) => {
    const project = value => {
      const signal = antigravityTrace(value, offset);
      // A planner message may precede a background result in the same user turn.
      return signal?.boundary === "end"
        ? { ...signal, boundary: undefined, foregroundEnded: true, ...(signal.goalCompleted ? { goalCompleted: true } : {}) }
        : signal;
    };
    if (!needsFullToolCalls(record)) return project(record);
    return { async resolve() {
      const patch = await fullRecord(id, record);
      return { ...project(restoreRecord(record, patch)), awaitingCompanion: patch?.tool_calls === undefined };
    } };
  };
  async function readActivity(row, id, activityId, options) {
    if (!row.file) return;
    const detail = await antigravityActivityDetail(row.file, activityId, record =>
      needsFullToolCalls(record) ? fullRecord(id, record).then(patch => restoreRecord(record, patch)) : record, options);
    return detail && { ...detail, ...activityOwner(titles.families().get(id)?.family) };
  }
  const coalesceDiff = createInFlightCoalescer();
  const progressSource = progressLog();
  const sessionGoalSource = antigravitySessionGoalHistoryLog();
  const scheduleHistorySource = antigravityScheduleHistoryLog();
  const companionRevision = async id => source.resolveFullTranscript(id).then(file => stat(file, { bigint: true })).then(fullTranscriptStamp).catch(() => undefined);
  const readSessionGoalHistory = (row, id) => row?.file
    ? sessionGoalSource(row.file, row.scope + ":goal", {
      resolveFull: record => fullRecord(id, record),
      companionRevision: () => companionRevision(id),
    })
    : Promise.resolve({ goal: undefined, pastGoals: [] });
  const useWatermarks=!["legacy","shadow"].includes(config.usageIndexMode);
  const marks=useWatermarks ? historyWatermarks() : undefined;
  const nativeHistory=(file,id,options)=>readNativeHistory(file,id,options,marks);
  const inventory = directoryInventory(config.antigravityBrain,source,native,{enabled:useWatermarks});
  let listing, familyCounts;
  const directoryPreviews = versionedRead();
  const directoryStates = versionedRead();
  const firstPrompts = versionedRead();
  const backgroundTasksCache = versionedRead();
  const messagePages = new Map();
  const rollbackByteCutoffs = new Map();
  const coalescePage = createInFlightCoalescer();
  async function assertNotPreRollbackCursor(id, file, after) {
    const cutoff = rollbackByteCutoffs.get(id);
    if (cutoff === undefined || !file || !after) return;
    const baseOffset = eventOffset(transcriptCursor(after).base);
    if (!Number.isFinite(baseOffset) || baseOffset > cutoff) return;
    const info = await statLog(file).catch(() => undefined);
    if (info && info.size > cutoff) {
      throw new HttpError(410, "CURSOR_EXPIRED", "反重力历史已回滚，请刷新会话");
    }
  }
  const fileStamp = info => snapshotStamp(info) + ":" + (info?.ctimeMs ?? "");
  async function readBackgroundTasks(id, row) {
    const database = row?.database ?? await source.resolveNative(id).catch(() => undefined);
    if (!database) return [];
    const [dbStat, walStat] = await source.nativeStats(id);
    if (!dbStat) return [];
    const version = JSON.stringify([database, fileStamp(dbStat), fileStamp(walStat)]);
    return backgroundTasksCache(id, version, () => readAgyBackgroundTasks(database, 16));
  }
  async function directoryVersion(id, row) {
    const [database, wal] = await source.nativeStats(id);
    return JSON.stringify([row.file, row.fileVersion, row.database, fileStamp(database), fileStamp(wal)]);
  }
  function invalidateListing() { listing = undefined; }
  function recordDirectoryStatus(id, status) {
    if (status === undefined) return;
    if (familyCounts?.childStatuses) {
      const prevChild = familyCounts.childStatuses.get(id);
      if (prevChild !== undefined && prevChild !== status) {
        familyCounts.childStatuses.set(id, status);
        const parent = familyCounts.families?.get(id)?.family?.parentSessionId;
        if (parent?.startsWith("antigravity:")) familyCounts.active.delete(parent.slice("antigravity:".length));
      }
    }
    if (!listing) return;
    const previous = listing.statuses.get(id);
    if (previous !== undefined && previous !== status) invalidateListing();
    else listing.statuses.set(id, status);
  }
  function childSummaryStatus(child) {
    switch (child?.status?.replace(/^CASCADE_RUN_STATUS_/i, "").toLowerCase()) {
      case "running": case "streaming": case "waiting": return "running";
      case "idle": return "idle";
      case "error": return "error";
    }
  }

  async function readStatus(id, { row, preview, fresh = false, includeTurn = false, probe = false, localOnly = false,
    preserveReplyOrder = false, child = titles.families().get(id) } = {}) {
    // The family store can confirm termination while the native owner or transcript still reports work.
    if (child?.killed) return { status: "idle", currentTurnId: null, killed: true };
    const live = !localOnly && useNative(id);
    const observed = live ? await native.recentState(id, { includeTurn, fresh, preserveReplyOrder }) : {};
    const status = observed.status ?? childSummaryStatus(child);
    if (status !== undefined) {
      if (live && includeTurn && status === "running" && !observed.currentTurnId) {
        const probed = probe
          ? await native.probeState(id, { includeTurn, fresh })
          : native.cachedProbeState(id, { includeTurn });
        if (probed?.status !== undefined) return probed;
      }
      return { ...observed, status };
    }
    row ??= await get(id).catch(() => undefined);
    const state = row && await readTranscriptState(row, id, child ? undefined : preview);
    const fallbackStatus = displayedStatus(state?.status, row?.updatedAt);
    if (live && (fallbackStatus === "unknown" || fallbackStatus === "running")) {
      const probed = probe
        ? await native.probeState(id, { includeTurn, fresh })
        : native.cachedProbeState(id, { includeTurn });
      if (probed?.status !== undefined) return probed;
    }
    return { status: fallbackStatus, at: state?.at, idleConfirmed: state?.idleConfirmed };
  }

  async function activeChildren(children) {
    let count = 0;
    const candidates = children.filter(child => {
      if (child.killed) return false;
      const s = childSummaryStatus(child);
      const stale = Boolean(child.lastActiveAt && staleRunning(Date.parse(child.lastActiveAt)));
      if (!useNative(child.id)) {
        if (s === "idle" || s === "error") return false;
        if (stale) return false;
      } else if ((s === "idle" || s === "error") && stale) {
        return false;
      }
      return true;
    });
    for (let i = 0; i < candidates.length; i += 12) {
      const states = await Promise.all(candidates.slice(i, i + 12).map(async child => {
        const state = await readStatus(child.id, { child }).catch(() => undefined);
        if (state?.status !== undefined) familyCounts?.childStatuses?.set(child.id, state.status);
        return state;
      }));
      count += states.filter(state => state?.status === "running").length;
    }
    return count;
  }
  async function visibleFamily(id, preloadedChild, localOnly = false) {
    if (preloadedChild?.family) {
      const role = preloadedChild.dispatch?.role;
      return role ? { ...preloadedChild.family, subagentRole: role, subagentMeta: { ...preloadedChild.family.subagentMeta, role } } : preloadedChild.family;
    }
    const families = titles.families();
    const child = families.get(id);
    if (child) {
      const dispatch = await findAssignment(id, child.family);
      const role = dispatch?.role;
      return role ? { ...child.family, subagentRole: role, subagentMeta: { ...child.family.subagentMeta, role } } : child.family;
    }
    if (familyCounts?.families !== families) {
      const groups = new Map();
      for (const [id, { family, status, killed, lastActiveAt }] of families) {
        const parent = family.parentSessionId;
        if (!parent || hidden?.has("antigravity:" + id)) continue;
        if (!groups.has(parent)) groups.set(parent, []);
        groups.get(parent).push({ id, status, killed, lastActiveAt });
      }
      familyCounts = { families, groups, active: new Map(), childStatuses: new Map() };
    }
    const children = familyCounts.groups.get("antigravity:" + id);
    if (localOnly) return { sessionKind: "primary", subagentCount: children?.length ?? 0,
      activeSubagentCount: familyCounts.active.get(id)?.value ?? 0 };
    const now = Date.now();
    let entry = familyCounts.active.get(id);
    if (children && (!entry || entry.expiresAt <= now)) {
      const { active: pending } = familyCounts;
      const promise = activeChildren(children).then(value => {
        if (pending.get(id)?.promise === promise) pending.set(id, { promise, value, expiresAt: Date.now() + 2000 });
        return value;
      }, error => {
        if (pending.get(id)?.promise === promise) pending.delete(id);
        throw error;
      });
      entry = { promise, expiresAt: Infinity };
      pending.set(id, entry);
    }
    return { sessionKind: "primary", subagentCount: children?.length ?? 0,
      activeSubagentCount: (entry ? await entry.promise : 0) ?? 0 };
  }
  async function get(id, { retainReadError = false, localOnly = false } = {}) {
    if (!nativeId.test(id)) throw missing();
    const scope = "antigravity:" + id;
    const file = await source.resolveTranscript(id).catch(error => {
      if (error.code !== "ENOENT") throw retainReadError ? error : missing();
    });
    const exported = file && await statLog(file);
    const database = await source.resolveNative(id).catch(error => {
      if (error.code !== "ENOENT") throw retainReadError ? error : missing();
    });
    if (exported?.size && (!database || !native.revertedSince(id, exported.mtimeMs))) {
      return { file, database, scope, updatedAt: exported.mtime.toISOString(), fileVersion: fileStamp(exported) };
    }
    if (database) return { database, scope, updatedAt: iso(Math.max(...(await source.nativeStats(id)).map(s => s?.mtimeMs ?? 0))) };
    if (exported) return { file, scope, updatedAt: exported.mtime.toISOString(), fileVersion: fileStamp(exported) };
    if (localOnly) throw new HttpError(410, "CURSOR_EXPIRED", "反重力历史已变更，请刷新会话");
    const summary = native.hasRegistered(id) && await native.sessionInfo(id);
    if (summary) return { scope, updatedAt: iso(summary.lastModifiedTime) };
    throw missing();
  }
  const readProgress = (row, id) => progressSource(row.file, row.scope + ":progress", {
    parse: liveTrace(id), companionRevision: () => companionRevision(id),
  });
  async function readTranscriptState(row, id, preview) {
    const completed = index => {
      const local = titles.activity(id);
      if (local?.status === "CASCADE_RUN_STATUS_IDLE" && local.not_fully_idle === 0 && local.step_count === index + 1) return true;
      try { return hasCompletedCompact(row.database, id, index); }
      catch { return false; } // A busy native DB leaves the transcript input pending.
    };
    const readState = async () => {
      if (row.file) return (await logPage(row.file, row.scope + ":status",
        transcriptStateReader(completed), null, 1, statusBudget)).messages.at(-1);
      const item = nativeHistory(row.database, id, { limit: 1, userBody: antigravityUserBody, child: await childContext(id), includeQuestions: false }).messages.at(-1);
      if (item?.role === "user" && item.text?.trim() === "/compact" && completed(Number(item.id.slice(3))))
        return { status: "idle", idleConfirmed: true };
      if (item?.meta?.phase === "commentary") return { status: "running" };
      return { status: item?.kind === "notice" ? "error" : item?.role === "assistant" ? "idle" : "unknown" };
    };
    const state = preview ?? await (row.directoryVersion
      ? directoryStates(id, JSON.stringify([row.directoryVersion, titles.activity(id)]), readState) : readState());
    if (!row.file) return state;
    if (state?.idleConfirmed || state?.status !== "idle" || staleRunning(Date.parse(row.updatedAt))) return state;
    const progress = await readProgress(row, id).catch(() => undefined);
    return progress?.turn?.hasForegroundWork() ? { ...state, status: "running" } : state;
  }
  async function project(id, updatedAt, result, file, version, preloadedChild, localOnly = false) {
    const family = await visibleFamily(id, preloadedChild, localOnly);
    const platformTitle = family.subagentMeta?.role || titles.read(id) || family.subagentMeta?.nickname;
    const readPrompt = () => firstPrompt(file, antigravityRecord);
    const cleanedFirstPrompt = platformTitle || !file ? "" : await (version
      ? firstPrompts(id, JSON.stringify([file, version]), readPrompt) : readPrompt()).catch(() => "");
    const preview = result.messages.at(-1)?.text ?? "";
    const hiddenMeta = hidden?.get?.("antigravity:" + id);
    const archived = Boolean(hiddenMeta ?? hidden?.has("antigravity:" + id));
    const killed = Boolean(preloadedChild?.killed ?? titles.families().get(id)?.killed);
    return {
      ...summarize("antigravity", id, "Antigravity · " + id.slice(0, 8), updatedAt,
        { preview: preview.replace(/\s+/g, " "),
          writable: !archived && !killed && (bridge.has(id) || native.hasRegistered(id) || (!!file && useNative(id))),
          status: result.status ?? "unknown" }),
      ...family, workspace: titles.workspace(id), platformTitle, cleanedFirstPrompt, archived,
      ...(hiddenMeta?.archivedAt ? { archivedAt: hiddenMeta.archivedAt } : {}),
      modelSettings: !archived && useNative(id), acceptsRunningQueue: acceptsRunningQueue(id),
      slashCatalogProfile: useNative(id) ? modelProfiles?.read(id)?.profile : undefined,
      ...(config.antigravityUsageSnapshot !== null ? { accountRef: "antigravity:local", sessionContext: true } : {})
    };
  }
  async function describe(id, { fresh = false, preserveReplyOrder = false } = {}) {
    const row = await get(id);
    const nativeSession = useNative(id);
    const hiddenMeta = hidden?.get?.(row.scope);
    const archived = Boolean(hiddenMeta ?? hidden?.has(row.scope));
    const [state, goalHistory, bgTasks] = await Promise.all([
      readStatus(id, { row, includeTurn: true, fresh, probe: true, preserveReplyOrder }),
      readSessionGoalHistory(row, id).catch(() => ({ goal: undefined, pastGoals: [] })),
      !archived ? readBackgroundTasks(id, row).catch(() => []) : Promise.resolve([]),
    ]);
    const goal = goalHistory?.goal;
    const pastGoals = goalHistory?.pastGoals;
    const { status, killed, currentTurnId = null } = state;
    const family = await visibleFamily(id);
    const title = family.subagentMeta?.role || titles.read(id) || family.subagentMeta?.nickname;
    const model = nativeSession ? modelProfiles?.read(id)?.profile ?? undefined : undefined;
    const mergedExtensions = mergeBackgroundExtensions(statusExtensions(family, state.extensions), bgTasks);
    recordDirectoryStatus(id, status);
    return {
      ...summarize("antigravity", id, "Antigravity · " + id.slice(0, 8), row.updatedAt,
        { writable: !archived && !killed && (bridge.has(id) || nativeSession), status }),
      ...family, platformTitle: title, workspace: titles.workspace(id), archived,
      ...(hiddenMeta?.archivedAt ? { archivedAt: hiddenMeta.archivedAt } : {}),
      extensions: mergedExtensions,
      acceptsRunningQueue: acceptsRunningQueue(id),
      model, slashCatalogProfile: model,
      ...(goal ? { goal } : {}),
      ...(pastGoals?.length ? { pastGoals } : {}),
      ...(mergedExtensions?.backgroundActive && status !== "running"
        ? { runHeadline: backgroundTaskHeadline(bgTasks.length) } : {}),
      ...(nativeSession ? {
        modelSettings: true, steerSupported: !killed, immediateIdle: state.idleConfirmed && !currentTurnId,
        canInterruptTurn: Boolean(!archived && status === "running" && currentTurnId),
      } : {}),
      ...(config.antigravityUsageSnapshot !== null ? { accountRef: "antigravity:local", sessionContext: true } : {}),
      idleQueueStart: !killed && queuedStartState(status, currentTurnId),
      currentTurnId, lastEventAt: state?.at > row.updatedAt ? state.at : row.updatedAt,
    };
  }
  function endedChildBatch(id, result, family, state) {
    recordDirectoryStatus(id, state.status);
    return { ...result, ...family, status: state.status, currentTurnId: null, turnEnded: true,
      writable: false,
      extensions: null, acceptsRunningQueue: false, steerSupported: false,
      idleQueueStart: false, immediateIdle: false, canInterruptTurn: false };
  }

  async function cachedPhases(id, replies) {
    if (!replies.length) return replies;
    const file = await source.resolveNative(id).catch(() => undefined);
    // A locked or older native database must not hide a previously readable cached reply.
    try { return restoreCachedPhases(file, id, replies); } catch { return replies; }
  }
  async function page(id, before, limit, budget) {
    const historical = before != null;
    const row = await get(id, { localOnly: historical });
    const directory = before == null && budget === statusBudget;
    if ((directory || budget === undefined) && (row.file || row.database)) {
      row.directoryVersion = await directoryVersion(id, row);
    }
    const child = await childContext(id);
    const replyPage = /^agy-reply:(\d{1,15}):([a-f0-9]{16}\.\d+)$/.exec(before);
    const fileBefore = replyPage?.[2] ?? before;
    if (row.file && isNativeCursor(before)) throw new HttpError(410, "CURSOR_EXPIRED", "反重力历史已导出，请刷新会话");
    const readPage = async () => {
      const pending = [];
      if (!row.file) return nativeHistory(row.database, id, { before, limit, userBody: antigravityUserBody, child });
      let parsed;
      const questions = budget === undefined ? questionAnswerLookup(source.resolveNative, id) : undefined;
      const turns = budget === undefined ? exportedHistoryTurns(row.database, id, antigravityUserBody, row.file) : undefined;
      let degraded = false;
      try {
        parsed = await logPage(row.file, row.scope, recordFor(id, row.scope, { full: budget === undefined, pending, confirmExport: false, child, questions, turns }),
          fileBefore, limit, budget, { captureOffsets: budget === undefined,
            mediaPage: budget === undefined ? (info, start) => mediaRecord.page(row.file, info, start) : undefined });
        degraded = Boolean(questions?.degraded || turns?.degraded);
      } finally { await turns?.close(); questions?.close(); }
      const collapsed = collapseRolledBackMessages(parsed.messages, parsed.messageOffsets);
      parsed.messages = collapsed.messages;
      if (collapsed.offsets) parsed.messageOffsets = collapsed.offsets;
      if (budget === undefined) {
        const provisional = new Set(parsed.provisionalMessageIds);
        for (const msg of parsed.messages) {
          if (msg.role === "assistant" && msg.text?.trim() && !provisional.has(msg.id)) {
            replyRepairs.confirmExport(id, msg);
          }
        }
      }
      if (pending.length) parsed.pendingOffsets = pending;
      if (degraded) parsed.degraded = true;
      return parsed;
    };
    let result;
    if (directory && (row.file || row.database)) {
      result = await directoryPreviews(id, JSON.stringify([row.directoryVersion, child?.family, child?.dispatch]), readPage);
    } else if (budget === undefined && (row.file || row.database)) {
      const compRev = row.file ? await companionRevision(id) : undefined;
      const cacheKey = JSON.stringify([id, before ?? "", limit]);
      const cacheVer = JSON.stringify([row.directoryVersion, compRev, child?.family, child?.dispatch]);
      const hit = messagePages.get(cacheKey);
      if (hit && hit.version === cacheVer) {
        messagePages.delete(cacheKey);
        messagePages.set(cacheKey, hit);
        result = hit.value;
      } else {
        result = await timed("historyRead", () =>
          coalescePage(JSON.stringify([cacheKey, cacheVer]), undefined, readPage));
        // Never cache degraded pages (e.g. transient SQLITE_BUSY on native Q&A / history-turns DB).
        // Pending truncated companion offsets ARE safe to cache because compRev + directoryVersion
        // are already part of cacheVer and immediately invalidate the entry when companion writes.
        if (!result.degraded) {
          messagePages.delete(cacheKey);
          messagePages.set(cacheKey, { version: cacheVer, value: result });
          if (messagePages.size > 24) messagePages.delete(messagePages.keys().next().value);
        }
      }
    } else {
      result = await readPage();
    }
    const pending = result.pendingOffsets ?? [];
    const parsed = {
      ...result,
      messages: result.messages.slice(),
      ...(result.messageOffsets ? { messageOffsets: result.messageOffsets.slice() } : {}),
      ...(result.provisionalMessageIds ? { provisionalMessageIds: result.provisionalMessageIds.slice() } : {}),
    };
    delete parsed.pendingOffsets;
    delete parsed.degraded;
    if (!before && !parsed.messages.length && !parsed.nextBefore && child?.dispatch) {
      const task = assignmentMessage(child.dispatch, row.updatedAt);
      if (task) parsed.messages.push(task);
    }
    if (row.file && !directory) {
      const shown = new Set(parsed.messageOffsets);
      parsed.latestEventId = withPendingSteps(parsed.latestEventId, pending.filter(offset => shown.has(offset)));
    }
    const nativeSession = useNative(id);
    if (nativeSession && parsed.provisionalMessageIds?.length) {
      const provisional = new Set(parsed.provisionalMessageIds);
      parsed.messages = parsed.messages.map(message => {
        if (!provisional.has(message.id)) return message;
        const text = replyRepairs.read(id, message.id);
        if (text === undefined) return message;
        provisional.delete(message.id);
        return { ...message, text };
      });
      parsed.provisionalMessageIds = [...provisional];
    }
    // Capture the projected state before reading native replies that have not reached the export.
    const preview = before == null && budget === statusBudget && parsed.status &&
      parsed.messages.at(-1)?.text?.trim() !== "/compact" ? { status: parsed.status } : undefined;
    const [{ status, killed, idleConfirmed, extensions, currentTurnId = null }, goalHistory] = await Promise.all([
      readStatus(id, { row, preview, localOnly: historical, includeTurn: !historical,
        probe: !historical && budget === undefined, preserveReplyOrder: !historical && budget === undefined }),
      before == null && budget === undefined
        ? readSessionGoalHistory(row, id).catch(() => ({ goal: undefined, pastGoals: [] }))
        : Promise.resolve({ goal: undefined, pastGoals: [] }),
    ]);
    const tailMessage = parsed.messages.at(-1);
    const tailStep = Number(/^ag-(\d+)$/.exec(tailMessage?.id)?.[1] ?? -1);
    const tailCreatedMs = Date.parse(tailMessage?.createdAt);
    const rawUnexported = row.file && nativeSession && (before == null || replyPage) && budget === undefined
      ? replyRepairs.latest(id, tailStep, replyPage ? Number(replyPage[1]) : undefined).filter(reply => {
        if (replyPage || !Number.isFinite(tailCreatedMs)) return true;
        const replyMs = Date.parse(reply.createdAt);
        return !Number.isFinite(replyMs) || replyMs + 1000 >= tailCreatedMs;
      }) : [];
    const unexportedMessages = rawUnexported.length ? await cachedPhases(id, rawUnexported) : [];
    if (unexportedMessages.length) {
      const exportedSlots = Math.max(0, limit - unexportedMessages.length);
      const nativePage = unexportedMessages.slice(-limit);
      const base = fileBefore ?? transcriptCursor(parsed.latestEventId).base;
      if (exportedSlots < parsed.messages.length) {
        parsed.nextBefore = exportedSlots === 0 ? base : base.split(".")[0] + "." + parsed.messageOffsets[exportedSlots - 1];
        parsed.messages = exportedSlots === 0 ? [] : parsed.messages.slice(-exportedSlots);
      }
      if (unexportedMessages.length > nativePage.length) {
        parsed.nextBefore = "agy-reply:" + nativePage[0].id.slice(3) + ":" + base;
      }
      parsed.messages.push(...nativePage);
    }
    const goal = goalHistory?.goal;
    const pastGoals = goalHistory?.pastGoals;
    const bgTasks = !historical && (!directory || extensions?.backgroundActive)
      ? await readBackgroundTasks(id, row).catch(() => [])
      : [];
    if (!historical) recordDirectoryStatus(id, status);
    const session = await project(id, row.updatedAt, { ...parsed, status }, row.file, row.fileVersion, child, historical);
    const mergedExtensions = mergeBackgroundExtensions(statusExtensions(session, extensions), bgTasks);
    return { ...parsed, status, unexportedMessages, session: {
      ...session, extensions: mergedExtensions,
      writable: !historical && session.writable && !hidden?.has(row.scope),
      idleQueueStart: !historical && !killed && queuedStartState(status, currentTurnId),
      ...(goal ? { goal } : {}),
      ...(pastGoals?.length ? { pastGoals } : {}),
      ...(mergedExtensions?.backgroundActive ? { runHeadline: backgroundTaskHeadline(bgTasks.length) } : {}),
      ...(nativeSession && !historical ? {
        steerSupported: !killed, currentTurnId, immediateIdle: idleConfirmed && !currentTurnId,
        canInterruptTurn: Boolean(!hidden?.has(row.scope) && status === "running" && currentTurnId),
      } : {}),
    } };
  }
  async function list(limit, query) {
    const archivedOnly = query?.archivedOnly === true;
    if (archivedOnly && !hidden) return [];
    if (!listing || Date.now() >= listing.expires) {
      listing = {
        expires: Date.now() + listingWindowMs, statuses: new Map(), value: inventory.read()
      };
    }
    try {
      const families = titles.families();
      const filtered = (await listing.value)
        .filter(({ id }) => {
          const isHidden = Boolean(hidden?.has("antigravity:" + id));
          return (archivedOnly ? isHidden : !isHidden) && matchesSessionFamily(families.get(id)?.family, query);
        });
      if (archivedOnly) {
        filtered.sort((a, b) => {
          const aAt = hidden?.get?.("antigravity:" + a.id)?.archivedAt ?? iso(a.date);
          const bAt = hidden?.get?.("antigravity:" + b.id)?.archivedAt ?? iso(b.date);
          return bAt.localeCompare(aAt) || b.date - a.date || a.id.localeCompare(b.id);
        });
      }
      const rows = filtered.slice(0, limit);
      const results = [];
      // A short tail preview per selected session, with bounded file concurrency.
      for (let i = 0; i < rows.length; i += 24) {
        results.push(...await Promise.all(rows.slice(i, i + 24).map(async ({ id, date }) => {
          try { return (await page(id, null, 2, statusBudget)).session; }
          catch {
            const child = families.get(id);
            const status = child && (await readStatus(id, { child }).catch(() => undefined))?.status;
            return project(id, iso(date), { messages: [], status });
          }
        })));
      }
      return results;
    } catch { throw new HttpError(503, "ANTIGRAVITY_UNAVAILABLE", "Antigravity 会话目录暂不可读"); }
  }
  return {
    permissions,
    subagentTitle(id) {
      if (!hidden?.has("antigravity:" + id)) return titles.families().get(id)?.family.subagentMeta?.nickname || titles.read(id);
    },
    modelLabels: native.modelLabels,
    quotaClient: native.quotaClient,
    pendingInteractions: native.pendingInteractions,
    turnControl, modelSettings: { supports: useNative, read: native.readModelSettings, write: native.writeModelSettings,
      deliveryProfile: native.deliveryProfile },
    async health() {
      await access(config.antigravityBrain, constants.R_OK);
      return { ready: true, detail: (config.antigravityBridge || config.antigravityAgentApi) ? "会话原件可读，本机会话使用投递桥" : "会话原件可读，投递桥尚未接入" };
    },
    ownsNativePin(id) {
      return Boolean(config.antigravityAgentApi?.connectionFile || config.antigravityAgentApi?.daemonDirectory) &&
        (id === undefined || useNative(id));
    },
    async pinnedSessions() {
      if (!this.ownsNativePin()) return [];
      const ids = await native.pinnedIds(titles.pinnedIds());
      return [...ids].filter(id => this.ownsNativePin(id)).map(id => "antigravity:" + id);
    },
    setPinned: native.setPinned,
    list, listSubagents: list, page, describe, acceptsRunningQueue,
    async searchMessages(
      id,
      query,
      {
        limit = 30,
        sanitize = true,
        maxSnippetLength = 220,
        stopAtFirstMatch = false,
        maxBytes = 128 * 1024 * 1024,
        timeBudgetMs = 8000,
        signal,
      } = {},
    ) {
      signal?.throwIfAborted();
      const row = await get(id, { localOnly: true });
      if (!row.file) return undefined;
      const child = await childContext(id);
      const decorate = files && ((text, reference) => files.desktop(row.scope, text, reference));
      const rawLineMayMatch = createRawLineMatcher(query);
      const nativeSession = useNative(id);
      const hasRepairs = nativeSession && replyRepairs.has(id);
      const matches = [];
      const seenIds = new Set();
      let totalMatched = 0;
      let minStep = Infinity;
      let checkedUnexported = false;

      const canMatchLine = line => line.includes("truncated_fields") || line.includes("<truncated ") ||
        (Boolean(files) && line.includes('"USER_INPUT"') && (line.includes("AgentPocket") || line.includes("附件"))) ||
        rawLineMayMatch(line);

      async function searchMessage(record, offset) {
        if (needsFullContent(record)) {
          const patch = await fullRecord(id, record).catch(() => undefined);
          record = restoreRecord(record, patch);
          if (needsFullContent(record) && patch?.content === undefined && nativeSession) {
            const repaired = replyRepairs.read(id, "ag-" + record.step_index);
            if (repaired !== undefined) record = { ...record, content: repaired, truncated_fields: undefined };
          }
        }
        return antigravityRecord(record, offset, decorate, child)?.message;
      }

      const result = truncated => ({
        totalMatched,
        truncated: !stopAtFirstMatch && (truncated || totalMatched > limit),
        matches,
      });

      function considerMessage(msg) {
        if (!msg || typeof msg.id !== "string" || seenIds.has(msg.id)) return false;
        seenIds.add(msg.id);
        const hit = matchMessageForSearch(msg, query, { sanitize, maxSnippetLength });
        if (!hit) return false;
        totalMatched += 1;
        if (matches.length < limit) matches.push(hit);
        return stopAtFirstMatch && matches.length >= limit;
      }

      async function checkUnexported(tailStep) {
        if (checkedUnexported || !hasRepairs) return false;
        checkedUnexported = true;
        const unexported = await cachedPhases(id, replyRepairs.latest(id, tailStep));
        for (let i = unexported.length - 1; i >= 0; i -= 1) {
          if (considerMessage(unexported[i])) return true;
        }
        return false;
      }

      if (indexed) {
        const watermark = await ensureIndex(row, child);
        signal?.throwIfAborted();
        if (readIndex.mode === "index" && watermark?.file_size <= maxBytes && timeBudgetMs > 0 &&
            typeof query === "string" && query && query.trim() === query && !/\s{2,}|\0/.test(query)) {
          try {
            const hits = indexed.search(row.scope, query);
            if (hits) {
              if (await checkUnexported(hits.tailStep)) return result(false);
              for (const hit of hits.candidates) {
                signal?.throwIfAborted();
                const entry = await indexed.readCandidate(row.file, hit);
                if (entry.stale) {
                  indexed.markStale(row.scope);
                  throw new Error("Antigravity search locator is stale");
                }
                const msg = entry.message ?? (canMatchLine(entry.line)
                  ? await searchMessage(entry.record, hit.byte_offset) : undefined);
                if (considerMessage(msg)) break;
              }
              return result(false);
            }
          } catch {
            signal?.throwIfAborted();
            matches.length = 0;
            seenIds.clear();
            totalMatched = 0;
            checkedUnexported = false;
          }
        }
      }

      const scan = await scanJsonlBackwards(
        row.file,
        { maxBytes, timeBudgetMs, signal },
        async (lineBuf, offset) => {
          const lineStr = lineBuf.toString("utf8");
          const isUserOrPlanner = lineStr.includes('"USER_INPUT"') || lineStr.includes('"PLANNER_RESPONSE"');
          const isChildDispatch = Boolean(child?.dispatch) && lineStr.includes('"SYSTEM_MESSAGE"');
          if (!isUserOrPlanner && !isChildDispatch) return false;

          const stepMatch = /"step_index"\s*:\s*(\d+)/.exec(lineStr);
          const step = stepMatch ? Number(stepMatch[1]) : null;
          if (!checkedUnexported && hasRepairs && step !== null) {
            if (await checkUnexported(step)) return true;
          }

          if (isUserOrPlanner && step !== null && /"status"\s*:\s*"DONE"/.test(lineStr)) {
            if (step >= minStep) return false;
            minStep = step;
          }

          if (!canMatchLine(lineStr)) return false;

          let record;
          try { record = JSON.parse(lineStr); } catch { return false; }
          return considerMessage(await searchMessage(record, offset));
        },
      );

      if (!scan.stoppedEarly && !checkedUnexported && hasRepairs) {
        await checkUnexported(-1);
      }

      return result(scan.truncated);
    },
    historyDeliveryReferences: true,
    async directoryMember(id, query, { overview = false } = {}) {
      if (!overview) return describe(id, query);
      try { return (await page(id, null, 2, statusBudget)).session; }
      catch { return describe(id); }
    },
    async mediaSource(id, messageId, signal) {
      const row = await get(id, { retainReadError: true });
      const session = { id:row.scope, nativeId:id, agent:"antigravity", workspace:titles.workspace(id), archived:Boolean(hidden?.has(row.scope)) };
      if (session.archived || !row.file) return { session };
      const { record, offset, newest } = await mediaRecord.read(row.file, messageId, signal);
      if (!record) {
        const step = Number(messageId.slice(3));
        if (useNative(id) && step > Number(newest?.slice(3) ?? -1)) {
          const saved = replyRepairs.unexported(id, messageId);
          return { session, message: saved && (await cachedPhases(id, [saved]))[0] };
        }
        return { session };
      }
      // Re-read companion/repair content on each lookup, even if the compact
      // transcript has the same stamp. Either source can revise the same step.
      const turns = exportedHistoryTurns(row.database, id, antigravityUserBody, row.file);
      let entry;
      try {
        const result = recordFor(id, row.scope, { confirmExport: false, turns })(record, offset);
        entry = result?.resolve ? await result.resolve() : result;
      } finally { await turns.close(); }
      if (entry?.provisional && useNative(id)) {
        const text = replyRepairs.read(id, messageId);
        if (text !== undefined) return { session, message:{ ...entry.message, text } };
      }
      return { session, message:entry?.message, provisional:entry?.provisional };
    },
    queuedInputs: id => useNative(id) ? native.queuedInputs(id) : [],
    scheduledTasks: id => useNative(id) ? native.scheduledTasks(id) : emptyTaskSnapshot("unsupported"),
    discoverSlashCommands: id => useNative(id) ? native.discoverSlashCommands(id) : [],
    async deliveryOffset(id) {
      if (!useNative(id)) return;
      return await get(id).then(async row => row.file ? (await stat(row.file)).size : undefined).catch(() => undefined);
    },
    ...antigravitySessionCommands({
      native, get, page, fullContent, invalidateListing, config, useNative, bridge,
    }),
    async archive(id) {
      await get(id);
      if (!hidden) throw new HttpError(501, "ARCHIVE_UNAVAILABLE", "当前网关未启用隐藏归档存储");
      listing = familyCounts = undefined;
      const result = await hidden.archive("antigravity:" + id);
      listing = familyCounts = undefined;
      return result;
    },
    async unarchive(id) {
      if (!nativeId.test(id)) throw missing();
      if (!hidden) throw new HttpError(501, "ARCHIVE_UNAVAILABLE", "当前网关未启用隐藏归档存储");
      listing = familyCounts = undefined;
      const result = await hidden.unarchive("antigravity:" + id);
      listing = familyCounts = undefined;
      return result;
    },
    async validateCursor(id, after) {
      const row = await get(id);
      if (!row.file) return nativeHistory(row.database, id, { after, validateOnly: true });
      if (isNativeCursor(after)) throw new HttpError(410, "CURSOR_EXPIRED", "反重力历史已导出，请刷新会话");
      await assertNotPreRollbackCursor(id, row.file, after);
      return validateLogCursor(row.file, row.scope, transcriptCursor(after).base);
    },
    async withRepairCursors(id, after, repairs) {
      const row = await get(id);
      if (!row.file || isNativeCursor(after)) return after;
      const { base, offsets, history, registrations } = transcriptCursor(after);
      const end = eventOffset(base);
      const live = new Set(offsets);
      for (const repair of repairs) {
        try {
          const fingerprint = repairFingerprint(repair);
          if (registrations.includes(fingerprint)) continue;
          const from = transcriptCursor(repair);
          if (eventOffset(from.base) > end || !from.offsets.length) continue;
          await validateLogCursor(row.file, row.scope, from.base);
          history.push(...from.offsets.filter(offset => !live.has(offset)));
          registrations.push(fingerprint);
        } catch (error) {
          if (error.code !== "INVALID_CURSOR" && error.code !== "CURSOR_EXPIRED") throw error;
        }
      }
      checkHistoryCapacity(history);
      return withPendingSteps(base, offsets, history, registrations);
    },
    async changes(id, after) {
      const row = await get(id);
      const child = await childContext(id);
      const identity = titles.families().get(id);
      if (!row.file) {
        const result = nativeHistory(row.database, id, { after, userBody: antigravityUserBody, child });
        const family = await visibleFamily(id);
        const state = identity && await readStatus(id, { row, child: identity });
        if (state?.killed) return endedChildBatch(id, result, family, state);
        const started = result.events.some(event => event.message.role === "user" && event.message.kind !== "question_answer");
        const live = useNative(id) ? await native.pollExecution(id, started, result.events) : {};
        let probed, fallbackState;
        if (!state && !live.status && (live.unobserved || !useNative(id))) {
          fallbackState = await readTranscriptState(row, id);
          const fallback = displayedStatus(fallbackState?.status, row.updatedAt);
          if (!started && useNative(id) && (fallback === "unknown" || fallback === "running")) {
            probed = await native.probeState(id, { includeTurn: true });
          }
        }
        const status = state?.status ?? live.status ?? probed?.status ??
          (fallbackState?.idleConfirmed ? "idle" : started ? "running" : undefined);
        const turnId = state && status !== "running" ? null : live.turnId ?? probed?.currentTurnId ?? null;
        const idleConfirmed = live.idleConfirmed || probed?.idleConfirmed === true;
        if (state) recordDirectoryStatus(id, status);
        const bgTasks = await readBackgroundTasks(id, row).catch(() => []);
        return { ...result, ...family, status, currentTurnId: turnId,
          extensions: mergeBackgroundExtensions(statusExtensions(family, state?.extensions ?? live.extensions ?? probed?.extensions), bgTasks),
          acceptsRunningQueue: false, steerSupported: useNative(id),
          ...(status ? { idleQueueStart: queuedStartState(status, turnId) } : {}),
          immediateIdle: idleConfirmed && !turnId, canInterruptTurn: status === "running" && Boolean(turnId),
          ...(live.terminalTurnId ? { turnEnded: true, terminalTurnId: live.terminalTurnId, terminalMessages: live.terminalMessages } : {}) };
      }
      if (isNativeCursor(after)) throw new HttpError(410, "CURSOR_EXPIRED", "反重力历史已导出，请刷新会话");
      await assertNotPreRollbackCursor(id, row.file, after);
      const { base, offsets, history, registrations } = transcriptCursor(after);
      const pending = [];
      let progress;
      async function terminalActivity(result, offset) {
        const { turn } = await (progress ??= readProgress(row, id).catch(() => ({})));
        if (!turn || turn.covers(offset)) return turn?.activityFor(result);
        // A reconnect can replay a tool result from the turn before the current snapshot.
        const { records } = await logRecentRecords(row.file, row.scope, liveTrace(id),
          signal => signal.boundary === "start", { budget: statusBudget, beforeOffset: offset });
        const history = foldTurn();
        for (const signal of records) history.apply(signal);
        return history.activityFor(result);
      }
      const questions = questionAnswerLookup(source.resolveNative, id);
      const turns = exportedHistoryTurns(row.database, id, antigravityUserBody, row.file);
      let result;
      try {
        result = await logChanges(row.file, row.scope, recordFor(id, row.scope, { pending, terminalActivity, child, questions, turns }), base);
        // Repair earlier messages with the same native ID. The resume token carries any outstanding offsets.
        const repairs = [];
        const project = recordFor(id, row.scope, { full: false, child, turns });
        async function restore(positions, correction, hasFull) {
          for (const offset of [...positions]) {
            const record = await compactRecordAt(row.file, offset, eventOffset(base));
            if (!needsFullContent(record)) { positions.splice(positions.indexOf(offset), 1); continue; }
            const patch = hasFull ? await fullRecord(id, record) : undefined;
            const entry = project(restoreRecord(record, patch), offset);
            const event = entry?.resolve ? await entry.resolve() : entry;
            const message = event?.message;
            const text = patch?.content !== undefined ? message?.text
              : message?.role === "assistant" ? replyRepairs.read(id, message.id) : undefined;
            if (text === undefined) continue;
            positions.splice(positions.indexOf(offset), 1);
            if (message) repairs.push({ id: withPendingSteps(base, offsets, history, registrations),
              message: { ...message, text }, correction });
          }
        }
        if (offsets.length || history.length) {
          const hasFull = Boolean(await source.resolveFullTranscript(id).catch(() => undefined));
          if (hasFull || replyRepairs.has(id)) {
            await restore(offsets, false, hasFull);
            await restore(history, true, hasFull);
          }
        }
        for (const event of result.events) {
          const end = eventOffset(event.id);
          while (pending.length && pending[0] < end) offsets.push(pending.shift());
          event.id = withPendingSteps(event.id, offsets, history, registrations);
        }
        result.events = [...repairs, ...result.events.map(event => {
          if (!event.provisional) return event;
          const text = replyRepairs.read(id, event.message.id);
          return text === undefined ? event : { ...event, message: { ...event.message, text }, provisional: false };
        })];
      } finally { questions.close(); await turns.close(); }
      result.next = withPendingSteps(result.next, [...offsets, ...pending], history, registrations);
      const family = await visibleFamily(id);
      Object.assign(result, family, { acceptsRunningQueue: acceptsRunningQueue(id) });
      const state = identity && await readStatus(id, { row, child: identity });
      if (state?.killed) return endedChildBatch(id, result, family, state);
      if (!useNative(id)) {
        const observed = state || result.next === base ? undefined : (await readTranscriptState(row, id))?.status ?? result.status;
        const status = state?.status ?? (observed && displayedStatus(observed, row.updatedAt));
        const bgTasks = await readBackgroundTasks(id, row).catch(() => []);
        recordDirectoryStatus(id, status);
        return { ...result, status, steerSupported: false,
          extensions: mergeBackgroundExtensions(statusExtensions(family), bgTasks),
          ...(status ? { idleQueueStart: queuedStartState(status) } : {}) };
      }
      const started = result.events.some(event => !event.correction && event.message?.role === "user" && event.message.kind !== "question_answer");
      const live = await native.pollExecution(id, started, result.events);
      const compactInput = result.events.findLast(e => e.message?.role === "user")?.message?.text?.trim() === "/compact";
      const exported = !state && (live.unobserved || compactInput || (!live.status && result.next !== base))
        ? await readTranscriptState(row, id) : undefined;
      let transcriptStatus = state ? undefined : exported ? displayedStatus(exported.status, row.updatedAt)
        : result.status === "running" ? "running" : undefined;
      let probed;
      if (!state && !started && live.unobserved && !live.status && (transcriptStatus === "unknown" || transcriptStatus === "running")) {
        probed = await native.probeState(id, { includeTurn: true });
        if (probed?.status) transcriptStatus = probed.status;
      }
      const status = state?.status ?? (started && !exported?.idleConfirmed ? "running" : live.status ?? transcriptStatus);
      const turnId = state && status !== "running" ? null : live.turnId ?? probed?.currentTurnId ?? null;
      const idleConfirmed = live.idleConfirmed || probed?.idleConfirmed === true;
      const bgTasks = await readBackgroundTasks(id, row).catch(() => []);
      recordDirectoryStatus(id, status);
      return { ...result, status, currentTurnId: turnId,
        extensions: mergeBackgroundExtensions(statusExtensions(family, state?.extensions ?? live.extensions ?? probed?.extensions), bgTasks) ?? null,
        ...(live.terminalTurnId && !started ? { turnEnded: true, terminalTurnId: live.terminalTurnId,
          terminalMessages: live.terminalMessages } : {}),
        steerSupported: true, immediateIdle: idleConfirmed && !turnId,
        canInterruptTurn: Boolean(status === "running" && turnId),
        ...(status ? { idleQueueStart: queuedStartState(status, turnId) } : {}) };
    },
    async progress(id, session) {
      const row = await get(id);
      const live = native.watch?.(id)?.snapshot();
      if (!row.file && !row.database && !live?.compaction) return;
      const [progressState, goalHistory, bgTasks] = await Promise.all([
        row.file ? readProgress(row, id) : Promise.resolve({ turn: undefined }),
        row.file ? readSessionGoalHistory(row, id).catch(() => ({ goal: undefined, pastGoals: [] })) : Promise.resolve({ goal: undefined, pastGoals: [] }),
        readBackgroundTasks(id, row).catch(() => []),
      ]);
      const sessionGoal = goalHistory?.goal;
      const pastGoals = goalHistory?.pastGoals;
      const hasPastGoals = Boolean(pastGoals?.length);
      const trace = progressState.turn?.snapshot();
      let tail;
      if (row.database) {
        try { tail = readAgyCompactionTail(row.database, id); }
        catch { /* Older or busy databases use transcript observations. */ }
      }
      const current = session?.currentTurnId;
      const observed = !current || live?.activeTurnId === current ? live?.compaction : undefined;
      const event = mergeCompaction(observed, tail, trace?.compaction);
      const compaction = event?.state === "active" ? (!session || running(session) ? event : undefined)
        : isCompactionWithinWindow(event) ? event : undefined;
      const goal = sessionGoal ?? trace?.goal;
      const bgActivities = backgroundTaskActivities(bgTasks);
      const bgCount = bgTasks.length;
      const bgTimes = bgTasks.map(task => task.startedAt).filter(Boolean).sort();
      const bgEarliestAt = bgTimes[0];
      const bgLatestAt = bgTimes.at(-1);
      const lastEventAt = [trace?.lastEventAt, sessionGoal?.updatedAt, pastGoals?.[0]?.completedAt, bgLatestAt].filter(Boolean).sort().at(-1);
      const foregroundRunning = Boolean(trace && !trace.ended) && (!session || running(session));
      const priorSchedules = progressState.priorSchedules ?? [];
      const currentSchedules = progressState.turn?.scheduleCandidates() ?? [];
      let scheduleCandidates = [...priorSchedules, ...currentSchedules];
      if (row.file && unmatchedScheduleTasks(scheduleCandidates, bgTasks).length > 0) {
        const historical = await scheduleHistorySource(row.file, row.scope + ":schedules", {
          parse: liveTrace(id),
          companionRevision: () => companionRevision(id),
        }).catch(() => []);
        scheduleCandidates = [...mergeScheduleCandidates(historical, priorSchedules), ...currentSchedules];
      }
      const waitTimers = activeScheduleTimers(scheduleCandidates, bgTasks, foregroundRunning);
      if (trace) {
        delete trace.waitTimers;
        if (waitTimers.length) trace.waitTimers = waitTimers;
      }
      if (!foregroundRunning) {
        if (bgCount > 0) {
          return {
            ...(waitTimers.length && { waitTimers }),
            ...(compaction && { compaction }),
            activities: bgActivities,
            backgroundTaskCount: bgCount,
            headline: backgroundTaskHeadline(bgCount),
            ...(bgEarliestAt ? { turnStartedAt: bgEarliestAt } : {}),
            ...(lastEventAt ? { lastEventAt } : {}),
            ...(goal ? { goal } : {}),
            ...(hasPastGoals ? { pastGoals } : {}),
            extensions: mergeBackgroundExtensions(session?.extensions, bgTasks),
          };
        }
        if (!trace || trace.ended) {
          return compaction || goal || hasPastGoals ? {
            ...(compaction && { compaction }),
            ...(goal ? { goal } : {}),
            ...(hasPastGoals ? { pastGoals } : {}),
            ...(lastEventAt ? { lastEventAt } : {}),
          } : undefined;
        }
        if (session && !running(session) && !session.extensions?.backgroundActive) {
          return compaction || goal || hasPastGoals ? {
            ...(compaction && { compaction }),
            turnId: trace.turnId,
            turnStartedAt: trace.turnStartedAt,
            ...(lastEventAt ? { lastEventAt } : {}),
            ...(goal ? { goal } : {}),
            ...(hasPastGoals ? { pastGoals } : {}),
          } : undefined;
        }
        return {
          ...trace,
          compaction,
          ...(goal ? { goal } : {}),
          ...(hasPastGoals ? { pastGoals } : {}),
          ...(lastEventAt ? { lastEventAt } : {}),
        };
      }
      const traceActivities = trace.activities ?? [];
      const seen = new Set(traceActivities.map(item => item.id));
      const mergedActivities = bgCount > 0
        ? [...traceActivities, ...bgActivities.filter(item => !seen.has(item.id))]
        : traceActivities;
      return {
        ...trace,
        compaction,
        ...(mergedActivities.length ? { activities: mergedActivities } : {}),
        ...(bgCount > 0 ? {
          backgroundTaskCount: bgCount,
          extensions: mergeBackgroundExtensions(trace.extensions ?? session?.extensions, bgTasks),
        } : {}),
        ...(goal ? { goal } : {}),
        ...(hasPastGoals ? { pastGoals } : {}),
        ...(lastEventAt ? { lastEventAt } : {}),
      };
    },
    activityOwner: id => activityOwner(titles.families().get(id)?.family),
    telemetryFamilies: () => titles.telemetryFamilies(),
    environment: (id) => ({ ...titles.environment(id), ...permissions.telemetryEnvironment() }),
    async statusProgress(id, session) {
      if (session.status !== "running") return;
      const row = await get(id);
      if (!row.file) return;
      return boundedStatusProgress(row.file, row.scope + ":status-progress", liveTrace(id), session).catch(() => undefined);
    },
    async activityDetail(id, activityId, options) {
      return readActivity(await get(id), id, activityId, options);
    },
    async activitySource(id, activityId, signal, execution) {
      const row = await get(id, { retainReadError: true });
      const session = { id:row.scope, nativeId:id, agent:"antigravity", workspace:titles.workspace(id), archived:Boolean(hidden?.has(row.scope)) };
      const detail = await readActivity(row, id, activityId, { media:!session.archived, signal, execution });
      return { session, detail };
    },
    async activityDiff(id, activityId, options = {}) {
      const key = JSON.stringify([id, activityId, options.childId ?? "", options.includeDiff === true]);
      return coalesceDiff(key, options.signal, async (sharedSignal) => {
        const row = await get(id, { retainReadError: true });
        if (!row.file || hidden?.has(row.scope)) return undefined;
        return antigravityActivityDiff(
          row.file,
          activityId,
          record => needsFullToolCalls(record) ? fullRecord(id, record).then(patch => restoreRecord(record, patch)) : record,
          { ...options, signal: sharedSignal, workspace: titles.workspace(id) }
        );
      });
    },
    async tools(id, anchor) {
      const row = await get(id);
      if (!row.file) throw new HttpError(404, "ACTIVITY_NOT_FOUND", "该会话尚无已导出的工具记录");
      const options = {
        owner: activityOwner(titles.families().get(id)?.family),
        restore: row => needsFullToolCalls(row) ? fullRecord(id, row).then(patch => restoreRecord(row, patch)) : row,
      };
      // Search owns index ingestion. Opening one turn must never wait for
      // projecting the entire transcript, even immediately after an append.
      if (indexed && readIndex.mode === "index") {
        let coordinates;
        try {
          coordinates = indexed.turn(row.scope, anchor, await statLog(row.file, { bigint: true }));
          if (coordinates) {
            const tools = await readTurnTools(row.file, "antigravity", anchor, { ...options, ...coordinates });
            if (tools.availability !== "unavailable") return tools;
          }
        } catch { /* The native transcript scan remains available. */ }
        if (coordinates) indexed.markStale(row.scope);
      }
      return readTurnTools(row.file, "antigravity", anchor, options);
    },
    async stop(id) { await get(id); return { ...cleared, effective: "queue_only", clearedQueueCount: 0 }; },
    async interrupt(id, { expectedTurnId } = {}) {
      const row = await get(id);
      if (hidden?.has(row.scope) || !useNative(id)) return { ...cleared, effective: "queue_only", clearedQueueCount: 0 };
      const interrupted = await native.interrupt(id, expectedTurnId);
      if (!interrupted) return { ...cleared, effective: "queue_only", clearedQueueCount: 0 };
      invalidateListing();
      return interrupted;
    },
    async turnActionFacts(id, selection) {
      const row = await get(id);
      if (hidden?.has(row.scope) || !useNative(id)) return { rollbackReason: "当前会话仅支持只读或未连接原生桥" };
      return native.turnActionFacts(id, selection);
    },
    async rollbackTurn(id, expectedTurnId, selection) {
      const row = await get(id);
      if (hidden?.has(row.scope) || !useNative(id)) throw new HttpError(409, "TURN_ACTION_UNAVAILABLE", "当前连接无法回滚");
      const { rollbackStepIndex, ...result } = await native.rollbackTurn(id, expectedTurnId, selection);
      if (Number.isSafeInteger(rollbackStepIndex)) {
        replyRepairs.truncateFrom(id, rollbackStepIndex);
      }
      const transcriptFile = row.file ?? await source.resolveTranscript(id).catch(() => undefined);
      if (transcriptFile) {
        const info = await statLog(transcriptFile).catch(() => undefined);
        if (info && Number.isFinite(info.size)) {
          rollbackByteCutoffs.delete(id);
          rollbackByteCutoffs.set(id, Math.max(rollbackByteCutoffs.get(id) ?? 0, info.size));
          if (rollbackByteCutoffs.size > 256) rollbackByteCutoffs.delete(rollbackByteCutoffs.keys().next().value);
        }
      }
      const keyPrefix = JSON.stringify([id]).slice(0, -1) + ",";
      for (const cacheKey of [...messagePages.keys()]) {
        if (cacheKey.startsWith(keyPrefix)) messagePages.delete(cacheKey);
      }
      indexed?.markStale(row.scope);
      invalidateListing();
      return result;
    },
    close() {
      inventory.close();
      replyRepairs.close();
      titles.close();
    },
  };
}
