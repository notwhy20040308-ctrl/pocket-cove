const phases = new Set(["commentary", "final_answer"]);
const approvals = new Set(["pending", "approved", "declined"]);

export function codexMessageMeta(item) {
  const phase = item.role === "assistant" && phases.has(item.phase) ? item.phase : undefined;
  const decision = typeof item.approval === "string" ? item.approval : item.approval?.status;
  const approval = approvals.has(decision) ? decision : undefined;
  return phase || approval ? { phase, approval } : undefined;
}
