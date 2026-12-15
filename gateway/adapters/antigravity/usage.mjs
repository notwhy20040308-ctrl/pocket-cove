import { existsSync } from "node:fs";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { localDate, localHour } from "../../shared/usage-calendar.mjs";
import { antigravityTrajectorySource } from "./trajectory-source.mjs";

const count = (value) => Number.isSafeInteger(value) && value >= 0;
const completed = new Set(["done", "error", "interrupted", "canceled"]);

export function antigravityStepKey(step) {
  const at = typeof step.createdAtMs === "number" ? step.createdAtMs : Date.parse(step.createdAt);
  return count(step.stepIndex) && Number.isFinite(at) && at > 0 && at <= 8.64e15
    ? JSON.stringify([step.stepIndex, at]) : undefined;
}

function cleanSessionTitle(raw, fallback) {
  const text = String(raw ?? "")
    .replace(/^【AgentPocket(?: 协作)?[^】]*】\s*/i, "")
    .replace(/\r?\n+/g, " ")
    .trim();
  if (!text) return fallback;
  return text.length > 72 ? text.slice(0, 71) + "…" : text;
}

export function parseAgyEffortFromDisplay(displayName) {
  const m = /\((xhigh|high|medium|low|minimal|none|off)\)\s*$/i.exec(String(displayName ?? "").trim());
  return m ? m[1].toLowerCase() : null;
}

export function parseAgyModelName(step) {
  if (typeof step.responseModel === "string" && step.responseModel.trim() && !/^model_placeholder_/i.test(step.responseModel.trim())) {
    return step.responseModel.trim();
  }
  if (typeof step.modelDisplayName === "string" && step.modelDisplayName.trim()) {
    const cleaned = step.modelDisplayName.replace(/\s*\([^)]+\)\s*$/, "").trim();
    if (cleaned && !/^model_placeholder_/i.test(cleaned)) return cleaned;
  }
  if (typeof step.modelKey === "string" && step.modelKey.trim() && !/^model_placeholder_/i.test(step.modelKey.trim())) {
    return step.modelKey.trim();
  }
  return "unknown";
}

function heatmapPoints(records, from, to, localDate) {
  const days = new Map();
  for (const record of records) {
    const date = localDate(record.atMs);
    if (date < from || date > to) continue;
    const point = days.get(date) ?? { date, measuredRequests: 0 };
    point.measuredRequests++;
    for (const name of ["inputTokens", "cachedInputTokens", "outputTokens"]) {
      if (count(record[name])) point[name] = (point[name] ?? 0) + record[name];
    }
    days.set(date, point);
  }
  return { points: [...days.values()] };
}

export function* monitorReceipts(entries) {
  for (const [trajId, traj] of Object.entries(entries)) {
    if (!Array.isArray(traj?.steps)) continue;
    const sessionTitle = cleanSessionTitle(traj.title, "Antigravity " + trajId.slice(0, 8));
    for (const step of traj.steps) {
      if (step?.isComplete !== true || !count(step.stepIndex)) continue;
      const owner = step.originCascadeId ?? step.sourceCascadeId;
      if (typeof owner === "string" && owner !== trajId) continue;
      const atMs = typeof step.createdAtMs === "number" ? step.createdAtMs : Date.parse(step.createdAt);
      if (!Number.isFinite(atMs) || atMs <= 0 || atMs > 8.64e15) continue;
      const fields = { inputTokens: step.inputTokens, cachedInputTokens: step.cacheReadTokens,
        outputTokens: step.outputTokens, thinkingTokens: step.thinkingTokens };
      if (![fields.inputTokens, fields.cachedInputTokens, fields.outputTokens].some(value => count(value) && value > 0)) continue;
      const key = JSON.stringify([trajId, step.stepIndex, atMs]);
      yield [key, { atMs, agent: "antigravity", sessionId: "antigravity:" + trajId, sessionTitle,
        model: parseAgyModelName(step), effort: parseAgyEffortFromDisplay(step.modelDisplayName),
        ...Object.fromEntries(Object.entries(fields).filter(([, value]) => count(value))) }];
    }
  }
}

export function createAntigravityUsage(config, source = antigravityTrajectorySource(config)) {
  const file = config.stateDir && join(config.stateDir, "antigravity-usage-receipts.sqlite");
  let db, sampled, receiptDataVersion;
  const memory = new Map();
  const sessions = new Map();
  function index() {
    if (!db) {
      db = new DatabaseSync(file);
      db.exec("PRAGMA journal_mode=WAL; PRAGMA busy_timeout=1000; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-2000;"
        + "CREATE TABLE IF NOT EXISTS receipts(id TEXT PRIMARY KEY, at_ms INTEGER, payload TEXT);"
        + "CREATE INDEX IF NOT EXISTS receipts_time ON receipts(at_ms);"
        + "CREATE TABLE IF NOT EXISTS session_steps(session_id TEXT, receipt TEXT, payload TEXT, PRIMARY KEY(session_id,receipt))");
    }
    return db;
  }
  function observeSessionSteps(id, steps) {
    const observed = new Map(), unkeyed = [];
    for (const step of steps) {
      const key = antigravityStepKey(step);
      if (!key) {
        unkeyed.push(step);
        continue;
      }
      const prior = observed.get(key);
      // Native SQLite can distinguish two physical rows at the same instant.
      // Monitor mirrors have the same step identity and update one receipt.
      observed.set(prior && prior.stepId !== step.stepId ? key + ":" + step.stepId : key, step);
    }
    const measured = [...observed].filter(([, step]) => completed.has(step.status) &&
      [step.promptTokens, step.cachedInputTokens, step.outputTokens].some(count));
    let history;
    if (file) {
      const store = index();
      const put = store.prepare("INSERT INTO session_steps VALUES(?,?,?) ON CONFLICT(session_id,receipt)"
        + " DO UPDATE SET payload=json_patch(session_steps.payload,excluded.payload)"
        + " WHERE session_steps.payload<>json_patch(session_steps.payload,excluded.payload) RETURNING payload");
      // Keep recent session receipts in memory while the on-disk index is unchanged.
      store.exec(measured.length ? "BEGIN IMMEDIATE" : "BEGIN");
      try {
        const version = store.prepare("PRAGMA data_version").get().data_version;
        if (version !== receiptDataVersion) {
          sessions.clear();
          receiptDataVersion = version;
        }
        history = sessions.get(id) ?? new Map(store.prepare("SELECT receipt,payload FROM session_steps WHERE session_id=?")
          .all(id).map(row => [row.receipt, JSON.parse(row.payload)]));
        const updates = [];
        for (const [key, step] of measured) {
          const prior = history.get(key);
          if (prior && Object.entries(step).every(([name, value]) => value === undefined || (value === null ? !Object.hasOwn(prior, name) : prior[name] === value))) continue;
          const saved = put.get(id, key, JSON.stringify(step));
          if (saved) updates.push([key, JSON.parse(saved.payload)]);
        }
        store.exec("COMMIT");
        for (const [key, step] of updates) history.set(key, step);
        sessions.delete(id);
        if (history.size <= 16_384) {
          sessions.set(id, history);
          if (sessions.size > 8) sessions.delete(sessions.keys().next().value);
        }
      } catch (error) {
        store.exec("ROLLBACK");
        throw error;
      }
    } else {
      history = sessions.get(id) ?? new Map();
      for (const [key, step] of measured) history.set(key, { ...history.get(key), ...step });
      sessions.set(id, history);
    }
    for (const [key, step] of history) observed.set(key, step);
    return [...observed.values(), ...unkeyed];
  }
  async function readReceipts(from, to) {
    const cached = await source.read(source.defaultFile, 64 * 1024 * 1024);
    if (!cached && !sampled && (!file || !existsSync(file))) throw Error("Usage monitor cache unavailable");
    const lo = Date.parse(from) - 86_400_000, hi = Date.parse(to) + 2 * 86_400_000;
    if (!file) {
      if (cached && cached !== sampled) for (const [key, record] of monitorReceipts(cached.entries)) memory.set(key, record);
      sampled = cached ?? sampled;
      return [...memory.values()].filter(record => record.atMs >= lo && record.atMs < hi);
    }
    const store = index();
    if (cached && cached !== sampled) {
      const put = store.prepare("INSERT INTO receipts VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET payload=json_patch(receipts.payload,excluded.payload)"
        + " WHERE receipts.payload<>json_patch(receipts.payload,excluded.payload)");
      store.exec("BEGIN IMMEDIATE");
      try {
        for (const [key, record] of monitorReceipts(cached.entries)) put.run(key, record.atMs, JSON.stringify(record));
        store.exec("COMMIT");
        sampled = cached;
      } catch (error) {
        store.exec("ROLLBACK");
        throw error;
      }
    }
    return store.prepare("SELECT payload FROM receipts WHERE at_ms>=? AND at_ms<? ORDER BY at_ms,id")
      .all(lo, hi).map(row => JSON.parse(row.payload));
  }
  return {
    heatmapMeta: { source: "antigravity.usage_monitor", coverage: "local_measurements", inputBasis: "as_reported" },
    recapInputBasis: "as_reported",
    ...(source.defaultFile ? { async readHeatmap(from, to, { localDate: date }) {
      return heatmapPoints(await readReceipts(from, to), from, to, date);
    } } : {}),
    async readRecapEvents(from, to, timeZone) {
      if (!source.defaultFile) return [];
      try {
        return (await readReceipts(from, to)).flatMap(record => {
          const date = localDate(record.atMs, timeZone);
          if (date < from || date > to) return [];
          return [{ ...record, date, hour: localHour(record.atMs, timeZone), projectHint: "", synthetic: false }];
        });
      } catch { return { events: [], complete: false }; }
    },
    nativeReceipts: Boolean(file), observeSessionSteps,
    close() { db?.close(); db = sampled = undefined; sessions.clear(); },
  };
}
