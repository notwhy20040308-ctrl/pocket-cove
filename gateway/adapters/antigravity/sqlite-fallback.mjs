import { normalizeCompaction } from "../../contracts/compaction-progress.mjs";
import { eventLoopSlice } from "../../shared/event-loop-slice.mjs";
import { DatabaseSync } from "node:sqlite";
import { createHash } from "node:crypto";
import { serialize, deserialize } from "node:v8";
import { deflateRawSync, inflateRawSync } from "node:zlib";

const maxBlob = 4 * 1024 * 1024;
const maxGenMetadataBlob = 64 * 1024 * 1024;

// Only databases large enough to contain a previously skipped generation
// need a fresh usage snapshot. A row can span both the main DB and WAL.
export function generationRevision(file, wal) {
  return (file?.size ?? 0) + (wal?.size ?? 0) > maxBlob ? [maxGenMetadataBlob] : [];
}

const running = new Set([1, 2, 8, 9, 11]);
const nativeStatus = { 3: "done", 4: "error", 6: "canceled", 7: "error", 12: "interrupted" };
const modelSteps = new Set([15, 23]);
const toolSteps = new Set([5,7,8,9,21,25,28,31,33,38,51,52,85,91,100,127,132]);

function unsigned(data, p) {
  // Most tags and lengths are one or two bytes. Preserve BigInt for the
  // protobuf API, including nanosecond timestamps and 64-bit values.
  const first = data[p.offset];
  if (first < 128) { p.offset++; return BigInt(first); }
  if (data[p.offset + 1] < 128) {
    p.offset += 2;
    return BigInt((first & 127) | (data[p.offset - 1] << 7));
  }
  let number = 0n;
  for (let shift = 0n; shift < 70n && p.offset < data.length; shift += 7n) {
    const byte = data[p.offset++];
    number |= BigInt(byte & 127) << shift;
    if (!(byte & 128)) return number;
  }
  throw new Error("Invalid Antigravity wire value");
}

export function* wire(data) {
  if (!data?.length) return;
  const p = { offset: 0 };
  while (p.offset < data.length) {
    const tag = Number(unsigned(data, p));
    const field = tag >>> 3;
    const kind = tag & 7;
    if (!field) throw new Error("Invalid Antigravity wire field");
    if (kind === 0) yield [field, unsigned(data, p)];
    else if (kind === 2) {
      const length = Number(unsigned(data, p));
      const next = p.offset + length;
      if (!Number.isSafeInteger(next) || next > data.length) throw new Error("Truncated Antigravity wire field");
      yield [field, data.subarray(p.offset, next)];
      p.offset = next;
    } else if (kind === 1 || kind === 5) p.offset += kind === 1 ? 8 : 4;
    else throw new Error("Unsupported Antigravity wire type");
  }
}

export function field(data, n) {
  for (const [id, value] of wire(data)) if (id === n) return value;
}
const bytes = (data) => data instanceof Uint8Array ? data : undefined;
const number = (data) => typeof data === "bigint" && data <= BigInt(Number.MAX_SAFE_INTEGER) ? Number(data) : undefined;
const text = (data) => bytes(data) && data.length < 1024 ? Buffer.from(data).toString("utf8") : undefined;
const numeric = (data, n) => number(field(data, n));
const nested = (data, n) => bytes(field(data, n));

function nanos(data) {
  if (!data?.length) return undefined;
  const [,s,ns] = fields(data);
  return (typeof s === "bigint" ? s : 0n) * 1_000_000_000n + (typeof ns === "bigint" ? ns : 0n);
}

// Match field()'s first-occurrence rule with one pass per metadata row.
function fields(data) {
  const values = [];
  for (const [n, value] of wire(data)) if (n <= 21) values[n] ??= value;
  return values;
}

function metadata(data, values = fields(data), t = fields(bytes(values[20]))) {
  const created = nanos(bytes(values[1]));
  const completed = nanos(bytes(values[7]) ?? bytes(values[8]));
  return {
    sourceIndex: number(t[2]),
    origin: text(t[4])?.toLowerCase(),
    generationIndex: number(t[3]),
    createdAtMs: created === undefined ? undefined : Number(created / 1_000_000n),
    durationNs: created !== undefined && completed !== undefined && completed >= created ? completed - created : undefined,
    nativeTool: Boolean(bytes(values[4])),
  };
}

function model(raw) {
  const id = number(raw);
  return id !== undefined ? (id >= 1000 && id < 100000 ? "MODEL_PLACEHOLDER_M" + (id - 1000) : undefined) : text(raw);
}

function usageCounts(usage) {
  const values = fields(usage);
  return {
    inputTokens: number(values[2]) ?? 0, cacheReadTokens: number(values[5]) ?? 0,
    outputTokens: number(values[3]) ?? 0, thinkingTokens: number(values[9]),
    responseTokens: number(values[10]),
  };
}

function generator(data) {
  const indices = [];
  let chat;
  for (const [n, value] of wire(data)) {
    if (n === 1) chat = bytes(value);
    if (n !== 2) continue;
    if (typeof value === "bigint") indices.push(Number(value));
    else {
      const p = { offset: 0 };
      while (p.offset < value.length) indices.push(Number(unsigned(value, p)));
    }
  }
  const values = [];
  let namedModel;
  for (const [n, map] of wire(chat)) {
    if (n <= 21) values[n] ??= map;
    if (n !== 20 || !bytes(map) || text(field(map, 1)) !== "model_enum") continue;
    const name = text(field(map, 2));
    if (name && name !== "MODEL_UNSPECIFIED") namedModel = name;
  }
  const usage = bytes(values[4]);
  if (!usage) return undefined;
  const reported = nested(bytes(values[9]), 10);
  const modelKey = namedModel ?? model(values[3]) ?? model(field(usage, 1));
  const ttf = nanos(bytes(values[11]));
  return { indices, breakdown: nested(reported, 3), modelKey, report: {
    modelKey, responseModel: text(values[19]), modelDisplayName: text(values[21]),
    ...usageCounts(usage), reportedContextLimitTokens: numeric(reported, 4),
    nativeTtftSec: ttf === undefined ? undefined : Number(ttf) / 1e9,
  } };
}

function contextBreakdown(data) {
  const result = {};
  const types = { 1: "systemPromptTokens", 2: "systemToolsTokens", 3: "userRulesTokens",
    4: "mcpToolsTokens", 5: "skillsTokens", 6: "systemPromptTokens", 7: "messagesTokens",
    8: "systemPromptTokens", 9: "systemPromptTokens", 10: "systemPromptTokens" };
  const add = (key, value) => { result[key] = (result[key] ?? 0) + value; };
  let measuredMessages = false;
  for (const [n, group] of wire(data)) {
    if (n !== 1 || !bytes(group)) continue;
    const name = text(field(group, 1))?.toLowerCase() ?? "";
    const key = types[numeric(group, 2)] ?? (name === "chat messages" || name === "messages" ? "messagesTokens" : undefined);
    const size = numeric(group, 4);
    if (size === undefined) continue;
    if (!key) {
      if (size > 0) add("otherTokens", size);
      continue;
    }
    let assigned = 0;
    for (const [f, child] of wire(group)) {
      if (f !== 5 || !bytes(child)) continue;
      const childName = text(field(child, 1))?.toLowerCase() ?? "";
      const tokens = numeric(child, 3) ?? numeric(child, 4);
      if (tokens === undefined) continue;
      let bucket;
      if (key === "messagesTokens") {
        bucket = /checkpoint|summar|memory/.test(childName) ? "checkpointTokens"
          : /assistant|planner_response|model/.test(childName) ? "assistantTokens"
          : /system_message|subagent/.test(childName) ? "subagentTokens"
          : /user_input|:\s*user$/.test(childName) ? "userInputTokens" : "toolResultsTokens";
      } else if (key === "systemPromptTokens") {
        bucket = /\bskills?\b/.test(childName) ? "skillsTokens" : /\brules?\b/.test(childName) ? "userRulesTokens"
          : /^mcp[_ ]/.test(childName) ? "mcpToolsTokens" : key;
      } else if (key === "systemToolsTokens" && /^mcp[_ .]/.test(childName)) bucket = "mcpToolsTokens";
      if (bucket) { add(bucket, tokens); assigned += tokens; }
    }
    if (key === "messagesTokens") {
      add(key, Math.max(size, assigned));
      measuredMessages = true;
    } else add(key, Math.max(0, size - assigned));
  }
  if (measuredMessages) {
    for (const channel of ["userInputTokens", "assistantTokens", "toolResultsTokens", "subagentTokens", "checkpointTokens"]) {
      result[channel] ??= 0;
    }
  }
  return Object.keys(result).length ? result : undefined;
}

function putActiveStep(steps, step, withdrawn) {
  const previous = steps.get(step.stepIndex);
  // The native row sequence is append-only. A new input can reuse an
  // earlier source index; old steps beyond it belong to the abandoned run.
  const sameInput = previous?.kind === "input" && step.kind === "input";
  const replaced = sameInput && (previous.runId && step.runId ? previous.runId !== step.runId
    : previous.cleared && !step.cleared && Boolean(previous.content && step.content && previous.content !== step.content));
  if (replaced) {
    for (const [index, old] of steps) {
      if (index < step.stepIndex) continue;
      steps.delete(index);
      withdrawn?.(old);
    }
  } else if (previous?.kind === step.kind && previous.runId === step.runId &&
      previous.generationIndex === step.generationIndex) {
    // Keep the first row ID as the call identity. Explicit run states take
    // precedence over CLEARED shells and a late working replay.
    const rank = row => row.cleared || !row.status ? 0 : row.status === "running" ? 1 : 2;
    const preferUpdate = rank(step) >= rank(previous);
    if (preferUpdate) {
      previous.status = step.status;
      previous.cleared = step.cleared;
      previous.applied = step.applied ?? previous.applied;
      previous.content = step.content || previous.content;
      previous.durationNs = step.durationNs ?? previous.durationNs;
      previous.inheritedTokens = step.inheritedTokens ?? previous.inheritedTokens;
      previous.embedded = step.embedded ?? previous.embedded;
    } else {
      previous.content ||= step.content;
      previous.durationNs ??= step.durationNs;
      previous.inheritedTokens ??= step.inheritedTokens;
      previous.embedded ??= step.embedded;
    }
    previous.at ??= step.at;
    previous.createdAtMs ??= step.createdAtMs;
    previous.agentMessage ??= step.agentMessage;
    previous.hasMedia ||= step.hasMedia;
    previous.hasTools ||= step.hasTools;
    previous.nativeTool ||= step.nativeTool;
    return false;
  }
  steps.set(step.stepIndex, step);
  return replaced;
}

function modelStep(row, cascadeId) {
  const values = fields(row.metadata);
  const source = fields(bytes(values[20]));
  const origin = text(source[4])?.toLowerCase();
  if (origin && origin !== cascadeId.toLowerCase()) return;
  const runId = turnRunId(values[12]);
  // Inputs and tools carry branch/turn boundaries but never contribute
  // generation timings. Do not decode or cache two timestamps per tool.
  if (!modelSteps.has(row.step_type)) {
    return { stepIndex:number(source[2]) ?? row.idx, rowId:row.idx, type:row.step_type,
      kind:row.step_type === 14 ? "input" : "step:" + row.step_type,
      runId, generationIndex:number(source[3]), cleared:row.status === 5 };
  }
  const m = metadata(row.metadata, values, source);
  let embedded;
  if (row.step_type === 23) {
    const usage = bytes(values[9]);
    if (usage && [2, 3, 5, 9, 10].some(key => numeric(usage, key) !== undefined)) {
      embedded = { ...usageCounts(usage), modelKey: model(field(usage, 1)) };
    }
  }
  const step = { ...m, stepIndex: m.sourceIndex ?? row.idx, rowId: row.idx, type: row.step_type,
    kind: row.step_type === 15 ? "generation" : "step:" + row.step_type,
    runId, cleared: row.status === 5, embedded,
    status: nativeStatus[row.status] ?? (running.has(row.status) ? "running" : undefined),
    isCompactionStep: row.step_type === 23 };
  if (step.isCompactionStep && step.cleared && embedded?.outputTokens > 0) step.status = "done";
  if (step.kind === "generation" && step.cleared) step.status = "done";
  return step;
}

// Bounded replay: an input outside this tail cannot establish ownership.
export function readAgyCompactionTail(file, cascadeId) {
  const db = new DatabaseSync(file, { readOnly: true });
  try {
    db.exec("PRAGMA busy_timeout=75; BEGIN");
    const actual = db.prepare("SELECT cascade_id FROM trajectory_meta LIMIT 1").get()?.cascade_id;
    if (actual?.toLowerCase() !== cascadeId.toLowerCase()) return;
    const payload = db.prepare("PRAGMA table_info(steps)").all().some(col => col.name === "step_payload")
      ? "CASE WHEN step_type=14 AND length(step_payload)<=65536 THEN step_payload END" : "NULL";
    const rows = db.prepare(`SELECT idx,step_type,status,
      CASE WHEN length(metadata)<=? THEN metadata END metadata, ${payload} payload
      FROM steps ORDER BY idx DESC LIMIT 96`).all(maxBlob);
    const active = new Map();
    for (const row of rows.reverse()) {
      if (!row.metadata) return;
      const step = modelStep(row, cascadeId);
      if (!step) continue;
      if (step.kind === "input" && row.payload) step.content = describeTurnStep(row, step)?.content;
      putActiveStep(active, step);
    }
    const steps = [...active.values()].sort((a, b) => a.stepIndex - b.stepIndex);
    const input = steps.findLast(step => step.kind === "input" && !step.cleared);
    if (!input?.runId || steps.some(step => step.kind === "input" && step.stepIndex > input.stepIndex)) return;
    const tail = steps.filter(step => step.stepIndex > input.stepIndex && !step.cleared);
    const cp = tail.findLast(step => step.isCompactionStep);
    if (!cp?.status || cp.runId !== input.runId || tail.some(step => step.runId && step.runId !== input.runId)) return;
    if (cp.status === "running" && steps.some(step => step.stepIndex > cp.stepIndex && !step.cleared)) return;
    const after = tail.find(step => step.stepIndex > cp.stepIndex && step.type === 15);
    const hasReports = db.prepare("SELECT 1 FROM sqlite_master WHERE type='table' AND name='gen_metadata'").get();
    function measurement(step) {
      if (!step || step.runId !== cp.runId) return {};
      const embedded = step.embedded && (step.embedded.inputTokens + step.embedded.cacheReadTokens || undefined);
      if (!hasReports || step.generationIndex === undefined) return { tokens: embedded };
      const row = db.prepare("SELECT data FROM gen_metadata WHERE idx=? AND length(data)<=?").get(step.generationIndex, maxBlob);
      if (!row || turnRunId(field(row.data, 4)) !== cp.runId) return { tokens: embedded };
      const decoded = generator(row.data);
      if (decoded?.indices.length !== 1 || decoded.indices[0] !== step.rowId) return { tokens: embedded };
      const report = decoded.report;
      return { tokens: embedded ?? (report.inputTokens + report.cacheReadTokens || undefined), window: report.reportedContextLimitTokens };
    }
    const before = measurement(cp);
    const next = measurement(after);
    const durationMs = cp.durationNs === undefined ? undefined : Number(cp.durationNs / 1_000_000n);
    return normalizeCompaction({ eventId: "ag-cp-" + cp.stepIndex, source: "antigravity.checkpoint",
      state: cp.status === "running" ? "active" : cp.status === "done" ? "completed" : "failed",
      trigger: input.content?.trim() === "/compact" ? "manual" : "auto",
      startedAt: cp.createdAtMs == null ? undefined : new Date(cp.createdAtMs).toISOString(),
      completedAt: cp.createdAtMs == null || durationMs === undefined ? undefined : new Date(cp.createdAtMs + durationMs).toISOString(),
      durationMs, beforeTokens: before.tokens, afterTokens: next.tokens, windowTokens: before.window ?? next.window });
  } finally { db.close(); }
}

// A settings read needs the observed model, not the session's billing history.
// Use only an unambiguous, bidirectionally linked terminal pair. An unfinished
// turn, rewind, compaction or legacy trajectory takes the normal projection.
export function readAgyModelTail(file, cascadeId) {
  const db = new DatabaseSync(file, { readOnly: true });
  try {
    db.exec("PRAGMA busy_timeout=75; BEGIN");
    const actual = db.prepare("SELECT cascade_id FROM trajectory_meta LIMIT 1").get()?.cascade_id;
    if (actual?.toLowerCase() !== cascadeId.toLowerCase()) return;
    const last = db.prepare(`SELECT idx,step_type,status,
      CASE WHEN length(metadata)<=? THEN metadata END metadata FROM steps ORDER BY idx DESC LIMIT 1`).get(maxBlob);
    if (last?.step_type !== 15 || last.status !== 3 || !last.metadata) return;
    const step = modelStep(last,cascadeId);
    if (!step || step.sourceIndex !== last.idx || step.generationIndex === undefined) return;
    const row = db.prepare(`SELECT idx,CASE WHEN length(data)<=? THEN data END data
      FROM gen_metadata ORDER BY idx DESC LIMIT 1`).get(maxGenMetadataBlob);
    if (row?.idx !== step.generationIndex || !row.data) return;
    const run = turnRunId(field(row.data,4));
    if (run && step.runId && step.runId !== run) return;
    const decoded = generator(row.data);
    if (decoded?.indices.length !== 1 || decoded.indices[0] !== last.idx) return;
    return { ...step, ...decoded.report };
  } finally { db.close(); }
}

// Unlike the background index, an interactive read must see edits anywhere
// in the trajectory immediately. Validate every selected column in the same
// SQLite snapshot, but decode only the pages whose contents changed.
function* verifiedRows(statement, byteLimit, table, parse, pages) {
  const previous = pages[table] ?? [];
  const updated = [];
  const isStep = table === "steps";
  let rows = [], size = 0;
  function* flush() {
    const digest = createHash("sha256");
    for (const row of rows) {
      const data = row.at(-1);
      digest.update(isStep ? `${row[0]}:${row[1]}:${row[2]}:${data?.length ?? -1}:` : `${row[0]}:${data.length}:`);
      if (data) digest.update(data);
    }
    const key = digest.digest("base64url");
    const old = previous[updated.length];
    if (old?.key === key) {
      updated.push(old);
      yield* deserialize(inflateRawSync(old.bytes));
    } else {
      const values = [];
      for (const [idx,a,b,c] of rows) {
        const value = parse(isStep ? {idx,step_type:a,status:b,metadata:c} : {idx,data:a});
        if (value) values.push(value);
      }
      updated.push({ key, bytes:Buffer.from(deflateRawSync(serialize(values),{level:1})) });
      yield* values;
    }
    rows = [];
    size = 0;
  }
  statement.setReturnArrays(true);
  for (const row of statement.iterate(byteLimit)) {
    rows.push(row);
    size += row.at(-1)?.length ?? 0;
    if (rows.length === 256 || size >= 1024 * 1024) yield* flush();
  }
  if (rows.length) yield* flush();
  pages[table] = updated;
}

function* usageRows(db, table, fields, filter, decode, cache, pages) {
  const byteLimit = table === "gen_metadata" ? maxGenMetadataBlob : maxBlob;
  const sql = "SELECT idx," + fields + " FROM " + table + " WHERE (" + filter + ")";
  function parse(row) {
    try { return decode(row); } catch { return undefined; }
  }
  if (!cache) {
    const statement = db.prepare(sql + " ORDER BY idx");
    if (pages) return yield* verifiedRows(statement,byteLimit,table,parse,pages);
    for (const row of statement.iterate(byteLimit)) {
      const value = parse(row);
      if (value) yield value;
    }
    return;
  }
  const high = db.prepare("SELECT max(idx) AS hi FROM " + table).get().hi ?? -1;
  let state = cache[table];
  if (!state || high < state.high) state = { rows: new Map(), high: -1, audit: -1 };
  function refresh(after, through, limit) {
    const observed = new Set();
    let end = after;
    const query = db.prepare(sql + " AND idx>? AND idx<=? ORDER BY idx LIMIT ?");
    for (const row of query.iterate(byteLimit,after,through,limit)) {
      end = row.idx;
      observed.add(row.idx);
      const value = parse(row);
      if (value) state.rows.set(row.idx,value);
      else state.rows.delete(row.idx);
    }
    if (observed.size < limit || limit < 0) end = through;
    for (const key of state.rows.keys()) {
      if (key > after && key <= end && !observed.has(key)) state.rows.delete(key);
    }
    return end;
  }
  // Native writers update terminal statuses in place near the append cursor. Recheck that tail,
  // and rotate a second bounded range through older rows for late edits or holes.
  if (state.high >= 0) {
    const end = refresh(state.audit, state.high, 12);
    state.audit = end >= state.high ? -1 : end;
  }
  refresh(Math.max(-1,state.high - 6),high,-1);
  state.high = high;
  cache[table] = state;
  for (const key of [...state.rows.keys()].sort((a,b) => a-b)) yield state.rows.get(key);
}

export async function readAgySqlite(file, cascadeId, indexCache, pages) {
  const yieldIfBusy = eventLoopSlice();
  const db = new DatabaseSync(file, { readOnly: true });
  try {
    db.exec("PRAGMA busy_timeout=75; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-2000; BEGIN");
    const actual = db.prepare("SELECT cascade_id FROM trajectory_meta LIMIT 1").get()?.cascade_id;
    if (actual && actual.toLowerCase() !== cascadeId.toLowerCase()) return undefined;
    const own = new Map(), models = new Map(), generations = new Map(), byIndex = new Map();
    const ordered = []; // usageRows yields both native and cached rows in idx order.
    let turnIndex = 0;
    let replaced = false;
    const stepsInput = usageRows(db,"steps","step_type,status,metadata","length(metadata)<=? OR metadata IS NULL",
      row => modelStep(row,cascadeId), indexCache,pages);
    for (const input of stepsInput) {
      const pause = yieldIfBusy();
      if (pause) await pause;
      const step = indexCache ? { ...input } : input, idx = step.stepIndex;
      replaced = putActiveStep(own, step) || replaced;
      if (own.get(idx) !== step) continue;
      ordered.push(step);
      if (step.kind === "input") turnIndex++;
      step.turnIndex = turnIndex || undefined;
      const history = byIndex.get(idx) ?? [];
      history.push(step);
      byIndex.set(idx, history);
      if (step.generationIndex !== undefined && modelSteps.has(step.type)) {
        const linked = generations.get(step.generationIndex) ?? [];
        linked.push(step);
        generations.set(step.generationIndex, linked);
      }
    }
    let freshestBreakdown;
    const toolMark = new Set();
    let prevModel;
    for (const row of ordered) {
      const pause = yieldIfBusy();
      if (pause) await pause;
      if (row.embedded && row.status === "done") {
        models.set(row.rowId, { ...row, ...row.embedded, isComplete: true,
          totalDurationSec: row.durationNs === undefined ? undefined : Number(row.durationNs) / 1e9 });
      }
      if (modelSteps.has(row.type)) prevModel = row.rowId;
      else if (toolSteps.has(row.type) && prevModel !== undefined) toolMark.add(prevModel);
    }
    const generationInput = usageRows(db,"gen_metadata","data","length(data)<=?",row => {
      const decoded = generator(row.data);
      if (!decoded) return;
      // The materialized usage index does not publish context breakdowns. Drop the raw protobuf
      // slice here so that one retained usage receipt cannot pin a large generation blob.
      if (pages) decoded.hasBreakdown = Boolean(decoded.breakdown?.length);
      if (indexCache || pages) delete decoded.breakdown;
      return { idx: row.idx, decoded, run: turnRunId(field(row.data, 4)) };
    },indexCache,pages);
    for (const row of generationInput) {
      const pause = yieldIfBusy();
      if (pause) await pause;
      const { decoded, run } = row;
      const checkpoint = own.get(row.idx);
      const matchesRun = step => !run || !step.runId || step.runId === run;
      const linked = generations.get(row.idx)?.filter(matchesRun) ?? [];
      // A checkpoint generation may list the input step range rather than its own idx.
      let match = linked.length === 1 ? linked[0]
        : checkpoint?.isCompactionStep && checkpoint.rowId === row.idx ? checkpoint : undefined;
      if (!match && !linked.length) {
        for (const i of decoded.indices) {
          const candidates = byIndex.get(i)?.filter(step => modelSteps.has(step.type) && matchesRun(step));
          if (candidates?.length === 1) { match = candidates[0]; break; }
        }
      }
      if (!match || models.has(match.rowId)) continue;
      if (match.isCompactionStep && match.status === undefined && decoded.report.outputTokens > 0) match.status = "done";
      const result = { ...match, ...decoded.report, isComplete: match.status && match.status !== "running",
        totalDurationSec: match.durationNs === undefined ? undefined : Number(match.durationNs) / 1e9,
        hasToolCalls: toolMark.has(match.rowId) || match.nativeTool };
      if (!result.isCompactionStep && own.get(match.stepIndex) === match && (decoded.hasBreakdown || decoded.breakdown?.length)) {
        // A protobuf subarray would retain the entire image-bearing generation.
        freshestBreakdown = { target: result, idx:row.idx, data:pages ? undefined : Buffer.from(decoded.breakdown) };
      }
      models.set(match.rowId, result);
    }
    if (freshestBreakdown) {
      const data = freshestBreakdown.data ?? generator(db.prepare("SELECT data FROM gen_metadata WHERE idx=?")
        .get(freshestBreakdown.idx).data)?.breakdown;
      freshestBreakdown.target.contextBreakdown = contextBreakdown(data);
    }
    const checkpoints = [...own.values()].filter(step => step.isCompactionStep && step.status === "done");
    const steps = [...models.values()].sort((a,b) => a.rowId - b.rowId).map(step =>
      byIndex.get(step.stepIndex).length > 1 ? { ...step, receiptKey: step.stepIndex + "-" + step.rowId } : step);
    return { steps, activeSteps: steps.filter(step => own.get(step.stepIndex)?.rowId === step.rowId)
      .sort((a,b) => a.stepIndex - b.stepIndex), replaced,
      compactionCount: checkpoints.length, lastCompactedAt: checkpoints.at(-1)?.createdAtMs };
  } finally { db.close(); }
}

function turnRunId(value) {
  const id = text(value);
  return /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(id ?? "") ? id.toLowerCase() : undefined;
}

const turnPayload = value => bytes(value) ? Buffer.from(value).toString("utf8") : undefined;

export function readAgentMessage(payload, includeTool) {
  const body = nested(payload, 114);
  if (text(field(body, 3)) !== "agent_message") return;
  const receipt = nested(body, 4);
  if (!receipt) return;
  const sender = text(field(receipt, 3)), recipient = text(field(receipt, 2));
  if (!includeTool) return { sender, recipient };
  const tool = nested(nested(receipt, 12), 1);
  const call = nested(tool, 3);
  return { sender, recipient, sourceMetadata: { tool: { conversationId: text(field(tool, 1)),
    toolCall: { name: text(field(call, 2)), argumentsJson: turnPayload(field(call, 3)) } } } };
}

function describeTurnStep(row, step) {
  switch (row.step_type) {
    case 14: {
      if (row.status !== 3 && row.status !== 5) return;
      const input = nested(row.payload, 19);
      const content = turnPayload(field(input, 2)) ?? turnPayload(field(nested(input, 3), 1));
      return { ...step, kind: "input", content, hasMedia: Boolean(nested(input, 9)) };
    }
    case 15: {
      const reply = nested(row.payload, 20);
      return { ...step, kind: "generation", status: row.status === 5 ? "done" : step.status,
        hasTools: Boolean(nested(reply, 7)),
        content: turnPayload(field(reply, 8)) || turnPayload(field(reply, 1)) };
    }
    case 17:
      return { ...step, kind: "interruption" };
    case 23: {
      const usage = nested(row.metadata, 9);
      const inheritedTokens = numeric(usage, 10);
      const applied = row.status === 3 || (row.status === 5 && (inheritedTokens ?? numeric(usage, 3) ?? 0) > 0);
      return { ...step, kind: "compaction", applied, inheritedTokens };
    }
    case 101:
      return { ...step, kind: "system", agentMessage: readAgentMessage(row.payload, row.idx === 0) };
    default:
      return toolSteps.has(row.step_type) ? { ...step, kind: "tool" } : undefined;
  }
}

// The generation table has its own sequence. Match via native step references
// or CortexStepMetadata's generator index, never by equating the two row IDs.
export async function readAgyTurnSqlite(file, cascadeId, subagent) {
  const checkpoint = eventLoopSlice();
  const db = new DatabaseSync(file, { readOnly: true });
  try {
    db.exec("PRAGMA busy_timeout=75; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-2000; BEGIN");
    const id = cascadeId.toLowerCase();
    const actual = db.prepare("SELECT cascade_id FROM trajectory_meta LIMIT 1").get()?.cascade_id;
    if (actual?.toLowerCase() !== id) return { mismatch: true };
    const steps = new Map(), calls = new Map(), primaryReceipts = new Set();
    const retiredAgents = new Set();
    let incomplete = false;
    const hasPayload = db.prepare("PRAGMA table_info(steps)").all().some(column => column.name === "step_payload");
    const payload = hasPayload ? "CASE WHEN step_type IN (14,15,101) AND length(step_payload)<=? THEN step_payload END"
      : "CASE WHEN ?=0 THEN NULL END";
    for (const row of db.prepare(`SELECT idx,step_type,status,
      CASE WHEN length(metadata)<=? THEN metadata END AS metadata, ${payload} AS payload
      FROM steps ORDER BY idx`).iterate(maxBlob, maxBlob)) {
      const pause = checkpoint();
      if (pause) await pause;
      try {
        const source = nested(row.metadata, 20);
        const origin = text(field(source, 4))?.toLowerCase();
        if (origin && origin !== id) continue;
        if (subagent && !origin && row.idx !== 0) {
          incomplete = true;
          continue;
        }
        const step = describeTurnStep(row, {
          stepIndex: numeric(source, 2) ?? row.idx,
          rowId: row.idx,
          at: metadata(row.metadata).createdAtMs,
          runId: turnRunId(field(row.metadata, 12)),
          status: nativeStatus[row.status] ?? (running.has(row.status) ? "running" : undefined),
          cleared: row.status === 5,
        });
        if (!step) continue;
        step.generationIndex = numeric(source, 3);
        putActiveStep(steps, step, old => {
          if (old.agentMessage?.recipient === id && old.agentMessage.sender) retiredAgents.add(old.agentMessage.sender);
        });
      } catch {
        incomplete = true;
      }
    }
    for (const step of steps.values()) {
      const index = step.generationIndex;
      if (index === undefined || !["generation", "compaction"].includes(step.kind)) continue;
      const matches = calls.get(index) ?? [];
      matches.push(step);
      calls.set(index, matches);
    }
    const hasGenerations = db.prepare("SELECT 1 FROM sqlite_master WHERE type='table' AND name='gen_metadata'").get();
    if (hasGenerations) for (const row of db.prepare(`SELECT idx,data FROM gen_metadata WHERE length(data)<=? ORDER BY idx`).iterate(maxGenMetadataBlob)) {
      const pause = checkpoint();
      if (pause) await pause;
      try {
        const decoded = generator(row.data);
        if (!decoded) continue;
        const runId = turnRunId(field(row.data, 4));
        const matchesRun = step => !runId || !step.runId || step.runId === runId;
        const linked = calls.get(row.idx)?.filter(matchesRun) ?? [];
        const references = [...new Set(decoded.indices)].map(index => steps.get(index))
          .filter(step => step && ["generation", "compaction"].includes(step.kind) && matchesRun(step));
        const referenced = linked.filter(step => references.includes(step));
        const candidates = referenced.length ? referenced : linked.length === 1 ? linked : references;
        if (candidates.length !== 1) continue;
        const step = candidates[0];
        if (step.kind === "compaction") {
          if (step.applied) step.inheritedTokens ??= decoded.report.responseTokens;
        } else {
          if (!linked.includes(step) && primaryReceipts.has(step.stepIndex)) continue;
          if (linked.includes(step)) primaryReceipts.add(step.stepIndex);
          const usage = nested(nested(row.data, 1), 4);
          // Proto3 omits zero-valued scalar fields on the wire. When a usage message exists
          // with either inputTokens (field 2) or cacheReadTokens (field 5), the omitted sibling is 0,
          // matching usageCounts() in readAgySqlite().
          const rawInput = numeric(usage, 2);
          const rawCached = numeric(usage, 5);
          const hasPromptTuple = rawInput !== undefined || rawCached !== undefined;
          const inputTokens = hasPromptTuple ? (rawInput ?? 0) : undefined;
          const cacheReadTokens = hasPromptTuple ? (rawCached ?? 0) : undefined;
          const promptTokens = hasPromptTuple ? inputTokens + cacheReadTokens : undefined;
          step.report = {
            outputTokens: numeric(usage, 3),
            responseTokens: decoded.report.responseTokens,
            thinkingTokens: decoded.report.thinkingTokens,
            ...(hasPromptTuple ? { inputTokens, cacheReadTokens, promptTokens } : {}),
          };
          step.runId ??= runId;
        }
      } catch {
        incomplete = true;
      }
    }
    for (const step of steps.values()) {
      if (step.agentMessage?.recipient === id) retiredAgents.delete(step.agentMessage.sender);
    }
    return { steps: [...steps.values()].sort((a, b) => a.stepIndex - b.stepIndex), incomplete, retiredAgents: [...retiredAgents] };
  } finally {
    db.close();
  }
}

function utf8(data, max = 2048) {
  if (!(data instanceof Uint8Array) || !data.length) return undefined;
  const textValue = Buffer.from(data.subarray(0, max)).toString("utf8").replace(/\s+/g, " ").trim();
  return textValue || undefined;
}

function backgroundShortId(taskId, stepIndex) {
  if (typeof taskId === "string" && taskId.trim()) {
    const clean = taskId.trim();
    const slash = clean.lastIndexOf("/");
    const tail = slash >= 0 ? clean.slice(slash + 1).trim() : clean;
    if (tail) return tail.slice(0, 64);
  }
  return "task-" + stepIndex;
}

export function readAgyBackgroundTasks(file, limit = 16) {
  if (!file) return [];
  const cap = Number.isSafeInteger(limit) && limit > 0 ? Math.min(limit, 32) : 16;
  let db;
  try {
    db = new DatabaseSync(file, { readOnly: true });
  } catch {
    return [];
  }
  try {
    db.exec("PRAGMA busy_timeout=75; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-1000;");
    const columns = db.prepare("PRAGMA table_info(steps)").all();
    if (!columns.some(column => column?.name === "task_details")) return [];
    const rows = db.prepare(
      `SELECT idx, step_type, status,
        CASE WHEN length(metadata)<=? THEN metadata END AS metadata,
        task_details
       FROM steps
       WHERE status IN (1, 2, 8, 9, 11)
         AND length(task_details) > 0
         AND length(task_details) <= ?
       ORDER BY idx DESC
       LIMIT ?`
    ).all(maxBlob, maxBlob, cap);
    const tasks = [];
    for (const row of rows) {
      try {
        const td = row.task_details;
        if (!(td instanceof Uint8Array) || !td.length) continue;
        // Field 2 is local host logUri (file:///...) and is intentionally never read or projected.
        const rawId = utf8(field(td, 1), 256);
        const description = utf8(field(td, 4), 240);
        const title = utf8(field(td, 7), 120);
        const bgNanos = nanos(nested(td, 8));
        const meta = row.metadata instanceof Uint8Array ? row.metadata : undefined;
        const createdNanos = meta ? nanos(nested(meta, 1)) : undefined;
        const toolCall = meta ? nested(meta, 4) : undefined;
        const toolName = toolCall ? utf8(field(toolCall, 2), 64) : undefined;
        const callId = toolCall ? utf8(field(toolCall, 1), 115) : undefined;
        const startedNanos = bgNanos ?? createdNanos;
        const startedAtMs = startedNanos !== undefined ? Number(startedNanos / 1_000_000n) : undefined;
        const startedAt = Number.isFinite(startedAtMs) && startedAtMs > 0
          ? new Date(startedAtMs).toISOString()
          : undefined;
        const shortId = backgroundShortId(rawId, row.idx);
        tasks.push({
          id: rawId || shortId,
          shortId,
          stepIndex: row.idx,
          toolName: toolName || "background_task",
          ...(callId && (toolName === "schedule" || toolName === "schedule_task") && { callId }),
          title: title || toolName || shortId,
          ...(description ? { description } : {}),
          ...(startedAt ? { startedAt } : {}),
          state: "running",
        });
      } catch {
        // Ignore malformed single step rows so healthy background tasks still project.
      }
    }
    return tasks;
  } catch {
    return [];
  } finally {
    db.close();
  }
}
