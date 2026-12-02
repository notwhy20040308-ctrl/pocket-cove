import { logRecentRecords, openLog } from "./log-feed.mjs";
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


async function locate(file, platform, anchor) {
  const codex = platform === "codex";
  const noticeCallId = codex && anchor.startsWith(codexNoticePrefix) ? anchor.slice(codexNoticePrefix.length) : undefined;
  const needle = Buffer.from('"' + (noticeCallId ?? anchor) + '"');
  const ord = !codex && /^ag-\d+$/.test(anchor) ? Number(anchor.slice(3)) : undefined;
  if (!codex && !Number.isSafeInteger(ord)) return undefined;
  const found = await logRecentRecords(file, "archive:" + platform, (row, offset) => {
    if (codex && row.type === "response_item") {
      const item = row.payload;
      if (noticeCallId && item?.call_id === noticeCallId && nativeResult.has(item.type) && acceptedNoticeReceipt(item)) return { offset };
      if (item?.type === "message" && item.id === anchor) return { offset };
    }
    if (!codex && ["USER_INPUT", "PLANNER_RESPONSE"].includes(row.type) && (row.step_index ?? offset) === ord) return { offset };
  }, () => true, {
    budget: 160 * 1024 * 1024,
    accept: (line, offset) => codex ? line.includes(needle) : offset === ord ||
      Number(/"step_index"\s*:\s*(\d+)/.exec(line.subarray(0, 192).toString())?.[1]) === ord,
  });
  return found.records[0]?.offset;
}

export async function readTurnTools(file, platform, anchor, { located, restore, owner } = {}) {
  const fd = await openLog(file);
  let data, start;
  try {
    const size = (await fd.stat()).size;
    const offset = located ?? (platform === "codex" && /^codex-\d+$/.test(anchor) ? Number(anchor.slice(6)) : NaN);
    const anchored = Number.isSafeInteger(offset) && offset < size;
    start = anchored ? Math.max(0, offset - scanLimit / 2) : Math.max(0, size - scanLimit);
    const end = anchored ? Math.min(size, offset + scanLimit / 2) : size;
    data = Buffer.allocUnsafe(end - start);
    const { bytesRead } = await fd.read(data, 0, data.length, start);
    data = data.subarray(0, bytesRead);
  } finally { await fd.close(); }

  const items = new Map();
  const noticeCallId = platform === "codex" && anchor.startsWith(codexNoticePrefix)
    ? anchor.slice(codexNoticePrefix.length) : undefined;
  let noticeCallSeen = false;
  let evidence = foldTurn();
  const codex = platform === "codex";
  let matched = false, nativeBoundary = false, complete = false, truncated = start > 0, antigravityCalls = 0;
  function finish() {
    if (matched) {
      const { changes, steps, activities } = evidence.snapshot(64);
      const tools = codex ? [...items.values()] : activities.map(({ id, name, title, state, at, finishedAt, durationMs, summary, detailSummary, toolKind, target, exitCode, detailAvailable, hasDiff }) => ({
        id, detailSummary, toolKind, target, exitCode, detailAvailable,
        ...(hasDiff ? { hasDiff: true } : {}),
        name: nameOf(name), title, status: state, startedAt: at, finishedAt, durationMs, summary,
      }));
      return {
        availability: !codex && !tools.length ? "unavailable" : truncated ? "partial" : "recorded",
        complete: complete && (codex || !evidence.hasForegroundWork()), tools: tools.map(tool => ({ ...tool, ...owner })),
        ...(changes ? { changes } : {}), ...(!codex && steps ? { steps } : {}),
      };
    }
    items.clear();
    noticeCallSeen = false;
    evidence = foldTurn();
    nativeBoundary = false;
    complete = false;
    truncated = false;
    antigravityCalls = 0;
  }
  function add(id, value) {
    if (items.size < 64 || items.has(id)) items.set(id, value);
    else truncated = true;
  }

  let pos = start > 0 ? data.indexOf(10) + 1 : 0;
  while (pos < data.length) {
    const offset = start + pos;
    const end = data.indexOf(10, pos);
    if (end < 0) break;
    const line = data.subarray(pos, end);
    pos = end + 1;
    let row;
    try { row = JSON.parse(line.toString("utf8")); } catch { continue; }
    if (restore) {
      const value = restore(row);
      row = value?.then ? await value : value;
    }
    const signal = codex ? codexTrace(row, offset) : antigravityTrace(row, offset, 64);
    if (signal && !signal.boundary) evidence.apply(signal);
    if (codex) {
      const item = row?.payload;
      if (row?.type === "event_msg" && item?.type === "task_started") {
        const result = finish();
        if (result) return result;
        nativeBoundary = true;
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
          if (String(item.id ?? "codex-" + offset) === anchor) matched = true;
        } else if (typeof item?.call_id === "string" && nativeCall.has(item.type)) {
          if (item.call_id === noticeCallId && codexNoticeText(item)) noticeCallSeen = true;
          add(item.call_id, { id: item.call_id, ...toolActivity(item.name, item.arguments ?? item.input), name: nameOf(item.name), title: toolDisplay(item.name, item.arguments ?? item.input),
            status: "running", startedAt: row.timestamp });
        } else if (typeof item?.call_id === "string" && nativeResult.has(item.type)) {
          if (noticeCallSeen && item.call_id === noticeCallId && acceptedNoticeReceipt(item)) matched = true;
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
        if ("ag-" + (row.step_index ?? offset) === anchor) matched = true;
      } else if (row?.source === "MODEL" && row.type === "PLANNER_RESPONSE") {
        if (signal?.calls?.length || row.truncated_fields?.includes?.("tool_calls")) {
          complete = false;
          antigravityCalls += row.tool_calls?.length ?? 0;
          if (antigravityCalls > 64 || row.truncated_fields?.includes?.("tool_calls")) truncated = true;
        } else if (signal?.boundary === "end") complete = true;
        if (row.status === "DONE" && "ag-" + (row.step_index ?? offset) === anchor) matched = true;
      }
    }
  }
  const match = finish();
  if (match) return match;
  if (start > 0 && located === undefined && !/^codex-\d+$/.test(anchor)) {
    const offset = await locate(file, platform, anchor);
    if (offset !== undefined) return readTurnTools(file, platform, anchor, { located: offset, restore, owner });
  }
  return { availability: "unavailable", tools: [] };
}
