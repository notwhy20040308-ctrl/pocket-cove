import { monitorEventLoopDelay } from "node:perf_hooks";

const DEFAULT_RESOLUTION_MS = 20;
const DEFAULT_SAMPLE_INTERVAL_MS = 1000;
const DEFAULT_MAX_EVENT_LOOP_LAG_P99_MS = 2500;
const DEFAULT_MAX_RSS_MIB = 1536;
const DEFAULT_SUSTAINED_SAMPLES = 2;
const DEFAULT_RETRY_AFTER_SEC = 2;
const BYTES_PER_MIB = 1024 * 1024;

function round1(value) {
  return Math.round(value * 10) / 10;
}

function nsToMs(ns) {
  if (!Number.isFinite(ns) || ns <= 0) return 0;
  return round1(ns / 1e6);
}

function bytesToMiB(bytes) {
  if (!Number.isFinite(bytes) || bytes <= 0) return 0;
  return round1(bytes / BYTES_PER_MIB);
}

function nonNegMs(value) {
  return Number.isFinite(value) && value > 0 ? round1(value) : 0;
}

function envNumber(name, fallback) {
  const raw = process.env[name];
  if (raw === undefined || raw === "") return fallback;
  const parsed = Number(raw);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : fallback;
}

function envInt(name, fallback, min = 1) {
  const raw = process.env[name];
  if (raw === undefined || raw === "") return fallback;
  const parsed = Number.parseInt(raw, 10);
  return Number.isFinite(parsed) && parsed >= min ? parsed : fallback;
}

function envBool(name, fallback) {
  const raw = process.env[name];
  if (raw === undefined || raw === "") return fallback;
  const lower = raw.trim().toLowerCase();
  if (lower === "0" || lower === "false" || lower === "off") return false;
  if (lower === "1" || lower === "true" || lower === "on") return true;
  return fallback;
}

function normalizePath(pathname) {
  if (typeof pathname !== "string" || pathname.length === 0) return "";
  const q = pathname.indexOf("?");
  return q === -1 ? pathname : pathname.slice(0, q);
}

export function isExemptPath(pathname) {
  const path = normalizePath(pathname);
  if (!path) return false;
  if (
    path === "/api/health" ||
    path === "/api/runtime/v1/health" ||
    path === "/api/metrics" ||
    path === "/api/runtime/v1/metrics" ||
    path === "/api/app/v3/catalog" ||
    path.startsWith("/api/app/v3/catalog/") ||
    path === "/api/app/update" ||
    path.startsWith("/api/app/update/") ||
    path === "/api/app/updates" ||
    path.startsWith("/api/app/updates/") ||
    path === "/api/stream" ||
    path.startsWith("/api/stream/") ||
    path.endsWith("/stream") ||
    path.startsWith("/m/v1/stream/") ||
    path === "/__agent_pocket" ||
    path.startsWith("/__agent_pocket/")
  ) {
    return true;
  }
  return false;
}

function readMemorySnapshot(sampleMemory) {
  const mem = sampleMemory ? sampleMemory() : process.memoryUsage();
  const rssMiB = Number.isFinite(mem?.rssMiB) ? nonNegMs(mem.rssMiB) : bytesToMiB(mem?.rss);
  const heapUsedMiB = Number.isFinite(mem?.heapUsedMiB) ? nonNegMs(mem.heapUsedMiB) : bytesToMiB(mem?.heapUsed);
  return { rssMiB, heapUsedMiB };
}

export function createOverloadGuard(options = {}) {
  const enabled = options.enabled ?? envBool("AGENT_POCKET_OVERLOAD_ENABLED", true);
  const resolution = Number.isFinite(options.resolution) && options.resolution >= 1
    ? Math.floor(options.resolution)
    : DEFAULT_RESOLUTION_MS;
  const sampleIntervalMs = Number.isFinite(options.sampleIntervalMs) && options.sampleIntervalMs >= 0
    ? options.sampleIntervalMs
    : envNumber("AGENT_POCKET_OVERLOAD_SAMPLE_MS", DEFAULT_SAMPLE_INTERVAL_MS);
  const maxEventLoopLagP99Ms = Number.isFinite(options.maxEventLoopLagP99Ms) && options.maxEventLoopLagP99Ms > 0
    ? options.maxEventLoopLagP99Ms
    : envNumber("AGENT_POCKET_OVERLOAD_MAX_LAG_P99_MS", DEFAULT_MAX_EVENT_LOOP_LAG_P99_MS);
  const maxRssMiB = Number.isFinite(options.maxRssMiB) && options.maxRssMiB > 0
    ? options.maxRssMiB
    : envNumber("AGENT_POCKET_OVERLOAD_MAX_RSS_MIB", DEFAULT_MAX_RSS_MIB);
  const sustainedSamples = Number.isFinite(options.sustainedSamples) && options.sustainedSamples >= 1
    ? Math.floor(options.sustainedSamples)
    : envInt("AGENT_POCKET_OVERLOAD_SUSTAINED_SAMPLES", DEFAULT_SUSTAINED_SAMPLES, 1);
  const retryAfterSec = Number.isFinite(options.retryAfterSec) && options.retryAfterSec >= 1
    ? Math.floor(options.retryAfterSec)
    : envInt("AGENT_POCKET_OVERLOAD_RETRY_AFTER_SEC", DEFAULT_RETRY_AFTER_SEC, 1);
  const sampleLoop = typeof options.sampleLoop === "function" ? options.sampleLoop : null;
  const sampleMemory = typeof options.sampleMemory === "function" ? options.sampleMemory : null;

  let histogram = null;
  if (!sampleLoop) {
    try {
      histogram = monitorEventLoopDelay({ resolution });
      histogram.enable();
    } catch {
      histogram = null;
    }
  }

  const initialMem = readMemorySnapshot(sampleMemory);
  let eventLoopLagP99Ms = 0;
  let eventLoopLagMeanMs = 0;
  let eventLoopLagMaxMs = 0;
  let rssMiB = initialMem.rssMiB;
  let heapUsedMiB = initialMem.heapUsedMiB;
  let hasSampled = false;
  let consecutiveBreaches = 0;
  let overloaded = false;
  let reason = null;
  let shedCount = 0;
  let stopped = false;

  function sample() {
    if (stopped) return snapshot();
    const mem = readMemorySnapshot(sampleMemory);
    rssMiB = mem.rssMiB;
    heapUsedMiB = mem.heapUsedMiB;

    if (sampleLoop) {
      const loop = sampleLoop() ?? {};
      eventLoopLagP99Ms = nonNegMs(loop.p99Ms);
      eventLoopLagMeanMs = nonNegMs(loop.meanMs);
      eventLoopLagMaxMs = nonNegMs(loop.maxMs);
    } else if (histogram) {
      if (histogram.count > 0) {
        eventLoopLagP99Ms = nsToMs(histogram.percentile(99));
        eventLoopLagMeanMs = nsToMs(histogram.mean);
        eventLoopLagMaxMs = nsToMs(histogram.max);
        histogram.reset();
      } else {
        eventLoopLagP99Ms = 0;
        eventLoopLagMeanMs = 0;
        eventLoopLagMaxMs = 0;
      }
    }
    hasSampled = true;

    if (!enabled) {
      consecutiveBreaches = 0;
      overloaded = false;
      reason = null;
      return snapshot();
    }

    const lagBreached = eventLoopLagP99Ms >= maxEventLoopLagP99Ms;
    const rssBreached = rssMiB >= maxRssMiB;
    if (lagBreached || rssBreached) {
      consecutiveBreaches += 1;
      if (consecutiveBreaches >= sustainedSamples) {
        overloaded = true;
        reason = lagBreached && rssBreached
          ? "event_loop_lag+high_rss"
          : lagBreached
            ? "event_loop_lag"
            : "high_rss";
      }
    } else {
      consecutiveBreaches = 0;
      overloaded = false;
      reason = null;
    }
    return snapshot();
  }

  let timer = null;
  if (sampleIntervalMs > 0) {
    timer = setInterval(sample, sampleIntervalMs);
    timer.unref();
  }

  function snapshot() {
    let p99 = eventLoopLagP99Ms;
    let mean = eventLoopLagMeanMs;
    let max = eventLoopLagMaxMs;
    if (!hasSampled && !stopped && histogram && histogram.count > 0) {
      p99 = nsToMs(histogram.percentile(99));
      mean = nsToMs(histogram.mean);
      max = nsToMs(histogram.max);
    }
    return {
      eventLoopLagP99Ms: p99,
      eventLoopLagMeanMs: mean,
      eventLoopLagMaxMs: max,
      rssMiB,
      heapUsedMiB,
      overloaded,
      reason,
      shedCount,
    };
  }

  function shouldShed(pathname) {
    if (!enabled || !overloaded) return false;
    return !isExemptPath(pathname);
  }

  function checkRequest(req, pathname) {
    const target = typeof pathname === "string"
      ? pathname
      : typeof req === "string"
        ? req
        : (req?.url ?? "");
    if (!shouldShed(target)) return { shed: false };
    shedCount += 1;
    return {
      shed: true,
      status: 503,
      retryAfterSec,
      reason,
    };
  }

  function stop() {
    if (stopped) return;
    stopped = true;
    if (timer) {
      clearInterval(timer);
      timer = null;
    }
    if (histogram) {
      try {
        histogram.disable();
      } catch { /* ignore already-disabled monitor */ }
      histogram = null;
    }
  }

  return {
    isExemptPath,
    shouldShed,
    checkRequest,
    sample,
    snapshot,
    stop,
  };
}
