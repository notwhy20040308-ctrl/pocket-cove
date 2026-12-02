// ABI 1 command packs have no relative imports. The host owns authentication,
// the native connection, thread-level serialization, and approval callbacks.
export const abi = 2;
export const commands = [
  { id: "session.goal", name: "goal", effect: "goal.create", description: "设置并开始 Codex 目标", argsSpec: "text", requiresArgs: true },
  { id: "session.compact", name: "compact", effect: "context.compact", description: "压缩当前会话上下文" },
];
export async function compact({ startCompact }) {
  return startCompact();
}

export async function goal({ thread, objective, readGoal, setGoal }) {
  const snapshot = await readGoal();
  const previous = snapshot?.result?.goal;
  if (previous !== null && (previous?.threadId !== thread.id || typeof previous?.objective !== "string")) {
    return { error: { code: "CODEX_GOAL_UNAVAILABLE" } };
  }
  if (objective === undefined) return snapshot;
  if (previous !== null) return { error: { code: "CODEX_GOAL_EXISTS" } };
  if (thread.status.type !== "idle") return { error: { code: "CODEX_GOAL_BUSY" } };
  const updated = await setGoal();
  if ([-32600, -32601, -32602].includes(updated?.error?.code)) {
    return { error: { code: "CODEX_GOAL_REJECTED" } };
  }
  return updated?.result ? updated : { error: { code: "CODEX_GOAL_UNCONFIRMED" } };
}
