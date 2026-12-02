import { parentPort, workerData } from "node:worker_threads";
import { createRecapSources } from "../adapters/recap-sources.mjs";
import { createUsageRecapService } from "../recap/store.mjs";

const { config, disableTimers, platforms } = workerData;
const registry = await createRecapSources(config, platforms);
const service = createUsageRecapService(config, { registry, disableTimers });
const reads = new Set();
let closing = false;
service.start();

async function read(id, request) {
  try {
    parentPort.postMessage({ id, result: await service.read(request) });
  } catch (error) {
    parentPort.postMessage({ id, error: error?.code === "INVALID_RECAP_KEY"
      ? { status: 400, code: error.code, message: error.message }
      : { status: 503, code: "USAGE_RECAP_FAILED", message: "趣味用量回顾暂时不可用" } });
  }
}

parentPort.on("message", async ({ id, request, stop }) => {
  if (closing) return;
  if (stop) {
    closing = true;
    await Promise.allSettled([service.stop(), ...reads]);
    await registry.close();
    parentPort.close();
    return;
  }
  const pending = read(id, request);
  reads.add(pending);
  try { await pending; } finally { reads.delete(pending); }
});
