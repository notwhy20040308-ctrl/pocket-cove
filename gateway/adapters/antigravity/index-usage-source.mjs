import { readdir } from "node:fs/promises";
import { dirname, join } from "node:path";
import { localDate } from "../../shared/usage-calendar.mjs";
import { digest, ledgerStamp as databaseStamp, readLedger, readRowInventory, sessionPages } from "../index-usage-pages.mjs";
import { antigravityUsageKey } from "../usage-identities.mjs";
import { generationRevision, readAgySqlite } from "./sqlite-fallback.mjs";
import { antigravityTitles } from "./titles.mjs";
import { antigravityTrajectorySource, snapshotStamp } from "./trajectory-source.mjs";
import { monitorReceipts, parseAgyEffortFromDisplay, parseAgyModelName } from "./usage.mjs";

const basis = "as_reported";
const count = value => Number.isSafeInteger(value) && value >= 0 ? value : undefined;
const milliseconds = value => Number.isFinite(value) && value >= 0 ? Math.round(value) : undefined;
const measured = event => [event.inputTokens, event.cachedInputTokens, event.outputTokens].some(value => count(value) !== undefined);
const completed = new Set(["done", "error", "interrupted", "canceled"]);
const defined = record => Object.fromEntries(Object.entries(record).filter(([,value]) => value !== undefined));

function indexedStep(row, legacyStamps) {
  const step = JSON.parse(row.payload);
  let observation;
  if (completed.has(step.status)) {
    const parsedModel = parseAgyModelName({ responseModel: step.responseModel, modelDisplayName: step.modelLabel, modelKey: step.modelId });
    const event = defined({ inputTokens: count(step.freshInputTokens), cachedInputTokens: count(step.cachedInputTokens),
      outputTokens: count(step.outputTokens), thinkingTokens: count(step.thinkingTokens),
      model: parsedModel !== "unknown" ? parsedModel : (step.modelLabel || step.modelId),
      effort: step.thinkingEffort || parseAgyEffortFromDisplay(step.modelLabel) || undefined,
      ttftMs: milliseconds(step.ttftMs), durationMs: milliseconds(step.durationMs), costUsd: step.costUsd, costBasis: step.costBasis });
    if (measured(event)) observation = { index: step.stepIndex, atMs: Date.parse(step.createdAt), event,
      collision: row.receipt.includes("]:") ? "row:" + step.ordinal : undefined };
  }
  return { ordinal: row.ordinal, session_id: row.session_id, observation, hash: digest(observation ?? null),
    ...(legacyStamps ? { legacyHash: digest(row.payload) } : {}) };
}

export function createIndexUsageSource(config) {
  const stateDir = config.indexSourceStateDir ?? config.stateDir;
  if (!config.antigravityBrain && !config.antigravityUsageSnapshot && !config.antigravityTelemetryCache) return;
  const trajectories = antigravityTrajectorySource(config);
  const ledgerFile = stateDir && join(stateDir, "antigravity-usage-receipts.sqlite");
  const nativeDir = config.antigravityBrain && join(dirname(config.antigravityBrain), "conversations");
  const summariesFile = config.antigravitySummaries ?? (config.antigravityBrain && join(dirname(config.antigravityBrain), "conversation_summaries.db"));
  const titles = summariesFile ? antigravityTitles(summariesFile) : undefined;
  let monitors, oldMonitor, monitorAvailable, nativeAvailable, ledgerStamp;
  let ledgerInventory;
  const nativeCaches = new Map();
  async function catalog(state) {
    const migrateStepStamps = !state.agStepStampRevision && !state.publicInput && Object.keys(state.scopes).length > 0;
    const snapshot = await trajectories.read(trajectories.defaultFile, 64 * 1024 * 1024);
    monitorAvailable = Boolean(snapshot);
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
    nativeAvailable = false;
    if (nativeDir) {
      let files;
      try { files = await readdir(nativeDir); nativeAvailable = true; } catch (error) { if (error.code !== "ENOENT") throw error; }
      for (const file of files ?? []) {
        if (!/^[\w-]+\.db$/i.test(file)) continue;
        const id = file.slice(0, -3);
        const [main, wal] = await trajectories.nativeStats(id);
        get(id).native = [snapshotStamp(main), snapshotStamp(wal), ...generationRevision(main, wal)];
        get(id).fileIdentity = main && [main.dev,main.ino,main.birthtimeMs].join(":");
      }
    }
    ledgerStamp = ledgerFile && await databaseStamp(ledgerFile);
    if (!ledgerInventory || ledgerInventory.stamp !== ledgerStamp || ledgerInventory.remaining > 0 ||
        (migrateStepStamps && !ledgerInventory.hasLegacyStamps)) {
      const db = ledgerFile && readLedger(ledgerFile);
      let receiptRows, steps;
      const groups = new Map();
      const identity = ledgerStamp?.split(":").slice(0,2).join(":");
      const prior = ledgerInventory && ledgerInventory.identity === identity &&
        (!migrateStepStamps || ledgerInventory.hasLegacyStamps) ? ledgerInventory : undefined;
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
            row => indexedStep(row, migrateStepStamps),512);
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
      ledgerInventory = { stamp: ledgerStamp, groups, identity, receipts, receiptRows, steps, remaining,
        available: Boolean(db), hasLegacyStamps: migrateStepStamps };
    }
    for (const [id, counts] of ledgerInventory.groups) Object.assign(get(id),counts);
    if (!ledgerInventory.available && !snapshot && !nativeAvailable && !inventory.size) throw Error("Antigravity usage sources unavailable");
    for (const [id, item] of inventory) {
      const nativeTitle = !item.monitor?.title ? titles?.read(id) : undefined;
      if (nativeTitle) item.nativeTitle = nativeTitle;
      const stampParts = [item.native, item.monitor?.stamp, item.captured?.map(row => row.capturedDigest),
        ...(nativeTitle ? [nativeTitle] : [])];
      item.stamp = digest([...stampParts, item.steps?.map(row => row.hash)]);
      if (migrateStepStamps && item.steps?.length && Object.hasOwn(state.scopes, id)) {
        const scope = state.scopes[id];
        // A matching pre-upgrade stamp already covers the same observation and native files.
        if (scope.stamp === digest([...stampParts, item.steps.map(row => row.legacyHash)])) scope.stamp = item.stamp;
      }
    }
    state.agStepStampRevision = 1;
    for (const id of nativeCaches.keys()) if (!inventory.get(id)?.native) nativeCaches.delete(id);
    return inventory;
  }
  async function load(id, item, previous) {
    const sessionId = "antigravity:" + id;
    const title = item.monitor?.title ?? item.nativeTitle ?? "Antigravity " + id.slice(0, 8);
    const events = new Map();
    const add = (index, atMs, event, collision) => {
      if (count(index) === undefined || !Number.isSafeInteger(atMs) || atMs <= 0 || atMs > 8.64e15) return;
      const key = antigravityUsageKey(id, index, atMs, collision);
      events.set(key, { sessionTitle: title, projectHint: "", synthetic: false, key, sessionId, atMs,
        ...events.get(key), ...defined(event) });
    };
    const monitorKeys = new Set();
    for (const [key] of item.monitor?.rows ?? []) {
      const [, index, atMs] = JSON.parse(key);
      if (count(index) !== undefined && Number.isSafeInteger(atMs) && atMs > 0 && atMs <= 8.64e15) {
        monitorKeys.add(antigravityUsageKey(id, index, atMs));
      }
    }
    const priorOverridden = previous?.capturedOverridden ?? {};
    const capturedByKey = new Map();
    const capturedOverridden = {};
    for (const { index, atMs, event, capturedDigest } of item.captured ?? []) {
      if (count(index) === undefined || !Number.isSafeInteger(atMs) || atMs <= 0 || atMs > 8.64e15) continue;
      const key = antigravityUsageKey(id, index, atMs);
      capturedByKey.set(key, { event, capturedDigest });
      if (priorOverridden[key] === capturedDigest && !monitorKeys.has(key)) {
        capturedOverridden[key] = capturedDigest;
        continue;
      }
      add(index, atMs, event);
    }
    for (const row of item.steps ?? []) {
      if (row.observation) {
        const {index, atMs, event, collision} = row.observation;
        add(index, atMs, event, collision);
      }
    }
    for (const [key, event] of item.monitor?.rows ?? []) {
      const [, index, atMs] = JSON.parse(key);
      add(index, atMs, event);
      if (count(index) === undefined || !Number.isSafeInteger(atMs) || atMs <= 0 || atMs > 8.64e15) continue;
      const contribKey = antigravityUsageKey(id, index, atMs);
      const captured = capturedByKey.get(contribKey);
      if (captured) {
        const base = { sessionTitle: title, projectHint: "", synthetic: false, key: contribKey, sessionId, atMs, ...defined(captured.event) };
        if (digest(events.get(contribKey)) !== digest(base)) capturedOverridden[contribKey] = captured.capturedDigest;
      }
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
        const nativeModel = parseAgyModelName(step);
        const nativeEffort = parseAgyEffortFromDisplay(step.modelDisplayName);
        add(step.stepIndex, step.createdAtMs, { inputTokens: count(step.inputTokens), cachedInputTokens: count(step.cacheReadTokens),
          outputTokens: count(step.outputTokens), thinkingTokens: count(step.thinkingTokens),
          model: (nativeModel !== "unknown" ? nativeModel : undefined) || events.get(key)?.model || step.modelDisplayName || step.modelKey,
          effort: nativeEffort ?? events.get(key)?.effort,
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
      flags: { monitorCount, nativeStepHigh, nativeGenerationHigh, retainOnEviction: monitorCount > 0,
        ...(Object.keys(capturedOverridden).length ? { capturedOverridden } : {}) } };
  }
  async function finish(state) {
    if (!monitorAvailable && !ledgerInventory?.available && !nativeAvailable) return {};
    delete state.publicRevision;
    delete state.publicInput;
    const to = localDate(Date.now(), state.timeZone);
    return {
      ready: { heatmap: true, recap: true, context: false, to, nativePoints: false, nativeBuckets: false },
    };
  }
  const source = sessionPages("antigravity", basis, catalog, load, finish);
  return { ...source, close() {
    source.close(); titles?.close(); nativeCaches.clear(); monitors = oldMonitor = ledgerInventory = undefined;
  } };
}
