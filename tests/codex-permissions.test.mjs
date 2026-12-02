import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp, rm, writeFile, appendFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { gatewayPermitted } from "../gateway/contracts/mobile-routes.mjs";
import { permissionOwner } from "../gateway/tools/codex-desktop-control/permission-owner.mjs";

const id = "01234567-0123-4567-89ab-0123456789ab";
const key = "codex:" + id;
const route = "/api/agents/sessions/" + encodeURIComponent(key);
const input = (revision, operationId, rest) => ({ expectedRevision: revision, operationId, ...rest });
const context = (sandbox, approvalPolicy) => ({
  timestamp: new Date().toISOString(), type: "turn_context",
  payload: { turn_id: id, sandbox_policy: { type: sandbox }, approval_policy: approvalPolicy },
});
const snapshot = (sandbox, approvalPolicy) => ({ thread: { id, status: { type: "idle" } },
  sandbox: { type: sandbox }, approvalPolicy });
const event = (sandboxPolicy, approvalPolicy) => ({
  method: "thread/settings/updated", params: { threadId: id, threadSettings: { sandboxPolicy, approvalPolicy } }
});

test("Codex permissions use native facts, compare revisions and verify updates before acknowledging", async () => {
  const bridge = permissionOwner();
  let current = snapshot("readOnly", "never");
  let updates = 0;
  let emit = true;
  let race = false;
  const rpc = async (method, params) => {
    if (method === "thread/read") {
      if (race) {
        current = snapshot("workspaceWrite", "untrusted");
        bridge.packet(event(current.sandbox, current.approvalPolicy));
      }
      return { result: { thread: current.thread } };
    }
    assert.equal(method, "thread/settings/update");
    updates++;
    current = { ...current, sandbox: params.sandboxPolicy ?? current.sandbox,
      approvalPolicy: params.approvalPolicy ?? current.approvalPolicy };
    if (emit) bridge.packet(event(current.sandbox, current.approvalPolicy));
    return { result: {} };
  };
  bridge.packet({ result: current }, "thread/read");
  assert.equal((await bridge.read({ threadId: id }, rpc)).result.permission, null);
  bridge.packet({ result: current }, "thread/start");
  const first = (await bridge.read({ threadId: id }, rpc)).result.permission;
  assert.deepEqual([first.sandbox, first.approvalPolicy], ["read-only", "never"]);
  const saved = (await bridge.update({ threadId: id, expectedRevision: first.revision,
    sandbox: "workspace-write", approvalPolicy: "on-request" }, rpc)).result.permission;
  assert.deepEqual([saved.sandbox, saved.approvalPolicy], ["workspace-write", "on-request"]);
  assert.notEqual(saved.revision, first.revision);
  assert.equal(updates, 1);
  assert.equal((await bridge.update({ threadId: id, expectedRevision: first.revision, sandbox: "read-only" }, rpc)).error.code, "PERMISSIONS_CHANGED");
  assert.equal((await bridge.update({ threadId: id, expectedRevision: saved.revision, sandbox: "workspace-write" }, rpc)).result.permission.revision, saved.revision);
  assert.equal(updates, 1);
  race = true;
  assert.equal((await bridge.update({ threadId: id, expectedRevision: saved.revision, sandbox: "read-only" }, rpc)).error.code, "PERMISSIONS_CHANGED");
  assert.equal(updates, 1);
  race = false;
  const latest = (await bridge.read({ threadId: id }, rpc)).result.permission;
  emit = false;
  assert.equal((await bridge.update({ threadId: id, expectedRevision: latest.revision, sandbox: "read-only" },
    rpc, Date.now() + 10)).error.code, "PERMISSIONS_UNCONFIRMED");
});

test("authenticated Codex permission API supports replay, historical downgrade and telemetry without a new turn", async t => {
  const base = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-tests"));
  await mkdir(base, { recursive: true });
  const root = await mkdtemp(join(base, "codex-permissions-"));
  const home = join(root, "home");
  await mkdir(join(home, "sessions"), { recursive: true });
  const file = join(home, "sessions", "session.jsonl");
  await writeFile(file, [context("read-only", "never"), {
    timestamp: new Date().toISOString(), type: "event_msg", payload: { type: "task_complete", turn_id: id }
  }].map(record => JSON.stringify(record)).join("\n") + "\n");
  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  db.exec(`CREATE TABLE threads (id TEXT PRIMARY KEY,title TEXT,rollout_path TEXT,updated_at INTEGER,
    preview TEXT,archived INTEGER,cwd TEXT,sandbox_policy TEXT,approval_mode TEXT)`);
  db.prepare("INSERT INTO threads VALUES (?, ?, ?, ?, '', 0, ?, ?, ?)").run(id, "QA", file,
    Math.floor(Date.now() / 1000), root, JSON.stringify({ type: "disabled" }), "never");
  db.close();

  const owner = permissionOwner();
  let upgraded = false;
  let value = snapshot("readOnly", "never");
  let writes = 0;
  owner.packet({ result: value }, "thread/start");
  const rpc = async (method, params) => {
    if (method === "thread/read") return { result: { thread: value.thread } };
    assert.equal(method, "thread/settings/update");
    writes++;
    value = { ...value, sandbox: params.sandboxPolicy ?? value.sandbox,
      approvalPolicy: params.approvalPolicy ?? value.approvalPolicy };
    owner.packet(event(value.sandbox, value.approvalPolicy));
    return { result: {} };
  };
  const native = createServer(async (req, res) => {
    if (req.url === "/status") {
      res.end(JSON.stringify({ initialized: true, ...(upgraded && { permissionSettingsVersion: 1 }) }));
      return;
    }
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const { method, params } = JSON.parse(Buffer.concat(chunks));
    const result = method === "thread/permissions/read" ? await owner.read(params, rpc) :
      method === "thread/permissions/compare-update" ? await owner.update(params, rpc) : await rpc(method, params);
    res.end(JSON.stringify(result));
  }).listen(0, "127.0.0.1");
  await once(native, "listening");
  t.after(() => { native.closeAllConnections(); native.close(); });
  const controlFile = join(root, "bridge.json");
  const tokenFile = join(root, "bridge.auth");
  await writeFile(controlFile, JSON.stringify({ port: native.address().port }));
  await writeFile(tokenFile, "a".repeat(64));
  const appKey = "fixture";
  const host = await createGateway({ appKey, stateDir: join(root, "state"), codexHome: home, codexAccount: false,
    codexNativeDesktop: { controlFile, tokenFile, sessions: [id] }, antigravityBrain: join(root, "brain"),
    usageHeatmapPrewarm: false, antigravityUsageSnapshot: null });
  t.after(async () => {
    await host.close();
    await rm(root, { recursive: true, force: true, maxRetries: 10, retryDelay: 50 }).catch(() => {});
  });
  host.server.listen(0, "127.0.0.1");
  await once(host.server, "listening");
  const origin = "http://127.0.0.1:" + host.server.address().port;
  async function get(path, expected, payload, auth = true) {
    const response = await fetch(origin + path, { headers: {
      ...(auth && { "X-Pocket-App-Key": appKey }), ...(payload && { "Content-Type": "application/json" }),
    }, ...(payload && { method: "PATCH", body: JSON.stringify(payload) }) });
    assert.equal(response.status, expected);
    return response.json();
  }
  const path = route + "/permissions";
  assert.equal(gatewayPermitted("PATCH", path), true);
  assert.equal(gatewayPermitted("PATCH", path.replace("codex", "antigravity")), true);
  assert.equal(gatewayPermitted("PATCH", path.replace("codex", "unknown")), false);
  assert.equal(gatewayPermitted("GET", path + "?x=y"), false);
  await get(path, 401, undefined, false);
  const degraded = await get(path, 200);
  assert.deepEqual([degraded.source, degraded.effective, degraded.permissionMode, degraded.revision, degraded.writable],
    ["rollout", "last_turn", "readonly", null, false]);
  const downgrade = await get(path, 409, input("a".repeat(32), "legacy-patch-0001", { sandbox: "workspace-write" }));
  assert.equal(downgrade.code, "PERMISSIONS_OWNER_UPGRADE_REQUIRED");
  assert.equal(writes, 0);

  upgraded = true;
  const before = await get(path, 200);
  assert.equal(before.writable, true);
  assert.equal(before.effective, "next_turn");
  const patch = input(before.revision, "permission-patch-0001", { sandbox: "workspace-write", approvalPolicy: "on-request" });
  await get(path, 422, { ...patch, writableRoots: ["fixture"] });
  const saved = await get(path, 200, patch);
  assert.equal(saved.permissionMode, "approval");
  assert.equal(saved.lastTurn.sandbox, "read-only");
  assert.equal((await get(path, 200, patch)).replayed, true);
  assert.equal((await get(path, 409, { ...patch, approvalPolicy: "never" })).code, "OP_CONFLICT");
  assert.equal((await get(path, 409, { ...patch, operationId: "permission-conflict-01" })).code, "PERMISSIONS_CHANGED");
  assert.equal(writes, 1);

  const telemetry = await get(route + "/telemetry?include=overview", 200);
  assert.equal(telemetry.environment.permission, "approval");
  assert.equal(telemetry.environment.permissionEffective, "next_turn");
  await appendFile(file, JSON.stringify(context("read-only", "never")) + "\n");
  await delay(425);
  const active = await get(route + "/telemetry?include=overview", 200);
  assert.equal(active.environment.permission, "readonly");
  assert.equal(active.environment.permissionEffective, "active_turn");
});
