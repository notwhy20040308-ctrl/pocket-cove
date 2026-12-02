export function countSubagents(families) {
  const counts = new Map();
  for (const { parentSessionId } of families) {
    if (parentSessionId) counts.set(parentSessionId, (counts.get(parentSessionId) ?? 0) + 1);
  }
  return counts;
}

export function matchesSessionFamily(family, { includeSubagents = false, parentSessionId } = {}) {
  return parentSessionId ? family?.parentSessionId === parentSessionId
    : includeSubagents || family?.sessionKind !== "subagent";
}

export function sessionFamily(key, family, counts, active = 0) {
  if (family) return family;
  const subagentCount = counts?.get(key) ?? 0;
  const activeSubagentCount = Number.isSafeInteger(active) ? Math.max(0, Math.min(subagentCount, active)) : 0;
  return { sessionKind: "primary", subagentCount, activeSubagentCount };
}
