import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { codexAdapter } from "../../gateway/adapters/codex/adapter.mjs";
import { createCoordination } from "../../gateway/application/coordination.mjs";
import { sessionDelivery } from "../../gateway/application/session-delivery.mjs";
import { operations } from "../../gateway/storage/operations.mjs";
import { sessionMutations } from "../../gateway/storage/session-mutations.mjs";
import { HttpError } from "../../gateway/shared/common.mjs";

function makeFixture(t, {
  interruptHandler,
  recallTurnInput,
  pageMessages = [],
  attachmentsMap = new Map(),
} = {}) {
  let root;
  const setup = async () => {
    root = await mkdtemp(join(tmpdir(), "iss271-recall-"));
    let nowMs = Date.UTC(2026, 11, 2, 1, 0, 0);
    const sends = operations(join(root, "operations.sqlite"), () => nowMs);
    const lifecycle = sessionMutations(join(root, "mutations.sqlite"));
    const sessionId = "demo:s1";
    let sessionStatus = "running";
    let currentTurn = "turn-active-1";
    let nextDispatchTurn = "turn-active-1";
    let sendCalls = [];

    const adapter = {
      async describe() {
        return {
          id: sessionId,
          agent: "demo",
          title: "Recall Test",
          updatedAt: new Date().toISOString(),
          status: sessionStatus,
          currentTurnId: sessionStatus === "idle" ? null : currentTurn,
          writable: true,
        };
      },
      async page() {
        return {
          session: await this.describe(),
          messages: pageMessages,
          nextBefore: null,
          latestEventId: "ev-1",
        };
      },
      async validateSend() {
        return {};
      },
      async send(_id, text, opId, _ref, _items, _tracked, mode) {
        sendCalls.push({ text, opId, mode });
        if (sessionStatus === "running" && mode === "queue") {
          throw new HttpError(409, "WAITING_FOR_ACTIVE_TURN", "waiting");
        }
        return { applied: true, turnId: nextDispatchTurn };
      },
      async stop() {
        return { stopped: false, effective: "queue_only", clearedQueueCount: 0 };
      },
      async interrupt(_id, input) {
        if (interruptHandler) return interruptHandler(input);
        return { stopped: true, effective: "native_interrupt", interruptedTurnId: input.expectedTurnId ?? currentTurn, clearedQueueCount: 0 };
      },
      ...(recallTurnInput ? { recallTurnInput } : {}),
    };

    const platform = {
      id: "demo",
      session: adapter,
      capabilities: {
        attachmentMode: "local_path",
        batchQueuedTextAtTurnEnd: true,
        canInterrupt: true,
        canSteer: true,
      },
    };
    const registry = {
      get: (id) => (id === "demo" ? platform : undefined),
      parse: (key) => (key === sessionId ? { platform, id: "s1" } : undefined),
      values: () => [platform],
    };
    const files = {
      resolve: (ids) => ids.map((id) => {
        const found = attachmentsMap.get(id);
        if (!found) throw new HttpError(404, "ATTACHMENT_NOT_FOUND", "missing");
        return found;
      }),
      rememberDesktop: () => {},
    };

    const coordination = createCoordination({ registry, deliveries: sends, files });
    const delivery = sessionDelivery({ coordination, lifecycle, sends, holdSessionWrites: false });
    t.after(async () => {
      delivery.stop();
      await delivery.settled();
      await sends.close();
      await lifecycle.close();
      await rm(root, { recursive: true, force: true }).catch(() => {});
    });

    return {
      sessionId,
      sends,
      coordination,
      delivery,
      sendCalls,
      setSessionState(status, turn) {
        sessionStatus = status;
        currentTurn = status === "idle" ? null : turn;
        if (turn) nextDispatchTurn = turn;
      },
      advanceClock(ms) {
        nowMs += ms;
      },
    };
  };
  return setup();
}

test("ISS-271: interrupt_turn with clearQueue:false preserves queued messages and recalls exact gateway-originated turn", async (t) => {
  const f = await makeFixture(t);
  const peer = f.coordination.peer(f.sessionId);

  // Record a gateway-originated active turn in operations ledger.
  f.setSessionState("idle", "turn-gw-1");
  await peer.send({ clientOpId: "op-active-turn", text: "重构登录状态机", mode: "queue" });

  // Switch to running and queue two later messages (stay prepared in gateway queue).
  f.setSessionState("running", "turn-gw-1");
  await peer.enqueue({ clientOpId: "op-queued-1", text: "排队的第 1 条消息" });
  await peer.enqueue({ clientOpId: "op-queued-2", text: "排队的第 2 条消息" });

  const stopped = await peer.stop({ mode: "interrupt_turn", expectedTurnId: "turn-gw-1", clearQueue: false });
  assert.equal(stopped.stopped, true);
  assert.equal(stopped.effective, "native_interrupt");
  assert.equal(stopped.clearedQueueCount, 0);
  assert.equal(stopped.recalledInput.source, "interrupted_turn");
  assert.equal(stopped.recalledInput.operationId, "op-active-turn");
  assert.equal(stopped.recalledInput.text, "重构登录状态机");

  // Both queued messages MUST remain untouched in the queue.
  const pending = f.sends.pendingSnapshot(f.sessionId).pendingOperations;
  assert.deepEqual(pending.map((p) => p.operationId), ["op-queued-1", "op-queued-2"]);
});

test("ISS-271: interrupt_turn with clearQueue:false recalls coalesced batch text and preserves later queue", async (t) => {
  const f = await makeFixture(t);
  const peer = f.coordination.peer(f.sessionId);

  // Queue two text messages while running so they coalesce when idle.
  f.setSessionState("running", "turn-prev");
  await peer.enqueue({ clientOpId: "op-batch-1", text: "第一段需求" });
  await peer.enqueue({ clientOpId: "op-batch-2", text: "第二段补充" });

  // Advance past deferPrepared backoff and transition to idle -> coalesced batch dispatches as turn-coalesced-1.
  f.advanceClock(2000);
  f.setSessionState("idle", "turn-coalesced-1");
  const dispatched = await peer.send({ clientOpId: "op-batch-1", text: "第一段需求", mode: "queue" });
  assert.equal(dispatched.receiptState, "applied");
  assert.equal(dispatched.turnId, "turn-coalesced-1");

  // Queue an unrelated message behind the coalesced turn.
  f.setSessionState("running", "turn-coalesced-1");
  await peer.enqueue({ clientOpId: "op-after-batch", text: "后续排队的无关消息" });

  const stopped = await peer.stop({ mode: "interrupt_turn", expectedTurnId: "turn-coalesced-1", clearQueue: false });
  assert.equal(stopped.clearedQueueCount, 0);
  assert.equal(stopped.recalledInput.source, "interrupted_turn");
  assert.equal(stopped.recalledInput.operationId, "op-batch-1");
  assert.match(stopped.recalledInput.text, /第一段需求/);
  assert.match(stopped.recalledInput.text, /第二段补充/);

  // Unrelated queued message stays intact.
  const pending = f.sends.pendingSnapshot(f.sessionId).pendingOperations;
  assert.deepEqual(pending.map((p) => p.operationId), ["op-after-batch"]);
});

test("ISS-271: interrupt_turn with clearQueue:false recalls attachment-only interrupted turn", async (t) => {
  const attachmentsMap = new Map([
    ["att-only", { id: "att-only", name: "screenshot.png", mimeType: "image/png", size: 512, path: "C:/fake/screenshot.png" }],
  ]);
  const f = await makeFixture(t, { attachmentsMap });
  const peer = f.coordination.peer(f.sessionId);

  f.setSessionState("idle", "turn-att-only");
  await peer.send({ clientOpId: "op-att-only", text: "", attachmentIds: ["att-only"], mode: "queue" });

  const stopped = await peer.stop({ mode: "interrupt_turn", expectedTurnId: "turn-att-only", clearQueue: false });
  assert.equal(stopped.recalledInput.source, "interrupted_turn");
  assert.equal(stopped.recalledInput.operationId, "op-att-only");
  assert.equal(stopped.recalledInput.text, "");
  assert.deepEqual(stopped.recalledInput.attachmentIds, ["att-only"]);
  assert.deepEqual(stopped.recalledInput.attachments.map((a) => a.id), ["att-only"]);
});

test("ISS-271: interrupt_turn falls back to adapter history for desktop-originated turns", async (t) => {
  const f = await makeFixture(t, {
    pageMessages: [
      { id: "m-old", role: "user", turnId: "turn-earlier", text: "上一轮桌面输入" },
      {
        id: "m-desk",
        role: "user",
        turnId: "turn-desktop-42",
        text: "桌面端直接发起的任务",
        attachments: [{ id: "desk-att-1", name: "spec.md", mimeType: "text/markdown", size: 88 }],
      },
    ],
  });
  const peer = f.coordination.peer(f.sessionId);

  // Even when a gateway message is queued behind it, clearQueue:false recalls the desktop turn!
  f.setSessionState("running", "turn-desktop-42");
  await peer.enqueue({ clientOpId: "op-q-behind-desktop", text: "手机排队消息不应被误撤" });

  const stopped = await peer.stop({ mode: "interrupt_turn", expectedTurnId: "turn-desktop-42", clearQueue: false });
  assert.equal(stopped.clearedQueueCount, 0);
  assert.equal(stopped.recalledInput.source, "interrupted_turn");
  assert.equal(stopped.recalledInput.text, "桌面端直接发起的任务");
  assert.deepEqual(stopped.recalledInput.attachmentIds, ["desk-att-1"]);
  assert.deepEqual(stopped.recalledInput.attachments.map((a) => a.id), ["desk-att-1"]);

  const pending = f.sends.pendingSnapshot(f.sessionId).pendingOperations;
  assert.deepEqual(pending.map((p) => p.operationId), ["op-q-behind-desktop"]);
});

test("ISS-271: queueAction cancel strictly cancels only the targeted operationId and returns exact recalledInput", async (t) => {
  const attachmentsMap = new Map([
    ["att-q2", { id: "att-q2", name: "log.txt", mimeType: "text/plain", size: 99, path: "C:/fake/log.txt" }],
  ]);
  const f = await makeFixture(t, { attachmentsMap });
  const peer = f.coordination.peer(f.sessionId);

  f.setSessionState("running", "turn-busy");
  await peer.enqueue({ clientOpId: "op-keep-1", text: "保留的第 1 条" });
  await peer.enqueue({ clientOpId: "op-cancel-2", text: "只撤回这一条", attachmentIds: ["att-q2"] });
  await peer.enqueue({ clientOpId: "op-keep-3", text: "保留的第 3 条" });

  const cancelled = await f.delivery.queueAction(f.sessionId, "op-cancel-2", "cancel");
  assert.equal(cancelled.changed, true);
  assert.equal(cancelled.recalledInput.source, "queued");
  assert.equal(cancelled.recalledInput.operationId, "op-cancel-2");
  assert.equal(cancelled.recalledInput.text, "只撤回这一条");
  assert.deepEqual(cancelled.recalledInput.attachmentIds, ["att-q2"]);
  assert.deepEqual(cancelled.recalledInput.attachments.map((a) => a.id), ["att-q2"]);

  const remaining = f.sends.pendingSnapshot(f.sessionId).pendingOperations;
  assert.deepEqual(remaining.map((p) => p.operationId), ["op-keep-1", "op-keep-3"]);
});

test("ISS-271: unconfirmed or queue_only interrupt with clearQueue:false does not falsely recall or wipe queue", async (t) => {
  const f = await makeFixture(t, {
    interruptHandler: async () => ({
      stopped: false,
      effective: "queue_only",
      clearedQueueCount: 0,
    }),
  });
  const peer = f.coordination.peer(f.sessionId);

  f.setSessionState("idle", "turn-unconfirmed");
  await peer.send({ clientOpId: "op-running-turn", text: "正在运行中的轮次", mode: "queue" });

  f.setSessionState("running", "turn-unconfirmed");
  await peer.enqueue({ clientOpId: "op-stay-queued", text: "不应被清空的排队消息" });

  const result = await peer.stop({ mode: "interrupt_turn", expectedTurnId: "turn-unconfirmed", clearQueue: false });
  assert.equal(result.stopped, false);
  assert.equal(result.effective, "queue_only");
  assert.equal(result.clearedQueueCount, 0);
  assert.equal(result.recalledInput, undefined);

  const pending = f.sends.pendingSnapshot(f.sessionId).pendingOperations;
  assert.deepEqual(pending.map((p) => p.operationId), ["op-stay-queued"]);
});

test("ISS-271: codexAdapter.recallTurnInput extracts desktop-originated turn input from rollout", async (t) => {
  const root = await mkdtemp(join(tmpdir(), "iss271-codex-rollout-"));
  t.after(() => rm(root, { recursive: true, force: true }).catch(() => {}));
  const codexHome = join(root, "codex");
  const sessionsDir = join(codexHome, "sessions");
  await mkdir(sessionsDir, { recursive: true });

  const id = "33333333-3333-4333-8333-333333333333";
  const rollout = join(sessionsDir, id + ".jsonl");
  const ts = (n) => new Date(Date.UTC(2026, 11, 2, 0, 0, n)).toISOString();
  await writeFile(rollout, [
    { type: "session_meta", timestamp: ts(1), payload: { id, cwd: root } },
    { type: "event_msg", timestamp: ts(2), payload: { type: "task_started", turn_id: "turn-old" } },
    { type: "response_item", timestamp: ts(3), payload: { type: "message", role: "user", id: "u-old", content: [{ type: "input_text", text: "旧轮次输入" }] } },
    { type: "event_msg", timestamp: ts(4), payload: { type: "task_complete", turn_id: "turn-old" } },
    { type: "event_msg", timestamp: ts(5), payload: { type: "task_started", turn_id: "turn-desktop-live" } },
    { type: "response_item", timestamp: ts(6), payload: { type: "message", role: "user", id: "u-live", content: [{ type: "input_text", text: "请把发布脚本改成跨平台" }] } },
  ].map((row) => JSON.stringify(row)).join("\n") + "\n");

  const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY, title TEXT, updated_at INTEGER, preview TEXT, rollout_path TEXT, archived INTEGER, cwd TEXT);");
  db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,0,?)").run(id, "Codex", Math.floor(Date.parse(ts(6)) / 1000), "", rollout, root);
  db.close();

  const adapter = codexAdapter({ codexHome, stateDir: root });
  t.after(() => adapter.close());

  const recalled = await adapter.recallTurnInput(id, "turn-desktop-live");
  assert.equal(recalled.text, "请把发布脚本改成跨平台");
  assert.deepEqual(recalled.attachmentIds, []);

  const oldRecalled = await adapter.recallTurnInput(id, "turn-old");
  assert.equal(oldRecalled.text, "旧轮次输入");

  const missing = await adapter.recallTurnInput(id, "turn-nonexistent");
  assert.equal(missing, undefined);
});
