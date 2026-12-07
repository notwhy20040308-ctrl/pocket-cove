import { Worker } from "node:worker_threads";
import { json as respondJson } from "../http/json-response.mjs";
import { sameSecret } from "../shared/common.mjs";
import { createUsageRecapService } from "./store.mjs";

const maxPendingReads = 12;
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

  function read(request) {
    if (closing || pending.size >= maxPendingReads) return Promise.reject(recapUnavailable());
    start();
    const active = worker;
    const id = ++nextId;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        pending.delete(id);
        reject(recapUnavailable());
        if (!pending.size && !closing) active.unref();
      }, readTimeout);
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

export function usageRecapRoutes(config, options = {}) {
  const service = options.collectDayEvents || options.collectRangeEvents
    ? createUsageRecapService(config, options)
    : workerService(options);
  service.start();

  async function handle(req, res, url) {
    if (req.method !== "GET" || url.pathname !== "/api/timeline" || url.searchParams.get("view") !== "usage-recap") {
      return false;
    }
    if (!options.authenticatedByGateway && !sameSecret(req.headers["x-pocket-app-key"], config.appKey)) {
      respondJson(res, 401, { error: "AUTH_REQUIRED", message: "需要 AgentPocket App Key" });
      return true;
    }
    const period = url.searchParams.get("period") ?? "day";
    const key = url.searchParams.get("key") ?? "";
    const refresh = ["1", "true"].includes(url.searchParams.get("refresh"));
    try {
      const { payload, etag } = await service.read({ period, key, refresh });
      respondJson(res, 200, payload, { validator: etag, conditional: !refresh });
    } catch (error) {
      const status = Number.isInteger(error?.status) ? error.status : 500;
      respondJson(res, status, {
        error: error?.code ?? "USAGE_RECAP_FAILED",
        message: error?.status ? error.message : "趣味用量回顾暂时不可用",
      });
    }
    return true;
  }

  return { handle, close: service.stop };
}
