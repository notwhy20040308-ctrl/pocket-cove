// One invocation covers one actor. Adapters assign source order and resolve
// provider-specific mirrors to the same event ID before supplying increments.
export const turnUsageMetrics = Object.freeze([
  "userTokens", "intermediateTokens", "toolTokens", "agentReportTokens",
  "otherInputTokens", "outputTokens", "finalTokens", "processTokens", "finalChars",
]);

// A missing value on a contributing event is explicit {value:null,basis:"unknown"}.
// An omitted field means this event has no contribution to that metric.
function combine(previous, next) {
  if (!["measured", "estimated", "partial", "unknown"].includes(next?.basis)
      || (next.basis === "unknown" ? next.value !== null : !Number.isSafeInteger(next.value) || next.value < 0)) {
    throw new TypeError("Invalid turn usage measurement");
  }
  if (!previous) return { value: next.value, basis: next.basis };
  if (previous.value === null && next.value === null) return previous;
  const value = (previous.value ?? 0) + (next.value ?? 0);
  if (!Number.isSafeInteger(value)) throw new RangeError("Turn usage overflow");
  const bases = [previous.basis, next.basis];
  const basis = bases.includes("unknown") || bases.includes("partial") ? "partial"
    : bases.includes("estimated") ? "estimated" : "measured";
  return { value, basis };
}

// Input: {eventId, sequence, turnId, epochId, title?, at?, status?, metrics?}.
// epochId denotes the epoch of the contribution, including a continuation.
// A boundary with no following activity is supplied via the page's epochs.
export function projectTurnUsage(events) {
  const unique = new Map();
  for (const event of events) {
    if (![event.eventId, event.turnId, event.epochId].every(id => typeof id === "string" && id.length)
        || !Number.isSafeInteger(event.sequence) || event.sequence < 0) throw new TypeError("Invalid turn usage identity");
    unique.set(event.eventId, event);
  }
  const ordered = [...unique.values()].sort((a, b) => a.sequence - b.sequence || a.eventId.localeCompare(b.eventId, "en"));
  const rows = new Map(), titles = new Map(), seenTurns = new Set(), ordinals = new Map();
  for (const event of ordered) {
    const key = JSON.stringify([event.epochId, event.turnId]);
    let row = rows.get(key);
    if (!row) {
      const ordinal = (ordinals.get(event.epochId) ?? 0) + 1;
      ordinals.set(event.epochId, ordinal);
      row = { epochId: event.epochId, turnId: event.turnId, ordinal, continuation: seenTurns.has(event.turnId),
        title: titles.get(event.turnId) ?? "", status: "running", metrics: {} };
      rows.set(key, row);
      seenTurns.add(event.turnId);
    }
    if (!row.title && event.title) {
      row.title = Array.from(event.title.trim()).slice(0, 96).join("");
      titles.set(event.turnId, row.title);
    }
    if (event.at) row.lastActiveAt = event.at;
    if (event.status) {
      if (!["running", "continued", "completed", "interrupted", "unknown"].includes(event.status)) {
        throw new TypeError("Invalid turn usage status");
      }
      row.status = event.status;
    }
    for (const name of turnUsageMetrics) {
      if (Object.hasOwn(event.metrics ?? {}, name)) row.metrics[name] = combine(row.metrics[name], event.metrics[name]);
    }
  }
  return [...rows.values()].reverse();
}

// 'before' belongs to the selected part and scope. An unavailable page has no
// coverage watermark; clients keep their previous successful page on disk.
export function turnUsagePage({ status, items = [], next = null, revision = null, epochs = [], currentEpochId } = {}) {
  if (!["ready", "building", "partial", "unsupported", "unavailable"].includes(status)) throw new TypeError("Invalid turn usage status");
  if (status === "ready" && !revision) throw new TypeError("Ready page needs a coverage revision");
  return {
    schemaVersion: 1,
    status,
    revision,
    next,
    items,
    epochs,
    ...(typeof currentEpochId === "string" && currentEpochId ? { currentEpochId } : {}),
  };
}
