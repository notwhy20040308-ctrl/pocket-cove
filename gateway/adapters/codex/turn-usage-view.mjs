import { DatabaseSync } from "node:sqlite";
import { Worker } from "node:worker_threads";
import { join } from "node:path";
import { cursor, HttpError, position, sha } from "../../shared/common.mjs";
import { time } from "../../application/telemetry-metrics.mjs";
import { turnUsagePage } from "../../application/turn-usage.mjs";
import { familyColumns, codexThreadFamily } from "./session-family.mjs";
import { codexHistoryBases } from "./history-base.mjs";
import { roundParserVersion, roundRollout, roundSource, sourceChanged } from "./turn-usage-store.mjs";

const gone = () => new HttpError(404, "SESSION_NOT_FOUND", "会话或子代理不可用");
const available = row => row?.rollout_path && !row.archived;
const compareId = (a, b) => a < b ? -1 : a > b ? 1 : 0;
const activityTime = row => time(row.updated_at_ms ?? (row.updated_at === undefined ? undefined : row.updated_at * 1000)) ?? null;

export function codexTurnUsage(config, database, hidden, prefix = "") {
  const cacheFile = join(config.stateDir, "codex-turn-usage.sqlite");
  const findBase = codexHistoryBases(config.codexHome);
  const pending = new Map();
  const retries = new Map();
  const workerIdleMs = 60_000;
  const exitingWorkers = new Set();
  let active, reader, worker, workerIdleTimer, closed = false;
  function clearWorkerIdle() {
    if (workerIdleTimer) { clearTimeout(workerIdleTimer); workerIdleTimer = undefined; }
  }
  function armWorkerIdle() {
    clearWorkerIdle();
    if (closed || !worker || active || pending.size) return;
    workerIdleTimer = setTimeout(() => {
      workerIdleTimer = undefined;
      if (closed || !worker || active || pending.size) return;
      const idleWorker = worker;
      worker = undefined;
      const stopping = Promise.resolve(idleWorker.terminate()).catch(() => {}).finally(() => exitingWorkers.delete(stopping));
      exitingWorkers.add(stopping);
    }, workerIdleMs);
    workerIdleTimer.unref();
  }

  function schedule(job) {
    if (closed || active?.id === job.id || pending.has(job.id) || (retries.get(job.id) ?? 0) > Date.now()) return;
    pending.set(job.id, job);
    if (pending.size > 64) pending.delete(pending.keys().next().value);
    advance();
  }

  function advance() {
    if (closed || active || !pending.size) { armWorkerIdle(); return; }
    clearWorkerIdle();
    const [key, job] = pending.entries().next().value;
    pending.delete(key);
    active = job;
    if (!worker) {
      const currentWorker = new Worker(new URL("./turn-usage-worker.mjs", import.meta.url), { workerData: { cacheFile, home: config.codexHome } });
      worker = currentWorker;
      currentWorker.unref();
      currentWorker.on("message", result => {
        if (worker !== currentWorker) return;
        const current = active;
        active = undefined;
        if (current) {
          if (result.failed) {
            retries.set(current.id, Date.now() + 3000);
            if (retries.size > 64) retries.delete(retries.keys().next().value);
            console.warn("Codex turn usage index unavailable", result.failed);
          } else if (!result.complete) pending.set(current.id, current);
        }
        advance();
      });
      currentWorker.on("error", error => {
        if (worker !== currentWorker) return;
        console.warn("Codex turn usage worker unavailable", error.code ?? error.name);
      });
      currentWorker.on("exit", () => {
        if (worker !== currentWorker) return;
        if (active) retries.set(active.id, Date.now() + 3000);
        active = worker = undefined;
        advance();
      });
    }
    worker.postMessage(job);
  }

  function index() {
    if (reader) return reader;
    try {
      reader = new DatabaseSync(cacheFile, { readOnly: true });
      reader.exec("PRAGMA busy_timeout=75; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-2000");
      return reader;
    } catch { return undefined; }
  }

  function persisted(id) {
    try { return roundSource(index(), id); }
    catch { return {}; }
  }

  const publicId = id => prefix + id;
  const hiddenId = id => hidden?.has("codex:" + publicId(id));
  function sourceFields() {
    const columns = database.threadColumns();
    return [...new Set(["id", "rollout_path", "archived", "updated_at_ms", "updated_at", ...familyColumns])]
      .filter(field => columns.has(field));
  }
  function sourceRow(id) {
    return database.read().prepare("SELECT " + sourceFields().join(",") + " FROM threads WHERE id=?").get(id);
  }

  function family(id) {
    const db = database.read();
    const columns = database.threadColumns();
    const edges = [];
    if (db.prepare("SELECT 1 FROM sqlite_master WHERE name='thread_spawn_edges'").get()) {
      edges.push("SELECT parent_thread_id, child_thread_id FROM thread_spawn_edges");
    }
    if (columns.has("attached_thread_parent_id")) {
      edges.push("SELECT attached_thread_parent_id, id FROM threads WHERE attached_thread_parent_id IS NOT NULL");
    }
    if (columns.has("source")) {
      const json = "CASE WHEN json_valid(source) THEN source END";
      const parent = "json_extract(" + json + ", '$.subagent.thread_spawn.parent_thread_id')";
      edges.push("SELECT " + parent + ", id FROM threads WHERE " + parent + " IS NOT NULL");
    }
    const retired = JSON.stringify(persisted(id).published?.retiredAgents ?? []);
    return edges.length ? db.prepare("WITH RECURSIVE edges(parent, child) AS (" + edges.join(" UNION ALL ") + "), "
      + "family(id) AS (VALUES(?) UNION SELECT child FROM edges JOIN family ON edges.parent=family.id "
      + "WHERE child NOT IN (SELECT value FROM json_each(?))) "
      + "SELECT " + sourceFields().map(field => "threads." + field).join(",")
      + " FROM family JOIN threads USING(id) WHERE threads.id<>?").all(id, retired, id)
      .filter(row => available(row) && !hiddenId(row.id)) : [];
  }

  function pageAgents(root, { before, limit }) {
    const db = database.read();
    const candidates = family(root.id).map(row => {
      const owner = codexThreadFamily(db, row, true).subagentMeta;
      return { agentId: publicId(row.id), kind: "subagent", label: owner?.nickname ?? owner?.role ?? "子代理",
        lastActiveAt: activityTime(row) };
    });
    candidates.sort((a, b) => compareId(b.lastActiveAt ?? "", a.lastActiveAt ?? "") || compareId(a.agentId, b.agentId));
    const items = [{ agentId: "main", kind: "main", label: "主会话", lastActiveAt: activityTime(root) }, ...candidates];
    const revision = sha(JSON.stringify(items)).slice(0, 24);
    const scope = JSON.stringify([publicId(root.id), "roundAgents", revision]);
    const start = position(scope, before) ?? 0;
    const end = start + limit;
    return turnUsagePage({ status: "ready", revision, items: items.slice(start, end), next: end < items.length ? cursor(scope, end) : null });
  }

  function snapshotPage(id, session, { before, limit, agentScope }, published, status) {
    if (!published) {
      if (before) throw new HttpError(400, "INVALID_CURSOR", "轮次索引已更新，请刷新此页");
      return turnUsagePage({ status });
    }
    const db = index();
    const { revision } = published;
    const scope = JSON.stringify([publicId(session), agentScope, "rounds", revision]);
    const start = position(scope, before) ?? 0;
    const rows = db.prepare("SELECT ordinal,payload FROM rounds_rows JOIN rounds_source USING(session_id) "
      + "WHERE session_id=? AND json_extract(published,'$.revision')=? AND ordinal>=? ORDER BY ordinal LIMIT ?")
      .all(id, revision, start, limit + 1);
    if (persisted(id).published?.revision !== revision) return;
    const items = rows.slice(0, limit).map(row => JSON.parse(row.payload));
    const epochs = new Set(items.map(item => item.epochId));
    const currentEpochId = published.epochs.at(-1)?.epochId;
    if (!before && currentEpochId) epochs.add(currentEpochId);
    return turnUsagePage({ status, revision, items, next: rows.length > limit ? cursor(scope, rows[limit].ordinal) : null,
      epochs: published.epochs.filter(epoch => epochs.has(epoch.epochId)).map(({ sequence, ...epoch }) => epoch),
      currentEpochId });
  }

  async function readRounds(root, target, query) {
    const id = target.id;
    let file, source;
    try {
      file = await database.rollout(target.rollout_path);
      source = await roundRollout(findBase, file, id, Boolean(target.archived));
      const { identity, info } = await source.inspect();
      if (!info.isFile()) return turnUsagePage({ status: "unavailable" });
      for (let attempt = 0; attempt < 2; attempt++) {
        const { checkpoint, published } = persisted(id);
        let invalidation;
        if (published) {
          const fd = await source.open();
          try { invalidation = await sourceChanged(fd, published, identity, info); }
          finally { await fd.close(); }
        }
        const current = published && !invalidation && published.version === roundParserVersion && published.size === info.size;
        const caughtUp = checkpoint?.version === roundParserVersion && checkpoint.identity === identity &&
          checkpoint.size === info.size && checkpoint.mtimeMs === info.mtimeMs && checkpoint.caughtUp;
        if (!current && !caughtUp) schedule({ id, file, identity, archived: Boolean(target.archived) });
        if (sourceRow(id)?.rollout_path !== target.rollout_path) return turnUsagePage({ status: "building" });
        if (hiddenId(root.id) || hiddenId(id) || !available(sourceRow(root.id)) ||
            id !== root.id && !family(root.id).some(row => row.id === id)) throw gone();
        const status = current ? published.partial ? "partial" : "ready"
          : caughtUp || (retries.get(id) ?? 0) > Date.now() ? "partial" : "building";
        const page = snapshotPage(id, root.id, query, invalidation ? null : published, status);
        if (page) return page;
      }
      return turnUsagePage({ status: "building" });
    } catch (error) {
      if (error instanceof HttpError) throw error;
      return turnUsagePage({ status: "unavailable" });
    }
  }

  return {
    async read(id, query) {
      const root = sourceRow(id);
      if (!available(root) || hiddenId(id)) throw gone();
      if (query.part === "roundAgents" || query.agentScope !== "main") {
        await readRounds(root, root, { limit: 1, agentScope: "main" });
      }
      if (query.part === "roundAgents") return pageAgents(root, query);
      const target = query.agentScope === "main" ? root : family(id).find(row => publicId(row.id) === query.agentScope);
      if (!target) throw gone();
      return readRounds(root, target, query);
    },
    async close() {
      closed = true;
      clearWorkerIdle();
      pending.clear();
      await worker?.terminate();
      if (exitingWorkers.size) await Promise.allSettled([...exitingWorkers]);
      reader?.close();
    },
  };
}
