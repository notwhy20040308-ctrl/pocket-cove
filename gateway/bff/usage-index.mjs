import { usageWorkerConfig } from "../adapters/usage-worker-platforms.mjs";
import { Worker } from "node:worker_threads";
import { indexedUsageReads } from "../storage/gateway-index/served-usage.mjs";

export function mobileUsageIndex(config) {
  if (config.usageIndexMode==="legacy" || !config.stateDir) return;
  const reads=indexedUsageReads(config);
  const workerData = usageWorkerConfig(config, ["stateDir", "usageTimeZone", "usageIndexMode"], "indexFields");
  let worker, closing=false, restart, failures=0;
  function start() {
    if (closing) return;
    const w=new Worker(new URL("../adapters/index-ingest-worker.mjs",import.meta.url),{workerData});
    const started = performance.now();
    worker=w;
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
  return {...reads,invalidateContext(id,platformWide){worker?.postMessage({invalidate:id,platformWide});},
    captureRecap(platform,zone,recap){if (!closing) worker?.postMessage({platform,zone,recap});},
    captureHeatmap(platform,zone,heatmap){worker?.postMessage({platform,zone,heatmap});},record(wire,started) {worker?.postMessage({context:wire,started});},
    async close() {
      closing=true;clearTimeout(restart);reads.close();
      if (!worker) return;
      const w=worker;
      await new Promise(resolve=>{
        const timeout=setTimeout(()=>{void w.terminate();},5000);
        w.once("exit",()=>{clearTimeout(timeout);resolve();});w.postMessage("stop");
      });
    }};
}
