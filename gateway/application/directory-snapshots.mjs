// Session listing and model settings share the registry of this gateway instance.
const snapshots = new WeakMap();
const ttlMs = 1000;

export async function directorySnapshot(registry, key, scan, { liveInspection } = {}) {
  let entries = snapshots.get(registry);
  if (!entries) {
    entries = new Map();
    snapshots.set(registry, entries);
  }
  const now = Date.now();
  for (const [key, entry] of entries) {
    if (entry.expiresAt <= now) entries.delete(key);
  }
  let entry = entries.get(key);
  if (!entry) {
    entry = { expiresAt: Infinity };
    entries.set(key, entry);
    entry.rows = Promise.resolve().then(scan).then(rows => {
      // Per-platform turn and child activity can change directly in the native workspace.
      const hasActivity = liveInspection && rows.some(row => row.currentTurnId || row.subagentCount ||
        ["running", "streaming", "in_progress", "waiting", "queued"].includes(row.status));
      entry.expiresAt = hasActivity ? 0 : Date.now() + ttlMs;
      return rows;
    }, error => {
      entries.delete(key);
      throw error;
    });
  }
  // Timeline enrichment appends bound sessions and the directory sorts its own list.
  return (await entry.rows).slice();
}

export function invalidateDirectory(registry) {
  snapshots.delete(registry);
}

export function directoryWrite(registry, result) {
  invalidateDirectory(registry);
  return Promise.resolve(result).finally(() => invalidateDirectory(registry));
}
