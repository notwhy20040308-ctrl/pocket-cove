import { parentPort, workerData } from "node:worker_threads";
import { createRecapSources } from "../adapters/recap-sources.mjs";
import { createUsageRecapService } from "../recap/store.mjs";

import { indexedUsageReads } from "../storage/gateway-index/served-usage.mjs";

const { config, disableTimers, platforms } = workerData;
const registry = await createRecapSources(config, platforms);
const indexedUsage=indexedUsageReads(config);
if (workerData.captureRecap && config.usageIndexMode !== "legacy") {
  indexedUsage.captureRecap = (platform, zone, recap) => parentPort.postMessage({platform, zone, recap});
}
const service = createUsageRecapService(config, { registry, disableTimers, indexedUsage });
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
    indexedUsage.close();
    await registry.close();
    parentPort.close();
    return;
  }
  const pending = read(id, request);
  reads.add(pending);
  try { await pending; } finally { reads.delete(pending); }
});
