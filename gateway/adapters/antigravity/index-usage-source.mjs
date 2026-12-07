import { readdir } from "node:fs/promises";
import { dirname, join } from "node:path";
import { dateShift, localDate, localHour } from "../../shared/usage-calendar.mjs";
import { digest, ledgerStamp as databaseStamp, readLedger, readRowInventory, sessionPages } from "../index-usage-pages.mjs";
import { antigravityUsageKey } from "../usage-identities.mjs";
import { readAgySqlite } from "./sqlite-fallback.mjs";
import { antigravityTrajectorySource, snapshotStamp } from "./trajectory-source.mjs";
import { monitorReceipts } from "./usage.mjs";

const basis = "as_reported";
const count = value => Number.isSafeInteger(value) && value >= 0 ? value : undefined;
const milliseconds = value => Number.isFinite(value) && value >= 0 ? Math.round(value) : undefined;
const measured = event => [event.inputTokens, event.cachedInputTokens, event.outputTokens].some(value => count(value) !== undefined);
const completed = new Set(["done", "error", "interrupted", "canceled"]);
const defined = record => Object.fromEntries(Object.entries(record).filter(([,value]) => value !== undefined));

export function createIndexUsageSource(config) {
  const stateDir = config.indexSourceStateDir ?? config.stateDir;
  if (!config.antigravityBrain && !config.antigravityUsageSnapshot && !config.antigravityTelemetryCache) return;
  const trajectories = antigravityTrajectorySource(config);
  const ledgerFile = stateDir && join(stateDir, "antigravity-usage-receipts.sqlite");
  const nativeDir = config.antigravityBrain && join(dirname(config.antigravityBrain), "conversations");
  let monitors, oldMonitor, monitorAvailable, monitorStamp, ledgerStamp;
  let heatmap, ledgerInventory;
  const nativeCaches = new Map();
  async function catalog() {
    const snapshot = await trajectories.read(trajectories.defaultFile, 64 * 1024 * 1024);
    monitorAvailable = Boolean(snapshot);
    monitorStamp = snapshotStamp(snapshot?.info);
    if (snapshot !== oldMonitor || !monitors) {
      monitors = new Map();
      for (const [id, entry] of Object.entries(snapshot?.entries ?? {})) {
        const rows = [...monitorReceipts({ [id]: entry })];
        monitors.set(id, { rows, stamp: digest(rows), title: rows[0]?.[1].sessionTitle });
      }
      oldMonitor = snapshot;
    }
    const inventory = new Map();
    const get = id => {
      if (!inventory.has(id)) inventory.set(id, {});
      return inventory.get(id);
    };
    for (const [id, entry] of monitors) get(id).monitor = entry;
    if (nativeDir) {
      let files;
      try { files = await readdir(nativeDir); } catch (error) { if (error.code !== "ENOENT") throw error; }
      for (const file of files ?? []) {
        if (!/^[\w-]+\.db$/i.test(file)) continue;
        const id = file.slice(0, -3);
        const [main, wal] = await trajectories.nativeStats(id);
        get(id).native = [snapshotStamp(main), snapshotStamp(wal)];
        get(id).fileIdentity = main && [main.dev,main.ino,main.birthtimeMs].join(":");
      }
    }
    ledgerStamp = ledgerFile && await databaseStamp(ledgerFile);
    if (!ledgerInventory || ledgerInventory.stamp !== ledgerStamp || ledgerInventory.remaining > 0) {
      const db = ledgerFile && readLedger(ledgerFile);
      let receiptRows, steps;
      const groups = new Map();
      const identity = ledgerStamp?.split(":").slice(0,2).join(":");
      const prior = ledgerInventory?.identity === identity ? ledgerInventory : undefined;
      if (db) {
        try {
          // The legacy database has no change sequence for UPDATE/DELETE. After a change,
          // revisit 512 old rows per sweep along with newly appended rowids.
          receiptRows = readRowInventory(db,"receipts","id,payload",row => row.id,prior?.receiptRows,row => {
            const [id,index,atMs] = JSON.parse(row.id);
            return { ordinal:row.ordinal, id, key:row.id, event:JSON.parse(row.payload), capturedDigest:digest(row.payload), index, atMs };
          },512);
          for (const captured of receiptRows.rows.values()) {
            const value = groups.get(captured.id) ?? {};
            (value.captured ??= []).push(captured);
            groups.set(captured.id,value);
          }
          steps = readRowInventory(db,"session_steps","session_id,receipt,payload",
            row => JSON.stringify([row.session_id,row.receipt]),prior?.steps,
            row => ({ ordinal: row.ordinal, session_id: row.session_id, receipt: row.receipt,
              step: JSON.parse(row.payload), hash: digest(row.payload) }),512);
          for (const row of steps.rows.values()) {
            const value = groups.get(row.session_id) ?? {};
            (value.steps ??= []).push(row);
            groups.set(row.session_id,value);
          }
        } finally { db.close(); }
      }
      const receipts = receiptRows?.rows ?? new Map();
      // Allow one short page at the wrap point when a new change arrives mid-audit.
      const revisit = prior && prior.stamp !== ledgerStamp ? 512 + Math.max(prior.receipts.size,prior.steps?.rows.size ?? 0) : prior?.remaining ?? 0;
      const remaining = Math.max(0,revisit - 512);
      const publicStamp = digest([...receipts.values()].map(row => [row.key,row.capturedDigest]));
      ledgerInventory = { stamp: ledgerStamp, groups, identity, receipts, receiptRows, steps, publicStamp, remaining, available: Boolean(db) };
    }
    for (const [id, counts] of ledgerInventory.groups) Object.assign(get(id),counts);
    if (!ledgerInventory.available && !snapshot && !inventory.size) throw Error("Antigravity usage sources unavailable");
    for (const item of inventory.values()) {
      item.stamp = digest([item.native, item.monitor?.stamp, item.captured?.map(row => row.capturedDigest), item.steps?.map(row => row.hash)]);
    }
    for (const id of nativeCaches.keys()) if (!inventory.get(id)?.native) nativeCaches.delete(id);
    return inventory;
  }
  async function load(id, item, previous) {
    const sessionId = "antigravity:" + id;
    const title = item.monitor?.title ?? "Antigravity " + id.slice(0, 8);
    const events = new Map();
    const add = (index, atMs, event, collision) => {
      if (count(index) === undefined || !Number.isSafeInteger(atMs) || atMs <= 0 || atMs > 8.64e15) return;
      const key = antigravityUsageKey(id, index, atMs, collision);
      events.set(key, { sessionTitle: title, projectHint: "", synthetic: false, key, sessionId, atMs,
        ...events.get(key), ...defined(event) });
    };
    for (const { index, atMs, event } of item.captured ?? []) add(index, atMs, event);
    for (const row of item.steps ?? []) {
      const step = row.step;
      if (!completed.has(step.status)) continue;
      const event = { inputTokens: count(step.freshInputTokens), cachedInputTokens: count(step.cachedInputTokens),
        outputTokens: count(step.outputTokens), thinkingTokens: count(step.thinkingTokens),
        model: step.responseModel || step.modelLabel || step.modelId, effort: step.thinkingEffort,
        ttftMs: milliseconds(step.ttftMs), durationMs: milliseconds(step.durationMs), costUsd: step.costUsd, costBasis: step.costBasis };
      if (!measured(event)) continue;
      const collision = row.receipt.includes("]:") ? "row:" + step.ordinal : undefined;
      add(step.stepIndex, Date.parse(step.createdAt), event, collision);
    }
    for (const [key, event] of item.monitor?.rows ?? []) {
      const [, index, atMs] = JSON.parse(key);
      add(index, atMs, event);
    }
    const summaries = [];
    let rollbackMarker, nativeStepHigh, nativeGenerationHigh;
    if (item.native) {
      const identity = item.fileIdentity;
      const cache = nativeCaches.get(id)?.identity === identity ? nativeCaches.get(id) : { identity };
      let snapshot;
      try { snapshot = await readAgySqlite(await trajectories.resolveNative(id), id, cache); }
      catch (error) { nativeCaches.delete(id); throw error; }
      if (!snapshot) throw Error("Antigravity trajectory identity mismatch");
      nativeCaches.set(id,cache);
      nativeStepHigh = cache.steps.high;
      nativeGenerationHigh = cache.gen_metadata.high;
      const seen = new Set();
      const active = new Set(snapshot.activeSteps.map(step => step.rowId));
      if (snapshot.replaced) rollbackMarker = digest(snapshot.steps.filter(step => !active.has(step.rowId)).map(step =>
        [step.stepIndex, step.rowId, step.createdAtMs]));
      for (const step of snapshot.steps) {
        if (!step.isComplete || !count(step.createdAtMs) || step.createdAtMs > 8.64e15 || count(step.stepIndex) === undefined) continue;
        const identity = JSON.stringify([step.stepIndex, step.createdAtMs]);
        const collision = seen.has(identity) ? "row:" + step.rowId : undefined;
        seen.add(identity);
        const key = antigravityUsageKey(id, step.stepIndex, step.createdAtMs, collision);
        add(step.stepIndex, step.createdAtMs, { inputTokens: count(step.inputTokens), cachedInputTokens: count(step.cacheReadTokens),
          outputTokens: count(step.outputTokens), thinkingTokens: count(step.thinkingTokens),
          model: step.responseModel || events.get(key)?.model || step.modelDisplayName || step.modelKey,
          visibleInBranch: active.has(step.rowId), ttftMs: milliseconds(step.nativeTtftSec * 1000),
          durationMs: milliseconds(step.totalDurationSec * 1000) }, collision);
      }
      const latest = snapshot.activeSteps.at(-1);
      const prompt = latest && [latest.inputTokens, latest.cacheReadTokens].every(value => count(value) !== undefined)
        ? latest.inputTokens + latest.cacheReadTokens : undefined;
      summaries.push({ sessionId, fields: { compaction_count: snapshot.compactionCount, last_compacted_at:
        snapshot.lastCompactedAt ? new Date(snapshot.lastCompactedAt).toISOString() : null,
        occupied_tokens: latest?.isCompactionStep || prompt === undefined ? null : prompt + (count(latest.outputTokens) ?? 0),
        window_tokens: count(snapshot.activeSteps.findLast(step => count(step.reportedContextLimitTokens) !== undefined)?.reportedContextLimitTokens) ?? null,
        latest_status: latest?.status ?? null } });
    }
    const monitorCount = item.monitor?.rows.length ?? 0;
    return { events: [...events.values()], summaries, rollbackMarker,
      retainBilled: previous?.monitorCount > monitorCount || previous?.nativeStepHigh > nativeStepHigh ||
        previous?.nativeGenerationHigh > nativeGenerationHigh,
      flags: { monitorCount, nativeStepHigh, nativeGenerationHigh, retainOnEviction: monitorCount > 0 } };
  }
  async function finish(state, inventory, previousPublicReceipts) {
    if (!trajectories.defaultFile || (!monitorAvailable && !ledgerInventory?.available)) return {};
    const to = localDate(Date.now(), state.timeZone);
    const from = dateShift(to, -89);
    const signature = [to, state.timeZone, monitorStamp, ledgerInventory.publicStamp].join("|");
    const reusable = heatmap && heatmap.revision === state.publicRevision && heatmap.timeZone === state.timeZone &&
      heatmap.value.from === from && heatmap.value.to === to;
    if (!reusable || heatmap.signature !== signature) {
      const previous = reusable ? heatmap.receipts : previousPublicReceipts ? await previousPublicReceipts(from,to) : [];
      const records = new Map();
      for (const record of previous) {
        if (record.capturedDigest && ledgerInventory.available && !ledgerInventory.receipts.has(record.key)) continue;
        records.set(record.key,record);
      }
      for (const { key,event,capturedDigest } of ledgerInventory.receipts.values()) {
        if (records.get(key)?.capturedDigest !== capturedDigest) records.set(key,{ key,event,capturedDigest });
      }
      for (const { rows } of monitors.values()) for (const [key, event] of rows) {
        const prior = records.get(key);
        if (!prior) records.set(key, { key,event });
        else {
          // The existing receipt table uses SQLite json_patch on conflict. A null field removes the old value.
          const merged = { ...prior.event, ...event };
          for (const [field, value] of Object.entries(event)) if (value === null) delete merged[field];
          records.set(key, { ...prior, event: merged });
        }
      }
      const days = new Map(), events = [], receipts = [];
      const ordered = [...records.values()].sort((a,b) => a.event.atMs - b.event.atMs || (a.key < b.key ? -1 : a.key > b.key ? 1 : 0));
      for (const record of ordered) {
        const event = record.event;
        const date = localDate(event.atMs, state.timeZone);
        if (date < from || date > to) continue;
        receipts.push(record);
        events.push({ ...event, date, hour: localHour(event.atMs, state.timeZone), projectHint: "", synthetic: false });
        const day = days.get(date) ?? { date, measuredRequests: 0 };
        day.measuredRequests++;
        for (const field of ["inputTokens","cachedInputTokens","outputTokens"]) {
          if (count(event[field]) !== undefined) day[field] = (day[field] ?? 0) + event[field];
        }
        days.set(date, day);
      }
      const revision = digest([from, to, state.timeZone, digest(receipts)]);
      heatmap = { signature, revision, timeZone: state.timeZone, events, receipts, value: {
        from, to, inputBasis: basis, points: [...days.values()].sort((a,b) => a.date.localeCompare(b.date)) } };
    }
    const revision = heatmap.revision;
    const publish = state.publicRevision !== revision;
    state.publicRevision = revision;
    return { ...(publish ? { heatmapSnapshot: heatmap.value, recapSnapshot: { from, to, events: heatmap.events, receipts: heatmap.receipts } } : {}),
      ready: { heatmap: true, recap: true, context: false, from, to } };
  }
  const source = sessionPages("antigravity", basis, catalog, load, finish);
  return { ...source, close() {
    source.close(); nativeCaches.clear(); monitors = oldMonitor = heatmap = ledgerInventory = undefined;
  } };
}
