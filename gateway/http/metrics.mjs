import { appendFile, stat, truncate } from "node:fs/promises";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { monitorEventLoopDelay } from "node:perf_hooks";

const SLOW_REQUEST_MS = 800;
const LAG_ALERT_MS = 250;
const RSS_ALERT_MB = 450;
const MAX_ALERT_LOG_BYTES = 2 * 1024 * 1024;

export function createMetrics(windowMs, { stateDir } = {}) {
  const durations = new Float64Array(512);
  let sampled = 0;
  let count = 0;
  let errorCount = 0;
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

  const mb = (n) => Math.round(n / (1024 * 1024) * 10) / 10;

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
    if (loopMonitor) {
      lastLagP99Ms = Math.round(loopMonitor.percentile(99) / 1e6 * 10) / 10;
      lastLagMaxMs = Math.round(loopMonitor.max / 1e6 * 10) / 10;
      loopMonitor.reset();
    }
    if (lastLagMaxMs >= LAG_ALERT_MS || rssMb >= RSS_ALERT_MB) {
      recordAlert({
        at: new Date().toISOString(),
        kind: lastLagMaxMs >= LAG_ALERT_MS ? "event_loop_lag" : "high_rss",
        cpuPct: lastCpuPct,
        rssMb,
        eventLoopP99Ms: lastLagP99Ms,
        eventLoopMaxMs: lastLagMaxMs,
      });
    }
  }

  const watchdogTimer = setInterval(sampleWatchdog, 10_000);
  watchdogTimer.unref();

  function readIsolation() {
    if (!isolationFile) return null;
    try {
      const parsed = JSON.parse(readFileSync(isolationFile, "utf8"));
      return parsed?.pid === process.pid ? parsed : null;
    } catch {
      return null;
    }
  }

  return {
    request(ms, failed, meta) {
      durations[sampled++ % durations.length] = ms;
      count++;
      if (failed) errorCount++;
      if (ms >= SLOW_REQUEST_MS && meta?.path) {
        recordAlert({
          at: new Date().toISOString(),
          kind: "slow_request",
          method: meta.method ?? "GET",
          path: String(meta.path).slice(0, 160),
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
    snapshot(active) {
      const memory = process.memoryUsage();
      const samples = durations.slice(0, Math.min(sampled, durations.length)).sort();
      return {
        ok: true, time: new Date().toISOString(), uptimeSec: Math.floor(process.uptime()),
        memory: { rssMb: mb(memory.rss), heapUsedMb: mb(memory.heapUsed) },
        http: {
          totalRequests: count,
          avgLatencyMs: samples.length ? Math.round(samples.reduce((sum, n) => sum + n, 0) / samples.length) : null,
          p95LatencyMs: samples.length ? Math.round(samples[Math.ceil(samples.length * .95) - 1]) : null,
          errorCount,
        },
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
          isolation: readIsolation(),
        },
      };
    },
    close() {
      clearInterval(watchdogTimer);
      loopMonitor?.disable();
    },
  };
}
