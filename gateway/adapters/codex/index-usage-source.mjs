import { join } from "node:path";
import { existsSync } from "node:fs";
import { dateShift, localDate } from "../../shared/usage-calendar.mjs";
import { appendedRolloutDays, createReceiptRecovery, locateRollout, receiptRevision, rolloutPrefix,
  verifyRolloutSources } from "./index-rollout-receipts.mjs";
import { sha } from "../../shared/common.mjs";
import { digest, ledgerStamp, readLedger, readRowInventory, sessionPages } from "../index-usage-pages.mjs";
import { codexUsageKey } from "../usage-identities.mjs";
import { codexDatabaseSource } from "./database-source.mjs";
import { codexHistoryBases } from "./history-base.mjs";
import { latestUsage, parserVersion, telemetryRevision } from "./telemetry-records.mjs";
import { roundRollout } from "./turn-usage-store.mjs";
import { sessionFacts } from "./usage.mjs";
import { receiptKey, responseId, recoveredReceipts } from "./receipt-owners.mjs";

const basis = "includes_cache_read";
const count = value => Number.isSafeInteger(value) && value >= 0 ? value : undefined;
const table = (db, name) => db.prepare("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?").get(name);

const unknownFrom = "0001-01-01", unknownTo = "9999-12-31";
const backfillBytes = 16 * 1024 * 1024;
const inRange = ([lo, hi], from, to) => hi >= from && lo <= to;
const recoveryKey = rollout => rollout && digest([receiptRevision, rollout.file, rollout.stamp]);

function mergedRanges(ranges) {
  const result = [];
  for (const [from,to] of ranges.sort(([a],[b]) => a.localeCompare(b))) {
    const last = result.at(-1);
    if (last && (from <= last[1] || last[1] < unknownTo && from === dateShift(last[1],1))) {
      if (to > last[1]) last[1] = to;
    } else result.push([from,to]);
  }
  return result;
}

function bounds(row,zone) {
  const date = (ms, seconds) => {
    const at = ms ?? seconds * 1000;
    return Number.isSafeInteger(at) && at > 0 && at < 253402214400000 ? localDate(at,zone) : null;
  };
  const lo = date(row.created_at_ms, row.created_at), hi = date(row.updated_at_ms, row.updated_at);
  return lo && hi && lo > hi ? [unknownFrom,unknownTo] : [lo ?? unknownFrom,hi ?? unknownTo];
}

function homeSource(config, prefix = "") {
  const stateDir = config.indexSourceStateDir ?? config.stateDir;
  const files = [stateDir, join(stateDir, "recap-index")].map(dir => join(dir, "session-telemetry-v" + parserVersion + ".sqlite"));
  const paths = codexDatabaseSource(config);
  const receiptRecovery = createReceiptRecovery(config.codexHome, paths);
  const findBase = codexHistoryBases(config.codexHome);
  // Provider IDs can appear in both a parent and a fork. Prefer the owning thread.
  let owners = new Map(), ledgerOwners = new Map(), candidates = new Map();
  let savedCatalog;
  let threads;
  const ledgerCatalogs = new Map();
  const recovered = recoveredReceipts();

  function restore(id, scope, previousKeys) {
    if (!scope?.recovery && !scope?.rawStamp) return recovered.remove(id);
    if (recovered.sessions.has(id)) return;
    const keys = new Map(scope.rawKeys);
    if (scope.rawTail) for (const [key, explicit] of scope.rawTail) keys.set(key, explicit);
    else if (scope.rawKeyFormat && previousKeys) {
      let after = "";
      for (;;) {
        const page = previousKeys("codex:" + prefix + id, after);
        if (!page.length) break;
        for (const key of page) {
          const [platform, session, response] = JSON.parse(key);
          if (platform === "codex" && session === prefix + id && !response.startsWith("token-count:") &&
              !keys.has(response)) keys.set(response,true);
        }
        after = page.at(-1);
      }
    }
    recovered.replace(id,keys);
  }

  function threadRows(file, stamp) {
    if (threads?.stamp === stamp) return threads.rows;
    const db = readLedger(file);
    if (!db) throw Error("Codex thread catalog unavailable");
    try {
      const columns = new Set(db.prepare("PRAGMA table_info(threads)").all().map(row => row.name));
      const fields = ["id","rollout_path","name","title","cwd","model","reasoning_effort","archived",
        "created_at_ms","updated_at_ms","created_at","updated_at"].filter(key => columns.has(key));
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
    if (!db) {
      ledgerCatalogs.delete(file);
      return;
    }
    try {
      const identity = stamp.split(":").slice(0,2).join(":");
      const prior = previous?.identity === identity ? previous : undefined;
      const watermarks = readRowInventory(db,"codex_cursors","session_id,file_identity,byte_offset,sampled_size",
        row => row.session_id, prior?.watermarks);
      const receipts = readRowInventory(db,"codex_steps","session_id,response_id",row => JSON.stringify([row.session_id,row.response_id]),
        prior?.receipts, row => ({
          ordinal:row.ordinal, session_id:threads.rows.get(row.session_id)?.id ?? row.session_id,
          key:receiptKey(row.response_id),
        }));
      const result = { stamp, identity, watermarks, receipts, expires: Date.now() + 60000 };
      ledgerCatalogs.set(file,result);
      return result;
    } finally { db.close(); }
  }

  async function nativeCatalog() {
    const catalogFile = join(config.codexHome, "state_5.sqlite");
    const [threadStamp, ...stamps] = await Promise.all([catalogFile, ...files].map(ledgerStamp));
    const signature = [threadStamp,...stamps].join(";");
    // Some rollout appends precede their thread DB update. Recheck file stats periodically.
    if (savedCatalog?.signature === signature && Date.now() < savedCatalog.expires) return savedCatalog.sessions;
    const sessions = new Map();
    for (const row of threadRows(catalogFile,threadStamp).values()) sessions.set(row.id, { row, watermarks: [] });
    candidates = new Map();
    for (const [i,file] of files.entries()) {
      const ledger = ledgerCatalog(file,stamps[i]);
      if (!ledger) continue;
      for (const row of ledger.watermarks.rows.values()) {
        sessions.get(row.session_id)?.watermarks.push([file, row.file_identity, row.byte_offset, row.sampled_size]);
      }
      // The native primary-key index covers this query, without fetching the usage payloads.
      for (const { session_id: id, key } of ledger.receipts.rows.values()) {
        if (!sessions.has(id)) continue;
        sessions.get(id).captured = (sessions.get(id).captured ?? 0) + 1;
        const prior = candidates.get(key);
        if (!prior) candidates.set(key, id);
        else if (prior !== id) {
          const ids = Array.isArray(prior) ? prior : [prior];
          if (!ids.includes(id)) ids.push(id);
          candidates.set(key, ids);
        }
      }
    }
    owners = new Map();
    const handles = files.map(readLedger).filter(Boolean);
    try {
      const lookups = handles.map(db => db.prepare("SELECT json_extract(payload,'$.providerThreadId') owner FROM codex_steps WHERE session_id=? AND response_id=?"));
      for (const [key, ids] of candidates) {
        if (!Array.isArray(ids)) continue;
        const response = responseId(key);
        const sorted = ids.sort();
        owners.set(response, sorted.find(id => lookups.some(query => query.get(id, response)?.owner === id)) ?? sorted[0]);
      }
    } finally { for (const db of handles) db.close(); }
    const conflicts = new Map();
    for (const [response, owner] of owners) for (const id of candidates.get(receiptKey(response))) {
      if (!conflicts.has(id)) conflicts.set(id, []);
      conflicts.get(id).push([response, owner]);
    }
    for (const [id, item] of sessions) {
      item.rollout = await locateRollout(item.row.rollout_path);
      item.recoveryKey = recoveryKey(item.rollout);
      const { updated_at_ms, ...facts } = item.row;
      item.receiptsStamp = digest([facts, item.watermarks, item.captured, conflicts.get(id)]);
      item.nativeStamp = digest([item.receiptsStamp, item.rollout?.stamp]);
    }
    ledgerOwners = owners;
    savedCatalog = { signature, sessions, expires: Date.now() + 60000 };
    return sessions;
  }

  async function catalog(state, previousKeys) {
    const sessions = await nativeCatalog();
    const today = localDate(Date.now(),state.timeZone), from = dateShift(today,-89);
    const queue = [];
    for (const [id,item] of sessions) {
      const scope = state.scopes[id];
      item.raw = undefined;
      item.refresh = false;
      item.zone = state.timeZone;
      item.range = bounds(item.row,state.timeZone);
      if (scope?.firstDay && scope.firstDay < item.range[0]) item.range[0] = scope.firstDay;
      if (scope?.lastDay && scope.lastDay > item.range[1]) item.range[1] = scope.lastDay;
      if (scope?.recovery && !scope.exact && !scope.rawKeyFormat && item.rollout) scope.needsRepair = true;
      const changed = scope?.recovery && (scope.recovery.key !== item.recoveryKey || scope.nativeStamp !== item.nativeStamp);
      item.pending = Boolean(item.rollout && scope &&
        (scope.needsRepair || scope.rawStamp && !scope.recovery || changed && scope.failedRecoveryStamp !== item.nativeStamp));
      if (item.pending) queue.push(item);
    }
    queue.sort((a,b) => Number(inRange(b.range,from,today)) - Number(inRange(a.range,from,today)) ||
      b.range[1].localeCompare(a.range[1]) || a.range[0].localeCompare(b.range[0]));
    let bytes = 0;
    for (const item of queue.slice(0,16)) {
      if (bytes && bytes + item.rollout.size > backfillBytes) break;
      try { item.raw = await receiptRecovery.recover(item.row,item.rollout); }
      catch { item.raw = { steps: new Map(), verified: false }; }
      item.refresh = true;
      const inherited = item.raw.identities?.length > 1;
      bytes += inherited ? backfillBytes : item.rollout.size;
      if (bytes >= backfillBytes) break;
    }
    // Provider response IDs shared by a fork count once in this home. Include recovered
    // receipts in the same election as the two telemetry ledgers.
    owners = new Map(ledgerOwners);
    for (const id of recovered.sessions.keys()) if (!sessions.has(id)) recovered.remove(id);
    for (const [id,item] of sessions) {
      if (!item.raw) {
        restore(id,state.scopes[id],previousKeys);
        continue;
      }
      const keys = new Map();
      for (const [key,step] of item.raw.steps) keys.set(key,step.providerThreadId === id);
      item.rawKeys = keys;
      recovered.replace(id,keys);
    }
    const duplicates = recovered.conflicts(candidates), conflicts = new Map();
    const handles = duplicates.size ? files.map(readLedger).filter(Boolean) : [];
    try {
      const lookups = handles.map(db => db.prepare("SELECT json_extract(payload,'$.providerThreadId') owner FROM codex_steps WHERE session_id=? AND response_id=?"));
      for (const [key,ids] of duplicates) {
        const native = candidates.get(receiptKey(key));
        for (const id of Array.isArray(native) ? native : native ? [native] : [])
          if (!ids.get(id)) ids.set(id,lookups.some(query=>query.get(id,key)?.owner === id));
        if (ids.size < 2) continue;
        const owner = [...ids].sort(([a,explicitA],[b,explicitB]) => Number(explicitB)-Number(explicitA) || a.localeCompare(b))[0][0];
        owners.set(key,owner);
        for (const id of ids.keys()) {
          if (!conflicts.has(id)) conflicts.set(id,[]);
          conflicts.get(id).push([key,owner]);
        }
      }
    } finally { for (const db of handles) db.close(); }
    for (const [id,item] of sessions) {
      item.stamp = digest([item.nativeStamp,conflicts.get(id)?.sort(([a],[b]) => a.localeCompare(b))]);
      const scope = state.scopes[id];
      if (scope?.recovery && !scope.rawKeyFormat) {
        scope.rawKeys = scope.rawKeys?.filter(([key, explicit]) => !explicit || owners.has(key));
        scope.rawKeyFormat = 1;
      }
    }
    return sessions;
  }

  async function load(id, item, previous, audit) {
    if (!item.captured && !item.watermarks.length && !item.raw && !previous?.count && !previous?.recovery) {
      return { events: [], summaries: [], coverage: "partial",
        flags: { needsRepair:Boolean(item.rollout), nativeStamp:item.nativeStamp } };
    }
    if (previous?.recovery && !item.rollout) return { defer: { exact:false, needsRepair:false, gap:undefined } };
    if (!item.raw && !item.pending && previous?.failedRecoveryStamp === item.nativeStamp && previous.stamp === item.stamp)
      return { unchanged:true };
    if (previous?.recovery && !item.raw && previous.nativeStamp === item.nativeStamp &&
        previous.stamp === item.stamp && !item.pending) {
      if (!audit || await verifyRolloutSources(previous.recovery.identities ?? [])) return { unchanged: true };
      return { defer: { exact:false, needsRepair:true } };
    }
    const session = sessionFacts({ ...item.row, id: prefix + id });
    const states = [];
    let snapshot, ancestors;
    if (item.watermarks.length && item.rollout && !item.rollout.file.toLowerCase().endsWith(".zst")) {
      try {
        const file = await paths.rollout(item.rollout.file);
        const reader = await roundRollout(findBase, file, id, Boolean(item.row.archived));
        if (!reader.incomplete) {
          snapshot = await reader.inspect();
          ancestors = reader.ancestors;
        }
      } catch { /* An inaccessible rollout leaves its captured receipts partial. */ }
    }
    const events = new Map();
    // Read recap first. The current native telemetry ledger supersedes matching records.
    for (const file of [...files].reverse()) {
      const db = readLedger(file);
      if (!db) continue;
      try {

        const cursor = db.prepare("SELECT * FROM codex_cursors WHERE session_id=?").get(id);
        const state = cursor && JSON.parse(cursor.state_json);
        const verified = Boolean(state?.version === parserVersion && state.revision === telemetryRevision &&
          snapshot && cursor.file_identity === snapshot.identity && cursor.sampled_size === snapshot.info.size &&
          cursor.byte_offset === snapshot.info.size &&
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
    const raw = item.raw;
    const observed = Boolean(current || raw?.verified);
    const unstable = !observed && raw && item.rollout &&
      (await locateRollout(item.row.rollout_path))?.stamp !== item.rollout.stamp;
    if (unstable && savedCatalog) savedCatalog.expires = 0;
    const gap = !observed && previous?.appendMarker && item.rollout ?
      await appendedRolloutDays(item.rollout,previous.appendMarker,item.zone).catch(()=>undefined) : undefined;
    if (gap && raw && !observed)
      return { defer: { exact:false, gap, needsRepair:Boolean(unstable), failedRecoveryStamp:item.nativeStamp } };
    if (!current && !item.raw && previous?.recovery && item.rollout)
      return { defer: { exact:false, needsRepair:true, gap } };
    if (!item.rawKeys) recovered.remove(id);
    if (raw) for (const [response,step] of raw.steps) {
      const key = codexUsageKey(prefix + id,response);
      if (owners.has(response) && owners.get(response) !== id || current && events.has(key)) continue;
      const atMs = Date.parse(step.createdAt);
      if (!Number.isSafeInteger(atMs) || atMs <= 0) continue;
      events.set(key,{ key,...session,atMs,model:step.modelId ?? item.row.model,effort:step.thinkingEffort ?? item.row.reasoning_effort,
        inputTokens:count(step.promptTokens),cachedInputTokens:count(step.cachedInputTokens),outputTokens:count(step.outputTokens),
        thinkingTokens:count(step.thinkingTokens),durationMs:events.get(key)?.durationMs,billableCall:true,
        visibleInBranch:!step.detached && !raw.retired?.includes(step.turn) });
    }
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
    const exact = observed && actual.every(event => event.inputTokens !== undefined || event.outputTokens !== undefined);
    const needsRepair = Boolean(item.rollout && !observed && (!raw || unstable));
    const retired = current?.state.retiredTurns ?? raw?.retired;
    const range = rows.reduce(([first,last],{atMs})=>[Math.min(first,atMs),Math.max(last,atMs)],[Infinity,-Infinity]);
    const rawKeys = item.rawKeys && [...item.rawKeys].filter(([key,explicit])=>!explicit || owners.has(key));
    let appendMarker = gap && previous.appendMarker;
    if (observed && item.rollout?.file.toLowerCase().endsWith(".jsonl")) {
      try {
        const prior = raw?.identities ?? (await Promise.all((ancestors ?? []).map(locateRollout)))
          .filter(Boolean).map(source=>[source.file,source.stamp]);
        appendMarker = await rolloutPrefix(item.rollout,prior);
      } catch { /* Keep the date range conservative if the rollout moves during anchoring. */ }
    }
    return { events: rows, summaries, coverage: observed ? "complete" : "partial",
      flags: { exact, needsRepair, gap, appendMarker, nativeStamp:item.nativeStamp, rawKeys: rawKeys?.length ? rawKeys : undefined,
        recovery: raw && {key:item.recoveryKey, identities:raw.identities}, rawKeyFormat:raw && 1,
        firstDay:Number.isFinite(range[0]) ? localDate(range[0],item.zone) : undefined,
        lastDay:Number.isFinite(range[1]) ? localDate(range[1],item.zone) : undefined },
      checkpoint: item.rawKeys && {rawTail:[...item.rawKeys]},
      rollbackMarker: retired?.length ? digest(retired) : undefined };
  }
  async function loadPage(id, item, previous, audit) {
    let result;
    try {
      result = await load(id,item,previous,audit);
      return result;
    } finally {
      // An incomplete scan must recover from its committed cursor next time.
      if (item.raw && (!result || result.defer)) recovered.remove(id);
    }
  }
  const source = sessionPages("codex", basis, catalog, loadPage, (state,inventory) => {
    const today = localDate(Date.now(),state.timeZone), from = dateShift(today,-89);
    const gaps = [], pending = [];
    let measured = false;
    for (const [id,item] of inventory) {
      // Preserve staged material for page retries, but never pin full
      // recovery results in the long-lived native catalog between sweeps.
      item.raw = item.rawKeys = undefined;
      const scope = state.scopes[id];
      if (scope) delete scope.rawTail;
      measured ||= scope?.count > 0;
      if (scope?.exact && !scope.needsRepair) continue;
      const range = [...item.range];
      if (scope?.firstDay && scope.firstDay < range[0]) range[0] = scope.firstDay;
      if (scope?.lastDay && scope.lastDay > range[1]) range[1] = scope.lastDay;
      gaps.push(scope?.gap ?? range);
      if (scope?.needsRepair) pending.push(scope.gap ?? range);
    }
    const missing = mergedRanges(gaps), repairing = mergedRanges(pending);
    const available = measured || !missing.length || missing.some(([a,b]) => a !== unknownFrom || b !== unknownTo);
    return { ready: { heatmap:available, recap:available, context:false, to:today,
      heatmapGaps:missing, recapGaps:missing, heatmapPending:repairing, recapPending:repairing },
      backfillPending:repairing.some(range => inRange(range,from,today)) };
  }, prefix);
  async function membership(cursor, previousKeys) {
    await nativeCatalog();
    for (const [id,scope] of Object.entries(cursor?.scopes ?? {}))
      restore(id,scope,previousKeys);
    return [candidates, recovered.members];
  }
  return { ...source, membership,
    // Only materialize a set for callers explicitly requesting it.
    async receiptKeys(cursor, previousKeys) {
      const keys = new Set();
      for (const index of await membership(cursor, previousKeys))
        for (const key of index.keys()) keys.add(responseId(key));
      return keys;
    },
    close() {
      source.close(); paths.close(); receiptRecovery.clear();
      owners.clear(); ledgerOwners.clear(); candidates.clear(); ledgerCatalogs.clear(); recovered.clear();
      threads = savedCatalog = undefined;
    },
  };
}

export function createIndexUsageSource(config) {
  if (!config.codexHome || !(config.indexSourceStateDir ?? config.stateDir)) return;
  const desktop = homeSource(config);
  if (!config.codexManagedHome) return desktop;
  const path = process.platform === "win32" ? config.codexManagedHome.toLowerCase() : config.codexManagedHome;
  const instance = "managed-" + sha(path).slice(0, 12);
  let managed;
  return {
    platform: "codex",
    async scan(options = {}) {
      const active = existsSync(join(config.codexManagedHome, "state_5.sqlite"));
      if (active) {
        managed ??= homeSource({ ...config, codexHome:config.codexManagedHome,
          indexSourceStateDir:join(config.indexSourceStateDir ?? config.stateDir,instance) },instance+"-");
      } else if (managed) {
        managed.close();
        managed = undefined;
      }
      const membership = active ? instance : "desktop";
      const reset = options.cursor?.membership !== membership || options.cursor?.timeZone !== options.timeZone;
      const state = reset ? { membership, timeZone: options.timeZone, next: 0, homes: [] } : structuredClone(options.cursor);
      const home = state.next === 1 ? managed : desktop;
      const part = await home.scan({ ...options, cursor: state.homes[state.next] });
      state.homes[state.next] = part.cursor;
      const done = part.done && (!active || state.next === 1);
      if (part.done) state.next = done ? 0 : 1;
      if (part.done) (state.readiness ??= [])[home === desktop ? 0 : 1] = part.ready;
      if (!done) return { ...part, cursor:state, done, reset, backfillPending:false };
      if (!active) return { ...part, cursor:state, done, reset };
      const homes = state.readiness;
      const [desktopKeys, managedKeys] = await Promise.all([desktop.membership(state.homes[0],options.previousKeys),
        managed.membership(state.homes[1],options.previousKeys)]);
      const overlapping = managedKeys.some(left => desktopKeys.some(right => {
        const [small,large] = left.size < right.size ? [left,right] : [right,left];
        for (const key of small.keys()) if (large.has(key)) return true;
        return false;
      }));
      const ready = { ...homes[0], recapExcludeSessionPrefix:"codex:" + instance + "-",
        heatmap:!overlapping && homes.some(home => home.heatmap),
        heatmapGaps:mergedRanges(homes.flatMap(home => home.heatmapGaps ?? [])),
        heatmapPending:mergedRanges(homes.flatMap(home => home.heatmapPending ?? [])) };
      const from = dateShift(ready.to,-89);
      return { ...part, cursor:state, done, reset, ready,
        backfillPending:ready.heatmapPending.some(range => inRange(range, from, ready.to)) };
    },
    close() { desktop.close(); managed?.close(); },
  };
}
