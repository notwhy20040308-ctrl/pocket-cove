import { performance } from "node:perf_hooks";

const unavailable = Object.freeze({ available: false });
const missing = (error) => error?.status === 404 || error?.code === "SESSION_NOT_FOUND";
// Timed-out native readers retain their slots until they actually settle. Subsequent
// callers receive the settled timeout observation instead of subscribing to a stuck promise.
function sourceReads(capacity, missingIsEmpty = false) {
  const active = new Map();
  return (key, read, budget) => {
    if (active.has(key)) return active.get(key);
    if (active.size >= capacity || budget <= 0) return Promise.resolve(unavailable);
    const { promise, resolve } = Promise.withResolvers();
    const controller = new AbortController();
    active.set(key, promise);
    const timer = setTimeout(() => {
      resolve(unavailable);
      controller.abort();
    }, budget);
    Promise.resolve()
      .then(() => read(controller.signal))
      .then(
        (value) => resolve({ available: true, value }),
        (error) =>
          resolve(missingIsEmpty && missing(error) ? { available: true, value: undefined } : unavailable),
      )
      .finally(() => {
        clearTimeout(timer);
        active.delete(key);
      });
    return promise;
  };
}

// Only display enrichment is reusable between completed GETs. Member visibility,
// pin overrides and the pending interaction ledger are checked on each request.
function recentEnrichment(read) {
  const recent = new Map();
  return async (id, version, lookup, ms) => {
    const saved = recent.get(id);
    if (saved && saved.version === version && saved.until > performance.now()) return saved.result;
    const observation = await read(id, async (signal) => ({ version, value: await lookup(signal) }), ms);
    if (!observation.available || observation.value.version !== version) return unavailable;
    const result = { available: true, value: observation.value.value };
    recent.delete(id);
    recent.set(id, { version, until: performance.now() + 400, result });
    if (recent.size > 256) recent.delete(recent.keys().next().value);
    return result;
  };
}

async function collect(items, slots, deadline, read) {
  let next = 0;
  const done = new Map();
  async function worker() {
    while (next < items.length && performance.now() < deadline) {
      const item = items[next++];
      const result = await read(item, Math.max(0, deadline - performance.now()));
      if (result.available) done.set(item, result.value);
    }
  }
  // A second request may join a native call started with a later deadline. Stop
  // this stage at its own deadline; each joined observation is independently bounded.
  let timer;
  const finished = Promise.all(Array.from({ length: Math.min(slots, items.length) }, worker));
  try {
    await Promise.race([
      finished,
      new Promise((resolve) => {
        timer = setTimeout(resolve, Math.max(0, deadline - performance.now()));
      }),
    ]);
  } finally {
    clearTimeout(timer);
  }
  return new Map(done);
}

export function groupOverviewReads({
  platforms,
  localPins,
  hidden,
  member,
  metadata,
  project,
  progress,
  running,
}) {
  const pinRead = sourceReads(8),
    memberRead = sourceReads(12, true),
    projectRead = sourceReads(12);
  const metaRead = recentEnrichment(sourceReads(1)),
    progressRead = recentEnrichment(sourceReads(6));
  return async (assigned, pending) => {
    const start = performance.now();
    const issues = new Set();
    const ports = [...platforms()].filter((port) => port.session.pinnedSessions);
    const nativePins = await collect(ports, 8, start + 300, (p, ms) =>
      pinRead(p.id, (signal) => p.session.pinnedSessions({ signal }), ms),
    );
    if (nativePins.size !== ports.length) issues.add("pins");
    const native = new Map();
    for (const ids of nativePins.values())
      for (const id of ids ?? []) native.set(id, { pinned: true, pinnedAt: null, pinSource: "native" });
    function effectivePins() {
      try {
        return new Map([...native, ...localPins()]);
      } catch {
        // An unreadable override might have explicitly unpinned a native candidate.
        issues.add("pins");
        return new Map();
      }
    }
    const pins = effectivePins();
    const ids = new Set([...assigned, ...pending]);
    for (const [id, pin] of pins) if (pin.pinned) ids.add(id);
    const visible = [...ids].filter((id) => !hidden?.has(id));
    const [raw, meta] = await Promise.all([
      collect(visible, 6, start + 1350, (id, ms) =>
        memberRead(id, (signal) => member(id, signal), Math.min(ms, 650)),
      ),
      visible.length ? metaRead("metadata", "", metadata, 300) : { available: true },
    ]);
    if (raw.size !== visible.length) issues.add("members");
    if (!meta.available) issues.add("project");
    const authorized = [...raw.keys()].filter(
      (id) => raw.get(id)?.id === id && !raw.get(id).archived && !hidden?.has(id),
    );
    const projected = await collect(authorized, 6, start + 1550, async (id, ms) => {
      const source = raw.get(id);
      const result = await projectRead(
        id,
        async () => ({ source, row: await project(source, meta.value) }),
        Math.min(ms, 200),
      );
      return result.available && result.value.source === source
        ? { available: true, value: result.value.row }
        : unavailable;
    });
    if (projected.size !== authorized.length) issues.add("members");
    const rows = new Map();
    for (const [id, row] of projected)
      if (row && !hidden?.has(id)) {
        rows.set(id, { ...row, ...(pins.get(id) ?? { pinned: false, pinnedAt: null, pinSource: "none" }) });
      }
    const busy = [...rows.keys()].filter(
      (id) => running(rows.get(id)) && (assigned.has(id) || rows.get(id).pinned),
    );
    const live = await collect(busy, 6, Math.min(start + 1800, performance.now() + 180), (id, ms) => {
      const row = rows.get(id);
      return progressRead(
        id,
        JSON.stringify([row.currentTurnId, row.updatedAt]),
        (signal) => progress(row, signal),
        ms,
      );
    });
    if (live.size !== busy.length) issues.add("progress");
    for (const [id, fields] of live) Object.assign(rows.get(id), fields);
    const latestPins = effectivePins();
    for (const [id, row] of rows)
      Object.assign(row, latestPins.get(id) ?? { pinned: false, pinnedAt: null, pinSource: "none" });
    for (const [id, pin] of latestPins)
      if (pin.pinned && !ids.has(id) && !hidden?.has(id)) issues.add("pins");
    return { sessions: [...rows.values()].filter((row) => !hidden?.has(row.id)), incomplete: [...issues] };
  };
}
