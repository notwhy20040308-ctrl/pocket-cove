import { projectTurnUsage } from "../../application/turn-usage.mjs";
import { safeDisplay } from "../../application/rich-text.mjs";
import { sha } from "../../shared/common.mjs";
import { count, time } from "../../application/telemetry-metrics.mjs";
import { countVisibleText } from "./local-token-count.mjs";

const unknown = { value: null, basis: "unknown" };
const measured = value => value === undefined ? unknown : { value, basis: "measured" };
const estimated = value => ({ value, basis: "estimated" });
const textCount = text => text ? countVisibleText(text) : 0;
const segmenter = new Intl.Segmenter(undefined, { granularity: "grapheme" });
const itemId = value => typeof value === "string" && /^[\w.:-]{1,160}$/.test(value) ? value : undefined;
const parts = value => Array.isArray(value) ? value : value === undefined ? [] : [value];
const textOf = block => typeof block === "string" ? block : typeof block?.text === "string" ? block.text : "";
const image = block => ["image", "input_image", "local_image"].includes(block?.type);
const generated = new Set(["reasoning", "function_call", "custom_tool_call", "web_search_call",
  "local_shell_call", "mcp_tool_call", "image_generation_call", "sandbox_command"]);
const toolResult = new Set(["function_call_output", "custom_tool_call_output"]);
const mirrors = new Set(["UserMessage", "user_message"]);

function visible(blocks) {
  return parts(blocks).map(textOf).join("");
}

function preview(text) {
  const sanitized = text.slice(0, 2048)
    .replace(/(?:[A-Za-z]:[\\/]|\\\\|file:\/\/\/|(?<![\w:/])\/(?:[\w.-]+\/)+)[^\s"'<>]+/g, "[路径]")
    .replace(/data:image\/[^\s]+/gi, "[图片]");
  return Array.from(safeDisplay(sanitized).replace(/\s+/g, " ").trim()).slice(0, 96).join("");
}

function inputMeasurement(blocks, nativeTokens, imageTokens, incomplete) {
  const visibleText = visible(blocks);
  const missing = incomplete || parts(blocks).some(block => block && !textOf(block) && !image(block) &&
    !["text", "input_text", "output_text"].includes(block.type));
  if (nativeTokens !== undefined && !missing) return measured(nativeTokens);
  const pictures = parts(blocks).some(image);
  const known = textCount(visibleText) + (pictures ? imageTokens ?? 0 : 0);
  if (missing || pictures && imageTokens === undefined) return known ? { value: known, basis: "partial" } : unknown;
  return pictures && !visibleText ? measured(imageTokens) : estimated(known);
}

function shapeUsage(raw) {
  return JSON.stringify([raw.input_tokens, raw.cached_input_tokens, raw.output_tokens, raw.reasoning_output_tokens]);
}

export function initialRoundState() {
  return { epochId: "origin", epochs: [{ epochId: "origin", startedAt: null, inheritedTokens: null, sequence: 0 }] };
}

export function readRoundRecord(record, state, store, sequence, sessionId) {
  const { type, payload: raw, at } = record;
  if (type === "session_meta") {
    const owner = itemId(raw.id ?? raw.session_id);
    if (owner && owner !== sessionId) {
      state.foreign = true;
    } else {
      if (owner === sessionId) delete state.foreign;
      if (!state.metaSeen) {
        state.metaSeen = true;
        state.epochs[0].startedAt = time(raw.timestamp) ?? at ?? null;
      }
    }
    return;
  }
  const explicitOwner = itemId(raw.thread_id ?? raw.session_id);
  if (explicitOwner && explicitOwner !== sessionId) return;
  if (state.foreign) {
    if (explicitOwner !== sessionId) return;
    state.foreign = false;
  }

  const meta = raw.internal_chat_message_metadata_passthrough;
  const explicitTurn = itemId(raw.turn_id ?? meta?.turn_id);
  if (explicitTurn && store.retired(explicitTurn)) return;
  let turnId = explicitTurn ?? state.turn;
  const prior = explicitTurn && explicitTurn !== state.turn ? store.anchor(explicitTurn) : undefined;
  let epochId = prior?.epochId ?? state.epochId;
  const fact = (key, fields = {}) => {
    if (turnId) store.put({ eventId: key, sequence, turnId, epochId, at, ...fields });
    else if (fields.kind === "receipt" || fields.kind === "user") {
      store.put({ eventId: key, sequence, turnId: null, epochId, at, ...fields, title: undefined });
    }
  };

  if (type === "turn_context" || type === "event_msg" && ["task_started", "turn_started"].includes(raw.type)) {
    if (!explicitTurn) return;
    // A replayed task_started after compaction belongs to its original epoch.
    if (type === "event_msg" && store.get("start:" + explicitTurn)) return;
    turnId = explicitTurn;
    epochId = state.epochId;
    state.turn = turnId;
    fact((type === "turn_context" ? "context:" + epochId + ":" : "start:") + turnId);
    return;
  }

  if (type === "compacted") {
    const key = itemId(raw.compaction_response_id ?? raw.window_id ?? raw.id) ?? String(sequence);
    const next = "compact:" + key;
    if (store.get("retired-" + next) || state.epochs.some(epoch => epoch.epochId === next)) return;
    if (turnId) fact("boundary:" + key, { kind: "boundary", status: "continued" });
    state.epochId = next;
    state.epochs.push({ epochId: next, startedAt: at ?? null,
      inheritedTokens: count(raw.inherited_tokens ?? raw.summary_tokens) ?? null, sequence });
    return;
  }

  if (type === "token_usage_record" && raw.usage) {
    const id = itemId(raw.response_id);
    if (id) fact("receipt:" + id, { kind: "receipt", value: count(raw.usage.output_tokens), usage: shapeUsage(raw.usage) });
    else if (turnId) fact("unidentified:" + sequence, { kind: "gap" });
    return;
  }

  if (type === "event_msg" && raw.type === "token_count" && raw.info?.last_token_usage) {
    const usage = raw.info.last_token_usage;
    const delta = count(usage.total_tokens);
    const total = count(raw.info.total_token_usage?.total_tokens);
    const priorTotal = state.observedTotal;
    if (total !== undefined) state.observedTotal = total;
    if (!turnId || total === priorTotal || total === 0) return;
    const exact = delta > 0 && total === (priorTotal ?? 0) + delta;
    fact("observation:" + turnId + ":" + (total ?? sequence), {
      kind: "observation", value: exact ? count(usage.output_tokens) : undefined, usage: shapeUsage(usage),
    });
    return;
  }

  if (type === "event_msg" && raw.type === "thread_rolled_back") {
    const turns = count(raw.num_turns ?? raw.turns);
    if (!turns) return;
    const key = "rollback:" + (itemId(raw.id ?? raw.operation_id) ?? at ?? sequence);
    if (store.get(key)) return;
    const begin = store.rollback(turns);
    store.put({ eventId: key, sequence, turnId: null, epochId, kind: "rollback" });
    if (begin !== undefined) {
      for (const epoch of state.epochs.filter(epoch => epoch.sequence >= begin)) {
        store.put({ eventId: "retired-" + epoch.epochId, sequence, turnId: null, kind: "retired" });
      }
      state.epochs = state.epochs.filter(epoch => epoch.sequence < begin);
      state.epochId = state.epochs.at(-1).epochId;
    }
    delete state.turn;
    return;
  }

  if (type === "event_msg" && raw.type === "collab_agent_spawn_end") {
    const child = itemId(raw.new_agent_id ?? raw.receiver_thread_id);
    if (child) fact("spawn:" + child, { kind: "spawn", childId: child });
    return;
  }

  if (type === "event_msg" && ["task_complete", "turn_completed", "turn_aborted", "task_failed"].includes(raw.type)) {
    if (!turnId) return;
    const done = ["task_complete", "turn_completed"].includes(raw.type);
    const final = done && typeof raw.last_agent_message === "string" && raw.last_agent_message.length
      ? finalMeasurement(raw.last_agent_message) : undefined;
    if (turnId === state.turn) delete state.turn;
    fact("end:" + turnId, { kind: "end", status: done ? "completed" : "interrupted", final });
    return;
  }

  if (type === "event_msg" && raw.type === "item_completed") {
    if (raw.item?.type === "AgentMessage" && raw.item.phase === "final_answer" && raw.item.content !== undefined) {
      fact("final:" + (itemId(raw.item.id) ?? sequence), {
        kind: "final", final: finalMeasurement(visible(raw.item.content), count(raw.content_token_count)),
      });
    } else if (mirrors.has(raw.item?.type)) {
      noteUser(raw.item, raw.item.content, undefined, count(raw.content_token_count), true);
    }
    return;
  }
  if (type === "event_msg" && raw.type === "user_message") {
    const content = [raw.message, ...parts(raw.images).map(() => ({ type: "image" })),
      ...parts(raw.local_images).map(() => ({ type: "image" }))].filter(value => value !== undefined);
    noteUser(raw, content, undefined, count(raw.content_token_count), true);
    return;
  }
  if (type === "event_msg" && /^(?:agent_message|agent_reasoning|agent_reasoning_raw_content)_delta$/.test(raw.type)) {
    if (turnId && raw.delta) fact("delta:" + (itemId(raw.id) ?? sequence), { kind: "generated" });
    return;
  }
  if (type !== "response_item") return;
  const id = itemId(raw.id) ?? itemId(raw.call_id) ?? sequence;
  if (raw.type === "message" && raw.role === "user") {
    const blocks = parts(raw.content);
    const kinds = meta?.content_item_kinds;
    const isUser = (block, index) => {
      if (typeof kinds?.[index] === "string") return kinds[index].startsWith("user.");
      return !/^(?:# AGENTS\.md instructions\b|<environment_context>|<user_instructions>)/i.test(textOf(block));
    };
    const userBlocks = blocks.filter(isUser);
    const other = blocks.filter((block, index) => !isUser(block, index));
    if (userBlocks.length || raw.truncated) noteUser(raw, userBlocks, id, undefined, false);
    if (other.length && turnId) fact("other:" + id, { kind: "input", metric: "otherInputTokens", value: inputMeasurement(other) });
  } else if (raw.type === "agent_message" || toolResult.has(raw.type) || raw.type === "message" && ["developer", "system"].includes(raw.role)) {
    if (!turnId) return;
    const metric = raw.type === "agent_message" ? "agentReportTokens" : toolResult.has(raw.type) ? "toolTokens" : "otherInputTokens";
    const blocks = toolResult.has(raw.type) ? raw.output : raw.content;
    fact("input:" + raw.type + ":" + id, { kind: "input", metric,
      value: inputMeasurement(blocks, count(raw.content_token_count), undefined, raw.truncated || blocks === undefined) });
  } else if (raw.type === "message" && raw.role === "assistant" && raw.phase === "final_answer") {
    fact("final:" + id, { kind: "final", final: raw.truncated || raw.content === undefined ? { tokens: unknown, chars: unknown }
      : finalMeasurement(visible(raw.content), count(raw.content_token_count)) });
  } else if (generated.has(raw.type) || raw.type === "message" && raw.role === "assistant") {
    if (turnId) fact("generated:" + raw.type + ":" + id, { kind: "generated" });
  }

  function noteUser(item, blocks, id, nativeCount, mirror) {
    const text = visible(blocks);
    const key = id ?? itemId(item.id ?? item.message_id) ?? sequence;
    fact("user:" + (mirror ? "event:" : "item:") + key, { kind: "user", mirror,
      digest: sha(text.trim()), title: preview(text),
      value: inputMeasurement(blocks, nativeCount ?? count(item.content_token_count),
        count(item.image_tokens ?? item.image_token_count), item.truncated) });
  }
}

function finalMeasurement(text, nativeTokens) {
  let chars = 0;
  for (const _ of segmenter.segment(text)) chars++;
  return { digest: sha(text), tokens: nativeTokens === undefined ? estimated(textCount(text)) : measured(nativeTokens),
    chars: measured(chars) };
}

export function buildRoundRows(facts) {
  const turns = new Map();
  for (const entry of facts) {
    if (!entry.turnId) continue;
    const group = turns.get(entry.turnId) ?? [];
    group.push(entry);
    turns.set(entry.turnId, group);
  }
  const events = [];
  for (const entries of turns.values()) {
    const paired = new Set();
    const grouped = new Map();
    const receipts = entries.filter(entry => entry.kind === "receipt");
    const users = entries.filter(entry => entry.kind === "user" && !entry.mirror);
    const hasBoundary = entries.some(entry => entry.kind === "boundary");
    const anchored = entries.some(entry => entry.eventId.startsWith("start:") || entry.eventId.startsWith("context:") || entry.kind === "user");
    let priorUnreceived = false;
    let earlierFinal;
    for (const entry of entries) {
      const segment = grouped.get(entry.epochId) ?? [];
      segment.push(entry);
      grouped.set(entry.epochId, segment);
    }
    const skipped = new Set();
    for (const entry of entries) {
      if (entry.kind !== "user" || !entry.mirror) continue;
      const match = users.find(user => !paired.has(user.eventId) && user.epochId === entry.epochId && user.digest === entry.digest);
      if (!match) continue;
      paired.add(match.eventId);
      if (entry.value.basis === "measured" && match.value.basis !== "partial" && match.value.basis !== "unknown") {
        match.value = entry.value;
      }
      skipped.add(entry.eventId);
    }
    const matchedReceipts = new Set();
    for (const entry of entries) {
      if (entry.kind !== "observation") continue;
      const matches = receipts.filter(receipt => !matchedReceipts.has(receipt.eventId) && receipt.usage === entry.usage);
      const match = matches.filter(receipt => receipt.sequence < entry.sequence).at(-1) ?? matches[0];
      if (match) {
        matchedReceipts.add(match.eventId);
        skipped.add(entry.eventId);
      }
    }
    for (const segment of grouped.values()) {
      let final;
      let end;
      const first = segment[0];
      const active = segment.some(entry => entry.kind === "receipt" || entry.kind === "observation" || entry.kind === "generated" || entry.kind === "final");
      const output = [];
      let pending = false;
      for (const entry of segment) {
        if (skipped.has(entry.eventId)) continue;
        if (entry.kind === "boundary") {
          if (pending) {
            output.push(unknown);
            priorUnreceived = true;
          }
          pending = false;
        }
        if (entry.kind === "generated") pending = true;
        if (["receipt", "observation", "gap"].includes(entry.kind)) {
          if (priorUnreceived) {
            output.push(unknown);
            priorUnreceived = false;
          } else {
            output.push(measured(entry.value));
          }
          pending = false;
        }
        if (entry.kind === "final") final = entry.final;
        if (entry.kind === "end") {
          end = entry;
          if (entry.final?.digest !== earlierFinal) final ??= entry.final;
        }
        const metrics = entry.kind === "user" ? { userTokens: entry.value }
          : entry.kind === "input" ? { [entry.metric]: entry.value, intermediateTokens: entry.value } : undefined;
        events.push({ ...entry, status: entry.status ?? (!anchored && entry === first ? "unknown" : undefined), metrics });
      }
      if (pending || active && output.length === 0 || end && !output.length && end.status === "completed" && !hasBoundary) output.push(unknown);
      if (output.length || final) {
        const last = segment.at(-1);
        for (const [index, value] of output.entries()) {
          events.push({ ...last, eventId: "output:" + last.eventId + ":" + index, status: undefined, metrics: { outputTokens: value } });
        }
        if (final) {
          earlierFinal = final.digest;
          events.push({ ...last, eventId: "final-metrics:" + last.eventId, status: undefined,
            metrics: { finalTokens: final.tokens, finalChars: final.chars } });
        }
      }
    }
  }
  const rows = projectTurnUsage(events);
  for (const row of rows) {
    const { outputTokens: output, finalTokens: final } = row.metrics;
    if (output || final) {
      row.metrics.processTokens = output?.basis === "measured" && final?.value !== null && final?.value !== undefined && final.value <= output.value
        ? { value: output.value - final.value, basis: final.basis } : unknown;
    }
  }
  return rows;
}
