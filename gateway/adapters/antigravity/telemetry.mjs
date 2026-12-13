import { hash } from "node:crypto";
import { mkdir, readFile, rename, rm, writeFile } from "node:fs/promises";
import { gunzipSync, gzipSync } from "node:zlib";
import { join } from "node:path";
import { HttpError, sha } from "../../shared/common.mjs";
import { nativeId } from "../shared/desktop.mjs";
import { activityOwner } from "../../application/run-progress.mjs";
import { accumulator, addModelSample, addSample, aggregate, alignedBuckets, count, finite, label, measurement, revision, summarizeCallRanges, summarizeModels, time, tokens } from "../../application/telemetry-metrics.mjs";
import { antigravityTrajectorySource, snapshotStamp as stamp } from "./trajectory-source.mjs";
import { generationRevision, readAgySqlite } from "./sqlite-fallback.mjs";
import { antigravityTurnUsage } from "./turn-usage.mjs";
import { antigravityStepKey } from "./usage.mjs";

const basis = "excludes_cache_read";
const maxCache = 32 * 1024 * 1024;
const staticKeys = ["system_prompt", "rules", "skills", "tools_schema"];
const isPlaceholderModel = value => typeof value === "string" && /^MODEL_PLACEHOLDER_/i.test(value.trim());
const PERSISTED_NATIVE_VERSION = 2;
const MAX_PERSISTED_NATIVE_GZ_BYTES = 4 * 1024 * 1024;

function serializeSnapshot(value) {
  return JSON.stringify(value, (_key, item) => (typeof item === "bigint" ? { __agBigInt: item.toString() } : item));
}

function deserializeSnapshot(raw) {
  return JSON.parse(raw, (_key, item) => (
    item && typeof item === "object" && Object.keys(item).length === 1 && typeof item.__agBigInt === "string"
      ? BigInt(item.__agBigInt) : item
  ));
}

function packNativeSnapshot(snapshot) {
  const activeRowIds = Array.isArray(snapshot.activeSteps) ? snapshot.activeSteps.map(s => s.rowId) : null;
  const { activeSteps: _dup, ...rest } = snapshot;
  return { ...rest, activeRowIds };
}

function unpackNativeSnapshot(packed) {
  if (!packed || !Array.isArray(packed.steps)) return undefined;
  const { activeRowIds, ...rest } = packed;
  if (!Array.isArray(activeRowIds)) return packed;
  const byRowId = new Map(packed.steps.map(s => [s.rowId, s]));
  const activeSteps = activeRowIds.map(id => byRowId.get(id)).filter(Boolean);
  return { ...rest, activeSteps };
}

function needsModelCatalog(entry) {
  return Array.isArray(entry?.steps) && entry.steps.some(step => {
    const display = label(step?.modelDisplayName);
    const key = label(step?.modelKey);
    return Boolean(key && (!display || isPlaceholderModel(display)));
  });
}

function agStep(raw, { agentStatus, ...identity }, modelLabels) {
  const status = !raw.status && raw.isCompactionStep && count(raw.responseTokens) > 0 ? "done"
    : ["done", "error", "canceled", "interrupted", "running"].includes(raw.status) ? raw.status : (["canceled", "error", "interrupted"].includes(raw.speedReason) ? raw.speedReason
    : raw.isComplete === true ? "done" : raw.isComplete === false ? "running" : undefined);
  const purpose = raw.isCompactionStep ? "compaction" : "chat";
  const rawKey = label(raw.modelKey);
  const rawDisplay = label(raw.modelDisplayName);
  const resolvedDisplay = (rawDisplay && !isPlaceholderModel(rawDisplay) ? rawDisplay : undefined)
    ?? (rawKey && modelLabels?.get(rawKey))
    ?? (rawDisplay && modelLabels?.get(rawDisplay))
    ?? rawDisplay
    ?? rawKey;
  const effort = /\b(xhigh|high|medium|low|minimal)\b/i.exec(resolvedDisplay ?? "")?.[1].toLowerCase();
  const outputTokens = count(raw.outputTokens);
  const duration = finite(raw.totalDurationSec);
  const durationMs = duration === undefined ? undefined : duration * 1000;
  const first = finite(raw.nativeTtftSec);
  const timing = measurement({ outputTokens, durationMs, ttftMs: first === undefined ? undefined : first * 1000,
    status, purpose, durationNs: raw.durationNs });
  const cost = finite(raw.costUsd);
  const costBasis = ["provider", "catalog_estimate"].includes(raw.costBasis) ? raw.costBasis : undefined;
  return { ordinal: raw.rowId ?? raw.stepIndex, stepId: "ag-" + (identity.agentId === "main" ? "" : identity.agentId + "-") + (raw.receiptKey ?? raw.stepIndex),
    stepIndex: raw.stepIndex, createdAt: time(raw.createdAt ?? raw.createdAtMs), turnIndex: count(raw.turnIndex),
    ...identity, purpose, status,
    modelId: rawKey, modelLabel: label(resolvedDisplay),
    responseModel: label(raw.responseModel), thinkingEffort: effort,
    ...tokens(raw.inputTokens, raw.cacheReadTokens, basis), outputTokens, thinkingTokens: count(raw.thinkingTokens),
    ...timing, durationMs: durationMs === undefined ? undefined : Math.round(durationMs),
    hasToolCalls: typeof raw.hasToolCalls === "boolean" ? raw.hasToolCalls : undefined,
    costUsd: costBasis ? cost : undefined, costBasis };
}

function rawChannels(raw) {
  if (!raw) return undefined;
  const channels = {};
  for (const [key, fields] of Object.entries({
    system_prompt: ["systemPromptTokens"], rules: ["userRulesTokens"], skills: ["skillsTokens"],
    tools_schema: ["systemToolsTokens", "mcpToolsTokens"], assistant_messages: ["assistantTokens"],
    user_messages: ["userInputTokens"], tool_results: ["toolResultsTokens"], subagent: ["subagentTokens"],
    memory_summary: ["checkpointTokens"],
  })) {
    const known = fields.map(k => count(raw[k])).filter(v => v !== undefined);
    if (known.length) channels[key] = { tokens: known.reduce((a,b) => a + b, 0) };
  }
  const schema = channels.tools_schema;
  if (schema) {
    const kinds = [["systemToolsTokens", "builtin", "内置工具"], ["mcpToolsTokens", "mcp", "MCP 工具"]];
    schema.children = kinds.flatMap(([field, id, label]) => {
      const tokens = count(raw[field]);
      return tokens === undefined ? [] : [{ id, label, tokens }];
    });
  }
  const messages = count(raw.messagesTokens);
  if (messages !== undefined) {
    const parts = ["user_messages", "assistant_messages", "tool_results", "subagent", "memory_summary"];
    const measured = parts.reduce((sum, key) => sum + (channels[key]?.tokens ?? 0), 0);
    if (messages > measured) (channels.user_messages ??= { tokens: 0 }).tokens += messages - measured;
  }
  return channels;
}

function contextGroups(records, steps) {
  const compaction = records.findLastIndex((row, i) => row.isCompactionStep && steps[i].status === "done");
  let breakdown = records.findLastIndex((row, i) => i > compaction && row.contextBreakdown);
  if (breakdown < 0 && compaction >= 0) {
    breakdown = records.findLastIndex((row, i) => i < compaction && row.contextBreakdown);
  }
  if (breakdown < 0) return {};
  let channels = rawChannels(records[breakdown].contextBreakdown);
  const converted = alignedBuckets(channels, steps[breakdown].promptTokens);
  if (!converted) return {};
  channels = Object.fromEntries(converted.map(({ key, tokens, children }) => [key, { tokens, children }]));
  const append = (key, amount) => {
    if (count(amount) !== undefined) (channels[key] ??= { tokens: 0 }).tokens += amount;
  };
  let inherited = false;
  let start = breakdown + 1;
  if (compaction >= breakdown) {
    channels = Object.fromEntries(Object.entries(channels).map(([key, value]) => [key,
      staticKeys.includes(key) ? value : { tokens: 0 }]));
    append("memory_summary", count(records[compaction].responseTokens) ?? steps[compaction].outputTokens);
    start = compaction + 1;
    inherited = true;
  } else append("assistant_messages", steps[breakdown].outputTokens);
  const total = () => Object.values(channels).reduce((sum, row) => sum + row.tokens, 0);
  for (let i = start; i < steps.length; i++) {
    const following = steps[i], previousTotal = total();
    if (following.promptTokens === undefined) continue;
    if (following.promptTokens < previousTotal) {
      const scaled = alignedBuckets(channels, following.promptTokens);
      if (!scaled) continue;
      channels = Object.fromEntries(scaled.map(({ key, tokens, children }) => [key, { tokens, children }]));
    } else if (following.promptTokens > previousTotal) {
      append(steps[i - 1].hasToolCalls ? "tool_results" : "user_messages", following.promptTokens - previousTotal);
    }
    append("assistant_messages", following.outputTokens);
  }
  const occupied = total();
  return { groups: alignedBuckets(channels, occupied), occupied, postCompactionInherited: inherited || undefined };
}

function project(entry, source, fallbackTime, identity, stale = false, modelLabels, observeSteps) {
  const records = (entry.steps ?? []).filter(s => count(s.stepIndex) !== undefined)
    .sort((a,b) => (a.rowId ?? a.stepIndex) - (b.rowId ?? b.stepIndex));
  const currentSteps = records.map(row => agStep(row, identity, modelLabels));
  const ledger = observeSteps ? observeSteps(currentSteps) : currentSteps;
  const repeats = new Map();
  for (const step of ledger) repeats.set(step.stepIndex, (repeats.get(step.stepIndex) ?? 0) + 1);
  const { agentStatus, ...owner } = identity;
  const steps = ledger.map(step => {
    const key = antigravityStepKey(step);
    const repeated = key && repeats.get(step.stepIndex) > 1;
    const fingerprint = repeated ? revision([key, step.ordinal]).slice(0, 13) : undefined;
    const name = "ag-" + (owner.agentId === "main" ? "" : owner.agentId + "-") + step.stepIndex;
    return { ...step, ...owner, stepId: repeated ? name + "-" + fingerprint : name,
      ordinal: repeated ? Number.parseInt(fingerprint, 16) : step.ordinal };
  }).sort(compareFamilySteps);
  const acc = accumulator();
  for (const step of steps) {
    addSample(acc, step);
    if (step.purpose === "compaction" && step.status === "done") acc.lastCompactedAt = step.createdAt ?? acc.lastCompactedAt;
  }
  const active = entry.activeSteps ?? records;
  const activeSteps = entry.activeSteps ? active.map(row => agStep(row, identity, modelLabels)) : currentSteps;
  const latest = activeSteps.at(-1);
  const raw = active.at(-1);
  const group = contextGroups(active, activeSteps);
  const compactionCount = count(entry.compactionCount) ?? steps.filter(step => step.purpose === "compaction" && step.status === "done").length;
  acc.lastCompactedAt = time(entry.lastCompactedAt) ?? (entry.activeSteps ? undefined : acc.lastCompactedAt);
  const stats = aggregate(acc, "generation", { latest, ttftBasis: "native", compactionCount, main: acc.calls });
  const observedAt = time(entry.lastModifiedMs) ?? latest?.createdAt ?? time(fallbackTime);
  const view = { source, inputBasis: basis, observedAt, status: stale ? "stale" : undefined,
    latest, modelId: latest?.modelId, modelLabel: latest?.modelLabel,
    actualModel: latest?.responseModel, effort: latest?.thinkingEffort,
    window: count(raw?.reportedContextLimitTokens) ?? count(active.findLast(row => row.reportedContextLimitTokens)?.reportedContextLimitTokens),
    compactionLimit: count(raw?.maxContextBudgetTokens),
    occupied: latest?.purpose === "compaction" ? undefined
      : latest?.promptTokens !== undefined && latest.outputTokens !== undefined ? count(latest.promptTokens + latest.outputTokens) : latest?.promptTokens,
    ...group, ...stats, bucketScope: "session",
    bucketStatus: group.groups ? stale ? "stale" : "available" : "unavailable",
    costStatus: stats.cost ? "available" : "unavailable",
  };
  const agent = { agentId: identity.agentId, agentKind: identity.agentKind, shortLabel: identity.agentLabel,
    status: entry.wasRunning === true ? "running" : entry.wasRunning === false ? "idle" : identity.agentStatus,
    callCount: acc.calls, promptTokens: stats.totals?.prompt, outputTokens: stats.totals?.output,
    cachedInputTokens: stats.totals?.cached, thinkingTokens: stats.totals?.thinking,
    avgTokPerSec: stats.performance?.avgTokPerSec, lastActiveAt: latest?.createdAt };
  return { view, acc, steps, agent };
}

function stepPage(steps, limit, before) {
  let high = steps.length;
  if (before !== undefined) {
    high = steps.findIndex(step => step.ordinal === before);
    if (high < 0) throw new HttpError(410, "CURSOR_EXPIRED", "会话索引已更新，请重新读取");
  }
  return { total: steps.length, hasMore: high > limit, items: steps.slice(Math.max(0, high - limit), high).reverse() };
}

function compareFamilySteps(a, b) {
  return (a.createdAt === b.createdAt ? 0 : (a.createdAt ?? "").localeCompare(b.createdAt ?? ""))
    || (a.agentId === b.agentId ? 0 : a.agentId.localeCompare(b.agentId))
    || a.stepIndex - b.stepIndex;
}

function familyOrdinal(step) {
  return Number.parseInt(hash("sha256", JSON.stringify([step.agentId, step.stepId])).slice(0, 13), 16);
}

function familyCursorIndex(agentSteps) {
  const index = new Map();
  for (const [agent, steps] of agentSteps.entries()) {
    for (const [position, step] of steps.entries()) {
      const ordinal = familyOrdinal(step);
      const previous = index.get(ordinal);
      if (!previous || compareFamilySteps(step, previous.step) < 0) index.set(ordinal, { agent, position, step });
    }
  }
  return index;
}

function familyStepsBefore(steps, step, includeEqual) {
  let low = 0;
  let high = steps.length;
  while (low < high) {
    const mid = Math.floor((low + high) / 2);
    const order = compareFamilySteps(steps[mid], step);
    if (order < 0 || (order === 0 && includeEqual)) low = mid + 1;
    else high = mid;
  }
  return low;
}

function familyStepPager(agentSteps) {
  const total = agentSteps.reduce((sum, steps) => sum + steps.length, 0);
  let cursors;
  return (limit, before) => {
    let cursor;
    if (before !== undefined) {
      cursors ??= familyCursorIndex(agentSteps);
      cursor = cursors.get(before);
      if (!cursor) throw new HttpError(410, "CURSOR_EXPIRED", "会话索引已更新，请重新读取");
    }
    const ends = agentSteps.map((steps, agent) => {
      if (!cursor) return steps.length;
      if (agent === cursor.agent) return cursor.position;
      return familyStepsBefore(steps, cursor.step, agent < cursor.agent);
    });
    const remaining = ends.reduce((sum, end) => sum + end, 0);
    const items = [];
    for (let i = 0; i < Math.min(limit, remaining); i++) {
      let chosen = -1;
      let latest;
      for (const [agent, steps] of agentSteps.entries()) {
        if (ends[agent] === 0) continue;
        const step = steps[ends[agent] - 1];
        if (latest && compareFamilySteps(step, latest) < 0) continue;
        chosen = agent;
        latest = step;
      }
      ends[chosen]--;
      items.push({ ...latest, ordinal: familyOrdinal(latest) });
    }
    return { total, hasMore: remaining > limit, items };
  };
}

function familyMembers(id, entries, families, strict = false) {
  const links = new Map();
  for (const [child, row] of families ?? []) {
    const parent = row.family.parentSessionId?.slice("antigravity:".length);
    if (!nativeId.test(child) || !parent) continue;
    if (!links.has(parent)) links.set(parent, []);
    links.get(parent).push(child);
  }
  if (!families && !Array.isArray(entries?.[id]?.subagentRefs)) return;
  const monitorParents = new Map();
  if (strict) for (const [parent, entry] of Object.entries(entries ?? {})) {
    if (!nativeId.test(parent) || !Array.isArray(entry?.subagentRefs)) continue;
    for (const ref of entry.subagentRefs) {
      const child = typeof ref === "string" ? ref : ref?.cascadeId;
      if (typeof child !== "string" || !nativeId.test(child) || child === parent) continue;
      monitorParents.set(child, monitorParents.has(child) && monitorParents.get(child) !== parent ? null : parent);
    }
  }
  const result = new Map(), seen = new Set([id]);
  const queue = [id];
  for (const parent of queue) {
    const refs = entries?.[parent]?.subagentRefs;
    const refById = new Map();
    for (const ref of Array.isArray(refs) ? refs : []) {
      const child = typeof ref === "string" ? ref : ref?.cascadeId;
      if (!child || !nativeId.test(child)) continue;
      const nativeParent = families?.get(child)?.family.parentSessionId;
      if (nativeParent && nativeParent !== "antigravity:" + parent) continue;
      if (strict && !nativeParent) {
        const reported = entries && Object.hasOwn(entries, child) ? entries[child]?.parentConversationId : undefined;
        if (monitorParents.get(child) !== parent || (reported && reported !== parent)) continue;
      }
      refById.set(child, ref);
    }
    for (const child of [...(links.get(parent) ?? []), ...refById.keys()]) {
      if (seen.has(child)) continue;
      seen.add(child);
      queue.push(child);
      const row = families?.get(child), ref = refById.get(child);
      const nickname = row?.family.subagentMeta?.nickname;
      const role = label(ref?.role || row?.family.subagentMeta?.role || (nickname !== "self" ? nickname : undefined), 24);
      const status = row?.status?.replace(/^CASCADE_RUN_STATUS_/, "").toLowerCase();
      result.set(child, { agentId: child, agentKind: "subagent", isSubagent: true, subagentRole: role ?? null,
        agentLabel: role ?? "子代理 " + child.slice(0, 6), agentStatus: row?.killed ? "idle" : status,
        ...(strict && { lastActiveAt: row?.lastActiveAt, parentAgentId: parent }) });
    }
  }
  return result;
}

function combine(main, children, complete, hasAgentLinks) {
  const merged = { ...main.view, hasAgentLinks };
  const all = [main, ...children];
  const acc = accumulator();
  for (const item of all) {
    for (const key of ["calls","prompt","cached","output","thinking","compressionCalls","speedTokens","speedMs",
      "speedSamples","ttftTotal","ttftSamples","costUsd","priced"]) acc[key] += item.acc[key];
    for (const [key, n] of Object.entries(item.acc.known)) acc.known[key] = (acc.known[key] ?? 0) + n;
    if (item.acc.costBasis) {
      acc.costBasis = !acc.costBasis || acc.costBasis === item.acc.costBasis ? item.acc.costBasis : "mixed";
    }
  }
  acc.lastCompactedAt = main.acc.lastCompactedAt;
  acc.latestTtft = main.acc.latestTtft;
  const stats = aggregate(acc, "generation", { latest: main.view.latest, ttftBasis: "native",
    main: main.acc.calls, subagent: hasAgentLinks && complete ? acc.calls - main.acc.calls : undefined,
    compactionCount: main.view.compactionCount });
  const summaries = (scope, fn) => fn(scope === "all" ? all.flatMap(item => item.steps) : main.steps);
  let familyPage;
  return { ...merged, ...stats, primaryView: { ...main.view,
    calls: { ...main.view.calls, subagent: hasAgentLinks && complete ? 0 : undefined } },
    allStatus: complete ? undefined : "stale",
    steps: (limit, before) => stepPage(main.steps, limit, before),
    allSteps: (limit, before) => (familyPage ??= familyStepPager(all.map(item => item.steps)))(limit, before),
    models: scope => summaries(scope, steps => {
      const models = new Map();
      for (const step of steps) addModelSample(models, step);
      return summarizeModels(models);
    }),
    rangeSummaries: (scope, tzOffsetMinutes, nowMs) => summaries(scope, steps => summarizeCallRanges(steps, nowMs, tzOffsetMinutes)),
    agents: all.map(item => item.agent),
  };
}

export function antigravityTelemetry(config, trajectories = antigravityTrajectorySource(config), ownerFor = () => activityOwner(), familiesFor = () => undefined, permissions = undefined, readModelLabels = undefined, usage = undefined) {
  const memo = new Map();
  const pendingNative = new Map();
  const nativeSnapshots = new Map();
  const nativeCacheDir = typeof config?.stateDir === "string" && config.stateDir
    ? join(config.stateDir, "ag-telemetry-cache") : undefined;
  let nativeWriteSeq = 0;

  async function readPersistedNative(id, expectedVersion) {
    if (!nativeCacheDir) return undefined;
    try {
      const gz = await readFile(join(nativeCacheDir, sha(id) + ".json.gz"));
      if (gz.length > MAX_PERSISTED_NATIVE_GZ_BYTES) return undefined;
      const parsed = deserializeSnapshot(gunzipSync(gz).toString("utf8"));
      if (parsed?.schema === PERSISTED_NATIVE_VERSION && parsed.id === id &&
          parsed.version === expectedVersion && parsed.native) {
        return unpackNativeSnapshot(parsed.native);
      }
    } catch { /* Missing or corrupted disk cache falls back to native SQLite scan. */ }
    return undefined;
  }

  async function writePersistedNative(id, version, snapshot) {
    if (!nativeCacheDir || !snapshot || snapshot.steps.length > 32_768) return;
    const jsonText = serializeSnapshot({
      schema: PERSISTED_NATIVE_VERSION, id, version, native: packNativeSnapshot(snapshot),
    });
    const gz = gzipSync(Buffer.from(jsonText, "utf8"), { level: 1 });
    if (gz.length > MAX_PERSISTED_NATIVE_GZ_BYTES) return;
    const target = join(nativeCacheDir, sha(id) + ".json.gz");
    const tmp = `${target}.${process.pid}.${Date.now()}.${++nativeWriteSeq}.tmp`;
    try {
      await mkdir(nativeCacheDir, { recursive: true });
      await writeFile(tmp, gz);
      await rename(tmp, target);
    } catch {
      await rm(tmp, { force: true }).catch(() => {});
    }
  }
  const readCache = () => trajectories.read(trajectories.telemetryFile, maxCache);
  const readTurnUsage = antigravityTurnUsage(trajectories, ownerFor, (id, entries) => {
    const families = familiesFor();
    const members = familyMembers(id, entries, families, true);
    const native = families?.get(id);
    const candidate = entries && Object.hasOwn(entries, id) ? entries[id]?.parentConversationId : undefined;
    const parent = native?.family.parentSessionId?.slice("antigravity:".length)
      ?? (typeof candidate === "string" && candidate !== id && nativeId.test(candidate) &&
        familyMembers(candidate, entries, families, true)?.has(id) ? candidate : undefined);
    return { members: members ?? new Map(), known: members !== undefined, parent, mainActivity: native?.lastActiveAt };
  }, readCache, { stateDir: config?.stateDir });
  async function readOne(id, cache, identity, loadCatalog) {
    const [file, wal] = await trajectories.nativeStats(id);
    const nativeMtime = Math.max(file?.mtimeMs ?? 0, wal?.mtimeMs ?? 0);
    const entry = cache?.entries && Object.hasOwn(cache.entries, id) ? cache.entries[id] : undefined;
    const valid = Array.isArray(entry?.steps) && entry.steps.length > 0;
    const published = finite(entry?.diskMtimeMs);
    const lag = published === undefined ? Infinity : nativeMtime - published;
    const fresh = valid && (!file || (lag <= 5000 && !(entry.wasRunning && lag > 0)));
    const key = JSON.stringify([entry?.signature ?? (entry && stamp(cache?.info)), published, entry?.lastModifiedMs,
      entry?.wasRunning, stamp(file), stamp(wal), identity]);
    const previous = memo.get(id);
    if (previous?.key === key) {
      if (!previous.needsCatalog || !loadCatalog) return previous.value;
      const catalog = await loadCatalog();
      if (catalog.version === previous.catalogVersion) return previous.value;
    }
    let native;
    if (file?.isFile()) {
      try {
        const version = JSON.stringify([id, stamp(file), stamp(wal), ...generationRevision(file, wal)]);
        const saved = nativeSnapshots.get(id);
        if (saved?.version === version) {
          nativeSnapshots.delete(id);
          nativeSnapshots.set(id, saved);
          native = saved.native;
        } else {
          let reading = pendingNative.get(version);
          if (!reading) {
            reading = (async () => {
              const persisted = await readPersistedNative(id, version);
              if (persisted) {
                nativeSnapshots.delete(id);
                nativeSnapshots.set(id, { version, native: persisted });
                if (nativeSnapshots.size > 8) nativeSnapshots.delete(nativeSnapshots.keys().next().value);
                return persisted;
              }
              const path = await trajectories.resolveNative(id);
              const snapshot = await readAgySqlite(path, id);
              if (!snapshot || snapshot.steps.length > 16_384) return snapshot;
              const [after, afterWal] = await trajectories.nativeStats(id);
              if (stamp(after) === stamp(file) && stamp(afterWal) === stamp(wal)) {
                nativeSnapshots.delete(id);
                nativeSnapshots.set(id, { version, native: snapshot });
                if (nativeSnapshots.size > 8) nativeSnapshots.delete(nativeSnapshots.keys().next().value);
                void writePersistedNative(id, version, snapshot);
              }
              return snapshot;
            })().finally(() => pendingNative.delete(version));
            pendingNative.set(version, reading);
          }
          native = await reading;
        }
      }
      catch { /* Cached measurements can outlive a busy or replaced WAL. */ }
    }
    const useNative = Boolean(native && (native.replaced || !fresh));
    let chosen = useNative ? native : valid ? entry : undefined;
    if (valid && native && !native.replaced) {
      const samplesByKey = new Map();
      const samplesByIndex = new Map();
      for (const step of entry.steps) {
        if (!step) continue;
        const stepKey = antigravityStepKey(step);
        if (stepKey) samplesByKey.set(stepKey, step);
        if (count(step.stepIndex) !== undefined) {
          const prev = samplesByIndex.get(step.stepIndex);
          if (!prev || (!prev.contextBreakdown && step.contextBreakdown)) samplesByIndex.set(step.stepIndex, step);
        }
      }
      const matchedKeys = new Set();
      let lastNativeIdx = -1;
      const mergedActive = native.activeSteps.map(step => {
        const stepKey = antigravityStepKey(step);
        if (stepKey) matchedKeys.add(stepKey);
        if (count(step?.stepIndex) !== undefined) lastNativeIdx = Math.max(lastNativeIdx, step.stepIndex);
        const sample = (stepKey && samplesByKey.get(stepKey))
          ?? (count(step?.stepIndex) !== undefined ? samplesByIndex.get(step.stepIndex) : undefined);
        if (!sample) return step;
        if (useNative) {
          return step.contextBreakdown || !sample.contextBreakdown
            ? step
            : { ...step, contextBreakdown: sample.contextBreakdown };
        }
        return { ...step, ...sample, contextBreakdown: sample.contextBreakdown ?? step.contextBreakdown };
      });
      if (!mergedActive.some(step => step?.contextBreakdown)) {
        let fallbackBreakdown;
        for (const step of entry.steps) {
          if (!step?.contextBreakdown || count(step.stepIndex) === undefined) continue;
          const stepKey = antigravityStepKey(step);
          if (stepKey && matchedKeys.has(stepKey)) continue;
          const newerThanNative = lastNativeIdx >= 0
            ? step.stepIndex > lastNativeIdx
            : !native.compactionCount || (step.createdAtMs && native.lastCompactedAt && step.createdAtMs >= native.lastCompactedAt);
          if (newerThanNative) fallbackBreakdown = step;
        }
        if (fallbackBreakdown) {
          if (mergedActive.length > 0) {
            const tail = mergedActive[mergedActive.length - 1];
            mergedActive[mergedActive.length - 1] = {
              ...tail,
              contextBreakdown: fallbackBreakdown.contextBreakdown,
              ...(tail.reportedContextLimitTokens == null && fallbackBreakdown.reportedContextLimitTokens != null
                ? { reportedContextLimitTokens: fallbackBreakdown.reportedContextLimitTokens } : {}),
            };
          } else {
            mergedActive.push(fallbackBreakdown);
          }
        }
      }
      chosen = useNative
        ? { ...native, activeSteps: mergedActive }
        : { ...entry, activeSteps: mergedActive, compactionCount: native.compactionCount, lastCompactedAt: native.lastCompactedAt };
    }
    const needsCatalog = Boolean(chosen && needsModelCatalog(chosen));
    const catalog = needsCatalog && loadCatalog ? await loadCatalog() : undefined;
    const observe = usage && (steps => usage.observeSessionSteps(id, steps));
    const value = chosen && project(chosen, useNative ? "antigravity.sqlite" : "antigravity.usage_monitor",
      useNative ? nativeMtime : cache.info.mtimeMs, identity, !useNative && !fresh, catalog?.labels, observe);
    const catalogVersion = catalog?.version ?? "";
    if (value) value.sourceKey = key + ":" + value.view.source + ":" + value.view.status + ":" + catalogVersion;
    if (value && value.view.status !== "stale") {
      memo.delete(id);
      if (memo.size >= 256) memo.delete(memo.keys().next().value);
      memo.set(id, { key, needsCatalog, catalogVersion, value });
    }
    return value;
  }
  return async function read(id, { turnUsageOnly, mainOnly } = {}) {
    const rounds = { readTurnUsage: query => readTurnUsage(id, query) };
    if (turnUsageOnly) return rounds;
    const cache = await readCache();
    let catalogPromise;
    const loadCatalog = readModelLabels
      ? () => (catalogPromise ??= Promise.resolve().then(() => readModelLabels()).catch(() => ({ labels: new Map(), version: "" })))
      : undefined;
    const owner = ownerFor(id);
    const main = await readOne(id, cache, { ...owner, agentId: "main",
      agentLabel: owner.isSubagent ? owner.subagentRole ?? "子代理" : "主代理", agentKind: owner.isSubagent ? "subagent" : "main" }, loadCatalog);
    if (!main) return { status: "unavailable", ...rounds };
    if (mainOnly) return { ...main.view, ...rounds };
    const members = familyMembers(id, cache?.entries, familiesFor());
    const children = [];
    let complete = true;
    const list = [...(members ?? [])];
    for (let i = 0; i < list.length; i += 16) {
      const batch = await Promise.all(list.slice(i, i + 16).map(async ([child, identity]) => {
        try { return await readOne(child, cache, identity, loadCatalog); } catch { return undefined; }
      }));
      for (const child of batch) {
        if (child) children.push(child);
        if (!child || child.view.status === "stale") complete = false;
      }
    }
    const environment = permissions?.telemetryEnvironment?.();
    return { ...combine(main, children, complete, members !== undefined),
      ...(environment ? { environment } : {}),
      sourceKey: JSON.stringify([main.sourceKey, list, children.map(child => child.sourceKey), environment]),
      cursorIdentity: "agy-family-v2", ...rounds };
  };
}
