import { sha } from "../../shared/common.mjs";
import { codexWaitTimer } from "../codex/wait-timers.mjs";
import { mergeScheduleCandidates, scheduleTimer } from "../antigravity/wait-timers.mjs";
import { normalizeWaitTimers } from "../../contracts/wait-timers.mjs";
import { logChanges, logRecentRecords, statLog } from "./log-feed.mjs";
import { approvalHint, normalizeSteps } from "../../application/run-progress.mjs";
import { toolActivity } from "./tool-activity.mjs";
import { inboundAntigravityActivity, subagentCall, subagentResult } from "./subagent-call.mjs";
import { codexItemActivity, followupTurn, qualifyFollowup } from "../codex/native-activity.mjs";
import { codexToolResult, toolDisplay, toolResult } from "./tool-display.mjs";
import { changeSet, changesFromCall, commitsFromOutput, dateStamp, shortName, toolArgs, toolText, words } from "./turn-changes.mjs";
import { canAntigravityFileDiffCall } from "./file-diff.mjs";

const callTypes = new Set(["function_call", "custom_tool_call"]);
const resultTypes = new Set(["function_call_output", "custom_tool_call_output"]);
const agentId = (raw) => typeof raw === "string" && /^[\w-]{1,128}$/.test(raw) ? raw : undefined;
const agTool = new Set(["GENERIC", "TOOL_CALL", "TOOL_RESULT", "RUN_COMMAND", "COMMAND_STATUS", "MCP_TOOL",
  "VIEW_FILE", "CODE_ACTION", "EDIT_FILE", "WRITE_FILE", "INVOKE_SUBAGENT", "SCHEDULE", "SCHEDULE_TASK"]);
const agStates = { DONE: "returned", ERROR: "failed", FAILED: "failed", INVALID: "failed", CANCELED: "failed",
  RUNNING: "running", GENERATING: "running", PENDING: "scheduled", WAITING: "waiting", QUEUED: "scheduled" };
const AG_MOBILE_PREFIX = /^\[来自手机 AgentPocket(?:\s*·\s*P-[0-9A-Z]+)?\]\s*/;
const AG_GOAL_CMD = /^\/goal(?:\s+|$|(?=[^\sA-Za-z0-9_-]))/i;
const AG_GOAL_COMPLETE_LINE = /^\s*<!--\s*GOAL_COMPLETE\s*-->\s*$/im;
const AG_GOAL_COMPLETE_TAIL = /<!--\s*GOAL_COMPLETE\s*-->\s*$/i;
const AG_GOAL_CANCEL_LINE = /^\s*<!--\s*GOAL_CANCELLED\s*-->\s*$/im;
const AG_GOAL_CANCEL_TAIL = /<!--\s*GOAL_CANCELLED\s*-->\s*$/i;
const AG_GOAL_PREFILTER = /\/goal|goal_complete|goal_cancelled|context_summary|"USER_INPUT"/i;
const AG_GOAL_SCAN_BUDGET = 8 * 1024 * 1024;
const AG_PAST_GOALS_LIMIT = 5;
const AG_TRUNCATED_GOAL_TYPES = /"(?:PLANNER_RESPONSE|USER_INPUT|SYSTEM_MESSAGE|CONTEXT_SUMMARY|CHECKPOINT)"/;

function stripMarkdownCode(content) {
  if (typeof content !== "string" || !content) return "";
  const kept = [];
  let fence;
  for (const rawLine of content.split(/\r?\n/)) {
    const trimmedStart = rawLine.trimStart();
    const fenceMatch = /^(`{3,}|~{3,})/.exec(trimmedStart);
    if (fenceMatch) {
      const mark = fenceMatch[1];
      if (!fence) {
        fence = mark;
        continue;
      }
      if (mark[0] === fence[0] && mark.length >= fence.length && trimmedStart.trim() === mark) {
        fence = undefined;
        continue;
      }
    }
    if (fence) continue;
    // Strip inline backtick code spans (`...`, ``...``, etc.) so quoted markers never trigger completion.
    kept.push(rawLine.replace(/(`+)[^`]*?\1/g, ""));
  }
  return kept.join("\n");
}

export function hasStandaloneGoalCompleteMarker(content) {
  if (typeof content !== "string" || !/goal_complete/i.test(content)) return false;
  const stripped = stripMarkdownCode(content);
  return AG_GOAL_COMPLETE_LINE.test(stripped) || AG_GOAL_COMPLETE_TAIL.test(stripped);
}

export function hasStandaloneGoalCancelMarker(content) {
  if (typeof content !== "string" || !/goal_cancelled/i.test(content)) return false;
  const stripped = stripMarkdownCode(content);
  return AG_GOAL_CANCEL_LINE.test(stripped) || AG_GOAL_CANCEL_TAIL.test(stripped);
}

function isTrustedSummaryRow(row) {
  if (!row || typeof row !== "object") return false;
  if (row.type === "CONTEXT_SUMMARY" || row.type === "CHECKPOINT") return true;
  if (row.type === "SYSTEM_MESSAGE" && row.source === "SYSTEM") return true;
  if (row.type === "USER_INPUT" && (row.source === "SYSTEM" || row.source === "CONTEXT_SUMMARY" || !row.source)) return true;
  return false;
}

function unwrapAntigravityUserText(content) {
  if (typeof content !== "string") return "";
  let body = content;
  if (body.startsWith("<USER_REQUEST>")) {
    const match = /^<USER_REQUEST>(\r?\n)([\s\S]*?)\1<\/USER_REQUEST>(?:\r?\n<ADDITIONAL_METADATA>[\s\S]*<\/ADDITIONAL_METADATA>)?(?:\r?\n<USER_SETTINGS_CHANGE>[\s\S]*<\/USER_SETTINGS_CHANGE>)?\s*$/.exec(body);
    if (match) body = match[2];
    else body = body.replace(/^<USER_REQUEST>\r?\n/, "").replace(/\r?\n<\/USER_REQUEST>[\s\S]*$/, "");
  }
  return body.replace(AG_MOBILE_PREFIX, "").trim();
}

export function parseAntigravityGoalCommand(rawText, at, stepIndex) {
  const text = unwrapAntigravityUserText(rawText);
  const match = AG_GOAL_CMD.exec(text);
  if (!match) return undefined;
  const rest = text.slice(match[0].length).trim();
  const firstLine = rest.split(/\r?\n/, 1)[0]?.trim() ?? "";
  const title = words(firstLine, 96) || "长任务目标";
  const detail = words(rest, 144);
  const goalId = Number.isSafeInteger(stepIndex)
    ? "ag-goal-" + stepIndex
    : "ag-goal-" + sha((at ?? "") + ":" + title).slice(0, 12);
  return {
    goalId,
    title,
    ...(detail ? { detail } : {}),
    status: "active",
    mode: "long_goal",
    ...(at ? { startedAt: at, updatedAt: at } : {}),
  };
}

export function parseAntigravityContextSummaryGoal(content, at) {
  if (typeof content !== "string" || !content.includes("<CONTEXT_SUMMARY>")) return undefined;
  const start = content.indexOf("<CONTEXT_SUMMARY>");
  const end = content.indexOf("</CONTEXT_SUMMARY>", start);
  const block = end >= 0
    ? content.slice(start + "<CONTEXT_SUMMARY>".length, end)
    : content.slice(start + "<CONTEXT_SUMMARY>".length);
  const heading = /^#{1,3}\s+User Requests\s*$/im.exec(block);
  if (!heading) return undefined;
  const sectionStart = heading.index + heading[0].length;
  const after = block.slice(sectionStart);
  const nextHeading = /\r?\n#{1,3}\s+\S/.exec(after);
  const section = nextHeading ? after.slice(0, nextHeading.index) : after;
  let lastGoal;
  let lastGoalEndInBlock = sectionStart;
  let cursor = 0;
  for (const rawLine of section.split(/\r?\n/)) {
    const lineEnd = cursor + rawLine.length;
    const cleaned = rawLine.trim()
      .replace(/^(?:[-*+]|\d+[.)])\s+/, "")
      .replace(/^["'`]|["'`]$/g, "")
      .trim();
    if (cleaned) {
      const goal = parseAntigravityGoalCommand(cleaned, at);
      if (goal) {
        lastGoal = { ...goal, goalId: "ag-goal-summary-" + sha(goal.title).slice(0, 12) };
        lastGoalEndInBlock = sectionStart + lineEnd;
      }
    }
    cursor = lineEnd + 1;
  }
  if (!lastGoal) return undefined;
  const tailAfterLastGoal = block.slice(lastGoalEndInBlock);
  if (hasStandaloneGoalCompleteMarker(tailAfterLastGoal)) {
    return { ...lastGoal, status: "completed", ...(at ? { updatedAt: at } : {}) };
  }
  return lastGoal;
}

export function antigravityGoalEvent(row) {
  if (!row || typeof row !== "object") return undefined;
  const at = dateStamp(row.created_at);
  if (row.type === "USER_INPUT" && (row.source === "USER_EXPLICIT" || row.source === "USER")) {
    const goal = parseAntigravityGoalCommand(row.content, at, row.step_index);
    if (goal) return { kind: "start", goal, at };
    return { kind: "user_turn", at };
  }
  if (
    row.source === "MODEL" &&
    row.type === "PLANNER_RESPONSE" &&
    row.status === "DONE" &&
    !row.tool_calls?.length &&
    !row.truncated_fields?.includes?.("tool_calls")
  ) {
    if (hasStandaloneGoalCancelMarker(row.content)) return { kind: "cancel", at };
    if (hasStandaloneGoalCompleteMarker(row.content)) return { kind: "complete", at };
  }
  if (isTrustedSummaryRow(row) && typeof row.content === "string" && row.content.includes("<CONTEXT_SUMMARY>")) {
    const goal = parseAntigravityContextSummaryGoal(row.content, at);
    if (goal) return { kind: "summary", goal, at };
  }
  return undefined;
}

function toPastGoalRecord(goal, completedAt) {
  if (!goal || typeof goal !== "object" || !goal.title) return undefined;
  const doneAt = completedAt ?? goal.completedAt ?? goal.updatedAt;
  const source = goal.source ?? (goal.goalId?.startsWith("ag-goal-summary-") ? "context_summary" : "slash_goal");
  return {
    ...(goal.goalId ? { goalId: goal.goalId } : {}),
    title: goal.title,
    ...(goal.detail ? { detail: goal.detail } : {}),
    status: "completed",
    mode: goal.mode || "long_goal",
    ...(goal.startedAt ? { startedAt: goal.startedAt } : {}),
    ...(doneAt ? { completedAt: doneAt, updatedAt: doneAt } : {}),
    ...(source ? { source } : {}),
  };
}

function samePastGoal(a, b) {
  if (!a || !b) return false;
  if (a.goalId && b.goalId && a.goalId === b.goalId) return true;
  if (a.title !== b.title) return false;
  if (a.startedAt && b.startedAt && a.startedAt === b.startedAt) return true;
  if (a.completedAt && b.completedAt && a.completedAt === b.completedAt) return true;
  return false;
}

function pushPastGoal(pastGoals, candidate) {
  if (!candidate) return pastGoals ?? [];
  const filtered = (pastGoals ?? []).filter((item) => !samePastGoal(item, candidate));
  return [candidate, ...filtered].slice(0, AG_PAST_GOALS_LIMIT);
}

export function applyAntigravityGoalState(state, event) {
  const current = state?.goal;
  const pastGoals = Array.isArray(state?.pastGoals) ? state.pastGoals : [];
  if (!event) return { goal: current, pastGoals };
  if (event.kind === "start") {
    const nextPast = current?.status === "completed"
      ? pushPastGoal(pastGoals, toPastGoalRecord(current))
      : pastGoals;
    return { goal: event.goal, pastGoals: nextPast };
  }
  if (event.kind === "user_turn") {
    if (current?.status === "completed") {
      const nextPast = pushPastGoal(pastGoals, toPastGoalRecord(current));
      const released = { ...current, status: "released", ...(event.at ? { updatedAt: event.at } : {}) };
      return { goal: released, pastGoals: nextPast };
    }
    return { goal: current, pastGoals };
  }
  if (event.kind === "cancel") {
    if (!current || current.status === "released") return { goal: current, pastGoals };
    const released = {
      ...current,
      status: "released",
      ...(event.at ? { updatedAt: event.at } : {}),
    };
    return { goal: released, pastGoals };
  }
  if (event.kind === "complete") {
    if (!current || current.status === "released") return { goal: current, pastGoals };
    const completed = {
      ...current,
      status: "completed",
      ...(event.at ? { completedAt: event.at, updatedAt: event.at } : {}),
    };
    return { goal: completed, pastGoals };
  }
  if (event.kind === "summary") {
    return { goal: current ?? event.goal, pastGoals };
  }
  return { goal: current, pastGoals };
}

export function applyAntigravityGoalEvent(current, event) {
  return applyAntigravityGoalState({ goal: current, pastGoals: [] }, event).goal;
}

export function antigravityBackgroundWait(method, args) {
  if (method === "schedule" || method === "schedule_task") return "timer";
  if (method === "run_command" && (args.IsDaemon === true || args.isDaemon === true || args.IsDaemon === "true")) return "daemon";
  if (method === "invoke_subagent") return "subagent";
}

function toolSignal(id, name, raw, at, plannedIndex, background = false) {
  const method = shortName(name);
  const args = toolArgs(raw);
  const steps = method === "update_plan" || method === "update_steps" ? normalizeSteps(args.plan ?? args.steps, at) : undefined;
  const focus = method === "update_focus" ? words(toolText(args.focus ?? args.Focus), 96) : undefined;
  const goal = method === "task_boundary" && words(args.TaskName ?? args.taskName, 96) ? {
    title: words(args.TaskName ?? args.taskName, 96), detail: words(args.TaskSummary ?? args.summary, 144), status: "active", mode: "turn_task",
  } : undefined;
  const requests = /^(?:request_user_input|request_permissions)$/.test(method);
  const question = Array.isArray(args.questions) ? args.questions[0] : undefined;
  const approval = requests ? approvalHint(method === "request_permissions" ? "permission" : "user_input",
    question?.header ?? args.title, question?.question ?? args.reason, at) : undefined;
  const wait = /^(?:wait|wait_agent|wait_agents|wait_threads|wait_for_subagent)$/.test(method);
  const refs = wait ? [...(Array.isArray(args.ids) ? args.ids : []), ...(Array.isArray(args.targets) ? args.targets : []),
    args.agent_id, args.target].map(x => agentId(x?.agentId ?? x?.threadId ?? x)).filter(Boolean).slice(0, 24) : [];
  const spawn = /^(?:spawn_agent|invoke_subagent|background_task)$/.test(method);
  const title = toolDisplay(name, raw);
  const platform = background ? "antigravity" : "codex";
  const link = subagentCall(platform, name, args);
  const timer = background ? scheduleTimer(method, args, id, at) : codexWaitTimer(method, args, id, at, title);
  return { id, name: words(name, 64), activity: { ...toolActivity(name, raw, title), ...(link && { subagentLink: link }) },
    spawnTitle: spawn ? toolText(args.Role ?? args.TypeName ?? args.nickname ?? args.role ?? args.task_name ?? args.agent_type) : undefined,
    platform, title, at, plannedIndex, ...(timer && { timer }),
    steps, focus, goal, phase: words(args.Mode ?? args.phase, 32), approval, wait, refs, spawn,
    backgroundWait: background ? antigravityBackgroundWait(method, args) : undefined,
    canDiff: background ? canAntigravityFileDiffCall(name, raw, args) : false,
    label: spawn ? words(args.nickname ?? args.task_name ?? args.name ?? args.description, 56) : undefined,
    changes: changesFromCall(name, raw) };
}

export function codexTrace(row, offset, threadId) {
  const item = row.payload;
  const at = dateStamp(row.timestamp);
  if (item?.thread_id && threadId && item.thread_id !== threadId) return;
  const turn = agentId(item?.turn_id);
  if (item?.turn_id != null && !turn && ["event_msg", "compacted"].includes(row.type)) return;
  if (row.type === "compacted") return { compact: { kind: "compacted" }, nativeTurn: turn, offset, at };
  if (row.type === "event_msg") {
    if (item?.type === "token_count" && item.info?.last_token_usage) {
      return { usage: item.info.last_token_usage, windowTokens: item.info.model_context_window, nativeTurn: turn, at };
    }
    if (["item_started", "item_completed"].includes(item?.type) && /^contextCompaction$/i.test(item.item?.type)) {
      return { compact: { kind: item.type, id: item.item.id }, nativeTurn: turn, offset, at };
    }
    const activity = codexItemActivity(item, threadId);
    if (activity) return { activity: { ...activity, at }, nativeTurn: activity.turnId, at };
    if (item?.type === "task_started") return { boundary: "start", nativeTurn: agentId(item.turn_id), at: dateStamp(item.started_at) ?? at, offset };
    if (["task_complete", "turn_aborted"].includes(item?.type)) return { boundary: "end", interrupted: item.type === "turn_aborted", nativeTurn: agentId(item.turn_id), at, offset };
    if (item?.type === "plan_update" || item?.type === "turn_plan_updated") {
      return { steps: normalizeSteps(item.plan, at), at };
    }
    if (item?.type === "user_message") return { user: true, at };
    if (item?.type === "collab_agent_spawn_end" && agentId(item.new_agent_id ?? item.receiver_thread_id)) {
      return { agent: { id: item.new_agent_id ?? item.receiver_thread_id, label: words(item.nickname, 56), status: "running",
        startedAt: at }, at };
    }
  }
  if (row.type !== "response_item") return undefined;
  if (item?.type === "message" && item.role === "user") return { user: true, at };
  if (item?.type === "message" && item.role === "assistant") return { at };
  if (typeof item?.call_id !== "string") return undefined;
  const nativeTurn = item.internal_chat_message_metadata_passthrough?.turn_id;
  if (callTypes.has(item.type)) return { call: { ...toolSignal(item.call_id, item.name, item.arguments ?? item.input, at),
    followupTurn: followupTurn(item) }, nativeTurn, at };
  if (resultTypes.has(item.type)) return { result: resultSignal(item.output, item.call_id, at,
    undefined, undefined, undefined, codexToolResult(item)), nativeTurn, at };
}

function resultSignal(output, id, at, nativeState, index, start, nativeResult) {
  const data = typeof output === "string" ? output.slice(0, 16384) : output;
  const result = nativeResult ?? toolResult(data);
  const payload = toolArgs(data);
  const { agent, nickname } = subagentResult(data);
  return { id, index, at, start, state: nativeState === "returned" && result.status === "failed" ? "failed" : nativeState ?? result.status,
    summary: result.summary, exitCode: result.exitCode, agent: agentId(agent), nickname,
    commits: commitsFromOutput(data), agentStates: payload.status && typeof payload.status === "object" ? payload.status : undefined };
}

function promptUsage(row) {
  const usage = row.usage ?? row.metadata?.usage;
  const input = usage?.input_tokens ?? usage?.inputTokens;
  const cache = usage?.cache_read_tokens ?? usage?.cacheReadTokens;
  if (Number.isSafeInteger(input) || Number.isSafeInteger(cache)) return (input ?? 0) + (cache ?? 0);
}

function checkpointStatus(status) {
  if (status === "DONE") return "completed";
  if (["RUNNING", "GENERATING"].includes(status)) return "active";
  if (["FAILED", "ERROR", "CANCELED", "INTERRUPTED"].includes(status)) return "failed";
}

export function antigravityTrace(row, offset, callLimit = 32) {
  const at = dateStamp(row.created_at);
  const index = Number.isSafeInteger(row.step_index) ? row.step_index : undefined;
  if (row.type === "USER_INPUT" && (row.source === "USER_EXPLICIT" || row.source === "USER")) {
    const sessionGoal = parseAntigravityGoalCommand(row.content, at, index);
    return { boundary: "start", manualCompact: unwrapAntigravityUserText(row.content) === "/compact", turnId: "ag-" + (index ?? offset), offset, at, ...(sessionGoal ? { sessionGoal } : {}) };
  }
  if (row.type === "CHECKPOINT" && index !== undefined) {
    const state = checkpointStatus(row.status);
    if (state) return { at, checkpoint: { state, eventId: "ag-cp-" + index, source: "antigravity.checkpoint",
      startedAt: at, completedAt: state === "active" ? undefined : dateStamp(row.completed_at ?? row.finished_at) ?? at,
      beforeTokens: promptUsage(row), windowTokens: row.usage?.context_window } };
  }
  if (row.source === "MODEL" && row.type === "PLANNER_RESPONSE") {
    const measurement = { planner: true, promptTokens: promptUsage(row) };
    if (row.tool_calls?.length || row.truncated_fields?.includes?.("tool_calls")) return {
      ...measurement, at, commentary: words(row.content, 96),
      calls: (Array.isArray(row.tool_calls) ? row.tool_calls : []).slice(0, callLimit).map((call, i) => {
        const nativeId = call?.id ?? call?.call_id;
        return { ...toolSignal(nativeId ?? "ag-" + (index ?? offset) + "-" + i,
          call?.name, call?.args ?? call?.arguments ?? call?.parameters, at, index === undefined ? undefined : index + i + 1, true), nativeId };
      }),
    };
    const goalCompleted = row.status === "DONE" && hasStandaloneGoalCompleteMarker(row.content);
    if (row.status === "DONE" && typeof row.content === "string" && row.content.trim()) {
      return { boundary: "end", offset, at, ...measurement, ...(goalCompleted ? { goalCompleted: true } : {}) };
    }
    return { at, ...measurement, ...(goalCompleted ? { goalCompleted: true } : {}) };
  }
  const result = antigravityToolResult(row);
  if (result) return { at: result.at, result };
  if (row.type === "ERROR_MESSAGE" && row.status === "DONE") return { boundary: "end", offset, at };
  const summaryGoal = isTrustedSummaryRow(row) && typeof row.content === "string" && row.content.includes("<CONTEXT_SUMMARY>")
    ? parseAntigravityContextSummaryGoal(row.content, at) : undefined;
  if (summaryGoal) return { at, summaryGoal };
  if (row.type === "SYSTEM_MESSAGE") return { at, activity: inboundAntigravityActivity(row) };
}

export function antigravityToolResult(row) {
  if (!agTool.has(row.type) && row.type !== "SYSTEM_MESSAGE") return;
  const at = dateStamp(row.created_at);
  const index = Number.isSafeInteger(row.step_index) ? row.step_index : undefined;
  const content = typeof row.content === "string" ? row.content.slice(0, 16384) : undefined;
  if (row.type === "SYSTEM_MESSAGE") {
    if (row.source !== "SYSTEM" || row.status !== "DONE" || !content) return;
    // Asynchronous commands finish in a system envelope, at a new transcript step.
    const receipt = /^(?:The following is a <SYSTEM_MESSAGE>[^\n]*\n\r?\n)?<SYSTEM_MESSAGE>\r?\n\[Message\] timestamp=\S+ sender=([\w-]+\/task-\d+) priority=\w+ content=Task id "\1" finished with result:(?:\r?\n|$)/.exec(content);
    if (!receipt) return;
    const exit = /^Command exited with code (-?\d+)\.\r?$/m.exec(content.slice(receipt.index + receipt[0].length));
    return { completedTask: receipt[1], ...resultSignal(exit ? { exitCode: Number(exit[1]) } : undefined,
      undefined, at, "returned") };
  }
  const match = /\bCompleted At: ([^\r\n]+)/.exec(content ?? "");
  const state = agStates[row.status];
  const start = dateStamp(row.started_at ?? /\bCreated At: ([^\r\n]+)/.exec(content ?? "")?.[1]) ?? (state === "running" ? at : undefined);
  const finished = dateStamp(row.finished_at ?? match?.[1]) ?? at;
  if (!state) return;
  const result = resultSignal(row.output ?? content, row.tool_call_id ?? row.call_id, finished, state, index, start);
  if (state === "running" && content) {
    result.taskId = /^Tool is running as a background task with task id: ([\w-]+\/task-\d+)\r?$/m.exec(content)?.[1];
  }
  return result;
}

export function foldTurn(start, retainedActivities = 96) {
  const tools = new Map(), expected = new Map(), agents = new Map();
  let foregroundEnded = false;
  // A tail scan can start mid-turn. Only number activities when the start was observed.
  const ordinals = start?.boundary === "start" ? new Map() : null;
  function noteActivity(id) {
    if (ordinals && !ordinals.has(id)) ordinals.set(id, ordinals.size + 1);
  }
  const changes = changeSet();
  let state = { turnId: start?.turnId ?? start?.nativeTurn, nativeTurn: start?.nativeTurn, turnStartedAt: start?.at,
    lastEventAt: start?.at, active: start?.boundary === "start" };
  let beforeTokens, windowTokens, lastMarker, awaitingBaseline = false, afterCheckpoint = false;
  function append(call) {
    if (ordinals?.has(call.id) && !tools.has(call.id)) return;
    if (call.steps) {
      const prior = state.steps?.find(s => s.status === "in_progress");
      const current = call.steps.find(s => s.status === "in_progress");
      if (current && prior?.id === current.id && prior.title === current.title) current.startedAt = prior.startedAt;
      state.steps = call.steps;
    }
    if (call.focus) state.focus = call.focus;
    if (call.goal) state.goal = call.goal;
    if (call.phase && call.goal) state.phase = call.phase;
    if (call.plannedIndex !== undefined) expected.set(call.plannedIndex, call.id);
    noteActivity(call.id);
    tools.set(call.id, { ...call.activity, id: call.id, name: call.name, title: call.title, at: call.at, state: call.plannedIndex !== undefined ? "scheduled" : "running", call });
    if (tools.size > retainedActivities) tools.delete(tools.keys().next().value);
    if (expected.size > Math.max(120, retainedActivities)) expected.delete(expected.keys().next().value);
  }
  function resultEntry(row) {
    if (row.completedTask) return [...tools.values()].find(tool => tool.taskId === row.completedTask);
    const id = tools.has(row.id) ? row.id : expected.get(row.index);
    const entry = tools.get(id);
    if (!entry || (row.id && id !== row.id && (entry.call.nativeId || entry.resultId && entry.resultId !== row.id))) return;
    return entry;
  }
  function resultActivity(entry, row) {
    const began = row.start ?? entry.at;
    const elapsed = Date.parse(row.at) - Date.parse(began);
    const finished = row.state === "returned" || row.state === "failed";
    const link = entry.call.spawn && row.state === "returned" && subagentCall(entry.call.platform, entry.name, { role: entry.call.spawnTitle }, row);
    return { ...entry.call.activity, ...(link && { subagentLink: link }), exitCode: row.exitCode, id: entry.id, name: entry.name, title: entry.title, state: row.state, at: began, summary: row.summary,
      finishedAt: finished ? row.at : undefined,
      durationMs: finished && Number.isFinite(elapsed) && elapsed >= 0 ? elapsed : undefined,
      ...(row.state === "returned" && entry.call.canDiff ? { hasDiff: true } : {}) };
  }
  function result(row) {
    const entry = resultEntry(row);
    if (!entry) return;
    const wasDone = ["returned", "failed"].includes(entry.state);
    if (wasDone && !["returned", "failed"].includes(row.state)) return;
    const activity = resultActivity(entry, row);
    const began = activity.at;
    tools.set(entry.id, { ...entry, ...activity, resultId: row.id ?? entry.resultId, resultObserved: true,
      taskId: row.taskId ?? entry.taskId });
    if (!wasDone && row.state === "returned") {
      changes.files(entry.call.changes.files);
      if (entry.call.changes.commit) changes.commits(row.commits);
      if (entry.call.spawn && row.agent) agents.set(row.agent, { id: row.agent, label: entry.call.label ?? "子代理",
        status: "running", startedAt: began });
      if (entry.call.wait && row.agentStates) {
        for (const [agent, native] of Object.entries(row.agentStates).slice(0, 24)) {
          if (!agentId(agent) || !native || typeof native !== "object") continue;
          const status = Object.hasOwn(native, "completed") ? "done" : Object.hasOwn(native, "errored") || Object.hasOwn(native, "failed")
            ? "failed" : Object.hasOwn(native, "shutdown") ? "canceled" : undefined;
          if (status) agents.set(agent, { ...(agents.get(agent) ?? { id: agent, label: "子代理" }), status, updatedAt: row.at });
        }
      }
    }
  }
  function apply(signal) {
    if (signal.nativeTurn && state.nativeTurn && signal.nativeTurn !== state.nativeTurn) return;
    if (signal.recoveredCompaction) state.compaction = signal.recoveredCompaction;
    if (signal.checkpoint) {
      const prior = state.compaction;
      if (prior?.eventId !== signal.checkpoint.eventId || prior.state === "active") {
        state.compaction = { ...signal.checkpoint, trigger: start?.manualCompact ? "manual" : "auto" };
        if (prior?.eventId === signal.checkpoint.eventId) state.compaction.startedAt = prior.startedAt ?? signal.at;
        afterCheckpoint = true;
      }
    }
    if (afterCheckpoint && signal.planner) {
      afterCheckpoint = false;
      if (signal.promptTokens > 0) state.compaction.afterTokens = signal.promptTokens;
    }
    if (signal.boundary === "end" && state.compaction?.state === "active" && state.nativeTurn) {
      state.compaction.state = signal.interrupted ? "failed" : "completed";
      state.compaction.completedAt = signal.at;
    }
    if (signal.usage && state.nativeTurn && state.active) {
      const usage = signal.usage;
      if (Number.isSafeInteger(usage.input_tokens) && usage.input_tokens > 0) {
        beforeTokens = usage.input_tokens;
        lastMarker = undefined;
        windowTokens = signal.windowTokens ?? windowTokens;
        awaitingBaseline = false;
      } else if (awaitingBaseline && usage.input_tokens === 0 && usage.output_tokens === 0 && usage.total_tokens > 0) {
        state.compaction.afterTokens = usage.total_tokens;
        state.compaction.windowTokens ??= signal.windowTokens;
        awaitingBaseline = false;
      }
    }
    if (signal.compact && state.nativeTurn && state.active) {
      const previous = state.compaction;
      const eventId = "cx-cp-" + state.nativeTurn + "-" + (signal.compact.id ?? signal.offset);
      const same = previous && (previous.eventId === eventId || (lastMarker && lastMarker !== signal.compact.kind &&
        (lastMarker === "compacted" || signal.compact.kind === "compacted")));
      if (!same) {
        state.compaction = { eventId, source: "codex.rollout", trigger: "unknown",
          ...(signal.compact.kind === "item_started" && { startedAt: signal.at }), beforeTokens, windowTokens };
        beforeTokens = undefined;
        windowTokens = undefined;
      }
      lastMarker = signal.compact.kind;
      const event = state.compaction;
      if (signal.compact.kind !== "item_started" || !event.state) {
        event.state = signal.compact.kind === "item_started" ? "active" : "completed";
        if (event.state === "completed") {
          event.completedAt ??= signal.at;
          awaitingBaseline = event.afterTokens === undefined;
        }
      }
    }
    if (signal.at && (!state.lastEventAt || signal.at > state.lastEventAt)) state.lastEventAt = signal.at;
    if (signal.commentary) state.focus = signal.commentary;
    if (signal.call) append(signal.call);
    if (signal.activity) {
      if (ordinals?.has(signal.activity.id) && !tools.has(signal.activity.id)) return;
      noteActivity(signal.activity.id);
      const current = tools.get(signal.activity.id);
      const activity = qualifyFollowup(signal.activity, current?.call?.followupTurn);
      const previous = current?.call;
      tools.set(activity.id, { ...current, ...activity, at: current?.at ?? signal.at,
        call: { ...previous, activity, changes: previous?.changes ?? { files: [] } } });
      if (["subagent_started", "followup_task", "subagent_completed"].includes(activity.name) && activity.subagentLink) {
        const id = activity.subagentLink.targetSessionId.slice("codex:".length);
        const completed = activity.name === "subagent_completed";
        agents.set(id, { id, label: activity.subagentLink.targetTitle, status: completed ? "done" : "running",
          startedAt: completed ? agents.get(id)?.startedAt : signal.at, updatedAt: signal.at });
      }
      if (tools.size > retainedActivities) tools.delete(tools.keys().next().value);
      return activity;
    }
    for (const call of signal.calls ?? []) append(call);
    if (signal.result) result(signal.result);
    if (signal.agent) agents.set(signal.agent.id, signal.agent);
    if (signal.steps) {
      const prior = state.steps?.find(s => s.status === "in_progress");
      const current = signal.steps.find(s => s.status === "in_progress");
      if (current && prior?.id === current.id && prior.title === current.title) current.startedAt = prior.startedAt;
      state.steps = signal.steps;
    }
    if (signal.user) state.userAt = signal.at;
    if (signal.extensions && (!signal.nativeTurn || !state.nativeTurn || signal.nativeTurn === state.nativeTurn)) {
      state.extensions = { ...state.extensions, ...signal.extensions };
    }
    if (signal.boundary === "end") { state.active = false; state.ended = true; }
    if (signal.foregroundEnded) foregroundEnded = true;
    if (signal.calls?.length) foregroundEnded = false;
  }
  function scheduleCandidates() {
    const rows = [];
    for (const { call, taskId, state: status, resultObserved } of tools.values()) {
      if (call.timer && call.platform === "antigravity" && status !== "failed") {
        rows.push({ timer: call.timer, nativeId: call.nativeId, stepIndex: call.plannedIndex, taskId,
          open: !state.ended && !foregroundEnded && !resultObserved });
      }
    }
    return rows;
  }
  function snapshot(activityLimit = 40) {
    const entries = [...tools.values()];
    const waitTimers = state.ended || foregroundEnded ? [] : normalizeWaitTimers(entries
      .filter(tool => !tool.resultObserved && tool.call.timer).map(tool => tool.call.timer));
    const pending = entries.filter(x => x.state === "running" || x.state === "waiting" && !x.call.backgroundWait);
    const approval = pending.findLast(x => x.call.approval && (!state.userAt || x.at >= state.userAt))?.call.approval;
    const waiting = pending.findLast(x => x.call.wait);
    const ids = [...new Set([...agents.keys(), ...(waiting?.call.refs ?? [])])];
    return { ...state, ...(ordinals && { observedActivityCount: ordinals.size }),
      ...(waitTimers.length && { waitTimers }),
      pendingApproval: approval, waitingForAgent: Boolean(waiting), agentIds: ids, subagents: [...agents.values()],
      activities: entries.slice(-activityLimit).map(({ call, resultId, resultObserved, taskId, ...item }) =>
        ({ ...item, ...(ordinals && { activityOrdinal: ordinals.get(item.id) }),
          ...(call.backgroundWait && { backgroundWait: call.backgroundWait }) })), changes: changes.snapshot() };
  }
  const hasForegroundWork = () => [...tools.values()].some(tool => !tool.call.backgroundWait &&
    (tool.state === "running" || tool.state === "waiting" || tool.state === "scheduled" && tool.resultObserved));
  const activityFor = row => {
    const entry = resultEntry(row);
    return entry && { kind: "tool", ...resultActivity(entry, row) };
  };
  const covers = offset => start?.offset === undefined || offset >= start.offset;
  return { apply, snapshot, scheduleCandidates, hasForegroundWork, activityFor, covers };
}

export async function recentCompaction(file, scope, parse) {
  const { records } = await logRecentRecords(file, scope, parse, signal => signal.boundary === "start", { budget: 65536 });
  if (records[0]?.boundary !== "start") return;
  const turn = foldTurn(records[0]);
  for (const row of records.slice(1)) turn.apply(row);
  return turn.snapshot().compaction;
}

export function progressLog(parser) {
  const cache = new Map();
  return async function read(file, scope, { parse = parser, companionRevision } = {}) {
    const info = await statLog(file);
    const identity = [info.ino, info.dev, info.birthtimeMs].join(":");
    const signature = identity + ":" + info.size + ":" + info.mtimeMs;
    const companion = await companionRevision?.();
    const prior = cache.get(scope);
    if (prior?.signature === signature && prior.companion === companion) return prior.result;
    const result = (async () => {
      if (prior?.identity === identity && info.size > prior.size && info.size - prior.size <= 4 * 1024 * 1024) {
        try {
          const before = await prior.result;
          if (!before.awaitingCompanion || prior.companion === companion) {
            const fresh = await logChanges(file, scope, (row, off) => {
              const signal = parse(row, off);
              if (signal?.resolve) return { async resolve() { return { message: await signal.resolve() }; } };
              if (signal) return { message: signal };
            }, before.next, Infinity);
            let { turn, priorSchedules = [], awaitingCompanion } = before;
            for (const { message } of fresh.events) {
              if (message.boundary === "start") {
                priorSchedules = mergeScheduleCandidates(priorSchedules, turn?.scheduleCandidates());
                turn = foldTurn(message);
                awaitingCompanion = false;
              } else {
                turn?.apply(message);
                awaitingCompanion ||= message.awaitingCompanion;
              }
            }
            return { turn, priorSchedules, next: fresh.next, awaitingCompanion };
          }
        } catch { /* A replaced cursor gets a fresh native boundary scan. */ }
      }
      if (prior?.signature === signature) {
        const before = await prior.result;
        if (!before.awaitingCompanion) return before;
      }
      const fresh = await logRecentRecords(file, scope, parse, signal => Boolean(signal.boundary));
      const first = fresh.records[0];
      const turn = first ? foldTurn(first.boundary ? first : undefined) : undefined;
      if (first?.boundary === "end") {
        turn.apply(first);
        const compact = await recentCompaction(file, scope, parse);
        if (compact) turn.apply({ recoveredCompaction: compact });
      }
      for (const signal of fresh.records.slice(first?.boundary ? 1 : 0)) turn?.apply(signal);
      return { turn, priorSchedules: [], next: fresh.next, awaitingCompanion: fresh.records.some(signal => signal.awaitingCompanion) };
    })();
    cache.delete(scope);
    if (cache.size >= 24) cache.delete(cache.keys().next().value);
    cache.set(scope, { signature, identity, size: info.size, companion, result });
    try { return await result; }
    catch (error) { if (cache.get(scope)?.result === result) cache.delete(scope); throw error; }
  };
}

function isDeferredPlannerCompanion(row) {
  if (!row || typeof row !== "object") return false;
  if (!Array.isArray(row.truncated_fields) || !row.truncated_fields.includes("content")) return false;
  return (
    row.source === "MODEL" &&
    row.type === "PLANNER_RESPONSE" &&
    row.status === "DONE" &&
    !row.tool_calls?.length &&
    !row.truncated_fields.includes("tool_calls")
  );
}

function needsEagerGoalCompanion(row) {
  if (!row || typeof row !== "object") return false;
  if (!Array.isArray(row.truncated_fields) || !row.truncated_fields.includes("content")) return false;
  if (row.type === "USER_INPUT" && (row.source === "USER_EXPLICIT" || row.source === "USER")) {
    if (typeof row.content !== "string") return true;
    // Compact transcripts preserve the opening prefix; only truncated /goal commands (or ultra-short prefixes) need full text.
    const unwrapped = unwrapAntigravityUserText(row.content);
    return unwrapped.length < 8 || AG_GOAL_CMD.test(unwrapped);
  }
  if (isTrustedSummaryRow(row)) {
    if (row.type === "CONTEXT_SUMMARY") return true;
    if (typeof row.content !== "string") return true;
    return row.content.includes("<CONTEXT_SUMMARY>") || row.content.trimStart().length < 20;
  }
  return false;
}

export function antigravitySessionGoalHistoryLog() {
  const cache = new Map();
  const projectHistory = (entry) => {
    const goal = entry.goal?.status === "released" ? undefined : entry.goal;
    const pastGoals = (entry.pastGoals ?? []).filter((item) => !goal || !samePastGoal(item, goal));
    return { goal, pastGoals };
  };
  return async function read(file, scope, { resolveFull, companionRevision, budget = AG_GOAL_SCAN_BUDGET } = {}) {
    const info = await statLog(file);
    const identity = [info.ino, info.dev, info.birthtimeMs].join(":");
    const signature = identity + ":" + info.size + ":" + info.mtimeMs;
    const companion = await companionRevision?.();
    const prior = cache.get(scope);
    if (prior?.signature === signature && prior.companion === companion) {
      return projectHistory(await prior.result);
    }

    let unresolvedCompanion = false;
    const parseRow = (row) => {
      const direct = antigravityGoalEvent(row);
      if (resolveFull && needsEagerGoalCompanion(row)) {
        return {
          async resolve() {
            const patch = await resolveFull(row);
            if (!patch || typeof patch.content !== "string") {
              unresolvedCompanion = true;
              return direct;
            }
            return antigravityGoalEvent({ ...row, content: patch.content }) ?? direct;
          },
        };
      }
      // Defer truncated PLANNER_RESPONSE companion lookups until chronological replay proves a non-released goal exists.
      if (resolveFull && !direct && isDeferredPlannerCompanion(row)) {
        return { kind: "deferred_planner", row };
      }
      return direct;
    };

    const replayEvents = async (initialState, events) => {
      let state = initialState;
      for (const event of events) {
        if (!event) continue;
        if (event.kind === "deferred_planner") {
          if (!state.goal || state.goal.status === "released") continue;
          const patch = await resolveFull(event.row);
          if (!patch || typeof patch.content !== "string") {
            unresolvedCompanion = true;
            continue;
          }
          const resolved = antigravityGoalEvent({ ...event.row, content: patch.content });
          if (resolved) state = applyAntigravityGoalState(state, resolved);
          continue;
        }
        state = applyAntigravityGoalState(state, event);
      }
      return state;
    };

    const acceptLine = (data) => {
      const latin1 = data.toString("latin1");
      if (AG_GOAL_PREFILTER.test(latin1)) return true;
      return Boolean(resolveFull && latin1.includes("truncated_fields") && AG_TRUNCATED_GOAL_TYPES.test(latin1));
    };

    const result = (async () => {
      if (prior?.identity === identity && info.size > prior.size && info.size - prior.size <= 4 * 1024 * 1024) {
        try {
          const before = await prior.result;
          if (!before.needsCompanion || prior.companion === companion) {
            const fresh = await logChanges(file, scope, (row) => {
              const event = parseRow(row);
              if (event?.resolve) return { async resolve() { const resolved = await event.resolve(); return resolved ? { message: resolved } : undefined; } };
              if (event) return { message: event };
            }, before.next, Infinity);
            const state = await replayEvents(
              { goal: before.goal, pastGoals: before.pastGoals ?? [] },
              fresh.events.map(({ message }) => message),
            );
            return {
              goal: state.goal,
              pastGoals: state.pastGoals,
              next: fresh.next,
              needsCompanion: Boolean(before.needsCompanion || unresolvedCompanion),
            };
          }
        } catch { /* Replaced or truncated log falls back to bounded tail scan. */ }
      }
      if (prior?.signature === signature) {
        const before = await prior.result;
        if (!before.needsCompanion) return before;
      }
      unresolvedCompanion = false;
      let startCount = 0;
      const fresh = await logRecentRecords(
        file,
        scope,
        parseRow,
        (event) => {
          if (event.kind === "start") startCount += 1;
          return startCount >= AG_PAST_GOALS_LIMIT + 1;
        },
        { budget, accept: acceptLine },
      );
      const state = await replayEvents({ goal: undefined, pastGoals: [] }, fresh.records);
      return {
        goal: state.goal,
        pastGoals: state.pastGoals,
        next: fresh.next,
        needsCompanion: unresolvedCompanion,
      };
    })();

    cache.delete(scope);
    if (cache.size >= 64) cache.delete(cache.keys().next().value);
    cache.set(scope, { signature, identity, size: info.size, companion, result });
    try {
      return projectHistory(await result);
    }
    catch (error) { if (cache.get(scope)?.result === result) cache.delete(scope); throw error; }
  };
}

export function antigravitySessionGoalLog() {
  const readHistory = antigravitySessionGoalHistoryLog();
  return async function read(file, scope, options) {
    return (await readHistory(file, scope, options)).goal;
  };
}

const AG_SCHEDULE_PREFILTER = /schedule|background task/i;

export function antigravityScheduleHistoryLog() {
  const cache = new Map();
  return async function read(file, scope, { parse, companionRevision, budget = AG_GOAL_SCAN_BUDGET } = {}) {
    const info = await statLog(file);
    const identity = [info.ino, info.dev, info.birthtimeMs].join(":");
    const signature = identity + ":" + info.size + ":" + info.mtimeMs;
    const companion = await companionRevision?.();
    const prior = cache.get(scope);
    if (prior?.signature === signature && prior.companion === companion) return prior.result;

    const acceptLine = (data) => {
      const latin1 = data.toString("latin1");
      return AG_SCHEDULE_PREFILTER.test(latin1) ||
        (latin1.includes("truncated_fields") && latin1.includes("tool_calls"));
    };

    const result = (async () => {
      const fresh = await logRecentRecords(file, scope, parse, () => false, { budget, accept: acceptLine });
      const turn = foldTurn(undefined, 256);
      for (const signal of fresh.records) {
        if (signal && !signal.boundary) turn.apply(signal);
      }
      return mergeScheduleCandidates([], turn.scheduleCandidates());
    })();

    cache.delete(scope);
    if (cache.size >= 32) cache.delete(cache.keys().next().value);
    cache.set(scope, { signature, identity, size: info.size, companion, result });
    try { return await result; }
    catch (error) { if (cache.get(scope)?.result === result) cache.delete(scope); throw error; }
  };
}
