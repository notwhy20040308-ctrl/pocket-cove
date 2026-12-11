const dayMs = 86_400_000;
const ttl = 120_000;
function dateShift(date, days) {
  return new Date(Date.parse(date) + days * dayMs).toISOString().slice(0, 10);
}

export function usageHeatmap(registry, {
  timeZone = "Asia/Shanghai", clock = Date.now, warmDelayMs, firstWaitMs = 500, usageIndex,
} = {}) {
  const format = new Intl.DateTimeFormat("en-CA", { timeZone, year: "numeric", month: "2-digit", day: "2-digit" });
  const localDate = (at) => format.format(at);
  const platforms = registry.catalog().filter(({ usage }) => usage?.heatmapMeta);
  const snapshots = new Map(platforms.map(({ id }) => [id, {}]));
  let requestedDays = 28;
  let lastRequest = -Infinity;
  const hasRecentReader = () => clock() - lastRequest < 30_000;
  const controller = new AbortController();

  function range(days) {
    const to = localDate(clock());
    return { from: dateShift(to, 1 - days), to };
  }

  function refresh(platform) {
    const cell = snapshots.get(platform.id);
    if (controller.signal.aborted || cell.pending) return;
    const { from, to } = range(requestedDays);
    const sameRequest = cell.requestedFrom === from && cell.requestedTo === to;
    if (sameRequest && clock() < (cell.nextRefresh ?? 0)) return;
    clearTimeout(cell.resume);
    cell.requestedFrom = from;
    cell.requestedTo = to;
    const started = Date.now();
    cell.pending = Promise.resolve().then(() => {
      controller.signal.throwIfAborted();
      return platform.usage.readHeatmap(from, to, { localDate, timeZone, signal: controller.signal });
    }).then((value) => {
      controller.signal.throwIfAborted();
      Object.assign(cell, { ...value, observedAt: new Date(clock()).toISOString(), failedRead: false,
        nextRefresh: clock() + (value.complete === false ? 7000 : ttl) });
      if (Array.isArray(value.points) && !value.failed) usageIndex?.captureHeatmap?.(platform.id,timeZone,
        {from,to,started,complete:value.complete,points:value.points,inputBasis:platform.usage.heatmapMeta.inputBasis});
      if (value.complete !== false) {
        cell.from = from;
        cell.to = to;
      } else {
        if (hasRecentReader()) {
          cell.resume = setTimeout(() => {
            if (hasRecentReader()) refresh(platform);
          }, 7000).unref();
        }
      }
    }).catch(() => {
      if (controller.signal.aborted) return;
      cell.failedRead = true;
      cell.nextRefresh = clock() + 20_000;
    }).finally(() => {
      cell.pending = undefined;
      const latest = range(requestedDays);
      if (latest.from !== from || latest.to !== to) refresh(platform);
    });
  }

  function refreshAll(indexed) {
    for (const platform of platforms) {
      if (!platform.usage.readHeatmap) continue;
      const value=indexed?.get(platform.id);
      if (!value || (value.status==="stale" && !value.fallbackObservedAt)) refresh(platform);
    }
  }

  function indexedSeries(from,to) {
    const indexed = new Map();
    for (const platform of platforms) {
      if (!platform.usage.readHeatmap) continue;
      const value = usageIndex?.heatmap(platform.id, from, to, timeZone, platform.usage.heatmapMeta);
      if (value) indexed.set(platform.id, value);
    }
    return indexed;
  }
  const warmup = warmDelayMs === undefined ? undefined : setTimeout(() => {
    const {from,to}=range(requestedDays);
    refreshAll(indexedSeries(from,to));
  }, warmDelayMs).unref();

  async function waitForFirstSnapshot() {
    const cells = [...snapshots.values()];
    if (cells.some((cell) => cell.observedAt || cell.failedRead)) return;
    const pending = cells.map((cell) => cell.pending).filter(Boolean);
    if (!pending.length) return;
    let timer;
    try {
      await Promise.race([
        Promise.allSettled(pending),
        new Promise((resolve) => { timer = setTimeout(resolve, firstWaitMs); }),
      ]);
    } finally {
      clearTimeout(timer);
    }
  }

  function series({ id: agent, usage }, from, to) {
    if (!usage.readHeatmap) return { agent, ...usage.heatmapMeta, status: "unsupported", points: [] };
    const cell = snapshots.get(agent);
    const covers = cell.from && cell.from <= from && cell.to >= to;
    const overlaps = cell.from && cell.from <= to && cell.to >= from;
    const points = (cell.points ?? []).filter((p) => p.date >= from && p.date <= to)
      .sort((a,b) => a.date.localeCompare(b.date));
    const indexing = usage.supportsAsyncIndex === true && !cell.failedRead && (!covers || cell.complete === false);
    let status;
    if (cell.failedRead) status = overlaps || points.length ? "stale" : "unavailable";
    else if (covers || (indexing && points.length)) status = "available";
    else status = overlaps || points.length ? "stale" : "collecting";
    return { agent, ...usage.heatmapMeta, status, points,
      ...(indexing ? { indexing: true } : {}),
      ...(cell.observedAt ? { observedAt: cell.observedAt } : {}),
      ...(cell.failed > 0 ? { inaccessibleRecords: cell.failed } : {}),
    };
  }

  return {
    async read(days) {
      lastRequest = clock();
      requestedDays = Math.max(requestedDays, days);
      const { from, to } = range(days);
      const indexed = indexedSeries(from,to);
      refreshAll(indexed);
      if (indexed.size === 0) await waitForFirstSnapshot();
      const values = platforms.map((platform) => indexed.get(platform.id) ?? series(platform, from, to));
      const updating = values.some(({ agent, status }) =>
        (status === "collecting" || status === "stale") && snapshots.get(agent).pending);
      const retryAfterMs = updating ? 3000 : values.some(({ indexing }) => indexing) ? 8000 : undefined;
      return { schemaVersion: 1, granularity: "day", timeZone, from, to,
        ...(retryAfterMs ? { retryAfterMs } : {}), series: values };
    },
    async close() {
      controller.abort();
      clearTimeout(warmup);
      for (const cell of snapshots.values()) clearTimeout(cell.resume);
      await Promise.allSettled([...snapshots.values()].map(({ pending }) => pending).filter(Boolean));
    },
  };
}
