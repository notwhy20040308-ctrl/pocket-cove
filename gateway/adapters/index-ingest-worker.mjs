import { parentPort, workerData } from "node:worker_threads";
import { createIndexUsageSource as fromCodex } from "./codex/index-usage-source.mjs";
import { createIndexUsageSource as fromTrajectories } from "./antigravity/index-usage-source.mjs";
import { gatewayIndexIngestor } from "../storage/gateway-index-ingestor.mjs";

const sources=[fromCodex,fromTrajectories].map(create=>create(workerData)).filter(Boolean);
const ingestor=gatewayIndexIngestor(workerData,sources);
const tasks=sources.map(source=>({source,next:0}));
let timer;
let closing=false;
let running;
async function pump() {
  for (const task of tasks) {
    if (closing || task.next>Date.now()) continue;
    try {
      const {done}=await ingestor.step(task.source);
      task.next=Date.now()+(done ? 15_000 : 40);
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
  if (message?.invalidate && !closing) ingestor.invalidateContext(message.invalidate,message.platformWide);
  if (message?.heatmap && !closing) ingestor.captureHeatmap(message.platform,message.zone,message.heatmap);
  if (message?.recap && !closing) ingestor.captureRecap(message.platform,message.zone,message.recap);
  if (message?.context && !closing) ingestor.rememberContext(message.context,message.started);
  if (message==="stop") {
    closing=true;clearTimeout(timer);await running;await ingestor.close();parentPort.close();
  }
});
tick();
