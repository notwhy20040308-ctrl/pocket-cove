import { parentPort, workerData } from "node:worker_threads";
import { stat } from "node:fs/promises";
import { sessionProjector } from "./telemetry.mjs";
import { createAntigravityUsage } from "./usage.mjs";
import { AsyncLocalStorage } from "node:async_hooks";
import { measureWorker } from "../../runtime/request-timing.mjs";

// The host resolves the native paths. A scan and its family share the
// receipts connection. No raw SQLite rows are posted to the HTTP thread.
const current = new AsyncLocalStorage();
const trajectories = {
  nativeStats() {
    const file = current.getStore();
    if (!file) return [];
    return Promise.all([file, file + "-wal"].map(name => stat(name).catch(() => undefined)));
  },
  resolveNative: async () => current.getStore(),
};
const usage = createAntigravityUsage(workerData,trajectories);
const read = sessionProjector({ ...workerData, transientProjection: true }, trajectories, usage);
const catalogs = new Map();
let running = 0;
parentPort.on("message", async job => {
  if (job.stop) {
    usage.close();
    parentPort.close();
    return;
  }
  const { seq,id,path,identity,entry,info,withCatalog } = job;
  if (job.labels) {
    catalogs.get(seq)?.(job.labels);
    return;
  }
  const catalog = withCatalog ? () => new Promise(resolve => {
    catalogs.set(seq,resolve);
    parentPort.postMessage({seq,catalog:true});
  }) : undefined;
  running++;
  let reply;
  try {
    const cache = entry ? {entries:{[id]:entry},info} : undefined;
    const pages = job.pages ?? {};
    const initial = pages.steps;
    const result = await measureWorker(() => current.run(path, read, id, cache, identity, catalog, job.modelOnly, pages));
    reply = { seq, ...result, pages:pages.steps !== initial ? pages : undefined };
  } catch (error) {
    reply = { seq, error: error.code || "SNAPSHOT_UNAVAILABLE" };
  } finally {
    catalogs.delete(seq);
    // A synchronous host close can follow the final reply immediately.
    // Release WAL/SHM handles before acknowledging the batch on Windows.
    if (--running === 0) usage.close();
  }
  parentPort.postMessage(reply);
});
