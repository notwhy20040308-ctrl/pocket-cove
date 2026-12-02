import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp } from "node:fs/promises";
import { join } from "node:path";
import test from "node:test";
import { createAgentControl } from "../gateway/create-agent-control.mjs";
import { tmpdir } from "node:os";

test("Codex keeps separate phone POSTs editable until the foreground ends and dispatches once after restart", { timeout: 12000 }, async t => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.now() });
  const evidence = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(evidence, { recursive: true });
  const stateDir = await mkdtemp(join(evidence, "codex-gateway-queue-"));
  const config = { appKey: "test-queue-key", stateDir, codexHome: join(stateDir, "codex"),
    antigravityBrain: join(stateDir, "brain"), usageHeatmapPrewarm: false };
  const thread = "qa-foreground", sessionId = "codex:" + thread;
  const native = [];
  let active = true, gateway, base;
  const dispatched = Promise.withResolvers();
  async function start() {
    gateway = await createAgentControl(config);
    const session = gateway.registry.get("codex").session;
    Object.assign(session, {
      describe: async () => ({ id: sessionId, agent: "codex", status: active ? "running" : "idle",
        currentTurnId: active ? "turn-old" : null, activeSubagentCount: 2, writable: true }),
      prepareSend: async () => ({ acceptsRunningQueue: true, kind: "native" }),
      validateSend: async () => ({}), canReconcile: () => true,
      send: async (_id, text, operationId) => {
        native.push({ text, operationId });
        dispatched.resolve();
        if (active) return { admissionId: "native-" + operationId };
        return { admissionId: "native-" + operationId, turnId: "turn-new", applied: true };
      },
      observe: async () => undefined,
    });
    gateway.server.listen(0, "127.0.0.1");
    await once(gateway.server, "listening");
    base = "http://127.0.0.1:" + gateway.server.address().port;
  }
  async function request(path, body) {
    const response = await fetch(base + path, { method: body ? "POST" : "GET",
      headers: { authorization: "Bearer " + config.appKey, "content-type": "application/json" },
      ...(body && { body: JSON.stringify(body) }) });
    const json = await response.json();
    assert.ok(response.ok, JSON.stringify(json));
    return json;
  }
  const post = body => request("/api/agents/sessions/" + encodeURIComponent(sessionId) + "/messages", body);
  const read = id => request("/api/operations/" + id);
  const first = { operationId: "first", text: "第一条", mode: "queue" };
  const second = { operationId: "second", text: "第二条", mode: "queue" };
  await start();
  t.after(() => gateway.close());
  const a = await post(first);
  t.mock.timers.tick(244000);
  const b = await post(second);
  assert.deepEqual(native, [], "busy Codex must leave these two separate POSTs in the gateway queue");
  assert.equal(a.waitReason, "WAITING_FOR_ACTIVE_TURN");
  assert.equal(b.waitingAhead, a.reference);
  const recalled = await post({ operationId: "draft", text: "取回编辑", mode: "queue" });
  const cancel = await post({ operationId: "withdraw", queueAction: { action: "cancel", operationId: "draft" } });
  assert.equal(cancel.operation.text, "取回编辑");
  assert.equal(cancel.operation.reference, recalled.reference);
  assert.equal(native.length, 0);
  await gateway.close();
  active = false;
  t.mock.timers.tick(31000);
  await start();
  await dispatched.promise;
  for (const id of ["first", "second"]) {
    const receipt = await read(id);
    assert.equal(receipt.coalescedBatchId, "first");
    assert.equal(receipt.turnId, "turn-new");
  }
  assert.equal((await post(second)).reference, b.reference);
  assert.equal(native.length, 1);
  assert.equal(native[0].operationId, first.operationId);
  assert.match(native[0].text, /第一条[\s\S]+第二条/);
  assert.doesNotMatch(native[0].text, /取回编辑/);
});
