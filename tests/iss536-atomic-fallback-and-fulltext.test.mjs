import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdtempSync, rmSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { operations } from "../gateway/storage/operations.mjs";
import { createCoordination } from "../gateway/application/coordination.mjs";
import { sessionDelivery } from "../gateway/application/session-delivery.mjs";
import { sessionCommandsHttp } from "../gateway/http/session-commands.mjs";
import { sessionRoutes } from "../gateway/http/session-routes.mjs";
import { resolveRuntimeRoute } from "../gateway/http/runtime-routes.mjs";
import { body } from "../gateway/http/request.mjs";
import { json } from "../gateway/http/json-response.mjs";
import { HttpError } from "../gateway/shared/common.mjs";
import { antigravityAgentApi } from "../gateway/adapters/antigravity/native.mjs";

function makeHarness(t, { dbFile, batchQueued = true } = {}) {
  const dir = dbFile ? undefined : mkdtempSync(join(tmpdir(), "iss536-gw-"));
  const file = dbFile ?? join(dir, "operations.sqlite");

  const state = {
    status: "running",
    currentTurnId: "turn-T1",
    writable: true,
    steerError: null,
    steerCalls: [],
    sendCalls: [],
    observeCalls: [],
  };
  let now = Date.now();
  const clock = () => now;

  function build(existingFile) {
    const sends = operations(existingFile, clock);
    const adapter = {
      describe: async (id) => ({
        id: "mock:" + id,
        agent: "mock",
        title: "Mock Session",
        status: state.status,
        currentTurnId: state.currentTurnId,
        writable: state.writable,
        steerConfigured: true,
        steerSupported: true,
        updatedAt: new Date(clock()).toISOString(),
      }),
      list: async () => [],
      validateSend: async () => ({}),
      send: async (id, text, opId, ref, _items, _tracked, mode) => {
        state.sendCalls.push({ id, text, opId, ref, mode });
        return { turnId: "turn-q-" + opId, applied: true };
      },
      canReconcile: () => true,
      observe: async (_id, opId) => {
        state.observeCalls.push(opId);
        return undefined;
      },
      turnControl: {
        has: () => true,
        activeTurn: async () => state.currentTurnId,
        prepareSteer: async (_id, expectedTurnId) => {
          if (state.status === "idle") {
            throw Object.assign(new HttpError(409, "TURN_IDLE", "idle"), { deliveryRejected: true });
          }
          if (state.currentTurnId !== expectedTurnId) {
            throw Object.assign(new HttpError(409, "TURN_CHANGED", "turn changed"), { deliveryRejected: true });
          }
          return { turn: expectedTurnId };
        },
        steer: async (id, expectedTurnId, text, opId, ref) => {
          state.steerCalls.push({ id, expectedTurnId, text, opId, ref });
          if (typeof state.steerError === "function") {
            const err = state.steerError(state.steerCalls.length);
            if (err) throw err;
          } else if (state.steerError) {
            throw state.steerError;
          }
          return { applied: true, turnId: expectedTurnId };
        },
        canStartIdle: () => true,
        prepareIdle: async () => ({ idle: true }),
        startIdle: async (id, text, opId, ref) => {
          state.sendCalls.push({ id, text, opId, ref, mode: "startIdle" });
          return { applied: true, turnId: "turn-idle-" + opId };
        },
        canReconcile: () => true,
      },
    };
    const platform = {
      id: "mock",
      label: "Mock",
      session: adapter,
      capabilities: {
        attachmentMode: "none",
        batchQueuedTextAtTurnEnd: batchQueued,
        acceptsRunningQueue: false,
        canSteer: true,
        canInterrupt: false,
      },
    };
    const registry = {
      get: (id) => (id === "mock" ? platform : undefined),
      values: () => [platform],
      parse: (key) => (key.startsWith("mock:") ? { platform, adapter, id: key.slice(5) } : undefined),
      declaration: () => undefined,
    };
    const lifecycle = { receipt: () => undefined, run: async (_s, _i, fn) => fn({}) };
    const coordination = createCoordination({ registry, deliveries: sends });
    const delivery = sessionDelivery({ coordination, lifecycle, sends, holdSessionWrites: false });
    const sessionCommands = sessionCommandsHttp({ body, json, delivery, lifecycle, sends, holdSessionWrites: false });
    const shutdown = new AbortController();
    const routes = sessionRoutes({
      config: { holdSessionWrites: false },
      gatewayId: "gw-test",
      coordination,
      sessionCommands,
      sends,
      lifecycle,
      streams: new Set(),
      registry,
      shutdown: shutdown.signal,
    });
    const server = createServer(async (req, res) => {
      try {
        const url = new URL(req.url, "http://127.0.0.1");
        const runtime = resolveRuntimeRoute(url);
        await routes.handle(req, res, url, () => {}, runtime, runtime);
      } catch (error) {
        const status = error instanceof HttpError ? error.status : 500;
        json(res, status, { ok: false, error: error?.code ?? "INTERNAL", message: error?.message ?? String(error) });
      }
    });
    return { sends, coordination, delivery, server, shutdown };
  }

  let current = build(file);
  const listen = async () => {
    current.server.listen(0, "127.0.0.1");
    await once(current.server, "listening");
    return `http://127.0.0.1:${current.server.address().port}`;
  };
  let baseUrl;
  const closeCurrent = async () => {
    current.delivery.stop();
    current.shutdown.abort();
    current.server.closeAllConnections?.();
    await new Promise((resolve) => current.server.close(resolve));
    await current.sends.close();
  };
  t.after(async () => {
    await closeCurrent();
    if (dir) rmSync(dir, { recursive: true, force: true });
  });

  return {
    state,
    get sends() { return current.sends; },
    get coordination() { return current.coordination; },
    get delivery() { return current.delivery; },
    advance(ms) { now += ms; },
    async start() { baseUrl = await listen(); return baseUrl; },
    async reopen() {
      await closeCurrent();
      current = build(file);
      baseUrl = await listen();
      return baseUrl;
    },
    async request(method, path, payload) {
      const res = await fetch(baseUrl + path, {
        method,
        headers: payload ? { "Content-Type": "application/json" } : undefined,
        body: payload ? JSON.stringify(payload) : undefined,
      });
      return { status: res.status, body: await res.json() };
    },
  };
}

test("ISS-536 Blocker 1: fingerprint/effectiveMode separation, replay, restart recovery, cancel/promote, and mixed coalescing", async (t) => {
  const h = makeHarness(t);
  await h.start();

  // 1) Pinned steer on T1 when session already moved to T2 -> atomic fallback to queue under SAME operationId & reference
  h.state.status = "running";
  h.state.currentTurnId = "turn-T2";
  const fbRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/steer", {
    operationId: "op-urgent-fb-001",
    mode: "steer",
    expectedTurnId: "turn-T1",
    fallbackToQueue: true,
    text: "紧急阻塞通知一",
  });
  assert.equal(fbRes.status, 202);
  assert.equal(fbRes.body.operationId, "op-urgent-fb-001");
  assert.equal(fbRes.body.requestedMode, "steer");
  assert.equal(fbRes.body.effectiveMode, "queue");
  assert.equal(fbRes.body.fallbackReason, "TURN_CHANGED");
  assert.equal(fbRes.body.receiptState, "accepted");
  assert.equal(fbRes.body.waitReason, "WAITING_FOR_ACTIVE_TURN");
  assert.equal(h.state.steerCalls.length, 0);
  const origRef = fbRes.body.reference;
  assert.ok(origRef);

  // 2) Replaying exact original steer+fallbackToQueue request NEVER re-enters steer and NEVER throws OP_CONFLICT
  h.state.currentTurnId = "turn-T1"; // even if T1 were active again!
  const replayRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/steer", {
    operationId: "op-urgent-fb-001",
    mode: "steer",
    expectedTurnId: "turn-T1",
    fallbackToQueue: true,
    text: "紧急阻塞通知一",
  });
  assert.equal(replayRes.status, 202);
  assert.equal(replayRes.body.replayed, true);
  assert.equal(replayRes.body.operationId, "op-urgent-fb-001");
  assert.equal(replayRes.body.reference, origRef);
  assert.equal(replayRes.body.effectiveMode, "queue");
  assert.equal(h.state.steerCalls.length, 0);

  // 3) Different payload with same operationId strictly rejects 409 OP_CONFLICT
  const conflictRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/steer", {
    operationId: "op-urgent-fb-001",
    mode: "steer",
    expectedTurnId: "turn-T1",
    fallbackToQueue: true,
    text: "篡改后的正文",
  });
  assert.equal(conflictRes.status, 409);
  assert.equal(conflictRes.body.error, "OP_CONFLICT");

  // 4) Add an ordinary queue message right after the fallen-back message, then simulate gateway restart
  const qRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/messages", {
    operationId: "op-normal-q-002",
    mode: "queue",
    text: "普通排队消息二",
  });
  assert.equal(qRes.status, 202);

  await h.reopen();
  // Still persisted & recoverable without OP_CONFLICT; now make session idle and run recovery
  h.state.status = "idle";
  h.state.currentTurnId = null;
  h.advance(31_000);
  const due = h.sends.pendingRecovery(4);
  assert.deepEqual(due.map((r) => r.clientOpId), ["op-urgent-fb-001", "op-normal-q-002"]);
  // Recover head -> coalesces both [op-urgent-fb-001, op-normal-q-002] into one batch!
  await h.coordination.peer("mock:s1").send({ ...due[0], recovery: true });
  assert.equal(h.state.sendCalls.length, 1);
  assert.ok(h.state.sendCalls[0].text.includes("紧急阻塞通知一"));
  assert.ok(h.state.sendCalls[0].text.includes("普通排队消息二"));

  // Coalescing MUST NOT overwrite member requestedMode / fallbackReason / effectiveMode / input_text
  const m1 = h.sends.get("op-urgent-fb-001", { includeText: true });
  const m2 = h.sends.get("op-normal-q-002", { includeText: true });
  assert.equal(m1.requestedMode, "steer");
  assert.equal(m1.effectiveMode, "queue");
  assert.equal(m1.fallbackReason, "TURN_CHANGED");
  assert.equal(m1.text, "紧急阻塞通知一");
  assert.equal(m1.coalescedBatchId, "op-urgent-fb-001");
  assert.equal(m2.requestedMode, "queue");
  assert.equal(m2.fallbackReason, undefined);
  assert.equal(m2.text, "普通排队消息二");
  assert.equal(m2.coalescedBatchId, "op-urgent-fb-001");

  // 5) Cancel on a fallen-back queued item works via queueAction (checks effectiveMode)
  h.state.status = "running";
  h.state.currentTurnId = "turn-T3";
  const fbCancelTarget = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/steer", {
    operationId: "op-urgent-cancel-003",
    mode: "steer",
    expectedTurnId: "turn-OLD",
    fallbackToQueue: true,
    text: "可撤销降级消息",
  });
  assert.equal(fbCancelTarget.status, 202);
  assert.equal(fbCancelTarget.body.effectiveMode, "queue");
  const cancelRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/messages", {
    operationId: "op-cancel-act-003",
    queueAction: { operationId: "op-urgent-cancel-003", action: "cancel" },
  });
  assert.equal(cancelRes.status, 200);
  assert.equal(cancelRes.body.operation.queueDisposition, "cancelled");
  assert.equal(cancelRes.body.recalledInput.text, "可撤销降级消息");
});

test("ISS-536 Blocker 1e & 4: post-dispatch uncertain NEVER falls back; read-only/422 NEVER fall back; unpinned immediate bounded retry", async (t) => {
  const h = makeHarness(t);
  await h.start();

  // Uncertain error during steer dispatch -> stays uncertain, ZERO fallback to queue
  h.state.status = "running";
  h.state.currentTurnId = "turn-U1";
  h.state.steerError = new Error("socket reset mid-flight");
  const uncRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/steer", {
    operationId: "op-uncertain-001",
    mode: "steer",
    expectedTurnId: "turn-U1",
    fallbackToQueue: true,
    text: "超时不确定不得降级",
  });
  assert.equal(uncRes.status, 502);
  const uncRec = h.sends.get("op-uncertain-001");
  assert.equal(uncRec.receiptState, "uncertain");
  assert.equal(uncRec.effectiveMode, "steer");
  assert.equal(uncRec.fallbackReason, undefined);
  assert.equal(h.state.sendCalls.length, 0);

  // mode="queue" with fallbackToQueue: true -> 422 INVALID_SEND_MODE
  const badRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/messages", {
    operationId: "op-bad-mode-001",
    mode: "queue",
    fallbackToQueue: true,
    text: "bad",
  });
  assert.equal(badRes.status, 422);
  assert.equal(badRes.body.error, "INVALID_SEND_MODE");

  // Unpinned runtime mode="immediate" + fallbackToQueue: true -> bounded retries (2 retries = 3 total attempts) then atomic fallback
  h.state.steerCalls.length = 0;
  h.state.steerError = () => Object.assign(new HttpError(409, "TURN_CHANGED", "turn rotated"), { deliveryRejected: true });
  const immRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/messages", {
    operationId: "op-imm-retry-001",
    mode: "immediate",
    fallbackToQueue: true,
    text: "有界重试后同号降级",
  });
  assert.equal(immRes.status, 202);
  assert.equal(h.state.steerCalls.length, 3);
  assert.equal(immRes.body.operationId, "op-imm-retry-001");
  assert.equal(immRes.body.requestedMode, "immediate");
  assert.equal(immRes.body.effectiveMode, "queue");
  assert.equal(immRes.body.fallbackReason, "TURN_CHANGED");

  // P-8RX ① counterexamples: dispatch throwing 502 TURN_CHANGED (deliveryRejected=false),
  // 422 TURN_IDLE (deliveryRejected=false), or 409 TURN_CHANGED without deliveryRejected=true
  // MUST stay uncertain with ZERO retry, ZERO fallback, and ZERO second dispatch.
  for (const [tag, errFactory] of [
    ["502-tc-false", () => Object.assign(new HttpError(502, "TURN_CHANGED", "upstream 502"), { deliveryRejected: false })],
    ["422-ti-false", () => Object.assign(new HttpError(422, "TURN_IDLE", "validation 422"), { deliveryRejected: false })],
    ["409-tc-unset", () => new HttpError(409, "TURN_CHANGED", "ambiguous post-send 409")],
    ["409-tc-false", () => Object.assign(new HttpError(409, "TURN_CHANGED", "explicit not rejected"), { deliveryRejected: false })],
  ]) {
    h.state.steerCalls.length = 0;
    h.state.sendCalls.length = 0;
    h.state.steerError = errFactory;
    const pinnedRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/steer", {
      operationId: `op-p8rx-pin-${tag}`,
      mode: "steer",
      expectedTurnId: "turn-U1",
      fallbackToQueue: true,
      text: `no-fallback-${tag}`,
    });
    assert.ok(pinnedRes.status >= 400);
    assert.equal(h.state.steerCalls.length, 1, `pinned ${tag} must not retry`);
    assert.equal(h.state.sendCalls.length, 0, `pinned ${tag} must not fallback to queue`);
    const rec = h.sends.get(`op-p8rx-pin-${tag}`);
    assert.equal(rec.receiptState, "uncertain");
    assert.equal(rec.effectiveMode, "steer");
    assert.equal(rec.fallbackReason, undefined);

    h.state.steerCalls.length = 0;
    h.state.sendCalls.length = 0;
    const immFailRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/messages", {
      operationId: `op-p8rx-imm-${tag}`,
      mode: "immediate",
      fallbackToQueue: true,
      text: `no-retry-imm-${tag}`,
    });
    assert.ok(immFailRes.status >= 400);
    assert.equal(h.state.steerCalls.length, 1, `unpinned immediate ${tag} must not retry`);
    assert.equal(h.state.sendCalls.length, 0, `unpinned immediate ${tag} must not fallback to queue`);
    const immRec = h.sends.get(`op-p8rx-imm-${tag}`);
    assert.equal(immRec.receiptState, "uncertain");
    assert.equal(immRec.effectiveMode, "steer");
    assert.equal(immRec.fallbackReason, undefined);
  }

  // Read-only session rejects 409 SESSION_READ_ONLY without falling back
  h.state.writable = false;
  const roRes = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/messages", {
    operationId: "op-readonly-001",
    mode: "immediate",
    fallbackToQueue: true,
    text: "readonly",
  });
  assert.equal(roRes.status, 409);
  assert.equal(roRes.body.error, "SESSION_READ_ONLY");
});

test("ISS-536 Blocker 2: Antigravity native-delivery rejects pinned expectedTurnId on idle with TURN_IDLE", async (t) => {
  const id = "ag-pinned-test";
  const calls = [];
  const hub = createServer(async (req, res) => {
    const method = req.url.split("/").at(-1);
    let raw = "";
    for await (const c of req) raw += c;
    calls.push({ method, body: JSON.parse(raw) });
    const responses = {
      GetAllCascadeTrajectories: { trajectorySummaries: { [id]: { status: "CASCADE_RUN_STATUS_IDLE", stepCount: 2 } } },
      SendUserCascadeMessage: {},
    };
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(responses[method]));
  });
  hub.listen(0, "127.0.0.1");
  await once(hub, "listening");
  t.after(() => { hub.closeAllConnections(); return new Promise((resolve) => hub.close(resolve)); });

  const native = antigravityAgentApi({ sessions: [id] });
  const selection = { connection: { httpPort: hub.address().port, csrfToken: "tok" } };

  // Strict pinned expectedTurnId (fallbackToQueue: true) on idle MUST reject with TURN_IDLE and deliveryRejected=true, ZERO SendUserCascadeMessage
  await assert.rejects(
    native.steer(id, "pinned-turn-1", "urgent", "P-1A", { ...selection, strictTurnPin: true }),
    (err) => err instanceof HttpError && err.code === "TURN_IDLE" && err.deliveryRejected === true,
  );
  assert.equal(calls.some((c) => c.method === "SendUserCascadeMessage"), false);

  // Legacy mobile steer without strictTurnPin preserves ISS-052 steer->startIdle behavior
  const legacyIdle = await native.steer(id, "pinned-turn-1", "legacy mobile", "P-1L", selection);
  assert.equal(legacyIdle.idleAdmissionConfirmed, true);
  assert.equal(calls.filter((c) => c.method === "SendUserCascadeMessage").length, 1);

  // Unpinned (null) on idle preserves startIdle behavior
  const idleStarted = await native.steer(id, null, "start idle", "P-1B", selection);
  assert.equal(idleStarted.idleAdmissionConfirmed, true);
  assert.equal(calls.filter((c) => c.method === "SendUserCascadeMessage").length, 2);
});

test("ISS-536 Blocker 3: runtime-only fullQueueText (>12 items, untruncated), includeText=1, and 8x1000-CJK 16KiB [5, 3] ordered batches", async (t) => {
  const h = makeHarness(t);
  await h.start();
  h.state.status = "running";
  h.state.currentTurnId = "turn-LONG";

  // Enqueue 14 messages (> old LIMIT 13), first 8 are 1000-CJK-char receipts
  const refs = [];
  for (let i = 1; i <= 14; i++) {
    const bodyText = `回执#${String(i).padStart(2, "0")}-` + "字".repeat(980) + `-TAIL-${i}`;
    const res = await h.request("POST", "/api/runtime/v1/sessions/mock%3As1/messages", {
      operationId: `op-full-${String(i).padStart(2, "0")}`,
      mode: "queue",
      text: bodyText,
    });
    assert.equal(res.status, 202);
    refs.push(res.body.reference);
  }

  // Mobile /api/agents/... ignores fullQueueText=1 -> capped at 12 items & 600 chars
  const mobStatus = await h.request("GET", "/api/agents/sessions/mock%3As1/status?fullQueueText=1");
  assert.equal(mobStatus.status, 200);
  assert.equal(mobStatus.body.pendingOperations.length, 12);
  assert.equal(mobStatus.body.pendingOperationsTruncated, true);
  assert.equal(mobStatus.body.pendingOperations[0].textTruncated, true);
  assert.equal(mobStatus.body.pendingOperations[0].text.length, 600);

  // Runtime /api/runtime/v1/... with fullQueueText=1 -> all 14 items untruncated
  const rtStatus = await h.request("GET", "/api/runtime/v1/sessions/mock%3As1/status?fullQueueText=1");
  assert.equal(rtStatus.status, 200);
  assert.equal(rtStatus.body.pendingOperations.length, 14);
  assert.equal(rtStatus.body.pendingOperationsTruncated, undefined);
  assert.equal(rtStatus.body.pendingOperations[13].textTruncated, undefined);
  assert.ok(rtStatus.body.pendingOperations[13].text.endsWith("-TAIL-14"));

  // Runtime includeText=1 returns full text; mobile ignores includeText=1
  const rtOp = await h.request("GET", `/api/runtime/v1/operations/op-full-14?includeText=1`);
  assert.equal(rtOp.status, 200);
  assert.ok(rtOp.body.text.endsWith("-TAIL-14"));
  const rtByRef = await h.request("GET", `/api/runtime/v1/operations/by-ref/${refs[13]}?includeText=1`);
  assert.equal(rtByRef.status, 200);
  assert.ok(rtByRef.body.text.endsWith("-TAIL-14"));
  const mobOp = await h.request("GET", `/api/operations/op-full-14?includeText=1`);
  assert.equal(mobOp.status, 200);
  assert.equal(mobOp.body.text, undefined);

  // Separate session: exact 8 x 1000-CJK messages -> 16KiB batch splits strictly [5, 3] in original order
  for (let i = 1; i <= 8; i++) {
    const bodyText = `批测试${i}:` + "汉".repeat(990) + `END${i}`;
    const r = await h.request("POST", "/api/runtime/v1/sessions/mock%3Abatch8/messages", {
      operationId: `op-batch8-0${i}`,
      mode: "queue",
      text: bodyText,
    });
    assert.equal(r.status, 202);
  }
  h.state.sendCalls.length = 0;
  h.state.status = "idle";
  h.state.currentTurnId = null;
  for (let round = 0; round < 5; round++) {
    h.advance(31_000);
    const items = h.sends.pendingRecovery(16).filter((e) => e.sessionId === "mock:batch8");
    if (!items.length) break;
    await h.coordination.peer("mock:batch8").send({ ...items[0], recovery: true });
  }
  const b8Calls = h.state.sendCalls.filter((c) => c.id === "batch8");
  assert.equal(b8Calls.length, 2);
  assert.ok(b8Calls[0].text.startsWith("合并 5 条排队消息："));
  assert.ok(b8Calls[0].text.includes("END1") && b8Calls[0].text.includes("END5") && !b8Calls[0].text.includes("END6"));
  assert.ok(b8Calls[1].text.startsWith("合并 3 条排队消息："));
  assert.ok(b8Calls[1].text.includes("END6") && b8Calls[1].text.includes("END8"));
});
