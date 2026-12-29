const listeners = new Map();
const accepted = new Map();

export function wakeCompaction(sessionId, ttl = 180_000) {
  accepted.delete(sessionId);
  const startedAt = Date.now();
  accepted.set(sessionId, { startedAt, expiresAt: startedAt + ttl });
  if (accepted.size > 128) accepted.delete(accepted.keys().next().value);
  for (const wake of listeners.get(sessionId) ?? []) wake();
}

export function pendingCompaction(sessionId) {
  if (accepted.get(sessionId)?.expiresAt > Date.now()) return true;
  accepted.delete(sessionId);
  return false;
}

export function clearCompaction(sessionId, completedAt) {
  if (completedAt === undefined || Date.parse(completedAt) >= accepted.get(sessionId)?.startedAt) accepted.delete(sessionId);
}

export function subscribeCompaction(sessionId, wake) {
  const rows = listeners.get(sessionId) ?? new Set();
  listeners.set(sessionId, rows);
  rows.add(wake);
  return () => {
    rows.delete(wake);
    if (!rows.size) listeners.delete(sessionId);
  };
}
