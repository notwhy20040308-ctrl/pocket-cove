import { Worker } from "node:worker_threads";
import { HttpError } from "../shared/common.mjs";

const maxPending = 32;

export function performanceReportClient(stateDir) {
  const pending = [];
  let worker, closing;

  function start() {
    const thread = new Worker(new URL("./performance-report-worker.mjs", import.meta.url), {
      workerData: { stateDir },
    });
    thread.on("message", ({ result, failure }) => {
      const request = pending.shift();
      if (!pending.length && !closing) thread.unref();
      if (!failure) request.resolve(result);
      else if (failure.status) request.reject(new HttpError(failure.status, failure.code, failure.message));
      else request.reject(new Error(failure.message));
    });
    thread.on("error", error => console.warn("Performance report worker", error.message));
    thread.once("exit", code => {
      worker = undefined;
      const error = new Error("Performance report worker exited with code " + code);
      for (const request of pending.splice(0)) request.reject(error);
      closing?.resolve();
    });
    thread.unref();
    return thread;
  }

  worker = start();
  return {
    async accept(raw) {
      if (closing || pending.length >= maxPending) {
        throw new HttpError(503, "ADAPTER_UNAVAILABLE", "性能报告存储暂不可用");
      }
      worker ??= start();
      worker.postMessage(raw);
      worker.ref();
      const request = Promise.withResolvers();
      pending.push(request);
      return request.promise;
    },
    close() {
      if (!closing) {
        closing = Promise.withResolvers();
        if (worker) {
          worker.ref();
          worker.postMessage(null);
        } else closing.resolve();
      }
      return closing.promise;
    },
  };
}
