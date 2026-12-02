export function recapCatalog(registry) {
  const platforms = registry.catalog().filter(({ usage }) =>
    usage?.recapInputBasis !== undefined || usage?.readRecapEvents);
  return new Map(platforms.map(({ id, label, usage }) => [id, {
    label, inputBasis: usage.recapInputBasis ?? usage.heatmapMeta?.inputBasis ?? "unknown",
  }]));
}

export async function collectRangeEvents(registry, from, to, timeZone, signal) {
  signal?.throwIfAborted();
  const platforms = registry.catalog().filter(({ usage }) => usage?.readRecapEvents);
  const results = await Promise.all(platforms.map(({ usage }) =>
    usage.readRecapEvents(from, to, timeZone, signal)));
  return {
    events: results.flatMap((result) => Array.isArray(result) ? result : result.events),
    complete: results.every((result) => Array.isArray(result) || result.complete),
  };
}
