// Session listing and model settings share the registry of this gateway instance.
const snapshots = new WeakMap();
const ttlMs = 2500;

export async function readDirectoryBefore(read, deadline, onDeadline) {
  if (performance.now() >= deadline) {
    onDeadline?.();
    return;
  }
  let timer;
  try {
    return await Promise.race([
      Promise.resolve().then(read).then(value => ({ value }), () => undefined),
      new Promise(resolve => {
        timer = setTimeout(() => {
          onDeadline?.();
          resolve(undefined);
        }, Math.max(0, deadline - performance.now()));
      }),
    ]);
  } finally { clearTimeout(timer); }
}

export async function directorySnapshot(registry, key, scan, { liveInspection, cacheMs = ttlMs, copy = rows => rows.slice(), limit, deadline } = {}) {
  if (deadline !== undefined && performance.now() >= deadline) return;
  let entries = snapshots.get(registry);
  if (!entries) {
    entries = new Map();
    snapshots.set(registry, entries);
  }
  const now = Date.now();
  for (const [k, entry] of entries) {
    if (entry.expiresAt <= now) entries.delete(k);
  }
  let entry = entries.get(key);
  // Reuse any cached or in-flight superset for the same (platform, filters) when its limit covers ours.
  if (entry && limit !== undefined && entry.limit !== undefined && entry.limit < limit) {
    entry = undefined;
  }
  if (!entry) {
    entry = { expiresAt: Infinity, limit };
    entries.set(key, entry);
    entry.rows = Promise.resolve().then(scan).then(rows => {
      // Only treat truly active turns or active subagents (not historical idle subagentCount) as live activity.
      const hasActivity = liveInspection && rows.some(row => row.currentTurnId || (row.activeSubagentCount ?? 0) > 0 ||
        ["running", "streaming", "in_progress", "waiting", "queued"].includes(row.status));
      entry.expiresAt = hasActivity ? 0 : Date.now() + cacheMs;
      return rows;
    }, error => {
      if (entries.get(key) === entry) entries.delete(key);
      throw error;
    });
  }
  // Timeline enrichment appends bound sessions and the directory sorts its own list.
  let rows;
  if (deadline === undefined) rows = await entry.rows;
  else {
    const observed = await readDirectoryBefore(() => entry.rows, deadline, () => {
      // Keep existing exact readers on this promise. A new request may retry the source.
      entry.discarded = true;
      if (entries.get(key) === entry) entries.delete(key);
    });
    if (!observed || entry.discarded || snapshots.get(registry) !== entries) return;
    rows = observed.value;
  }
  return copy(limit !== undefined && rows.length > limit ? rows.slice(0, limit) : rows);
}

export function invalidateDirectory(registry) {
  snapshots.delete(registry);
}

export function directoryWrite(registry, result) {
  invalidateDirectory(registry);
  return Promise.resolve(result).finally(() => invalidateDirectory(registry));
}
