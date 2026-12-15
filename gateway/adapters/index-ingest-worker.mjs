import { parentPort, workerData } from "node:worker_threads";
import { platformUsage } from "./usage-worker-platforms.mjs";
import { gatewayIndexIngestor } from "../storage/gateway-index-ingestor.mjs";
import { estimateReader } from "../storage/api-pricing.mjs";

const sources=[...platformUsage.values()].map(usage => usage.createIndexUsageSource(workerData)).filter(Boolean);
const ingestor=gatewayIndexIngestor(workerData,sources);
const estimate=estimateReader(workerData.stateDir);
const tasks=sources.map(source=>({source,next:0}));
let timer;
let closing=false;
let running;
async function pump() {
  for (const task of tasks) {
    if (closing || task.next>Date.now()) continue;
    try {
      const started=Date.now();
      const {done,backfillPending}=await ingestor.step(task.source);
      const pause=backfillPending ? Math.max(100, Math.min(15_000,Date.now()-started)) : 15_000;
      task.next=Date.now()+(done ? pause : 40);
    } catch (error) {
      task.next=Date.now()+30_000;
      if (task.error!==error.message) parentPort.postMessage({platform:task.source.platform,error:error.message});
      task.error=error.message;
    }
  }
  if (!closing && tasks.length) timer=setTimeout(tick,Math.max(20,Math.min(...tasks.map(t=>t.next))-Date.now()));
}
function tick() {running=pump();}
parentPort.on("message",async message=>{
  if (closing) return;
  if (message === "stop") {
    closing = true;
    clearTimeout(timer);
    try {
      await running;
      await ingestor.close();
    } catch (error) {
      parentPort.postMessage({event: "stop", error: error.message});
    } finally {
      parentPort.close();
    }
    return;
  }
  let event;
  try {
    if (message?.estimateSession) {
      const sessionId=message.estimateSession;
      parentPort.postMessage({estimateSession:sessionId,estimate:estimate({sessionId})?.overall});
      return;
    }
    if (message?.invalidate) {
      event = "invalidate";
      ingestor.invalidateContext(message.invalidate, message.platformWide);
    }
    if (message?.heatmap) {
      event = "heatmap";
      ingestor.captureHeatmap(message.platform, message.zone, message.heatmap);
    }
    if (message?.recap) {
      event = "recap";
      ingestor.captureRecap(message.platform, message.zone, message.recap);
    }
    if (message?.context) {
      event = "context";
      ingestor.rememberContext(message.context, message.started);
    }
  } catch (error) {
    parentPort.postMessage({event, platform: message.platform, error: error.message});
  }
});
tick();
