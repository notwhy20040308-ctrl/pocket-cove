import assert from "node:assert/strict";
import { mkdir, mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { permitted, requestLimit } from "../gateway/contracts/mobile-routes.mjs";

const key = "isolated-routes-key";
const session = "/api/agents/sessions/codex%3Afixture/";
const agSession = "/api/agents/sessions/antigravity%3Afixture/";
let directory, gateway, direct;

async function listen(server) {
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  return "http://127.0.0.1:" + server.address().port;
}

before(async () => {
  const evidence = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(evidence, { recursive: true });
  directory = await mkdtemp(join(evidence, "route-contract-"));
  gateway = await createGateway({
    stateDir: directory, recapDirectory: directory, appReleaseDirectory: directory, appKey: key,
    codexHome: directory, antigravityBrain: directory, antigravityUsageSnapshot: null,
  });
  direct = await listen(gateway.server);
});

after(async () => {
  await gateway?.close();
  if (directory) await rm(directory, { recursive: true, force: true });
});

async function outcome(method, path, body) {
  const response = await fetch(direct + path, { method, headers: { "x-pocket-app-key": key }, body });
  const code = (await response.json()).error;
  return { status: response.status, code, gatewayId: response.headers.get("x-pocket-gateway-id") };
}

test("every mobile route reaches its gateway handler", async () => {
  const paths = {
    GET: ["/api/health", "/api/agents/sessions", "/api/agents/workspaces", "/api/timeline?view=notifications",
      ...["messages", "operations", "stream", "status", "context", "telemetry", "model-settings?observed=1"].map(a => session + a),
      ...["messages", "status"].map(a => agSession + a),
      "/api/operations/fixture", "/api/app/ui-config", "/api/app/updates/current",
      "/api/app/updates/1/apk", "/api/app/updates/1/delta/" + "a".repeat(64),
      "/api/attachments/att-20261128-00000000-0000-0000-0000-000000000000?thumb=1",
      "/api/workbench/architecture?project=agent-pocket"],
    POST: ["/api/agents/sessions", "/api/attachments/relay",
      ...["messages", "steer", "stop", "interrupt", "archive", "unarchive"].map(a => session + a)],
    PATCH: [session + "pin", session + "model-settings"],
  };
  for (const [method, targets] of Object.entries(paths)) {
    for (const target of targets) {
      const label = method + " " + target;
      assert.equal(permitted(method, target), true, label);
      const result = await outcome(method, target, method === "GET" ? undefined : "{}");
      assert.ok(result.gatewayId, label);
      assert.ok(!["NOT_FOUND", "METHOD_NOT_ALLOWED", "PRIVATE_ROUTE"].includes(result.code), label);
    }
  }
});

test("gateway session actions have an explicit mobile exposure decision", async () => {
  const sources = await Promise.all(["session-routes", "catalogue-routes"].map(name =>
    readFile(new URL("../gateway/http/" + name + ".mjs", import.meta.url), "utf8")));
  const actions = new Set([...sources.join("\n").matchAll(/\baction === "([a-z-]+)"/g)].map(match => match[1]));
  const excluded = new Set(["artifacts", "studio-config", "turn-action"]);
  assert.ok(actions.has("artifacts") && actions.has("steer") && actions.has("telemetry"));
  for (const action of actions) {
    const exposed = [session, agSession].some(root => ["GET", "POST", "PATCH"].some(method => permitted(method, root + action)));
    assert.equal(exposed, !excluded.has(action), "gateway action: " + action);
  }
});

test("private routes and unknown platforms stay rejected by route policy", async () => {
  for (const [method, path, expected] of [
    ["POST", "/api/relay/pair", true], ["GET", session + "map", false],
    ["GET", "/api/runtime/v1/health", false], ["POST", "/__agent_pocket/stop", false],
    ["POST", session + "steer?extra=1", false],
    ["POST", "/api/workbench/missions/m/dispatch", false],
  ]) {
    assert.equal(permitted(method, path), expected, path);
  }
  assert.equal(requestLimit("PATCH", session + "model-settings"), 4096);
  assert.equal(requestLimit("POST", session + "messages"), 128 * 1024);
});
