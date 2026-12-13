import { openLog, scanRecentRecords, statLog } from "./log-feed.mjs";
import { pocketAntigravityInput } from "../antigravity/native.mjs";
import { antigravityTrace, codexTrace, foldTurn } from "./run-trace.mjs";
import { toolActivity } from "./tool-activity.mjs";
import { codexToolResult, toolDisplay } from "./tool-display.mjs";
import { acceptedNoticeReceipt, codexNoticePrefix, codexNoticeText } from "../codex/notice.mjs";

const scanLimit = 8 * 1024 * 1024;
const nameOf = (value) => typeof value === "string" && /^[\w.:-]{1,100}$/.test(value) ? value : "tool";
const nativeCall = new Set(["function_call", "custom_tool_call"]);
const nativeResult = new Set(["function_call_output", "custom_tool_call_output"]);
const valueLength = (value) => typeof value === "string" ? value.length : Array.isArray(value) ? value.length : null;


async function locateCodex(fd, anchor, size) {
  const noticeCallId = anchor.startsWith(codexNoticePrefix) ? anchor.slice(codexNoticePrefix.length) : undefined;
  const needle = Buffer.from('"' + (noticeCallId ?? anchor) + '"');
  const found = await scanRecentRecords(fd, "archive:codex", (row, offset) => {
    if (row.type !== "response_item") return;
    const item = row.payload;
    if (noticeCallId && item?.call_id === noticeCallId && nativeResult.has(item.type) && acceptedNoticeReceipt(item)) return { offset };
    if (item?.type === "message" && item.id === anchor) return { offset };
  }, () => true, { beforeOffset: size, budget: size, maxRecordBytes: scanLimit,
    acceptLarge: () => true, accept: line => line.includes(needle) });
  return found.records[0]?.offset;
}

const userInput = Buffer.from('"USER_INPUT"');
const plannerReply = Buffer.from('"PLANNER_RESPONSE"');
const systemMessage = Buffer.from('"SYSTEM_MESSAGE"');
const pocketTag = Buffer.from("[来自手机 AgentPocket");

async function antigravityTurnRange(fd, anchor, size) {
  const match = /^ag-(\d+)$/.exec(anchor);
  const index = Number(match?.[1]);
  if (!Number.isSafeInteger(index)) return;
  let nextTurn, selected;
  await scanRecentRecords(fd, "archive:antigravity", (row, offset) => {
    const boundary = (row.type === "USER_INPUT" && ["USER_EXPLICIT", "USER"].includes(row.source)) ||
      Boolean(pocketAntigravityInput(row));
    if (!selected && (row.step_index ?? offset) === index &&
        (boundary || row.type === "PLANNER_RESPONSE" && row.source === "MODEL" && row.status === "DONE")) {
      selected = { end: nextTurn ?? size };
    }
    if (!boundary) return;
    if (selected) return { offset };
    nextTurn = offset;
  }, entry => {
    selected.start = entry.offset;
    return true;
  }, {
    beforeOffset: size, budget: size, maxRecordBytes: scanLimit, acceptLarge: () => true,
    accept(line, offset) {
      if (offset === index || line.includes(userInput) || line.includes(systemMessage) && line.includes(pocketTag)) return true;
      if (!line.includes(plannerReply)) return false;
      const prefix = /"step_index"\s*:\s*(\d+)/.exec(line.toString("utf8", 0, 192));
      return !prefix || Number(prefix[1]) === index;
    },
  });
  if (!selected) return;
  return { start: selected.start ?? 0, end: selected.end, partial: selected.start === undefined };
}

async function codexTurnStart(fd, anchorOffset, threadId) {
  let userOffset;
  const found = await scanRecentRecords(fd, "archive:codex", (row, offset) => {
    const item = row.payload;
    if (row.type === "response_item" && item?.role === "user") userOffset ??= offset;
    if (row.type !== "event_msg" || !item || (item.thread_id && threadId && item.thread_id !== threadId)) return;
    if (item.type === "task_started") return { start: offset };
    if (item.type === "task_complete" || item.type === "turn_aborted") return { start: userOffset ?? anchorOffset };
  }, () => true, { beforeOffset: anchorOffset, budget: anchorOffset,
    accept: line => line.includes('"user"') || line.includes('"task_started"') ||
      line.includes('"task_complete"') || line.includes('"turn_aborted"') });
  return found.records[0]?.start ?? userOffset ?? 0;
}

// Native records can span read blocks. Keep at most one unfinished record alongside the block.
async function* turnLines(fd, start, end) {
  let parts = [], offset = start;
  for (let pos = start; pos < end;) {
    const buf = Buffer.allocUnsafe(Math.min(256 * 1024, end - pos));
    const { bytesRead } = await fd.read(buf, 0, buf.length, pos);
    if (!bytesRead) break;
    const data = buf.subarray(0, bytesRead);
    let from = 0;
    for (let nl; (nl = data.indexOf(10, from)) >= 0; from = nl + 1) {
      const part = data.subarray(from, nl);
      const line = parts.length ? Buffer.concat([...parts, part]) : part;
      yield { line, offset };
      offset = pos + nl + 1;
      parts = [];
    }
    if (from < bytesRead) parts.push(data.subarray(from));
    pos += bytesRead;
  }
}

const fileStamp = info => [info.dev, info.ino, info.birthtimeNs, info.size, info.mtimeNs, info.ctimeNs].join(":");

// verifyAnchor receives the native record, byte offset and explicit range's file stat.
export async function readTurnTools(file, platform, anchor, { located, restore, owner, threadId, range, verifyAnchor } = {}) {
  const fd = await openLog(file);
  try {
    if (range !== undefined) {
      const { start, end } = range ?? {};
      const before = await fd.stat({ bigint: true });
      if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start < 0 || start >= end || end > before.size) {
        return { availability: "unavailable", tools: [] };
      }
      const verify = verifyAnchor && ((row, offset) => verifyAnchor(row, offset, before));
      const result = await collectTurnTools(turnLines(fd, start, end), platform, anchor, {
        restore, owner, threadId, range, verifyAnchor: verify,
      });
      const current = await (file?.open && !file.stat ? fd.stat({ bigint: true }) : statLog(file, { bigint: true })).catch(() => undefined);
      return current && fileStamp(current) === fileStamp(before) ? result : { availability: "unavailable", tools: [] };
    }
    const size = (await fd.stat()).size;
    range = { start: 0, end: size, partial: false };
    if (platform === "antigravity") {
      range = await antigravityTurnRange(fd, anchor, size);
      if (!range) return { availability: "unavailable", tools: [] };
    } else if (size > scanLimit) {
      const offset = located ?? (/^codex-\d+$/.test(anchor) ? Number(anchor.slice(6)) : await locateCodex(fd, anchor, size));
      if (!Number.isSafeInteger(offset) || offset < 0 || offset >= size) return { availability: "unavailable", tools: [] };
      range.start = await codexTurnStart(fd, offset, threadId);
    }
    return await collectTurnTools(turnLines(fd, range.start, range.end), platform, anchor, { restore, owner, threadId, range, verifyAnchor });
  } finally { await fd.close(); }
}

async function collectTurnTools(lines, platform, anchor, { restore, owner, threadId, range, verifyAnchor }) {
  const items = new Map();
  const noticeCallId = platform === "codex" && anchor.startsWith(codexNoticePrefix)
    ? anchor.slice(codexNoticePrefix.length) : undefined;
  let noticeCallSeen = false;
  let evidence = foldTurn(undefined, Infinity);
  const codex = platform === "codex";
  let matched = false, nativeBoundary = false, anchorTurn, complete = false, truncated = range.partial ?? false;
  function finish() {
    if (matched) {
      const { changes, steps, activities } = evidence.snapshot(Infinity);
      const tools = codex ? [...items.values()].filter(tool => !tool.turnId || tool.turnId === anchorTurn) :
        activities.map(({ id, name, title, state, at, finishedAt, durationMs, summary, detailSummary, toolKind, target, exitCode, detailAvailable, hasDiff }) => ({
        id, detailSummary, toolKind, target, exitCode, detailAvailable,
        ...(hasDiff ? { hasDiff: true } : {}),
        name: nameOf(name), title, status: state, startedAt: at, finishedAt, durationMs, summary,
      }));
      const links = new Map(activities.filter(tool => tool.subagentLink).map(tool => [tool.id, tool.subagentLink]));
      return {
        availability: !codex && !tools.length ? "unavailable" : truncated ? "partial" : "recorded",
        complete: complete && (codex || !evidence.hasForegroundWork()), tools: tools.map(tool => ({ ...tool, ...owner,
          ...(links.has(tool.id) && { subagentLink: links.get(tool.id) }) })),
        ...(changes ? { changes } : {}), ...(!codex && steps ? { steps } : {}),
      };
    }
    items.clear();
    noticeCallSeen = false;
    evidence = foldTurn(undefined, Infinity);
    nativeBoundary = false;
    complete = false;
    truncated = range?.partial ?? false;
  }
  function add(id, value) {
    items.set(id, value);
  }

  for await (const { line, offset } of lines) {
    let row;
    try { row = JSON.parse(line.toString("utf8")); } catch { continue; }
    const nativeRow = row;
    if (restore) {
      const value = restore(row);
      row = value?.then ? await value : value;
    }
    const signal = codex ? codexTrace(row, offset, threadId) : antigravityTrace(row, offset, Infinity);
    if (codex && ((row.type === "event_msg" && threadId && row.payload?.thread_id && row.payload.thread_id !== threadId) ||
        (typeof nativeBoundary === "string" && signal?.nativeTurn && signal.nativeTurn !== nativeBoundary && signal.boundary !== "start"))) continue;
    const activity = signal && !signal.boundary && evidence.apply(signal);
    if (codex && activity) {
      const { id, state, at, ...fields } = activity;
      add(id, { ...items.get(id), ...fields, id, status: state, startedAt: items.get(id)?.startedAt ?? at });
    }
    if (codex) {
      const item = row?.payload;
      if (row?.type === "event_msg" && item?.type === "task_started") {
        const result = finish();
        if (result) return result;
        nativeBoundary = item.turn_id ?? true;
        evidence = foldTurn(signal, Infinity);
      } else if (row?.type === "event_msg" && ["task_complete", "turn_aborted"].includes(item?.type)) {
        complete = item.type === "task_complete";
        const result = finish();
        if (result) return result;
      } else if (row?.type === "response_item") {
        if (item?.type === "message" && ["user", "assistant"].includes(item.role)) {
          if (item.role === "user" && !nativeBoundary) {
            const result = finish();
            if (result) return result;
          }
          if (String(item.id ?? "codex-" + offset) === anchor) {
            if (verifyAnchor && !await verifyAnchor(nativeRow, offset)) return { availability: "unavailable", tools: [] };
            matched = true;
            anchorTurn = item.internal_chat_message_metadata_passthrough?.turn_id ?? nativeBoundary;
          }
        } else if (typeof item?.call_id === "string" && nativeCall.has(item.type)) {
          if (item.call_id === noticeCallId && codexNoticeText(item)) noticeCallSeen = true;
          add(item.call_id, { id: item.call_id, ...toolActivity(item.name, item.arguments ?? item.input), name: nameOf(item.name), title: toolDisplay(item.name, item.arguments ?? item.input),
            status: "running", startedAt: row.timestamp });
        } else if (typeof item?.call_id === "string" && nativeResult.has(item.type)) {
          if (noticeCallSeen && item.call_id === noticeCallId && acceptedNoticeReceipt(item)) {
            if (verifyAnchor && !await verifyAnchor(nativeRow, offset)) return { availability: "unavailable", tools: [] };
            matched = true;
            anchorTurn = item.internal_chat_message_metadata_passthrough?.turn_id ?? nativeBoundary;
          }
          const call = items.get(item.call_id);
          if (!call) continue;
          const elapsed = Date.parse(row.timestamp) - Date.parse(call.startedAt);
          add(item.call_id, { ...call, ...codexToolResult(item), finishedAt: row.timestamp,
            ...(Number.isFinite(elapsed) && elapsed >= 0 ? { durationMs: elapsed } : {}),
            resultLength: valueLength(item.output) });
        }
      }
    } else if (platform === "antigravity") {
      if (signal?.boundary === "start" || pocketAntigravityInput(row)) {
        const result = finish();
        if (result) return result;
        if ("ag-" + (row.step_index ?? offset) === anchor) {
          if (verifyAnchor && !await verifyAnchor(nativeRow, offset)) return { availability: "unavailable", tools: [] };
          matched = true;
        }
      } else if (row?.source === "MODEL" && row.type === "PLANNER_RESPONSE") {
        if (signal?.calls?.length || row.truncated_fields?.includes?.("tool_calls")) {
          complete = false;
          if (row.truncated_fields?.includes?.("tool_calls")) truncated = true;
        } else if (signal?.boundary === "end") complete = true;
        if (row.status === "DONE" && "ag-" + (row.step_index ?? offset) === anchor) {
          if (verifyAnchor && !await verifyAnchor(nativeRow, offset)) return { availability: "unavailable", tools: [] };
          matched = true;
        }
      }
    }
  }
  const match = finish();
  if (match) return match;
  return { availability: "unavailable", tools: [] };
}
