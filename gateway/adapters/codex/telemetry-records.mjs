import { measureContext, resetContext } from "./context-buckets.mjs";
import { noteBase, noteContextItem } from "./context-sources.mjs";
import { permissionMode } from "./progress.mjs";
import { dirnameLabel, words } from "../history/turn-changes.mjs";
import { toolResult } from "../history/tool-display.mjs";
import { count, finite, label, measurement, time, tokens } from "../../application/telemetry-metrics.mjs";

export const parserVersion = 9;
export const telemetryRevision = 3;
export const basis = "includes_cache_read";
const toolTypes = new Set(["function_call", "custom_tool_call", "web_search_call", "local_shell_call", "mcp_tool_call", "image_generation_call", "sandbox_command"]);
const recordTypes = new Set(["session_meta", "token_usage_record", "turn_context", "event_msg", "response_item", "compacted"]);

export function parseRecord(line) {
  try {
    const match = /"type"\s*:\s*"([^"]+)"/.exec(line.slice(0, 240));
    if (!match || !recordTypes.has(match[1])) return undefined;
    const { type, payload, timestamp } = JSON.parse(line);
    if (!payload || !recordTypes.has(type)) return undefined;
    return { type, payload, at: time(timestamp) };
  } catch { return undefined; }
}

export function largeRecordHeader(prefix) {
  const type = /"type"\s*:\s*"([^"]+)"/.exec(prefix)?.[1];
  if (type !== "compacted" && type !== "response_item") return undefined;
  if (type === "response_item") {
    const kind = /"payload"\s*:\s*\{\s*"type"\s*:\s*"([^"]+)"/.exec(prefix)?.[1];
    const role = kind === "message" ? /"role"\s*:\s*"(user|assistant|developer|system)"/.exec(prefix)?.[1] : undefined;
    const callId = /"call_id"\s*:\s*"([\w.-]{1,200})"/.exec(prefix)?.[1];
    const itemId = /"payload"\s*:\s*\{[^}]{0,180}?"id"\s*:\s*"([\w.-]{1,160})"/.exec(prefix)?.[1];
    return { type, kind, role, callId, itemId };
  }
  return { type, at: time(/"timestamp"\s*:\s*"([^"]+)"/.exec(prefix)?.[1]) };
}

function parsedObjectAfter(text, from) {
  let level = 0, quoted = false, escape = false, start = from;
  while (text[start] === " " || text[start] === "\t") start++;
  if (text[start] !== "{") return undefined;
  for (let i = start; i < text.length && i - start < 8192; i++) {
    const c = text[i];
    if (quoted) {
      if (escape) escape = false;
      else if (c === "\\") escape = true;
      else if (c === '"') quoted = false;
    } else if (c === '"') quoted = true;
    else if (c === "{") level++;
    else if (c === "}" && --level === 0) {
      try { return JSON.parse(text.slice(start, i + 1)); } catch { return undefined; }
    }
  }
}

export function compactionTail(text) {
  const responseId = [...text.matchAll(/(?<!\\)"compaction_response_id"\s*:\s*"([^"\\]{1,160})"/g)].at(-1);
  const usage = [...text.matchAll(/(?<!\\)"latest_token_usage_record"\s*:/g)].at(-1);
  const usageStart = usage && usage.index + usage[0].length;
  return { compaction_response_id: responseId?.[1],
    latest_token_usage_record: usageStart === undefined ? undefined : parsedObjectAfter(text, usageStart) };
}

export function finishLargeRecord(header, tail) {
  if (header.type === "response_item") return { type: header.type,
    payload: { type: header.kind, role: header.role, call_id: header.callId, id: header.itemId } };
  return { type: "compacted", at: header.at, payload: compactionTail(tail) };
}

function turnKey(raw, state) {
  return label(raw?.turn_id ?? raw?.id) ?? state.turn;
}

function usageFields(raw) {
  return {
    ...tokens(raw?.input_tokens, raw?.cached_input_tokens, basis),
    outputTokens: count(raw?.output_tokens), thinkingTokens: count(raw?.reasoning_output_tokens),
  };
}

function noteTurn(state) {
  if (!state.turn) return;
  const turns = state.activeTurns ??= [];
  if (!turns.includes(state.turn)) turns.push(state.turn);
}

export function consume(record, state, output, offset) {
  if (!record) return;
  const { type, payload: raw, at } = record;
  if (type === "session_meta") {
    if (state.sessionId && raw.id && raw.id !== state.sessionId) {
      state.foreign = true;
      return;
    }
    if (raw.id === state.sessionId) delete state.foreign;
    noteBase(state, raw, output.countText);
    state.environment = { workspace: dirnameLabel(raw.cwd), branch: words(raw.git?.branch, 80) };
    return;
  }
  const owner = label(raw.thread_id ?? raw.session_id);
  if (state.sessionId && owner && owner !== state.sessionId) return;
  if (state.foreign) {
    if (owner !== state.sessionId) return;
    delete state.foreign;
  }
  if (state.retiredTurns?.includes(raw.turn_id) && type !== "token_usage_record") return;
  if (type === "turn_context") {
    const mode = raw.collaboration_mode?.mode;
    state.environment = { ...state.environment,
      ...(raw.cwd ? { workspace: dirnameLabel(raw.cwd) } : {}),
      ...(["default", "plan"].includes(mode) ? { mode } : {}),
      permission: permissionMode(raw.sandbox_policy, raw.approval_policy) };
    state.turn = turnKey({ turn_id: raw.turn_id }, state);
    noteTurn(state);
    const model = label(raw.model ?? raw.collaboration_mode?.settings?.model);
    if (model) state.model = model;
    const effort = label(raw.effort ?? raw.reasoning_effort ?? raw.collaboration_mode?.settings?.reasoning_effort);
    if (effort) state.effort = effort;
    if (state.turn) {
      const previous = (state.turnSettings ?? []).filter(([id]) => id !== state.turn);
      state.turnSettings = [...previous.slice(-31), [state.turn, state.model, state.effort]];
    }
    return;
  }
  if (type === "token_usage_record") {
    const id = label(raw.response_id, 160);
    if (!id || !raw.usage) return;
    const turn = turnKey(raw, state);
    const settings = state.turnSettings?.find(([id]) => id === turn);
    const model = settings?.[1] ?? state.model;
    const effort = settings?.[2] ?? state.effort;
    const step = { stepId: id, stepIndex: offset, createdAt: at, turn,
      providerThreadId: label(raw.thread_id),
      modelId: model, modelLabel: model, thinkingEffort: effort, ...usageFields(raw.usage) };
    const clock = state.clock?.id === turn ? state.clock : undefined;
    const window = clock?.modelItem && raw.turn_id === turn && { after: clock.receipt ?? clock.start, item: clock.modelItem, thread: raw.thread_id };
    if (output.step(step, window)?.changes === 0 || state.retiredTurns?.includes(turn)) return;
    if (clock) {
      clock.receipt = at;
      delete clock.modelItem;
    }
    measureContext(state, step);
    delete state.contextWithdrawn;
    state.latest = { ...step };
    if (raw.thread_token_usage) state.totals = usageFields(raw.thread_token_usage);
    return;
  }
  if (type === "compacted") {
    const id = label(raw.compaction_response_id, 160);
    const key = id ?? "offset:" + offset;
    const points = state.activeCompactions ??= [];
    if (state.retiredCompactions?.includes(key) || points.some(point => point.key === key)) return;
    points.push({ key, at, turns: state.activeTurns?.length ?? 0 });
    resetContext(state);
    state.compactedBaseline = true;
    if (Array.isArray(raw.replacement_history)) {
      for (const item of raw.replacement_history) {
        if (item && typeof item === "object") noteContextItem(state, item, toolTypes.has(item.type), output.countText, true);
      }
    } else if (typeof raw.message === "string" && raw.message) {
      noteContextItem(state, { type: "compaction", text: raw.message }, false, output.countText, true);
    }
    state.lastCompactedAt = at ?? state.lastCompactedAt;
    const snapshot = raw.latest_token_usage_record;
    if (snapshot?.usage) state.lastObservation = { ...usageFields(snapshot.usage), createdAt: at };
    if (snapshot?.thread_token_usage) state.totals = usageFields(snapshot.thread_token_usage);
    output.compaction(key, state.turn);
    return;
  }
  if (type === "response_item") {
    if (state.clock && (raw.type === "reasoning" || toolTypes.has(raw.type) || raw.type === "message" && raw.role === "assistant")
        && typeof raw.id === "string" && /^[\w.-]{1,160}$/.test(raw.id)) state.clock.modelItem = raw.id;
    noteContextItem(state, raw, toolTypes.has(raw.type), output.countText);
    if (state.turn && toolTypes.has(raw.type)) output.tool(state.turn);
    if (["function_call_output", "custom_tool_call_output"].includes(raw.type)) {
      state.lastToolFailed = toolResult(raw.output).status === "failed";
    }
    return;
  }
  if (raw.type === "thread_rolled_back") {
    const turns = count(raw.num_turns ?? raw.turns);
    if (!turns) return;
    const key = label(raw.id ?? raw.operation_id, 160) ?? at;
    const seen = state.rollbacks ??= [];
    if (key && seen.includes(key)) return;
    if (key) seen.push(key);
    const length = Math.max(0, (state.activeTurns?.length ?? 0) - turns);
    if (state.activeTurns) (state.retiredTurns ??= []).push(...state.activeTurns.splice(length));
    for (const point of state.activeCompactions ?? []) {
      if (point.turns > length) (state.retiredCompactions ??= []).push(point.key);
    }
    state.activeCompactions = (state.activeCompactions ?? []).filter(point => point.turns <= length);
    state.lastCompactedAt = state.activeCompactions.at(-1)?.at;
    resetContext(state);
    state.contextWithdrawn = true;
    delete state.latest;
    delete state.lastObservation;
    delete state.turn;
    delete state.clock;
    delete state.lastTurn;
    delete state.lastTtft;
    delete state.turnAborted;
    return;
  }
  if (raw.type === "token_count" && raw.info) {
    state.window = count(raw.info.model_context_window) ?? state.window;
    if (raw.info.last_token_usage) {
      const fields = usageFields(raw.info.last_token_usage);
      // The native client emits an empty usage snapshot when it opens a new context window.
      // Retain the replacement history until the first measured request in that window.
      if (state.compactedBaseline && fields.promptTokens === 0 && !fields.outputTokens) {
        const occupied = count(raw.info.last_token_usage.total_tokens);
        if (occupied !== undefined) state.postCompactOccupied = occupied;
        return;
      }
      const total = count(raw.info.total_token_usage?.total_tokens);
      const changed = (use) => !use || ["promptTokens", "outputTokens", "cachedInputTokens", "thinkingTokens"]
        .some(key => use[key] !== fields[key]);
      const mirror = state.latest && !changed(state.latest) && state.composition?.id === state.latest.stepId;
      // Legacy rollouts have only token_count. Repeated snapshots can arrive after the next tool result.
      if (!mirror && (!state.awaitingContext || state.lastObservation && changed(state.lastObservation)) &&
          (changed(state.lastObservation) || total !== undefined && total !== state.observedTotal)) {
        measureContext(state, { ...fields, stepId: "observation:" + (at ?? offset) + ":" + (total ?? offset), modelId: state.model });
      }
      const clock = state.clock;
      const advanced = total !== state.observedTotal;
      const exactDelta = total > 0 && total === (state.observedTotal ?? 0) + count(raw.info.last_token_usage.total_tokens);
      const emptyBaseline = total === 0 && !fields.promptTokens && !fields.outputTokens;
      if (state.contextWithdrawn) {
        state.observedTotal = total;
        if (!state.turn || !exactDelta || emptyBaseline) return;
        measureContext(state, { ...fields, stepId: "observation:" + (at ?? offset) + ":" + total, modelId: state.model });
        delete state.contextWithdrawn;
      }
      if (clock && !emptyBaseline && (advanced || total === undefined) && !exactDelta) {
        clock.partialUsage = true;
        output.discardObservations?.(clock.id);
      }
      if (clock && clock.id === state.turn && !clock.partialUsage && advanced && exactDelta && fields.outputTokens !== undefined) {
        output.observation?.({ ...fields, stepId: "token-count:" + state.turn + ":" + total,
          stepIndex: offset, turn: state.turn, createdAt: at, modelId: state.model, modelLabel: state.model,
          thinkingEffort: state.effort, usageBasis: "token_count" });
      }
      state.observedTotal = total;
      state.lastObservation = { ...fields, createdAt: at, stepId: state.composition?.id };
    }
    return;
  }
  if (raw.type === "task_started") {
    state.lastToolFailed = false;
    state.turn = turnKey(raw, state);
    noteTurn(state);
    state.window = count(raw.model_context_window) ?? state.window;
    if (state.turn) {
      if (state.clock?.id !== state.turn) state.clock = { id: state.turn, start: at };
      output.start(state.turn, at, state.model, state.effort);
    }
    return;
  }
  if (["agent_message_delta", "agent_reasoning_delta", "agent_reasoning_raw_content_delta"].includes(raw.type) &&
      typeof raw.delta === "string" && raw.delta.length && at && state.clock && turnKey(raw, state) === state.clock.id) {
    if (at >= state.clock.start) state.clock.first ??= at;
    return;
  }
  if (["task_complete", "turn_aborted"].includes(raw.type)) {
    const id = turnKey(raw, state);
    if (state.retiredTurns?.includes(id)) return;
    const clock = state.clock?.id === id ? state.clock : undefined;
    const start = Date.parse(clock?.start);
    const nativeDuration = finite(raw.duration_ms);
    const durationMs = nativeDuration ?? finite(Date.parse(at) - start)
      ?? (finite(raw.started_at) !== undefined && finite(raw.completed_at) !== undefined
        ? finite((raw.completed_at - raw.started_at) * 1000) : undefined);
    const nativeTtft = finite(raw.time_to_first_token_ms);
    const ttftMs = nativeTtft ?? finite(Date.parse(clock?.first) - start);
    const ttftBasis = ttftMs === undefined ? undefined : nativeTtft === undefined ? "observed_delta" : "turn_ttft";
    const status = raw.type === "task_complete" ? "done" : "interrupted";
    state.turnAborted = raw.type === "turn_aborted" || state.lastToolFailed === true;
    if (id) output.complete(id, { at, durationMs, nativeDuration, ttftMs, ttftBasis, status });
    const latency = measurement({ durationMs, ttftMs, status }).ttftMs;
    if (latency !== undefined) state.lastTtft = latency;
    if (id === state.turn) {
      state.lastTurn = { id, durationMs, ttftMs, ttftBasis, status };
      delete state.turn;
      delete state.clock;
    }
  }
}

export function latestUsage(state) {
  const [use, observation] = [state.latest, state.lastObservation];
  if (!use) return observation;
  if (!observation || (use.createdAt ?? "") > (observation.createdAt ?? "")) return use;
  return { ...use, ...observation };
}
