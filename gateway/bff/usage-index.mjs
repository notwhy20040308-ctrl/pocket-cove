import { usageWorkerConfig } from "../adapters/usage-worker-platforms.mjs";
import { Worker } from "node:worker_threads";
import { indexedUsageReads } from "../storage/gateway-index/served-usage.mjs";
import { schedulePriceSync } from "../storage/price-sync.mjs";

export function mobileUsageIndex(config) {
  if (config.usageIndexMode==="legacy" || !config.stateDir) return;
  const reads=indexedUsageReads(config);
  const workerData = usageWorkerConfig(config, ["stateDir", "usageTimeZone", "usageIndexMode"], "indexFields");
  let worker, closing=false, restart, failures=0;
  const estimates=new Map();
  const stopSync=schedulePriceSync(config);
  function estimate(sessionId) {
    if (!worker || closing) return;
    if (estimates.has(sessionId)) return estimates.get(sessionId).promise;
    const {promise,resolve}=Promise.withResolvers();
    const finish=value=>{
      clearTimeout(timer);
      estimates.delete(sessionId);
      resolve(value);
    };
    const timer=setTimeout(finish,200).unref();
    estimates.set(sessionId,{promise,finish});
    worker.postMessage({estimateSession:sessionId});
    return promise;
  }
  function start() {
    if (closing) return;
    // Match the projection worker's nursery. Inventory rows are short-lived;
    // collect them between pages without capping the live catalog or throughput.
    const w=new Worker(new URL("../adapters/index-ingest-worker.mjs",import.meta.url),{
      workerData, resourceLimits:{ maxYoungGenerationSizeMb:8 },
    });
    const started = performance.now();
    worker=w;
    w.on("message",m=>{ if (m.estimateSession && w===worker) estimates.get(m.estimateSession)?.finish(m.estimate); });
    w.on("message",message=>{if (message.error) console.warn("Usage index source",message.platform,message.event ?? "ingest",message.error);});
    w.on("error",error=>console.warn("Usage index worker",error.message));
    w.on("exit",()=>{
      if (worker===w) worker=undefined;
      if (performance.now() - started >= 60_000) failures = 0;
      if (!closing) restart=setTimeout(start,Math.min(60_000,2000*2**Math.min(failures++,5))).unref();
    });
    w.unref();
  }
  start();
  return {...reads,estimate,invalidateContext(id,platformWide){worker?.postMessage({invalidate:id,platformWide});},
    captureRecap(platform,zone,recap){if (!closing) worker?.postMessage({platform,zone,recap});},
    captureHeatmap(platform,zone,heatmap){worker?.postMessage({platform,zone,heatmap});},record(wire,started) {worker?.postMessage({context:wire,started});},
    async close() {
      closing=true;clearTimeout(restart);reads.close();
      stopSync?.();
      for (const item of estimates.values()) item.finish();
      if (!worker) return;
      const w=worker;
      await new Promise(resolve=>{
        const timeout=setTimeout(()=>{void w.terminate();},5000);
        w.once("exit",()=>{clearTimeout(timeout);resolve();});w.postMessage("stop");
      });
    }};
}
