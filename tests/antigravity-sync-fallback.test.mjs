import { tmpdir } from "node:os";
import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp, rm, utimes, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { pathToFileURL } from "node:url";
import { createGateway } from "../gateway/create-gateway.mjs";

const evidenceBase = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-tests"));

function varint(value) {
  const bytes = [];
  for (let rest = BigInt(value); ; rest >>= 7n) {
    bytes.push(Number(rest & 127n) | (rest > 127n ? 128 : 0));
    if (rest <= 127n) return Buffer.from(bytes);
  }
}
const protoNum = (id, value) => Buffer.concat([varint(id * 8), varint(value)]);
const protoBytes = (id, value) => {
  const buf = Buffer.isBuffer(value) ? value : Buffer.from(value);
  return Buffer.concat([varint(id * 8 + 2), varint(buf.length), buf]);
};

function createNativeDb(file, cascadeId, modelEnumNumber = 1532) {
  const db = new DatabaseSync(file);
  try {
    db.exec("CREATE TABLE trajectory_meta(cascade_id TEXT); CREATE TABLE steps(idx INTEGER PRIMARY KEY, step_type INTEGER, status INTEGER, metadata BLOB, step_payload BLOB); CREATE TABLE gen_metadata(idx INTEGER, data BLOB)");
    db.prepare("INSERT INTO trajectory_meta VALUES (?)").run(cascadeId);
    const start = 1800001000;
    const stepMeta = Buffer.concat([
      protoBytes(1, protoNum(1, start)),
      protoBytes(7, protoNum(1, start + 2)),
      protoBytes(20, Buffer.concat([protoNum(2, 1), protoBytes(4, cascadeId)])),
    ]);
    // Step 0: USER_INPUT (type 14, status 3 DONE) -> without LS probe, nativeHistory alone would report "unknown"
    db.prepare("INSERT INTO steps VALUES (0, 14, 3, ?, ?)").run(
      stepMeta,
      protoBytes(19, protoBytes(2, "Check evicted session")),
    );
    // Step 1: PLANNER_RESPONSE (type 15, status 3 DONE) with gen_metadata using enum 1532 (MODEL_PLACEHOLDER_M532) and NO display name
    db.prepare("INSERT INTO steps VALUES (1, 15, 3, ?, ?)").run(stepMeta, protoBytes(20, protoBytes(1, "")));
    const usage = protoBytes(4, Buffer.concat([
      protoNum(1, modelEnumNumber),
      protoNum(2, 120),
      protoNum(5, 80),
      protoNum(3, 60),
      protoNum(9, 10),
    ]));
    const chat = Buffer.concat([
      protoNum(3, modelEnumNumber),
      usage,
      protoBytes(11, protoNum(2, 200_000_000)),
      protoBytes(19, "gemini-4-neon"),
    ]);
    db.prepare("INSERT INTO gen_metadata VALUES (1, ?)").run(Buffer.concat([protoBytes(1, chat), protoNum(2, 1)]));
  } finally {
    db.close();
  }
}

test("ISS-269: evicted session absent from GetAllCascadeTrajectories resolves model catalog, labels, status, slash commands and immediate send via single live LS", { timeout: 20000 }, async t => {
  await mkdir(evidenceBase, { recursive: true });
  const root = await mkdtemp(join(evidenceBase, "ag-iss269-single-"));
  const brain = join(root, "brain");
  const conversations = join(root, "conversations");
  await Promise.all([mkdir(brain, { recursive: true }), mkdir(conversations, { recursive: true })]);

  // Evicted session 1: transcript.jsonl ended on stale USER_INPUT (> 45m ago -> local status "unknown")
  const evictedId = "11111111-2222-4333-8444-555555550029";
  const evictedLogs = join(brain, evictedId, ".system_generated", "logs");
  await mkdir(evictedLogs, { recursive: true });
  const evictedTranscript = join(evictedLogs, "transcript.jsonl");
  const staleAt = new Date(Date.now() - 2 * 60 * 60 * 1000);
  await writeFile(
    evictedTranscript,
    JSON.stringify({
      step_index: 0,
      type: "USER_INPUT",
      source: "USER_EXPLICIT",
      status: "DONE",
      content: "Old message before IDE restart",
      created_at: staleAt.toISOString(),
    }) + "\n",
  );
  await utimes(evictedTranscript, staleAt, staleAt);

  // Evicted session 2: sqlite-only session with MODEL_PLACEHOLDER_M532 (enum 1532) and no modelDisplayName
  const sqliteId = "9093325a-b58e-4747-86ba-bab8c13d0030";
  createNativeDb(join(conversations, sqliteId + ".db"), sqliteId, 1532);

  // Evicted session 3: currently running in LS despite absence from GetAllCascadeTrajectories
  const runningId = "7093325a-b58e-4747-86ba-bab8c13d0031";
  const runningLogs = join(brain, runningId, ".system_generated", "logs");
  await mkdir(runningLogs, { recursive: true });
  await writeFile(join(runningLogs, "transcript.jsonl"), "");

  // conversation_summaries.db provides step_count hint and workspace for evictedId
  const summariesDb = join(root, "conversation_summaries.db");
  const sdb = new DatabaseSync(summariesDb);
  sdb.exec("CREATE TABLE conversation_summaries(conversation_id TEXT PRIMARY KEY, title TEXT, workspace_uris TEXT, status TEXT, step_count INTEGER, not_fully_idle INTEGER)");
  sdb.prepare("INSERT INTO conversation_summaries VALUES (?, ?, ?, ?, ?, ?)").run(
    evictedId, "Evicted Session", JSON.stringify([pathToFileURL(root).href]), "CASCADE_RUN_STATUS_IDLE", 2, 0,
  );
  sdb.close();

  // usage_monitor cache for evictedId has MODEL_PLACEHOLDER_M532 without human modelDisplayName
  const usageCache = join(root, "trajectory_usage_cache.json");
  await writeFile(usageCache, JSON.stringify({
    [evictedId]: {
      steps: [{
        stepIndex: 1,
        modelKey: "MODEL_PLACEHOLDER_M532",
        modelDisplayName: "MODEL_PLACEHOLDER_M532",
        responseModel: "gemini-4-neon",
        createdAt: staleAt.toISOString(),
        isComplete: true,
        inputTokens: 100,
        cacheReadTokens: 400,
        outputTokens: 80,
        totalDurationSec: 2,
        nativeTtftSec: 0.4,
        reportedContextLimitTokens: 1000000,
      }],
      subagentRefs: [],
    },
  }));

  const stepCalls = [];
  const sends = [];
  const hub = createServer(async (req, res) => {
    let raw = "";
    for await (const chunk of req) raw += chunk;
    const payload = JSON.parse(raw || "{}");
    const method = req.url.split("/").at(-1);
    const reply = (value, status = 200) =>
      res.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(value));

    if (method === "GetAllCascadeTrajectories") {
      // Top-149 only: NONE of evictedId / sqliteId / runningId are present
      return reply({
        trajectorySummaries: {
          "other-recent-session-01": { status: "CASCADE_RUN_STATUS_IDLE", stepCount: 4 },
        },
      });
    }
    if (method === "GetCascadeModelConfigData") {
      return reply({
        clientModelConfigs: [
          { modelId: "MODEL_PLACEHOLDER_M532", label: "Gemini 4 Neon (High)", supportsImages: true, modelOrAlias: { model: "MODEL_PLACEHOLDER_M532" } },
          { modelId: "MODEL_PLACEHOLDER_M531", label: "Gemini 4 Neon (Low)", modelOrAlias: { model: "MODEL_PLACEHOLDER_M531" } },
        ],
        defaultOverrideModelConfig: { modelOrAlias: { model: "MODEL_PLACEHOLDER_M532" } },
      });
    }
    if (method === "GetCascadeTrajectorySteps") {
      stepCalls.push(payload);
      const id = payload.cascadeId;
      let steps = [];
      if (id === evictedId || id === sqliteId) {
        steps = [
          { type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId: "old-turn-1", createdAt: staleAt.toISOString() }, userInput: { userResponse: "Hello" } },
          { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId: "old-turn-1", createdAt: staleAt.toISOString() }, plannerResponse: { response: "All done." } },
        ];
      } else if (id === runningId) {
        steps = [
          { type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId: "live-evicted-turn", createdAt: new Date().toISOString() }, userInput: { userResponse: "Working" } },
          { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_GENERATING", metadata: { executionId: "live-evicted-turn", createdAt: new Date().toISOString() }, plannerResponse: { response: "Still going..." } },
        ];
      }
      const from = payload.stepOffset ?? 0;
      return reply({ steps: steps.slice(from, payload.limit ? from + payload.limit : undefined) });
    }
    if (method === "GetSlashCommands") {
      return reply({
        commands: [{ description: "Compact", info: { type: "SLASH_COMMAND_TYPE_SYSTEM", name: "compact" } }],
      });
    }
    if (method === "GetAllWorkflows") return reply({ workflows: [] });
    if (method === "ListMcpPrompts") return reply({ prompts: [] });
    if (method === "SendUserCascadeMessage") {
      sends.push(payload);
      return reply({});
    }
    return reply({}, 404);
  });
  hub.listen(0, "127.0.0.1");
  await once(hub, "listening");

  const connectionFile = join(root, "hub_1.json");
  await writeFile(connectionFile, JSON.stringify({
    httpPort: hub.address().port, csrfToken: "iss269-csrf", lsVersion: "2.36.0",
  }));

  const appKey = "iss269-test-key";
  const gateway = await createGateway({
    appKey,
    stateDir: join(root, "state"),
    codexHome: root,
    codexAccount: false,
    antigravityBrain: brain,
    antigravitySummaries: summariesDb,
    antigravityTelemetryCache: usageCache,
    antigravityAgentApi: { daemonDirectory: root, sessions: new Set() },
    usageHeatmapPrewarm: false,
  });
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  const origin = "http://127.0.0.1:" + gateway.server.address().port;

  t.after(async () => {
    await gateway.close();
    hub.closeAllConnections();
    await new Promise(resolveClose => hub.close(resolveClose));
    await rm(root, { recursive: true, force: true }).catch(() => {});
  });

  async function req(path, { method = "GET", payload } = {}) {
    const res = await fetch(origin + path, {
      method,
      headers: {
        "X-Pocket-App-Key": appKey,
        ...(payload !== undefined ? { "Content-Type": "application/json" } : {}),
      },
      ...(payload !== undefined ? { body: JSON.stringify(payload) } : {}),
    });
    return { status: res.status, body: await res.json() };
  }

  const evictedRoute = "/api/agents/sessions/" + encodeURIComponent("antigravity:" + evictedId);
  const sqliteRoute = "/api/agents/sessions/" + encodeURIComponent("antigravity:" + sqliteId);
  const runningRoute = "/api/agents/sessions/" + encodeURIComponent("antigravity:" + runningId);

  // 1. Cold-cache telemetry translates MODEL_PLACEHOLDER_M532 -> "Gemini 4 Neon (High)" BEFORE /model-settings is ever called
  const ctxEvicted = await req(evictedRoute + "/context");
  assert.equal(ctxEvicted.status, 200);
  assert.equal(ctxEvicted.body.requestedModelId, "MODEL_PLACEHOLDER_M532");
  assert.equal(ctxEvicted.body.modelLabel, "Gemini 4 Neon (High)");
  assert.equal(ctxEvicted.body.thinkingEffort, "high");

  const telSqlite = await req(sqliteRoute + "/telemetry?include=overview,models,steps");
  assert.equal(telSqlite.status, 200);
  assert.equal(telSqlite.body.source, "antigravity.sqlite");
  assert.equal(telSqlite.body.overview.requestedModelId, "MODEL_PLACEHOLDER_M532");
  assert.equal(telSqlite.body.overview.modelLabel, "Gemini 4 Neon (High)");
  assert.equal(telSqlite.body.overview.thinkingEffort, "high");
  assert.equal(telSqlite.body.models[0].modelLabel, "Gemini 4 Neon (High)");
  assert.equal(telSqlite.body.stepsPage.items[0].modelLabel, "Gemini 4 Neon (High)");

  // 2. /model-settings resolves full catalog & writable: true despite absence from GetAllCascadeTrajectories
  const modelRes = await req(evictedRoute + "/model-settings?observed=1");
  assert.equal(modelRes.status, 200);
  assert.equal(modelRes.body.availability, "available");
  assert.equal(modelRes.body.writable, true);
  assert.ok(modelRes.body.options.some(opt => opt.id === "MODEL_PLACEHOLDER_M532" && opt.label === "Gemini 4 Neon (High)"));
  assert.equal(modelRes.body.lastExecution?.thinking, "high");

  const patchModel = await req(evictedRoute + "/model-settings", {
    method: "PATCH",
    payload: { revision: modelRes.body.revision, modelId: "MODEL_PLACEHOLDER_M532" },
  });
  assert.equal(patchModel.status, 200);
  assert.equal(patchModel.body.current.modelId, "MODEL_PLACEHOLDER_M532");

  // 3. /status does NOT get stuck in "unknown" / "TURN_SYNCING" when GetCascadeTrajectorySteps confirms DONE
  stepCalls.length = 0;
  const stEvicted = await req(evictedRoute + "/status");
  assert.equal(stEvicted.status, 200);
  assert.equal(stEvicted.body.status, "idle");
  assert.equal(stEvicted.body.currentTurnId, null);
  assert.equal(stEvicted.body.sendModes.immediate.available, true);
  assert.equal(stEvicted.body.sendModes.immediate.target, "new_turn");
  assert.notEqual(stEvicted.body.sendModes.immediate.reasonCode, "TURN_SYNCING");
  assert.equal(stepCalls.length, 1);

  // Repeated /status uses cached probe (does not hammer LS)
  const stEvictedCached = await req(evictedRoute + "/status");
  assert.equal(stEvictedCached.body.status, "idle");
  assert.equal(stepCalls.length, 1);

  // SQLite-only evicted session also resolves cleanly to idle
  const stSqlite = await req(sqliteRoute + "/status");
  assert.equal(stSqlite.status, 200);
  assert.equal(stSqlite.body.status, "idle");
  assert.equal(stSqlite.body.sendModes.immediate.available, true);
  assert.equal(stSqlite.body.sendModes.immediate.target, "new_turn");

  // Running evicted session resolves to running + active turnId
  const stRunning = await req(runningRoute + "/status");
  assert.equal(stRunning.status, 200);
  assert.equal(stRunning.body.status, "running");
  assert.equal(stRunning.body.currentTurnId, "live-evicted-turn");
  assert.equal(stRunning.body.sendModes.immediate.available, true);
  assert.equal(stRunning.body.sendModes.immediate.expectedTurnId, "live-evicted-turn");

  // 4. Slash commands work for evicted session
  const slashRes = await req(evictedRoute + "/slash-commands");
  assert.equal(slashRes.status, 200);
  assert.ok(slashRes.body.slashCommands.some(cmd => cmd.name === "compact"));

  // 5. SSE /stream on evicted session emits idle (not stuck in unknown / TURN_SYNCING)
  const msgPage = await req(evictedRoute + "/messages?limit=5");
  assert.equal(msgPage.status, 200);
  assert.equal(msgPage.body.session.status, "idle");
  const sseRes = await fetch(origin + evictedRoute + "/stream", {
    headers: { "X-Pocket-App-Key": appKey, "Last-Event-ID": msgPage.body.latestEventId },
    signal: AbortSignal.timeout(5000),
  });
  assert.equal(sseRes.status, 200);
  const reader = sseRes.body.pipeThrough(new TextDecoderStream()).getReader();
  try {
    let buffer = "";
    let statusFrame;
    while (!statusFrame) {
      const { value, done } = await reader.read();
      assert.equal(done, false);
      buffer += value;
      const packet = buffer.split("\n\n").slice(0, -1).find(frame => frame.startsWith("event: status\n"));
      if (packet) statusFrame = JSON.parse(packet.split("\n").find(line => line.startsWith("data: ")).slice(6));
    }
    assert.equal(statusFrame.status, "idle");
    assert.equal(statusFrame.sendModes.immediate.available, true);
    assert.equal(statusFrame.sendModes.immediate.target, "new_turn");
  } finally {
    await reader.cancel();
  }

  // 6. Immediate send works for evicted idle session
  const sendRes = await req(evictedRoute + "/messages", {
    method: "POST",
    payload: { operationId: "iss269-immediate-send", mode: "steer", text: "Resume evicted session" },
  });
  assert.equal(sendRes.status, 202);
  assert.equal(sends.length, 1);
  assert.equal(sends[0].cascadeId, evictedId);
  assert.equal(sends[0].deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
  assert.equal(sends[0].cascadeConfig?.plannerConfig?.planModel, "MODEL_PLACEHOLDER_M532");
});

test("ISS-269: multiple ambiguous LS windows without summary match fail safely without guessing", { timeout: 15000 }, async t => {
  await mkdir(evidenceBase, { recursive: true });
  const root = await mkdtemp(join(evidenceBase, "ag-iss269-multi-"));
  const brain = join(root, "brain");
  const missingId = "11111111-2222-4333-8444-555555559999";
  const logs = join(brain, missingId, ".system_generated", "logs");
  await mkdir(logs, { recursive: true });
  await writeFile(join(logs, "transcript.jsonl"), "");

  const stepCalls = [];
  async function startWindow(index) {
    const server = createServer(async (req, res) => {
      let raw = "";
      for await (const chunk of req) raw += chunk;
      const method = req.url.split("/").at(-1);
      const reply = (value, status = 200) =>
        res.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(value));
      if (method === "GetAllCascadeTrajectories") return reply({ trajectorySummaries: {} });
      if (method === "GetWorkspaceInfos") return reply({ workspaceInfos: [{ workspaceUri: pathToFileURL(join(root, "w-" + index)).href }] });
      if (method === "GetCascadeModelConfigData") {
        return reply({ clientModelConfigs: [{ modelId: "win-" + index, label: "Window " + index, modelOrAlias: { model: "MODEL_W" + index } }] });
      }
      if (method === "GetCascadeTrajectorySteps") {
        stepCalls.push(index);
        return reply({ steps: [{ type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", plannerResponse: { response: "done" } }] });
      }
      if (method === "GetSlashCommands") return reply({ commands: [] });
      if (method === "GetAllWorkflows") return reply({ workflows: [] });
      if (method === "ListMcpPrompts") return reply({ prompts: [] });
      return reply({}, 404);
    });
    server.listen(0, "127.0.0.1");
    await once(server, "listening");
    t.after(() => { server.closeAllConnections(); return new Promise(resolveClose => server.close(resolveClose)); });
    await writeFile(join(root, "hub_" + index + ".json"), JSON.stringify({
      httpPort: server.address().port, csrfToken: "csrf-" + index, lsVersion: "2.36.0",
    }));
  }

  await startWindow(1);
  await startWindow(2);

  const appKey = "iss269-multi-key";
  const gateway = await createGateway({
    appKey,
    stateDir: join(root, "state"),
    codexHome: root,
    codexAccount: false,
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    antigravityAgentApi: { daemonDirectory: root, sessions: new Set() },
    usageHeatmapPrewarm: false,
  });
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  const origin = "http://127.0.0.1:" + gateway.server.address().port;

  t.after(async () => {
    await gateway.close();
    await rm(root, { recursive: true, force: true }).catch(() => {});
  });

  const route = "/api/agents/sessions/" + encodeURIComponent("antigravity:" + missingId);
  const get = path => fetch(origin + path, { headers: { "X-Pocket-App-Key": appKey } });

  // Model settings must stay unavailable (multi-window ambiguity preserved)
  const modelRes = await get(route + "/model-settings");
  assert.equal(modelRes.status, 200);
  const modelBody = await modelRes.json();
  assert.equal(modelBody.availability, "unavailable");
  assert.equal(modelBody.writable, false);

  // PATCH model settings must reject with 503 ANTIGRAVITY_BRIDGE_AMBIGUOUS
  const patchRes = await fetch(origin + route + "/model-settings", {
    method: "PATCH",
    headers: { "X-Pocket-App-Key": appKey, "Content-Type": "application/json" },
    body: JSON.stringify({ revision: "1", modelId: "win-1" }),
  });
  assert.equal(patchRes.status, 503);
  assert.equal((await patchRes.json()).code, "ANTIGRAVITY_BRIDGE_AMBIGUOUS");

  // Status must NOT guess a window or probe GetCascadeTrajectorySteps
  const statusRes = await get(route + "/status");
  assert.equal(statusRes.status, 200);
  const statusBody = await statusRes.json();
  assert.equal(statusBody.status, "unknown");
  assert.equal(stepCalls.length, 0);

  // Slash commands must not guess a window
  const slashRes = await get(route + "/slash-commands");
  assert.equal(slashRes.status, 503);
});
