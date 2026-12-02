import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
import { once } from "node:events";
import { mkdir, mkdtemp, readFile, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { setTimeout as delay } from "node:timers/promises";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { desktopControl } from "../gateway/adapters/codex/native-control.mjs";

const binary = process.env.POCKET_NATIVE_CODEX;
const evidence = process.env.AGENT_POCKET_EVIDENCE;
const launch = fileURLToPath(new URL("../gateway/tools/codex-desktop-control/stdio-bridge.mjs", import.meta.url));
const sessions = "/api/agents/sessions";

async function eventually(read, done) {
  let result;
  for (let n = 0; n < 40; n++) {
    result = await read();
    if (done(result)) return result;
    await delay(100);
  }
  throw new Error("Native observation timed out: " + JSON.stringify(result));
}

test("real App Server applies a phone permission change to its next native queued turn", {
  skip: !binary || !evidence, timeout: 30000,
}, async t => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(resolve(evidence), "permissions-native-"));
  const home = join(root, "home");
  const workspace = join(root, "work");
  const controlFile = join(root, "bridge-ready.json");
  const tokenFile = join(root, "bridge.auth");
  const gatewayConfig = join(root, "approved.json");
  await mkdir(home);
  await mkdir(workspace);
  await writeFile(tokenFile, randomBytes(32).toString("hex"));
  await writeFile(join(root, "sessions.json"), "[]");
  await writeFile(gatewayConfig, JSON.stringify({ defaultWorkspaces: [workspace] }));
  await writeFile(join(home, "config.toml"), [
    'model = "qa-model"', 'model_provider = "qa"', '[model_providers.qa]', 'name = "QA"',
    'base_url = "http://127.0.0.1:1/v1"', 'wire_api = "responses"', 'request_max_retries = 0',
  ].join("\n"));
  const broker = spawn(process.execPath, [launch, "app-server"], {
    windowsHide: true, stdio: ["pipe", "pipe", "ignore"],
    env: { ...process.env, CODEX_HOME: home, POCKET_PROBE_ROOT: root, POCKET_PROBE_CODEX: binary,
      POCKET_PROBE_MODE: "desktop", POCKET_PROBE_GATEWAY_CONFIG: gatewayConfig },
  });
  const exited = once(broker, "exit");
  t.after(async () => { broker.stdin.end(); await exited; });
  const packets = [];
  broker.stdout.setEncoding("utf8");
  let remainder = "";
  broker.stdout.on("data", value => {
    const lines = (remainder + value).split("\n");
    remainder = lines.pop();
    packets.push(...lines.filter(Boolean).map(line => JSON.parse(line)));
  });
  function send(packet) { broker.stdin.write(JSON.stringify(packet) + "\n"); }
  send({ id: 1, method: "initialize", params: { clientInfo: { name: "agentpocket-permission-qa", version: "1" },
    capabilities: { experimentalApi: true } } });
  const client = desktopControl({ controlFile, tokenFile });
  await eventually(() => client.status().catch(() => undefined), status => status?.initialized);
  send({ method: "initialized" });
  assert.equal((await client.status()).permissionSettingsVersion, 1);

  const gateway = await createGateway({ appKey: "fixture", stateDir: join(root, "state"), codexHome: home, codexAccount: false,
    antigravityBrain: join(root, "brain"), antigravityUsageSnapshot: null, usageHeatmapPrewarm: false,
    defaultWorkspaces: [workspace], codexNativeDesktop: { controlFile, tokenFile, sessions: [] } });
  t.after(() => gateway.close());
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  const origin = "http://127.0.0.1:" + gateway.server.address().port;
  async function request(expected, path, method = "GET", body) {
    const res = await fetch(origin + path, { method, headers: { "X-Pocket-App-Key": "fixture", "Content-Type": "application/json" },
      ...(body && { body: JSON.stringify(body) }) });
    const data = await res.json();
    assert.equal(res.status, expected, JSON.stringify(data));
    return data;
  }

  const created = (await request(201, sessions, "POST", {
    agent: "codex", cwd: workspace, title: "ISS-252 QA", sandbox: "read-only", approvalPolicy: "never",
    operationId: "permissions-create-qa",
  })).session;
  const id = created.nativeId;
  const path = sessions + "/" + encodeURIComponent(created.id);
  const createdNotice = await eventually(async () => packets.find(packet => packet.method === "thread/settings/updated" &&
    packet.params?.threadId === id && packet.params.threadSettings.sandboxPolicy.type === "readOnly"), Boolean);
  assert.equal(createdNotice.params.threadSettings.approvalPolicy, "never");
  const initial = await request(200, path + "/permissions");
  assert.deepEqual([initial.writable, initial.sandbox, initial.approvalPolicy, initial.lastTurn], [true, "read-only", "never", null]);
  assert.deepEqual([created.extensions.sandbox, created.extensions.approvalPolicy], ["read-only", "never"]);
  const untrusted = await request(200, path + "/permissions", "PATCH", {
    operationId: "permissions-approval-qa", expectedRevision: initial.revision, approvalPolicy: "untrusted",
  });
  assert.deepEqual([untrusted.sandbox, untrusted.approvalPolicy], ["read-only", "untrusted"]);
  const full = await request(200, path + "/permissions", "PATCH", {
    operationId: "permissions-full-qa", expectedRevision: untrusted.revision,
    sandbox: "danger-full-access", approvalPolicy: "never",
  });
  assert.equal(full.permissionMode, "full");
  const saved = await request(200, path + "/permissions", "PATCH", {
    operationId: "permissions-change-qa", expectedRevision: full.revision,
    sandbox: "workspace-write", approvalPolicy: "on-request",
  });
  assert.deepEqual([saved.source, saved.effective, saved.sandbox, saved.approvalPolicy, saved.lastTurn],
    ["owner", "next_turn", "workspace-write", "on-request", null]);
  const notified = await eventually(async () => packets.find(packet => packet.method === "thread/settings/updated" &&
    packet.params?.threadId === id && packet.params.threadSettings.sandboxPolicy.type === "workspaceWrite"), Boolean);
  assert.equal(notified.params.threadSettings.sandboxPolicy.type, "workspaceWrite");
  assert.equal(notified.params.threadSettings.approvalPolicy, "on-request");
  const fresh = await request(200, path + "/permissions");
  assert.equal(fresh.revision, saved.revision);

  const accepted = await request(202, path + "/messages", "POST", {
    mode: "queue", operationId: "permissions-native-turn-qa", text: "Synthetic permission verification.",
  });
  const db = new DatabaseSync(join(home, "state_5.sqlite"), { readOnly: true });
  const rollout = db.prepare("SELECT rollout_path FROM threads WHERE id=?").get(id).rollout_path;
  db.close();
  const facts = await eventually(async () => {
    const data = await readFile(rollout, "utf8");
    return data.trim().split("\n").flatMap(line => {
      try {
        const row = JSON.parse(line);
        return row.type === "turn_context" ? [row.payload] : [];
      } catch { return []; }
    });
  }, rows => rows.length > 0);
  assert.deepEqual([facts.at(-1).sandbox_policy.type, facts.at(-1).approval_policy], ["workspace-write", "on-request"]);
  await writeFile(join(root, "permission-result.json"), JSON.stringify({
    created: initial, createNotification: createdNotice.method, saved, accepted: accepted.receiptState, notification: notified.method,
    executed: { sandbox: facts.at(-1).sandbox_policy.type, approvalPolicy: facts.at(-1).approval_policy },
  }, null, 2));
});
