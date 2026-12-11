import assert from "node:assert/strict";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createGateway } from "../../../gateway/create-gateway.mjs";
import { permitted } from "../../../gateway/contracts/mobile-routes.mjs";
import { fixture, id } from "./fixture.mjs";

test("goal clearing checks the native session and persists the operation across transports and restarts", async t => {
  const session = "codex:" + id;
  const root = "/api/agents/sessions/" + encodeURIComponent(session);
  const path = root + "/goal/clear";
  const mobile = path.replace("/api/", "/m/v1/json/");
  let goal = "first", calls = 0, available = true, writable = true, archived = false, loseReply = false;
  let pendingBrowse;
  const receipts = { ok: true, cleared: true, goal: null };
  const install = async config => {
    const gateway = await createGateway(config);
    const adapter = gateway.registry.get("codex").session;
    const describe = adapter.describe.bind(adapter);
    adapter.describe = async (...args) => ({ ...await describe(...args), writable, archived, status: "running" });
    adapter.canClearGoal = async (nativeId, { browsing } = {}) => {
      if (browsing && pendingBrowse) await pendingBrowse;
      return nativeId === id && available;
    };
    adapter.clearGoal = async nativeId => {
      assert.equal(nativeId, id);
      calls++;
      goal = null;
      if (loseReply) throw Error("synthetic dropped reply");
      return { cleared: true, goal };
    };
    return gateway;
  };
  const f = await fixture(t, {}, install);
  const fetchJson = async (target, options) => {
    const response = await f.fetcher(target, options);
    return { status: response.status, data: await response.json() };
  };
  const post = (target, body) => fetchJson(target, { method: "POST",
    headers: { "content-type": "application/json" }, body: JSON.stringify(body) });
  const replay = { operationId: "clear-first" };

  for (const target of [root, root + "/status", root + "/messages", mobile.replace("/goal/clear", "/status")]) {
    const reply = await fetchJson(target);
    assert.equal(reply.status, 200);
    const info = reply.data.session ?? reply.data;
    assert.equal(info.canClearGoal, true);
    assert.ok(info.capabilities.includes("clearGoal"));
  }
  const blocked = Promise.withResolvers();
  pendingBrowse = blocked.promise;
  try {
    const reply = await fetchJson(root + "/messages");
    assert.equal(reply.status, 200);
    assert.ok(Array.isArray(reply.data.messages));
    assert.equal(reply.data.session.canClearGoal, false);
    assert.ok(!reply.data.session.capabilities.includes("clearGoal"));
    assert.equal((await fetchJson(root + "/status")).data.canClearGoal, true);
  } finally {
    blocked.resolve();
    pendingBrowse = undefined;
  }
  const recovered = await fetchJson(root + "/messages");
  assert.equal(recovered.data.session.canClearGoal, true);
  assert.ok(recovered.data.session.capabilities.includes("clearGoal"));
  for (const bad of [{}, { clientOpId: "no-id" }, { operationId: "extra", target: "other" }, { operationId: "" }]) {
    assert.equal((await post(path, bad)).status, 400);
  }
  for (const r of await Promise.all([post(path, replay), post(mobile, replay)])) {
    assert.deepEqual(r, { status: 200, data: receipts });
  }
  assert.equal(calls, 1);
  goal = "second";
  await f.close();
  const db = new DatabaseSync(join(f.root, "gateway", "session-mutations.sqlite"));
  db.prepare("UPDATE session_mutations SET started=0 WHERE id=?").run(replay.operationId);
  db.close();
  await f.start({}, install);
  assert.deepEqual(await post(mobile, replay), { status: 200, data: receipts });
  assert.equal(goal, "second");
  assert.equal(calls, 1);
  assert.equal((await post(path.replace(id, "other-session"), replay)).data.error, "OP_CONFLICT");
  loseReply = true;
  const unknown = { operationId: "clear-unknown" };
  assert.ok((await post(path, unknown)).status >= 500);
  assert.equal(goal, null);
  goal = "third";
  await f.close();
  await f.start({}, install);
  assert.equal((await post(path, unknown)).data.error, "SESSION_CHANGE_UNCERTAIN");
  assert.equal(goal, "third");
  assert.equal(calls, 2);

  for (const state of ["unsupported", "readonly", "archived"]) {
    available = state !== "unsupported";
    writable = state !== "readonly";
    archived = state === "archived";
    const { data: status } = await fetchJson(root + "/status");
    assert.equal(status.canClearGoal, false);
    assert.ok(!status.capabilities.includes("clearGoal"));
    assert.equal((await post(path, { operationId: "blocked-" + state })).status, 409);
  }
  const foreign = "/api/agents/sessions/antigravity%3Aantigravity-fixture";
  assert.equal((await fetchJson(foreign + "/status")).data.canClearGoal, false);
  assert.equal((await post(foreign + "/goal/clear", { operationId: "no-native-clear" })).status, 409);
  await f.close();
  await f.start({holdSessionWrites:true}, install);
  available = writable = true;
  archived = false;
  assert.equal((await fetchJson(root + "/status")).data.canClearGoal, false);
  assert.equal((await post(path, { operationId: "held" })).data.error, "SESSION_WRITES_HELD");
  assert.equal(calls, 2);
});

test("relay forwards only the registered goal-clear write path", () => {
  const path = "/api/agents/sessions/codex%3Atest/goal/clear";
  assert.equal(permitted("POST", path), true);
  for (const suffix of ["/", "/other", "?id=a", "?"]) assert.equal(permitted("POST", path + suffix), false);
  for (const method of ["GET","DELETE","PATCH"]) assert.equal(permitted(method, path), false);
});
