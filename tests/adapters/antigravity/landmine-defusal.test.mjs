import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp, rm, utimes, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { pathToFileURL } from "node:url";
import { antigravityAdapter } from "../../../gateway/adapters/antigravity/adapter.mjs";
import { createNativeDelivery } from "../../../gateway/adapters/antigravity/native-delivery.mjs";
import { createNativeExecution } from "../../../gateway/adapters/antigravity/native-execution.mjs";
import { createNativeModelsAndCommands, nativeDefaultProfile } from "../../../gateway/adapters/antigravity/native-models-and-commands.mjs";
import { approvalPayload } from "../../../gateway/adapters/antigravity/pending-approval.mjs";
import { decodeQuestion, questionPort } from "../../../gateway/adapters/antigravity/pending-interactions.mjs";
import {
  antigravityPermissionMode,
  antigravityPermissions,
  decodeIdePreferences,
} from "../../../gateway/adapters/antigravity/permissions.mjs";
import { readAgySqlite, readAgyTurnSqlite } from "../../../gateway/adapters/antigravity/sqlite-fallback.mjs";

function varint(value) {
  let n = BigInt(value);
  const bytes = [];
  do {
    let b = Number(n & 0x7fn);
    n >>= 7n;
    if (n > 0n) b |= 0x80;
    bytes.push(b);
  } while (n > 0n);
  return Buffer.from(bytes);
}

function fieldVarint(id, value) {
  return Buffer.concat([varint((id << 3) | 0), varint(value)]);
}

function fieldBytes(id, payload) {
  const buf = Buffer.isBuffer(payload) ? payload : Buffer.from(payload, "utf8");
  return Buffer.concat([varint((id << 3) | 2), varint(buf.length), buf]);
}

function encodeUnifiedTopic(entries) {
  return Buffer.concat(entries.map(([key, innerBuf]) => {
    const row = fieldBytes(1, innerBuf.toString("base64"));
    const mapEntry = Buffer.concat([fieldBytes(1, key), fieldBytes(2, row)]);
    return fieldBytes(1, mapEntry);
  })).toString("base64");
}

test("P0-1: Antigravity create chooses compatible 3.x IDE window alongside 2.x windows and rejects older downgrades", async t => {
  const dir = await mkdtemp(join(tmpdir(), "ag-p01-create-"));
  const oldDir = await mkdtemp(join(tmpdir(), "ag-p01-old-"));
  const brain = join(dir, "brain");
  await mkdir(brain, { recursive: true });
  const summaries = join(dir, "summaries.db");
  const db = new DatabaseSync(summaries);
  db.exec("CREATE TABLE conversation_summaries(conversation_id TEXT, title TEXT, workspace_uris TEXT, parent_conversation_id TEXT, status TEXT, killed INTEGER)");
  const project = join(dir, "proj");
  const other = join(dir, "other");
  const servers = [];

  async function spawnHub(number, cwd, lsVersion) {
    const calls = [];
    const server = createServer(async (req, res) => {
      let json = "";
      for await (const chunk of req) json += chunk;
      const body = JSON.parse(json || "{}");
      const method = req.url.split("/").at(-1);
      calls.push({ method, body });
      const responses = {
        GetWorkspaceInfos: { workspaceInfos: [{ workspaceUri: pathToFileURL(cwd).href }] },
        GetAllCascadeTrajectories: { trajectorySummaries: {} },
        GetCascadeModelConfigData: { clientModelConfigs: [{ modelId: "m1", modelOrAlias: { alias: "fast" } }] },
        StartCascade: { cascadeId: body.cascadeId },
      };
      res.writeHead(Object.hasOwn(responses, method) ? 200 : 404, { "content-type": "application/json" });
      res.end(JSON.stringify(responses[method] ?? {}));
    });
    server.listen(0, "127.0.0.1");
    await once(server, "listening");
    servers.push(server);
    const file = join(dir, `hub_${number}.json`);
    await writeFile(file, JSON.stringify({ httpPort: server.address().port, csrfToken: "fixture", lsVersion }));
    await utimes(file, number, number);
    return { calls };
  }

  const win2 = await spawnHub(1, project, "2.38.0");
  const win3Other = await spawnHub(2, other, "3.0.0");
  const win3Match = await spawnHub(3, project, "3.0.0");

  const adapter = antigravityAdapter({
    antigravityBrain: brain,
    antigravitySummaries: summaries,
    antigravityUsageSnapshot: null,
    antigravityAgentApi: { daemonDirectory: dir, createIdeVersion: "2.34.0" },
  });
  await writeFile(join(oldDir, "hub_1.json"), JSON.stringify({ httpPort: 1, csrfToken: "x", lsVersion: "2.32.0" }));
  await writeFile(join(oldDir, "hub_2.json"), JSON.stringify({ httpPort: 2, csrfToken: "x", lsVersion: "2.33.0" }));
  const oldAdapter = antigravityAdapter({
    antigravityBrain: brain,
    antigravitySummaries: summaries,
    antigravityUsageSnapshot: null,
    antigravityAgentApi: { daemonDirectory: oldDir, createIdeVersion: "2.34.0" },
  });

  t.after(async () => {
    await adapter.close();
    await oldAdapter.close();
    for (const s of servers) { s.closeAllConnections(); await new Promise(r => s.close(r)); }
    db.close();
    await rm(dir, { recursive: true, force: true });
    await rm(oldDir, { recursive: true, force: true });
  });

  await adapter.create({ cwd: project, initialMessage: "hi from mixed 2.x+3.x" });
  assert.equal(win2.calls.filter(c => c.method === "StartCascade").length, 0);
  assert.equal(win3Other.calls.filter(c => c.method === "StartCascade").length, 0);
  assert.equal(win3Match.calls.filter(c => c.method === "StartCascade").length, 1);

  // Older windows below configured createIdeVersion remain rejected when multiple mismatched versions exist.
  await assert.rejects(() => oldAdapter.create({ cwd: project, initialMessage: "too old" }), {
    code: "ANTIGRAVITY_CREATE_IDE_UNAVAILABLE",
  });
});

test("P0-5a: non-FORCE_ASK triggerSource types preserve persistent grants while FORCE_ASK variants remain blocked", () => {
  const baseStep = triggerSource => ({
    requestedInteraction: {
      permission: {
        resource: { action: "mcp", target: "browser/open" },
        triggerSource,
      },
    },
  });

  for (const type of ["TYPE_EFFECTIVE_GRANT", "TYPE_RULE_MATCH", "TYPE_MCP_DEFAULT"]) {
    const view = approvalPayload(baseStep({ type, detail: "benign source" }), "permission");
    assert.deepEqual(
      view.approval.decisions.map(d => d.id),
      ["allow_once", "allow_session", "allow_always", "deny"],
      `expected persistent grants for ${type}`,
    );
  }

  for (const type of ["FORCE_ASK_HOOK", "TYPE_FORCE_ASK_POLICY", "force_ask_rule"]) {
    const view = approvalPayload(baseStep({ type, detail: "must confirm once" }), "permission");
    assert.deepEqual(
      view.approval.decisions.map(d => d.id),
      ["allow_once", "deny"],
      `expected persistent grants blocked for ${type}`,
    );
  }
});

test("P0-5a: unrecognized requestedInteraction branch surfaces read-only fallback instead of misclassifying as askQuestion", async () => {
  const step = {
    status: "CORTEX_STEP_STATUS_WAITING",
    metadata: {
      executionId: "exec-1",
      sourceTrajectoryStepInfo: { cascadeId: "cid-1", trajectoryId: "traj-1", stepIndex: 4 },
    },
    requestedInteraction: {
      trajectoryId: "traj-1",
      stepIndex: 4,
      confirmBrowserAction: { url: "https://example.com" },
    },
  };

  const decoded = decodeQuestion(step, "cid-1", "owner-1", true);
  assert.ok(decoded);
  assert.equal(decoded.binding.branch, "confirmBrowserAction");
  assert.equal(decoded.readOnlyFallback, true);
  assert.equal(decoded.item.kind, "approval");
  assert.equal(decoded.item.canAnswer, false);
  assert.deepEqual(decoded.item.approval.decisions, []);
  assert.equal(decoded.item.approval.subject, "confirmBrowserAction");

  // Even through questionPort on a writable LS 3.0.0, readOnlyFallback stays non-answerable.
  const connection = { lsVersion: "3.0.0", csrfToken: "tok", httpPort: 99 };
  const resident = { summaries: { "cid-1": { stepCount: 5 } }, connection };
  const port = questionPort({
    config: { connectionFile: "fixture", pendingInteractions: { enabled: true, readOnly: false } },
    sessions: new Set(["cid-1"]),
    has: () => true,
    connections: async () => [connection],
    views: async () => [resident],
    owner: () => resident,
    executionTail: async () => ({ steps: [step] }),
    nativeRequest: async () => { throw new Error("should not be called"); },
  });

  const [observed] = (await port.observePending([])).rows;
  assert.equal(observed.binding.branch, "confirmBrowserAction");
  assert.equal(observed.item.canAnswer, false);

  // Desktop closure cleanly closes the same binding without misrouting to askQuestion.
  step.status = "CORTEX_STEP_STATUS_DONE";
  delete step.requestedInteraction;
  step.completedInteractions = [{ response: { trajectoryId: "traj-1", stepIndex: 4, confirmBrowserAction: { approved: true } } }];
  const closed = await port.readPending(observed.binding);
  assert.equal(closed.closed, true);
  assert.equal(closed.desktop, true);
  assert.equal(closed.binding.branch, "confirmBrowserAction");
  assert.equal(closed.resultHash, undefined);
});

test("P0-6: permissions decoder preserves unknown enum values instead of misreporting defaults, while absent keys keep defaults", async t => {
  // Absent keys keep exact default 5-key shape (no unknownBaseline).
  assert.deepEqual(decodeIdePreferences({}), {
    terminalAutoExecution: "off",
    artifactReviewMode: "always",
    secureMode: false,
    allowNonWorkspaceFiles: false,
    allowGitignoreFiles: false,
  });

  // Unrecognized terminal enum (99) + valid artifact enum (2 = turbo)
  const unknownTerminalBlob = encodeUnifiedTopic([
    ["terminalAutoExecutionPolicySentinelKey", fieldVarint(2, 99)],
    ["artifactReviewPolicySentinelKey", fieldVarint(2, 2)],
  ]);
  assert.deepEqual(decodeIdePreferences({ agentPreferences: unknownTerminalBlob }), {
    terminalAutoExecution: "unknown",
    artifactReviewMode: "turbo",
    secureMode: false,
    allowNonWorkspaceFiles: false,
    allowGitignoreFiles: false,
    unknownBaseline: true,
  });
  assert.equal(antigravityPermissionMode("unknown", "turbo"), null);
  assert.equal(antigravityPermissionMode("off", "unknown"), null);

  // Through antigravityPermissions: partial PATCH leaving "unknown" is rejected (422); explicit full PATCH succeeds.
  const dir = await mkdtemp(join(tmpdir(), "ag-p06-perms-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const stateDb = join(dir, "state.vscdb");
  const db = new DatabaseSync(stateDb);
  db.exec("CREATE TABLE ItemTable (key TEXT PRIMARY KEY, value TEXT)");
  db.prepare("INSERT INTO ItemTable VALUES (?, ?)").run("antigravityUnifiedStateSync.agentPreferences", unknownTerminalBlob);
  db.close();

  const perms = antigravityPermissions({ stateDir: join(dir, "state"), antigravityStateDb: stateDb });
  const view = await perms.read();
  assert.equal(view.terminalAutoExecution, "unknown");
  assert.equal(view.artifactReviewMode, "turbo");
  assert.equal(view.permissionMode, null);
  assert.equal(view.ideBaseline.unknownBaseline, true);

  await assert.rejects(() => perms.write("platform", {
    operationId: "op-partial-unknown",
    expectedRevision: view.revision,
    artifactReviewMode: "auto",
  }), { status: 422, code: "INVALID_PERMISSIONS" });

  const overridden = await perms.write("platform", {
    operationId: "op-full-override",
    expectedRevision: view.revision,
    terminalAutoExecution: "sandbox",
    artifactReviewMode: "auto",
  });
  assert.equal(overridden.source, "gateway_global");
  assert.equal(overridden.terminalAutoExecution, "sandbox");
  assert.equal(overridden.artifactReviewMode, "auto");
  assert.equal(overridden.permissionMode, "workspace");
});

test("P0-6: sqlite-fallback contextBreakdown accumulates unknown group types into otherTokens when non-zero", async t => {
  const dir = await mkdtemp(join(tmpdir(), "ag-p06-breakdown-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const dbPath = join(dir, "conv.db");
  const cascadeId = "11111111-2222-3333-4444-555555555555";
  const db = new DatabaseSync(dbPath);
  db.exec(`
    CREATE TABLE trajectory_meta (cascade_id TEXT);
    CREATE TABLE steps (idx INTEGER PRIMARY KEY, step_type INTEGER, status INTEGER, metadata BLOB);
    CREATE TABLE gen_metadata (idx INTEGER PRIMARY KEY, data BLOB);
  `);
  db.prepare("INSERT INTO trajectory_meta VALUES (?)").run(cascadeId);

  const meta = Buffer.concat([
    fieldBytes(1, fieldVarint(1, 1796700000)),
    fieldBytes(7, fieldVarint(1, 1796700002)),
    fieldBytes(20, Buffer.concat([fieldVarint(2, 0), fieldVarint(3, 0)])),
  ]);
  db.prepare("INSERT INTO steps VALUES (0, 15, 3, ?)").run(meta);

  const group = (name, typeNum, tokens) => fieldBytes(1, Buffer.concat([
    fieldBytes(1, name),
    fieldVarint(2, typeNum),
    fieldVarint(4, tokens),
  ]));
  const breakdown = Buffer.concat([
    group("System Prompt", 1, 1200),
    group("Future Cache Group", 11, 350),
    group("Future Memory Group", 42, 150),
    group("Empty Unknown Group", 99, 0),
  ]);
  const reported = fieldBytes(10, Buffer.concat([fieldBytes(3, breakdown), fieldVarint(4, 200000)]));
  const usage = Buffer.concat([fieldVarint(2, 1700), fieldVarint(3, 200), fieldVarint(5, 0)]);
  const chat = Buffer.concat([fieldBytes(3, "gemini-4-neon"), fieldBytes(4, usage), fieldBytes(9, reported)]);
  const gen = Buffer.concat([fieldBytes(1, chat), fieldVarint(2, 0)]);
  db.prepare("INSERT INTO gen_metadata VALUES (0, ?)").run(gen);
  db.close();

  const snapshot = await readAgySqlite(dbPath, cascadeId);
  assert.equal(snapshot.steps.length, 1);
  assert.deepEqual(snapshot.steps[0].contextBreakdown, {
    systemPromptTokens: 1200,
    otherTokens: 500,
  });
});

test("ISS-405: an image-heavy final generation keeps usage, buckets and turn totals without promoting oversized steps", async t => {
  const dir = await mkdtemp(join(tmpdir(), "ag-large-generation-"));
  t.after(() => rm(dir, { recursive:true, force:true }));
  const file = join(dir, "conv.db");
  const id = "11111111-2222-3333-4444-555555555555";
  const db = new DatabaseSync(file);
  const cache = {};
  const step = (index, generation) => fieldBytes(20, Buffer.concat([fieldVarint(2,index),fieldVarint(3,generation)]));
  const group = (type, tokens) => fieldBytes(1, Buffer.concat([fieldVarint(2,type),fieldVarint(4,tokens)]));
  const breakdown = Buffer.concat([group(1,4000),group(4,1078),group(7,300000)]);
  const gen = (index, size) => Buffer.concat([fieldBytes(1, Buffer.concat([
    fieldBytes(2, Buffer.alloc(size, 0x61)),
    fieldBytes(4, Buffer.concat([fieldVarint(2,55078),fieldVarint(5,250000),fieldVarint(3,48)])),
    fieldBytes(9, fieldBytes(10, Buffer.concat([fieldBytes(3,breakdown),fieldVarint(4,512000)]))),
  ])),fieldVarint(2,index)]);
  try {
    db.exec("CREATE TABLE trajectory_meta(cascade_id TEXT); CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type,status,metadata BLOB); CREATE TABLE gen_metadata(idx INTEGER PRIMARY KEY,data BLOB)");
    db.prepare("INSERT INTO trajectory_meta VALUES(?)").run(id);
    const add = db.prepare("INSERT INTO steps VALUES(?,15,3,?)");
    const save = db.prepare("INSERT INTO gen_metadata VALUES(?,?)");
    add.run(0, Buffer.concat([step(0,91),fieldBytes(6,Buffer.alloc(4*1024*1024))]));
    save.run(91,gen(0,0));
    add.run(1,step(1,92));
    save.run(92,gen(1,0));
    assert.deepEqual((await readAgySqlite(file,id,cache)).steps.map(x=>x.stepIndex),[1]);
    add.run(2,step(2,93));
    save.run(93,gen(2,5*1024*1024));
  } finally { db.close(); }

  const full = await readAgySqlite(file,id);
  assert.deepEqual(full.activeSteps.map(x=>x.stepIndex),[1,2]);
  assert.equal(full.steps[0].contextBreakdown,undefined);
  const latest = full.activeSteps.at(-1);
  assert.equal(latest.contextBreakdown.systemPromptTokens,4000);
  assert.equal(latest.contextBreakdown.mcpToolsTokens,1078);
  assert.equal(latest.contextBreakdown.messagesTokens,300000);
  for (const snap of [full,await readAgySqlite(file,id,cache),await readAgySqlite(file,id,{})]) {
    const last = snap.activeSteps.at(-1);
    assert.deepEqual([last.stepIndex,last.inputTokens,last.cacheReadTokens,last.outputTokens,last.reportedContextLimitTokens],
      [2,55078,250000,48,512000]);
  }
  assert.equal(cache.gen_metadata.rows.get(93).decoded.breakdown,undefined);
  const turns = await readAgyTurnSqlite(file,id);
  assert.equal(turns.steps.at(-1).report.promptTokens,305078);
  assert.equal(turns.steps.at(-1).report.outputTokens,48);
});

test("P1-12: firstDeliveries clears on startIdle/steer and expires stale entries after TTL", async t => {
  let nowMs = 1_700_000_000_000;
  t.mock.method(Date, "now", () => nowMs);

  let catalogCalls = 0;
  const liveConn = { httpPort: 7001, csrfToken: "live", lsVersion: "3.0.0", registeredAt: 10 };
  const cachedConn = { httpPort: 7000, csrfToken: "cached", lsVersion: "3.0.0", registeredAt: 5 };
  const summaries = {
    "s-idle": { status: "CASCADE_RUN_STATUS_IDLE", stepCount: 1, lastModifiedTime: "2026-12-08T01:00:00.000Z" },
    "s-steer": { status: "CASCADE_RUN_STATUS_RUNNING", stepCount: 2, lastModifiedTime: "2026-12-08T02:00:00.000Z" },
    "s-ttl": { status: "CASCADE_RUN_STATUS_IDLE", stepCount: 1, lastModifiedTime: "2026-12-08T03:00:00.000Z" },
  };
  const connection = {
    endpoint: async () => liveConn,
    endpoints: async () => [liveConn],
    executableReady: async () => false,
    has: () => true,
    hasRegistered: () => true,
    invalidateSummary: () => {},
    nativeRequest: async (_conn, method) => {
      if (method === "GetCascadeModelConfigData") {
        catalogCalls++;
        return {
          clientModelConfigs: [{ modelId: "m1", modelOrAlias: { model: "LIVE_MODEL" } }],
          defaultOverrideModelConfig: { modelOrAlias: { model: "LIVE_DEFAULT" } },
        };
      }
      return {};
    },
    owner: () => ({ connection: liveConn, summaries }),
    readSummaries: async () => [{ connection: liveConn, summaries, workspaces: [] }],
    registerSession: async () => {},
    summarySnapshot: async () => [{ connection: liveConn, summaries }],
    trajectories: async () => summaries,
  };
  const execution = {
    currentExecution: async () => ({ activeTurnId: "turn-active" }),
    invalidateStepProbe: () => {},
    invalidateTurn: () => {},
    observedState: (_id, s) => s?.status === "CASCADE_RUN_STATUS_IDLE"
      ? { status: "idle", idleConfirmed: true }
      : { status: "running", idleConfirmed: false },
    probeTrajectoryState: async () => undefined,
  };

  const models = createNativeModelsAndCommands({}, connection, execution, undefined, () => undefined);
  const delivery = createNativeDelivery({}, connection, execution, models);

  const cachedSelection = { connection: cachedConn, plannerConfig: { planModel: "CACHED" } };
  models.rememberFirstDelivery("s-idle", { profile: nativeDefaultProfile, lastModifiedTime: "2026-01-01T00:00:00.000Z", selection: cachedSelection });
  models.rememberFirstDelivery("s-steer", { profile: nativeDefaultProfile, lastModifiedTime: "2026-01-01T00:00:00.000Z", selection: cachedSelection });
  models.rememberFirstDelivery("s-ttl", { profile: nativeDefaultProfile, lastModifiedTime: "2026-01-01T00:00:00.000Z", selection: cachedSelection });

  // Before clear/expiry, sessionInfo & prepareProfileDelivery use cached entry.
  assert.equal((await models.sessionInfo("s-idle")).lastModifiedTime, "2026-01-01T00:00:00.000Z");
  assert.equal((await models.prepareProfileDelivery("s-idle", nativeDefaultProfile)).connection, cachedConn);
  assert.equal(catalogCalls, 0);

  // startIdle clears firstDeliveries for s-idle.
  await delivery.startIdle("s-idle", "hello", "P-IDLE1", cachedSelection);
  assert.equal((await models.sessionInfo("s-idle")).lastModifiedTime, "2026-12-08T01:00:00.000Z");
  assert.equal((await models.prepareProfileDelivery("s-idle", nativeDefaultProfile)).connection, liveConn);
  assert.equal(catalogCalls, 1);

  // steer clears firstDeliveries for s-steer.
  await delivery.steer("s-steer", "turn-active", "nudge", "P-STEER1", cachedSelection);
  assert.equal((await models.sessionInfo("s-steer")).lastModifiedTime, "2026-12-08T02:00:00.000Z");
  assert.equal((await models.prepareProfileDelivery("s-steer", nativeDefaultProfile)).connection, liveConn);
  assert.equal(catalogCalls, 2);

  // s-ttl is still cached before 60s, then expires automatically at 60s.
  nowMs += 59_999;
  assert.equal((await models.sessionInfo("s-ttl")).lastModifiedTime, "2026-01-01T00:00:00.000Z");
  nowMs += 1;
  assert.equal((await models.sessionInfo("s-ttl")).lastModifiedTime, "2026-12-08T03:00:00.000Z");
  assert.equal((await models.prepareProfileDelivery("s-ttl", nativeDefaultProfile)).connection, liveConn);
  assert.equal(catalogCalls, 3);
});

test("P1-12: completedControl recognizes any SLASH_COMMAND_TYPE_SYSTEM command while ignoring non-system commands", async () => {
  const id = "qa-cascade", turn = "qa-sys-turn";
  const summary = { status: "CASCADE_RUN_STATUS_IDLE", stepCount: 1 };
  const exec = createNativeExecution(
    { trajectories: async () => ({ [id]: summary }) },
    () => ({ status: "CASCADE_RUN_STATUS_IDLE", not_fully_idle: 0, step_count: 1 }),
  );

  const systemStep = name => ({
    type: "USER_INPUT",
    status: "DONE",
    metadata: { executionId: turn, createdAt: new Date().toISOString() },
    userInput: { items: [{ slashCommand: { info: { type: "SLASH_COMMAND_TYPE_SYSTEM", name } } }] },
  });
  const workflowStep = {
    type: "USER_INPUT",
    status: "DONE",
    metadata: { executionId: turn, createdAt: new Date().toISOString() },
    userInput: { items: [{ slashCommand: { info: { type: "SLASH_COMMAND_TYPE_WORKFLOW", name: "deploy" } } }] },
  };

  for (const name of ["compact", "clear", "reset", "status"]) {
    const res = await exec.confirmTerminal({}, id, summary, [systemStep(name)], turn, 0);
    assert.equal(res?.outcome, "completed", `expected system command ${name} to complete`);
  }
  assert.equal(await exec.confirmTerminal({}, id, summary, [workflowStep], turn, 0), undefined);
});
