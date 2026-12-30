import { strict as assert } from "node:assert";
import { once } from "node:events";
import { appendFile, mkdir, mkdtemp, readFile, stat, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { codexSessionCommands } from "../gateway/adapters/codex/session-commands.mjs";
import { createSession } from "../gateway/application/session-creation.mjs";
import { FirstMessage } from "../gateway/contracts/session-commands.mjs";
import { sessionCommandsHttp } from "../gateway/http/session-commands.mjs";
import { sessionMutations } from "../gateway/storage/session-mutations.mjs";
import { HttpError, sha } from "../gateway/shared/common.mjs";
import { tmpdir } from "node:os";

const evidenceRoot = resolve(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir());
const key = "lifecycle-fixture-key-123456";

async function setup(t, { modelOverrides, nativeIde = false, createIdeVersion, ideVersion = "fixture", beforeNativeStart, beforeNativeInput, agyProgram } = {}) {
  await mkdir(evidenceRoot, { recursive: true });
  const root = await mkdtemp(join(evidenceRoot, "lifecycle-"));
  const workDir = join(root, "proj-alpha");
  await mkdir(workDir, { recursive: true });

  const codexHome = join(root, "codex");
  await mkdir(join(codexHome, "sessions"), { recursive: true });
  const codexLog = join(codexHome, "sessions", "existing.jsonl");
  await writeFile(codexLog, JSON.stringify({
    type: "response_item", timestamp: "2026-11-23T01:00:00.000Z",
    payload: { type: "message", role: "user", id: "u1", status: "completed", content: [{ type: "input_text", text: "hi" }] },
  }) + "\n");
  const index = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  index.exec("CREATE TABLE threads(id TEXT,title TEXT,rollout_path TEXT,updated_at INTEGER,updated_at_ms INTEGER,preview TEXT,archived INTEGER,cwd TEXT)");
  index.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?,?)")
    .run("codex-existing", "Existing Codex", codexLog, 1795305600, 1795305600000, "hi", 0, workDir);
  index.close();

  const brain = join(root, "brain");
  const existingAgId = "ag-existing-123456";
  const agLogs = join(brain, existingAgId, ".system_generated", "logs");
  await mkdir(agLogs, { recursive: true });
  const agTranscript = join(agLogs, "transcript.jsonl");
  await writeFile(agTranscript, JSON.stringify({
    source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE",
    created_at: "2026-11-23T01:01:00.000Z", step_index: 1, content: "existing ag",
  }) + "\n");

  const nativeSends = [];
  const nativeStarts = [];
  const nativeRuns = new Map();
  let failModelsStatus = 0;
  let failStartStatus = 0;
  const stub = createServer(async (req, res) => {
    if (req.url.endsWith("/GetCascadeModelConfigData") && failModelsStatus) {
      res.writeHead(failModelsStatus, { "content-type": "application/json" });
      res.end(JSON.stringify({ error: "transient_model_config_error" }));
      return;
    }
    if (req.url.endsWith("/StartCascade") && failStartStatus) {
      res.writeHead(failStartStatus, { "content-type": "application/json" });
      res.end(JSON.stringify({ error: "start_cascade_ambiguous_error" }));
      return;
    }
    res.writeHead(200, { "content-type": "application/json" });
    if (req.url.endsWith("/GetCascadeModelConfigData")) {
      res.end(JSON.stringify({
        defaultOverrideModelConfig: { modelOrAlias: { model: "MODEL_FIXTURE" } },
        clientModelConfigs: [{ modelId: "fixture-pro", label: "Fixture Pro", modelOrAlias: { model: "MODEL_FIXTURE" } }],
      }));
    } else if (req.url.endsWith("/StartCascade")) {
      const parts = [];
      for await (const chunk of req) parts.push(chunk);
      const input = JSON.parse(Buffer.concat(parts));
      nativeStarts.push(input);
      await beforeNativeStart?.();
      await mkdir(join(brain, input.cascadeId, ".system_generated", "logs"), { recursive: true });
      nativeRuns.set(input.cascadeId, null);
      res.end(JSON.stringify({ cascadeId: input.cascadeId }));
    } else if (req.url.endsWith("/SendUserCascadeMessage")) {
      const parts = [];
      for await (const chunk of req) parts.push(chunk);
      const input = JSON.parse(Buffer.concat(parts));
      nativeSends.push(input);
      if (beforeNativeInput?.(input, nativeRuns) === false) { res.end("{}"); return; }
      const transcript = join(brain, input.cascadeId, ".system_generated", "logs", "transcript.jsonl");
      await appendFile(transcript, JSON.stringify({
        source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE", created_at: new Date().toISOString(),
        step_index: 2, content: input.items[0].text,
      }) + "\n");
      res.end("{}");
    } else if (req.url.endsWith("/GetAllCascadeTrajectories")) {
      res.end(JSON.stringify({ trajectorySummaries: Object.fromEntries([...nativeRuns].map(([id, turn]) =>
        [id, { status: turn ? "CASCADE_RUN_STATUS_RUNNING" : "CASCADE_RUN_STATUS_IDLE", stepCount: 18 }])) }));
    } else if (req.url.endsWith("/GetCascadeTrajectorySteps")) {
      const parts = [];
      for await (const chunk of req) parts.push(chunk);
      const { cascadeId } = JSON.parse(Buffer.concat(parts));
      res.end(JSON.stringify({ steps: Array.from({ length: 8 }, () =>
        ({ type: "CORTEX_STEP_TYPE_GENERIC", metadata: { executionId: nativeRuns.get(cascadeId) } })) }));
    }
    else if (req.url === "/api/chat/target") res.end(JSON.stringify({ conversationId: "shared-private" }));
    else if (req.url.startsWith("/api/scheduling")) res.end(JSON.stringify({ items: [] }));
    else res.end(JSON.stringify({ ok: true }));
  });
  stub.listen(0, "127.0.0.1");
  await once(stub, "listening");
  const stubUrl = "http://127.0.0.1:" + stub.address().port;

  const connectionFile = join(root, "hub_12345.json");
  if (nativeIde || createIdeVersion) {
    await writeFile(connectionFile, JSON.stringify({ httpPort: stub.address().port, csrfToken: "ide-test", lsVersion: ideVersion }));
  }
  const configFile = join(root, "gateway.json");
  await writeFile(configFile, JSON.stringify({
    appKey: key,
    antigravityAgentApi: {
      executable: process.execPath,
      sessions: [existingAgId],
    },
  }, null, 2) + "\n");

  const codexQueue = join(root, "codex-queue.jsonl");
  const agyLog = join(root, "agy-calls.jsonl");
  const cliFixture = agyProgram ? join(root, "agy.mjs") : join(import.meta.dirname, "fake-agy.mjs");
  if (agyProgram) await writeFile(cliFixture, agyProgram);
  const baseConfig = {
    configFile,
    appKey: key,
    runtimeToken: "lifecycle-runtime-only-fixture",
    stateDir: join(root, "state"),
    codexHome,
    codexManagedInstance: true,
    modelOverrides,
    codexExe: process.execPath,
    codexCliArgs: [join(import.meta.dirname, "fake-codex.mjs"), codexQueue],
    antigravityBrain: brain,
    antigravityUsageSnapshot: null,
    antigravityAgentApi: {
      executable: process.execPath,
      cliArgs: [cliFixture, brain, agyLog],
      sessions: new Set([existingAgId]),
      ...(nativeIde ? { connectionFile } : {}),
      ...(createIdeVersion ? { daemonDirectory: root, createIdeVersion } : {}),
    },
  };

  let gw;
  async function start() {
    const saved = JSON.parse(await readFile(configFile, "utf8"));
    gw = await createGateway({
      ...baseConfig,
      antigravityAgentApi: {
        ...baseConfig.antigravityAgentApi,
        sessions: new Set(saved.antigravityAgentApi.sessions),
        discoverIdeSessions: saved.antigravityAgentApi.discoverIdeSessions,
      },
    });
    gw.server.listen(0, "127.0.0.1");
    await once(gw.server, "listening");
    gw.runtimeServer.listen(0, "127.0.0.1");
    await once(gw.runtimeServer, "listening");
  }
  await start();
  t.after(async () => {
    await gw?.close();
    await new Promise((r) => stub.close(r));
  });

  const api = (route, options = {}) => {
    const runtime = route.startsWith("/api/runtime/v1/");
    const server = runtime ? gw.runtimeServer : gw.server;
    const credential = runtime ? { authorization: "Bearer " + baseConfig.runtimeToken } : { "X-Pocket-App-Key": key };
    return fetch("http://127.0.0.1:" + server.address().port + route, {
      ...options, headers: { ...credential, "content-type": "application/json", ...options.headers },
    });
  };

  return { root, workDir, configFile, codexQueue, agyLog, agTranscript, existingAgId, brain, nativeSends, nativeStarts, nativeRuns, api, start, close: () => gw.close(),
    setFailModelsStatus: (code) => { failModelsStatus = code; },
    setFailStartStatus: (code) => { failStartStatus = code; } };
}

test("Antigravity IDE creation binds one native session and first input across retries", async (t) => {
  const f = await setup(t, { createIdeVersion: "fixture" });
  const input = { agent: "antigravity", cwd: f.workDir, operationId: "create-native-ide-1", initialMessage: "First IDE input", model: "fixture-pro" };
  const create = (payload) => f.api("/api/agents/sessions", { method: "POST", body: JSON.stringify(payload) });
  const results = await Promise.all([create(input), create(input)]);
  assert.deepEqual(results.map(({ status }) => status), [201, 201]);
  const [created, retry] = await Promise.all(results.map((response) => response.json()));
  const { session } = created;
  assert.equal(session.nativeId, retry.session.nativeId);
  assert.equal([created, retry].filter(result => result.replayed === true).length, 1);
  assert.equal(f.nativeStarts.length, 1);
  assert.equal(f.nativeSends.length, 1);
  assert.equal(f.nativeSends[0].cascadeId, session.nativeId);
  assert.match(created.initialOperationId, /^create-[a-f0-9]{64}$/);
  assert.equal(retry.initialOperationId, created.initialOperationId);
  assert.equal(created.operation.operationId, created.initialOperationId);
  assert.equal(f.nativeSends[0].items[0].text, "[来自手机 AgentPocket · " + created.operation.reference + "]\n" + input.initialMessage);
  assert.equal(f.nativeSends[0].cascadeConfig.plannerConfig.planModel, "MODEL_FIXTURE");
  assert.equal((await create({ ...input, initialMessage: "Conflicting input" })).status, 409);
});

test("Antigravity uses the only living IDE when its configured version has disappeared", async (t) => {
  const f = await setup(t, { createIdeVersion: "configured", ideVersion: "other" });
  const response = await f.api("/api/agents/sessions", {
    method: "POST",
    body: JSON.stringify({ agent: "antigravity", cwd: f.workDir, initialMessage: "First IDE input" }),
  });
  assert.equal(response.status, 201);
  assert.equal((await response.json()).session.nativeId, f.nativeStarts[0].cascadeId);
  assert.equal(f.nativeStarts.length, 1);
  assert.equal(f.nativeSends.length, 1);
});

test("Antigravity rejects ambiguous IDE versions and unsupported creation policies before submitting", async (t) => {
  const f = await setup(t, { createIdeVersion: "configured", ideVersion: "other" });
  const other = createServer((_req, res) => res.end(JSON.stringify({ trajectorySummaries: {} })));
  other.listen(0, "127.0.0.1");
  await once(other, "listening");
  t.after(() => new Promise(resolve => other.close(resolve)));
  await writeFile(join(f.root, "hub_12346.json"), JSON.stringify({
    httpPort: other.address().port, csrfToken: "ide-test", lsVersion: "another",
  }));
  const create = input => f.api("/api/agents/sessions", {
    method: "POST",
    body: JSON.stringify({ agent: "antigravity", cwd: f.workDir, initialMessage: "First IDE input", ...input }),
  });
  const rejected = await create();
  assert.equal(rejected.status, 503);
  assert.equal((await rejected.json()).error, "ANTIGRAVITY_CREATE_IDE_UNAVAILABLE");
  const unsupported = await create({ approvalPolicy: "on-request" });
  assert.equal(unsupported.status, 422);
  assert.equal((await unsupported.json()).error, "CREATE_POLICY_UNSUPPORTED");
  assert.equal(f.nativeStarts.length, 0);
  assert.equal(f.nativeSends.length, 0);
});

test("AP-465: pre-side-effect 503 ANTIGRAVITY_CREATE_IDE_UNAVAILABLE releases op claim for same-ID retry", async (t) => {
  const f = await setup(t, { createIdeVersion: "configured", ideVersion: "other" });
  const other = createServer((_req, res) => res.end(JSON.stringify({ trajectorySummaries: {} })));
  other.listen(0, "127.0.0.1");
  await once(other, "listening");
  t.after(() => new Promise(resolve => other.close(resolve)));
  const extraHub = join(f.root, "hub_12346.json");
  await writeFile(extraHub, JSON.stringify({
    httpPort: other.address().port, csrfToken: "ide-test", lsVersion: "another",
  }));

  const operationId = "iss-542-swan-trail-a6i-see-repro";
  const payload = { agent: "antigravity", cwd: f.workDir, operationId, initialMessage: "Retry same op after pre-503" };
  const create = () => f.api("/api/runtime/v1/sessions", { method: "POST", body: JSON.stringify(payload) });

  // First attempt fails BEFORE StartCascade with 503 ANTIGRAVITY_CREATE_IDE_UNAVAILABLE.
  const first = await create();
  assert.equal(first.status, 503);
  assert.equal((await first.json()).error, "ANTIGRAVITY_CREATE_IDE_UNAVAILABLE");
  assert.equal(f.nativeStarts.length, 0);

  // Lookup must NOT falsely claim receiptState=uncertain (no ghost session was created).
  const lookup = await f.api("/api/runtime/v1/operations/" + operationId);
  assert.equal(lookup.status, 404);

  // Remove the conflicting Hub so the living IDE candidate becomes unambiguous, then retry with the EXACT SAME operationId.
  await (await import("node:fs/promises")).unlink(extraHub);
  await new Promise(r => setTimeout(r, 600));
  const retry = await create();
  assert.equal(retry.status, 201);
  const created = await retry.json();
  assert.equal(created.replayed, undefined);
  assert.equal(f.nativeStarts.length, 1);
  assert.equal(f.nativeSends.length, 1);
  assert.equal(created.session.nativeId, f.nativeStarts[0].cascadeId);
});

test("AP-465: pre-StartCascade GetCascadeModelConfigData failure allows same-ID retry, while post-StartCascade stays uncertain", async (t) => {
  const f = await setup(t, { createIdeVersion: "fixture" });
  const opId = "ap465-model-preflight-retry";
  const payload = { agent: "antigravity", cwd: f.workDir, operationId: opId, initialMessage: "Preflight failure test" };
  const create = () => f.api("/api/runtime/v1/sessions", { method: "POST", body: JSON.stringify(payload) });

  f.setFailModelsStatus(503);
  const failed = await create();
  assert.equal(failed.status, 502);
  assert.equal(f.nativeStarts.length, 0);
  assert.equal((await f.api("/api/runtime/v1/operations/" + opId)).status, 404);

  f.setFailModelsStatus(0);
  const ok = await create();
  assert.equal(ok.status, 201);
  assert.equal(f.nativeStarts.length, 1);
  assert.equal(f.nativeSends.length, 1);

  // Contrast: an error during StartCascade MAY have created a native session, so it MUST stay uncertain -> 409 on retry.
  const uncertainOp = "ap465-post-start-uncertain";
  const createUncertain = () => f.api("/api/runtime/v1/sessions", {
    method: "POST",
    body: JSON.stringify({ agent: "antigravity", cwd: f.workDir, operationId: uncertainOp, initialMessage: "Post-start error" }),
  });
  f.setFailStartStatus(503);
  const failedStart = await createUncertain();
  assert.equal(failedStart.status, 502);
  const uncertainLookup = await f.api("/api/runtime/v1/operations/" + uncertainOp);
  assert.equal(uncertainLookup.status, 200);
  assert.deepEqual(await uncertainLookup.json(), { ok: true, operationId: uncertainOp, receiptState: "uncertain" });
  f.setFailStartStatus(0);
  const blockedRetry = await createUncertain();
  assert.equal(blockedRetry.status, 409);
  assert.equal((await blockedRetry.json()).error, "SESSION_CHANGE_UNCERTAIN");
});

test("session creation survives a disconnected client, reordered JSON and restart with one native submission", async (t) => {
  const entered = Promise.withResolvers();
  const release = Promise.withResolvers();
  const f = await setup(t, { createIdeVersion: "fixture", beforeNativeStart: () => {
    entered.resolve();
    return release.promise;
  } });
  const operationId = "create-aborted-http-1";
  const create = (input, signal) => f.api("/api/agents/sessions", {
    method: "POST", body: JSON.stringify(input), signal,
  });
  const controller = new AbortController();
  const disconnected = create({ agent: "antigravity", cwd: f.workDir, initialMessage: "Keep once", operationId }, controller.signal);
  await entered.promise;
  controller.abort();
  await assert.rejects(disconnected, { name: "AbortError" });
  const second = create({ clientOpId: operationId, initialMessage: "Keep once", cwd: f.workDir, agent: "antigravity" });
  release.resolve();
  const secondResponse = await second;
  assert.equal(secondResponse.status, 201);
  const replay = await secondResponse.json();
  assert.equal(replay.replayed, true);
  await f.close();
  await f.start();
  const result = await create({ initialMessage: "Keep once", agent: "antigravity", operationId, cwd: f.workDir });
  assert.equal(result.status, 201);
  assert.deepEqual(await result.json(), replay);
  assert.equal(f.nativeSends.length, 1);
  assert.equal(f.nativeStarts.length, 1);
  assert.equal((await create({ agent: "antigravity", operationId, cwd: f.workDir, initialMessage: "Different" })).status, 409);
});

test("Antigravity CLI without a native session ID remains uncertain across same-ID retries", async (t) => {
  const f = await setup(t, { agyProgram: `
    import { appendFile, mkdir } from "node:fs/promises";
    import { join } from "node:path";
    const [brain, log] = process.argv.slice(2);
    await mkdir(join(brain, "new-unattributed-session"), { recursive: true });
    await appendFile(log, "started,");
  ` });
  const operationId = "create-agy-unattributed";
  const input = { agent: "antigravity", operationId, initialMessage: "Keep this single submission" };
  const create = (path) => f.api(path, { method: "POST", body: JSON.stringify(input) });
  const original = await create("/api/agents/sessions");
  assert.equal(original.status, 502);
  assert.equal((await original.json()).error, "AGY_CREATE_UNCERTAIN");
  const lookup = () => f.api("/api/runtime/v1/operations/" + operationId);
  for (const restart of [false, true]) {
    if (restart) {
      await f.close();
      await f.start();
    }
    const receipt = await lookup();
    assert.equal(receipt.status, 200);
    assert.deepEqual(await receipt.json(), { ok: true, operationId, receiptState: "uncertain" });
    const retry = await create("/api/runtime/v1/sessions");
    assert.equal(retry.status, 409);
    assert.equal((await retry.json()).error, "SESSION_CHANGE_UNCERTAIN");
  }
  assert.equal(await readFile(f.agyLog, "utf8"), "started,");
  const config = JSON.parse(await readFile(f.configFile, "utf8"));
  assert.deepEqual(config.antigravityAgentApi.sessions, [f.existingAgId]);
});

test("Codex background delivery preserves the queue and rollout identities separately", async () => {
  const calls = [];
  const command = codexSessionCommands({
    config: { codexManagedInstance: true },
    desktop: { has: () => false },
    bridge: { has: () => false },
    runCli: () => assert.fail("background delivery spawned queue CLI"),
    ensureRpc: () => ({
      withWriter(work) { return work(this, () => {}); },
      async call(method, params) {
        calls.push({ method, params });
        if (method === "thread/queue/add") return { queuedSubmission: { id: "queued-submission" } };
        if (method === "thread/queue/start") throw new Error("Already running");
        return {};
      },
    }),
  });
  assert.deepEqual(await command.send("thread-1", "hello", "operation-1", "P-7"), {
    admissionId: "queued-submission", queueDisposition: "accepted", startUnconfirmed: true,
  });
  assert.equal(calls[1].params.clientUserMessageId, "operation-1");
  assert.deepEqual(calls.map(({ method }) => method), ["thread/resume", "thread/queue/add", "thread/queue/start"]);
  assert.equal(calls[1].params.input[0].text, "【AgentPocket P-7】\nhello");
  assert.deepEqual(calls[2].params, { threadId: "thread-1", queuedSubmissionId: "queued-submission" });
});


test("mobile and runtime creation validate and forward effective Codex token limits", async t => {
  const f = await setup(t, { modelOverrides: { "codex:gpt-6.2-astra": { contextWindowTokens: 600000, autoCompactTokens: 450000 } } });
  const create = (path, input) => f.api(path, { method: "POST", body: JSON.stringify({ platform: "codex", cwd: f.workDir, ...input }) });
  const mobile = "/api/agents/sessions", runtime = "/api/runtime/v1/sessions";
  for (const [path, model, explicit, operationId] of [
    [mobile, "gpt-6-astra", {}, "builtin-window"],
    [runtime, "gpt-6.2-astra", { contextWindowTokens: 700000 }, "explicit-window"],
    [runtime, "gpt-6.2-sol", {}, "native-window"],
  ]) {
    assert.equal((await create(path, { model, ...explicit, operationId })).status, 201);
  }
  assert.equal((await create(runtime, { model: "gpt-6.2-astra", contextWindowTokens: 4096, operationId: "merged-conflict" })).status, 422);
  assert.equal((await create(mobile, { contextWindowTokens: null })).status, 422);
  const records = (await readFile(f.codexQueue + ".thread-starts.jsonl", "utf8")).trim().split("\n").map(JSON.parse);
  assert.deepEqual(records.map(entry => entry.config), [
    { model_context_window: 500000 }, { model_context_window: 700000, model_auto_compact_token_limit: 450000 }, undefined,
  ]);
});

test("Codex forwards valid native creation policies and rejects invalid values before provisioning", async (t) => {
  const f = await setup(t);
  const policy = { granular: { mcp_elicitations: false, sandbox_approval: true, rules: true, skill_approval: true } };
  const create = input => f.api("/api/agents/sessions", {
    method: "POST",
    body: JSON.stringify({ agent: "codex", cwd: f.workDir, ...input }),
  });
  const sandbox = "workspace-write";
  const first = await create({ approvalPolicy: policy, sandbox, operationId: "create-native-policy" });
  assert.equal(first.status, 201);
  const second = await create({
    approvalPolicy: { granular: { rules: true, skill_approval: true, sandbox_approval: true, mcp_elicitations: false } },
    sandbox, operationId: "create-native-policy",
  });
  assert.equal(second.status, 201);
  assert.equal((await second.json()).replayed, true);
  const noSandbox = await create({ sandbox: "unknown" });
  assert.equal(noSandbox.status, 422);
  assert.equal((await noSandbox.json()).error, "INVALID_SANDBOX");
  const noApproval = await create({ approvalPolicy: "maybe" });
  assert.equal(noApproval.status, 422);
  assert.equal((await noApproval.json()).error, "INVALID_APPROVAL_POLICY");
  const records = (await readFile(f.codexQueue + ".thread-starts.jsonl", "utf8")).trim().split("\n").map(JSON.parse);
  assert.equal(records.length, 1);
  assert.deepEqual(records[0].approvalPolicy, policy);
  assert.equal(records[0].sandbox, sandbox);
  const alias = await f.api("/api/runtime/v1/sessions", { method: "POST", body: JSON.stringify({
    operationId: "create-native-policy", platform: "codex", cwd: f.workDir, approvalPolicy: policy, sandbox,
  }) });
  const replay = await alias.json();
  assert.equal(alias.status, 200, JSON.stringify(replay));
  assert.equal(replay.replayed, true);
  const created = await first.json();
  assert.equal(created.receiptState, "completed");
  assert.equal(created.initialOperationId, undefined);
  const original = created.session;
  assert.equal(replay.session.sessionKey, original.id);
  assert.equal(replay.session.nativeId, original.id.split(":")[1]);
  const receipt = await (await f.api("/api/runtime/v1/operations/create-native-policy")).json();
  assert.equal(receipt.receiptState, "completed");
  assert.equal(receipt.sessionKey, replay.session.sessionKey);
});

test("creation receipt stays resumable until the first operation is durably known", async (t) => {
  await mkdir(evidenceRoot, { recursive: true });
  const directory = await mkdtemp(join(evidenceRoot, "creation-checkpoint-"));
  const filename = join(directory, "mutations.sqlite");
  const operationId = "create-needs-first-input";
  const sessionId = "codex:fixture-session";
  const firstOperationId = "create-" + sha(operationId);
  const input = { platform: "codex", operationId, initialMessage: "Deliver this once" };
  const blocked = Promise.withResolvers();
  const entered = Promise.withResolvers();
  let nativeStarts = 0;
  let blockFirstSend = true;
  const childOperations = [];
  const deps = {
    registry: new Map([["codex", {
      capabilities: { canCreate: true, firstMessage: FirstMessage.AFTER_CREATE },
      session: { async create() { nativeStarts++; return { id: "fixture-session", session: {} }; } },
    }]]),
    projectSession: session => session,
    async sendFirst(key, body) {
      assert.equal(key, sessionId);
      assert.equal(body.clientOpId, firstOperationId);
      assert.equal(body.text, input.initialMessage);
      entered.resolve();
      if (blockFirstSend) {
        blockFirstSend = false;
        await blocked.promise;
        throw new HttpError(503, "QUEUE_BUSY", "发送槽已满");
      }
      childOperations.push(body.clientOpId);
      return { operationId: body.clientOpId, receiptState: "queued" };
    },
  };
  let lifecycle = sessionMutations(filename);
  function http() {
    return sessionCommandsHttp({
      body: async () => input,
      json: (response, status, body) => Object.assign(response, { status, body }),
      delivery: {
        create(payload) { return lifecycle.run("create", payload, provision => createSession(deps, payload, provision)); },
        receipt() {},
      },
      lifecycle,
      sends: { get() {} },
    });
  }
  function receipt(runtime = true) {
    const response = {};
    assert.equal(http().lookup({ method: "GET" }, response, "/api/operations/" + operationId, runtime, runtime), true);
    assert.equal(response.status, 200);
    return response.body;
  }
  const interrupted = {};
  const resuming = http().create({}, interrupted, true, true);
  try {
    await entered.promise;
    const pending = receipt();
    assert.equal(pending.receiptState, "accepted");
    assert.equal(pending.canResume, false);
    assert.equal(pending.sessionKey, sessionId);
    assert.equal(pending.initialOperationId, firstOperationId);
  } finally {
    blocked.resolve();
    await resuming;
    await lifecycle.close();
  }
  assert.equal(interrupted.status, 202);
  assert.equal(interrupted.body.receiptState, "uncertain");
  assert.equal(interrupted.body.canResume, true);
  assert.equal(interrupted.body.sessionId, sessionId);
  assert.equal(interrupted.body.initialOperationId, firstOperationId);
  assert.deepEqual(childOperations, []);

  lifecycle = sessionMutations(filename);
  try {
    const checkpoint = receipt(false);
    assert.equal(checkpoint.receiptState, "uncertain");
    assert.equal(checkpoint.canResume, true);
    assert.equal(checkpoint.sessionId, sessionId);
    assert.equal(checkpoint.initialOperationId, firstOperationId);
    const resumed = {};
    await http().create({}, resumed, true, true);
    assert.equal(resumed.status, 200);
    assert.equal(resumed.body.replayed, true);
    assert.equal(resumed.body.receiptState, "completed");
    assert.equal(resumed.body.operation.operationId, firstOperationId);
    const completed = receipt();
    assert.equal(completed.receiptState, "completed");
    assert.equal(completed.canResume, undefined);
    assert.equal(completed.result.initialOperationId, firstOperationId);
    assert.equal(completed.sessionKey, sessionId);
    assert.equal(nativeStarts, 1);
    assert.deepEqual(childOperations, [firstOperationId]);
  } finally {
    await lifecycle.close();
  }
});

test("session-mutation receipts and replay preserve a legacy rollback database", async () => {
  await mkdir(evidenceRoot, { recursive: true });
  const root = await mkdtemp(join(evidenceRoot, "session-mutation-rollback-"));
  const filename = join(root, "mutations.sqlite");
  const original = new DatabaseSync(filename);
  original.exec("CREATE TABLE session_mutations (id TEXT PRIMARY KEY, fingerprint TEXT NOT NULL, started INTEGER NOT NULL, result TEXT)");
  const oldInsert = original.prepare("INSERT OR IGNORE INTO session_mutations VALUES(?,?,?,?)");
  const payload = { agent: "codex", title: "older" };
  const value = { session: { id: "codex:legacy-123" } };
  oldInsert.run("legacy-operation-1", sha(JSON.stringify(["create", payload])), Date.now(), JSON.stringify({ value }));
  oldInsert.run("legacy-uncertain-1", sha(JSON.stringify(["create", payload])), Date.now(), null);
  original.close();

  const store = sessionMutations(filename);
  assert.deepEqual(store.receipt("legacy-uncertain-1"), { operationId: "legacy-uncertain-1", receiptState: "uncertain" });
  assert.deepEqual(store.receipt("legacy-operation-1"), { operationId: "legacy-operation-1", receiptState: "completed", result: value });
  assert.deepEqual(store.run("create", { ...payload, operationId: "legacy-operation-1" }, () => assert.fail("duplicate")), { ...value, replayed: true });
  assert.throws(() => store.run("create", { ...payload, operationId: "legacy-uncertain-1" }, () => assert.fail("uncertain duplicate")),
    { code: "SESSION_CHANGE_UNCERTAIN" });
  await store.run("create", { ...payload, operationId: "modern-operation-1" }, () => value);
  await store.close();

  const rollback = new DatabaseSync(filename);
  const oldClaim = rollback.prepare("INSERT OR IGNORE INTO session_mutations VALUES(?,?,?,NULL)");
  assert.equal(oldClaim.run("rollback-started-1", sha(JSON.stringify(["create", payload])), Date.now()).changes, 1);
  assert.equal(rollback.prepare("SELECT fingerprint FROM session_mutations WHERE id=?").get("modern-operation-1").fingerprint,
    sha(JSON.stringify(["create", payload])));
  rollback.close();
});

test("Codex session creation (empty and with initial message), archive, unarchive, and validation", async (t) => {
  const f = await setup(t);

  // Reject unsupported agent & invalid workspace
  assert.equal((await f.api("/api/agents/sessions", {
    method: "POST", body: JSON.stringify({ agent: "unknown" }),
  })).status, 400);
  assert.equal((await f.api("/api/agents/sessions", {
    method: "POST", body: JSON.stringify({ agent: "codex", cwd: join(f.root, "missing-dir") }),
  })).status, 422);

  // Create empty Codex session
  const emptyRes = await f.api("/api/agents/sessions", {
    method: "POST",
    body: JSON.stringify({ agent: "codex", cwd: f.workDir, title: "空白测试会话" }),
  });
  assert.equal(emptyRes.status, 201);
  const emptyBody = await emptyRes.json();
  assert.equal(emptyBody.ok, true);
  assert.equal(emptyBody.session.agent, "codex");
  assert.equal(emptyBody.session.displayTitle, "空白测试会话");
  assert(emptyBody.session.capabilities.includes("archive"));

  // Create Codex session with initial message
  const msgRes = await f.api("/api/agents/sessions", {
    method: "POST",
    body: JSON.stringify({ agent: "codex", cwd: f.workDir, title: "首条消息会话", initialMessage: "请检查状态" }),
  });
  assert.equal(msgRes.status, 201);
  const msgBody = await msgRes.json();
  assert.equal(msgBody.operation.ticket, "fixture-queued");
  const queueLines = (await readFile(f.codexQueue, "utf8")).trim().split("\n").map(JSON.parse);
  assert.equal(queueLines.length, 1);
  assert.match(queueLines[0].text, /请检查状态/);

  // Archive removes from list; unarchive brings it back
  const sid = emptyBody.session.id;
  const archRes = await f.api("/api/agents/sessions/" + encodeURIComponent(sid) + "/archive", { method: "POST", body: "{}" });
  assert.equal(archRes.status, 200);
  const afterArchive = await (await f.api("/api/agents/sessions?agent=codex")).json();
  assert(!afterArchive.sessions.some((s) => s.id === sid));

  const unarchRes = await f.api("/api/agents/sessions/" + encodeURIComponent(sid) + "/unarchive", { method: "POST", body: "{}" });
  assert.equal(unarchRes.status, 200);
  const afterUnarchive = await (await f.api("/api/agents/sessions?agent=codex")).json();
  assert(afterUnarchive.sessions.some((s) => s.id === sid));

  // Workspaces endpoint returns valid existing directories including workDir
  const wsBody = await (await f.api("/api/agents/workspaces")).json();
  assert.equal(wsBody.ok, true);
  assert(wsBody.workspaces.some((w) => w.toLowerCase() === f.workDir.replaceAll("\\", "/").toLowerCase()));
});

test("Antigravity creation auto-registers gateway.json, enables immediate sends, and hidden archive persists across restart", async (t) => {
  const f = await setup(t);

  // Requires initial message
  assert.equal((await f.api("/api/agents/sessions", {
    method: "POST", body: JSON.stringify({ agent: "antigravity", cwd: f.workDir }),
  })).status, 422);

  const operationId = "create-agy-cli-inline";
  const input = { agent: "antigravity", cwd: f.workDir, title: "新建 AGY 窗", initialMessage: "你好 AGY", operationId };
  const create = () => f.api("/api/agents/sessions", { method: "POST", body: JSON.stringify(input) });
  const createRes = await create();
  assert.equal(createRes.status, 201);
  const created = await createRes.json();
  assert.equal(created.receiptState, "completed");
  assert.equal(created.initialOperationId, operationId);
  assert.equal(created.operation, undefined);
  const replay = await (await create()).json();
  assert.equal(replay.replayed, true);
  assert.equal(replay.session.id, created.session.id);
  assert.equal(created.session.agent, "antigravity");
  assert.equal(created.session.writable, true);
  assert(created.session.capabilities.includes("send"));
  assert(created.session.capabilities.includes("archive"));

  // Persisted in gateway.json without losing prior sessions
  const savedCfg = JSON.parse(await readFile(f.configFile, "utf8"));
  assert(savedCfg.antigravityAgentApi.sessions.includes(f.existingAgId));
  assert(savedCfg.antigravityAgentApi.sessions.includes(created.session.nativeId));

  // Immediate follow-up send via CLI fallback works
  const sendRes = await f.api("/api/agents/sessions/" + encodeURIComponent(created.session.id) + "/messages", {
    method: "POST",
    body: JSON.stringify({ text: "第二句跟进", clientOpId: "op-agy-follow-1" }),
  });
  assert.equal(sendRes.status, 202);

  // Hidden archive removes from sessions & timeline, survives restart, preserves transcript
  const archRes = await f.api("/api/agents/sessions/" + encodeURIComponent("antigravity:" + f.existingAgId) + "/archive", {
    method: "POST", body: "{}",
  });
  assert.equal(archRes.status, 200);
  const listBeforeRestart = await (await f.api("/api/agents/sessions?agent=antigravity")).json();
  assert(!listBeforeRestart.sessions.some((s) => s.nativeId === f.existingAgId));
  assert((await stat(f.agTranscript)).isFile());

  // Restart gateway and verify hidden archive & newly registered session both persist
  await f.close();
  await f.start();
  const listAfterRestart = await (await f.api("/api/agents/sessions?agent=antigravity")).json();
  assert(!listAfterRestart.sessions.some((s) => s.nativeId === f.existingAgId));
  const reopened = listAfterRestart.sessions.find((s) => s.nativeId === created.session.nativeId);
  assert(reopened && reopened.writable === true);

  // Unarchive restores visibility
  const restoreRes = await f.api("/api/agents/sessions/" + encodeURIComponent("antigravity:" + f.existingAgId) + "/unarchive", {
    method: "POST", body: "{}",
  });
  assert.equal(restoreRes.status, 200);
  const listRestored = await (await f.api("/api/agents/sessions?agent=antigravity")).json();
  assert(listRestored.sessions.some((s) => s.nativeId === f.existingAgId));
});

test("new IDE sessions accept authenticated phone sends by default", async (t) => {
  const f = await setup(t, { nativeIde: true });
  const id = "new-desktop-ide-123456";
  const dir = join(f.brain, id, ".system_generated", "logs");
  await mkdir(dir, { recursive: true });
  await writeFile(join(dir, "transcript.jsonl"), JSON.stringify({
    source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE", step_index: 1,
    created_at: "2026-11-23T01:03:00.000Z", content: "Existing reply in the new IDE window",
  }) + "\n");
  const sessionId = "antigravity:" + id;
  const route = "/api/agents/sessions/" + encodeURIComponent(sessionId) + "/messages";
  const listed = await (await f.api("/api/agents/sessions?agent=antigravity")).json();
  assert.equal(listed.sessions.find((s) => s.id === sessionId).writable, true);
  const page = await (await f.api(route)).json();
  assert.ok(page.session.capabilities.includes("send"));
  const input = { text: "Follow up in this IDE window", mode: "queue", clientOpId: "new-ide-operation-01" };
  const sent = await f.api(route, { method: "POST", body: JSON.stringify(input) });
  assert.equal(sent.status, 202);
  const receipt = await sent.json();
  const retry = await f.api(route, { method: "POST", body: JSON.stringify(input) });
  assert.equal((await retry.json()).reference, receipt.reference);
  assert.equal(f.nativeSends.length, 1);
  assert.equal(f.nativeSends[0].cascadeId, id);
  assert.equal(f.nativeSends[0].deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
  const live = await (await f.api(route)).json();
  assert.ok(live.messages.some((m) => m.role === "user" && m.text.includes(input.text)));
  const unknown = await f.api("/api/agents/sessions/antigravity%3Aunknown-ide-123456/messages",
    { method: "POST", body: JSON.stringify({ ...input, clientOpId: "unknown-ide-operation-01" }) });
  assert.equal(unknown.status, 404);
  assert.equal(f.nativeSends.length, 1);
  const config = JSON.parse(await readFile(f.configFile, "utf8"));
  assert.deepEqual(config.antigravityAgentApi.sessions, [f.existingAgId]);
  await f.close();
  await f.start();
  const reopened = await (await f.api(route)).json();
  assert.equal(reopened.session.writable, true);

  config.antigravityAgentApi.discoverIdeSessions = false;
  await writeFile(f.configFile, JSON.stringify(config));
  await f.close();
  await f.start();
  const optOut = await (await f.api(route)).json();
  assert.equal(optOut.session.writable, false);
  const rejected = await f.api(route, { method: "POST", body: JSON.stringify({
    text: input.text, clientOpId: "read-only-ide-operation-01",
  }) });
  assert.equal(rejected.status, 409);
  assert.equal(f.nativeSends.length, 1);
});

for (const finishTurn of [false, true]) {
  test("Antigravity promotes once " + (finishTurn ? "after the turn ends" : "into the active turn"), async t => {
    const f = await setup(t, { nativeIde: true });
    const turn = "iss091-foreground";
    f.nativeRuns.set(f.existingAgId, turn);
    const key = "/api/agents/sessions/" + encodeURIComponent("antigravity:" + f.existingAgId);
    const post = input => f.api(key + "/messages", { method: "POST", body: JSON.stringify(input) });
    const original = { operationId: "iss091-queued", mode: "queue", text: "  原文\n" + "长".repeat(601) };
    const upload = await f.api("/api/attachments", { method: "POST", body: "notes", headers: {
      "content-type": "text/plain", "x-attachment-name": "notes.txt", "x-attachment-session": "antigravity:" + f.existingAgId,
    } });
    assert.equal(upload.status, 201);
    const { attachment } = await upload.json();
    original.attachments = [attachment.id];
    const queued = await (await post(original)).json();
    assert.equal(queued.waitReason, "WAITING_FOR_ACTIVE_TURN");
    assert.equal(f.nativeSends.length, 0);
    const status = await (await f.api(key + "/status")).json();
    assert.ok(status.capabilities.includes("cancelQueued"));
    assert.equal(status.pendingOperations[0].canCancel, true);
    assert.equal(status.pendingOperations[0].canPromote, true);
    if (finishTurn) f.nativeRuns.set(f.existingAgId, null);
    const action = { operationId: "iss091-action", queueAction: { operationId: original.operationId, action: "promote" } };
    const responses = await Promise.all([post(action), post({ ...action, operationId: "racing-promote" })]);
    assert.deepEqual(responses.map(res => res.status).sort(), [200, 409]);
    const winner = responses.findIndex(res => res.status === 200);
    const result = await responses[winner].json();
    assert.equal((await responses[1-winner].json()).code, "QUEUE_ACTION_CONFLICT");
    assert.equal(result.operation.queueDisposition, "cancelled");
    assert.equal(result.recalledInput.text, original.text);
    assert.deepEqual(result.recalledInput.attachmentIds, [attachment.id]);
    assert.deepEqual(result.recalledInput.attachments.map(item => item.id), [attachment.id]);
    assert.equal(result.promoted.requestedMode, "steer");
    if (!finishTurn) assert.equal(result.promoted.turnId, turn);
    const retry = await post(winner === 0 ? action : { ...action, operationId: "racing-promote" });
    assert.deepEqual((await retry.json()).promoted, result.promoted);
    assert.equal(f.nativeSends.length, 1);
    assert.ok(f.nativeSends[0].items[0].text.includes(original.text));
    assert.ok(f.nativeSends[0].items[0].text.includes("notes.txt"));
    assert.equal(f.nativeSends[0].deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
  });
}

test("Antigravity immediate starts from confirmed idle and keeps the same native receipt", async (t) => {
  const f = await setup(t, { nativeIde: true });
  f.nativeRuns.set(f.existingAgId, null);
  const session = "/api/agents/sessions/" + encodeURIComponent("antigravity:" + f.existingAgId);
  const page = await (await f.api(session + "/messages")).json();
  const offer = { wireMode: "steer", supported: true, available: true, target: "new_turn" };
  assert.deepEqual(page.session.sendModes.immediate, offer);
  const stream = await f.api(session + "/stream", { signal: AbortSignal.timeout(3000) });
  const reader = stream.body.pipeThrough(new TextDecoderStream()).getReader();
  try {
    let frame = "";
    while (!frame.includes("event: status")) {
      const chunk = await reader.read();
      assert.equal(chunk.done, false);
      frame += chunk.value;
    }
    const status = frame.split("\n\n").find(raw => raw.startsWith("event: status"));
    assert.deepEqual(JSON.parse(status.split("\n").find(row => row.startsWith("data: ")).slice(6)).sendModes.immediate, offer);
  } finally { await reader.cancel(); }

  const send = (id) => f.api(session + "/messages", { method: "POST",
    body: JSON.stringify({ text: "Start an idle Antigravity turn", mode: "steer", operationId: id }) });
  const id = "antigravity-idle-immediate";
  const first = await send(id);
  assert.equal(first.status, 202);
  const received = await first.json();
  assert.equal(received.requestedMode, "steer");
  assert.equal(received.receiptState, "accepted");
  assert.equal(f.nativeSends[0].deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
  assert.equal(f.nativeSends[0].cascadeId, f.existingAgId);
  f.nativeRuns.set(f.existingAgId, "antigravity-started-after-idle");
  assert.equal((await (await send(id)).json()).reference, received.reference);
  const stale = await send("antigravity-stale-idle");
  assert.equal(stale.status, 409);
  assert.equal((await stale.json()).reasonCode, "TURN_CHANGED");
  f.nativeRuns.delete(f.existingAgId);
  const unconfirmed = await send("antigravity-unconfirmed-idle");
  assert.equal(unconfirmed.status, 409);
  assert.equal((await unconfirmed.json()).reasonCode, "TURN_CHANGED");
  assert.equal(f.nativeSends.length, 1);
  let observed;
  for (let i = 0; i < 20; i++) {
    observed = await (await f.api("/api/operations/" + id)).json();
    if (observed.receiptState === "applied") break;
    await new Promise(resolve => setTimeout(resolve, 60));
  }
  assert.equal(observed.receiptState, "applied");
  assert.equal(observed.reference, received.reference);
  assert.equal(observed.nativeRef, "agy-step:2");
});

test("Antigravity immediate uses a native turn even when its recent steps are all tools", async (t) => {
  const f = await setup(t, { nativeIde: true });
  const turn = "antigravity-live-turn";
  f.nativeRuns.set(f.existingAgId, turn);
  const sessionId = "antigravity:" + f.existingAgId;
  const route = "/api/agents/sessions/" + encodeURIComponent(sessionId) + "/messages";
  const page = await (await f.api(route)).json();
  assert.equal(page.session.sendModes.wait.available, true);
  assert.deepEqual(page.session.sendModes.immediate,
    { wireMode: "steer", supported: true, available: true, expectedTurnId: turn });
  const send = (expectedTurnId, operationId) => f.api(route, { method: "POST",
    body: JSON.stringify({ text: "Use this detail", mode: "steer", expectedTurnId, operationId }) });
  assert.equal((await send("older-turn", "antigravity-steer-old")).status, 409);
  const first = await send(turn, "antigravity-steer-new");
  assert.equal(first.status, 202);
  const receipt = await first.json();
  assert.equal((await (await send(turn, "antigravity-steer-new")).json()).reference, receipt.reference);
  assert.equal(f.nativeSends.length, 1);
  assert.equal(f.nativeSends[0].cascadeId, f.existingAgId);
  assert.equal(f.nativeSends[0].deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
});

test("ISS-030 Antigravity can start from transcript-confirmed idle with the native queue and inline image", async t => {
  const f = await setup(t, { nativeIde: true, ideVersion: "2.34.0" });
  const key = "antigravity:" + f.existingAgId;
  const route = "/api/agents/sessions/" + encodeURIComponent(key);
  await appendFile(f.agTranscript, JSON.stringify({
    source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE", step_index: 3,
    created_at: new Date().toISOString(), content: "Last turn is complete",
  }) + "\n");
  assert.equal(f.nativeRuns.has(f.existingAgId), false);
  const page = await f.api(route + "/messages").then(response => response.json());
  assert.equal(page.session.status, "idle");
  assert.deepEqual(page.session.sendModes.immediate, {wireMode:"steer", supported:true, available:true, target:"new_turn"});
  const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", "base64");
  const upload = await f.api("/api/attachments", {method:"POST", body:png,
    headers: {"content-type":"image/png", "x-attachment-name":"idle.png", "x-attachment-session":key}});
  assert.equal(upload.status, 201);
  const {attachment} = await upload.json();
  const input = {text:"Describe this picture", mode:"steer", operationId:"iss030-agy-transcript-idle", attachments:[attachment.id]};
  const send = (options = {}) => f.api(route + "/messages", {method:"POST", body:JSON.stringify({...input, ...options})});
  const first = await send();
  assert.equal(first.status, 202, String(first.status));
  const receipt = await first.json();
  assert.equal(receipt.requestedMode, "steer");
  assert.equal(f.nativeSends.length, 1);
  assert.equal(f.nativeSends[0].cascadeId, f.existingAgId);
  assert.equal(f.nativeSends[0].deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_WHEN_IDLE");
  assert.equal(f.nativeSends[0].media[0].inlineData, png.toString("base64"));
  const history = await f.api(route + "/messages").then(response => response.json());
  const echoed = history.messages.find(message => message.text === input.text);
  assert.deepEqual(echoed.attachments.map(item => item.id), [attachment.id]);
  f.nativeRuns.set(f.existingAgId, "new-active-execution");
  assert.equal((await (await send()).json()).reference, receipt.reference);
  const stale = await send({operationId:"iss030-agy-stale-idle"});
  assert.equal(stale.status, 409);
  assert.equal((await stale.json()).reasonCode, "TURN_CHANGED");
  assert.equal(f.nativeSends.length, 1);
});

test("ISS-030 Antigravity marks the same receipt uncertain when native accepts after a competing turn starts", async t => {
  const f = await setup(t, {nativeIde:true, beforeNativeInput(input, turns) {
    turns.set(input.cascadeId,"competing-native-turn");
    return false;
  }});
  await appendFile(f.agTranscript, JSON.stringify({
    source:"MODEL", type:"PLANNER_RESPONSE", status:"DONE", step_index:3,
    created_at:new Date().toISOString(), content:"Previous turn done",
  }) + "\n");
  const route = "/api/agents/sessions/" + encodeURIComponent("antigravity:" + f.existingAgId) + "/messages";
  const operationId = "iss030-agy-competing-native-turn";
  const send = () => f.api(route,{method:"POST",body:JSON.stringify({operationId, mode:"steer", text:"Open now if idle"})});
  const first = await send();
  assert.equal(first.status,409);
  const proof = await first.json();
  assert.equal(proof.requestedMode,"steer");
  assert.equal(proof.receiptState,"uncertain");
  assert.equal(proof.startup,"unconfirmed");
  assert.match(proof.message,/开轮结果待核对/);
  const resubmitted = await send();
  assert.equal(resubmitted.status,409);
  assert.equal((await resubmitted.json()).reference,proof.reference);
  const observed = await f.api("/api/operations/" + operationId).then(res=>res.json());
  assert.equal(observed.receiptState,"uncertain");
  assert.equal(f.nativeSends.length,1);
});

test("ISS-031 Antigravity accepts an idle start before its input is exported", async t => {
  const turnId = "native-turn-started-by-the-request";
  const f = await setup(t, { nativeIde: true, beforeNativeInput(input, turns) {
    turns.set(input.cascadeId, turnId);
    return false;
  } });
  f.nativeRuns.set(f.existingAgId, null);
  const route = "/api/agents/sessions/" + encodeURIComponent("antigravity:" + f.existingAgId);
  const operationId = "iss031-agy-idle-delayed-export";
  const operation = "/api/operations/" + operationId;
  const send = () => f.api(route + "/messages", { method: "POST",
    body: JSON.stringify({ operationId, mode: "steer", text: "Start now" }) });
  const response = await send();
  const receipt = await response.json();
  assert.equal(response.status, 202, JSON.stringify(receipt));
  assert.equal(receipt.receiptState, "accepted");
  assert.equal(receipt.startup, undefined);
  const state = await f.api(route + "/status").then(r => r.json());
  assert.equal(state.status, "running");
  assert.equal(state.currentTurnId, turnId);
  assert.equal(f.nativeSends[0].deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
  assert.ok(!(await readFile(f.agTranscript, "utf8")).includes(receipt.reference));

  // The same operation is retried while its native input is still absent from the transcript.
  const replay = await send();
  assert.equal(replay.status, 202);
  assert.equal((await replay.json()).reference, receipt.reference);
  assert.equal(f.nativeSends.length, 1);

  await appendFile(f.agTranscript, JSON.stringify({
    source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE", step_index: 2,
    created_at: new Date().toISOString(), content: f.nativeSends[0].items[0].text,
  }) + "\n");
  let observed;
  for (let attempt = 0; attempt < 24; attempt++) {
    observed = await f.api(operation).then(r => r.json());
    if (observed.receiptState === "applied") break;
    await new Promise(resolve => setTimeout(resolve, 60));
  }
  assert.equal(observed.receiptState, "applied");
  assert.equal(observed.reference, receipt.reference);
  assert.equal(observed.inputId, "agy-step:2");
  assert.equal(f.nativeSends.length, 1);
});
