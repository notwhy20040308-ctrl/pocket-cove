import { eventLoopSlice } from "../../shared/event-loop-slice.mjs";
import { activityOwner } from "../../application/run-progress.mjs";
import { codexThreadFamily, familyColumns } from "./session-family.mjs";
import { codexContextBuckets } from "./context-buckets.mjs";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { codexWorktree, permissionMode, worktreeBranch } from "./progress.mjs";
import { dirnameLabel, words } from "../history/turn-changes.mjs";
import { Worker } from "node:worker_threads";
import { HttpError } from "../../shared/common.mjs";
import { setTimeout as delay } from "node:timers/promises";
import { codexDatabaseSource } from "./database-source.mjs";
import { codexHistoryBases } from "./history-base.mjs";
import { accumulator, addRangeSample, addTiming, aggregate, callRangeBounds, finishRangeBucket, finite, label, measurement, rangeBucketAccumulator, round1, time } from "../../application/telemetry-metrics.mjs";
import { liveTelemetry } from "./live-telemetry.mjs";
import { requestTiming } from "./request-timing.mjs";
import { basis, compactionTail, consume, latestUsage, parseRecord, parserVersion, telemetryRevision } from "./telemetry-records.mjs";
import { roundRollout } from "./turn-usage-store.mjs";

const tailSize = 512 * 1024;
const ignore = () => {};

async function quickSummary(reader, info, row, resume) {
  const fd = await reader.open();
  try {
    const start = resume?.offset ?? Math.max(0, info.size - tailSize);
    const tail = Buffer.allocUnsafe(info.size - start);
    const { bytesRead } = await fd.read(tail, 0, tail.length, start);
    const state = resume ? structuredClone(resume.state) : { model: label(row.model), effort: label(row.reasoning_effort), sessionId: row.id };
    const lines = tail.toString("utf8", 0, bytesRead).split("\n");
    const ignoreOutput = { step: ignore, compaction: ignore, start: ignore, tool: ignore, complete: ignore };
    if (start && !resume) {
      const clipped = lines.shift();
      if (lines.length) {
        const payload = compactionTail(clipped);
        if (payload.compaction_response_id && payload.latest_token_usage_record?.usage) {
          consume({ type: "compacted", payload }, state, ignoreOutput, 0);
        }
      }
    }
    lines.pop();
    let offset = start;
    for (const line of lines) {
      consume(parseRecord(line), state, ignoreOutput, offset + 1);
      offset += Buffer.byteLength(line) + 1;
    }
    return state;
  } finally { await fd.close(); }
}

function turnTiming(turn, live) {
  const durationMs = turn.native_duration_ms ?? live?.durationMs ?? turn.duration_ms;
  const status = turn.status ?? live?.status;
  const speed = measurement({ outputTokens: turn.output, durationMs, ttftMs: turn.ttft_ms ?? live?.ttftMs,
    status, purpose: turn.compactions ? "compaction" : "chat" });
  const turnTtftMs = status === "running" ? live?.ttftMs : speed.ttftMs;
  const turnFields = { turnDurationMs: durationMs, turnTtftMs,
    ttftBasis: turnTtftMs === undefined ? undefined : turn.ttft_basis ?? "observed_delta" };
  if (!turn.status) return { ...turnFields, speedEligible: false, speedReason: "incomplete_or_invalid_timing" };
  if (turn.calls !== 1 || turn.tool_count !== 0) {
    return { ...turnFields, speedEligible: false, speedReason: "multi_call_or_tool_turn" };
  }
  return { ...turnFields, ...speed, durationMs, outputTokens: turn.output };
}

function stepView(r, stepIndex, agent, live, requests) {
  const step = JSON.parse(r.payload);
  const { turn, stepIndex: bytePosition, requestWindow, requestMs, providerThreadId, ...base } = step;
  const facts = live?.read(r.session_id, turn);
  const status = r.status ?? facts?.status;
  const timing = turnTiming({ ...r, output: base.outputTokens }, facts);
  const durationMs = requestMs ?? requests.read(r.session_id, step, requestWindow, true);
  let requestFields;
  if (durationMs !== undefined) {
    // A single-call turn can also have a native first token and generation
    // speed. Keep those measurements tied to their original turn clock.
    const speed = timing.ttftMs !== undefined ? { speedTimingBasis: "turn" }
      : measurement({ outputTokens: base.outputTokens, durationMs, status: "done" });
    requestFields = { ...speed, durationMs, durationBasis: "codex_request_to_usage" };
  }
  return { ordinal: r.ordinal ?? r.seq, ...base, stepIndex,
    isSubagent: agent.isSubagent, subagentRole: agent.subagentRole,
    agentId: agent.agentId, agentLabel: agent.shortLabel, agentKind: agent.agentKind,
    purpose: r.is_compaction ? "compaction" : "chat", status,
    hasToolCalls: r.tool_count === null ? undefined : r.tool_count > 0,
    ...timing, ...requestFields };
}

export function codexTelemetry(config, sourcePort, rpc, permissions) {
  const live = rpc && liveTelemetry(join(config.stateDir, "codex-live-timing.sqlite"), rpc);
  const requests = requestTiming(config);
  const database = sourcePort ?? codexDatabaseSource(config);
  const findBase = codexHistoryBases(config.codexHome);
  const cacheFile = join(config.stateDir, "session-telemetry-v" + parserVersion + ".sqlite");
  const queue = new Map();
  const retries = new Map();
  const memo = new Map();
  const tails = new Map();
  const readOneCache = new Map();
  const workerIdleMs = 60_000;
  const exitingWorkers = new Set();
  let source, index, worker, workerIdleTimer, active, closed = false;
  function clearWorkerIdle() {
    if (workerIdleTimer) { clearTimeout(workerIdleTimer); workerIdleTimer = undefined; }
  }
  function armWorkerIdle() {
    clearWorkerIdle();
    if (closed || !worker || active || queue.size) return;
    workerIdleTimer = setTimeout(() => {
      workerIdleTimer = undefined;
      if (closed || !worker || active || queue.size) return;
      const idleWorker = worker;
      worker = undefined;
      const stopping = Promise.resolve(idleWorker.terminate()).catch(() => {}).finally(() => exitingWorkers.delete(stopping));
      exitingWorkers.add(stopping);
    }, workerIdleMs);
    workerIdleTimer.unref();
  }
  function schedule(job, repeat = false) {
    if (closed || (retries.get(job.id) ?? 0) > Date.now()) return;
    const existing = active?.job.id === job.id ? active : queue.get(job.id);
    if (existing) {
      existing.repeat ||= repeat;
      return existing.promise;
    }
    const { promise, resolve } = Promise.withResolvers();
    queue.set(job.id, { job, promise, resolve, repeat });
    if (queue.size > 24) {
      const [old, dropped] = queue.entries().next().value;
      queue.delete(old);
      dropped.resolve({ complete: false, failed: true });
    }
    advance();
    return promise;
  }

  function advance() {
    if (closed || active || !queue.size) { armWorkerIdle(); return; }
    clearWorkerIdle();
    const [key, entry] = queue.entries().next().value;
    queue.delete(key);
    active = entry;
    if (!worker) {
      const currentWorker = new Worker(new URL("./telemetry-worker.mjs", import.meta.url), {
        workerData: { cacheFile, stateDir: config.stateDir, codexHome: config.codexHome } });
      worker = currentWorker;
      currentWorker.on("message", result => {
        if (worker !== currentWorker) return;
        const done = active;
        active = undefined;
        if (result.failed) noteFailure(result.id);
        done?.resolve(result);
        advance();
        if (done?.repeat && !result.complete) schedule(done.job, true);
      });
      currentWorker.on("error", () => {
        if (worker !== currentWorker) return;
        if (active) noteFailure(active.job.id);
      });
      currentWorker.on("exit", () => {
        if (worker !== currentWorker) return;
        worker = undefined;
        active?.resolve({ complete: false, failed: true });
        active = undefined;
        advance();
      });
      currentWorker.unref();
    }
    worker.postMessage(entry.job);
  }
  function noteFailure(id) {
    retries.set(id, Date.now() + 3000);
    if (retries.size > 24) retries.delete(retries.keys().next().value);
  }
  function readIndex() {
    if (index) return index;
    try {
      index = new DatabaseSync(cacheFile, { readOnly: true });
      index.exec("PRAGMA busy_timeout=75; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-2000");
      return index;
    } catch { return undefined; }
  }
  function cursorFor(id) {
    try { return readIndex()?.prepare("SELECT * FROM codex_cursors WHERE session_id=?").get(id); }
    catch { return undefined; }
  }
  function children(id) {
    try {
      return source.prepare(
        "WITH RECURSIVE family(id) AS (SELECT child_thread_id FROM thread_spawn_edges WHERE parent_thread_id=? UNION SELECT e.child_thread_id FROM thread_spawn_edges e JOIN family f ON e.parent_thread_id=f.id) SELECT id FROM family WHERE id<>? LIMIT 100"
      ).all(id, id).map(row => row.id);
    } catch { return undefined; }
  }
  function indexed(id, statKey, pos, state) {
    const key = statKey + ":" + pos + ":" + (live?.revision ?? 0);
    const saved = memo.get(id);
    if (saved?.key === key) return saved.value;
    const db = readIndex();
    const r = db.prepare(`SELECT count(*) calls,
      sum(json_extract(s.payload,'$.promptTokens')) prompt,count(json_extract(s.payload,'$.promptTokens')) pKnown,
      sum(json_extract(s.payload,'$.cachedInputTokens')) cached,count(json_extract(s.payload,'$.cachedInputTokens')) cKnown,
      sum(json_extract(s.payload,'$.outputTokens')) output,count(json_extract(s.payload,'$.outputTokens')) oKnown,
      sum(json_extract(s.payload,'$.thinkingTokens')) thinking,count(json_extract(s.payload,'$.thinkingTokens')) tKnown,
      count(c.response_id) compactionCalls
      FROM codex_steps s LEFT JOIN codex_compactions c USING(session_id,response_id) WHERE s.session_id=? AND s.seq<=?`).get(id, pos);
    const acc = accumulator();
    Object.assign(acc, {
      calls: r.calls, main: r.calls, compressionCalls: r.compactionCalls, prompt: r.prompt, cached: r.cached,
      output: r.output, thinking: r.thinking, known: { prompt: r.pKnown, cached: r.cKnown, output: r.oKnown, thinking: r.tKnown },
      lastCompactedAt: state.lastCompactedAt,
      compactionCount: state.activeCompactions?.length ?? 0,
    });
    const turns = db.prepare(`SELECT t.*,coalesce(s.calls,0) calls,s.output,s.model,coalesce(c.n,0) compactions
      FROM codex_turns t
      LEFT JOIN (SELECT turn_id,count(*) calls,sum(json_extract(payload,'$.outputTokens')) output,
        min(json_extract(payload,'$.modelId')) model FROM codex_steps WHERE session_id=? AND seq<=? GROUP BY turn_id) s USING(turn_id)
      LEFT JOIN (SELECT turn_id,count(*) n FROM codex_compactions WHERE session_id=? GROUP BY turn_id) c USING(turn_id)
      WHERE t.session_id=? ORDER BY t.completed_at`);
    const lastId = state.turn ?? state.lastTurn?.id;
    const modelTiming = new Map();
    let lastTiming;
    for (const turn of turns.iterate(id, pos, id, id)) {
      const timing = turnTiming(turn, live?.read(id, turn.turn_id));
      addTiming(acc, { ...timing, ttftMs: timing.turnTtftMs });
      if (turn.model && timing.speedEligible) {
        const group = modelTiming.get(turn.model) ?? { ms: 0, tokens: 0 };
        group.ms += timing.generationMs;
        group.tokens += timing.outputTokens;
        modelTiming.set(turn.model, group);
      }
      if (turn.turn_id === lastId) lastTiming = timing;
    }
    const latest = { ...latestUsage(state), ...lastTiming, ttftMs: lastTiming?.turnTtftMs };
    const summary = aggregate(acc, "generation", { latest, ttftBasis: lastTiming?.ttftBasis ?? "turn_ttft" });
    Object.assign(summary.performance, { durationMs: lastTiming?.turnDurationMs, generationMs: lastTiming?.generationMs,
      totalTokPerSec: lastTiming?.totalTokPerSec });
    const value = { acc, summary, modelTiming };
    memo.delete(id);
    if (memo.size >= 24) memo.delete(memo.keys().next().value);
    memo.set(id, { key, value });
    return value;
  }
  async function readOne(id, descendant = false) {
    source ??= database.read();
    const columns = database.threadColumns();
    const fields = ["id", ...familyColumns, "archived", "rollout_path", "model", "reasoning_effort", "cwd", "git_branch", "sandbox_policy", "approval_mode"];
    const row = source.prepare("SELECT " + fields.filter(field => columns.has(field)).join(",") + " FROM threads WHERE id=?").get(id);
    if (!row?.rollout_path) return undefined;
    const file = await database.rollout(row.rollout_path);
    if (!file) return undefined;
    const archived = Boolean(row.archived);
    const reader = await roundRollout(findBase, file, id, archived);
    const { info, identity } = await reader.inspect();
    const stamp = [identity, info.size, info.mtimeMs].join(":");
    const previous = cursorFor(id);
    const indexedState = previous && JSON.parse(previous.state_json);
    const usableLedger = indexedState?.version === parserVersion;
    const usableIndex = usableLedger && previous.file_identity === identity && indexedState.revision === telemetryRevision &&
      previous.byte_offset <= info.size && previous.sampled_size <= info.size &&
      (indexedState.source.size !== info.size || indexedState.source.mtimeMs === info.mtimeMs);
    const indexedCurrent = usableIndex && previous.sampled_size === info.size;
    const attachment = codexWorktree(source, id);
    const owner = activityOwner(codexThreadFamily(source, row, descendant));
    const settings = !descendant && await permissions?.read(id).catch(() => undefined);
    const branch = words(row.git_branch, 80) ?? indexedState?.environment?.branch ?? await worktreeBranch(attachment?.root);
    const readOneKey = indexedCurrent ? JSON.stringify([
      descendant, stamp, previous.byte_offset, previous.sampled_size, live?.revision ?? 0,
      row.model, row.reasoning_effort, row.cwd, row.git_branch, row.sandbox_policy, row.approval_mode,
      attachment?.root ?? null, branch ?? null, owner,
      settings?.source, settings?.effective, settings?.permissionMode, settings?.lastTurn?.turnId, settings?.lastTurn?.permissionMode,
    ]) : undefined;
    if (readOneKey) {
      const hit = readOneCache.get(id + ":" + (descendant ? "1" : "0"));
      if (hit?.key === readOneKey) {
        readOneCache.delete(id + ":" + (descendant ? "1" : "0"));
        readOneCache.set(id + ":" + (descendant ? "1" : "0"), hit);
        return { ...hit.value, ...(hit.value.index ? { index: { ...hit.value.index, agent: { ...hit.value.index.agent } } } : {}) };
      }
    }
    const bound = usableLedger ? (indexedState.seqBase ?? 0) + previous.byte_offset : 0;
    const aggregateView = usableLedger ? indexed(id, previous.file_identity, bound, indexedState) : undefined;
    if (!indexedCurrent) schedule({ id, file, identity, archived, model: label(row.model), effort: label(row.reasoning_effort) }, true);
    let state = indexedState;
    if (!indexedCurrent) {
      const cached = tails.get(id);
      const resume = usableIndex && !indexedState.skip && info.size - previous.byte_offset <= tailSize
        ? { offset: previous.byte_offset, state: indexedState } : undefined;
      const tailKey = stamp + ":" + (resume?.offset ?? "clipped");
      let tail = cached?.key === tailKey ? cached.value : undefined;
      if (!tail) {
        tail = await quickSummary(reader, info, row, resume);
        tails.delete(id);
        if (tails.size >= 24) tails.delete(tails.keys().next().value);
        tails.set(id, { key: tailKey, value: tail });
      }
      state = tail;
    }
    const latest = latestUsage(state);
    const streamFacts = state.contextWithdrawn ? undefined : live?.read(id, state.turn ?? state.lastTurn?.id);
    const observedUsage = state.contextWithdrawn ? undefined
      : state.turn && streamFacts?.usage ? streamFacts.usage : latest ?? streamFacts?.usage;
    const groups = observedUsage?.promptTokens === latest?.promptTokens ? codexContextBuckets(state, latest) : undefined;
    const resolvedBranch = words(row.git_branch, 80) ?? state.environment?.branch ?? branch;
    const applied = state.turn && settings?.lastTurn?.turnId === state.turn ? settings.lastTurn : undefined;
    const permission = applied ? applied.permissionMode
      : settings?.source && settings.source !== "unknown" ? settings.permissionMode
      : state.environment?.permission ?? (!permissions ? permissionMode(row.sandbox_policy, row.approval_mode) : undefined);
    const environment = { workspace: state.environment?.workspace ?? dirnameLabel(row.cwd),
      branch: resolvedBranch, worktree: attachment ? true : undefined, mode: state.environment?.mode,
      permission,
      permissionSource: applied ? "rollout" : settings?.source === "unknown" ? undefined : settings?.source,
      permissionEffective: applied ? "active_turn" : settings?.effective === "unknown" ? undefined : settings?.effective };
    const result = {
      environment, turnAborted: state.turnAborted,
      sourceKey: stamp + ":" + (usableIndex ? previous.byte_offset : "tail") + ":" + (live?.revision ?? 0) + ":" + JSON.stringify([environment, owner]),
      observedAt: time(info.mtimeMs), source: "codex.rollout", inputBasis: basis,
      indexing: !indexedCurrent || undefined, latest: observedUsage,
      window: state.window, modelId: state.model ?? label(row.model), effort: state.effort ?? label(row.reasoning_effort),
      occupied: state.compactedBaseline ? state.postCompactOccupied : observedUsage?.promptTokens,
      groups, bucketScope: "session", bucketBasis: indexedCurrent ? "provider_usage_rollout_o200k_base" : "provider_usage_and_rollout_events",
      bucketStatus: groups ? "available" : "unavailable", costStatus: "unavailable",
      ...(aggregateView?.summary ?? {
        performance: { durationMs: state.lastTurn?.durationMs ?? streamFacts?.durationMs,
          ttfbMs: streamFacts?.ttftMs ?? state.lastTtft,
          ttftBasis: streamFacts?.ttftMs !== undefined ? "observed_delta" : state.lastTurn?.ttftBasis },
        cache: { latestPct: latest?.cacheHitPct },
        totals: state.totals?.promptTokens !== undefined && state.totals?.outputTokens !== undefined ? {
          prompt: state.totals.promptTokens, cached: state.totals.cachedInputTokens,
          output: state.totals.outputTokens, thinking: state.totals.thinkingTokens,
        } : undefined,
      }),
    };
    result.cache = { ...result.cache, latestPct: observedUsage?.cacheHitPct };
    result.compactionCount = reader.incomplete ? undefined : state.activeCompactions?.length ?? (indexedCurrent ? 0 : undefined);
    result.lastCompactedAt = state.lastCompactedAt;
    if (usableLedger) {
      const db = readIndex();
      const total = aggregateView.acc.calls;
      result.stepsStatus = indexedCurrent ? "available" : "stale";
      result.steps = (limit, before) => {
        const threshold = Math.min(before ?? Number.MAX_SAFE_INTEGER, bound + 1);
        const remaining = before === undefined ? total : db.prepare("SELECT count(*) n FROM codex_steps WHERE session_id=? AND seq<?").get(id, threshold).n;
        const rows = db.prepare(`SELECT s.seq,s.payload,c.response_id IS NOT NULL is_compaction,t.*,
          (SELECT count(*) FROM codex_steps x WHERE x.session_id=s.session_id AND x.turn_id=s.turn_id) calls,
          (SELECT count(*) FROM codex_compactions x WHERE x.session_id=s.session_id AND x.turn_id=s.turn_id) compactions
          FROM codex_steps s LEFT JOIN codex_compactions c USING(session_id,response_id)
          LEFT JOIN codex_turns t USING(session_id,turn_id)
          WHERE s.session_id=? AND s.seq<? ORDER BY s.seq DESC LIMIT ?`).all(id, threshold, limit);
        return { total, items: rows.map((r, i) => stepView(r, remaining - i, result.index.agent, live, requests)),
          hasMore: remaining > rows.length };
      };
      const agent = { ...owner, agentId: "main", agentKind: owner.isSubagent ? "subagent" : "main",
        shortLabel: owner.isSubagent ? owner.subagentRole ?? "子代理" : "主代理",
        callCount: total, promptTokens: result.totals?.prompt, outputTokens: result.totals?.output,
        avgTokPerSec: result.performance?.avgTokPerSec, lastActiveAt: latest?.createdAt };
      result.index = { id, bound, acc: aggregateView.acc,
        modelTiming: aggregateView.modelTiming, agent };
    }
    if (readOneKey) {
      const slot = id + ":" + (descendant ? "1" : "0");
      readOneCache.delete(slot);
      if (readOneCache.size >= 64) readOneCache.delete(readOneCache.keys().next().value);
      readOneCache.set(slot, { key: readOneKey, value: result });
      return { ...result, ...(result.index ? { index: { ...result.index, agent: { ...result.index.agent } } } : {}) };
    }
    return result;
  }
  const snapshotFilter = (states, table = "") => ({
    where: states.map(() => "(" + table + "session_id=? AND " + table + "seq<=?)").join(" OR "),
    values: states.flatMap(x => [x.id, x.bound]),
  });
  function modelsFor(states) {
    const range = snapshotFilter(states);
    return readIndex().prepare(
      "SELECT json_extract(payload,'$.modelId') modelId, count(*) callCount,"
      + " sum(json_extract(payload,'$.promptTokens')) promptTokens,sum(json_extract(payload,'$.cachedInputTokens')) cachedInputTokens,"
      + " sum(json_extract(payload,'$.outputTokens')) outputTokens FROM codex_steps WHERE (" + range.where + ")"
      + " AND json_type(payload,'$.modelId')='text' GROUP BY modelId ORDER BY callCount DESC,modelId"
    ).all(...range.values).map(row => {
      let tokens = 0, ms = 0;
      for (const state of states) {
        const group = state.modelTiming.get(row.modelId);
        if (group) { tokens += group.tokens; ms += group.ms; }
      }
      return { modelLabel: row.modelId, ...Object.fromEntries(Object.entries(row).filter(([,value]) => value !== null)),
        avgTokPerSec: ms > 0 ? round1(tokens * 1000 / ms) : undefined };
    });
  }

  function familySteps(states, limit, before) {
    const db = readIndex();
    const range = snapshotFilter(states, "s.");
    const lookup = db.prepare("SELECT s.rowid ordinal,json_extract(s.payload,'$.createdAt') at FROM codex_steps s WHERE s.rowid=? AND (" + range.where + ")");
    const anchor = before === undefined ? undefined : lookup.get(before, ...range.values);
    if (before !== undefined && !anchor) throw new HttpError(410, "CURSOR_EXPIRED", "会话索引已更新，请重新读取");
    const filter = anchor ? " AND (coalesce(json_extract(s.payload,'$.createdAt'),'') < ? OR (coalesce(json_extract(s.payload,'$.createdAt'),'') = ? AND s.rowid < ?))" : "";
    const cutoff = anchor ? [anchor.at ?? "", anchor.at ?? "", anchor.ordinal] : [];
    const where = " WHERE (" + range.where + ")" + filter;
    const total = states.reduce((n, state) => n + state.acc.calls, 0);
    const remaining = anchor ? db.prepare("SELECT count(*) n FROM codex_steps s" + where).get(...range.values, ...cutoff).n : total;
    const query = `SELECT s.rowid ordinal,s.session_id,s.payload,c.response_id IS NOT NULL is_compaction,
      t.status,t.duration_ms,t.native_duration_ms,t.ttft_ms,t.ttft_basis,t.tool_count,
      (SELECT count(*) FROM codex_steps x WHERE x.session_id=s.session_id AND x.turn_id=s.turn_id) calls,
      (SELECT count(*) FROM codex_compactions x WHERE x.session_id=s.session_id AND x.turn_id=s.turn_id) compactions
      FROM codex_steps s LEFT JOIN codex_compactions c USING(session_id,response_id)
      LEFT JOIN codex_turns t USING(session_id,turn_id)`;
    const rows = db.prepare(query + where + " ORDER BY json_extract(s.payload,'$.createdAt') DESC,s.rowid DESC LIMIT ?")
      .all(...range.values, ...cutoff, limit);
    return { total, hasMore: remaining > rows.length, items: rows.map((r, i) => {
      const owner = states.find(state => state.id === r.session_id);
      return stepView(r, remaining - i, owner.agent, live, requests);
    }) };
  }

  function rangeSummariesFor(states, tzOffsetMinutes, nowMs) {
    const db = readIndex();
    const bounds = callRangeBounds(nowMs, tzOffsetMinutes);
    const today = rangeBucketAccumulator();
    const week = rangeBucketAccumulator();
    const all = rangeBucketAccumulator();
    const seenTurnsToday = new Set();
    const seenTurnsWeek = new Set();
    const seenTurnsAll = new Set();
    const range = snapshotFilter(states, "s.");
    const measured = new Map(states.map(state => [state.id, requests.forThread(state.id)]));
    const requestTotals = new Map();
    const query = db.prepare(`SELECT s.session_id, s.turn_id, s.response_id,
      json_extract(s.payload,'$.requestWindow.item') item,
      json_extract(s.payload,'$.createdAt') createdAt,
      json_extract(s.payload,'$.cacheHitPct') cacheHitPct,
      json_extract(s.payload,'$.promptTokens') promptTokens,
      json_extract(s.payload,'$.cachedInputTokens') cachedInputTokens,
      json_extract(s.payload,'$.freshInputTokens') freshInputTokens,
      json_extract(s.payload,'$.outputTokens') outputTokens,
      t.duration_ms, t.native_duration_ms
      FROM codex_steps s LEFT JOIN codex_turns t USING(session_id,turn_id)
      WHERE (${range.where})`);
    const addWithUniqueTurnDuration = (bucket, seenTurns, row, turnDurationMs, requestDurationMs) => {
      if (requestDurationMs !== undefined) {
        const totals = requestTotals.get(bucket) ?? { timedRequestCount: 0, totalRequestDurationMs: 0 };
        totals.timedRequestCount++;
        totals.totalRequestDurationMs += requestDurationMs;
        requestTotals.set(bucket, totals);
      }
      let durationMs;
      if (turnDurationMs !== undefined) {
        const turnKey = row.turn_id ? `${row.session_id}:${row.turn_id}` : undefined;
        if (!turnKey || !seenTurns.has(turnKey)) {
          if (turnKey) seenTurns.add(turnKey);
          durationMs = turnDurationMs;
        }
      }
      addRangeSample(bucket, {
        cacheHitPct: row.cacheHitPct,
        promptTokens: row.promptTokens,
        cachedInputTokens: row.cachedInputTokens,
        freshInputTokens: row.freshInputTokens,
        outputTokens: row.outputTokens,
        durationMs,
      });
    };
    for (const row of query.iterate(...range.values)) {
      const facts = row.turn_id ? live?.read(row.session_id, row.turn_id) : undefined;
      const turnDurationMs = finite(row.native_duration_ms ?? facts?.durationMs ?? row.duration_ms);
      const ms = Date.parse(row.createdAt);
      const request = measured.get(row.session_id)?.get(row.response_id);
      const requestMs = request && request.item === row.item && request.turn === row.turn_id && request.receipt_ms === ms
        ? request.duration_ms : undefined;
      addWithUniqueTurnDuration(all, seenTurnsAll, row, turnDurationMs, requestMs);
      if (Number.isFinite(ms) && ms < bounds.tomorrowStartMs) {
        if (ms >= bounds.weekStartMs) addWithUniqueTurnDuration(week, seenTurnsWeek, row, turnDurationMs, requestMs);
        if (ms >= bounds.todayStartMs) addWithUniqueTurnDuration(today, seenTurnsToday, row, turnDurationMs, requestMs);
      }
    }
    return {
      today: { ...finishRangeBucket(today), ...requestTotals.get(today) },
      week: { ...finishRangeBucket(week), ...requestTotals.get(week) },
      all: { ...finishRangeBucket(all), ...requestTotals.get(all) },
    };
  }

  async function read(id) {
    const main = await readOne(id);
    if (!main) return undefined;
    const refs = children(id);
    main.hasAgentLinks = refs !== undefined;
    const childrenRead = refs?.length ? await Promise.all(refs.map(async child => {
      try { return await readOne(child, true); } catch { return undefined; }
    })) : [];
    const ready = childrenRead.map((child, index) => {
      if (!child?.index) return undefined;
      const state = {
        ...child.index,
        agent: { ...child.index.agent, agentId: refs[index], agentKind: "subagent", shortLabel: child.index.agent.subagentRole ?? "子代理 #" + (index + 1) },
      };
      return state;
    }).filter(Boolean);
    const expectedComplete = refs === undefined || ready.length === refs.length && !childrenRead.some(item => item?.indexing);
    main.sourceKey = JSON.stringify([main.sourceKey, refs, childrenRead.map(child => child?.sourceKey),
      requests.refresh([id, ...ready.map(state => state.id)])]);
    if (main.index) {
      main.models = (scope) => modelsFor(scope === "all" ? [main.index, ...ready] : [main.index]);
      main.agents = [main.index.agent, ...ready.map(x => x.agent)];
      if (expectedComplete && refs !== undefined) main.calls = { ...main.calls, subagent: 0 };
      main.primaryView = { calls: main.calls, totals: main.totals, performance: main.performance, cache: main.cache,
        compactionCount: main.compactionCount, lastCompactedAt: main.lastCompactedAt };
      main.allSteps = (limit, before) => familySteps([main.index, ...ready], limit, before);
      main.rangeSummaries = (scope, tzOffsetMinutes, nowMs) =>
        rangeSummariesFor(scope === "all" ? [main.index, ...ready] : [main.index], tzOffsetMinutes, nowMs);
      if (ready.length) {
        const acc = accumulator();
        for (const item of [main.index, ...ready]) {
          for (const key of ["calls","prompt","cached","output","thinking","compactionCount","compressionCalls",
            "speedTokens","speedMs","speedSamples","ttftTotal","ttftSamples"]) acc[key] += item.acc[key] ?? 0;
          for (const key of ["prompt", "cached", "output", "thinking"]) acc.known[key] = (acc.known[key] ?? 0) + (item.acc.known[key] ?? 0);
        }
        acc.lastCompactedAt = main.lastCompactedAt;
        acc.latestTtft = main.index.acc.latestTtft;
        const latest = { ...main.latest, tokPerSec: main.performance?.tokPerSec, ttftMs: main.performance?.ttfbMs,
          totalTokPerSec: main.performance?.totalTokPerSec, speedBasis: main.performance?.speedBasis };
        const combined = aggregate(acc, "generation", { latest, ttftBasis: main.performance?.ttftBasis ?? "turn_ttft",
          main: main.index.acc.calls, subagent: expectedComplete ? acc.calls - main.index.acc.calls : undefined });
        combined.performance = { ...main.performance, ...combined.performance };
        Object.assign(main, combined, { compactionCount: main.compactionCount, lastCompactedAt: main.lastCompactedAt });
      }
      if (!expectedComplete) {
        main.allStatus = "stale";
        if (childrenRead.some(item => item?.indexing)) main.indexing = true;
      }
    }
    return main;
  }

  async function readUsage(from, to, {
    retainFrom = from, createdBy, budgetMs = 10_000, budgetBytes = 256 * 1024 * 1024, signal,
  } = {}) {
    signal?.throwIfAborted();
    const db = database.read();
    const columns = database.threadColumns();
    const fields = ["id", "rollout_path", "name", "title", "cwd", "model", "reasoning_effort", "archived"].filter(name => columns.has(name));
    const filters = [], values = [];
    const hasUpdatedAt = columns.has("updated_at_ms");
    if (hasUpdatedAt) {
      filters.push("updated_at_ms >= ?");
      values.push(Date.parse(from) - 86_400_000);
    }
    if (createdBy !== undefined && columns.has("created_at_ms")) {
      filters.push("(created_at_ms IS NULL OR created_at_ms <= ?)");
      values.push(createdBy);
    }
    const where = filters.length ? " WHERE " + filters.join(" AND ") : "";
    const order = hasUpdatedAt ? "updated_at_ms DESC" : "rowid DESC";
    const rows = db.prepare("SELECT " + fields.join(",") + " FROM threads" + where + " ORDER BY " + order).all(...values);
    const end = performance.now() + budgetMs;
    let complete = true, failed = 0, scanned = 0;
    const identities = new Map();
    for (const row of rows) {
      signal?.throwIfAborted();
      if (performance.now() >= end || scanned >= budgetBytes) { complete = false; break; }
      let file, snapshot;
      try {
        file = await database.rollout(row.rollout_path);
        if (file) {
          const reader = await roundRollout(findBase, file, row.id, Boolean(row.archived));
          snapshot = await reader.inspect();
          if (reader.incomplete) complete = false;
        }
        if (!snapshot?.info.isFile()) { failed++; continue; }
      } catch { failed++; continue; }
      const { info, identity } = snapshot;
      identities.set(row.id, identity);
      const prior = cursorFor(row.id);
      const state = prior && JSON.parse(prior.state_json);
      if (prior?.file_identity === identity && prior.sampled_size === info.size && state.version === parserVersion &&
          state.revision === telemetryRevision && state.source.mtimeMs === info.mtimeMs) continue;
      let pass;
      do {
        const timeout = end - performance.now();
        if (timeout <= 0 || scanned >= budgetBytes) break;
        const waiting = schedule({ id: row.id, file, identity, archived: Boolean(row.archived), model: label(row.model), effort: label(row.reasoning_effort) });
        if (!waiting) break;
        const controller = new AbortController();
        const stop = signal ? AbortSignal.any([signal, controller.signal]) : controller.signal;
        try {
          pass = await Promise.race([waiting, delay(timeout, undefined, { signal: stop })]);
        } finally { controller.abort(); }
        signal?.throwIfAborted();
        scanned += pass?.bytes ?? 0;
        if (pass?.failed) { failed++; break; }
      } while (pass && !pass.complete);
      if (!pass?.complete || pass.failed) complete = false;
    }
    const indexDb = readIndex();
    if (!indexDb) return { records: [], complete: complete && !identities.size, failed };
    const lo = new Date(Date.parse(retainFrom) - 86_400_000).toISOString();
    const hi = new Date(Date.parse(to) + 2 * 86_400_000).toISOString();
    const get = indexDb.prepare(`SELECT payload FROM codex_steps
      WHERE session_id=? AND json_extract(payload,'$.createdAt')>=? AND json_extract(payload,'$.createdAt')<?
      ORDER BY seq`);
    const records = [];
    const checkpoint = eventLoopSlice();
    for (const row of rows) {
      const identity = identities.get(row.id);
      if (identity === undefined) continue;
      for (const record of get.iterate(row.id, lo, hi)) {
        const pause = checkpoint();
        if (pause) {
          await pause;
          signal?.throwIfAborted();
        }
        const step = JSON.parse(record.payload);
        // Fork deduplication in the usage ledger requires a provider response ID.
        if (step.usageBasis === "token_count") continue;
        const atMs = Date.parse(step.createdAt);
        if (Number.isFinite(atMs) && atMs > 0) records.push({ row, step, atMs });
      }
    }
    return { records, complete, failed };
  }

  async function close() {
    closed = true;
    clearWorkerIdle();
    for (const entry of queue.values()) entry.resolve({ complete: false, failed: true });
    queue.clear();
    live?.close();
    requests.close();
    await worker?.terminate();
    if (exitingWorkers.size) await Promise.allSettled([...exitingWorkers]);
    index?.close();
    if (!sourcePort) database.close();
  }
  return { read, readUsage, close };
}
