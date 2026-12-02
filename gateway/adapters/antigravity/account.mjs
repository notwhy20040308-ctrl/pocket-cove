import { readFile } from "node:fs/promises";
import { homedir } from "node:os";
import { join } from "node:path";
import { now } from "../../shared/common.mjs";
import { isoToUnixSec } from "../shared/usage-time.mjs";

const percent = (value) => Number.isFinite(value) && value >= 0 && value <= 100;

export function defaultAntigravityUsageFile() {
  return join(homedir(), ".gemini", "antigravity", "sidecar_data", "usage-monitor", "panel", "data", "cli-status-snapshot.json");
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

export function antigravityAccount(snapshotFile = defaultAntigravityUsageFile()) {
  const source = "usage-monitor";
  const base = { accountRef: "antigravity:local", platform: "antigravity", source };
  let cache, expires = 0;

  async function loadSnapshot() {
    if (Date.now() < expires && cache !== undefined) return cache;
    try {
      const raw = JSON.parse((await readFile(snapshotFile, "utf8")).replace(/^\uFEFF/, ""));
      cache = raw && typeof raw === "object" ? raw : null;
      expires = Date.now() + 8000;
      return cache;
    } catch {
      cache = null;
      expires = Date.now() + 5000;
      return null;
    }
  }

  async function read() {
    const snap = await loadSnapshot();
    const quotas = snap?.quotas;
    if (!quotas || typeof quotas !== "object") {
      return { ...base, status: "unavailable", observedAt: now() };
    }
    const fetchedMs = Number(quotas.meta?.fetchedAtMs || snap.updatedAtMs || 0);
    const observedAt = fetchedMs > 0 ? new Date(fetchedMs).toISOString() : now();
    const ageMs = fetchedMs > 0 ? Math.max(0, Date.now() - fetchedMs) : 0;
    const isStale = quotas.meta?.isStale === true || quotas.meta?.refreshFailed === true || ageMs > 20 * 60 * 1000;
    const rawPools = Array.isArray(quotas.pools) && quotas.pools.length
      ? quotas.pools
      : (quotas.activePool ? [quotas.activePool] : []);
    const quotaPools = buildAntigravityPools(rawPools);
    const status = !quotaPools.length
      ? "unavailable"
      : (isStale ? "stale" : "available");
    return {
      ...base,
      accountAlias: "Antigravity",
      loginState: "signed_in",
      status,
      observedAt,
      plan: { type: "AI 订阅" },
      quotaPools,
    };
  }

  return { read };
}
