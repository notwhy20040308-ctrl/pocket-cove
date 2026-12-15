import { cursor, HttpError, position } from "../shared/common.mjs";
import { addRangeSample, callRangeBounds, count, finishRangeBucket, rangeBucketAccumulator, revision, round1 } from "./telemetry-metrics.mjs";
import { turnUsagePage } from "./turn-usage.mjs";

const roundParts = { rounds: "roundsPage", roundAgents: "roundAgentsPage" };
const supportedIncludes = new Set(["overview", "buckets", "steps", "agents", "models", ...Object.keys(roundParts)]);
const byteLength = (value) => Buffer.byteLength(JSON.stringify(value));
const fallbackRangeScanCap = 2000;

function summarizeFromPager(readPage, view, bounds) {
  const today = rangeBucketAccumulator();
  const week = rangeBucketAccumulator();
  const all = rangeBucketAccumulator();
  let before;
  let scanned = 0;
  let truncated = false;
  while (true) {
    const page = readPage(250, before);
    const items = page?.items ?? [];
    if (!items.length) break;
    let oldestMs = Infinity;
    for (const item of items) {
      addRangeSample(all, item);
      const ms = Date.parse(item.createdAt);
      if (Number.isFinite(ms)) {
        if (ms < oldestMs) oldestMs = ms;
        if (ms < bounds.tomorrowStartMs) {
          if (ms >= bounds.weekStartMs) addRangeSample(week, item);
          if (ms >= bounds.todayStartMs) addRangeSample(today, item);
        }
      }
      scanned++;
    }
    if (!page.hasMore) break;
    const nextBefore = items.at(-1)?.ordinal;
    if (nextBefore === undefined || nextBefore === before) break;
    before = nextBefore;
    if (scanned >= fallbackRangeScanCap && oldestMs < bounds.weekStartMs) {
      truncated = true;
      break;
    }
    if (scanned >= fallbackRangeScanCap * 2) {
      truncated = true;
      break;
    }
  }
  const totalInput = count(view?.totals?.prompt);
  const totalCached = count(view?.totals?.cached);
  const clampedCached = totalInput !== undefined && totalCached !== undefined ? Math.min(totalCached, totalInput) : undefined;
  const allSummary = truncated
    ? {
        callCount: Math.max(all.callCount, count(view?.calls?.total) ?? 0),
        ...(view?.cache?.sessionPct !== undefined ? { avgCacheHitPct: view.cache.sessionPct } : {}),
        ...(clampedCached !== undefined
          ? { totalCachedInputTokens: clampedCached, totalUncachedInputTokens: totalInput - clampedCached }
          : {}),
        ...(totalInput !== undefined ? { totalInputTokens: totalInput } : {}),
        ...(count(view?.totals?.output) !== undefined ? { totalOutputTokens: view.totals.output } : {}),
      }
    : finishRangeBucket(all);
  return {
    today: finishRangeBucket(today),
    week: finishRangeBucket(week),
    all: allSummary,
  };
}

function fields(value) {
  const clean = Object.fromEntries(Object.entries(value ?? {}).filter(([, v]) => v !== undefined && v !== null));
  return Object.keys(clean).length ? clean : undefined;
}

const comparableModel = value => typeof value === "string" ? value.toLowerCase()
  .replace(/\b(?:xhigh|high|medium|low|minimal|thinking)\b/g, "").replace(/[^a-z0-9]/g, "") : "";

function telemetryAlerts(view, usedPercent) {
  const out = [];
  const tag = (code, label, severity = "warn") => out.push({ code, label, severity });
  if (view?.turnAborted || ["error", "interrupted", "canceled"].includes(view?.latest?.status)) {
    tag("turn_aborted", "最近一轮中断或失败", "danger");
  }
  const threshold = view?.compactionLimit;
  if (usedPercent >= 80 || (threshold > 0 && view.occupied / threshold >= 0.8)) tag("near_compaction", "逼近压缩");
  if (view?.latest?.promptTokens > 40_000 && view.latest.cacheHitPct < 30) tag("cache_drop", "缓存命中下降");
  const wanted = [view?.modelId, view?.modelLabel].filter(x => x && !/^MODEL_PLACEHOLDER_/i.test(x)).map(comparableModel);
  const actual = comparableModel(view?.actualModel);
  if (actual && wanted.length && !wanted.includes(actual)) tag("model_rerouted", "响应模型变更");
  return out.length ? out.slice(0, 3) : undefined;
}

function overview(sessionId, module, view, observedAt) {
  const platform = module.id;
  const { supported, source, defaultAvailability = {} } = module.telemetry ?? {};
  const fallback = supported ? "unavailable" : "unsupported";
  const latest = view?.latest;
  const status = view?.status ?? (view && (latest || !view.indexing) ? "available" : defaultAvailability.status ?? fallback);
  const occupied = count(view?.occupied);
  const size = count(view?.window);
  const usedPercent = size && occupied !== undefined ? round1(Math.min(100, occupied / size * 100)) : undefined;
  const result = {
    ok: true, schemaVersion: 2, sessionId, platform, status, source: view?.source ?? source,
    observedAt, scope: "latest_request", inputBasis: view?.inputBasis ?? "unknown", indexing: view?.indexing,
    inputTokens: latest?.promptTokens, freshInputTokens: latest?.freshInputTokens,
    cachedInputTokens: latest?.cachedInputTokens, outputTokens: latest?.outputTokens,
    occupiedTokens: occupied, contextWindowTokens: size,
    usedPercent, environment: fields(view?.environment), alerts: telemetryAlerts(view, usedPercent),
    compactionLimitTokens: view?.compactionLimit, compactionCount: view?.compactionCount, lastCompactedAt: view?.lastCompactedAt,
    requestedModelId: view?.modelId, modelLabel: view?.modelLabel, actualModelId: view?.actualModel,
    thinkingEffort: view?.effort, rerouteReason: view?.rerouteReason,
    calls: view?.calls, performance: fields(view?.performance), cache: fields(view?.cache), totals: view?.totals, cost: view?.cost,
    availability: {
      buckets: view?.bucketStatus ?? defaultAvailability.buckets ?? fallback,
      steps: view?.steps ? view.stepsStatus ?? status : defaultAvailability.steps ?? fallback,
      subagents: view?.hasAgentLinks ? "available" : defaultAvailability.subagents ?? "unsupported",
      cost: view?.costStatus ?? defaultAvailability.cost ?? fallback,
    },
  };
  const wire = { ...result, telemetryRevision: "0000000000000000" };
  if (byteLength(wire) > 1023 && wire.totals) delete wire.totals;
  if (byteLength(wire) > 1200 && wire.environment) {
    const compact = { ...wire.environment };
    for (const field of ["terminalAutoExecution", "artifactReviewMode", "permissionScope"]) {
      if (byteLength(wire) <= 1200) break;
      if (field in compact) {
        delete compact[field];
        wire.environment = compact;
      }
    }
  }
  for (const key of ["rerouteReason", "cost", "totals", "modelLabel", "lastCompactedAt", "compactionLimitTokens",
    "cache", "actualModelId", "performance", "calls", "environment", "alerts"]) {
    if (byteLength(wire) <= 1200) break;
    delete wire[key];
  }
  const { telemetryRevision: _, observedAt: when, ...content } = wire;
  wire.telemetryRevision = revision({ ...content, observedAt: view?.observedAt, cursorIdentity: view?.cursorIdentity });
  return wire;
}

export function sessionTelemetry(registry, hidden, usageIndex) {
  const cache = new Map();
  const inFlight = new Map();
  function viewFor(sessionId, module, id) {
    const hit = cache.get(sessionId);
    if (hit && Date.now() < hit.until) {
      cache.delete(sessionId);
      cache.set(sessionId, hit);
      return Promise.resolve(hit.value);
    }
    if (inFlight.has(sessionId)) return inFlight.get(sessionId);
    const work = Promise.resolve().then(() => module.telemetry?.read?.(id)).catch(() => undefined).then(raw => {
      const environment = module.session?.environment?.(id);
      const mergedEnvironment = environment || raw?.environment ? { ...raw?.environment, ...environment } : undefined;
      const view = mergedEnvironment ? { ...raw, environment: mergedEnvironment, ...(!raw ? { status: "unavailable" } : {}), sourceKey: JSON.stringify([raw?.sourceKey, mergedEnvironment]) } : raw;
      const originalTime = view?.observedAt ?? hit?.value.observedAt ?? new Date().toISOString();
      const oldView = hit?.value.view;
      const same = oldView === view || view?.sourceKey !== undefined && view.sourceKey === oldView?.sourceKey;
      const value = { view, observedAt: originalTime, projections: same ? hit?.value.projections ?? new Map() : new Map() };
      cache.delete(sessionId);
      if (cache.size >= 24) cache.delete(cache.keys().next().value);
      const ttlMs = value.view?.indexing ? 400 : 1500;
      cache.set(sessionId, { value, until: Date.now() + ttlMs });
      return value;
    }).finally(() => inFlight.delete(sessionId));
    inFlight.set(sessionId, work);
    return work;
  }
  async function read(sessionId) {
    const entry = registry.parse(sessionId, { includeDisabled: true });
    if (!entry) throw new HttpError(400, "INVALID_SESSION", "会话编号格式有误");
    const { platform: module, id } = entry;
    const loaded = await viewFor(sessionId, module, id);
    return { ...loaded, module, l1: overview(sessionId, module, loaded.view, loaded.observedAt) };
  }
  const refreshing = new Map();
  const invalidAfter = new Map();
  let closed=false;
  function invalidate(id,platformWide=false) {
    const now=Date.now();
    // A cached wire snapshot is usable synchronously for up to 15 s.
    for (const [key,stamp] of invalidAfter) if (now-stamp>15_000 && !refreshing.size) invalidAfter.delete(key);
    usageIndex?.invalidateContext?.(id,platformWide);
    invalidAfter.set(id,now);
    cache.delete(id);
  }
  function refreshL1(sessionId) {
    if (refreshing.has(sessionId)) return refreshing.get(sessionId);
    const started = Date.now();
    const work = read(sessionId).then(({l1}) => {
      if (!closed && started > Math.max(invalidAfter.get(sessionId) ?? 0,invalidAfter.get(l1.platform) ?? 0)) usageIndex?.record?.(l1,started);
      return l1;
    }).finally(() => refreshing.delete(sessionId));
    refreshing.set(sessionId,work);
    return work;
  }
  async function readObservedModel(sessionId) {
    const hit = cache.get(sessionId);
    if (hit && Date.now() < hit.until) {
      const entry = registry.parse(sessionId, { includeDisabled: true });
      if (entry) return overview(sessionId, entry.platform, hit.value.view, hit.value.observedAt);
    }
    const saved = usageIndex?.context?.(sessionId);
    if (saved && saved.checked > Math.max(invalidAfter.get(sessionId) ?? 0, invalidAfter.get(saved.wire.platform) ?? 0)) {
      if (Date.now() - saved.checked <= 15_000) return saved.wire;
    }
    const entry = registry.parse(sessionId, { includeDisabled: true });
    if (!entry || hidden?.has(sessionId)) return readL1(sessionId);
    const { platform: module, id } = entry;
    if (module.telemetry?.supportsMainOnly && module.telemetry?.read) {
      const raw = await Promise.resolve().then(() => module.telemetry.read(id, {
        mainOnly: true, observedModelOnly: true,
      })).catch(() => undefined);
      if (raw) {
        return overview(sessionId, module, raw, raw.observedAt ?? new Date().toISOString());
      }
    }
    return readL1(sessionId);
  }
  async function readL1(sessionId) {
    if (!usageIndex || !registry.parse(sessionId,{includeDisabled:true}) || hidden?.has(sessionId))
      return (await read(sessionId)).l1;
    // A detail read can already have observed a new rollout with indexing in flight.
    // Its live observation supersedes an older, complete persisted summary.
    if (cache.get(sessionId)?.value.view?.indexing) return refreshL1(sessionId);
    const saved=usageIndex.context(sessionId);
    if (saved && saved.checked > Math.max(invalidAfter.get(sessionId) ?? 0,invalidAfter.get(saved.wire.platform) ?? 0)) {
      const age=Date.now()-saved.checked;
      if (age <= 1500 || (!saved.stale && saved.generation && saved.checked>=saved.generation && age<=15_000)) return saved.wire;
      if (saved.generation) {
        // Return the last observed complete values while one refresh reconciles the native window.
        setImmediate(()=>{if (!closed) void refreshL1(sessionId).catch(()=>{});});
        return {...saved.wire,indexing:true,telemetryRevision:revision([saved.wire.telemetryRevision,"refreshing"])};
      }
    }
    return refreshL1(sessionId);
  }
  async function readL2(sessionId, { include, agentScope, limit, beforeStep, beforeRound, beforeAgent, compact, tzOffsetMinutes }) {
    if (include.some(key => !supportedIncludes.has(key))) throw new HttpError(400, "INVALID_INCLUDE", "指定的遥测分片无效");
    if (!/^[A-Za-z0-9_.-]{1,160}$/.test(agentScope)) throw new HttpError(400, "INVALID_AGENT_SCOPE", "代理筛选格式有误");
    const parts = [...new Set(include.filter(part => Object.hasOwn(roundParts, part)))];
    const roundsOnly = parts.length > 0 && include.every(part => Object.hasOwn(roundParts, part));
    if (roundsOnly && parts.includes("rounds") && agentScope === "all") {
      throw new HttpError(400, "INVALID_AGENT_SCOPE", "请选择主会话或一个子代理");
    }
    let loaded;
    let hiddenTarget;
    if (parts.length) {
      if (!registry.parse(sessionId, { includeDisabled: true })) throw new HttpError(400, "INVALID_SESSION", "会话编号格式有误");
      const entry = registry.parse(sessionId);
      if (!entry) throw new HttpError(404, "SESSION_NOT_FOUND", "会话不可用");
      const { id, platform: module } = entry;
      const key = module.id + ":" + id;
      const scopedAgent = parts.includes("rounds") && !["all", "main"].includes(agentScope);
      hiddenTarget = () => hidden?.has(key) || scopedAgent && hidden?.has(module.id + ":" + agentScope);
      const session = hiddenTarget() ? undefined : await module.session.describe(id);
      if (!session || session.archived || hiddenTarget()) throw new HttpError(404, "SESSION_NOT_FOUND", "会话不可用");
      if (roundsOnly) {
        let view;
        try { view = await module.telemetry?.read?.(id, { turnUsageOnly: true }); }
        catch (error) { if (error instanceof HttpError) throw error; }
        const observedAt = view?.observedAt ?? session.updatedAt ?? new Date().toISOString();
        loaded = { view, l1: overview(sessionId, module, view, observedAt), projections: new Map(), module };
      }
    }
    const { view, l1, projections, module } = loaded ?? await read(sessionId);
    const { ok, schemaVersion, platform, status, source, observedAt, inputBasis, indexing } = l1;
    const cursorParts = ["telemetry", sessionId, agentScope, module.telemetry?.cursorRevisions?.[agentScope], view?.cursorIdentity];
    const scope = cursorParts.filter(Boolean).join(":");
    const before = parts.length && !include.includes("steps") ? undefined : position(scope, beforeStep);
    const wantsSteps = include.includes("steps");
    const nowMs = wantsSteps ? Date.now() : 0;
    const rangeBounds = wantsSteps ? callRangeBounds(nowMs, tzOffsetMinutes) : undefined;
    const projection = JSON.stringify([Array.from(new Set(include)).sort(), agentScope, limit, before, compact,
      rangeBounds?.tzOffsetMinutes, rangeBounds?.dayKey]);
    if (!parts.length && projections.has(projection)) return projections.get(projection);
    const main = agentScope === "main" || agentScope === "all";
    const detailStatus = agentScope === "all" && view?.allStatus ? view.allStatus : status;
    const response = { ok, schemaVersion, sessionId, platform, status: detailStatus, source, observedAt, telemetryRevision: "0000000000000000",
      agentScope, inputBasis, indexing, environment: fields(view?.environment), alerts: telemetryAlerts(view, l1.usedPercent) };
    if (include.includes("overview")) {
      const scopedView = agentScope === "main" && view?.primaryView ? { ...view, ...view.primaryView } : view;
      const projected = scopedView === view ? l1 : overview(sessionId, module, scopedView, observedAt);
      const { ok, schemaVersion, platform: _platform, sessionId: ignored, indexing: progress, environment, alerts, ...fields } = projected;
      response.overview = { ...fields, totals: scopedView?.totals };
      if (main && usageIndex?.estimate) {
        const estimate=await usageIndex.estimate(sessionId);
        if (estimate) response.overview.cost={...response.overview.cost,apiEstimate:estimate};
      }
    }
    if (include.includes("buckets")) {
      const scoped = main || view?.bucketScope !== "session";
      const groups = scoped ? view?.groups : undefined;
      response.buckets = {
        status: scoped ? l1.availability.buckets : "unavailable", source, observedAt,
        alignedToTokens: groups ? view.occupied : undefined,
        windowTokens: scoped ? view?.window : undefined, compactionLimitTokens: scoped ? view?.compactionLimit : undefined,
        basis: groups ? view?.bucketBasis : undefined,
        postCompactionInherited: view?.postCompactionInherited, items: groups?.map(item => ({ ...item })) ?? [],
      };
    }
    if (include.includes("agents")) response.agents = (view?.agents ?? []).filter(agent => agentScope === "all" || agent.agentId === agentScope);
    if (include.includes("models")) response.models = view?.models?.(agentScope) ?? [];
    const roundLimits = new Map(parts.map(part => [part, limit]));
    async function readRoundPart(part) {
      const before = part === "rounds" ? beforeRound : beforeAgent;
      if (before !== null && before !== undefined && (!before || before.length > 512)) {
        throw new HttpError(400, "INVALID_CURSOR", "分页位置已失效，请刷新此页");
      }
      const page = typeof view?.readTurnUsage === "function" ? await view.readTurnUsage({
        part, agentScope: part === "roundAgents" || agentScope === "all" ? "main" : agentScope,
        limit: roundLimits.get(part), before: before ?? null,
      }) : undefined;
      response[roundParts[part]] = page ?? turnUsagePage({ status: !view && module.telemetry?.supported ? "unavailable" : "unsupported" });
    }
    await Promise.all(parts.map(readRoundPart));
    function compactAgents() {
      if (compact && response.agents?.length && byteLength(response) >= 24_000) {
        response.agents = response.agents.map(({ agentId, agentKind, shortLabel, callCount, promptTokens, outputTokens }) =>
          ({ agentId, agentKind, shortLabel, callCount, promptTokens, outputTokens }));
      }
    }
    compactAgents();
    if (wantsSteps) {
      const all = agentScope === "all";
      const readPage = main ? (all && view?.allSteps ? view.allSteps : view?.steps) : undefined;
      const page = readPage ? readPage(limit, before) : { total: 0, hasMore: false, items: [] };
      const ordinals = page.items.map(row => row.ordinal);
      const items = page.items.map(({ ordinal, acceptLatencyMs, ...row }) => row);
      response.stepsPage = { status: main ? (all && view?.allStatus ? view.allStatus : l1.availability.steps) : "unsupported", source, observedAt,
        totalCount: page.total, returnedCount: items.length, hasMore: page.hasMore,
        nextBeforeStep: null, items };
      if (main && before === undefined) {
        if (typeof view?.rangeSummaries === "function") {
          response.rangeSummaries = view.rangeSummaries(agentScope, rangeBounds.tzOffsetMinutes, nowMs);
        } else if (readPage) {
          response.rangeSummaries = summarizeFromPager(readPage, view, rangeBounds);
        }
      }
      compactAgents();
      while (compact && items.length > 1 && byteLength(response) >= 24_000) {
        items.pop();
        response.stepsPage.hasMore = true;
      }
      response.stepsPage.returnedCount = items.length;
      if (response.stepsPage.hasMore && items.length) response.stepsPage.nextBeforeStep = cursor(scope, ordinals[items.length - 1]);
    }
    if (compact && byteLength(response) >= 23_900 && response.buckets?.items) {
      for (const item of response.buckets.items) {
        if (byteLength(response) < 24_000) break;
        if (item.children) delete item.children;
      }
    }
    if (compact && response.agents?.length > 1 && byteLength(response) >= 24_000) {
      response.agentsTotalCount = response.agents.length;
      let bytes = byteLength(response);
      while (response.agents.length > 1 && bytes >= 24_000) bytes -= byteLength(response.agents.pop()) + 1;
    }
    if (compact) {
      for (const part of parts) {
        while (byteLength(response) >= 24_000 && response[roundParts[part]].items.length > 1) {
          roundLimits.set(part, Math.ceil(response[roundParts[part]].items.length / 2));
          await readRoundPart(part);
        }
      }
      if (byteLength(response) >= 24_000) throw new HttpError(503, "TELEMETRY_PAGE_TOO_LARGE", "请减少遥测分片或步数");
    }
    if (hiddenTarget?.()) throw new HttpError(404, "SESSION_NOT_FOUND", "会话不可用");
    const { observedAt: _, ...stable } = response;
    response.telemetryRevision = revision({ ...stable, observedAt: view?.observedAt, cursorIdentity: view?.cursorIdentity });
    if (!parts.length) {
      if (projections.size >= 4) projections.delete(projections.keys().next().value);
      projections.set(projection, response);
    }
    return response;
  }
  return { readL1, readL2, readObservedModel, invalidate,
    invalidatePlatform: platform => {
      invalidate(platform,true);
      const prefix = platform + ":";
      for (const key of cache.keys()) if (key.startsWith(prefix)) cache.delete(key);
    },
    async close() {
      closed=true;
      await Promise.allSettled([...inFlight.values(),...refreshing.values()]);
    } };
}

export function telemetryReply(req, res, query, value) {
  const etag = '"' + value.telemetryRevision + '"';
  const headerMatch = typeof req.headers["if-none-match"] === "string" &&
    req.headers["if-none-match"].split(",").map(tag => tag.trim().replace(/^W\//, "")).some(tag => tag === etag || tag === "*");
  const matched = headerMatch || query.get("ifNoneMatch") === value.telemetryRevision;
  const headers = { etag, "cache-control": "no-store", "x-content-type-options": "nosniff" };
  if (matched) res.writeHead(304, headers).end();
  else res.writeHead(200, { ...headers, "content-type": "application/json; charset=utf-8" }).end(JSON.stringify(value));
}
