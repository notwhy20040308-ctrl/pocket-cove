import { DatabaseSync } from "node:sqlite";
import { open } from "node:fs/promises";
import { isDeepStrictEqual } from "node:util";
import { needsFullContent } from "./full-transcript.mjs";
import { belongsToSession, questionStep as genericStep } from "./question-answer.mjs";
import { field, wire } from "./sqlite-fallback.mjs";

const input = 14, planner = 15, done = 3;
const types = { USER_INPUT: input, PLANNER_RESPONSE: planner, GENERIC: genericStep };
const source = { USER_INPUT: "USER_EXPLICIT", PLANNER_RESPONSE: "MODEL", GENERIC: "MODEL" };
const executionIdPattern = /^[\w-]{8,128}$/;
const maxStepBytes = 4 * 1024 * 1024;
const string = value => value instanceof Uint8Array ? Buffer.from(value).toString("utf8") : "";
const execution = metadata => string(field(metadata, 12));
const validStep = record => Number.isSafeInteger(record.step_index) && record.step_index >= 0;
const isOwnInput = record => record.type === "USER_INPUT" && record.source === "USER_EXPLICIT" && record.status === "DONE";
const belongsToExport = (record, id) => ![record.cascade_id, record.cascadeId, record.metadata?.cascade_id, record.metadata?.cascadeId]
  .some(owner => owner != null && owner !== "" && owner !== id);

export function stepCreatedAt(metadata) {
  const stamp = field(metadata, 1), seconds = field(stamp, 1);
  if (typeof seconds === "bigint") return Number(seconds) * 1000 + Math.floor(Number(field(stamp, 2) ?? 0n) / 1e6);
}

// One interval per input/system/error boundary, independent of the exported page or SSE cursor.
export function sqliteHistoryTurns(db, id) {
  // Walk the ordered step index from the cursor. Combining the step-type indexes
  // otherwise sorts all earlier candidates (including large metadata) for LIMIT 1.
  const boundary = `(+step_type IN (14,17,101) OR (+step_type=15 AND +status IN (4,6,7,12)))`;
  const before = db.prepare(`SELECT idx,step_type,status,metadata FROM steps
    WHERE idx<=? AND ${boundary} ORDER BY idx DESC LIMIT 1`);
  const after = db.prepare(`SELECT idx FROM steps WHERE idx>? AND ${boundary} ORDER BY idx LIMIT 1`);
  let start = Infinity, end = -Infinity, anchor;
  return row => {
    if (!row || !belongsToSession(row.metadata, id)) return;
    if (row.step_type === input) return row.status === done ? "ag-" + row.idx : undefined;
    if (row.step_type === planner ? row.status !== done
      : row.step_type !== genericStep || ![3,4,7].includes(row.status)) return;
    const executionId = execution(row.metadata);
    if (!executionIdPattern.test(executionId)) return;
    if (row.idx < start || row.idx >= end) {
      const prior = before.get(row.idx);
      start = prior?.idx ?? -Infinity;
      end = after.get(row.idx)?.idx ?? Infinity;
      anchor = prior?.step_type === input && prior.status === done && belongsToSession(prior.metadata, id)
        ? prior : undefined;
    }
    if (anchor && execution(anchor.metadata) === executionId) return "ag-" + anchor.idx;
  };
}

function exportedExecution(record) {
  return [record.execution_id, record.executionId, record.metadata?.execution_id, record.metadata?.executionId]
    .filter(value => value !== undefined && value !== null && value !== "");
}

function transcriptOnlyTurns(file, id) {
  const block = 256 * 1024;
  const stop = new Set(["USER_INPUT", "SYSTEM_MESSAGE", "ERROR_MESSAGE"]);
  const interrupted = new Set(["CANCELED", "CANCELLED", "INTERRUPTED", "CLEARED", "ERROR", "FAILED", "INVALID"]);
  let opening, window;
  async function scan(start) {
    const fd = await (opening ??= open(file, "r"));
    const left = Math.max(0, start - block);
    const data = Buffer.alloc(start + block - left);
    const { bytesRead } = await fd.read(data, 0, data.length, left);
    const rows = new Map();
    let anchor, last = -2;
    const body = data.subarray(0, bytesRead);
    let cursor = left ? body.indexOf(10) + 1 : 0;
    while (cursor < body.length) {
      const end = body.indexOf(10, cursor);
      if (end < 0) break;
      const offset = left + cursor;
      const line = body.subarray(cursor, end);
      cursor = end + 1;
      let record;
      try { record = JSON.parse(line); } catch { /* A damaged row breaks continuity. */ }
      if (!record || !validStep(record) || !belongsToExport(record, id)) { anchor = undefined; last = -2; continue; }
      const idx = record.step_index;
      if (idx !== last + 1 || stop.has(record.type) ||
        (record.type === "PLANNER_RESPONSE" && interrupted.has(record.status))) anchor = undefined;
      last = idx;
      const [exec, ...rest] = exportedExecution(record);
      if (exec === undefined) continue;
      if (typeof exec !== "string" || !executionIdPattern.test(exec) || rest.some(value => value !== exec)) {
        anchor = undefined;
        continue;
      }
      if (anchor?.exec !== exec) anchor = undefined;
      if (isOwnInput(record)) anchor = { exec, idx };
      else if (anchor && !stop.has(record.type) && record.source === "MODEL" && offset >= start &&
        (record.type !== "PLANNER_RESPONSE" || record.status === "DONE")) {
        rows.set(offset, "ag-" + anchor.idx);
      }
    }
    return rows;
  }
  return {
    read(record, offset) {
      if (!validStep(record) || !belongsToExport(record, id)) return;
      if (isOwnInput(record)) return "ag-" + record.step_index;
      if (stop.has(record.type) || !exportedExecution(record).length) return;
      const start = Math.floor(offset / block) * block;
      if (window?.start !== start) window = { start, rows: scan(start).catch(() => new Map()) };
      return window.rows.then(rows => rows.get(offset));
    },
    async close() { if (opening) await opening.then(fd => fd.close(), () => undefined); },
  };
}

function matchingPayload(record, row, userBody) {
  const payload = row.step_payload;
  const step = field(payload, row.step_type === input ? 19 : 20);
  const text = row.step_type === input
    ? userBody({ content: string(field(step, 2)) || string(field(field(step, 3), 1)) })
    : string(field(step, 8)) || string(field(step, 1));
  const body = row.step_type === input ? userBody(record) : record.content ?? "";
  if (body.trim() && body.trim() === text.trim()) return true;
  if (needsFullContent(record)) {
    const truncated = body.split(/<truncated \d+ bytes>/, 1)[0].trim();
    if (truncated && text.trim().startsWith(truncated)) return true;
  }
  return row.step_type === planner && matchingCalls(record.tool_calls, step);
}

function json(value) {
  if (typeof value !== "string") return value;
  try { return JSON.parse(value); } catch { return undefined; }
}

function matchingCalls(exported, step) {
  if (!Array.isArray(exported) || !exported.length || exported.length > 32) return false;
  const calls = [...wire(step)].filter(([tag]) => tag === 7);
  return calls.length === exported.length && calls.every(([, native], index) => {
    const call = exported[index];
    if (!call || call.name !== string(field(native, 2))) return false;
    const id = call.id ?? call.call_id;
    if (id) return id === string(field(native, 1));
    const expected = json(string(field(native, 3)));
    const actual = json(call.args ?? call.arguments ?? call.parameters);
    if (!expected || !actual || typeof expected !== "object" || typeof actual !== "object") return false;
    const keys = Object.keys(expected);
    // The export JSON-encodes each argument value separately.
    return keys.length > 0 && keys.length === Object.keys(actual).length && keys.every(key =>
      Object.hasOwn(actual, key) && (isDeepStrictEqual(expected[key], json(actual[key])) ||
        isDeepStrictEqual(expected[key], actual[key])));
  });
}

// A transaction gives a page, increment, and its text repairs one view of reused step numbers.
export function exportedHistoryTurns(file, id, userBody, transcript) {
  if (!file) return transcriptOnlyTurns(transcript, id);
  let db, lookup, attempted = false, degraded = false;
  function prepare() {
    attempted = true;
    try {
      db = new DatabaseSync(file, { readOnly: true });
      db.exec("PRAGMA busy_timeout=25; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-2000; BEGIN");
      if (db.prepare("SELECT cascade_id FROM trajectory_meta LIMIT 1").get()?.cascade_id !== id) return;
      const find = db.prepare(`SELECT idx,step_type,status,metadata,
        CASE WHEN length(step_payload)<=${maxStepBytes} THEN step_payload END AS step_payload
        FROM steps WHERE idx=?`);
      const turn = sqliteHistoryTurns(db, id);
      lookup = record => {
        const row = find.get(record.step_index);
        const type = types[record.type];
        if (row?.step_type !== type) return;
        const explicit = exportedExecution(record);
        if (explicit.some(value => value !== execution(row.metadata))) return;
        const created = Date.parse(record.created_at), native = stepCreatedAt(row.metadata);
        const coarse = typeof record.created_at === "string" && /:\d{2}(?:Z|[+-]\d{2}:?\d{2})$/.test(record.created_at);
        if (!Number.isFinite(created) || (coarse ? Math.floor(native / 1000) * 1000 : native) !== created) return;
        // A rollback can reuse an input/response step within the same export second.
        if (coarse && !explicit.length && type !== genericStep && !matchingPayload(record, row, userBody)) return;
        if (type === genericStep) {
          if (record.status === "DONE" && row.status !== done) return;
          const call = record.tool_call_id ?? record.call_id;
          if (call && call !== string(field(field(field(row.step_payload, 5), 4), 1))) return;
        }
        return turn(row);
      };
    } catch { degraded = true; /* History remains readable while the native database is locked. */ }
  }
  return {
    get degraded() { return degraded; },
    read(record) {
      if (!Object.hasOwn(types, record.type) || !validStep(record) || !belongsToExport(record, id) ||
        record.source !== source[record.type] || (record.type !== "GENERIC" && record.status !== "DONE")) return;
      if (!attempted) prepare();
      try { return lookup?.(record); } catch { degraded = true; return undefined; }
    },
    close() { db?.close(); },
  };
}

export function attachMessageTurn(message, turnId) {
  return message && turnId ? { ...message, turnId } : message;
}
