import { AsyncLocalStorage } from "node:async_hooks";
import { subscribe } from "node:diagnostics_channel";
import { performance } from "node:perf_hooks";

// One clock for concurrent HTTP requests. The measured scheduling gap overlaps
// I/O and other stages; it is not time attributable to one specific handler.
const context = new AsyncLocalStorage();
const active = new Set();
let ticker, lastTick;
const interval = 20;
const round = n => Math.round(n * 10) / 10;

// Match outbound fetches to the initiating request even on reused sockets.
// Keep neither the URL nor the response. Concurrent waits can overlap.
const upstream = new WeakMap();
subscribe("undici:request:create", ({ request }) => {
  const trace = context.getStore();
  if (active.has(trace)) upstream.set(request, { trace, start: performance.now() });
});
function headersOrError({ request }) {
  const probe = upstream.get(request);
  if (!probe) return;
  upstream.delete(request);
  const { phases } = probe.trace;
  phases.upstreamHeadersMax = Math.max(phases.upstreamHeadersMax ?? 0, performance.now() - probe.start);
}
subscribe("undici:request:headers", headersOrError);
subscribe("undici:request:error", headersOrError);

export function measureWorker(work) {
  const phasesMs = Object.create(null);
  return context.run({ phases: phasesMs, detached: true }, async () => ({ value: await work(), phasesMs }));
}

export function receiveWorkerPhases() {
  const trace = context.getStore();
  return phases => {
    if (!active.has(trace)) return;
    for (const [name, ms] of Object.entries(phases ?? {})) {
      const key = "worker." + name + "Max";
      trace.phases[key] = Math.max(trace.phases[key] ?? 0, ms);
    }
  };
}

function tick() {
  const now = performance.now();
  for (const trace of active) trace.sample(now);
  lastTick = now;
}

export function traceRequest(res, handle) {
  const start = performance.now();
  const phases = Object.create(null);
  let maxGap = 0;
  const trace = {
    phases,
    sample(now) {
      maxGap = Math.max(maxGap, now - Math.max(start, lastTick) - interval);
    },
    result() {
      trace.sample(performance.now());
      return { phasesMs: Object.fromEntries(Object.entries(phases).map(([k,v]) => [k,round(v)])),
        loopDelayMaxMs: round(maxGap) };
    },
    stop() {
      if (active.delete(trace) && !active.size) {
        clearInterval(ticker);
        ticker = undefined;
      }
    },
  };
  if (!ticker) {
    lastTick = start;
    ticker = setInterval(tick, interval).unref();
  }
  active.add(trace);
  res.once("close", trace.stop);
  res.once("finish", trace.stop);
  return context.run(trace, handle, trace);
}

// Keep the synchronous return contract of SQLite and JSON operations.
export function timed(name, work) {
  const trace = context.getStore();
  if (!trace || (!trace.detached && !active.has(trace))) return work();
  const start = performance.now();
  const finish = () => {
    // Multiple children may run at once. Record the longest single span.
    trace.phases[name] = Math.max(trace.phases[name] ?? 0, performance.now() - start);
  };
  let result;
  try { result = work(); }
  catch (error) { finish(); throw error; }
  if (result?.then instanceof Function) return Promise.resolve(result).finally(finish);
  finish();
  return result;
}
