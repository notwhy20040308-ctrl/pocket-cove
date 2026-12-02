export function createMetrics(windowMs) {
  const durations = new Float64Array(512);
  let sampled = 0;
  let count = 0;
  let errorCount = 0;
  let totalOpened = 0;
  let knownTtfb = 0, ttfbSum = 0;
  let measuredRate = 0, rateSum = 0;
  let backpressureEvents = 0;
  let droppedFrames = 0;

  const mb = (n) => Math.round(n / (1024 * 1024) * 10) / 10;
  return {
    request(ms, failed) {
      durations[sampled++ % durations.length] = ms;
      count++;
      if (failed) errorCount++;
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
      return { ok:true, time:new Date().toISOString(), uptimeSec:Math.floor(process.uptime()),
        memory:{ rssMb:mb(memory.rss), heapUsedMb:mb(memory.heapUsed) },
        http:{ totalRequests:count, avgLatencyMs:samples.length ?
          Math.round(samples.reduce((sum, n) => sum + n, 0) / samples.length) : null,
          p95LatencyMs:samples.length ? Math.round(samples[Math.ceil(samples.length * .95)-1]) : null,
          errorCount },
        streams:{ active, totalOpened, avgTtfbMs:knownTtfb ? Math.round(ttfbSum / knownTtfb) : null,
          avgCharsPerSec:measuredRate ? Math.round(rateSum / measuredRate * 10) / 10 : null,
          coalesceWindowMs:windowMs, droppedFrames, backpressureEvents } };
    },
  };
}
