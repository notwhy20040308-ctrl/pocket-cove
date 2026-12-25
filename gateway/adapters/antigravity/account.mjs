import { readFile } from "node:fs/promises";
import { homedir } from "node:os";
import { join } from "node:path";
import { isoToUnixSec } from "../shared/usage-time.mjs";

const percent = (value) => Number.isFinite(value) && value >= 0 && value <= 100;
const THIRD_PARTY_RE = /\b(?:claude|gpt|openai|anthropic|3p|third[-_\s]?party|oss)\b|3p[-_]/i;
const POOL_ORDER = new Map([["Gemini", 0], ["Argon", 1], ["Carbon", 2], ["Claude & GPT", 3]]);

export function defaultAntigravityUsageFile() {
  return join(homedir(), ".gemini", "antigravity", "sidecar_data", "usage-monitor", "panel", "data", "cli-status-snapshot.json");
}

function classifyPoolIdentity({ groupName = "", groupDesc = "", bucketId = "", bucketName = "" }) {
  const bId = String(bucketId || "");
  const bName = String(bucketName || "");
  const gName = String(groupName || "");
  const gDesc = String(groupDesc || "");
  const primary = `${bId} ${bName} ${gName}`;

  if (
    /carbon/i.test(bId) || /carbon/i.test(bName) || /carbon/i.test(gName) ||
    (/\bcarbon\b/i.test(gDesc) && !/\bflash\b/i.test(gDesc) && !/^gemini models$/i.test(gName.trim()))
  ) {
    return { id: "Carbon", name: "Gemini 4 Carbon" };
  }
  if (
    /argon/i.test(bId) || /argon/i.test(bName) || /argon/i.test(gName) ||
    (/\bargon\b/i.test(gDesc) && !/\bflash\b/i.test(gDesc) && !/^gemini models$/i.test(gName.trim()))
  ) {
    return { id: "Argon", name: "Gemini 4 Argon" };
  }
  if (THIRD_PARTY_RE.test(primary) || (!/gemini/i.test(primary) && THIRD_PARTY_RE.test(gDesc))) {
    return { id: "Claude & GPT", name: "Claude & GPT" };
  }
  if (/gemini/i.test(`${primary} ${gDesc}`)) {
    return { id: "Gemini", name: "Gemini" };
  }
  const clean = (gName || bName || bId || "Antigravity").trim();
  return { id: clean, name: clean };
}

function classifyBucketDuration(bucket, resetsAt, nowSec) {
  const w = String(bucket?.window || "").trim().toLowerCase();
  const text = `${bucket?.bucketId || ""} ${bucket?.displayName || ""}`.toLowerCase();
  if (
    w === "5h" ||
    /(?:^|[-_\s])5h(?:$|[-_\s])|five[-_\s]?hour/.test(w) ||
    /(?:^|[-_\s])5h(?:$|[-_\s])|five[-_\s]?hour/.test(text)
  ) {
    return 18000;
  }
  if (w === "weekly" || w === "7d" || /week/.test(w) || /week/.test(text)) {
    return 604800;
  }
  if (resetsAt && resetsAt <= nowSec + 6 * 3600) return 18000;
  return 604800;
}

function resolveUsedPercent(raw, resetsAt, nowSec) {
  if (!raw || typeof raw !== "object") return null;
  if (raw.disabled === true) return 100;
  if (raw.remainingFraction !== undefined && raw.remainingFraction !== null && raw.remainingFraction !== "") {
    const num = Number(raw.remainingFraction);
    if (Number.isFinite(num)) {
      const clamped = Math.max(0, Math.min(1, num));
      return +((1 - clamped) * 100).toFixed(1);
    }
  }
  // Proto3 omits default 0.0 float when a bucket is completely exhausted; future resetTime confirms 0% remaining.
  if (resetsAt && resetsAt > nowSec) return 100;
  return null;
}

function sortPools(pools) {
  return pools.sort((a, b) => {
    const rankA = POOL_ORDER.has(a.id) ? POOL_ORDER.get(a.id) : 99;
    const rankB = POOL_ORDER.has(b.id) ? POOL_ORDER.get(b.id) : 99;
    return rankA - rankB || a.name.localeCompare(b.name);
  });
}

function upsertWindow(pool, durationSeconds, usedPercent, resetsAt) {
  const existing = pool.windows.find((w) => w.durationSeconds === durationSeconds);
  if (!existing) {
    pool.windows.push({ durationSeconds, usedPercent, ...(resetsAt ? { resetsAt } : {}) });
    return;
  }
  if (usedPercent > existing.usedPercent) {
    existing.usedPercent = usedPercent;
    if (resetsAt) existing.resetsAt = resetsAt;
  } else if (!existing.resetsAt && resetsAt) {
    existing.resetsAt = resetsAt;
  }
}

export function buildPoolsFromQuotaSummary(rawSummary, nowMs = Date.now()) {
  const payload = rawSummary?.response && typeof rawSummary.response === "object"
    ? rawSummary.response
    : rawSummary;
  if (!payload || typeof payload !== "object") return [];
  const nowSec = Math.floor(nowMs / 1000);
  const groups = Array.isArray(payload.groups) && payload.groups.length
    ? payload.groups
    : (Array.isArray(payload.buckets) ? [{ displayName: "", description: "", buckets: payload.buckets }] : []);
  const byId = new Map();

  for (const group of groups) {
    if (!group || typeof group !== "object" || !Array.isArray(group.buckets)) continue;
    const groupName = String(group.displayName || group.name || "").trim();
    const groupDesc = String(group.description || "").trim();
    for (const bucket of group.buckets) {
      if (!bucket || typeof bucket !== "object") continue;
      const resetsAt = isoToUnixSec(bucket.resetTime);
      const usedPercent = resolveUsedPercent(bucket, resetsAt, nowSec);
      if (usedPercent === null) continue;
      const durationSeconds = classifyBucketDuration(bucket, resetsAt, nowSec);
      const identity = classifyPoolIdentity({
        groupName,
        groupDesc,
        bucketId: bucket.bucketId,
        bucketName: bucket.displayName,
      });
      let pool = byId.get(identity.id);
      if (!pool) {
        pool = { id: identity.id, name: identity.name, windows: [] };
        byId.set(identity.id, pool);
      }
      upsertWindow(pool, durationSeconds, usedPercent, resetsAt);
    }
  }

  const pools = [];
  for (const pool of byId.values()) {
    if (!pool.windows.length) continue;
    pool.windows.sort((a, b) => a.durationSeconds - b.durationSeconds);
    pools.push(pool);
  }
  return sortPools(pools);
}

export function buildPoolsFromUserStatus(rawStatus, nowMs = Date.now()) {
  const userStatus = rawStatus?.userStatus && typeof rawStatus.userStatus === "object"
    ? rawStatus.userStatus
    : rawStatus;
  const configs = userStatus?.cascadeModelConfigData?.clientModelConfigs;
  if (!Array.isArray(configs) || !configs.length) return [];
  const nowSec = Math.floor(nowMs / 1000);
  const byId = new Map();

  for (const cfg of configs) {
    if (!cfg || typeof cfg !== "object" || cfg.disabled === true || !cfg.quotaInfo) continue;
    const resetsAt = isoToUnixSec(cfg.quotaInfo.resetTime);
    const usedPercent = resolveUsedPercent(cfg.quotaInfo, resetsAt, nowSec);
    if (usedPercent === null) continue;
    const label = String(cfg.label || "").trim();
    const modelId = String(cfg.modelOrAlias?.model || cfg.modelOrAlias?.alias || "").trim();
    const probe = `${label} ${modelId}`;
    const identity = THIRD_PARTY_RE.test(probe)
      ? { id: "Claude & GPT", name: "Claude & GPT" }
      : { id: "Gemini", name: "Gemini" };
    let pool = byId.get(identity.id);
    if (!pool) {
      pool = { id: identity.id, name: identity.name, modelIds: [], windows: [] };
      byId.set(identity.id, pool);
    }
    if (modelId && pool.modelIds.length < 12 && !pool.modelIds.includes(modelId)) {
      pool.modelIds.push(modelId);
    }
    upsertWindow(pool, 18000, usedPercent, resetsAt);
  }

  const pools = [];
  for (const pool of byId.values()) {
    if (!pool.windows.length) continue;
    if (!pool.modelIds.length) delete pool.modelIds;
    pools.push(pool);
  }
  return sortPools(pools);
}

function resolvePlanType(rawStatus) {
  const userStatus = rawStatus?.userStatus && typeof rawStatus.userStatus === "object"
    ? rawStatus.userStatus
    : rawStatus;
  const tier = String(userStatus?.userTier?.name || "").trim();
  const planName = String(userStatus?.planStatus?.planInfo?.planName || "").trim();
  return tier || planName || "AI 订阅";
}

function buildAntigravityPools(rawPools) {
  if (!Array.isArray(rawPools)) return [];
  const pools = [];
  for (const pool of rawPools) {
    if (!pool || typeof pool !== "object" || pool.isAvailable === false) continue;
    const windows = [];
    if (pool.has5h !== false && (percent(pool.usedPct) || percent(pool.remainingPct))) {
      const usedPercent = percent(pool.usedPct) ? pool.usedPct : +(100 - pool.remainingPct).toFixed(1);
      const resetsAt = isoToUnixSec(pool.resetTime);
      windows.push({ durationSeconds: 18000, usedPercent, ...(resetsAt ? { resetsAt } : {}) });
    }
    if (pool.hasWeekly !== false && (percent(pool.weeklyUsedPct) || percent(pool.weeklyRemainingPct))) {
      const usedPercent = percent(pool.weeklyUsedPct) ? pool.weeklyUsedPct : +(100 - pool.weeklyRemainingPct).toFixed(1);
      const resetsAt = isoToUnixSec(pool.weeklyResetTime);
      windows.push({ durationSeconds: 604800, usedPercent, ...(resetsAt ? { resetsAt } : {}) });
    }
    if (!windows.length) continue;
    const id = String(pool.poolKey || pool.family || pool.poolLabel || "antigravity").trim();
    const name = String(pool.poolLabel || pool.poolName || id).trim();
    const modelIds = Array.isArray(pool.models)
      ? pool.models.filter((item) => typeof item === "string" && item.trim()).slice(0, 12)
      : [];
    pools.push({ id, name, ...(modelIds.length ? { modelIds } : {}), windows });
  }
  return pools;
}

function mergePreservedLongWindows(fallbackPools, previousLive, nowMs) {
  const prevPools = previousLive?.quotaPools;
  if (!Array.isArray(fallbackPools) || !fallbackPools.length || !Array.isArray(prevPools) || !prevPools.length) {
    return fallbackPools;
  }
  const nowSec = Math.floor(nowMs / 1000);
  const prevObservedMs = Date.parse(previousLive.observedAt || "");
  const prevFreshEnough = Number.isFinite(prevObservedMs) && nowMs - prevObservedMs <= 6 * 3600 * 1000;
  const prevById = new Map(prevPools.map((pool) => [pool.id, pool]));

  return fallbackPools.map((pool) => {
    const hasLongWindow = Array.isArray(pool.windows) && pool.windows.some((w) => w.durationSeconds >= 86400);
    if (hasLongWindow) return pool;
    const prevPool = prevById.get(pool.id);
    const preserved = prevPool?.windows?.filter(
      (w) => w.durationSeconds >= 86400 && (w.resetsAt ? w.resetsAt > nowSec : prevFreshEnough)
    );
    if (!preserved?.length) return pool;
    const mergedWindows = [...pool.windows, ...preserved.map((w) => ({ ...w }))].sort(
      (a, b) => a.durationSeconds - b.durationSeconds
    );
    return { ...pool, windows: mergedWindows };
  });
}

export function antigravityAccount(optionsOrSnapshotFile) {
  const options = typeof optionsOrSnapshotFile === "string"
    ? { snapshotFile: optionsOrSnapshotFile }
    : (optionsOrSnapshotFile && typeof optionsOrSnapshotFile === "object" ? optionsOrSnapshotFile : {});
  const quotaClient = options.quotaClient ?? null;
  const snapshotFile = typeof options.snapshotFile === "string" && options.snapshotFile
    ? options.snapshotFile
    : undefined;
  const clock = typeof options.clock === "function" ? options.clock : Date.now;
  const freshTtlMs = options.freshTtlMs ?? 30_000;
  const degradedTtlMs = options.degradedTtlMs ?? 8_000;
  const failCooldownMs = options.failCooldownMs ?? 5_000;
  const summaryTimeoutMs = options.summaryTimeoutMs ?? 1_650;
  const cachedSummaryTimeoutMs = options.cachedSummaryTimeoutMs ?? 650;
  const statusTimeoutMs = options.statusTimeoutMs ?? 1_400;

  const primarySource = quotaClient ? "antigravity-ls" : "usage-monitor";
  const base = { accountRef: "antigravity:local", platform: "antigravity", source: primarySource };
  let lastLive;
  let freshUntil = 0;
  let failUntil = 0;
  let inFlight;

  let snapCache;
  let snapExpires = 0;

  async function loadExplicitSnapshot() {
    if (!snapshotFile) return null;
    const nowMs = clock();
    if (nowMs < snapExpires && snapCache !== undefined) return snapCache;
    try {
      const raw = JSON.parse((await readFile(snapshotFile, "utf8")).replace(/^\uFEFF/, ""));
      snapCache = raw && typeof raw === "object" ? raw : null;
      snapExpires = nowMs + 8_000;
      return snapCache;
    } catch {
      snapCache = null;
      snapExpires = nowMs + 5_000;
      return null;
    }
  }

  async function readFromExplicitSnapshot() {
    const snap = await loadExplicitSnapshot();
    const quotas = snap?.quotas;
    const nowMs = clock();
    if (!quotas || typeof quotas !== "object") return null;
    const fetchedMs = Number(quotas.meta?.fetchedAtMs || snap.updatedAtMs || 0);
    const observedAt = fetchedMs > 0 ? new Date(fetchedMs).toISOString() : new Date(nowMs).toISOString();
    const ageMs = fetchedMs > 0 ? Math.max(0, nowMs - fetchedMs) : 0;
    const isStale = quotas.meta?.isStale === true || quotas.meta?.refreshFailed === true || ageMs > 20 * 60 * 1000;
    const rawPools = Array.isArray(quotas.pools) && quotas.pools.length
      ? quotas.pools
      : (quotas.activePool ? [quotas.activePool] : []);
    const quotaPools = buildAntigravityPools(rawPools);
    if (!quotaPools.length) return null;
    return {
      accountRef: "antigravity:local",
      platform: "antigravity",
      source: "usage-monitor",
      accountAlias: "Antigravity",
      loginState: "signed_in",
      status: isStale ? "stale" : "available",
      observedAt,
      plan: { type: "AI 订阅" },
      quotaPools,
    };
  }

  async function fetchFromNativeLs() {
    if (!quotaClient?.endpoints || !quotaClient?.nativeRequest) return null;
    const endpoints = await quotaClient.endpoints().catch(() => []);
    if (!Array.isArray(endpoints) || !endpoints.length) return null;
    const ordered = [...endpoints].sort(
      (a, b) => (Number(b?.registeredAt) || 0) - (Number(a?.registeredAt) || 0)
    );

    for (const connection of ordered.slice(0, 2)) {
      const [summaryRes, statusRes] = await Promise.allSettled([
        quotaClient.nativeRequest(connection, "RetrieveUserQuotaSummary", { forceRefresh: true }, summaryTimeoutMs),
        quotaClient.nativeRequest(connection, "GetUserStatus", {}, statusTimeoutMs),
      ]);
      const nowMs = clock();
      let summary = summaryRes.status === "fulfilled" ? summaryRes.value : null;
      const userStatus = statusRes.status === "fulfilled" ? statusRes.value : null;
      let quotaPools = buildPoolsFromQuotaSummary(summary, nowMs);
      let fromSummary = quotaPools.length > 0;
      if (!fromSummary) {
        // When cloud forceRefresh times out, read Antigravity LS's local cached summary (keeps 5h + 7d weekly!).
        const cachedSummary = await quotaClient
          .nativeRequest(connection, "RetrieveUserQuotaSummary", { forceRefresh: false }, cachedSummaryTimeoutMs)
          .catch(() => null);
        const cachedPools = buildPoolsFromQuotaSummary(cachedSummary, clock());
        if (cachedPools.length) {
          quotaPools = cachedPools;
          fromSummary = true;
        }
      }
      if (!fromSummary) {
        quotaPools = mergePreservedLongWindows(buildPoolsFromUserStatus(userStatus, clock()), lastLive, clock());
      }
      if (!quotaPools.length) continue;
      return {
        live: {
          accountRef: "antigravity:local",
          platform: "antigravity",
          source: "antigravity-ls",
          accountAlias: "Antigravity",
          loginState: "signed_in",
          status: "available",
          observedAt: new Date(clock()).toISOString(),
          plan: { type: resolvePlanType(userStatus) },
          quotaPools,
        },
        degraded: !fromSummary,
      };
    }
    return null;
  }

  async function refreshNativeLs() {
    if (inFlight) return inFlight;
    inFlight = (async () => {
      const fetched = await fetchFromNativeLs();
      const nowMs = clock();
      if (fetched?.live) {
        lastLive = fetched.live;
        freshUntil = nowMs + (fetched.degraded ? degradedTtlMs : freshTtlMs);
        failUntil = 0;
        return fetched.live;
      }
      failUntil = nowMs + failCooldownMs;
      return null;
    })().finally(() => {
      inFlight = undefined;
    });
    return inFlight;
  }

  async function read() {
    const nowMs = clock();
    if (quotaClient) {
      if (lastLive && nowMs < freshUntil) return lastLive;
      if (nowMs >= failUntil) {
        const live = await refreshNativeLs();
        if (live) return live;
      }
      if (lastLive) return { ...lastLive, status: "stale" };
    }
    const explicit = await readFromExplicitSnapshot();
    if (explicit) return explicit;
    return { ...base, status: "unavailable", observedAt: new Date(clock()).toISOString() };
  }

  return { read };
}
