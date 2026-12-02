import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer } from "node:http";
import test from "node:test";
import { antigravityAgentApi } from "../gateway/adapters/antigravity/native.mjs";

test("Antigravity direct sends select a native strategy and gateway-admitted queues use NEXT_INVOCATION", async t => {
  const id = "queue-routing-session";
  const running = "CASCADE_RUN_STATUS_RUNNING";
  const idle = "CASCADE_RUN_STATUS_IDLE";
  const metadata = { executionId: "test-turn", createdAt: "2025-01-01T00:00:00Z" };
  const generating = { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_GENERATING", metadata };
  const daemon = { type: "CORTEX_STEP_TYPE_RUN_COMMAND", status: "CORTEX_STEP_STATUS_DONE", metadata,
    runCommand: { isDaemon: true } };
  const whenIdle = "MESSAGE_DELIVERY_STRATEGY_WHEN_IDLE";
  const next = "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION";
  let state;
  const calls = [];
  const hub = createServer(async (req, res) => {
    const method = req.url.split("/").at(-1);
    let json = "";
    for await (const chunk of req) json += chunk;
    calls.push({ method, body: JSON.parse(json) });
    if (method === state.timeout) return;
    if (method === state.failure) return res.writeHead(503).end();
    const responses = {
      GetAllCascadeTrajectories: { trajectorySummaries: { [id]: { status: state.status, stepCount: 1 } } },
      GetCascadeTrajectorySteps: { steps: [state.step] },
      SendUserCascadeMessage: {},
    };
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(responses[method]));
  });
  hub.listen(0, "127.0.0.1");
  await once(hub, "listening");
  t.after(() => { hub.closeAllConnections(); return new Promise(resolve => hub.close(resolve)); });
  const native = antigravityAgentApi({ sessions: [id] }, undefined, () => state.local);
  const selection = { connection: { httpPort: hub.address().port, csrfToken: "fixture" } };
  const background = { status: running, step_count: 1, not_fully_idle: 1 };
  for (const scenario of [
    { name: "foreground reply is generating", status: running, step: generating, strategy: whenIdle },
    { name: "foreground reply is generating alongside background work", status: running, local: background, step: generating, strategy: whenIdle },
    { name: "only a background shell remains", status: running, local: background, step: daemon, strategy: next },
    { name: "local foreground idle while a child keeps the hub running", status: running,
      local: { ...background, status: idle }, strategy: next },
    { name: "fully idle", status: idle, strategy: next },
    { name: "unknown summary status", strategy: whenIdle },
    { name: "summary times out", timeout: "GetAllCascadeTrajectories", strategy: whenIdle },
    { name: "execution probe fails", status: running, failure: "GetCascadeTrajectorySteps", strategy: whenIdle },
  ]) {
    await t.test(scenario.name, async () => {
      state = scenario;
      calls.length = 0;
      assert.deepEqual(await native.send(id, "hello", "P-JN", selection), { nativeAccepted: true, queueDisposition: "accepted" });
      const probeSteps = state.status === running && state.local?.status !== idle;
      assert.deepEqual(calls.map(call => call.method), ["GetAllCascadeTrajectories",
        ...(probeSteps ? ["GetCascadeTrajectorySteps"] : []), "SendUserCascadeMessage"]);
      assert.equal(calls.at(-1).body.deliveryStrategy, scenario.strategy);
    });
  }
  state = { status: idle };
  calls.length = 0;
  const admitted = await native.send(id, "gateway FIFO", "P-JP", { ...selection, gatewayQueued: true });
  assert.equal(admitted.nativeAccepted, true);
  assert.deepEqual(calls.map(call => call.method), ["SendUserCascadeMessage"]);
  assert.equal(calls[0].body.deliveryStrategy, next);

  state = { status: idle, failure: "SendUserCascadeMessage" };
  await assert.rejects(native.send(id, "hello", "P-JN", selection), { code: "DELIVERY_UNCERTAIN" });
});
