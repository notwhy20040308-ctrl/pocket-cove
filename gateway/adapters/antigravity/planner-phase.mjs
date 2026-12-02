// A completed planner step can still be a tool preamble. Unfinished prose has no final phase yet.
export function plannerMeta(hasToolCalls, done, artifactRef) {
  const phase = hasToolCalls ? "commentary" : done ? "final_answer" : undefined;
  return phase || artifactRef ? { phase, ...(artifactRef ? { artifactRef } : {}) } : undefined;
}
