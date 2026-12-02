import assert from "node:assert/strict";
import { createServer } from "node:http";
import { once } from "node:events";
import { appendFile, mkdir, mkdtemp, rename, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { tmpdir } from "node:os";

test("Antigravity native interruptTurn + unified queue cancel & interrupt recall (IDEA-003 / IDEA-004)", { timeout: 20000 }, async (t) => {
  const base = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(base, { recursive: true });
  const dir = await mkdtemp(join(base, "ag-interrupt-"));
  const id = "local-antigravity-interrupt";
  const brain = join(dir, "brain");
  const logs = join(brain, id, ".system_generated", "logs");
  const history = join(logs, "transcript.jsonl");
  await mkdir(logs, { recursive: true });
  await writeFile(history, "");

  const route = "/api/agents/sessions/antigravity%3A" + id;
  let running = true;
  let failCancel = false;
  let delayCancelReply = 0;
  const activeTurnId = "exec-ag-100";
  const cancelCalls = [];
  const sentInputs = [];
  const nativeSteps = [
    {
      type: "CORTEX_STEP_TYPE_USER_INPUT",
      status: "CORTEX_STEP_STATUS_DONE",
      metadata: { executionId: activeTurnId, createdAt: new Date().toISOString() },
      userInput: { userResponse: "[来自手机 AgentPocket · P-1]\n正在运行的那条消息" },
    },
    {
      type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE",
      status: "CORTEX_STEP_STATUS_GENERATING",
      metadata: { executionId: activeTurnId, createdAt: new Date().toISOString() },
      plannerResponse: { response: "正在思考…" },
    },
  ];

  const hub = createServer(async (req, res) => {
    let body = "";
    for await (const chunk of req) body += chunk;
    const payload = JSON.parse(body || "{}");
    const reply = (v, status = 200) => res.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(v));
    const method = req.url.split("/").at(-1);
    if (method === "GetAllCascadeTrajectories") {
      return reply({
        trajectorySummaries: {
          [id]: {
            status: running ? "CASCADE_RUN_STATUS_RUNNING" : "CASCADE_RUN_STATUS_IDLE",
            stepCount: nativeSteps.length,
          },
        },
      });
    }
    if (method === "GetCascadeTrajectorySteps") {
      const from = payload.stepOffset ?? 0;
      return reply({ steps: nativeSteps.slice(from, payload.limit ? from + payload.limit : undefined) });
    }
    if (method === "SendUserCascadeMessage") {
      sentInputs.push(payload);
      const createdAt = new Date().toISOString();
      nativeSteps.push({
        type: "CORTEX_STEP_TYPE_USER_INPUT",
        status: "CORTEX_STEP_STATUS_DONE",
        metadata: { executionId: activeTurnId, createdAt },
        userInput: { userResponse: payload.items[0].text },
      });
      await appendFile(history, JSON.stringify({
        step_index: nativeSteps.length - 1, type: "USER_INPUT", status: "DONE", source: "USER_EXPLICIT",
        content: payload.items[0].text, created_at: createdAt,
      }) + "\n");
      return reply({});
    }
    if (method === "CancelCascadeInvocation") {
      cancelCalls.push(payload);
      if (failCancel) return reply({ message: "upstream boom" }, 500);
      running = false;
      if (delayCancelReply) await new Promise(resolve => setTimeout(resolve, delayCancelReply));
      return reply({});
    }
    return reply({}, 404);
  });
  hub.listen(0, "127.0.0.1");
  await once(hub, "listening");

  const connectionFile = join(dir, "owner.json");
  await writeFile(connectionFile, JSON.stringify({ httpPort: hub.address().port, csrfToken: "fixture-csrf", lsVersion: "2.34.0" }));

  const appKey = "ag-interrupt-test-key";
  const summaries = new DatabaseSync(join(dir, "conversation_summaries.db"));
  summaries.exec("CREATE TABLE conversation_summaries(conversation_id TEXT PRIMARY KEY,title TEXT,status TEXT,step_count INTEGER,not_fully_idle INTEGER)");
  t.after(() => summaries.close());
  const gateway = await createGateway({
    appKey,
    stateDir: join(dir, "runtime"),
    codexHome: dir,
    antigravityBrain: brain,
    antigravityAgentApi: { connectionFile, sessions: new Set([id]) },
    usageHeatmapPrewarm: false,
  });
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  const baseUrl = `http://127.0.0.1:${gateway.server.address().port}`;

  t.after(async () => {
    await gateway.close();
    hub.closeAllConnections();
    hub.close();
  });

  async function req(method, path, body) {
    const res = await fetch(baseUrl + path, {
      method,
      headers: {
        "X-Pocket-App-Key": appKey,
        ...(body !== undefined ? { "Content-Type": "application/json" } : {}),
      },
      body: body !== undefined ? JSON.stringify(body) : undefined,
    });
    return { status: res.status, json: await res.json() };
  }

  // 1. Running Antigravity session surfaces interruptTurn capability
  const desc = await req("GET", route);
  assert.equal(desc.status, 200);
  assert.equal(desc.json.status, "running");
  assert.equal(desc.json.currentTurnId, activeTurnId);
  assert.ok(desc.json.capabilities.includes("interruptTurn"), `Expected interruptTurn in ${desc.json.capabilities}`);

  // 2. Stale expectedTurnId returns 409 TURN_CHANGED without calling CancelCascadeInvocation
  const stale = await req("POST", `${route}/interrupt`, {
    operationId: "op-int-stale",
    mode: "interrupt_turn",
    expectedTurnId: "wrong-turn-id",
  });
  assert.equal(stale.status, 409);
  assert.equal(stale.json.code, "TURN_CHANGED");
  const noTurn = await req("POST", route + "/interrupt", {operationId:"op-int-no-turn", mode:"interrupt_turn"});
  assert.equal(noTurn.status, 409);
  assert.equal(noTurn.json.code, "TURN_CHANGED");
  assert.equal(cancelCalls.length, 0);

  const upload = await fetch(baseUrl + "/api/attachments", {
    method: "POST", body: "image",
    headers: { "X-Pocket-App-Key": appKey, "Content-Type": "image/png", "X-Attachment-Name": "recall.png", "X-Attachment-Session": "antigravity:" + id },
  });
  assert.equal(upload.status, 201);
  const { attachment } = await upload.json();

  // While the Hub is disconnected the gateway still owns this cancellable entry.
  const disconnected = connectionFile + ".offline";
  await rename(connectionFile, disconnected);
  const q1 = await req("POST", `${route}/messages`, {
    operationId: "op-queue-cancel-1",
    clientOpId: "op-queue-cancel-1",
    mode: "queue",
    text: "先别跑，帮我改一下按钮圆角",
    attachments: [attachment.id],
  });
  assert.equal(q1.status, 202);
  assert.equal(sentInputs.length, 0);
  await rename(disconnected, connectionFile);
  const premature = await req("POST", route + "/messages", {
    operationId: "premature-new-turn", mode: "steer", text: "open a new turn",
  });
  assert.equal(premature.status, 409);
  assert.equal(premature.json.code, "TURN_CHANGED");
  assert.equal(sentInputs.length, 0);
  const descWithQueue = await req("GET", route);
  assert.ok(descWithQueue.json.capabilities.includes("cancelQueued"));

  const cancelled = await req("POST", `${route}/messages`, {
    operationId: "op-queue-cancel-action-1",
    clientOpId: "op-queue-cancel-action-1",
    queueAction: { operationId: "op-queue-cancel-1", action: "cancel" },
  });
  assert.equal(cancelled.status, 200);
  assert.equal(cancelled.json.operation.text, "先别跑，帮我改一下按钮圆角");
  assert.equal(cancelled.json.recalledInput.source, "queued");
  assert.equal(cancelled.json.recalledInput.operationId, "op-queue-cancel-1");
  assert.equal(cancelled.json.recalledInput.text, "先别跑，帮我改一下按钮圆角");
  assert.deepEqual(cancelled.json.operation.attachments.map(item => item.id), [attachment.id]);
  assert.deepEqual(cancelled.json.recalledInput.attachments, cancelled.json.operation.attachments);
  assert.deepEqual(cancelled.json.recalledInput.attachmentIds, [attachment.id]);

  // 4. Upstream cancel error returns 502 INTERRUPT_UNCONFIRMED
  failCancel = true;
  const failedInt = await req("POST", `${route}/interrupt`, {
    operationId: "op-int-fail",
    mode: "interrupt_turn",
    expectedTurnId: activeTurnId,
  });
  assert.equal(failedInt.status, 502);
  assert.equal(failedInt.json.code, "INTERRUPT_UNCONFIRMED");
  failCancel = false;

  // 5. Queue another message and call /stop with mode=interrupt_turn & clearQueue=true -> interrupts native & returns recalledInput
  await rename(connectionFile, disconnected);
  const q2 = await req("POST", `${route}/messages`, {
    operationId: "op-queue-clear-2",
    clientOpId: "op-queue-clear-2",
    mode: "queue",
    text: "顺手把夜间对比度也调高一点",
  });
  assert.equal(q2.status, 202);
  await rename(disconnected, connectionFile);

  delayCancelReply = 2100;
  const okInt = await req("POST", `${route}/stop`, {
    operationId: "op-int-ok",
    mode: "interrupt_turn",
    expectedTurnId: activeTurnId,
    clearQueue: true,
  });
  delayCancelReply = 0;
  assert.equal(okInt.status, 200);
  assert.equal(okInt.json.stopped, true);
  assert.equal(okInt.json.effective, "native_interrupt");
  assert.equal(okInt.json.interruptedTurnId, activeTurnId);
  assert.equal(okInt.json.clearedQueueCount, 1);
  assert.equal(okInt.json.recalledInput.source, "queued");
  assert.equal(okInt.json.recalledInput.text, "顺手把夜间对比度也调高一点");
  assert.deepEqual(cancelCalls.at(-1), { cascadeId: id, killBackgroundTasks: false });
  const replay = await req("POST", `${route}/interrupt`, {operationId:"op-int-ok", mode:"interrupt_turn", expectedTurnId:activeTurnId, clearQueue:true});
  assert.equal(replay.status, 200);
  assert.deepEqual(replay.json.recalledInput, okInt.json.recalledInput);
  assert.equal(cancelCalls.length, 2, "calling the alias cannot send another native cancel");

  // 6. After interrupt, session transitions to idle and no longer advertises interruptTurn
  const afterDesc = await req("GET", route);
  assert.equal(afterDesc.status, 200);
  assert.equal(afterDesc.json.status, "idle");
  assert.ok(!afterDesc.json.capabilities.includes("interruptTurn"));

  running = true;
  const input = {operationId:"active-turn-to-recall", mode:"steer", expectedTurnId:activeTurnId, text:"这条原文可以回填"};
  assert.equal((await req("POST", route + "/messages", input)).status, 202);
  let applied;
  for (let i = 0; i < 24; i++) {
    applied = await req("GET", "/api/operations/" + input.operationId);
    if (applied.json.receiptState === "applied") break;
    await new Promise(resolve => setTimeout(resolve, 75));
  }
  assert.equal(applied.json.turnId, activeTurnId);
  const recalled = await req("POST", route + "/interrupt", {
    operationId:"recall-active-turn", expectedTurnId:activeTurnId,
  });
  assert.equal(recalled.status, 200);
  assert.deepEqual(recalled.json.recalledInput, {
    source:"interrupted_turn", operationId:input.operationId, reference:applied.json.reference, text:input.text,
  });
  const defaultAlias = await req("POST", route + "/stop", {
    operationId:"recall-active-turn", mode:"interrupt_turn", expectedTurnId:activeTurnId, clearQueue:false,
  });
  assert.deepEqual(defaultAlias.json.recalledInput, recalled.json.recalledInput);
  assert.equal(cancelCalls.length, 3);

  // The Hub still reports RUNNING for the child after the parent's foreground reply.
  running = true;
  for (const mode of ["steer", "queue"]) {
    await t.test("foreground idle with a native child admits " + mode, async () => {
      const metadata = { executionId: activeTurnId, createdAt: new Date().toISOString() };
      nativeSteps.push(
        { type: "CORTEX_STEP_TYPE_INVOKE_SUBAGENT", status: "CORTEX_STEP_STATUS_DONE", metadata },
        { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", metadata,
          plannerResponse: { response: "已派发，工蜂仍在运行。" } },
      );
      summaries.prepare("INSERT OR REPLACE INTO conversation_summaries VALUES(?,?,?,?,1)")
        .run(id, "Parent", "CASCADE_RUN_STATUS_IDLE", nativeSteps.length);
      const foreground = await req("GET", route);
      assert.deepEqual(foreground.json.extensions, { foregroundStatus: "idle", backgroundActive: true, subagentCount: 0, activeSubagentCount: 0 });
      assert.equal(foreground.json.currentTurnId, null);
      const count = sentInputs.length;
      const text = "下一轮 · " + mode;
      const sent = await req("POST", route + "/messages", { operationId: "background-" + mode, mode, text });
      assert.equal(sent.status, 202, JSON.stringify(sent.json));
      assert.equal(sentInputs.length, count + 1);
      assert.equal(sentInputs.at(-1).deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
      assert.ok(sentInputs.at(-1).items[0].text.endsWith("\n" + text));
      assert.equal(cancelCalls.length, 3);
    });
  }

  await t.test("ISS-052 starts immediately after a later foreground turn finishes while the parent's summary lags", async () => {
    const turn = "second-foreground-turn";
    const metadata = { executionId: turn, createdAt: new Date().toISOString() };
    nativeSteps.push(
      { type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE", metadata },
      { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", metadata,
        plannerResponse: { response: "第二轮普通问答已结束" } },
    );
    summaries.prepare("UPDATE conversation_summaries SET step_count=? WHERE conversation_id=?").run(nativeSteps.length - 1, id);
    const state = await req("GET", route + "/status");
    assert.equal(state.json.status, "idle");
    assert.equal(state.json.currentTurnId, null);
    assert.equal(state.json.sendModes.immediate.available, true);
    assert.equal(state.json.sendModes.immediate.target, "new_turn");
    const count = sentInputs.length;
    const input = { operationId: "iss052-new", mode: "steer", text: "继续聊" };
    const first = await req("POST", route + "/messages", input);
    assert.equal(first.status, 202, JSON.stringify(first.json));
    assert.equal((await req("POST", route + "/messages", input)).json.reference, first.json.reference);
    assert.equal(sentInputs.length, count + 1);
    assert.equal(sentInputs.at(-1).deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");

    // The caller may have selected 即时 just before the foreground ended.
    nativeSteps.push({ type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE",
      metadata: { ...metadata, executionId: activeTurnId }, plannerResponse: { response: "刚刚结束" } });
    const late = await req("POST", route + "/messages", { ...input, expectedTurnId: activeTurnId, operationId: "iss052-just-ended" });
    assert.equal(late.status, 202, JSON.stringify(late.json));
    assert.equal(sentInputs.length, count + 2);
    assert.equal(sentInputs.at(-1).deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");

    const next = { ...metadata, executionId: "another-foreground-turn" };
    nativeSteps.push(
      { type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE", metadata: next },
      { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", metadata: next,
        plannerResponse: { toolCalls: [{ id: "pending-tool" }] } },
      { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", metadata: next,
        plannerResponse: { response: "工具还在执行" } },
    );
    const stale = await req("POST", route + "/messages", { ...input, expectedTurnId: turn, operationId: "iss052-active-other-turn" });
    assert.equal(stale.status, 409, JSON.stringify(stale.json));
    assert.equal(stale.json.code, "TURN_CHANGED");
    assert.equal(sentInputs.length, count + 2);
  });
});
