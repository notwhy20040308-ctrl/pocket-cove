import assert from "node:assert/strict";
import { once } from "node:events";
import { existsSync } from "node:fs";
import { appendFile, mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { gatewayPermitted, requestLimit } from "../gateway/contracts/mobile-routes.mjs";
import {
  antigravityPermissionMode,
  antigravityPermissions,
  buildAntigravityToolConfig,
  decodeIdePreferences,
  decodeUnifiedTopic,
  readIdeBaseline,
} from "../gateway/adapters/antigravity/permissions.mjs";

import { tmpdir } from "node:os";
const evidenceBase = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-tests"));

function varint(n) {
  const bytes = [];
  while (n >= 128) {
    bytes.push((n % 128) + 128);
    n = Math.floor(n / 128);
  }
  return Buffer.from([...bytes, n]);
}

function protoVarint(fieldNum, value) {
  return Buffer.concat([varint(fieldNum * 8), varint(value)]);
}

function protoBytes(fieldNum, data) {
  const buf = Buffer.isBuffer(data) ? data : Buffer.from(data, "utf8");
  return Buffer.concat([varint(fieldNum * 8 + 2), varint(buf.length), buf]);
}

function encodeUnifiedTopic(entries) {
  const parts = entries.map(([key, innerBuf]) => {
    const row = protoBytes(1, innerBuf.toString("base64"));
    const mapEntry = Buffer.concat([protoBytes(1, key), protoBytes(2, row)]);
    return protoBytes(1, mapEntry);
  });
  return Buffer.concat(parts).toString("base64");
}

function createStateDb(file, { agentPreferences, overrideStore } = {}) {
  const db = new DatabaseSync(file);
  try {
    db.exec("CREATE TABLE IF NOT EXISTS ItemTable (key TEXT PRIMARY KEY, value TEXT)");
    const upsert = db.prepare("INSERT OR REPLACE INTO ItemTable (key, value) VALUES (?, ?)");
    if (agentPreferences !== undefined) {
      upsert.run("antigravityUnifiedStateSync.agentPreferences", agentPreferences);
    }
    if (overrideStore !== undefined) {
      upsert.run("antigravityUnifiedStateSync.overrideStore", overrideStore);
    }
  } finally {
    db.close();
  }
}

test("UnifiedStateSync protobuf decoder parses live IDE blobs, full sentinel matrix and fallbacks", async t => {
  // Real live samples captured from Antigravity IDE state.vscdb
  const liveAgentPrefs = "CjAKJnRlcm1pbmFsQXV0b0V4ZWN1dGlvblBvbGljeVNlbnRpbmVsS2V5EgYKBEVBTT0=";
  const liveOverrideStore = "CiYKHHNlY3VyZU1vZGVFbmFibGVkU2VudGluZWxLZXkSBgoEQ0FBPQ==";

  const decodedTopic = decodeUnifiedTopic(liveAgentPrefs);
  assert.deepEqual(decodedTopic.get("terminalAutoExecutionPolicySentinelKey"), Buffer.from([0x10, 0x03]));

  const live = decodeIdePreferences({ agentPreferences: liveAgentPrefs, overrideStore: liveOverrideStore });
  assert.deepEqual(live, {
    terminalAutoExecution: "eager",
    artifactReviewMode: "always",
    secureMode: false,
    allowNonWorkspaceFiles: false,
    allowGitignoreFiles: false,
  });

  // Synthetic topic with all 5 sentinel keys set to non-default values
  const customPrefs = encodeUnifiedTopic([
    ["terminalAutoExecutionPolicySentinelKey", protoVarint(2, 4)], // sandbox
    ["artifactReviewPolicySentinelKey", protoVarint(2, 3)], // auto
    ["allowAgentAccessNonWorkspaceFilesSentinelKey", protoVarint(1, 1)], // true
    ["allowCascadeAccessGitignoreFilesSentinelKey", protoVarint(1, 1)], // true
  ]);
  const customOverrides = encodeUnifiedTopic([
    ["secureModeEnabledSentinelKey", protoVarint(1, 1)], // true
  ]);
  assert.deepEqual(decodeIdePreferences({ agentPreferences: customPrefs, overrideStore: customOverrides }), {
    terminalAutoExecution: "sandbox",
    artifactReviewMode: "auto",
    secureMode: true,
    allowNonWorkspaceFiles: true,
    allowGitignoreFiles: true,
  });

  // Turbo & auto enum values
  const turboPrefs = encodeUnifiedTopic([
    ["terminalAutoExecutionPolicySentinelKey", protoVarint(2, 2)], // auto
    ["artifactReviewPolicySentinelKey", protoVarint(2, 2)], // turbo
  ]);
  assert.deepEqual(decodeIdePreferences({ agentPreferences: turboPrefs }), {
    terminalAutoExecution: "auto",
    artifactReviewMode: "turbo",
    secureMode: false,
    allowNonWorkspaceFiles: false,
    allowGitignoreFiles: false,
  });

  // Corrupt or missing blobs fall back to safe defaults
  assert.deepEqual(decodeIdePreferences({ agentPreferences: "not-valid-proto!!!", overrideStore: "" }), {
    terminalAutoExecution: "off",
    artifactReviewMode: "always",
    secureMode: false,
    allowNonWorkspaceFiles: false,
    allowGitignoreFiles: false,
  });

  // Missing DB path falls back gracefully
  await mkdir(evidenceBase, { recursive: true });
  const root = await mkdtemp(join(evidenceBase, "ag-perms-decode-"));
  t.after(() => rm(root, { recursive: true, force: true }));
  assert.deepEqual(readIdeBaseline(join(root, "does-not-exist.vscdb")), {
    terminalAutoExecution: "off",
    artifactReviewMode: "always",
    secureMode: false,
    allowNonWorkspaceFiles: false,
    allowGitignoreFiles: false,
  });

  // permissionMode mapping matrix
  assert.equal(antigravityPermissionMode("off", "always"), "readonly");
  assert.equal(antigravityPermissionMode("off", "auto"), "approval");
  assert.equal(antigravityPermissionMode("off", "turbo"), "approval");
  assert.equal(antigravityPermissionMode("auto", "always"), "approval");
  assert.equal(antigravityPermissionMode("auto", "turbo"), "approval");
  assert.equal(antigravityPermissionMode("sandbox", "always"), "workspace");
  assert.equal(antigravityPermissionMode("sandbox", "turbo"), "workspace");
  assert.equal(antigravityPermissionMode("eager", "always"), "full");
  assert.equal(antigravityPermissionMode("eager", "auto"), "full");

  // toolConfig proto integer mappings
  assert.deepEqual(buildAntigravityToolConfig("off", "always"), {
    runCommand: { autoCommandConfig: { autoExecutionPolicy: 1 } },
    notifyUser: { artifactReviewMode: 1 },
  });
  assert.deepEqual(buildAntigravityToolConfig("auto", "turbo"), {
    runCommand: { autoCommandConfig: { autoExecutionPolicy: 2 } },
    notifyUser: { artifactReviewMode: 2 },
  });
  assert.deepEqual(buildAntigravityToolConfig("eager", "auto"), {
    runCommand: { autoCommandConfig: { autoExecutionPolicy: 3 } },
    notifyUser: { artifactReviewMode: 3 },
  });
  assert.deepEqual(buildAntigravityToolConfig("sandbox", "always"), {
    runCommand: { autoCommandConfig: { autoExecutionPolicy: 4 } },
    notifyUser: { artifactReviewMode: 1 },
  });
});

test("Antigravity global permissions HTTP API, persistence, native toolConfig injection and telemetry", async t => {
  await mkdir(evidenceBase, { recursive: true });
  const root = await mkdtemp(join(evidenceBase, "ag-perms-e2e-"));

  const stateDir = join(root, "runtime");
  const brain = join(root, "brain");
  const id = "ag-perm-session-01";
  const logs = join(brain, id, ".system_generated", "logs");
  const history = join(logs, "transcript.jsonl");
  await mkdir(logs, { recursive: true });
  await writeFile(history, "");

  // Populate mock IDE state.vscdb with real live base64 blobs (eager + always, secureMode=false)
  const stateDb = join(root, "state.vscdb");
  createStateDb(stateDb, {
    agentPreferences: "CjAKJnRlcm1pbmFsQXV0b0V4ZWN1dGlvblBvbGljeVNlbnRpbmVsS2V5EgYKBEVBTT0=",
    overrideStore: "CiYKHHNlY3VyZU1vZGVFbmFibGVkU2VudGluZWxLZXkSBgoEQ0FBPQ==",
  });

  // Mock usage cache so telemetry L2 overview returns full data
  const usageFile = join(root, "trajectory_usage_cache.json");
  await writeFile(usageFile, JSON.stringify({
    [id]: {
      steps: [{
        stepIndex: 1, modelKey: "neon", responseModel: "gemini-neon",
        modelDisplayName: "Neon (High)", createdAt: new Date().toISOString(),
        isComplete: true, inputTokens: 120, outputTokens: 30,
      }],
    },
  }));

  // Mock Antigravity Language Server
  const sends = [];
  const slashCalls = [];
  const nativeSteps = [];
  const hub = createServer(async (req, res) => {
    let raw = "";
    for await (const chunk of req) raw += chunk;
    const payload = JSON.parse(raw || "{}");
    const method = req.url.split("/").at(-1);
    const reply = (value, status = 200) =>
      res.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(value));

    if (method === "GetAllCascadeTrajectories") {
      return reply({
        trajectorySummaries: {
          [id]: { status: "CASCADE_RUN_STATUS_IDLE", stepCount: nativeSteps.length },
        },
      });
    }
    if (method === "GetCascadeTrajectorySteps") {
      return reply({ steps: nativeSteps.slice(payload.stepOffset ?? 0) });
    }
    if (method === "GetCascadeModelConfigData") {
      return reply({
        clientModelConfigs: [
          { modelId: "neon-high", label: "Neon (High)", modelOrAlias: { model: "MODEL_HIGH" } },
        ],
      });
    }
    if (method === "GetSlashCommands") {
      slashCalls.push(payload);
      return reply({ commands: [] });
    }
    if (method === "GetAllWorkflows") return reply({ workflows: [] });
    if (method === "ListMcpPrompts") return reply({ prompts: [] });
    if (method === "SendUserCascadeMessage") {
      sends.push(payload);
      const step = nativeSteps.length;
      const stamp = new Date().toISOString();
      const text = payload.items[0].text;
      const metadata = { executionId: "ag-perm-turn-" + sends.length, createdAt: stamp };
      nativeSteps.push(
        { type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE", metadata, userInput: { userResponse: text } },
        { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", metadata, plannerResponse: { response: "ok" } },
      );
      await appendFile(history, [
        { step_index: step, type: "USER_INPUT", source: "USER_EXPLICIT", status: "DONE", content: text, created_at: stamp },
        { step_index: step + 1, type: "PLANNER_RESPONSE", source: "MODEL", status: "DONE", content: "ok", created_at: stamp },
      ].map(row => JSON.stringify(row) + "\n").join(""));
      return reply({});
    }
    return reply({}, 404);
  });
  hub.listen(0, "127.0.0.1");
  await once(hub, "listening");

  const connectionFile = join(root, "owner.json");
  await writeFile(connectionFile, JSON.stringify({
    httpPort: hub.address().port, csrfToken: "perm-fixture-csrf", lsVersion: "2.36.0",
  }));

  const appKey = "ag-perms-test-key";
  const baseConfig = {
    appKey,
    stateDir,
    codexHome: root,
    codexAccount: false,
    antigravityBrain: brain,
    antigravityStateDb: stateDb,
    antigravityTelemetryCache: usageFile,
    antigravityUsageSnapshot: null,
    antigravityAgentApi: { connectionFile, sessions: new Set([id]) },
    usageHeatmapPrewarm: false,
  };

  let gateway, origin;
  async function start(overrides = {}) {
    gateway = await createGateway({ ...baseConfig, ...overrides });
    gateway.server.listen(0, "127.0.0.1");
    await once(gateway.server, "listening");
    origin = "http://127.0.0.1:" + gateway.server.address().port;
  }
  await start();
  t.after(async () => {
    await gateway?.close();
    hub.closeAllConnections();
    hub.close();
    await rm(root, { recursive: true, force: true }).catch(() => {});
  });

  async function req(path, expectedStatus, { method = "GET", payload, auth = true } = {}) {
    const response = await fetch(origin + path, {
      method,
      headers: {
        ...(auth ? { "X-Pocket-App-Key": appKey } : {}),
        ...(payload !== undefined ? { "Content-Type": "application/json" } : {}),
      },
      ...(payload !== undefined ? { body: JSON.stringify(payload) } : {}),
    });
    assert.equal(response.status, expectedStatus, `${method} ${path}`);
    return { response, body: await response.json() };
  }

  const platformPath = "/api/agents/antigravity/permissions";
  const sessionRoute = "/api/agents/sessions/" + encodeURIComponent("antigravity:" + id);
  const sessionPermsPath = sessionRoute + "/permissions";

  // 1. Mobile route permissions & byte budgets
  assert.equal(gatewayPermitted("GET", platformPath), true);
  assert.equal(gatewayPermitted("PATCH", platformPath), true);
  assert.equal(gatewayPermitted("POST", platformPath), false);
  assert.equal(gatewayPermitted("GET", platformPath + "?x=1"), false);
  assert.equal(gatewayPermitted("GET", "/api/agents/codex/permissions"), false);
  assert.equal(gatewayPermitted("GET", sessionPermsPath), true);
  assert.equal(gatewayPermitted("PATCH", sessionPermsPath), true);
  assert.equal(gatewayPermitted("GET", sessionPermsPath + "?x=1"), false);
  assert.equal(requestLimit("PATCH", platformPath), 4096);
  assert.equal(requestLimit("PATCH", sessionPermsPath), 4096);

  // 2. Auth check & query rejection
  await req(platformPath, 401, { auth: false });
  await req(sessionPermsPath, 401, { auth: false });
  assert.equal((await req(platformPath + "?foo=bar", 400)).body.code, "INVALID_PERMISSIONS_QUERY");
  assert.equal((await req(sessionPermsPath + "?foo=bar", 400)).body.code, "INVALID_PERMISSIONS_QUERY");
  assert.equal((await req("/api/agents/codex/permissions", 404)).body.code, "PERMISSIONS_UNSUPPORTED");

  // 3. Initial GET from IDE baseline (both platform & session endpoints match identically)
  const { response: getRes, body: initial } = await req(platformPath, 200);
  assert.equal(getRes.headers.get("cache-control"), "no-store");
  assert.equal(initial.scope, "platform");
  assert.equal(initial.platform, "antigravity");
  assert.equal(initial.terminalAutoExecution, "eager");
  assert.equal(initial.artifactReviewMode, "always");
  assert.equal(initial.permissionMode, "full");
  assert.deepEqual(initial.options, {
    terminalAutoExecution: ["off", "auto", "sandbox", "eager"],
    artifactReviewMode: ["always", "auto", "turbo"],
  });
  assert.equal(initial.writable, true);
  assert.equal(initial.effective, "next_turn");
  assert.match(initial.revision, /^[a-f0-9]{32}$/);
  assert.equal(initial.source, "ide_global");
  assert.deepEqual(initial.ideBaseline, {
    terminalAutoExecution: "eager",
    artifactReviewMode: "always",
    secureMode: false,
    allowNonWorkspaceFiles: false,
    allowGitignoreFiles: false,
  });
  assert.equal(initial.reason, null);

  const { body: viaSession } = await req(sessionPermsPath, 200);
  assert.deepEqual(viaSession, initial);

  // Also works for any valid Antigravity session ID even if not yet on disk
  const { body: viaUnmaterialized } = await req("/api/agents/sessions/antigravity%3Aunmaterialized-valid-id/permissions", 200);
  assert.deepEqual(viaUnmaterialized, initial);

  // Telemetry before override reflects ide_global + platform scope
  const { body: telBefore } = await req(sessionRoute + "/telemetry?include=overview", 200);
  assert.equal(telBefore.environment.permission, "full");
  assert.equal(telBefore.environment.permissionSource, "ide_global");
  assert.equal(telBefore.environment.permissionEffective, "next_turn");
  assert.equal(telBefore.environment.permissionScope, "platform");
  assert.equal(telBefore.environment.terminalAutoExecution, "eager");
  assert.equal(telBefore.environment.artifactReviewMode, "always");

  // Send before any gateway override -> no toolConfig forced (follows IDE natively)
  await req(sessionRoute + "/messages", 202, {
    method: "POST",
    payload: { operationId: "ag-perm-send-baseline", text: "Hello baseline" },
  });
  assert.equal(sends.length, 1);
  assert.equal(sends[0].cascadeConfig, undefined);

  // 4. PATCH validation failures (422 INVALID_PERMISSIONS)
  for (const bad of [
    {},
    { operationId: "", expectedRevision: initial.revision, terminalAutoExecution: "auto" },
    { operationId: "ag-perm-bad-rev", expectedRevision: "short", terminalAutoExecution: "auto" },
    { operationId: "ag-perm-bad-enum", expectedRevision: initial.revision, terminalAutoExecution: "yolo" },
    { operationId: "ag-perm-bad-review", expectedRevision: initial.revision, artifactReviewMode: "never" },
    { operationId: "ag-perm-empty-change", expectedRevision: initial.revision },
    { operationId: "ag-perm-unknown-key", expectedRevision: initial.revision, terminalAutoExecution: "auto", extra: 1 },
    { operationId: "ag-perm-conflict-follow", expectedRevision: initial.revision, followIde: true, terminalAutoExecution: "auto" },
  ]) {
    const { body } = await req(platformPath, 422, { method: "PATCH", payload: bad });
    assert.equal(body.code, "INVALID_PERMISSIONS", JSON.stringify(bad));
  }

  // 5. PATCH happy path -> saves gateway_global atomically
  const patch1 = {
    operationId: "ag-perm-patch-0001",
    expectedRevision: initial.revision,
    terminalAutoExecution: "auto",
    artifactReviewMode: "turbo",
  };
  const { response: patchRes, body: updated } = await req(platformPath, 200, { method: "PATCH", payload: patch1 });
  assert.equal(patchRes.headers.get("cache-control"), "no-store");
  assert.equal(updated.source, "gateway_global");
  assert.equal(updated.terminalAutoExecution, "auto");
  assert.equal(updated.artifactReviewMode, "turbo");
  assert.equal(updated.permissionMode, "approval");
  assert.notEqual(updated.revision, initial.revision);
  assert.equal(updated.replayed, undefined);

  // Persisted JSON file exists and is valid
  const overrideFile = join(stateDir, "antigravity-permissions.json");
  assert.equal(existsSync(overrideFile), true);
  const persisted = JSON.parse(await readFile(overrideFile, "utf8"));
  assert.equal(persisted.terminalAutoExecution, "auto");
  assert.equal(persisted.artifactReviewMode, "turbo");

  // 6. Idempotent replay returns 200 with replayed: true
  const { body: replayed } = await req(platformPath, 200, { method: "PATCH", payload: patch1 });
  assert.equal(replayed.replayed, true);
  assert.equal(replayed.revision, updated.revision);
  assert.equal(replayed.terminalAutoExecution, "auto");

  // Same operationId with different payload -> 409 OP_CONFLICT
  const { body: opConflict } = await req(platformPath, 409, {
    method: "PATCH",
    payload: { ...patch1, terminalAutoExecution: "off" },
  });
  assert.equal(opConflict.code, "OP_CONFLICT");

  // Stale expectedRevision with new operationId -> 409 PERMISSIONS_CHANGED
  const { body: staleRev } = await req(platformPath, 409, {
    method: "PATCH",
    payload: { ...patch1, operationId: "ag-perm-stale-0001" },
  });
  assert.equal(staleRev.code, "PERMISSIONS_CHANGED");

  // 7. Telemetry immediately reflects updated gateway_global override (cache invalidated!)
  const { body: telAfter } = await req(sessionRoute + "/telemetry?include=overview", 200);
  assert.equal(telAfter.environment.permission, "approval");
  assert.equal(telAfter.environment.permissionSource, "gateway_global");
  assert.equal(telAfter.environment.permissionEffective, "next_turn");
  assert.equal(telAfter.environment.permissionScope, "platform");
  assert.equal(telAfter.environment.terminalAutoExecution, "auto");
  assert.equal(telAfter.environment.artifactReviewMode, "turbo");

  // 8. Live enforcement: SendUserCascadeMessage without model override STILL sends cascadeConfig.plannerConfig.toolConfig
  await req(sessionRoute + "/messages", 202, {
    method: "POST",
    payload: { operationId: "ag-perm-send-auto-turbo", text: "Check toolConfig without model" },
  });
  assert.equal(sends.length, 2);
  assert.deepEqual(sends[1].cascadeConfig, {
    plannerConfig: {
      toolConfig: {
        runCommand: { autoCommandConfig: { autoExecutionPolicy: 2 } },
        notifyUser: { artifactReviewMode: 2 },
      },
    },
  });

  // GetSlashCommands also receives toolConfig
  await req(sessionRoute + "/slash-commands", 200);
  assert.equal(slashCalls.length, 1);
  assert.deepEqual(slashCalls[0].cascadeConfig, {
    plannerConfig: {
      toolConfig: {
        runCommand: { autoCommandConfig: { autoExecutionPolicy: 2 } },
        notifyUser: { artifactReviewMode: 2 },
      },
    },
  });

  // 9. PATCH via session-scoped endpoint updates platform-global state (partial update: sandbox + keep turbo -> workspace)
  const { body: viaSessionPatch } = await req(sessionPermsPath, 200, {
    method: "PATCH",
    payload: {
      operationId: "ag-perm-via-session-01",
      expectedRevision: updated.revision,
      terminalAutoExecution: "sandbox",
    },
  });
  assert.equal(viaSessionPatch.source, "gateway_global");
  assert.equal(viaSessionPatch.terminalAutoExecution, "sandbox");
  assert.equal(viaSessionPatch.artifactReviewMode, "turbo");
  assert.equal(viaSessionPatch.permissionMode, "workspace");

  // Combine with a model override -> plannerConfig contains BOTH planModel AND toolConfig!
  const { body: modelBefore } = await req(sessionRoute + "/model-settings", 200);
  await req(sessionRoute + "/model-settings", 200, {
    method: "PATCH",
    payload: { revision: modelBefore.revision, modelId: "neon-high" },
  });
  await req(sessionRoute + "/messages", 202, {
    method: "POST",
    payload: { operationId: "ag-perm-send-sandbox-model", text: "Check merged plannerConfig" },
  });
  assert.equal(sends.length, 3);
  assert.deepEqual(sends[2].cascadeConfig, {
    plannerConfig: {
      planModel: "MODEL_HIGH",
      toolConfig: {
        runCommand: { autoCommandConfig: { autoExecutionPolicy: 4 } },
        notifyUser: { artifactReviewMode: 2 },
      },
    },
  });

  // 10. Override persists across gateway restart
  await gateway.close();
  await start();
  const { body: afterRestart } = await req(platformPath, 200);
  assert.equal(afterRestart.source, "gateway_global");
  assert.equal(afterRestart.terminalAutoExecution, "sandbox");
  assert.equal(afterRestart.artifactReviewMode, "turbo");
  assert.equal(afterRestart.revision, viaSessionPatch.revision);

  // 11. followIde: true clears override file and restores ide_global
  const { body: reset } = await req(platformPath, 200, {
    method: "PATCH",
    payload: {
      operationId: "ag-perm-follow-ide-01",
      expectedRevision: afterRestart.revision,
      followIde: true,
    },
  });
  assert.equal(reset.source, "ide_global");
  assert.equal(reset.terminalAutoExecution, "eager");
  assert.equal(reset.artifactReviewMode, "always");
  assert.equal(reset.permissionMode, "full");
  assert.equal(reset.revision, initial.revision);
  assert.equal(existsSync(overrideFile), false);

  const { body: telReset } = await req(sessionRoute + "/telemetry?include=overview", 200);
  assert.equal(telReset.environment.permission, "full");
  assert.equal(telReset.environment.permissionSource, "ide_global");

  // Send after followIde: true -> model override remains, toolConfig override is cleared
  await req(sessionRoute + "/messages", 202, {
    method: "POST",
    payload: { operationId: "ag-perm-send-after-follow", text: "After followIde" },
  });
  assert.equal(sends.length, 4);
  assert.deepEqual(sends[3].cascadeConfig, { plannerConfig: { planModel: "MODEL_HIGH" } });

  // 12. External IDE state.vscdb change updates ideBaseline & invalidates stale revision
  createStateDb(stateDb, {
    agentPreferences: encodeUnifiedTopic([
      ["terminalAutoExecutionPolicySentinelKey", protoVarint(2, 1)], // off
      ["artifactReviewPolicySentinelKey", protoVarint(2, 1)], // always
    ]),
  });
  const { body: afterIdeChange } = await req(platformPath, 200);
  assert.equal(afterIdeChange.terminalAutoExecution, "off");
  assert.equal(afterIdeChange.artifactReviewMode, "always");
  assert.equal(afterIdeChange.permissionMode, "readonly");
  assert.notEqual(afterIdeChange.revision, reset.revision);
  assert.equal((await req(platformPath, 409, {
    method: "PATCH",
    payload: { operationId: "ag-perm-ide-drift-01", expectedRevision: reset.revision, terminalAutoExecution: "eager" },
  })).body.code, "PERMISSIONS_CHANGED");

  // 13. holdSessionWrites returns writable: false on GET and 503 SESSION_WRITES_HELD on PATCH
  await gateway.close();
  await start({ holdSessionWrites: true });
  const { body: heldView } = await req(platformPath, 200);
  assert.equal(heldView.writable, false);
  assert.equal(heldView.reason, "SESSION_WRITES_HELD");
  assert.equal((await req(platformPath, 503, {
    method: "PATCH",
    payload: { operationId: "ag-perm-held-01", expectedRevision: heldView.revision, terminalAutoExecution: "auto" },
  })).body.code, "SESSION_WRITES_HELD");
  assert.equal((await req(sessionPermsPath, 503, {
    method: "PATCH",
    payload: { operationId: "ag-perm-held-02", expectedRevision: heldView.revision, terminalAutoExecution: "auto" },
  })).body.code, "SESSION_WRITES_HELD");
});

test("antigravityPermissions unit helper handles missing stateDir cleanly", async () => {
  const perms = antigravityPermissions({ antigravityStateDb: null });
  const view = await perms.read();
  assert.equal(view.source, "ide_global");
  assert.equal(view.terminalAutoExecution, "off");
  assert.equal(view.artifactReviewMode, "always");
  assert.equal(view.permissionMode, "readonly");
  assert.equal(perms.toolConfig(), undefined);
});
