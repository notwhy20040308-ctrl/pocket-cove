import { join } from "node:path";
import { existsSync } from "node:fs";
import { stat } from "node:fs/promises";
import { sha } from "../../shared/common.mjs";
import { digest, ledgerStamp, readLedger, readRowInventory, sessionPages } from "../index-usage-pages.mjs";
import { codexUsageKey } from "../usage-identities.mjs";
import { codexDatabaseSource } from "./database-source.mjs";
import { codexHistoryBases } from "./history-base.mjs";
import { latestUsage, parserVersion, telemetryRevision } from "./telemetry-records.mjs";
import { roundRollout } from "./turn-usage-store.mjs";
import { sessionFacts } from "./usage.mjs";

const basis = "includes_cache_read";
const count = value => Number.isSafeInteger(value) && value >= 0 ? value : undefined;
const table = (db, name) => db.prepare("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?").get(name);

function homeSource(config, prefix = "") {
  const stateDir = config.indexSourceStateDir ?? config.stateDir;
  const files = [stateDir, join(stateDir, "recap-index")].map(dir => join(dir, "session-telemetry-v" + parserVersion + ".sqlite"));
  const paths = codexDatabaseSource(config);
  const findBase = codexHistoryBases(config.codexHome);
  // Provider IDs can appear in both a parent and a fork. Prefer the owning thread.
  let owners = new Map();
  let savedCatalog;
  let threads;
  const ledgerCatalogs = new Map();

  function threadRows(file, stamp) {
    if (threads?.stamp === stamp) return threads.rows;
    const db = readLedger(file);
    if (!db) throw Error("Codex thread catalog unavailable");
    try {
      const columns = new Set(db.prepare("PRAGMA table_info(threads)").all().map(row => row.name));
      const fields = ["id","rollout_path","name","title","cwd","model","reasoning_effort","archived","updated_at_ms"].filter(key => columns.has(key));
      const select = "SELECT " + fields.join(",") + " FROM threads";
      const identity = stamp.split(":").slice(0,2).join(":");
      const rows = threads?.identity === identity && columns.has("updated_at_ms") ? threads.rows : new Map();
      if (!rows.size) {
        for (const row of db.prepare(select).iterate()) rows.set(row.id,row);
      } else {
        const ids = new Set(db.prepare("SELECT id FROM threads").all().map(r => r.id));
        for (const key of rows.keys()) if (!ids.has(key)) rows.delete(key);
        const byId = db.prepare(select + " WHERE id=?");
        for (const id of ids) if (!rows.has(id)) rows.set(id,byId.get(id));
        const auditId = [...ids][threads.audit % (ids.size || 1)];
        if (auditId) rows.set(auditId,byId.get(auditId));
        for (const row of db.prepare(select + " WHERE updated_at_ms>=?").iterate(threads.updated)) rows.set(row.id,row);
      }
      let updated = 0;
      for (const row of rows.values()) updated = Math.max(updated, row.updated_at_ms ?? 0);
      threads = { stamp, identity, rows, updated, audit: (threads?.audit ?? 0) + 1 };
      return rows;
    } finally { db.close(); }
  }

  function ledgerCatalog(file, stamp) {
    const previous = ledgerCatalogs.get(file);
    if (previous?.stamp === stamp && previous.expires > Date.now()) return previous;
    const db = readLedger(file);
    if (!db) return;
    try {
      const identity = stamp.split(":").slice(0,2).join(":");
      const prior = previous?.identity === identity ? previous : undefined;
      const watermarks = readRowInventory(db,"codex_cursors","session_id,file_identity,byte_offset,sampled_size",
        row => row.session_id, prior?.watermarks);
      const receipts = readRowInventory(db,"codex_steps","session_id,response_id",row => JSON.stringify([row.session_id,row.response_id]),
        prior?.receipts);
      const result = { stamp, identity, watermarks, receipts, expires: Date.now() + 60000 };
      ledgerCatalogs.set(file,result);
      return result;
    } finally { db.close(); }
  }

  async function catalog() {
    const catalogFile = join(config.codexHome, "state_5.sqlite");
    const [threadStamp, ...stamps] = await Promise.all([catalogFile, ...files].map(ledgerStamp));
    const signature = [threadStamp,...stamps].join(";");
    // Some rollout appends precede their thread DB update. Recheck file stats periodically.
    if (savedCatalog?.signature === signature && Date.now() < savedCatalog.expires) return savedCatalog.sessions;
    const sessions = new Map();
    for (const row of threadRows(catalogFile,threadStamp).values()) sessions.set(row.id, { row, watermarks: [] });
    const candidates = new Map();
    for (const [i,file] of files.entries()) {
      const ledger = ledgerCatalog(file,stamps[i]);
      if (!ledger) continue;
      for (const row of ledger.watermarks.rows.values()) {
        sessions.get(row.session_id)?.watermarks.push([file, row.file_identity, row.byte_offset, row.sampled_size]);
      }
      // The native primary-key index covers this query, without fetching the usage payloads.
      for (const { session_id: id, response_id: response } of ledger.receipts.rows.values()) {
        if (!sessions.has(id)) continue;
        sessions.get(id).captured = (sessions.get(id).captured ?? 0) + 1;
        const prior = candidates.get(response);
        if (!prior) candidates.set(response, id);
        else if (prior !== id) {
          const ids = Array.isArray(prior) ? prior : [prior];
          if (!ids.includes(id)) ids.push(id);
          candidates.set(response, ids);
        }
      }
    }
    owners = new Map();
    const handles = files.map(readLedger).filter(Boolean);
    try {
      const lookups = handles.map(db => db.prepare("SELECT json_extract(payload,'$.providerThreadId') owner FROM codex_steps WHERE session_id=? AND response_id=?"));
      for (const [response, ids] of candidates) {
        if (!Array.isArray(ids)) continue;
        const sorted = ids.sort();
        owners.set(response, sorted.find(id => lookups.some(query => query.get(id, response)?.owner === id)) ?? sorted[0]);
      }
    } finally { for (const db of handles) db.close(); }
    const conflicts = new Map();
    for (const [response, owner] of owners) for (const id of candidates.get(response)) {
      if (!conflicts.has(id)) conflicts.set(id, []);
      conflicts.get(id).push([response, owner]);
    }
    for (const [id, item] of sessions) {
      const info = item.row.rollout_path && await stat(item.row.rollout_path).catch(() => undefined);
      const { updated_at_ms, ...facts } = item.row;
      item.receiptsStamp = digest([facts, item.watermarks, item.captured, conflicts.get(id)]);
      item.stamp = digest([item.receiptsStamp, info && [info.ino, info.size, info.mtimeMs]]);
    }
    savedCatalog = { signature, sessions, expires: Date.now() + 60000 };
    return sessions;
  }

  async function load(id, item, previous, audit) {
    if (!item.captured && !item.watermarks.length) return { events: [], summaries: [], coverage: "partial" };
    const session = sessionFacts({ ...item.row, id: prefix + id });
    const states = [];
    let snapshot;
    try {
      const file = await paths.rollout(item.row.rollout_path);
      if (file) {
        const reader = await roundRollout(findBase, file, id, Boolean(item.row.archived));
        if (!reader.incomplete) snapshot = await reader.inspect();
      }
    } catch { /* An inaccessible rollout leaves its captured receipts partial. */ }
    // Live JSONL grows during every turn. Until a capture cursor advances, its old receipts
    // cannot change or become current merely because the rollout grew.
    const nativeStamp = snapshot && digest([snapshot.identity, snapshot.info.size, snapshot.info.mtimeMs]);
    if (!audit && previous?.receiptsStamp === item.receiptsStamp && !previous.complete &&
      !previous.captureStamps?.includes(nativeStamp)) return { unchanged: true };
    const events = new Map();
    const publicKeys = [];
    const captureStamps = [];
    // Read recap first. The current native telemetry ledger supersedes matching records.
    for (const file of [...files].reverse()) {
      const db = readLedger(file);
      if (!db) continue;
      try {
        const keys = new Set();
        publicKeys.push(keys);
        const cursor = db.prepare("SELECT * FROM codex_cursors WHERE session_id=?").get(id);
        const state = cursor && JSON.parse(cursor.state_json);
        if (state?.version === parserVersion && state.revision === telemetryRevision && state.source) {
          captureStamps.push(digest([cursor.file_identity,cursor.sampled_size,state.source.mtimeMs]));
        }
        const verified = Boolean(state?.version === parserVersion && state.revision === telemetryRevision &&
          snapshot && cursor.file_identity === snapshot.identity && cursor.sampled_size === snapshot.info.size &&
          state.source?.mtimeMs === snapshot.info.mtimeMs);
        if (state) states.push({ state, verified });
        const hasReceipts = table(db, "codex_source_receipts");
        const sql = "SELECT s.response_id,s.turn_id,s.payload," + (hasReceipts ?
          "EXISTS (SELECT 1 FROM codex_source_receipts r WHERE r.session_id=s.session_id AND r.response_id=s.response_id)" :
          "NULL") + " AS active FROM codex_steps s WHERE s.session_id=? ORDER BY s.seq";
        for (const row of db.prepare(sql).iterate(id)) {
          const step = JSON.parse(row.payload);
          if (step.providerThreadId && step.providerThreadId !== id) continue;
          if (owners.has(row.response_id) && owners.get(row.response_id) !== id) continue;
          const atMs = Date.parse(step.createdAt);
          if (!Number.isSafeInteger(atMs) || atMs <= 0) continue;
          const provisional = step.usageBasis === "token_count";
          const key = codexUsageKey(prefix + id, row.response_id);
          if (!provisional) keys.add(key);
          const retired = state?.retiredTurns?.includes(row.turn_id);
          events.set(key, { key, ...session, atMs, model: step.modelId || item.row.model, effort: step.thinkingEffort || item.row.reasoning_effort,
            inputTokens: count(step.promptTokens), cachedInputTokens: count(step.cachedInputTokens),
            outputTokens: count(step.outputTokens), thinkingTokens: count(step.thinkingTokens),
            durationMs: count(step.requestMs), billableCall: !provisional,
            visibleInBranch: !retired && !(verified && row.active === 0 && !provisional) });
        }
      } finally { db.close(); }
    }
    const current = states.findLast(entry => entry.verified);
    const summaries = [];
    if (current) {
      const state = current.state;
      const usage = state.contextWithdrawn ? undefined : latestUsage(state);
      summaries.push({ sessionId: session.sessionId, fields: {
        occupied_tokens: count(state.compactedBaseline ? state.postCompactOccupied : usage?.promptTokens) ?? null,
        window_tokens: count(state.window) ?? null,
        ...(Array.isArray(state.activeCompactions) ? { compaction_count: state.activeCompactions.length } : {}),
        last_compacted_at: state.lastCompactedAt ?? null, model_label: state.model ?? null,
        thinking_effort: state.effort ?? null, latest_status: state.lastTurn?.status ?? null,
      } });
    }
    const rows = [...events.values()];
    const actual = rows.filter(event => event.billableCall);
    const exact = Boolean(current) && ![...owners.values()].includes(id) &&
      publicKeys.every(keys => keys.size === actual.length) &&
      actual.every(event => event.inputTokens !== undefined || event.outputTokens !== undefined);
    const retired = current?.state.retiredTurns;
    return { events: rows, summaries, coverage: current ? "complete" : "partial", flags: { exact, captureStamps, receiptsStamp: item.receiptsStamp },
      rollbackMarker: retired?.length ? digest(retired) : undefined };
  }
  const source = sessionPages("codex", basis, catalog, load, state => {
    const complete = Object.keys(state.scopes).length > 0 &&
      Object.values(state.scopes).every(scope => scope.complete && scope.exact);
    return { ready: { heatmap: complete, recap: complete, context: false } };
  }, prefix);
  return { ...source, close() {
    source.close(); paths.close(); owners.clear(); ledgerCatalogs.clear(); threads = savedCatalog = undefined;
  } };
}

export function createIndexUsageSource(config) {
  if (!config.codexHome || !(config.indexSourceStateDir ?? config.stateDir)) return;
  const desktop = homeSource(config);
  if (!config.codexManagedHome) return desktop;
  const path = process.platform === "win32" ? config.codexManagedHome.toLowerCase() : config.codexManagedHome;
  const instance = "managed-" + sha(path).slice(0, 12);
  const managed = homeSource({ ...config, codexHome: config.codexManagedHome,
    indexSourceStateDir: join(config.indexSourceStateDir ?? config.stateDir, instance) }, instance + "-");
  return {
    platform: "codex",
    async scan(options = {}) {
      const active = existsSync(join(config.codexManagedHome, "state_5.sqlite"));
      const membership = active ? instance : "desktop";
      const reset = options.cursor?.membership !== membership || options.cursor?.timeZone !== options.timeZone;
      const state = reset ? { membership, timeZone: options.timeZone, next: 0, homes: [] } : structuredClone(options.cursor);
      const home = state.next === 1 ? managed : desktop;
      const part = await home.scan({ ...options, cursor: state.homes[state.next] });
      state.homes[state.next] = part.cursor;
      const done = part.done && (!active || state.next === 1);
      if (part.done) state.next = done ? 0 : 1;
      // Legacy heatmap deduplicates across homes; its recap worker reads only Desktop.
      return { ...part, cursor: state, done, reset, ready: active ? { heatmap: false, recap: false, context: false } : part.ready };
    },
    close() { desktop.close(); managed.close(); },
  };
}
