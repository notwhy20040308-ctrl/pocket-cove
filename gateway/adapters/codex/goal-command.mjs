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

async function resumeNotLoadedThread(native, owner, threadId) {
  const current = await native.call("thread/read", { threadId, includeTurns: false }, owner).catch(() => undefined);
  const thread = current?.thread;
  if (thread?.id !== threadId) return false;
  if (["idle", "active"].includes(thread.status?.type)) return true;
  if (thread.status?.type !== "notLoaded") return false;
  const resumed = await native.call("thread/resume", { threadId, excludeTurns: true }, owner).catch(() => undefined);
  if (resumed?.thread?.id === threadId && ["idle", "active"].includes(resumed.thread.status?.type)) return true;
  const reloaded = await native.call("thread/read", { threadId, includeTurns: false }, owner).catch(() => undefined);
  return reloaded?.thread?.id === threadId && ["idle", "active"].includes(reloaded.thread.status?.type);
}

export async function clearDesktopGoal(native, owner, threadId) {
  const clearChecked = () => native.call("thread/goal/clear-checked", { threadId }, owner);
  try {
    let result;
    try {
      result = await clearChecked();
    } catch (error) {
      if (error?.code === "CODEX_GOAL_UNAVAILABLE" && typeof native.status === "function") {
        const status = await native.status(owner).catch(() => undefined);
        if (status?.canResumeThread === true && await resumeNotLoadedThread(native, owner, threadId)) {
          result = await clearChecked();
        } else {
          throw error;
        }
      } else {
        throw error;
      }
    }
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
  if (status?.goalCommandVersion !== 1 || !id) return desktopGoalEntry;
  const session = lookup ? await lookup(id).catch(() => undefined) : undefined;
  if (session?.archived) return { ...desktopGoalEntry, description: "会话已归档，当前仅支持只读查看" };
  if (session?.writable === false) return { ...desktopGoalEntry, description: "当前会话仅支持只读查看，请在 Codex 桌面设置目标" };
  const threadType = thread?.status?.type;
  const loaded = threadType === "idle" || threadType === "active";
  const resumable = threadType === "notLoaded" && status?.canResumeThread === true;
  if (!loaded && !resumable) {
    return threadType === "notLoaded"
      ? { ...desktopGoalEntry, description: "当前桌面连接无法唤醒未载入会话，请在 Codex 桌面设置目标" }
      : desktopGoalEntry;
  }
  if (loaded) {
    const snapshot = await native.call("thread/goal/get", { threadId: id }, owner).catch(() => undefined);
    if (!validGoalSnapshot(snapshot, id)) return desktopGoalEntry;
  }
  return {
    ...desktopGoalEntry, description: "设置并开始 Codex 目标", executionKind: "rpc_action",
    definition: ["thread/goal/create", status.goalCommandVersion, ownerRevision],
    async execute(text, checkpoint) {
      const objective = text.trim();
      if (!validGoalObjective(objective)) {
        throw new HttpError(422, "INVALID_COMMAND_ARGS", "请输入 1 至 4000 个字符的目标");
      }
      const meta = await lookup(id);
      if (meta?.archived) throw new HttpError(409, "SESSION_READ_ONLY", "会话已归档");
      if (meta?.writable === false) throw new HttpError(409, "SESSION_READ_ONLY", "当前会话仅支持只读查看");
      const anchor = { ownerRevision, nativeId: id };
      checkpoint(anchor);
      const createGoal = () => native.call("thread/goal/create", { threadId: id, objective }, owner, status.commandPackRevision);
      try {
        let result;
        try {
          result = await createGoal();
        } catch (error) {
          if (error?.code === "CODEX_GOAL_UNAVAILABLE" && status?.canResumeThread === true &&
              await resumeNotLoadedThread(native, owner, id)) {
            result = await createGoal();
          } else {
            throw error;
          }
        }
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
