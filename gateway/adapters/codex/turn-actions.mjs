import { HttpError } from "../../shared/common.mjs";
import { incompleteTurnInput } from "../../contracts/turn-actions.mjs";

const changed = () => new HttpError(409, "TURN_CHANGED", "会话轮次或队列已变化，请重新打开菜单");
const unconfirmed = () => new HttpError(502, "ROLLBACK_UNCONFIRMED", "回滚回执待核对");

function userInputs(turn) {
  const inputs = (turn?.items ?? []).filter(item => item.type === "userMessage").map(item => {
    if (typeof item.id !== "string" || !item.id) throw changed();
    const part = item.content?.[0];
    const plain = item.content?.length === 1 && part?.type === "text" &&
      typeof part.text === "string" && !part.text_elements?.length && !part.textElements?.length;
    const text = (item.content ?? []).filter(part => part?.type === "text" && typeof part.text === "string")
      .map(part => part.text).join("\n").replace(/^【AgentPocket(?: 协作)? [^】\n]+】\r?\n/, "");
    return { role: "user", id: item.id, turnId: turn.id,
      text,
      [incompleteTurnInput]: !plain };
  });
  if (new Set(inputs.map(item => item.id)).size !== inputs.length) throw changed();
  return inputs;
}

async function turnPage(call, id, { cursor, limit, itemsView = "full" }) {
  const page = await call("thread/turns/list", { threadId: id, limit, sortDirection: "desc", itemsView,
    ...(cursor && { cursor }) });
  if (!Array.isArray(page?.data)) throw new HttpError(409, "TURN_UNAVAILABLE", "原生轮次暂不可读");
  return page;
}

async function selectedTurn(call, id, selection, displayedTurnId) {
  const { turnId, messageId } = selection;
  const selected = Boolean(turnId || messageId);
  const first = await turnPage(call, id, { limit: selected ? 64 : 2 });
  const head = first.data[0];
  const headInputs = userInputs(head);
  const latest = headInputs.at(-1) ?? null;
  if (!selected) {
    return { head, latest, target: headInputs[0] ?? null, candidates: headInputs, predecessor: first.data[1]?.id ?? null };
  }
  const requestedTurn = turnId ?? displayedTurnId;
  const visited = new Set();
  let page = first;
  while (true) {
    const index = page.data.findIndex(turn => requestedTurn ? turn.id === requestedTurn :
      turn.items?.some(item => item.type === "userMessage" && item.id === messageId));
    if (index >= 0) {
      const { nextCursor } = page;
      const turn = page.data[index];
      let next = page.data[index + 1];
      if (!next && nextCursor && !visited.has(nextCursor))
        [next] = (await turnPage(call, id, { cursor: nextCursor, limit: 1, itemsView: "notLoaded" })).data;
      if ((nextCursor && !next?.id) || next?.id === turn.id)
        throw new HttpError(409, "TURN_UNAVAILABLE", "原生回滚边界暂不可确认");
      const candidates = userInputs(turn);
      const target = messageId ? candidates.find(item => item.id === messageId) ??
        (displayedTurnId === turn.id ? candidates[0] : null) : candidates[0];
      return { head, latest, target, candidates, predecessor: next?.id ?? null };
    }
    const cursor = page.nextCursor;
    if (!cursor) return { head, latest, target: null, candidates: [] };
    if (visited.has(cursor)) throw new HttpError(409, "TURN_UNAVAILABLE", "原生轮次暂不可读");
    visited.add(cursor);
    page = await turnPage(call, id, { cursor, limit: 64 });
  }
}

const terminalHeadStatuses = new Set(["completed", "interrupted", "failed"]);

export async function codexTurnFacts(call, id, selection = {}, {
  allowReset = true, displayedTurnId, allowInterruptedRollback = true,
} = {}) {
  const { thread } = await call("thread/read", { threadId: id, includeTurns: false });
  if (thread?.id !== id) throw new HttpError(409, "CODEX_OWNER_CHANGED", "当前连接无法确认原会话");
  const reset = allowReset && thread.cwd && thread.model ? { cwd: thread.cwd, model: thread.model, effort: thread.reasoningEffort,
    modelProvider: thread.modelProvider, historyMode: thread.historyMode } : undefined;
  if (thread.historyMode !== "paginated") return { reset, rollbackSupported: false, rollbackReason: "此会话使用旧版历史格式" };
  const facts = await selectedTurn(call, id, selection, displayedTurnId);
  const idle = ["idle", "notLoaded"].includes(thread.status?.type);
  const queue = await call("thread/queue/list", { threadId: id, limit: 1 }).catch(() => undefined);
  const queueReadable = Array.isArray(queue?.data);
  const empty = queueReadable && queue.data.length === 0 && !queue.nextCursor;
  const found = facts.target || (!selection.messageId && facts.candidates?.length);
  const headStatus = facts.head?.status;
  const nonCompletedTerminal = headStatus === "interrupted" || headStatus === "failed";
  const headSettled = terminalHeadStatuses.has(headStatus);
  const readyReason = !queueReadable ? "当前连接无法确认 Codex 原生队列" :
    !idle || !headSettled ? "请等当前轮次结束" :
    !empty ? "请先处理已排队的输入" : !found ? "找不到所选用户输入" : null;
  const legacyInterruptedBlock = !allowInterruptedRollback && nonCompletedTerminal;
  const rollbackReason = readyReason || (legacyInterruptedBlock
    ? "此轮已中断，重启 Codex 桌面桥后可原位回滚重发" : null);
  const interruptedEditReason = readyReason || (facts.target?.turnId !== facts.head?.id || facts.candidates.length !== 1
    ? "中断后只能编辑这一轮的单条原始输入" : null);
  return { reset, head: facts.head?.id ?? null, latest: facts.latest, target: facts.target, candidates: facts.candidates,
    predecessor: facts.predecessor, rollbackWholeTurn: true,
    rollbackPreview: { fileChanges: [], userInputCount: facts.candidates.length },
    canRollback: !rollbackReason, rollbackSupported: queueReadable, rollbackAnyUserTurn: true, matchNativeTurnIds: true,
    unloaded: thread.status?.type === "notLoaded", rollbackReason,
    ...(legacyInterruptedBlock && { interruptedEditReason }) };
}

export async function revertCodexHistory(call, id, expectedHead, beforeTurnId, queueWaiting = () => false, messageId) {
  const verify = () => codexTurnFacts(call, id, { turnId: beforeTurnId, messageId }, { allowReset: false });
  let facts = await verify();
  if (facts.unloaded && facts.canRollback && facts.head === expectedHead && !queueWaiting()) {
    await call("thread/resume", { threadId: id, excludeTurns: true });
    facts = await verify();
  }
  if (facts.unloaded || !facts.canRollback || facts.head !== expectedHead || queueWaiting()) {
    throw changed();
  }
  const { thread } = await call("thread/read", { threadId: id, includeTurns: false });
  if (thread?.id !== id || thread.status?.type !== "idle" || queueWaiting()) throw changed();
  const native = await call("thread/revert", { threadId: id, beforeTurnId }).catch(() => { throw unconfirmed(); });
  if (native?.thread?.id !== id) throw unconfirmed();
  const after = await turnPage(call, id, { limit: 1, itemsView: "notLoaded" }).catch(() => { throw unconfirmed(); });
  if ((after.data[0]?.id ?? null) !== facts.predecessor) throw unconfirmed();
  return { removedTurnId: beforeTurnId };
}
