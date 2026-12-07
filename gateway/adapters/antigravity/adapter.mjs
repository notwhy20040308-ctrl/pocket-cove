import { questionAnswerLookup } from "./question-answer.mjs";
import { queuedStartState } from "../../contracts/session-commands.mjs";
import { assignmentMessage, processMessage, stepCaption, subagentAssignments } from "./subagent-dispatch.mjs";
import { constants } from "node:fs";
import { access, readdir, stat } from "node:fs/promises";
import { dirname, join } from "node:path";
import { HttpError, createInFlightCoalescer, iso, message, summarize } from "../../shared/common.mjs";
import { firstPrompt, logChanges, logPage, logRecentRecords, validateLogCursor } from "../history/log-feed.mjs";
import { antigravityActivityDetail, antigravityActivityDiff } from "../history/activity-detail.mjs";
import { mediaRecords } from "../history/media-record.mjs";
import { toolActivity } from "../history/tool-activity.mjs";
import { toolDisplay } from "../history/tool-display.mjs";
import { antigravitySessionGoalHistoryLog, antigravityToolResult, antigravityTrace, foldTurn, progressLog } from "../history/run-trace.mjs";
import { readTurnTools } from "../history/tool-trace.mjs";
import { boundedStatusProgress } from "../history/status-progress.mjs";
import { cleared, missing, nativeId, registeredBridge, staleRunning, toolName } from "../shared/desktop.mjs";
import { antigravityAgentApi, antigravityUserBody, pocketAntigravityInput } from "./native.mjs";
import { antigravityPermissions } from "./permissions.mjs";
import { antigravitySessionCommands } from "./session-commands.mjs";
import { antigravityTitles } from "./titles.mjs";
import { plannerMeta } from "./planner-phase.mjs";
import { nativeHistory, isNativeCursor, restoreCachedPhases } from "./native-history.mjs";
import { antigravityReplyRepairs } from "./reply-repairs.mjs";
import { antigravityTrajectorySource, snapshotStamp } from "./trajectory-source.mjs";
import { checkHistoryCapacity, compactRecordAt, eventOffset, fullTranscriptReader, needsFullContent, needsFullMedia, needsFullToolCalls, repairFingerprint, transcriptCursor, withPendingSteps } from "./full-transcript.mjs";
import { antigravityUserImages } from "./input-media.mjs";
import { activityOwner, running } from "../../application/run-progress.mjs";
import { matchesSessionFamily } from "../../contracts/session-family.mjs";

import { incompleteMediaSource, nativeUserImageSlots } from "../../contracts/rich-media-source.mjs";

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

function antigravityRecord(record, offset, decorate, child) {
  if (child?.dispatch && record?.step_index === 0 && record.type === "SYSTEM_MESSAGE" && record.source === "SYSTEM" &&
      record.status === "DONE") {
    const task = assignmentMessage(child.dispatch, record.created_at);
    if (task) return { message: task, status: "running" };
  }
  const status = transcriptStatus(record);
  const pocket = pocketAntigravityInput(record);
  if (pocket) {
    const media = decorate?.(pocket.text, pocket.reference);
    const nativeImages = !media ? antigravityUserImages(record) : [];
    return {
      message: {
        ...message("ag-" + record.step_index, "user", media?.text ?? pocket.text, iso(record.created_at)),
        reference: pocket.reference,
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
      ...(assistant && (activities || needsFullToolCalls(record)) ? { [incompleteMediaSource]: true } : {}),
      ...(media ? { attachments: media.attachments } : {}),
      ...(userImages.length ? { [nativeUserImageSlots]: userImages } : {}),
    },
    status, activities
  };
}

function statusRecord(record) {
  const status = transcriptStatus(record);
  if (status) return { message: { status, at: iso(record.created_at) } };
}

export function antigravityAdapter(config, files, hidden, modelProfiles, source = antigravityTrajectorySource(config)) {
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
  const recordFor = (id, scope, { full = true, pending, terminalActivity, confirmExport = true, child, questions } = {}) => {
    const decorate = files && ((text, reference) => files.desktop(scope, text, reference));
    return (record, offset) => {
      const project = value => antigravityRecord(value, offset, decorate, child);
      const result = terminalActivity && antigravityToolResult(record);
      const generic = questions && record?.type === "GENERIC" && Number.isSafeInteger(record.step_index);
      const terminal = result?.state === "returned" || result?.state === "failed";
      if (generic || terminal) {
        return { async resolve() {
          const message = generic ? await questions.read(record) : undefined;
          const activity = terminal ? await terminalActivity(result, offset) : undefined;
          if (message || activity) return { ...(message && { message }), ...(activity && { activities: [activity] }) };
        } };
      }
      if (!full) return project(record);
      if (!needsFullContent(record) && !needsFullToolCalls(record) && !needsFullMedia(record)) {
        const entry = project(record);
        if (confirmExport && record.content?.trim?.() && entry?.message?.role === "assistant") replyRepairs.confirmExport(id, entry.message);
        return entry;
      }
      return { async resolve() {
        const patch = await fullRecord(id, record);
        const provisional = needsFullContent(record) && patch?.content === undefined;
        if (provisional) pending?.push(offset);
        const entry = project(restoreRecord(record, patch));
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
    async prepareSteer(id, expectedTurnId) {
      await get(id);
      return native.prepareSteer(id, expectedTurnId);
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
        ? { at: signal.at, ...(signal.goalCompleted ? { goalCompleted: true } : {}) }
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
  const companionRevision = async id => source.resolveFullTranscript(id).then(file => stat(file)).then(snapshotStamp).catch(() => undefined);
  const readSessionGoalHistory = (row, id) => row?.file
    ? sessionGoalSource(row.file, row.scope + ":goal", {
      resolveFull: record => fullRecord(id, record),
      companionRevision: () => companionRevision(id),
    })
    : Promise.resolve({ goal: undefined, pastGoals: [] });
  let listing, familyCounts;
  function invalidateListing() { listing = undefined; }
  function recordDirectoryStatus(id, status) {
    if (!listing || status === undefined) return;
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

  async function readStatus(id, { row, preview, fresh = false, includeTurn = false, probe = false, child = titles.families().get(id) } = {}) {
    // The family store can confirm termination while the native owner or transcript still reports work.
    if (child?.killed) return { status: "idle", currentTurnId: null, killed: true };
    const observed = useNative(id) ? await native.recentState(id, { includeTurn, fresh }) : {};
    const status = observed.status ?? childSummaryStatus(child);
    if (status !== undefined) return { ...observed, status };
    row ??= await get(id).catch(() => undefined);
    const state = row && await readTranscriptState(row, id, child ? undefined : preview);
    const fallbackStatus = displayedStatus(state?.status, row?.updatedAt);
    if (useNative(id) && (fallbackStatus === "unknown" || fallbackStatus === "running")) {
      const probed = probe
        ? await native.probeState(id, { includeTurn, fresh })
        : native.cachedProbeState(id, { includeTurn });
      if (probed?.status !== undefined) return probed;
    }
    return { status: fallbackStatus, at: state?.at };
  }

  async function activeChildren(children) {
    let count = 0;
    for (let i = 0; i < children.length; i += 6) {
      const states = await Promise.all(children.slice(i, i + 6).map(child =>
        readStatus(child.id, { child }).catch(() => undefined)));
      count += states.filter(state => state?.status === "running").length;
    }
    return count;
  }
  async function visibleFamily(id) {
    const families = titles.families();
    const child = families.get(id);
    if (child) {
      const dispatch = await findAssignment(id, child.family);
      const role = dispatch?.role;
      return role ? { ...child.family, subagentRole: role, subagentMeta: { ...child.family.subagentMeta, role } } : child.family;
    }
    if (familyCounts?.families !== families) {
      const groups = new Map();
      for (const [id, { family, status, killed }] of families) {
        const parent = family.parentSessionId;
        if (!parent || hidden?.has("antigravity:" + id)) continue;
        if (!groups.has(parent)) groups.set(parent, []);
        groups.get(parent).push({ id, status, killed });
      }
      familyCounts = { families, groups, active: new Map() };
    }
    const children = familyCounts.groups.get("antigravity:" + id);
    let active = familyCounts.active.get(id);
    if (children && !active) {
      const { active: pending } = familyCounts;
      active = activeChildren(children).finally(() => pending.delete(id));
      pending.set(id, active);
    }
    return { sessionKind: "primary", subagentCount: children?.length ?? 0,
      activeSubagentCount: (await active) ?? 0 };
  }
  async function get(id, retainReadError = false) {
    if (!nativeId.test(id)) throw missing();
    const scope = "antigravity:" + id;
    const file = await source.resolveTranscript(id).catch(error => {
      if (error.code !== "ENOENT") throw retainReadError ? error : missing();
    });
    const exported = file && await stat(file);
    if (exported?.size) return { file, scope, updatedAt: exported.mtime.toISOString() };
    const database = await source.resolveNative(id).catch(error => {
      if (error.code !== "ENOENT") throw retainReadError ? error : missing();
    });
    if (database) return { database, scope, updatedAt: iso(Math.max(...(await source.nativeStats(id)).map(s => s?.mtimeMs ?? 0))) };
    if (exported) return { file, scope, updatedAt: exported.mtime.toISOString() };
    const summary = native.hasRegistered(id) && await native.sessionInfo(id);
    if (summary) return { scope, updatedAt: iso(summary.lastModifiedTime) };
    throw missing();
  }
  const readProgress = (row, id) => progressSource(row.file, row.scope + ":progress", {
    parse: liveTrace(id), companionRevision: () => companionRevision(id),
  });
  async function readTranscriptState(row, id, preview) {
    if (!row.file) {
      const item = nativeHistory(row.database, id, { limit: 1, userBody: antigravityUserBody, child: await childContext(id), includeQuestions: false }).messages.at(-1);
      if (item?.meta?.phase === "commentary") return { status: "running" };
      return { status: item?.kind === "notice" ? "error" : item?.role === "assistant" ? "idle" : "unknown" };
    }
    const state = preview ?? (await logPage(row.file, row.scope + ":status", statusRecord, null, 1, statusBudget)).messages.at(-1);
    if (state?.status !== "idle" || staleRunning(Date.parse(row.updatedAt))) return state;
    const progress = await readProgress(row, id).catch(() => undefined);
    return progress?.turn?.hasForegroundWork() ? { ...state, status: "running" } : state;
  }
  async function project(id, updatedAt, result, file) {
    const family = await visibleFamily(id);
    const platformTitle = family.subagentMeta?.role || titles.read(id) || family.subagentMeta?.nickname;
    const cleanedFirstPrompt = platformTitle || !file ? "" : await firstPrompt(file, antigravityRecord).catch(() => "");
    const preview = result.messages.at(-1)?.text ?? "";
    return {
      ...summarize("antigravity", id, "Antigravity · " + id.slice(0, 8), updatedAt,
        { preview: preview.replace(/\s+/g, " "),
          writable: bridge.has(id) || native.hasRegistered(id) || (!!file && useNative(id)),
          status: result.status ?? "unknown" }),
      ...family, workspace: titles.workspace(id), platformTitle, cleanedFirstPrompt, modelSettings: useNative(id), acceptsRunningQueue: acceptsRunningQueue(id),
      slashCatalogProfile: useNative(id) ? modelProfiles?.read(id)?.profile : undefined,
      ...(config.antigravityUsageSnapshot !== null ? { accountRef: "antigravity:local", sessionContext: true } : {})
    };
  }
  async function describe(id, { fresh = false } = {}) {
    const row = await get(id);
    const nativeSession = useNative(id);
    const [state, goalHistory] = await Promise.all([
      readStatus(id, { row, includeTurn: true, fresh, probe: true }),
      readSessionGoalHistory(row, id).catch(() => ({ goal: undefined, pastGoals: [] })),
    ]);
    const goal = goalHistory?.goal;
    const pastGoals = goalHistory?.pastGoals;
    const { status, killed, currentTurnId = null } = state;
    const archived = Boolean(hidden?.has(row.scope));
    const family = await visibleFamily(id);
    const title = family.subagentMeta?.role || titles.read(id) || family.subagentMeta?.nickname;
    const model = nativeSession ? modelProfiles?.read(id)?.profile ?? undefined : undefined;
    recordDirectoryStatus(id, status);
    return {
      ...summarize("antigravity", id, "Antigravity · " + id.slice(0, 8), row.updatedAt,
        { writable: !archived && (bridge.has(id) || nativeSession), status }),
      ...family, platformTitle: title, workspace: titles.workspace(id), archived, extensions: statusExtensions(family, state.extensions),
      acceptsRunningQueue: acceptsRunningQueue(id),
      model, slashCatalogProfile: model,
      ...(goal ? { goal } : {}),
      ...(pastGoals?.length ? { pastGoals } : {}),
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
      extensions: null, acceptsRunningQueue: false, steerSupported: false,
      idleQueueStart: false, immediateIdle: false, canInterruptTurn: false };
  }

  async function cachedPhases(id, replies) {
    if (replies.every(reply => reply.meta?.phase)) return replies;
    const file = await source.resolveNative(id).catch(() => undefined);
    // A locked or older native database must not hide a previously readable cached reply.
    try { return restoreCachedPhases(file, id, replies); } catch { return replies; }
  }
  async function page(id, before, limit, budget) {
    const row = await get(id);
    const pending = [];
    const child = await childContext(id);
    const replyPage = /^agy-reply:(\d{1,15}):([a-f0-9]{16}\.\d+)$/.exec(before);
    const fileBefore = replyPage?.[2] ?? before;
    if (row.file && isNativeCursor(before)) throw new HttpError(410, "CURSOR_EXPIRED", "反重力历史已导出，请刷新会话");
    let parsed;
    if (row.file) {
      const questions = budget === undefined ? questionAnswerLookup(source.resolveNative, id) : undefined;
      try {
        parsed = await logPage(row.file, row.scope, recordFor(id, row.scope, { full: budget === undefined, pending, child, questions }),
          fileBefore, limit, budget, { captureOffsets: budget === undefined,
            mediaPage: budget === undefined ? (info, start) => mediaRecord.page(row.file, info, start) : undefined });
      } finally { questions?.close(); }
      const collapsed = collapseRolledBackMessages(parsed.messages, parsed.messageOffsets);
      parsed.messages = collapsed.messages;
      if (collapsed.offsets) parsed.messageOffsets = collapsed.offsets;
    } else {
      parsed = nativeHistory(row.database, id, { before, limit, userBody: antigravityUserBody, child });
    }
    if (!before && !parsed.messages.length && !parsed.nextBefore && child?.dispatch) {
      const task = assignmentMessage(child.dispatch, row.updatedAt);
      if (task) parsed.messages.push(task);
    }
    const shown = new Set(parsed.messageOffsets);
    if (row.file) parsed.latestEventId = withPendingSteps(parsed.latestEventId, pending.filter(offset => shown.has(offset)));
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
    const tailStep = Number(/^ag-(\d+)$/.exec(parsed.messages.at(-1)?.id)?.[1] ?? -1);
    const unexportedMessages = row.file && nativeSession && (before == null || replyPage) && budget === undefined
      ? await cachedPhases(id, replyRepairs.latest(id, tailStep, replyPage ? Number(replyPage[1]) : undefined)) : [];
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
    // Historical pages still report the current session status.
    const preview = before == null && budget === statusBudget && parsed.status ? { status: parsed.status } : undefined;
    const [{ status, killed, idleConfirmed, extensions, currentTurnId = null }, goalHistory] = await Promise.all([
      readStatus(id, { row, preview, includeTurn: true, probe: budget === undefined }),
      before == null && budget === undefined
        ? readSessionGoalHistory(row, id).catch(() => ({ goal: undefined, pastGoals: [] }))
        : Promise.resolve({ goal: undefined, pastGoals: [] }),
    ]);
    const goal = goalHistory?.goal;
    const pastGoals = goalHistory?.pastGoals;
    recordDirectoryStatus(id, status);
    const session = await project(id, row.updatedAt, { ...parsed, status }, row.file);
    return { ...parsed, status, unexportedMessages, session: {
      ...session, extensions: statusExtensions(session, extensions), writable: session.writable && !hidden?.has(row.scope),
      idleQueueStart: !killed && queuedStartState(status, currentTurnId),
      ...(goal ? { goal } : {}),
      ...(pastGoals?.length ? { pastGoals } : {}),
      ...(extensions?.backgroundActive ? { runHeadline: "后台任务进行中" } : {}),
      ...(nativeSession ? {
        steerSupported: !killed, currentTurnId, immediateIdle: idleConfirmed && !currentTurnId,
        canInterruptTurn: Boolean(!hidden?.has(row.scope) && status === "running" && currentTurnId),
      } : {}),
    } };
  }
  async function list(limit, query) {
    if (!listing || Date.now() >= listing.expires) {
      listing = {
        expires: Date.now() + listingWindowMs, statuses: new Map(), value: (async () => {
          const dirs = await readdir(config.antigravityBrain, { withFileTypes: true }).catch(error => {
            if (error.code === "ENOENT") return [];
            throw error;
          });
          const entries = [...new Set([...dirs.filter(entry => entry.isDirectory()).map(entry => entry.name),
            ...native.registeredIds()])].filter(id => nativeId.test(id));
          const records = [];
          for (let i = 0; i < entries.length; i += 32) {
            const batch = await Promise.all(entries.slice(i, i + 32).map(async name => {
              const exported = await stat(source.transcript(name)).catch(() => undefined);
              if (exported?.size) return { id: name, date: exported.mtimeMs };
              const [database, wal] = await source.nativeStats(name);
              if (database?.isFile()) return { id: name, date: Math.max(database.mtimeMs, wal?.mtimeMs ?? 0) };
              if (exported?.isFile()) return { id: name, date: exported.mtimeMs };
              const creating = native.hasRegistered(name) && await native.sessionInfo(name);
              return creating ? { id: name, date: Date.parse(creating.lastModifiedTime) || 0 } : null;
            }));
            records.push(...batch.filter(Boolean));
          }
          return records.sort((a, b) => b.date - a.date);
        })()
      };
    }
    try {
      const families = titles.families();
      const rows = (await listing.value)
        .filter(({ id }) => !hidden?.has("antigravity:" + id) && matchesSessionFamily(families.get(id)?.family, query))
        .slice(0, limit);
      const results = [];
      // A short tail preview per selected session, with bounded file concurrency.
      for (let i = 0; i < rows.length; i += 6) {
        results.push(...await Promise.all(rows.slice(i, i + 6).map(async ({ id, date }) => {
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
    modelLabels: native.modelLabels,
    pendingInteractions: native.pendingInteractions,
    turnControl, modelSettings: { supports: useNative, read: native.readModelSettings, write: native.writeModelSettings,
      deliveryProfile: native.deliveryProfile },
    async health() {
      await access(config.antigravityBrain, constants.R_OK);
      return { ready: true, detail: (config.antigravityBridge || config.antigravityAgentApi) ? "会话原件可读，本机会话使用投递桥" : "会话原件可读，投递桥尚未接入" };
    },
    async pinnedSessions() {
      const ids = await native.pinnedIds(titles.pinnedIds());
      return [...ids].map(id => "antigravity:" + id);
    },
    list, listSubagents: list, page, describe, directoryMember: describe, acceptsRunningQueue,
    historyDeliveryReferences: true,
    async mediaSource(id, messageId, signal) {
      const row = await get(id, true);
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
      const result = recordFor(id, row.scope, { confirmExport:false })(record, offset);
      const entry = result?.resolve ? await result.resolve() : result;
      if (entry?.provisional && useNative(id)) {
        const text = replyRepairs.read(id, messageId);
        if (text !== undefined) return { session, message:{ ...entry.message, text } };
      }
      return { session, message:entry?.message, provisional:entry?.provisional };
    },
    queuedInputs: id => useNative(id) ? native.queuedInputs(id) : [],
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
      return hidden.archive("antigravity:" + id);
    },
    async unarchive(id) {
      if (!nativeId.test(id)) throw missing();
      if (!hidden) throw new HttpError(501, "ARCHIVE_UNAVAILABLE", "当前网关未启用隐藏归档存储");
      listing = familyCounts = undefined;
      return hidden.unarchive("antigravity:" + id);
    },
    async validateCursor(id, after) {
      const row = await get(id);
      if (!row.file) return nativeHistory(row.database, id, { after, validateOnly: true });
      if (isNativeCursor(after)) throw new HttpError(410, "CURSOR_EXPIRED", "反重力历史已导出，请刷新会话");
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
        const live = useNative(id) ? await native.pollExecution(id, started) : {};
        let probed;
        if (!state && !started && live.unobserved && !live.status && useNative(id)) {
          const fallback = displayedStatus((await readTranscriptState(row, id))?.status, row.updatedAt);
          if (fallback === "unknown" || fallback === "running") {
            probed = await native.probeState(id, { includeTurn: true });
          }
        }
        const status = state?.status ?? live.status ?? probed?.status ?? (started ? "running" : undefined);
        const turnId = state && status !== "running" ? null : live.turnId ?? probed?.currentTurnId ?? null;
        const idleConfirmed = live.idleConfirmed || probed?.idleConfirmed === true;
        if (state) recordDirectoryStatus(id, status);
        return { ...result, ...family, status, currentTurnId: turnId, extensions: statusExtensions(family, state?.extensions ?? live.extensions ?? probed?.extensions),
          acceptsRunningQueue: false, steerSupported: useNative(id),
          ...(status ? { idleQueueStart: queuedStartState(status, turnId) } : {}),
          immediateIdle: idleConfirmed && !turnId, canInterruptTurn: status === "running" && Boolean(turnId),
          ...(live.terminalTurnId ? { turnEnded: true, terminalTurnId: live.terminalTurnId, terminalMessages: live.terminalMessages } : {}) };
      }
      if (isNativeCursor(after)) throw new HttpError(410, "CURSOR_EXPIRED", "反重力历史已导出，请刷新会话");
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
      let result;
      try {
        result = await logChanges(row.file, row.scope, recordFor(id, row.scope, { pending, terminalActivity, child, questions }), base);
      } finally { questions.close(); }
      // Repair earlier messages with the same native ID. The resume token carries any outstanding offsets.
      const repairs = [];
      const project = recordFor(id, row.scope, { full: false, child });
      async function restore(positions, correction, hasFull) {
        for (const offset of [...positions]) {
          const record = await compactRecordAt(row.file, offset, eventOffset(base));
          if (!needsFullContent(record)) { positions.splice(positions.indexOf(offset), 1); continue; }
          const patch = hasFull ? await fullRecord(id, record) : undefined;
          const event = project(restoreRecord(record, patch), offset);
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
      result.next = withPendingSteps(result.next, [...offsets, ...pending], history, registrations);
      const family = await visibleFamily(id);
      Object.assign(result, family, { acceptsRunningQueue: acceptsRunningQueue(id) });
      const state = identity && await readStatus(id, { row, child: identity });
      if (state?.killed) return endedChildBatch(id, result, family, state);
      if (!useNative(id)) {
        const observed = state || result.next === base ? undefined : (await readTranscriptState(row, id))?.status ?? result.status;
        const status = state?.status ?? (observed && displayedStatus(observed, row.updatedAt));
        recordDirectoryStatus(id, status);
        return { ...result, status, steerSupported: false, extensions: statusExtensions(family),
          ...(status ? { idleQueueStart: queuedStartState(status) } : {}) };
      }
      const started = result.events.some(event => !event.correction && event.message?.role === "user" && event.message.kind !== "question_answer");
      const live = await native.pollExecution(id, started);
      let transcriptStatus = state ? undefined : live.unobserved ? displayedStatus((await readTranscriptState(row, id))?.status, row.updatedAt)
        : result.status === "running" ? "running" : undefined;
      let probed;
      if (!state && !started && live.unobserved && !live.status && (transcriptStatus === "unknown" || transcriptStatus === "running")) {
        probed = await native.probeState(id, { includeTurn: true });
        if (probed?.status) transcriptStatus = probed.status;
      }
      const status = state?.status ?? (started ? "running" : live.status ?? transcriptStatus);
      const turnId = state && status !== "running" ? null : live.turnId ?? probed?.currentTurnId ?? null;
      const idleConfirmed = live.idleConfirmed || probed?.idleConfirmed === true;
      recordDirectoryStatus(id, status);
      return { ...result, status, currentTurnId: turnId, extensions: statusExtensions(family, state?.extensions ?? live.extensions ?? probed?.extensions) ?? null,
        ...(live.terminalTurnId && !started ? { turnEnded: true, terminalTurnId: live.terminalTurnId,
          terminalMessages: live.terminalMessages } : {}),
        steerSupported: true, immediateIdle: idleConfirmed && !turnId,
        canInterruptTurn: Boolean(status === "running" && turnId),
        ...(status ? { idleQueueStart: queuedStartState(status, turnId) } : {}) };
    },
    async progress(id, session) {
      const row = await get(id);
      if (!row.file) return;
      const [progressState, goalHistory] = await Promise.all([
        readProgress(row, id),
        readSessionGoalHistory(row, id).catch(() => ({ goal: undefined, pastGoals: [] })),
      ]);
      const sessionGoal = goalHistory?.goal;
      const pastGoals = goalHistory?.pastGoals;
      const hasPastGoals = Boolean(pastGoals?.length);
      const trace = progressState.turn?.snapshot();
      const goal = sessionGoal ?? trace?.goal;
      const lastEventAt = [trace?.lastEventAt, sessionGoal?.updatedAt, pastGoals?.[0]?.completedAt].filter(Boolean).sort().at(-1);
      if (!trace || trace.ended) {
        return goal || hasPastGoals ? {
          ...(goal ? { goal } : {}),
          ...(hasPastGoals ? { pastGoals } : {}),
          ...(lastEventAt ? { lastEventAt } : {}),
        } : undefined;
      }
      if (session && !running(session) && !session.extensions?.backgroundActive) {
        return goal || hasPastGoals ? {
          turnId: trace.turnId,
          turnStartedAt: trace.turnStartedAt,
          ...(lastEventAt ? { lastEventAt } : {}),
          ...(goal ? { goal } : {}),
          ...(hasPastGoals ? { pastGoals } : {}),
        } : undefined;
      }
      return {
        ...trace,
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
    async activityDetail(id, activityId) {
      return readActivity(await get(id), id, activityId);
    },
    async activitySource(id, activityId, signal) {
      const row = await get(id, true);
      const session = { id:row.scope, nativeId:id, agent:"antigravity", workspace:titles.workspace(id), archived:Boolean(hidden?.has(row.scope)) };
      const detail = await readActivity(row, id, activityId, { media:!session.archived, signal });
      return { session, detail };
    },
    async activityDiff(id, activityId, options = {}) {
      const key = JSON.stringify([id, activityId, options.childId ?? "", options.includeDiff === true]);
      return coalesceDiff(key, options.signal, async (sharedSignal) => {
        const row = await get(id, true);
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
      return readTurnTools(row.file, "antigravity", anchor, {
        owner: activityOwner(titles.families().get(id)?.family),
        restore: row => needsFullToolCalls(row) ? fullRecord(id, row).then(patch => restoreRecord(row, patch)) : row,
      });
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
    close() {
      replyRepairs.close();
      titles.close();
    },
  };
}
