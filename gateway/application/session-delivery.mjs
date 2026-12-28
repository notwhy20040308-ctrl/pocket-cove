import { randomUUID } from "node:crypto";
import { supportsQueuePromotion } from "./send-modes.mjs";
import { normalizeDeliveryReceipt } from "../contracts/delivery-receipt.mjs";

// The stores own operation identity and persistence. The platform peer supplies native facts.
export function sessionDelivery({ coordination, lifecycle, sends, holdSessionWrites }) {
  const observers = new Map();
  const recoveries = new Map();
  const activeIds = new Set();
  let retryAt = 0;
  function storageFailure(error) {
    retryAt = Date.now() + 5000;
    console.error("会话投递调度失败，5 秒后重试", error);
  }
  const timer = setInterval(() => {
    if (Date.now() < retryAt) return;
    if (observers.size === 0 && recoveries.size === 0 && sends.hasDueWork && !sends.hasDueWork()) return;
    try {
      const prepared = holdSessionWrites ? [] : sends.pendingRecovery(4);
      for (const entry of prepared) {
        const { sessionId, clientOpId } = entry;
        if (recoveries.has(clientOpId)) continue;
        const job = Promise.resolve().then(() => coordination.peer(sessionId).send({ ...entry, recovery: true })).catch(error => {
          if (error?.code !== "QUEUE_BUSY") sends.failRecovery(sessionId, clientOpId, error);
        }).catch(storageFailure).finally(() => { recoveries.delete(clientOpId); sends.touchWake?.(); });
        recoveries.set(clientOpId, job);
      }
      const available = 4 - observers.size;
      if (!available) return;
      const dueItems = sends.takeDue(available, activeIds);
      for (const { operationId, sessionId } of dueItems) {
        activeIds.add(operationId);
        const job = Promise.resolve().then(async () => {
          const fact = await coordination.peer(sessionId).observe(operationId, { wakeQueue: true });
          sends.observe(operationId, fact);
        }).catch(() => {
          // takeDue has persisted the next observation time with exponential backoff.
        }).finally(() => {
          activeIds.delete(operationId);
          observers.delete(operationId);
          sends.settleUnconfirmed(sessionId, operationId);
          sends.touchWake?.();
        }).catch(storageFailure);
        observers.set(operationId, job);
      }
      if (!prepared.length && !dueItems.length && observers.size === 0 && recoveries.size === 0) {
        sends.scheduleIdleWake?.();
      }
    } catch (error) { storageFailure(error); }
  }, 250);
  timer.unref();

  async function withdraw(session, previous, promote) {
    const id = previous.operationId;
    const input = sends.recallFor?.(id);
    if (promote && (!input || !["accepted", "queued"].includes(previous.receiptState))) return { changed: false };
    const peer = coordination.peer(session);
    const restoreQueue = sends.pauseQueue?.(session);
    try {
      if (promote && !supportsQueuePromotion(await peer.describe())) return { changed: false };
      let changed = sends.cancelWaiting(session, id);
      if (!changed && !holdSessionWrites && previous.admissionId) {
        const admissionId = sends.cancelableAdmissionId(session, id);
        if (admissionId && admissionId === previous.admissionId) {
          const deleted = await peer.cancelNativeQueued(admissionId).catch(() => false);
          if (deleted) changed = sends.cancelNativeWaiting(session, id, admissionId);
        }
      }
      if (!changed && !promote) changed = sends.get(id)?.reasonCode === "QUEUE_CLEARED";
      if (!changed) return { changed: false };
      coordination.invalidateDirectory?.();
      const recalledInput = coordination.formatRecalledInput?.(session, input, "queued");
      const result = { changed, recalledInput };
      if (promote) {
        try {
          const expectedTurnId = await peer.activeTurn() ?? null;
          result.promoted = await peer.steer({ operationId: randomUUID(), expectedTurnId,
            text: input.text, attachmentIds: input.attachmentIds });
        } catch (error) {
          result.promotionError = { status: error.status ?? 502, code: error.code ?? "PROMOTE_FAILED",
            message: error.message ?? "消息已撤回，即时发送失败" };
          if (error.receipt) result.promoted = normalizeDeliveryReceipt(error.receipt);
        }
      }
      return result;
    } finally { restoreQueue?.(); }
  }
  return {
    create(input) {
      return lifecycle.run("create", input, provision => coordination.createSession(input, provision));
    },
    send(peer, input, queued) {
      return queued ? peer.enqueue(input) : peer.send(input);
    },
    async queueAction(session, operationId, action) {
      const previous = sends.get(operationId);
      const activeMode = previous?.effectiveMode ?? previous?.requestedMode;
      const isQueueOp = activeMode === "queue" || (activeMode == null && Boolean(previous?.admissionId));
      const isDismissibleSteer = activeMode === "steer" && (action === "skip" || action === "check");
      if (previous?.sessionId !== session || (!isQueueOp && !isDismissibleSteer)) return;
      let change = {};
      if (action === "check") {
        const fact = await coordination.peer(session).observe(operationId);
        sends.observe(operationId, fact);
      } else if (action === "cancel" || action === "promote") {
        change = await withdraw(session, previous, action === "promote");
      } else {
        change.changed = sends.settleUnconfirmed(session, operationId, 0, "skipped");
        if (change.changed) coordination.invalidateDirectory?.();
      }
      const receipt = normalizeDeliveryReceipt(sends.get(operationId));
      const input = change.recalledInput;
      return { ...change, receipt: input ? { ...receipt, text: input.text,
        ...(input.attachments ? { attachments: input.attachments } : {}) } : receipt };
    },
    receipt(id, byReference = false, options) {
      return normalizeDeliveryReceipt(byReference ? sends.getReference(id, options) : sends.get(id, options));
    },
    stop() { clearInterval(timer); },
    settled() { return Promise.allSettled([...recoveries.values(), ...observers.values()]); },
  };
}
