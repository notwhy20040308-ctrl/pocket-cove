import { appendFile, readFile, stat, truncate } from "node:fs/promises";
import { requestStats } from "./request-stats.mjs";
import { join } from "node:path";
import { monitorEventLoopDelay } from "node:perf_hooks";
import { isMainThread } from "node:worker_threads";

// RSS covers the process. heapUsed, external and arrayBuffers belong to a
// single isolate. Observe from module load: some workers start in assemble()
// before createMetrics runs. Never await a busy worker on the HTTP path.
const workers = new Map();
const mib = n => Math.round(n / 1048576 * 10) / 10;
function sampleThread(worker, entry) {
  if (entry.pending || typeof worker.getHeapStatistics !== "function") return;
  entry.pending = true;
  worker.getHeapStatistics().then(stats => {
    entry.sample = {
      threadId:worker.threadId, sampledAt:Date.now(),
      heapUsedMb:mib(stats.used_heap_size), heapTotalMb:mib(stats.total_heap_size),
      physicalHeapMb:mib(stats.total_physical_size), externalMb:mib(stats.external_memory),
    };
  }).catch(() => { /* Worker stopped while the sample was queued. */ })
    .finally(() => { entry.pending = false; });
}
if (isMainThread) process.on("worker", worker => {
  const entry = {};
  workers.set(worker, entry);
  worker.once("exit", () => workers.delete(worker));
  worker.once("online", () => sampleThread(worker, entry));
});

function workerMemory() {
  const threads = [];
  for (const [worker, entry] of workers) {
    if (entry.sample) threads.push(entry.sample);
    if (Date.now() - (entry.sample?.sampledAt ?? 0) >= 5000) sampleThread(worker, entry);
  }
  const total = key => Math.round(threads.reduce((sum,w) => sum+w[key],0)*10)/10;
  return { workerCount:workers.size, workerHeapUsedMb:total("heapUsedMb"),
    workerPhysicalHeapMb:total("physicalHeapMb"), workerExternalMb:total("externalMb"), threads };
}

const SLOW_REQUEST_MS = 800;
const LAG_ALERT_MS = 250;
const RSS_ALERT_MB = 450;
const MAX_ALERT_LOG_BYTES = 2 * 1024 * 1024;

export function createMetrics(windowMs, { stateDir } = {}) {
  const requests = requestStats();
  let totalOpened = 0;
  let knownTtfb = 0, ttfbSum = 0;
  let measuredRate = 0, rateSum = 0;
  let backpressureEvents = 0;
  let droppedFrames = 0;

  // Real-time event-loop, CPU, RSS, and slow-route watchdog (0 external deps, unref'd 10s sample).
  const recentAlerts = [];
  let alertCount = 0;
  let lastCpu = process.cpuUsage();
  let lastWall = performance.now();
  let lastCpuPct = 0;
  let lastLagP99Ms = 0;
  let lastLagMaxMs = 0;
  const alertLogFile = stateDir ? join(stateDir, "perf-watchdog.jsonl") : null;
  const isolationFile = stateDir ? join(stateDir, "isolation.json") : null;

  let loopMonitor;
  try {
    loopMonitor = monitorEventLoopDelay({ resolution: 20 });
    loopMonitor.enable();
  } catch { /* Non-fatal if perf_hooks monitor is unavailable. */ }

  const mb = mib;

  let logPending = false;
  const backlog = [];
  async function flushAlerts() {
    logPending = true;
    try {
      while (backlog.length) {
        const batch = backlog.splice(0);
        try {
          const info = await stat(alertLogFile).catch(() => null);
          if (info?.size >= MAX_ALERT_LOG_BYTES) await truncate(alertLogFile, 0);
          await appendFile(alertLogFile, batch.map(row => JSON.stringify(row) + "\n").join(""), "utf8");
        } catch { /* Diagnostic writes must not disrupt requests. */ }
      }
    } finally { logPending = false; }
  }
  function recordAlert(alert) {
    alertCount++;
    recentAlerts.push(alert);
    if (recentAlerts.length > 20) recentAlerts.shift();
    if (!alertLogFile) return;
    // A stalled append can overlap the stall alert itself. Preserve the
    // longest loop delay even when a burst of slow requests arrives with it.
    if (backlog.length >= 20) {
      const least = backlog.reduce((a, b) =>
        (a.eventLoopMaxMs ?? 0) <= (b.eventLoopMaxMs ?? 0) ? a : b);
      if ((alert.eventLoopMaxMs ?? 0) < (least.eventLoopMaxMs ?? 0)) return;
      backlog.splice(backlog.indexOf(least), 1);
    }
    backlog.push(alert);
    if (!logPending) void flushAlerts();
  }

  function sampleWatchdog() {
    const nowWall = performance.now();
    const dtMs = Math.max(1, nowWall - lastWall);
    const deltaCpu = process.cpuUsage(lastCpu);
    lastCpu = process.cpuUsage();
    lastWall = nowWall;
    lastCpuPct = Math.round(((deltaCpu.user + deltaCpu.system) / 1000 / dtMs) * 1000) / 10;
    const rssMb = mb(process.memoryUsage.rss());
    const workerStats = workerMemory();
    if (loopMonitor) {
      lastLagP99Ms = Math.round(loopMonitor.percentile(99) / 1e6 * 10) / 10;
      lastLagMaxMs = Math.round(loopMonitor.max / 1e6 * 10) / 10;
      loopMonitor.reset();
    }
    if (lastLagMaxMs >= LAG_ALERT_MS || rssMb >= RSS_ALERT_MB) {
      const {heapUsed, heapTotal, external, arrayBuffers} = process.memoryUsage();
      recordAlert({
        at: new Date().toISOString(),
        kind: lastLagMaxMs >= LAG_ALERT_MS ? "event_loop_lag" : "high_rss",
        cpuPct: lastCpuPct,
        rssMb,
        heapUsedMb:mb(heapUsed), heapTotalMb:mb(heapTotal), externalMb:mb(external), arrayBuffersMb:mb(arrayBuffers),
        ...workerStats,
        eventLoopP99Ms: lastLagP99Ms,
        eventLoopMaxMs: lastLagMaxMs,
      });
    }
  }

  const watchdogTimer = setInterval(sampleWatchdog, 10_000);
  watchdogTimer.unref();

  async function readIsolation() {
    if (!isolationFile) return null;
    try {
      const parsed = JSON.parse(await readFile(isolationFile, "utf8"));
      return parsed?.pid === process.pid ? parsed : null;
    } catch {
      return null;
    }
  }

  return {
    readIsolation,
    request(ms, failed, meta) {
      const sample = requests.add(ms, failed, meta);
      if (ms >= SLOW_REQUEST_MS && meta?.path && sample.kind!=="long_poll") {
        recordAlert({
          at: new Date().toISOString(),
          kind: "slow_request",
          method:sample.method, path:sample.path, view:sample.view,
          phasesMs:sample.phasesMs, loopDelayMaxMs:sample.loopDelayMaxMs,
          status: meta.status ?? 0,
          ms: Math.round(ms),
          rssMb: mb(process.memoryUsage.rss()),
        });
      }
    },
    opened() { totalOpened++; },
    pressured() { backpressureEvents++; },
    dropped() { droppedFrames++; },
    observed(ttfbMs, charsPerSec) {
      if (ttfbMs !== null) {
        knownTtfb++;
        ttfbSum += ttfbMs;
      }
      if (charsPerSec !== null) {
        measuredRate++;
        rateSum += charsPerSec;
      }
    },
    rss() { return mb(process.memoryUsage.rss()); },
    snapshot(active, isolation=null) {
      const memory = process.memoryUsage();
      return {
        ok: true, time: new Date().toISOString(), uptimeSec: Math.floor(process.uptime()),
        memory: { rssMb: mb(memory.rss), heapUsedMb: mb(memory.heapUsed),
          heapTotalMb:mb(memory.heapTotal), ...workerMemory(),
          externalMb:mb(memory.external), arrayBuffersMb:mb(memory.arrayBuffers) },
        http: requests.snapshot(),
        streams: {
          active, totalOpened,
          avgTtfbMs: knownTtfb ? Math.round(ttfbSum / knownTtfb) : null,
          avgCharsPerSec: measuredRate ? Math.round(rateSum / measuredRate * 10) / 10 : null,
          coalesceWindowMs: windowMs, droppedFrames, backpressureEvents,
        },
        watchdog: {
          cpuPct: lastCpuPct,
          eventLoopP99Ms: lastLagP99Ms,
          eventLoopMaxMs: lastLagMaxMs,
          alertCount,
          recentAlerts: recentAlerts.slice(-10),
          isolation,
        },
      };
    },
    close() {
      clearInterval(watchdogTimer);
      loopMonitor?.disable();
    },
  };
}
