import { HttpError } from "../../shared/common.mjs";

export function validGoalObjective(value) {
  return typeof value === "string" && value.isWellFormed() && Boolean(value.trim()) && !value.includes("\0") && [...value].length <= 4000;
}

export function validGoalSnapshot(result, threadId) {
  const goal = result?.goal;
  return goal === null || (goal?.threadId === threadId && typeof goal.objective === "string");
}

// Run under the stdio owner's per-thread write reservation. Only the clear receipt and
// the readback are returned to the gateway, never the former goal's text.
export async function confirmedGoalClear(threadId, readGoal, clearGoal) {
  const before = (await readGoal())?.result;
  if (!validGoalSnapshot(before, threadId)) return { error: { code: "CODEX_GOAL_UNAVAILABLE" } };
  if (!before.goal) return { error: { code: "CODEX_GOAL_CHANGED" } };
  const reply = await clearGoal();
  if (reply?.error) {
    const conflict = reply.error.code === 409 || /\bconflict\b/i.test(reply.error.message ?? "");
    return { error: { code: conflict ? "CODEX_GOAL_CONFLICT" : "CODEX_GOAL_REJECTED" } };
  }
  if (reply?.result?.cleared === false) return { error: { code: "CODEX_GOAL_CHANGED" } };
  if (reply?.result?.cleared === true && (await readGoal())?.result?.goal === null)
    return { result: { cleared: true, goal: null } };
  return { error: { code: "CODEX_GOAL_UNCONFIRMED" } };
}

export async function clearDesktopGoal(native, owner, threadId) {
  try {
    const result = await native.call("thread/goal/clear-checked", { threadId }, owner);
    if (result?.cleared === true && result.goal === null) return { cleared: true, goal: null };
  } catch (error) {
    if (error instanceof HttpError) throw error;
    const reasons = {
      CODEX_GOAL_BUSY: "此会话正在变更，请刷新后重试",
      CODEX_GOAL_CHANGED: "此会话的目标已变化，请刷新",
      CODEX_GOAL_CONFLICT: "目标与 Codex 当前状态冲突，请刷新后重试",
      CODEX_GOAL_REJECTED: "Codex 拒绝了此次目标清除，请刷新",
      CODEX_GOAL_UNAVAILABLE: "当前桌面会话无法清除目标",
    };
    if (Object.hasOwn(reasons, error.code)) throw new HttpError(409, error.code, reasons[error.code]);
    if (error.upstreamStatus === 422) throw new HttpError(409, "CODEX_GOAL_UNAVAILABLE", reasons.CODEX_GOAL_UNAVAILABLE);
    if ([403, 409].includes(error.upstreamStatus)) throw new HttpError(409, "CODEX_OWNER_CHANGED", "原 Codex 桌面连接已变化");
  }
  throw new HttpError(502, "CODEX_GOAL_UNCONFIRMED", "目标清除回执待核对，请刷新");
}

export const desktopGoalEntry = {
  id: "session.goal", name: "goal", description: "在 Codex 桌面设置目标",
  executionKind: "discovery_only", argsSpec: "text", requiresArgs: true,
};

const rejections = {
  CODEX_GOAL_EXISTS: "此会话已有目标，请在 Codex 桌面确认替换",
  CODEX_GOAL_BUSY: "当前轮结束后可以设置目标",
  CODEX_GOAL_UNAVAILABLE: "当前 Codex 桌面会话无法设置目标",
};

export async function discoverGoalCommand({ native, owner, ownerRevision, status, thread, lookup }) {
  const id = thread?.id;
  if (status?.goalCommandVersion !== 1 || !["idle", "active"].includes(thread?.status?.type)) return desktopGoalEntry;
  const snapshot = await native.call("thread/goal/get", { threadId: id }, owner).catch(() => undefined);
  if (!validGoalSnapshot(snapshot, id)) return desktopGoalEntry;
  return {
    ...desktopGoalEntry, description: "设置并开始 Codex 目标", executionKind: "rpc_action",
    definition: ["thread/goal/create", status.goalCommandVersion, ownerRevision],
    async execute(text, checkpoint) {
      const objective = text.trim();
      if (!validGoalObjective(objective)) {
        throw new HttpError(422, "INVALID_COMMAND_ARGS", "请输入 1 至 4000 个字符的目标");
      }
      if ((await lookup(id)).archived) throw new HttpError(409, "SESSION_READ_ONLY", "会话已归档");
      const anchor = { ownerRevision, nativeId: id };
      checkpoint(anchor);
      try {
        const result = await native.call("thread/goal/create", { threadId: id, objective }, owner, status.commandPackRevision);
        const goal = result?.goal;
        if (goal?.threadId === id && goal.objective === objective && goal.status === "active") {
          return { ...anchor, receiptState: "accepted" };
        }
      } catch (error) {
        if (error instanceof HttpError) throw error;
        if (error.code === "CATALOG_STALE") throw new HttpError(409, "CATALOG_STALE", "命令包已更新，请刷新后重新确认");
        if (Object.hasOwn(rejections, error.code)) throw new HttpError(409, error.code, rejections[error.code]);
        if ([403, 409].includes(error.upstreamStatus)) {
          throw new HttpError(409, "CODEX_OWNER_CHANGED", "原 Codex 桌面连接已变化");
        }
        if (error.upstreamStatus === 422 || error.code === "CODEX_GOAL_REJECTED") {
          throw new HttpError(422, "CODEX_GOAL_REJECTED", "原 Codex 桌面拒绝了目标");
        }
      }
      return { ...anchor, receiptState: "uncertain", error: "CODEX_GOAL_UNCERTAIN" };
    },
  };
}
