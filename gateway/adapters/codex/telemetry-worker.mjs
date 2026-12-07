import { open } from "node:fs/promises";
import { DatabaseSync } from "node:sqlite";
import { parentPort, workerData } from "node:worker_threads";
import { rolloutIdentity } from "./rollout-source.mjs";
import { countVisibleText } from "./local-token-count.mjs";
import { readCompactionProjection } from "./compaction-projection.mjs";
import { requestTiming } from "./request-timing.mjs";
import { consume, finishLargeRecord, largeRecordHeader, parseRecord, parserVersion, telemetryRevision } from "./telemetry-records.mjs";

const db = new DatabaseSync(workerData.cacheFile);
const timings = requestTiming(workerData);
db.exec("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA busy_timeout=1000; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-2000");
db.exec([
  "CREATE TABLE IF NOT EXISTS codex_cursors(session_id TEXT PRIMARY KEY, file_identity TEXT, byte_offset INTEGER, sampled_size INTEGER, state_json TEXT)",
  "CREATE TABLE IF NOT EXISTS codex_steps(session_id TEXT, seq INTEGER, response_id TEXT, turn_id TEXT, payload TEXT, PRIMARY KEY(session_id,response_id))",
  "CREATE INDEX IF NOT EXISTS codex_steps_seq ON codex_steps(session_id,seq)",
  "CREATE INDEX IF NOT EXISTS codex_steps_turn ON codex_steps(session_id,turn_id)",
  "CREATE INDEX IF NOT EXISTS codex_anonymous_steps ON codex_steps(session_id,turn_id) WHERE json_extract(payload,'$.usageBasis')='token_count'",
  "CREATE INDEX IF NOT EXISTS codex_steps_by_time ON codex_steps(session_id,json_extract(payload,'$.createdAt'))",
  "CREATE TABLE IF NOT EXISTS codex_turns(session_id TEXT, turn_id TEXT, started_at TEXT, completed_at TEXT, duration_ms REAL, native_duration_ms REAL, ttft_ms REAL, ttft_basis TEXT, tool_count INTEGER NOT NULL DEFAULT 0, status TEXT, PRIMARY KEY(session_id,turn_id))",
  "CREATE TABLE IF NOT EXISTS codex_compactions(session_id TEXT, response_id TEXT, turn_id TEXT, PRIMARY KEY(session_id,response_id))",
].join(";"));
const cursor = db.prepare("SELECT * FROM codex_cursors WHERE session_id=?");
const write = db.prepare("INSERT OR REPLACE INTO codex_cursors VALUES(?,?,?,?,?)");
const step = db.prepare("INSERT OR IGNORE INTO codex_steps VALUES(?,?,?,?,?)");
// A native response ID supersedes any anonymous usage snapshots from the same turn.
const removeObservations = db.prepare("DELETE FROM codex_steps WHERE session_id=? AND turn_id=? AND json_extract(payload,'$.usageBasis')='token_count'");
const hasReceipt = db.prepare("SELECT 1 FROM codex_steps WHERE session_id=? AND turn_id=? AND json_extract(payload,'$.usageBasis') IS NULL LIMIT 1");
const compact = db.prepare("INSERT OR IGNORE INTO codex_compactions VALUES(?,?,?)");
const start = db.prepare("INSERT INTO codex_turns(session_id,turn_id,started_at) VALUES(?,?,?) ON CONFLICT DO UPDATE SET started_at=excluded.started_at");
const tool = db.prepare("INSERT INTO codex_turns(session_id,turn_id,tool_count) VALUES(?,?,1) ON CONFLICT DO UPDATE SET tool_count=tool_count+1");
const complete = db.prepare("INSERT INTO codex_turns(session_id,turn_id,completed_at,duration_ms,native_duration_ms,ttft_ms,ttft_basis,status) VALUES(?,?,?,?,?,?,?,?) ON CONFLICT DO UPDATE SET completed_at=excluded.completed_at,duration_ms=coalesce(excluded.duration_ms,duration_ms),native_duration_ms=coalesce(excluded.native_duration_ms,native_duration_ms),ttft_ms=coalesce(excluded.ttft_ms,ttft_ms),ttft_basis=coalesce(excluded.ttft_basis,ttft_basis),status=excluded.status");
const clear = ["codex_steps", "codex_turns", "codex_compactions", "codex_cursors"].map(name => db.prepare("DELETE FROM " + name + " WHERE session_id=?"));
const chunkMax = 256 * 1024;
const budget = 16 * 1024 * 1024;

// Keep structured prompt snapshots intact across reader chunks. Media and unusually
// large records still go through the bounded header/tail path.
function recordLimit(data, start) {
  const prefix = data.toString("utf8", start, start + 240);
  return /"type"\s*:\s*"(?:session_meta|compacted|additional_tools)"/.test(prefix) ? 4 * 1024 * 1024 : chunkMax;
}

async function advance({ id, file, identity, model, effort }) {
  const fd = await open(file, "r");
  try {
    const stat = await fd.stat();
    if (rolloutIdentity(stat) !== identity) return { complete: false, failed: true };
    const prior = cursor.get(id);
    const previous = prior && JSON.parse(prior.state_json);
    const reset = !prior || prior.file_identity !== identity || prior.byte_offset > stat.size || previous.version !== parserVersion || previous.revision !== telemetryRevision;
    const state = reset ? { model, effort, version: parserVersion, revision: telemetryRevision } : previous;
    let offset = reset ? 0 : prior.byte_offset;
    let readAt = offset;
    let records = [];
    let carry = Buffer.alloc(0);
    let skip = state.skip === true;
    let large = state.large;
    const tailSize = 32 * 1024;
    const stop = performance.now() + 1500;
    while (readAt < stat.size && readAt - (reset ? 0 : prior.byte_offset) < budget && performance.now() < stop) {
      const chunk = Buffer.allocUnsafe(Math.min(chunkMax, stat.size - readAt));
      const { bytesRead } = await fd.read(chunk, 0, chunk.length, readAt);
      if (!bytesRead) break;
      const data = carry.length ? Buffer.concat([carry, chunk.subarray(0, bytesRead)]) : chunk.subarray(0, bytesRead);
      const base = readAt - carry.length;
      let left = 0, right;
      while ((right = data.indexOf(10, left)) !== -1) {
        if (skip || right - left > chunkMax && right - left > recordLimit(data, left)) {
          const header = skip ? large : largeRecordHeader(data.toString("utf8", left, Math.min(right, left + 512)));
          if (header) {
            const tail = (header.tail ?? "") + data.toString("utf8", Math.max(left, right - tailSize), right);
            const position = header.offset ?? base + left + 1;
            const projected = header.type === "compacted"
              ? await readCompactionProjection(fd, position - 1, base + right) : undefined;
            records.push([projected ?? finishLargeRecord(header, tail.slice(-tailSize)), position]);
          }
        } else {
          const record = parseRecord(data.toString("utf8", left, right));
          if (record) records.push([record, base + left + 1]);
        }
        skip = false;
        large = undefined;
        left = right + 1;
      }
      readAt += bytesRead;
      carry = data.subarray(left);
      if (skip || carry.length > chunkMax && carry.length > recordLimit(carry, 0)) {
        if (!skip) {
          const header = largeRecordHeader(carry.toString("utf8", 0, 512));
          if (header) large = { ...header, offset: readAt - carry.length + 1, tail: "" };
        }
        if (large?.type === "compacted") {
          large.tail = (large.tail + carry.toString("utf8", Math.max(0, carry.length - tailSize))).slice(-tailSize);
        }
        skip = true;
        carry = Buffer.alloc(0);
      }
      offset = readAt - carry.length;
    }
    const caughtUp = readAt >= stat.size;
    state.skip = skip;
    state.large = large;
    const output = {
      countText: countVisibleText,
      step: (value, window) => {
        if (value.turn) removeObservations.run(id, value.turn);
        const requestWindow = window?.thread === id ? { after: window.after, item: window.item } : undefined;
        const requestMs = timings.read(id, value, requestWindow);
        return step.run(id, value.stepIndex, value.stepId, value.turn ?? null, JSON.stringify({ ...value, requestWindow, requestMs }));
      },
      discardObservations: turn => removeObservations.run(id, turn),
      observation: value => {
        if (!hasReceipt.get(id, value.turn)) step.run(id, value.stepIndex, value.stepId, value.turn, JSON.stringify(value));
      },
      compaction: (response, turn) => compact.run(id, response, turn ?? null),
      start: (turn, at) => start.run(id, turn, at ?? null),
      tool: (turn) => tool.run(id, turn),
      complete: (turn, value) => complete.run(id, turn, value.at ?? null, value.durationMs ?? null, value.nativeDuration ?? null, value.ttftMs ?? null, value.ttftBasis ?? null, value.status),
    };
    db.exec("BEGIN IMMEDIATE");
    try {
      if (reset) for (const stmt of clear) stmt.run(id);
      for (const [record, pos] of records) consume(record, state, output, pos);
      write.run(id, identity, offset, caughtUp ? stat.size : offset, JSON.stringify(state));
      db.exec("COMMIT");
    } catch (error) { db.exec("ROLLBACK"); throw error; }
    return { complete: caughtUp, bytes: readAt - (reset ? 0 : prior.byte_offset) };
  } finally { await fd.close(); }
}

parentPort.on("message", async job => {
  try { parentPort.postMessage({ ...await advance(job), id: job.id }); }
  catch { parentPort.postMessage({ complete: true, failed: true, id: job.id }); }
});
