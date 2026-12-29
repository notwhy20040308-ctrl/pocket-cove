import { setTimeout as sleep } from "node:timers/promises";
import { iso, message } from "../../shared/common.mjs";
import { antigravityBackgroundWait } from "../history/run-trace.mjs";
import { shortName, toolArgs } from "../history/turn-changes.mjs";
import { cascadeField, executionId, ownsNativeStep, sameNativeBoundary, inputAnchor } from "./native-step-turn.mjs";
import { plannerMeta } from "./planner-phase.mjs";

export { cascadeField, executionId } from "./native-step-turn.mjs";
const compactRunning = new Set(["RUNNING", "GENERATING"]);
const runningStep = new Set(["GENERATING", "RUNNING", "PENDING", "WAITING", "QUEUED"]);

export function isCompactControl(step) {
  const input = step?.userInput;
  const items = input?.items ?? [];
  const command = items.length === 1 ? items[0]?.slashCommand?.info : undefined;
  if (items.length && !command && items[0]?.slashCommand) return false;
  if (command) return ["SYSTEM", "SLASH_COMMAND_TYPE_SYSTEM"].includes(command.type) &&
    typeof command.name === "string" && command.name.toLowerCase() === "compact";
  const content = items.length === 1 ? items[0]?.text : !items.length ? input?.userResponse : undefined;
  return typeof content === "string" && content.trim() === "/compact";
}

export function activeCheckpoint(steps, offset, id, run) {
  const input = steps.findLastIndex(step => cascadeField(step.type) === "USER_INPUT");
  if (input < 0 || !run || executionId(steps[input]) !== run || !ownsNativeStep(steps[input], id, offset + input)) return;
  const index = steps.findLastIndex(step => cascadeField(step.type) === "CHECKPOINT");
  const step = steps[index];
  if (index <= input || index !== steps.length - 1 || executionId(step) !== run ||
      !ownsNativeStep(step, id, offset + index) ||
      !compactRunning.has(cascadeField(step.status))) return;
  return { state: "active", eventId: "ag-cp-" + (offset + index), source: "antigravity.checkpoint",
    trigger: isCompactControl(steps[input]) ? "manual" : "auto", startedAt: step.metadata?.createdAt };
}

function idleAtRevision(local, count) {
  return local?.status === "CASCADE_RUN_STATUS_IDLE" && local.not_fully_idle === 0 && local.step_count === count;
}

function extractStepError(step) {
  const err = step?.errorMessage?.error;
  if (!err || typeof err !== "object") return undefined;
  const shortError = typeof err.shortError === "string" && err.shortError.trim() ? err.shortError.trim() : undefined;
  const modelError = typeof err.modelErrorMessage === "string" && err.modelErrorMessage.trim() ? err.modelErrorMessage.trim() : undefined;
  const userError = typeof err.userErrorMessage === "string" && err.userErrorMessage.trim() ? err.userErrorMessage.trim() : undefined;
  const detail = shortError || modelError || userError;
  let reason;
  for (const raw of Array.isArray(err.rpcErrorDetails) ? err.rpcErrorDetails : []) {
    try {
      const parsed = typeof raw === "string" ? JSON.parse(raw) : raw;
      if (typeof parsed?.reason === "string" && parsed.reason.trim()) {
        reason = parsed.reason.trim();
        break;
      }
    } catch { /* ignore malformed rpc detail */ }
  }
  const code = err.errorCode != null && Number.isSafeInteger(Number(err.errorCode)) ? Number(err.errorCode) : undefined;
  const errorNumber = err.userErrorNumber != null && String(err.userErrorNumber).trim() ? String(err.userErrorNumber).trim() : undefined;
  const errorId = typeof err.errorId === "string" && err.errorId.trim() ? err.errorId.trim() : undefined;
  if (!detail && code === undefined && !reason && !errorNumber && !errorId) return undefined;
  return {
    ...(detail ? { message: detail.slice(0, 2000) } : {}),
    ...(userError && userError !== detail ? { userMessage: userError.slice(0, 500) } : {}),
    ...(code !== undefined ? { code } : {}),
    ...(reason ? { reason } : {}),
    ...(errorNumber ? { errorNumber } : {}),
    ...(errorId ? { errorId } : {}),
  };
}

function foregroundFinished(steps, executionId, completeTail, backgroundCandidate = false) {
  const sameRun = steps.filter(step => step.metadata?.executionId === executionId);
  const latestInput = sameRun.findLastIndex(step => cascadeField(step.type) === "USER_INPUT");
  const tail = sameRun.slice(latestInput + 1);
  if (!tail.length) return false;
  const latest = tail.at(-1);
  const recentAt = Date.parse(latest.metadata?.createdAt ?? latest.createdAt);
  const finalReply = completeTail && latest === steps.at(-1) && cascadeField(latest.type) === "PLANNER_RESPONSE" &&
    cascadeField(latest.status) === "DONE" && !latest.plannerResponse?.toolCalls?.length &&
    Boolean((latest.plannerResponse?.modifiedResponse || latest.plannerResponse?.response)?.trim());
  let background = false;
  let foreground = false;
  const pendingCalls = new Set();
  for (const step of tail) {
    const type = cascadeField(step.type);
    const status = cascadeField(step.status);
    if (type === "PLANNER_RESPONSE") {
      for (const call of step.plannerResponse?.toolCalls ?? []) if (call.id) pendingCalls.add(call.id);
      if (runningStep.has(status) || step === latest && step.plannerResponse?.toolCalls?.length) foreground = true;
      continue;
    }
    pendingCalls.delete(step.metadata?.toolCall?.id);
    const kind = type === "INVOKE_SUBAGENT" ? "subagent" : type === "SCHEDULE" || type === "SCHEDULE_TASK" ? "timer"
      : type === "RUN_COMMAND" ? antigravityBackgroundWait("run_command", step.runCommand ?? {})
        : antigravityBackgroundWait(shortName(step.generic?.name ?? step.toolCall?.name),
          toolArgs(step.generic?.arguments ?? step.generic?.args ?? step.toolCall?.arguments));
    if (kind && ["DONE", "WAITING"].includes(status)) background = true;
    else if (runningStep.has(status)) foreground = true;
  }
  return !foreground && !pendingCalls.size && (finalReply || (backgroundCandidate && background && Date.now() - recentAt >= 1500));
}

export function createNativeExecution(connection, readActivity, rememberReplies) {
  const { endpoint, has, invalidateSummary, lastViewCount, nativeRequest, owner, summarySnapshot, trajectories } = connection;
  const turnSnapshots = new Map();
  const terminalExecutions = new Map();
  const stepProbeCache = new Map();
  const idleProbeTtlMs = 3000;
  const runningProbeTtlMs = 1000;
  const missingProbeTtlMs = 3000;

  function observedState(id, summary) {
    const hubIdle = summary?.status === "CASCADE_RUN_STATUS_IDLE";
    const hubRunning = summary?.status === "CASCADE_RUN_STATUS_RUNNING";
    if (!hubIdle && !hubRunning) return { status: undefined, idleConfirmed: false };
    const local = readActivity(id);
    const stepCount = Number(summary.stepCount);
    const sameRevision = summary.stepCount != null && local?.step_count != null &&
      Number.isSafeInteger(stepCount) && stepCount >= 0 && Number(local.step_count) === stepCount;
    const localIdle = sameRevision && local.status === "CASCADE_RUN_STATUS_IDLE";
    // An idle foreground on the same trajectory revision can coexist with a running Hub.
    const backgroundActive = localIdle && local.not_fully_idle === 1;
    const foregroundStatus = hubIdle || backgroundActive ? "idle" : "running";
    const modifiedAt = summary?.lastModifiedTime ? iso(summary.lastModifiedTime) : undefined;
    return { status: foregroundStatus,
      ...(modifiedAt ? { at: modifiedAt } : {}),
      executionPhase: backgroundActive ? "background_waiting" : hubIdle ? "idle" : "foreground_active",
      idleConfirmed: foregroundStatus === "idle",
      backgroundCandidate: hubRunning && local?.not_fully_idle === 1,
      extensions: { foregroundStatus,
        ...(backgroundActive || (hubIdle && localIdle && local.not_fully_idle === 0) ? { backgroundActive } : {}) } };
  }

  async function recentState(id, { includeTurn = false, fresh = false, preserveReplyOrder = false } = {}) {
    if (!has(id)) return {};
    const views = await summarySnapshot(fresh ? 0 : undefined);
    const summary = owner(views, id)?.summaries?.[id];
    const view = observedState(id, summary);
    if (view.idleConfirmed && preserveReplyOrder) {
      const cached = turnSnapshots.get(id);
      const closingActive = Boolean(cached?.closing && Date.now() < cached.closing.terminalDeadline);
      const pendingTurnId = cached?.last?.activeTurnId ?? cached?.closing?.activeTurnId;
      const knownTerminal = pendingTurnId ? terminalExecutions.get(id + ":" + pendingTurnId) : undefined;
      if (knownTerminal) {
        const nextStatus = knownTerminal.outcome === "error" ? "error" : "idle";
        Object.assign(cached, {
          status: nextStatus, idleConfirmed: true, last: null, closing: undefined,
          terminalTurnId: pendingTurnId, terminalStepCount: Number(summary?.stepCount),
          extensions: view.extensions, checkedAt: Date.now(), observedAt: Date.now(),
        });
        return { ...view, status: nextStatus, idleConfirmed: true, currentTurnId: null, extensions: view.extensions };
      }
      if (cached?.last?.activeTurnId || closingActive) {
        void recentExecution(id, true, fresh, views);
        const status = cached.status ?? "running";
        return { status, idleConfirmed: false, extensions: cached.extensions,
          ...(includeTurn && { currentTurnId: cached.last?.activeTurnId ?? null }) };
      }
      if (cached?.closing) void recentExecution(id, true, fresh, views);
      if (cached?.status === "error" && cached.terminalStepCount === Number(summary.stepCount)) {
        return { ...view, status: "error", currentTurnId: null, extensions: cached.extensions };
      }
    }
    if (view.status !== "running") return view;
    const execution = await recentExecution(id, false, fresh, views);
    if (execution?.backgroundWaiting && execution.stepCount === Number(summary.stepCount)) {
      return { status: "idle", idleConfirmed: true, extensions: execution.extensions, currentTurnId: null };
    }
    const currentTurnId = includeTurn ? execution?.activeTurnId ?? null : null;
    return includeTurn ? { ...view, currentTurnId } : view;
  }

  async function executionSteps(connection, id, stepOffset, limit) {
    const tail = await nativeRequest(connection, "GetCascadeTrajectorySteps", {
      cascadeId: id, stepOffset, ...(limit === undefined ? {} : { limit }),
      disableRehydration: true, verbosity: "CLIENT_TRAJECTORY_VERBOSITY_PROD_UI",
    }, 1800);
    return Array.isArray(tail?.steps) && (tail.cascadeId == null || tail.cascadeId === id) ? tail.steps : [];
  }

  async function executionTail(connection, id, summary, count) {
    const total = Number(summary?.stepCount);
    if (!Number.isSafeInteger(total) || total < 1) return { steps: [], stepOffset: 0 };
    const stepOffset = Math.max(0, total - count);
    return { steps: await executionSteps(connection, id, stepOffset), stepOffset };
  }

  function stateFromSteps(id, steps, stepOffset) {
    if (!Array.isArray(steps) || !steps.length) return undefined;
    const stepCount = stepOffset + steps.length;
    const lastInputIdx = steps.findLastIndex(step => cascadeField(step?.type) === "USER_INPUT");
    const tail = lastInputIdx >= 0 ? steps.slice(lastInputIdx) : steps;
    const activeStep = tail.findLast(step => runningStep.has(cascadeField(step?.status)));
    const latest = tail.at(-1);
    const latestType = cascadeField(latest?.type);
    const latestStatus = cascadeField(latest?.status);
    const local = readActivity(id);
    const activeTurnId = latestExecution(tail) ?? latestExecution(steps) ?? null;
    if (activeStep) {
      const backgroundCandidate = local?.not_fully_idle === 1;
      if (activeTurnId && foregroundFinished(steps, activeTurnId, true, backgroundCandidate)) {
        return {
          status: "idle",
          executionPhase: backgroundCandidate ? "background_waiting" : "idle",
          idleConfirmed: true,
          stepCount,
          activeTurnId: null,
          currentTurnId: null,
          extensions: { foregroundStatus: "idle", ...(backgroundCandidate ? { backgroundActive: true } : {}) },
        };
      }
      return {
        status: "running",
        executionPhase: "foreground_active",
        idleConfirmed: false,
        stepCount,
        activeTurnId,
        currentTurnId: activeTurnId,
        extensions: { foregroundStatus: "running" },
      };
    }
    const terminalStatuses = new Set(["DONE", "ERROR", "CANCELED", "CANCELLED", "INTERRUPTED", "CLEARED"]);
    if (terminalStatuses.has(latestStatus)) {
      const pendingCalls = new Set();
      for (const step of tail) {
        const type = cascadeField(step?.type);
        if (type === "PLANNER_RESPONSE") {
          for (const call of step.plannerResponse?.toolCalls ?? []) if (call?.id) pendingCalls.add(call.id);
        } else {
          pendingCalls.delete(step?.metadata?.toolCall?.id);
        }
      }
      const recentAt = Date.parse(latest?.metadata?.createdAt ?? latest?.createdAt);
      const freshStep = Number.isFinite(recentAt) && Date.now() - recentAt < 60_000;
      if (freshStep && ((latestType === "USER_INPUT" && !(isCompactControl(latest) && idleAtRevision(local, stepCount))) || (latestType === "PLANNER_RESPONSE" && (pendingCalls.size > 0 || latest?.plannerResponse?.toolCalls?.length > 0)))) {
        return {
          status: "running",
          executionPhase: "foreground_active",
          idleConfirmed: false,
          stepCount,
          activeTurnId,
          currentTurnId: activeTurnId,
          extensions: { foregroundStatus: "running" },
        };
      }
      return {
        status: "idle",
        executionPhase: "idle",
        idleConfirmed: true,
        stepCount,
        activeTurnId: null,
        currentTurnId: null,
        extensions: { foregroundStatus: "idle" },
      };
    }
    return undefined;
  }

  function probeTrajectoryState(connection, id, { fresh = false } = {}) {
    const cached = stepProbeCache.get(id);
    if (!fresh && cached && cached.port === connection.httpPort && Date.now() < cached.expires) {
      return cached.value;
    }
    const entry = { port: connection.httpPort, expires: Infinity, settled: undefined };
    entry.value = (async () => {
      try {
        const localCount = Number(readActivity(id)?.step_count);
        const hint = Number.isSafeInteger(localCount) && localCount > 0 ? localCount : 0;
        let stepOffset = hint > 0 ? Math.max(0, hint - 8) : 0;
        let steps = await executionSteps(connection, id, stepOffset);
        if (!steps.length && stepOffset > 0) {
          stepOffset = 0;
          steps = await executionSteps(connection, id, 0);
        }
        const state = stateFromSteps(id, steps, stepOffset);
        entry.settled = state;
        entry.expires = Date.now() + (state?.status === "running" ? runningProbeTtlMs : state ? idleProbeTtlMs : missingProbeTtlMs);
        return state;
      } catch {
        entry.settled = undefined;
        entry.expires = Date.now() + missingProbeTtlMs;
        return undefined;
      }
    })();
    stepProbeCache.delete(id);
    stepProbeCache.set(id, entry);
    if (stepProbeCache.size > 128) stepProbeCache.delete(stepProbeCache.keys().next().value);
    return entry.value;
  }

  async function probeState(id, { includeTurn = false, fresh = false } = {}) {
    if (!has(id)) return undefined;
    const views = await summarySnapshot(fresh ? 0 : undefined);
    if (owner(views, id) || views.length !== 1) return undefined;
    const probed = await probeTrajectoryState(views[0].connection, id, { fresh });
    if (!probed) return undefined;
    const currentTurnId = includeTurn ? probed.activeTurnId ?? null : null;
    return includeTurn ? { ...probed, currentTurnId } : probed;
  }

  function cachedProbeState(id, { includeTurn = false } = {}) {
    if (!has(id) || lastViewCount() !== 1) return undefined;
    const cached = stepProbeCache.get(id);
    if (!cached || Date.now() >= cached.expires || !cached.settled) return undefined;
    const probed = cached.settled;
    const currentTurnId = includeTurn ? probed.activeTurnId ?? null : null;
    return includeTurn ? { ...probed, currentTurnId } : probed;
  }

  function latestExecution(steps) {
    return executionId(steps.findLast(step => executionId(step)));
  }
  async function confirmTerminal(connection, id, summary, steps, expected, stepOffset, lastReplyIndex, backgroundWaiting = false, aliasTurnIds = []) {
    if (!expected || latestExecution(steps) !== expected) return;
    const latestInput = steps.findLast(step => cascadeField(step.type) === "USER_INPUT");
    if (latestInput && executionId(latestInput) !== expected) return;
    if (stepOffset + steps.length !== Number(summary?.stepCount)) return;
    const lastStep = steps.at(-1);
    // An idle CASCADE can contain only the admitted USER_INPUT while the executor starts.
    // Setup errors may have no executionId and immediately follow that input.
    const lastStatus = cascadeField(lastStep?.status);
    const error = lastStatus === "ERROR" || (cascadeField(lastStep?.type) === "ERROR_MESSAGE" && lastStatus === "DONE");
    const interrupted = ["CANCELED", "CANCELLED", "INTERRUPTED", "CLEARED"].includes(lastStatus);
    const terminalReply = foregroundFinished(steps, expected, true);
    const backgroundOnly = backgroundWaiting && foregroundFinished(steps, expected, true, true);
    const replyText = step => {
      if (executionId(step) !== expected || cascadeField(step.type) !== "PLANNER_RESPONSE" ||
          cascadeField(step.status) !== "DONE" || step.plannerResponse?.toolCalls?.length) return;
      const text = step.plannerResponse?.modifiedResponse || step.plannerResponse?.response;
      if (typeof text === "string" && text.trim()) return text;
    };
    const inTurn = steps.slice(latestInput ? steps.indexOf(latestInput) + 1 : 0);
    let reply = inTurn.findLast(step => executionId(step) === expected && cascadeField(step.type) === "PLANNER_RESPONSE");
    if (!error && !interrupted && !backgroundOnly && !reply && !latestInput &&
        Number.isSafeInteger(lastReplyIndex) && lastReplyIndex < stepOffset) {
      [reply] = await executionSteps(connection, id, lastReplyIndex, 1);
    }
    const result = reply && replyText(reply);
    const emptyReply = reply === lastStep && lastStatus === "DONE" && !reply?.plannerResponse?.toolCalls?.length &&
      [reply?.plannerResponse?.modifiedResponse, reply?.plannerResponse?.response].some(text => typeof text === "string") && !result;
    const compact = isCompactControl(latestInput);
    const checkpoint = compact && latestInput === steps.at(-2) && lastStatus === "DONE" &&
      cascadeField(lastStep?.type) === "CHECKPOINT" && ownsNativeStep(lastStep, id, stepOffset + steps.length - 1);
    const idleInput = compact && latestInput === lastStep && lastStatus === "DONE" &&
      idleAtRevision(readActivity(id), stepOffset + steps.length);
    if (!error && !interrupted && !emptyReply && !backgroundOnly && !result && !checkpoint && !idleInput) return;
    const finished = snapshot => {
      const state = observedState(id, snapshot);
      return state.idleConfirmed || (snapshot?.status === "CASCADE_RUN_STATUS_RUNNING" &&
        (terminalReply || (backgroundOnly && state.backgroundCandidate)));
    };
    if (!finished(summary)) return;
    const confirmed = (await trajectories(connection))?.[id];
    if (confirmed?.stepCount == null || Number(confirmed.stepCount) !== Number(summary.stepCount) ||
      !finished(confirmed)) return;
    const outcome = error ? "error" : interrupted ? "interrupted" : "completed";
    const errorDetail = error ? extractStepError(lastStep) : undefined;
    const errorSummary = errorDetail?.message ?? lastStep.errorMessage?.error?.userErrorMessage;
    const fact = {
      turnId: expected, outcome, lastStepIndex: stepOffset + steps.length - 1,
      result: error ? errorSummary?.slice(0, 12000) : result?.slice(0, 12000),
      ...(errorDetail ? { errorDetail } : {}),
    };
    const allTurnIds = new Set([expected, ...(Array.isArray(aliasTurnIds) ? aliasTurnIds.filter(Boolean) : [])]);
    for (const tid of allTurnIds) {
      const k = id + ":" + tid;
      terminalExecutions.delete(k);
      terminalExecutions.set(k, fact);
      if (terminalExecutions.size > 256) terminalExecutions.delete(terminalExecutions.keys().next().value);
    }
    invalidateSummary?.();
    const terminalStepCount = Number(confirmed.stepCount);
    const nextStatus = outcome === "error" ? "error" : "idle";
    const confirmedView = observedState(id, confirmed);
    const snap = turnSnapshots.get(id);
    if (snap && (allTurnIds.has(snap.last?.activeTurnId) || allTurnIds.has(snap.closing?.activeTurnId) || outcome === "error")) {
      Object.assign(snap, {
        status: nextStatus, idleConfirmed: true, last: null, closing: undefined,
        terminalTurnId: expected, terminalStepCount, extensions: confirmedView.extensions,
        checkedAt: Date.now(), observedAt: Date.now(),
      });
    } else if (!snap && outcome === "error") {
      turnSnapshots.set(id, {
        checkedAt: Date.now(), observedAt: Date.now(), status: "error", idleConfirmed: true,
        last: null, closing: undefined, terminalTurnId: expected, terminalStepCount,
        extensions: confirmedView.extensions, unobserved: false, ownerPort: connection.httpPort,
        value: Promise.resolve(null),
      });
      if (turnSnapshots.size > 128) turnSnapshots.delete(turnSnapshots.keys().next().value);
    }
    return fact;
  }

  function markTerminalContinuation(id, originTurnId, fact, stepCount) {
    if (!id || !originTurnId || !fact) return;
    const k = id + ":" + originTurnId;
    terminalExecutions.delete(k);
    terminalExecutions.set(k, fact);
    if (terminalExecutions.size > 256) terminalExecutions.delete(terminalExecutions.keys().next().value);
    invalidateSummary();
    const snap = turnSnapshots.get(id);
    if (snap && (snap.last?.activeTurnId === originTurnId || snap.closing?.activeTurnId === originTurnId || fact.outcome === "error")) {
      const nextStatus = fact.outcome === "error" ? "error" : "idle";
      Object.assign(snap, {
        status: nextStatus, idleConfirmed: true, last: null, closing: undefined,
        terminalTurnId: fact.turnId ?? originTurnId,
        ...(Number.isSafeInteger(stepCount) ? { terminalStepCount: stepCount } : {}),
        checkedAt: Date.now(), observedAt: Date.now(),
      });
    }
  }
  async function plannerMessages(connection, sessionId, { steps, stepOffset }, run, terminal = false) {
    const messages = [];
    const priorPages = new Map();
    for (const [index, step] of steps.entries()) {
      const { plannerResponse, metadata, status } = step ?? {};
      if (executionId(step) !== run || !ownsNativeStep(step, sessionId, stepOffset + index) ||
          step.type !== "CORTEX_STEP_TYPE_PLANNER_RESPONSE" ||
          !(terminal ? status === "CORTEX_STEP_STATUS_DONE"
            : ["CORTEX_STEP_STATUS_GENERATING", "CORTEX_STEP_STATUS_RUNNING", "CORTEX_STEP_STATUS_DONE"].includes(status))) continue;
      const text = plannerResponse?.modifiedResponse || plannerResponse?.response;
      if (typeof text !== "string" || !text.trim()) continue;
      const trajectory = metadata.sourceTrajectoryStepInfo?.trajectoryId;
      let anchor = inputAnchor(steps, stepOffset, index, sessionId, run, trajectory);
      let end = stepOffset;
      let boundary = steps[0];
      while (anchor === undefined && end > 0) {
        const size = Math.min(end, 128), offset = end - size;
        if (!priorPages.has(offset)) {
          const page = await executionSteps(connection, sessionId, offset, size + 1).catch(() => []);
          priorPages.set(offset, page.slice(0, size + 1));
        }
        const previous = priorPages.get(offset);
        if (!ownsNativeStep(previous[size], sessionId, end) || !sameNativeBoundary(previous[size], boundary)) break;
        anchor = inputAnchor(previous, offset, size, sessionId, run, trajectory);
        boundary = previous[0];
        end = offset;
      }
      const done = status === "CORTEX_STEP_STATUS_DONE";
      const reply = message("ag-" + (stepOffset + index), "assistant", text, iso(metadata.createdAt),
        done ? "final" : "streaming", plannerMeta(plannerResponse.toolCalls?.length, done));
      if (anchor) reply.turnId = anchor;
      messages.push(reply);
    }
    return messages;
  }

  async function currentExecution(connection, id, supplied, includeMessages = true, previous) {
    const summaries = supplied ?? await trajectories(connection);
    const summary = summaries && Object.hasOwn(summaries, id) ? summaries[id] : null;
    const observed = observedState(id, summary);
    if (observed.status !== "running") return null;
    const stepCount = Number(summary.stepCount);
    const count = observed.backgroundCandidate ? 16 : 8;
    const hint = previous?.summaryStepCount === stepCount && previous.observedStepCount > stepCount
      ? previous.observedStepCount : stepCount;
    let tail = await executionTail(connection, id, { stepCount: hint }, count);
    if (!tail.steps.length && hint !== stepCount) tail = await executionTail(connection, id, summary, count);
    if ((!latestExecution(tail.steps) || tail.steps.some(step => cascadeField(step.type) === "CHECKPOINT") &&
        !tail.steps.some(step => cascadeField(step.type) === "USER_INPUT")) && tail.stepOffset > 0 && count < 32) {
      const wider = await executionTail(connection, id, { stepCount: hint }, 32).catch(() => undefined);
      if (wider?.steps.length) tail = wider;
    }
    const { steps, stepOffset } = tail;
    const observedStepCount = stepOffset + steps.length;
    const activeTurnId = latestExecution(steps);
    if (!activeTurnId) return null;
    const compaction = activeCheckpoint(steps, stepOffset, id, activeTurnId);
    if (!compaction && foregroundFinished(steps, activeTurnId, observedStepCount === stepCount, observed.backgroundCandidate)) {
      return { activeTurnId: null, backgroundWaiting: true, stepCount, messages: [],
        extensions: { foregroundStatus: "idle", ...(observed.backgroundCandidate ? { backgroundActive: true } : {}) } };
    }
    const messages = includeMessages ? await plannerMessages(connection, id, tail, activeTurnId) : [];
    return { activeTurnId, ...(compaction && { compaction }), summaryStepCount: stepCount, observedStepCount,
      replySteps: messages.map(message => Number(message.id.slice(3))),
      // The steps can already be final while an earlier inventory still says the turn is running.
      messages: observedStepCount === stepCount ? messages : messages.filter(message => message.status !== "final") };
  }

  async function activeTurn(id) {
    if (!has(id)) return null;
    try { return (await currentExecution(await endpoint(id), id, undefined, false))?.activeTurnId ?? null; }
    catch { return null; }
  }

  const ownedObservationGraceMs = 1500;
  const terminalReplayMs = 60_000;
  const terminalRetryMs = 5000;
  const trackedReplyLimit = 128;

  async function terminalSnapshot(connection, id, summary, previous, backgroundWaiting) {
    const deadline = Date.now() + terminalRetryMs;
    const tail = await executionTail(connection, id, summary, 8);
    const terminal = await confirmTerminal(connection, id, summary, tail.steps, previous.activeTurnId,
      tail.stepOffset, previous.replySteps?.at(-1), backgroundWaiting);
    if (!terminal) return;
    const earlier = [];
    const offsets = terminal.outcome === "completed" && terminal.result
      ? (previous.replySteps ?? []).filter(step => step < tail.stepOffset) : [];
    for (let index = 0; index < offsets.length; index += 8) {
      if (Date.now() >= deadline) return;
      const group = await Promise.all(offsets.slice(index, index + 8).map(async stepOffset => {
        const rows = await executionSteps(connection, id, stepOffset, 1);
        return plannerMessages(connection, id, { steps: rows.slice(0, 1), stepOffset }, terminal.turnId, true);
      }));
      earlier.push(...group.flat());
    }
    return { terminalTurnId: terminal.turnId, status: terminal.outcome === "error" ? "error" : "idle",
      terminalMessages: [...earlier, ...await plannerMessages(connection, id, tail, terminal.turnId, true)],
      terminalStepCount: Number(summary.stepCount),
      terminalMessageExpires: Date.now() + terminalReplayMs };
  }

  function expireObservation(pending, confirmedAbsent = false) {
    if (!pending.status || confirmedAbsent || Date.now() - pending.observedAt >= ownedObservationGraceMs) {
      Object.assign(pending, { unobserved: true, status: undefined, last: null, extensions: undefined,
        idleConfirmed: false, terminalTurnId: undefined, terminalMessages: undefined });
    }
    return null;
  }

  function recentExecution(id, streaming = false, fresh = false, inventory) {
    if (!has(id)) return null;
    let cached = turnSnapshots.get(id);
    const delay = !streaming ? 800 : cached?.last?.activeTurnId ? 175 : 250;
    if (!cached || (fresh && Number.isFinite(cached.checkedAt)) || Date.now() - cached.checkedAt >= delay) {
      const pending = { checkedAt: Infinity, last: cached?.last, closing: cached?.closing, status: cached?.status,
        idleConfirmed: cached?.idleConfirmed, extensions: cached?.extensions, terminalTurnId: cached?.terminalTurnId,
        terminalMessages: cached?.terminalMessageExpires > Date.now() ? cached.terminalMessages : undefined,
        terminalMessageExpires: cached?.terminalMessageExpires, terminalStepCount: cached?.terminalStepCount,
        unobserved: cached?.unobserved, ownerPort: cached?.ownerPort, observedAt: cached?.observedAt,
        // Keep native step reads responsive while discovery uses the shared inventory cadence.
        value: (inventory ? Promise.resolve(inventory) : summarySnapshot(fresh ? 0 : undefined)).then(async (views) => {
          const view = owner(views, id);
          let summary = view?.summaries?.[id];
          let observed = observedState(id, summary);
          if (turnSnapshots.get(id) !== pending) return null;
          if (!observed.status) {
            const former = views.find(({ connection }) => connection.httpPort === pending.ownerPort);
            return expireObservation(pending, Boolean(former?.summaries && !Object.hasOwn(former.summaries, id)));
          }
          let execution;
          if (observed.status === "running") {
            try {
              const previous = pending.ownerPort === view.connection.httpPort ? pending.last : undefined;
              execution = await currentExecution(view.connection, id, view.summaries, true, previous);
            } catch (error) {
              if (!streaming || !pending.last?.activeTurnId || turnSnapshots.get(id) !== pending) throw error;
              // When the summary predates a slow final write, check the native state before expiring the live turn.
              const recovered = owner(await summarySnapshot(0), id);
              if (recovered?.connection.httpPort !== view.connection.httpPort) throw error;
              summary = recovered.summaries?.[id];
              observed = observedState(id, summary);
              if (!observed.idleConfirmed) throw error;
            }
          }
          if (turnSnapshots.get(id) !== pending) return null;
          if (observed.idleConfirmed || execution?.backgroundWaiting) {
            const closing = pending.closing ?? (pending.last?.activeTurnId
              ? { ...pending.last, terminalDeadline: Date.now() + terminalRetryMs } : undefined);
            const backgroundWaiting = (execution?.extensions ?? observed.extensions)?.backgroundActive === true;
            const confirmed = closing && await terminalSnapshot(view.connection, id, summary, closing, backgroundWaiting).catch(() => undefined);
            if (turnSnapshots.get(id) !== pending) return null;
            const observedAt = Date.now();
            if (closing && !confirmed && observedAt < closing.terminalDeadline) {
              Object.assign(pending, { status: "running", idleConfirmed: false,
                last: closing, closing, unobserved: false, ownerPort: view.connection.httpPort, observedAt });
              return pending.last;
            }
            if (confirmed) rememberReplies(id, confirmed.terminalMessages);
            const sameRevision = pending.ownerPort === view.connection.httpPort &&
              pending.terminalStepCount === Number(summary.stepCount);
            const status = confirmed?.status ?? (sameRevision && pending.status === "error" ? "error" : "idle");
            Object.assign(pending, { status, idleConfirmed: true,
              extensions: execution?.extensions ?? observed.extensions,
              last: execution, closing: undefined, unobserved: false, ownerPort: view.connection.httpPort, observedAt,
              ...confirmed });
            return execution;
          }
          if (execution?.activeTurnId) {
            const earlier = pending.last?.activeTurnId === execution.activeTurnId ? pending.last.replySteps ?? [] : [];
            execution.replySteps = [...new Set([...earlier, ...execution.replySteps])].slice(-trackedReplyLimit);
            const reported = new Set(pending.last?.activeTurnId === execution.activeTurnId ? pending.last.finalReplyIds : []);
            const finalReplies = execution.messages.filter(message => message.status === "final" && !reported.has(message.id));
            rememberReplies(id, finalReplies);
            execution.finalReplyIds = [...reported, ...finalReplies.map(message => message.id)].slice(-trackedReplyLimit);
          }
          Object.assign(pending, { status: observed.status,
            idleConfirmed: observed.idleConfirmed, last: execution, closing: undefined,
            extensions: observed.extensions,
            terminalTurnId: undefined, terminalMessages: undefined, unobserved: false, ownerPort: view.connection.httpPort, observedAt: Date.now() });
          return execution;
        }).catch(() => expireObservation(pending)).finally(() => { pending.checkedAt = Date.now(); }) };
      turnSnapshots.delete(id);
      turnSnapshots.set(id, pending);
      if (turnSnapshots.size > 128) turnSnapshots.delete(turnSnapshots.keys().next().value);
      cached = pending;
    }
    return cached.value;
  }

  async function pollExecution(id, started, events = []) {
    if (started) {
      invalidateTurn(id);
      invalidateSummary();
    }
    // A final transcript row can precede the native idle signal. On the
    // following poll, check the owner once without reusing the old summary.
    const refresh = recentExecution(id, true, turnSnapshots.get(id)?.refreshAfterReply === true);
    // Give the active turn's terminal update a chance to reach this frame.
    const pending = turnSnapshots.get(id);
    if (pending?.last?.activeTurnId && pending.checkedAt === Infinity) {
      await Promise.race([refresh, sleep(25, undefined, { ref: false })]);
    }
    const cached = turnSnapshots.get(id);
    if (cached?.last?.activeTurnId && events.some(event =>
      !event.correction && event.message?.role === "assistant" && event.message.status === "final")) {
      cached.refreshAfterReply = true;
    }
    return { status: cached?.status, turnId: cached?.last?.activeTurnId,
      terminalTurnId: cached?.terminalTurnId,
      terminalMessages: cached?.terminalMessageExpires > Date.now() ? cached.terminalMessages : undefined,
      idleConfirmed: !started && cached?.idleConfirmed === true,
      extensions: cached?.extensions, unobserved: cached?.unobserved === true };
  }

  function watch(id) {
    if (!has(id)) return;
    return {
      snapshot() {
        const recent = turnSnapshots.get(id)?.last;
        return { activeTurnId: recent?.activeTurnId, ...(recent?.compaction && { compaction: recent.compaction }), messages: recent?.messages ?? [], tools: [] };
      },
      close() {},
    };
  }

  function invalidateStepProbe(id) {
    stepProbeCache.delete(id);
  }

  function invalidateTurn(id) {
    turnSnapshots.delete(id);
    invalidateStepProbe(id);
  }

  return {
    activeTurn, recentState, probeState, cachedProbeState, watch, pollExecution,
    observedState, currentExecution, probeTrajectoryState, executionSteps, executionTail,
    confirmTerminal, invalidateTurn, invalidateStepProbe, markTerminalContinuation,
    terminalExecution: (id, turnId) => terminalExecutions.get(id + ":" + turnId),
  };
}
