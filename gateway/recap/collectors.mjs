import { buildRollupBuckets } from "./aggregate.mjs";

export function recapCatalog(registry) {
  const platforms = registry.catalog().filter(({ usage }) =>
    usage?.recapInputBasis !== undefined || usage?.readRecapEvents);
  return new Map(platforms.map(({ id, label, usage }) => [id, {
    label, inputBasis: usage.recapInputBasis ?? usage.heatmapMeta?.inputBasis ?? "unknown",
  }]));
}

export async function collectRangeEvents(registry, from, to, timeZone, signal, indexedUsage) {
  signal?.throwIfAborted();
  const platforms = registry.catalog().filter(({ usage }) => usage?.readRecapEvents);
  const results = await Promise.all(platforms.map(async ({id, usage}) => {
    const indexed = indexedUsage?.recapRange(id, from, to, timeZone);
    if (indexed) return indexed;
    const started = Date.now();
    const result = await usage.readRecapEvents(from, to, timeZone, signal);
    signal?.throwIfAborted();
    if (indexedUsage?.captureRecap && (Array.isArray(result) || result.complete === true)) {
      const events = Array.isArray(result) ? result : result.events;
      indexedUsage.captureRecap(id, timeZone, {from, to, started, events:buildRollupBuckets(events)});
    }
    return result;
  }));
  return {
    coverageGaps: results.flatMap(result=>result.coverageGaps ?? []),
    indexing: results.some(result=>result.indexing || (result.complete===false && !result.coverageGaps?.length)),
    events: results.flatMap((result) => Array.isArray(result) ? result : result.events),
    complete: results.every((result) => Array.isArray(result) || result.complete),
  };
}
