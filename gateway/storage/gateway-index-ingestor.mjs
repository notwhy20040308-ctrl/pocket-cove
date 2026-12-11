import { openGatewayIndexWriter } from "./gateway-index.mjs";

// The same unit drives the worker and isolated shadow replays. A failed source leaves
// its committed cursor and previously published generation available to the next pass.
export function gatewayIndexIngestor(config,sources,{limit=256}={}) {
  const writer=openGatewayIndexWriter(config);
  const store=writer.ingestion();
  const zone=config.usageTimeZone ?? "Asia/Shanghai";
  const pending=new Map();
  function step(source) {
    if (pending.has(source.platform)) return pending.get(source.platform);
    const work=Promise.resolve().then(async()=>{
      try {
        const scan=await source.scan({cursor:store.cursor(source.platform),timeZone:zone,limit,previousKeys:store.previousKeys,
          previousPublicReceipts:(from,to)=>store.previousPublicReceipts(source.platform,from,to)});
        if (!scan || typeof scan.done!=="boolean") throw new Error("missing index scan result");
        store.page(source.platform,zone,scan);
        return {done:scan.done,backfillPending:scan.backfillPending===true,changes:scan.changes?.length ?? 0,ready:scan.ready};
      } catch (error) {
        store.stale(source.platform);
        throw error;
      }
    }).finally(()=>pending.delete(source.platform));
    pending.set(source.platform,work);
    return work;
  }
  return {step,captureRecap:store.captureRecap,invalidateContext:store.invalidateContext,captureHeatmap:store.captureHeatmap,rememberContext:store.rememberContext, async close() {
    await Promise.allSettled(pending.values());
    try {await Promise.allSettled(sources.map(s=>s.close?.()));} finally {writer.close();}
  }};
}
