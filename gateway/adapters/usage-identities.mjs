// Logical receipt identities survive file replacement; offsets belong to source watermarks.
export function usageIdentityKey(...parts) {
  if (parts.some(p => typeof p !== "string" || !p.length)) throw new TypeError("missing receipt identity");
  return JSON.stringify(parts);
}

export function codexUsageKey(sessionId, responseId) {
  return usageIdentityKey("codex", sessionId, responseId);
}

export function antigravityUsageKey(trajectoryId, stepIndex, createdAtMs, collisionId) {
  if (!Number.isSafeInteger(stepIndex) || stepIndex < 0 || !Number.isSafeInteger(createdAtMs) || createdAtMs <= 0)
    throw new TypeError("invalid trajectory step identity");
  const parts = ["antigravity", trajectoryId, String(stepIndex), String(createdAtMs)];
  // Monitor and native observations share the primary key. Use a discriminator only for proven collisions.
  if (collisionId !== undefined) parts.push(collisionId);
  return usageIdentityKey(...parts);
}
