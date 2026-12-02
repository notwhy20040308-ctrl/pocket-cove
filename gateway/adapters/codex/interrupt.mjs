import { HttpError } from "../../shared/common.mjs";
import { nativeId } from "../shared/desktop.mjs";

export async function interruptOwnedTurn(rpc, id, expectedTurnId) {
  if (!rpc) return;
  const owned = await rpc.call("thread/read", { threadId: id, includeTurns: false }).catch(() => undefined);
  if (owned?.thread?.id !== id || owned.thread.status?.type !== "active") return;
  const latest = await rpc.call("thread/turns/list", { threadId: id, limit: 1, sortDirection: "desc", itemsView: "notLoaded" })
    .catch(() => undefined);
  const turn = latest?.data?.[0];
  if (turn?.status !== "inProgress" || !nativeId.test(turn.id ?? "")) return;
  if (expectedTurnId && turn.id !== expectedTurnId) {
    throw new HttpError(409, "TURN_CHANGED", "原轮已变化，请刷新后选择中断轮次");
  }
  const acknowledgement = await rpc.call("turn/interrupt", { threadId: id, turnId: turn.id }).catch(() => undefined);
  if (!acknowledgement || typeof acknowledgement !== "object" || Array.isArray(acknowledgement)) {
    throw new HttpError(502, "INTERRUPT_UNCONFIRMED", "Codex 中断回执待核对");
  }
  return { stopped: true, effective: "native_interrupt", interruptedTurnId: turn.id, clearedQueueCount: 0 };
}
