import { Worker } from "node:worker_threads";
import { json as respondJson, jsonBytes } from "../http/json-response.mjs";
import { createUsageRecapService, normalizeRecapQuery } from "./store.mjs";

const maxReadKeys = 12;
const recapCacheTtl = 500;
const readTimeout = 45_000;

function recapUnavailable() {
  return Object.assign(new Error("趣味用量回顾暂时不可用"), { status: 503, code: "USAGE_RECAP_FAILED" });
}

function workerService({ disableTimers = false, workerEntry, sourceConfig, platforms, captureRecap }) {
  let worker, closing, nextId = 0;
  const pending = new Map();
  function start() {
    if (worker || closing) return;
    const active = new Worker(workerEntry, {
      workerData: { config: sourceConfig, disableTimers, platforms, captureRecap:!!captureRecap },
    });
    worker = active;
    function failed() {
      if (worker !== active) return;
      worker = undefined;
      for (const { reject, timer } of pending.values()) {
        clearTimeout(timer);
        reject(recapUnavailable());
      }
      pending.clear();
    }
    active.on("error", failed);
    active.on("exit", failed);
    active.on("message", ({ id, result, error, recap, platform, zone }) => {
      if (recap) {
        if (worker === active && !closing) captureRecap?.(platform, zone, recap);
        return;
      }
      const entry = pending.get(id);
      if (!entry) return;
      pending.delete(id);
      clearTimeout(entry.timer);
      if (error) entry.reject(Object.assign(new Error(error.message), error));
      else entry.resolve(result);
      if (!pending.size && !closing) active.unref();
    });
    active.unref();
  }

  function read(request, timeout) {
    if (closing) return Promise.reject(recapUnavailable());
    start();
    const active = worker;
    const id = ++nextId;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        pending.delete(id);
        reject(recapUnavailable());
        if (!pending.size && !closing) active.unref();
      }, timeout);
      pending.set(id, { resolve, reject, timer });
      active.ref();
      active.postMessage({ id, request });
    });
  }

  function stop() {
    return closing ??= worker ? new Promise((resolve) => {
      const active = worker;
      const timer = setTimeout(() => void active.terminate(), 2500);
      active.once("exit", () => {
        clearTimeout(timer);
        resolve();
      });
      active.ref();
      active.postMessage({ stop: true });
    }) : Promise.resolve();
  }

  return { start, read, stop };
}

// Mounted as a mobile extension after the gateway authenticates the request.
export function usageRecapRoutes(config, options = {}) {
  const service = options.collectDayEvents || options.collectRangeEvents
    ? createUsageRecapService(config, options)
    : workerService(options);
  service.start();

  let closed = false;
  const inFlight = new Map();
  const cached = new Map();

  function evict(key) {
    clearTimeout(cached.get(key)?.timer);
    cached.delete(key);
  }

  async function read(query) {
    if (closed) throw recapUnavailable();
    const key = JSON.stringify([query.period, query.key]);
    const active = inFlight.get(key);
    if (active && (!query.refresh || active.refresh)) return active.result;
    const hit = cached.get(key);
    if (!query.refresh && hit && hit.expiresAt > performance.now()) return hit.value;
    if (!active && inFlight.size >= maxReadKeys) throw recapUnavailable();
    if (query.refresh) evict(key);

    const deadline = performance.now() + readTimeout;
    const flight = {
      refresh: query.refresh,
      result: Promise.resolve().then(async () => {
        // Serialize a forced refresh after the ordinary read within the same timeout budget.
        if (active) await active.result.catch(() => {});
        const remaining = deadline - performance.now();
        if (closed || remaining <= 0) throw recapUnavailable();
        const { payload, etag } = await service.read(query, remaining);
        const value = { body: Buffer.from(JSON.stringify(payload)), etag };
        if (!closed && inFlight.get(key) === flight) {
          evict(key);
          if (cached.size >= maxReadKeys) evict(cached.keys().next().value);
          const timer = setTimeout(() => evict(key), recapCacheTtl);
          timer.unref();
          cached.set(key, { value, timer, expiresAt: performance.now() + recapCacheTtl });
        }
        return value;
      }).finally(() => {
        if (inFlight.get(key) === flight) inFlight.delete(key);
      }),
    };
    inFlight.set(key, flight);
    return flight.result;
  }

  async function handle(req, res, url) {
    if (req.method !== "GET" || url.pathname !== "/api/timeline" || url.searchParams.get("view") !== "usage-recap") {
      return false;
    }
    const period = url.searchParams.get("period") ?? "day";
    const key = url.searchParams.get("key") ?? "";
    const refresh = ["1", "true"].includes(url.searchParams.get("refresh"));
    try {
      const { body, etag } = await read(normalizeRecapQuery({ period, key, refresh }));
      jsonBytes(res, 200, body, { validator: etag, conditional: !refresh });
    } catch (error) {
      const status = Number.isInteger(error?.status) ? error.status : 500;
      respondJson(res, status, {
        error: error?.code ?? "USAGE_RECAP_FAILED",
        message: error?.status ? error.message : "趣味用量回顾暂时不可用",
      });
    }
    return true;
  }

  return {
    handle,
    close() {
      closed = true;
      for (const key of cached.keys()) evict(key);
      return service.stop();
    },
  };
}
