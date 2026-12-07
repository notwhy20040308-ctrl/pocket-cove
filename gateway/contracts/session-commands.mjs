// INLINE: the create action owns the first prompt. AFTER_CREATE: use the ordinary send receipt.
export const FirstMessage = Object.freeze({ INLINE: "inline", AFTER_CREATE: "after-create" });

// An adapter must still identify a route that can submit a new input.
export function queuedStartState(status, turnId) {
  return !turnId && (status === "idle" || status === "waiting");
}
