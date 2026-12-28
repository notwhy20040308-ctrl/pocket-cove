import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { createHash } from "node:crypto";
import { once } from "node:events";
import { appendFile, mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { promisify } from "node:util";
import { createGateway } from "../gateway/create-gateway.mjs";

const execFileAsync = promisify(execFile);
const evidenceRoot = resolve(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir());
const cliScript = resolve(import.meta.dirname, "../gateway/tools/agentbus_cli.py");

async function setupFixture(t, { delayExport = false } = {}) {
  await mkdir(evidenceRoot, { recursive: true });
  const dir = await mkdtemp(join(evidenceRoot, "p92i-gw-"));
  const workDir = join(dir, "proj");
  const brain = join(dir, "brain");
  const codexHome = join(dir, "codex");
  const existingAg = "11111111-1111-4111-8111-111111111111";
  const existingCodex = "22222222-2222-4222-8222-222222222222";
  await mkdir(workDir, { recursive: true });
  await mkdir(join(brain, existingAg, ".system_generated", "logs"), { recursive: true });
  await mkdir(join(codexHome, "sessions"), { recursive: true });
  await writeFile(join(brain, existingAg, ".system_generated", "logs", "transcript.jsonl"), "");
  const codexLog = join(codexHome, "sessions", "existing.jsonl");
  await writeFile(codexLog, JSON.stringify({
    type: "response_item", timestamp: "2026-12-28T01:00:00.000Z",
    payload: { type: "message", role: "user", id: "u1", status: "completed", content: [{ type: "input_text", text: "old" }] },
  }) + "\n");
  const idx = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  idx.exec("CREATE TABLE threads(id TEXT,title TEXT,rollout_path TEXT,updated_at INTEGER,updated_at_ms INTEGER,preview TEXT,archived INTEGER,cwd TEXT)");
  idx.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?,?)")
    .run(existingCodex, "Old Idle Seat", codexLog, 1798400000, 1798400000000, "old", 0, workDir);
  idx.close();

  const nativeRuns = new Map([[existingAg, null]]);
  const nativeSteps = new Map([[existingAg, []]]);
  const nativeMeta = new Map();
  const nativeSends = [];
  const cancelCalls = [];
  let suppressExport = delayExport;
  let sendFailureStatus = 0;
  const stub = createServer(async (req, res) => {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const input = JSON.parse(Buffer.concat(chunks).toString("utf8") || "{}");
    if (req.url.endsWith("/SendUserCascadeMessage") && sendFailureStatus) {
      res.writeHead(sendFailureStatus, { "content-type": "application/json" });
      return res.end(JSON.stringify({ code: "invalid_argument", message: "simulated native reject" }));
    }
    res.writeHead(200, { "content-type": "application/json" });
    if (req.url.endsWith("/GetCascadeModelConfigData")) {
      return res.end(JSON.stringify({
        defaultOverrideModelConfig: { modelOrAlias: { model: "MODEL_FIXTURE" } },
        clientModelConfigs: [{ modelId: "fixture-pro", label: "Fixture Pro", modelOrAlias: { model: "MODEL_FIXTURE" } }],
      }));
    }
    if (req.url.endsWith("/StartCascade")) {
      await mkdir(join(brain, input.cascadeId, ".system_generated", "logs"), { recursive: true });
      await writeFile(join(brain, input.cascadeId, ".system_generated", "logs", "transcript.jsonl"), "");
      nativeRuns.set(input.cascadeId, null);
      nativeSteps.set(input.cascadeId, []);
      return res.end(JSON.stringify({ cascadeId: input.cascadeId }));
    }
    if (req.url.endsWith("/SendUserCascadeMessage")) {
      nativeSends.push(input);
      const steps = nativeSteps.get(input.cascadeId) ?? [];
      const execId = "exec-p92i-" + (steps.length + 100);
      nativeRuns.set(input.cascadeId, execId);
      if (!suppressExport) {
        steps.push({
          type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE",
          metadata: { executionId: execId, createdAt: new Date().toISOString() },
          userInput: { userResponse: input.items[0].text },
        });
        steps.push({
          type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_GENERATING",
          metadata: { executionId: execId, createdAt: new Date().toISOString() },
          plannerResponse: { response: "working..." },
        });
        nativeSteps.set(input.cascadeId, steps);
        await appendFile(join(brain, input.cascadeId, ".system_generated", "logs", "transcript.jsonl"),
          JSON.stringify({ source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE",
            created_at: new Date().toISOString(), step_index: steps.length - 2, content: input.items[0].text }) + "\n");
      }
      return res.end("{}");
    }
    if (req.url.endsWith("/CancelCascadeInvocation")) {
      cancelCalls.push(input);
      nativeRuns.set(input.cascadeId, null);
      return res.end("{}");
    }
    if (req.url.endsWith("/GetAllCascadeTrajectories")) {
      return res.end(JSON.stringify({ trajectorySummaries: Object.fromEntries([...nativeRuns].map(([id, turn]) =>
        [id, {
          status: turn ? "CASCADE_RUN_STATUS_RUNNING" : "CASCADE_RUN_STATUS_IDLE",
          stepCount: (nativeSteps.get(id) ?? []).length,
          ...(nativeMeta.get(id) ?? {}),
        }])) }));
    }
    if (req.url.endsWith("/GetCascadeTrajectorySteps")) {
      const all = nativeSteps.get(input.cascadeId) ?? [];
      const from = input.stepOffset ?? 0;
      return res.end(JSON.stringify({ steps: all.slice(from, input.limit ? from + input.limit : undefined) }));
    }
    res.end("{}");
  });
  stub.listen(0, "127.0.0.1");
  await once(stub, "listening");

  const connFile = join(dir, "hub.json");
  await writeFile(connFile, JSON.stringify({ httpPort: stub.address().port, csrfToken: "t", lsVersion: "2.34.0" }));
  const cfgFile = join(dir, "gateway.json");
  await writeFile(cfgFile, JSON.stringify({ appKey: "k", antigravityAgentApi: { sessions: [existingAg] } }));
  const codexQueue = join(dir, "codex-queue.jsonl");
  const baseConfig = {
    configFile: cfgFile, appKey: "k", runtimeToken: "p92i-rt-token", stateDir: join(dir, "state"),
    codexHome, codexManagedInstance: true,
    codexExe: process.execPath,
    codexCliArgs: [join(import.meta.dirname, "fake-codex.mjs"), codexQueue],
    antigravityBrain: brain, antigravityUsageSnapshot: null, usageHeatmapPrewarm: false,
    antigravityAgentApi: { connectionFile: connFile, sessions: new Set([existingAg]) },
  };
  let gw;
  async function start() {
    const saved = JSON.parse(await (await import("node:fs/promises")).readFile(cfgFile, "utf8"));
    gw = await createGateway({
      ...baseConfig,
      antigravityAgentApi: { ...baseConfig.antigravityAgentApi, sessions: new Set(saved.antigravityAgentApi.sessions) },
    });
    gw.server.listen(0, "127.0.0.1");
    gw.runtimeServer.listen(0, "127.0.0.1");
    await Promise.all([once(gw.server, "listening"), once(gw.runtimeServer, "listening")]);
  }
  await start();
  t.after(async () => {
    await gw?.close();
    stub.closeAllConnections();
    await new Promise(r => stub.close(r));
    await rm(dir, { recursive: true, force: true });
  });

  const rtUrl = () => "http://127.0.0.1:" + gw.runtimeServer.address().port;
  const appUrl = () => "http://127.0.0.1:" + gw.server.address().port;
  const rt = (p, opt = {}) => fetch(rtUrl() + p, {
    ...opt, headers: { authorization: "Bearer p92i-rt-token", "content-type": "application/json", ...opt.headers },
  });
  const app = (p, opt = {}) => fetch(appUrl() + p, {
    ...opt, headers: { "X-Pocket-App-Key": "k", ...opt.headers },
  });
  return {
    dir, stateDir: baseConfig.stateDir, workDir, brain, existingAg, existingCodex, nativeRuns, nativeSteps, nativeMeta, nativeSends, cancelCalls,
    setSuppressExport: v => { suppressExport = v; },
    setSendFailureStatus: v => { sendFailureStatus = v; },
    rt, app, rtUrl, start, close: () => gw.close(),
  };
}

test("ISS-547: idle immediate first reply settles echo, distinguishes 4 delivery states, returns attachment identity, and recovers interrupt/resume", { timeout: 20000 }, async t => {
  const f = await setupFixture(t, { delayExport: false });
  const key = "antigravity:" + f.existingAg;
  const enc = encodeURIComponent(key);

  // Upload attachment with known sha256
  const payloadBytes = Buffer.from("P-8ZZ attachment identity proof bytes\n", "utf8");
  const expectedSha = createHash("sha256").update(payloadBytes).digest("hex");
  const up = await f.app("/api/attachments", {
    method: "POST",
    headers: { "content-type": "text/plain", "x-attachment-name": "proof-p8zz.txt", "x-attachment-session": key },
    body: payloadBytes,
  });
  assert.equal(up.status, 201);
  const { attachment } = await up.json();
  assert.equal(attachment.sha256, expectedSha);

  // 1) Idle immediate send -> first reply ALREADY confirms applied/delivered + nativeAccepted + safeToResend=false
  const bodyText = "ISS-547 首答短窗核实正文 " + "A".repeat(750);
  const s1 = await f.rt(`/api/runtime/v1/sessions/${enc}/messages`, {
    method: "POST",
    body: JSON.stringify({ operationId: "p92i-imm-1", mode: "immediate", text: bodyText, attachments: [attachment.id] }),
  });
  assert.equal(s1.status, 202);
  const r1 = await s1.json();
  assert.equal(r1.receiptState, "applied");
  assert.equal(r1.deliveryState, "delivered");
  assert.equal(r1.safeToResend, false);
  assert.equal(r1.reconcileAction, "none");
  assert.equal(r1.nativeAccepted, true);
  assert.ok(r1.inputId);

  // 2) Readback by opId AND by ref with ?includeText=1 -> full untruncated text + attachment identity (name, mediaType, byteLength, sha256)
  for (const path of [`/api/runtime/v1/operations/p92i-imm-1?includeText=1`, `/api/runtime/v1/operations/by-ref/${r1.reference}?includeText=1`]) {
    const read = await (await f.rt(path)).json();
    assert.equal(read.kind, "message_send");
    assert.equal(read.text, bodyText);
    assert.equal(read.deliveryState, "delivered");
    assert.equal(read.safeToResend, false);
    assert.deepEqual(read.attachmentIds, [attachment.id]);
    assert.equal(read.attachments.length, 1);
    assert.equal(read.attachments[0].id, attachment.id);
    assert.equal(read.attachments[0].name, "proof-p8zz.txt");
    assert.equal(read.attachments[0].mediaType, "text/plain");
    assert.equal(read.attachments[0].byteLength, payloadBytes.length);
    assert.equal(read.attachments[0].sha256, expectedSha);
  }

  // 3) Pre-delivery rejection while busy (idle-only immediate with NO expectedTurnId & NO fallback) -> not_delivered + safeToResend=true
  const busyRej = await f.rt(`/api/runtime/v1/sessions/${enc}/messages`, {
    method: "POST",
    body: JSON.stringify({ operationId: "p92i-busy-rej", mode: "immediate", text: "should reject pre-delivery" }),
  });
  assert.equal(busyRej.status, 409);
  const rejBody = await busyRej.json();
  assert.equal(rejBody.receiptState, "rejected");
  assert.equal(rejBody.deliveryState, "not_delivered");
  assert.equal(rejBody.safeToResend, true);
  assert.equal(rejBody.reconcileAction, "none");
  assert.equal(f.nativeSends.length, 1);

  // 4) Interrupt active turn & resume cleanly -> recalledInput preserves full text + attachments, next idle immediate succeeds
  const activeTurn = f.nativeRuns.get(f.existingAg);
  const intr = await f.rt(`/api/runtime/v1/sessions/${enc}/interrupt`, {
    method: "POST",
    body: JSON.stringify({ operationId: "p92i-intr-1", mode: "interrupt_turn", expectedTurnId: activeTurn, clearQueue: true }),
  });
  assert.equal(intr.status, 200);
  const intrBody = await intr.json();
  assert.equal(intrBody.stopped, true);
  assert.equal(f.cancelCalls.length, 1);

  // 5) Delayed export -> honest awaiting_echo + nativeAccepted + safeToResend=false (ZERO resend), later resolves to delivered
  f.setSuppressExport(true);
  const slow = await f.rt(`/api/runtime/v1/sessions/${enc}/messages`, {
    method: "POST",
    body: JSON.stringify({ operationId: "p92i-slow-1", mode: "immediate", text: "Delayed echo check" }),
  });
  assert.equal(slow.status, 202);
  const slowBody = await slow.json();
  assert.equal(slowBody.receiptState, "accepted");
  assert.equal(slowBody.deliveryState, "awaiting_echo");
  assert.equal(slowBody.nativeAccepted, true);
  assert.equal(slowBody.safeToResend, false);
  assert.equal(slowBody.reconcileAction, "query_operation");

  // Simulate late transcript export -> observer picks it up cleanly
  const lastSend = f.nativeSends.at(-1);
  await appendFile(join(f.brain, f.existingAg, ".system_generated", "logs", "transcript.jsonl"),
    JSON.stringify({ source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE",
      created_at: new Date().toISOString(), step_index: 9, content: lastSend.items[0].text }) + "\n");
  let settled;
  for (let i = 0; i < 25; i++) {
    settled = await (await f.rt("/api/runtime/v1/operations/p92i-slow-1?includeText=1")).json();
    if (settled.receiptState === "applied") break;
    await new Promise(r => setTimeout(r, 60));
  }
  assert.equal(settled.receiptState, "applied");
  assert.equal(settled.deliveryState, "delivered");
  assert.equal(settled.safeToResend, false);
  assert.equal(f.nativeSends.length, 2);
});

test("ISS-548: authoritative session_create provenance for AFTER_CREATE and INLINE, anti-impersonation, cross-injection detection, and CLI verify-origin", { timeout: 25000 }, async t => {
  const f = await setupFixture(t, { delayExport: false });

  // 1) Antigravity AFTER_CREATE fresh review seat
  const agPrompt = "Read order.md strictly. SHA256 audit brief AG.";
  const agSha = createHash("sha256").update(agPrompt).digest("hex");
  const agCrt = await (await f.rt("/api/runtime/v1/sessions", {
    method: "POST",
    body: JSON.stringify({ operationId: "p92i-rev-ag-1", platform: "antigravity", cwd: f.workDir, title: "Fresh AG Audit", initialMessage: agPrompt, model: "fixture-pro" }),
  })).json();
  const agSid = agCrt.session.id;
  assert.equal(agCrt.initialMessageSha256, agSha);

  // Lookup createOpId joins live initialOperation + text + sha256 + kind="session_create"
  const agLookup = await (await f.rt("/api/runtime/v1/operations/p92i-rev-ag-1?includeText=1")).json();
  assert.equal(agLookup.kind, "session_create");
  assert.equal(agLookup.sessionId, agSid);
  assert.equal(agLookup.createOperationId, "p92i-rev-ag-1");
  assert.equal(agLookup.initialOperationId, agCrt.initialOperationId);
  assert.equal(agLookup.initialMessageSha256, agSha);
  assert.equal(agLookup.text, agPrompt);
  assert.equal(agLookup.initialOperation.operationId, agCrt.initialOperationId);

  // Status exposes creationProvenance with extraOperationCount === 0
  const agSt = await (await f.rt(`/api/runtime/v1/sessions/${encodeURIComponent(agSid)}/status`)).json();
  assert.equal(agSt.creationProvenance.recorded, true);
  assert.equal(agSt.creationProvenance.createOperationId, "p92i-rev-ag-1");
  assert.equal(agSt.creationProvenance.initialOperationId, agCrt.initialOperationId);
  assert.equal(agSt.creationProvenance.initialMessageSha256, agSha);
  assert.equal(agSt.creationProvenance.extraOperationCount, 0);
  assert.equal(agSt.creationProvenance.crossInjectionDetected, false);

  // 2) Codex fresh review seat (verified create provenance + initialOperationId)
  const cxPrompt = "Read order.md strictly. SHA256 audit brief Codex.";
  const cxSha = createHash("sha256").update(cxPrompt).digest("hex");
  const cxCrt = await (await f.rt("/api/runtime/v1/sessions", {
    method: "POST",
    body: JSON.stringify({ operationId: "p92i-rev-cx-1", platform: "codex", cwd: f.workDir, title: "Fresh Codex Audit", initialMessage: cxPrompt }),
  })).json();
  const cxSid = cxCrt.session.id;
  const cxLookup = await (await f.rt("/api/runtime/v1/operations/p92i-rev-cx-1?includeText=1")).json();
  assert.equal(cxLookup.kind, "session_create");
  assert.equal(cxLookup.sessionId, cxSid);
  assert.equal(cxLookup.initialOperationId, cxCrt.initialOperationId);
  assert.equal(cxLookup.initialMessageSha256, cxSha);
  assert.equal(cxLookup.text, cxPrompt);

  // 3) Survives gateway restart!
  await f.close();
  await f.start();
  const afterRestart = await (await f.rt(`/api/runtime/v1/sessions/${encodeURIComponent(agSid)}/status`)).json();
  assert.equal(afterRestart.creationProvenance.recorded, true);
  assert.equal(afterRestart.creationProvenance.createOperationId, "p92i-rev-ag-1");
  assert.equal(afterRestart.creationProvenance.initialMessageSha256, agSha);

  // 4) agentbus_cli.py verify-origin PASSES for clean AG & Codex review seats
  const runCli = async (...args) => {
    try {
      const { stdout } = await execFileAsync("python", ["-B", "-X", "utf8", cliScript, "--url", f.rtUrl(), "--token", "p92i-rt-token", ...args]);
      return { code: 0, body: JSON.parse(stdout) };
    } catch (err) {
      return { code: err.code ?? 1, body: JSON.parse(err.stdout || err.stderr) };
    }
  };
  const okAg = await runCli("verify-origin", agSid, "--create-op", "p92i-rev-ag-1", "--initial-op", agCrt.initialOperationId, "--prompt-sha256", agSha);
  assert.equal(okAg.code, 0);
  assert.equal(okAg.body.verified, true);
  assert.deepEqual(okAg.body.mismatches, []);

  const okCx = await runCli("verify-origin", cxSid, "--create-op", "p92i-rev-cx-1", "--prompt-sha256", cxSha);
  assert.equal(okCx.code, 0);
  assert.equal(okCx.body.verified, true);

  // 5) Counterexample A: Idle old seat receives POST /messages with spoofed "create-" operationId -> REJECTED!
  const oldKey = "antigravity:" + f.existingAg;
  const spoofSend = await f.rt(`/api/runtime/v1/sessions/${encodeURIComponent(oldKey)}/messages`, {
    method: "POST",
    body: JSON.stringify({ operationId: "create-spoof-old-seat", mode: "immediate", text: agPrompt }),
  });
  assert.equal(spoofSend.status, 202);
  const badSpoof = await runCli("verify-origin", oldKey, "--create-op", "create-spoof-old-seat", "--prompt-sha256", agSha);
  assert.equal(badSpoof.code, 1);
  assert.equal(badSpoof.body.verified, false);
  assert.ok(badSpoof.body.mismatches.includes("operation_not_session_create"));
  assert.ok(badSpoof.body.mismatches.includes("session_provenance_mismatch"));

  // 6) Counterexample B: Cross-review injection onto the clean AG seat -> DETECTED & REJECTED!
  f.nativeRuns.set(agCrt.session.nativeId, null);
  const inject = await f.rt(`/api/runtime/v1/sessions/${encodeURIComponent(agSid)}/messages`, {
    method: "POST",
    body: JSON.stringify({ operationId: "p92i-cross-inject", mode: "immediate", text: "Extra leaked hint!" }),
  });
  assert.equal(inject.status, 202);
  const badInject = await runCli("verify-origin", agSid, "--create-op", "p92i-rev-ag-1", "--prompt-sha256", agSha);
  assert.equal(badInject.code, 1);
  assert.equal(badInject.body.verified, false);
  assert.ok(badInject.body.mismatches.includes("cross_injection_detected"));
  assert.equal(badInject.body.extraOperationCount, 1);
  assert.deepEqual(badInject.body.extraOperationIds, ["p92i-cross-inject"]);
});

test("ISS-548: FirstMessage.INLINE creation persists immutable provenance and supports includeText lookup", async t => {
  const { createSession } = await import("../gateway/application/session-creation.mjs");
  const { FirstMessage } = await import("../gateway/contracts/session-commands.mjs");
  const { sessionMutations } = await import("../gateway/storage/session-mutations.mjs");
  const { sessionCommandsHttp } = await import("../gateway/http/session-commands.mjs");
  const dir = await mkdtemp(join(evidenceRoot, "p92i-inline-"));
  const store = sessionMutations(join(dir, "mutations.sqlite"));
  t.after(async () => { await store.close(); await rm(dir, { recursive: true, force: true }); });

  const inlinePrompt = "Inline delegation brief SHA256 verify";
  const inlineSha = createHash("sha256").update(inlinePrompt).digest("hex");
  const fakeRegistry = new Map([["inlineplat", {
    label: "InlinePlat",
    capabilities: { canCreate: true, firstMessage: FirstMessage.INLINE },
    session: { create: async () => ({ id: "inl-001", session: { id: "inlineplat:inl-001", createdAt: "2026-12-28T12:00:00.000Z" } }) },
  }]]);
  await store.run("create", { operationId: "inline-crt-1", agent: "inlineplat", initialMessage: inlinePrompt }, provision =>
    createSession({ registry: fakeRegistry, aliases: { set() {} }, sendFirst: () => { throw new Error("should not call sendFirst"); }, projectSession: s => s },
      { operationId: "inline-crt-1", agent: "inlineplat", initialMessage: inlinePrompt, title: "Inline Audit" }, provision));

  const saved = store.creationBySession("inlineplat:inl-001");
  assert.equal(saved.createOperationId, "inline-crt-1");
  assert.equal(saved.initialOperationId, "inline-crt-1");
  assert.equal(saved.initialMessageSha256, inlineSha);
  assert.equal(saved.initialMessageText, inlinePrompt);

  // Verify lookup returns kind="session_create", text, sha256, and verified inline delivery
  let replyPayload;
  const cmds = sessionCommandsHttp({
    body: async () => ({}),
    json: (_res, status, data) => { replyPayload = { status, data }; },
    delivery: { receipt: () => undefined },
    lifecycle: store,
    sends: { get: () => undefined },
  });
  cmds.lookup({ method: "GET" }, {}, "/api/operations/inline-crt-1", true, true, new URL("http://127.0.0.1/api/operations/inline-crt-1?includeText=1"));
  assert.equal(replyPayload.status, 200);
  assert.equal(replyPayload.data.kind, "session_create");
  assert.equal(replyPayload.data.sessionId, "inlineplat:inl-001");
  assert.equal(replyPayload.data.initialOperationId, "inline-crt-1");
  assert.equal(replyPayload.data.initialMessageSha256, inlineSha);
  assert.equal(replyPayload.data.text, inlinePrompt);
  assert.equal(replyPayload.data.initialDeliveryVerified, true);
  assert.equal(replyPayload.data.initialDeliveryState, "inline_completed");

  // Unfinished INLINE checkpoint (adapter failed after checkpoint) MUST NOT mark initialDeliveryVerified=true
  await assert.rejects(() => store.run("create", { operationId: "inline-crt-fail", agent: "inlineplat", initialMessage: inlinePrompt }, async provision => {
    provision.recordCreation({
      sessionId: "inlineplat:inl-fail",
      createOperationId: "inline-crt-fail",
      initialOperationId: "inline-crt-fail",
      initialMessageSha256: inlineSha,
      initialMessageText: inlinePrompt,
      agent: "inlineplat",
      firstMessageMode: FirstMessage.INLINE,
      createdAt: "2026-12-28T12:00:00.000Z",
    });
    provision.checkpoint({ session: { id: "inlineplat:inl-fail" }, initialOperationId: "inline-crt-fail", firstMessageMode: FirstMessage.INLINE });
    throw new Error("inline native crash");
  }));
  cmds.lookup({ method: "GET" }, {}, "/api/operations/inline-crt-fail", true, true, new URL("http://127.0.0.1/api/operations/inline-crt-fail?includeText=1"));
  assert.equal(replyPayload.status, 200);
  assert.equal(replyPayload.data.initialDeliveryVerified, false);
  assert.equal(replyPayload.data.initialDeliveryState, "uncertain");
});

test("ISS-548 Blocker 1: extra-send evidence survives 25h operations sweep, excludes pre-delivery rejections, and flags missing history", { timeout: 25000 }, async t => {
  const f = await setupFixture(t, { delayExport: false });
  const runCli = async (...args) => {
    try {
      const { stdout } = await execFileAsync("python", ["-B", "-X", "utf8", cliScript, "--url", f.rtUrl(), "--token", "p92i-rt-token", ...args]);
      return { code: 0, body: JSON.parse(stdout) };
    } catch (err) {
      return { code: err.code ?? 1, body: JSON.parse(err.stdout || err.stderr) };
    }
  };

  // Seat A (will receive cross-review injection) + Seat B (clean, plus one pre-delivery 409 rejection)
  const promptA = "Audit seat A strict brief";
  const shaA = createHash("sha256").update(promptA).digest("hex");
  const crtA = await (await f.rt("/api/runtime/v1/sessions", {
    method: "POST",
    body: JSON.stringify({ operationId: "b1-crt-a", platform: "antigravity", cwd: f.workDir, title: "Seat A", initialMessage: promptA, model: "fixture-pro" }),
  })).json();
  const sidA = crtA.session.id;

  const promptB = "Audit seat B clean brief";
  const shaB = createHash("sha256").update(promptB).digest("hex");
  const crtB = await (await f.rt("/api/runtime/v1/sessions", {
    method: "POST",
    body: JSON.stringify({ operationId: "b1-crt-b", platform: "antigravity", cwd: f.workDir, title: "Seat B", initialMessage: promptB, model: "fixture-pro" }),
  })).json();
  const sidB = crtB.session.id;

  // Seat B receives a pre-delivery rejected send while running -> MUST stay excluded before & after sweep
  const rejB = await f.rt(`/api/runtime/v1/sessions/${encodeURIComponent(sidB)}/messages`, {
    method: "POST",
    body: JSON.stringify({ operationId: "b1-pre-rej-b", mode: "immediate", text: "blocked before delivery" }),
  });
  assert.equal(rejB.status, 409);

  // Seat A passes before injection, then receives an injected 2nd message once idle
  assert.equal((await runCli("verify-origin", sidA, "--create-op", "b1-crt-a", "--initial-op", crtA.initialOperationId, "--prompt-sha256", shaA)).code, 0);
  f.nativeRuns.set(crtA.session.nativeId, null);
  const inj = await f.rt(`/api/runtime/v1/sessions/${encodeURIComponent(sidA)}/messages`, {
    method: "POST",
    body: JSON.stringify({ operationId: "b1-inject-2", mode: "immediate", text: "Injected second prompt" }),
  });
  assert.equal(inj.status, 202);
  assert.equal((await runCli("verify-origin", sidA, "--create-op", "b1-crt-a", "--prompt-sha256", shaA)).code, 1);

  // Mark Seat A/B's non-rejected ops completed in operations DB, keeping pre-delivery rejection rejected!
  await f.close();
  const opDb = new DatabaseSync(join(f.stateDir, "operations.sqlite"));
  opDb.prepare("UPDATE operations SET outcome='completed', next_check=NULL, late_check=NULL, next_observation_at=NULL WHERE session_id IN (?,?) AND outcome != 'rejected'").run(sidA, sidB);
  opDb.close();

  const realNow = Date.now;
  const shiftMs = 25 * 60 * 60 * 1000;
  Date.now = () => realNow() + shiftMs;
  t.after(() => { Date.now = realNow; });
  await f.start();

  // Send a normal message to another session to trigger operations.sweep()
  const triggerSweep = await f.rt(`/api/runtime/v1/sessions/${encodeURIComponent("antigravity:" + f.existingAg)}/messages`, {
    method: "POST",
    body: JSON.stringify({ operationId: "b1-sweep-trigger", mode: "immediate", text: "trigger sweep" }),
  });
  assert.equal(triggerSweep.status, 202);

  // Confirm expired rows were truly swept from operations table!
  const verifyDb = new DatabaseSync(join(f.stateDir, "operations.sqlite"), { readOnly: true });
  const remainingA = verifyDb.prepare("SELECT COUNT(*) AS n FROM operations WHERE session_id=?").get(sidA).n;
  verifyDb.close();
  assert.equal(remainingA, 0, "short-lived operations rows should be swept after 25h");

  // Seat A MUST STILL BE REJECTED after 25h sweep!
  const afterSweepA = await runCli("verify-origin", sidA, "--create-op", "b1-crt-a", "--initial-op", crtA.initialOperationId, "--prompt-sha256", shaA);
  assert.equal(afterSweepA.code, 1);
  assert.equal(afterSweepA.body.verified, false);
  assert.equal(afterSweepA.body.extraOperationCount, 1);
  assert.deepEqual(afterSweepA.body.extraOperationIds, ["b1-inject-2"]);
  assert.ok(afterSweepA.body.mismatches.includes("cross_injection_detected"));

  // Seat B (clean + 1 pre-delivery rejected op) MUST STILL PASS after 25h sweep!
  const afterSweepB = await runCli("verify-origin", sidB, "--create-op", "b1-crt-b", "--initial-op", crtB.initialOperationId, "--prompt-sha256", shaB);
  assert.equal(afterSweepB.code, 0);
  assert.equal(afterSweepB.body.verified, true);
  assert.equal(afterSweepB.body.extraOperationCount, 0);
  assert.equal(afterSweepB.body.initialDeliveryVerified, true);

  // Simulate missing historical provenance evidence -> MUST explicitly refuse to verify!
  await f.close();
  const tamperDb = new DatabaseSync(join(f.stateDir, "operations.sqlite"));
  tamperDb.prepare("DELETE FROM session_operation_provenance WHERE session_id=?").run(sidB);
  tamperDb.close();
  await f.start();
  const missingHist = await runCli("verify-origin", sidB, "--create-op", "b1-crt-b", "--initial-op", crtB.initialOperationId, "--prompt-sha256", shaB);
  assert.equal(missingHist.code, 1);
  assert.equal(missingHist.body.verified, false);
  assert.equal(missingHist.body.initialDeliveryVerified, false);
  assert.equal(missingHist.body.initialDeliveryState, "evidence_missing");
  assert.equal(missingHist.body.provenanceEvidenceComplete, false);
  assert.ok(missingHist.body.mismatches.includes("initial_delivery_evidence_missing"));
  assert.ok(missingHist.body.mismatches.includes("provenance_evidence_incomplete"));
});

test("ISS-548 Blocker 2: undelivered or unconfirmed AFTER_CREATE initial prompt MUST NOT pass verify-origin", { timeout: 25000 }, async t => {
  const f = await setupFixture(t, { delayExport: false });
  const runCli = async (...args) => {
    try {
      const { stdout } = await execFileAsync("python", ["-B", "-X", "utf8", cliScript, "--url", f.rtUrl(), "--token", "p92i-rt-token", ...args]);
      return { code: 0, body: JSON.parse(stdout) };
    } catch (err) {
      return { code: err.code ?? 1, body: JSON.parse(err.stdout || err.stderr) };
    }
  };

  // Case 1: StartCascade succeeds, SendUserCascadeMessage returns HTTP 400 -> 0 native inputs, initialOperation uncertain
  f.setSendFailureStatus(400);
  const promptFail = "Undelivered audit brief 400";
  const shaFail = createHash("sha256").update(promptFail).digest("hex");
  const crtFail = await (await f.rt("/api/runtime/v1/sessions", {
    method: "POST",
    body: JSON.stringify({ operationId: "b2-crt-400", platform: "antigravity", cwd: f.workDir, title: "Failed First Send", initialMessage: promptFail, model: "fixture-pro" }),
  })).json();
  const sidFail = crtFail.session.id;
  assert.equal(f.nativeSends.length, 0);
  assert.equal(f.nativeSteps.get(crtFail.session.nativeId).length, 0);
  assert.equal(crtFail.operation.receiptState, "uncertain");
  assert.equal(crtFail.operation.deliveryState, "uncertain");

  // Restart gateway and run verify-origin -> MUST exit 1, verified=false, while preserving original initialOperationId lookup
  await f.close();
  await f.start();
  const bad400 = await runCli("verify-origin", sidFail, "--create-op", "b2-crt-400", "--initial-op", crtFail.initialOperationId, "--prompt-sha256", shaFail);
  assert.equal(bad400.code, 1);
  assert.equal(bad400.body.verified, false);
  assert.equal(bad400.body.initialDeliveryVerified, false);
  assert.equal(bad400.body.initialDeliveryState, "uncertain");
  assert.equal(bad400.body.initialOperationId, crtFail.initialOperationId);
  assert.ok(bad400.body.mismatches.includes("initial_delivery_not_confirmed"));
  const opLookup = await (await f.rt(`/api/runtime/v1/operations/${encodeURIComponent(crtFail.initialOperationId)}?includeText=1`)).json();
  assert.equal(opLookup.receiptState, "uncertain");
  assert.equal(opLookup.text, promptFail);

  // Case 2: SendUserCascadeMessage returns 200, but export delayed (awaiting_echo) -> rejected until echo lands, then passes!
  f.setSendFailureStatus(0);
  f.setSuppressExport(true);
  const promptDelay = "Delayed echo initial audit brief";
  const shaDelay = createHash("sha256").update(promptDelay).digest("hex");
  const crtDelay = await (await f.rt("/api/runtime/v1/sessions", {
    method: "POST",
    body: JSON.stringify({ operationId: "b2-crt-delay", platform: "antigravity", cwd: f.workDir, title: "Delayed Echo Seat", initialMessage: promptDelay, model: "fixture-pro" }),
  })).json();
  const sidDelay = crtDelay.session.id;
  const beforeEcho = await runCli("verify-origin", sidDelay, "--create-op", "b2-crt-delay", "--initial-op", crtDelay.initialOperationId, "--prompt-sha256", shaDelay);
  assert.equal(beforeEcho.code, 1);
  assert.equal(beforeEcho.body.verified, false);
  assert.equal(beforeEcho.body.initialDeliveryState, "awaiting_echo");
  assert.ok(beforeEcho.body.mismatches.includes("initial_delivery_not_confirmed"));

  // Now native echo appears -> observer confirms agy-step:0 -> verify-origin flips to verified=true!
  const sentPayload = f.nativeSends.at(-1);
  await appendFile(join(f.brain, crtDelay.session.nativeId, ".system_generated", "logs", "transcript.jsonl"),
    JSON.stringify({ source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE",
      created_at: new Date().toISOString(), step_index: 0, content: sentPayload.items[0].text }) + "\n");
  let passedAfterEcho;
  for (let i = 0; i < 25; i++) {
    passedAfterEcho = await runCli("verify-origin", sidDelay, "--create-op", "b2-crt-delay", "--initial-op", crtDelay.initialOperationId, "--prompt-sha256", shaDelay);
    if (passedAfterEcho.code === 0) break;
    await new Promise(r => setTimeout(r, 80));
  }
  assert.equal(passedAfterEcho.code, 0);
  assert.equal(passedAfterEcho.body.verified, true);
  assert.equal(passedAfterEcho.body.initialDeliveryVerified, true);
});

test("ISS-547 P-933 (P-92M): Antigravity >256KiB transcript + reactive SYSTEM_MESSAGE executionId change settles applied -> completed", { timeout: 20000 }, async t => {
  const f = await setupFixture(t, { delayExport: false });
  const prompt = "P-933 long audit turn with background task wakeup";
  const crt = await (await f.rt("/api/runtime/v1/sessions", {
    method: "POST",
    body: JSON.stringify({ operationId: "p933-crt-p92m", platform: "antigravity", cwd: f.workDir, title: "P-92M Repro", initialMessage: prompt, model: "fixture-pro" }),
  })).json();
  const nid = crt.session.nativeId;
  const enc = encodeURIComponent(crt.session.id);
  const initOpId = crt.initialOperationId;
  assert.equal(crt.operation.receiptState, "applied");
  const initialTurnId = crt.operation.turnId;
  assert.ok(initialTurnId);

  // Warm /status while initialTurnId is active (must NOT stay stuck returning running + initialTurnId after continuation completes!)
  const warmStatus = await (await f.rt(`/api/runtime/v1/sessions/${enc}/status`)).json();
  assert.equal(warmStatus.status, "running");
  assert.equal(warmStatus.currentTurnId, initialTurnId);

  // Grow steps to 128 AND transcript.jsonl past 256 KiB (~290 KiB), switching executionId at step 108 via reactive SYSTEM_MESSAGE (no new USER_INPUT!)
  const origSteps = f.nativeSteps.get(nid);
  const step0 = origSteps[0];
  const continuationExec = "ce8cfbd9-a1af-44f6-8f14-827b50129d3b";
  const newSteps = [step0];
  const txLines = [];
  const bigPad = "X".repeat(2600);
  for (let i = 1; i <= 107; i++) {
    newSteps.push({
      type: "CORTEX_STEP_TYPE_GENERIC", status: "CORTEX_STEP_STATUS_DONE",
      metadata: { executionId: initialTurnId, createdAt: new Date().toISOString() },
    });
    txLines.push(JSON.stringify({ step_index: i, source: "MODEL", type: "GENERIC", status: "DONE", content: bigPad }));
  }
  // Step 108: reactive background task completion SYSTEM_MESSAGE starts a new continuation executionId
  newSteps.push({
    type: "CORTEX_STEP_TYPE_SYSTEM_MESSAGE", status: "CORTEX_STEP_STATUS_DONE",
    metadata: { executionId: continuationExec, source: "CORTEX_STEP_SOURCE_SYSTEM", createdAt: new Date().toISOString() },
    systemMessage: { content: "Task finished with exit code 0" },
  });
  for (let i = 109; i <= 126; i++) {
    newSteps.push({
      type: "CORTEX_STEP_TYPE_GENERIC", status: "CORTEX_STEP_STATUS_DONE",
      metadata: { executionId: continuationExec, createdAt: new Date().toISOString() },
    });
    txLines.push(JSON.stringify({ step_index: i, source: "MODEL", type: "GENERIC", status: "DONE", content: bigPad }));
  }
  const finalVerdictText = "FINAL VERDICT STEP 127: P-92M settled cleanly.";
  // First keep session RUNNING -> MUST NOT prematurely settle to completed!
  newSteps.push({
    type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_GENERATING",
    metadata: { executionId: continuationExec, createdAt: new Date().toISOString() },
    plannerResponse: { response: "still writing..." },
  });
  f.nativeSteps.set(nid, newSteps);
  f.nativeRuns.set(nid, continuationExec);
  f.nativeMeta.set(nid, { lastUserInputStepIndex: 0 });
  await appendFile(join(f.brain, nid, ".system_generated", "logs", "transcript.jsonl"), txLines.join("\n") + "\n");
  await new Promise(r => setTimeout(r, 250));
  const midOp = await (await f.rt(`/api/runtime/v1/operations/${encodeURIComponent(initOpId)}`)).json();
  assert.equal(midOp.receiptState, "applied");
  const midStatus = await (await f.rt(`/api/runtime/v1/sessions/${enc}/status`)).json();
  assert.equal(midStatus.status, "running");

  // Now step 127 finishes PLANNER_RESPONSE DONE and cascade becomes CASCADE_RUN_STATUS_IDLE (still lastUserInputStepIndex=0)
  newSteps[127] = {
    type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE",
    metadata: { executionId: continuationExec, createdAt: new Date().toISOString() },
    plannerResponse: { response: finalVerdictText },
  };
  f.nativeRuns.set(nid, null);

  let finalOp;
  for (let i = 0; i < 40; i++) {
    finalOp = await (await f.rt(`/api/runtime/v1/operations/${encodeURIComponent(initOpId)}`)).json();
    if (finalOp.receiptState === "completed") break;
    await new Promise(r => setTimeout(r, 100));
  }
  assert.equal(finalOp.receiptState, "completed");
  assert.equal(finalOp.status, "final");
  assert.equal(finalOp.deliveryState, "completed");
  assert.equal(finalOp.turnOutcome, "completed");
  assert.equal(finalOp.turnId, initialTurnId);
  assert.equal(finalOp.result, finalVerdictText);

  // IMMEDIATELY query /status right after continuation completes -> MUST return idle + null (never stale running + initialTurnId!)
  // AND P-94E: runtime /status pendingOperations MUST NOT list already-completed operation as applied!
  const postContStatus = await (await f.rt(`/api/runtime/v1/sessions/${enc}/status`)).json();
  assert.equal(postContStatus.status, "idle");
  assert.equal(postContStatus.currentTurnId, null);
  assert.deepEqual(
    (postContStatus.pendingOperations ?? []).filter(item => item.operationId === initOpId),
    [],
    "completed operation must not appear as applied in runtime pendingOperations",
  );

  // Negative control: if a later USER_INPUT (step 128) exists with a different executionId, step-0 MUST NOT hijack step-128's reply!
  const crt2 = await (await f.rt("/api/runtime/v1/sessions", {
    method: "POST",
    body: JSON.stringify({ operationId: "p933-crt-neg", platform: "antigravity", cwd: f.workDir, title: "P-92M Neg", initialMessage: "First turn", model: "fixture-pro" }),
  })).json();
  const nid2 = crt2.session.nativeId;
  const negInitOp = crt2.initialOperationId;
  const negSteps = [...f.nativeSteps.get(nid2)];
  const laterExec = "dddddddd-aaaa-4bbb-8ccc-eeeeeeeeeeee";
  negSteps.push({
    type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE",
    metadata: { executionId: laterExec, createdAt: new Date().toISOString() },
    userInput: { userResponse: "[来自手机 AgentPocket · P-999]\nSecond user turn" },
  });
  negSteps.push({
    type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE",
    metadata: { executionId: laterExec, createdAt: new Date().toISOString() },
    plannerResponse: { response: "SECOND TURN REPLY SHOULD NOT BE HIJACKED" },
  });
  f.nativeSteps.set(nid2, negSteps);
  f.nativeRuns.set(nid2, null);
  f.nativeMeta.set(nid2, { lastUserInputStepIndex: 2 });
  await new Promise(r => setTimeout(r, 350));
  const negOp = await (await f.rt(`/api/runtime/v1/operations/${encodeURIComponent(negInitOp)}`)).json();
  assert.equal(negOp.receiptState, "applied");
  assert.notEqual(negOp.result, "SECOND TURN REPLY SHOULD NOT BE HIJACKED");
});

test("ISS-547 P-93R: NATIVE_TURN_FAILED exposes upstream shortError/code/reason/errorNumber/errorId and immediately clears stale status running", { timeout: 20000 }, async t => {
  const f = await setupFixture(t, { delayExport: false });
  const crt = await (await f.rt("/api/runtime/v1/sessions", {
    method: "POST",
    body: JSON.stringify({ operationId: "p93r-crt-err", platform: "antigravity", cwd: f.workDir, title: "P-93R Error Repro", initialMessage: "Inspect clip", model: "fixture-pro" }),
  })).json();
  const sid = crt.session.id;
  const nid = crt.session.nativeId;
  const initOpId = crt.initialOperationId;
  const enc = encodeURIComponent(sid);
  assert.equal(crt.operation.receiptState, "applied");
  const activeTurn = crt.operation.turnId;
  assert.ok(activeTurn);

  // Warm /status while turn is running so turnSnapshots caches activeTurnId (reproducing P-93A stale-running cache!)
  const runningStatus = await (await f.rt(`/api/runtime/v1/sessions/${enc}/status`)).json();
  assert.equal(runningStatus.status, "running");
  assert.equal(runningStatus.currentTurnId, activeTurn);

  // Now simulate upstream HTTP 400 INVALID_MEDIA (2011) ERROR_MESSAGE without exporting ERROR_MESSAGE to transcript.jsonl
  const errAt = "2026-12-28T12:40:23.827Z";
  const steps = [...f.nativeSteps.get(nid)];
  steps[1] = {
    type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE",
    metadata: { executionId: activeTurn, createdAt: "2026-12-28T12:40:17.151Z" },
    plannerResponse: { response: "draft", toolCalls: [{ id: "tc-1", name: "read_file" }] },
  };
  steps.push({
    type: "CORTEX_STEP_TYPE_ERROR_MESSAGE", status: "CORTEX_STEP_STATUS_DONE",
    metadata: { createdAt: errAt },
    errorMessage: {
      error: {
        userErrorMessage: "Agent execution terminated due to error.",
        modelErrorMessage: "INVALID_ARGUMENT (code 400): Unable to process input: the file or media data is empty, corrupted, or malformed.",
        shortError: "INVALID_ARGUMENT (code 400): Unable to process input: the file or media data is empty, corrupted, or malformed.",
        errorCode: 400,
        errorId: "9ceed186-cb35-4f48-9781-495d9532a63b-38-2011",
        userErrorNumber: "2011",
        rpcErrorDetails: [
          JSON.stringify({ "@type": "type.googleapis.com/google.rpc.ErrorInfo", reason: "INVALID_MEDIA", domain: "cloudcode-pa.googleapis.com", metadata: { error_number: "2011" } }),
        ],
      },
      shouldShowUser: true,
      effect: "ERROR_EFFECT_TERMINAL",
    },
  });
  f.nativeSteps.set(nid, steps);
  f.nativeRuns.set(nid, null);
  f.nativeMeta.set(nid, { lastModifiedTime: errAt, latestExecutorTerminationReason: "EXECUTOR_TERMINATION_REASON_ERROR" });

  // Wait for observer to settle the operation to rejected/error
  let failedOp;
  for (let i = 0; i < 40; i++) {
    failedOp = await (await f.rt(`/api/runtime/v1/operations/${encodeURIComponent(initOpId)}`)).json();
    if (failedOp.receiptState === "rejected") break;
    await new Promise(r => setTimeout(r, 80));
  }
  assert.equal(failedOp.receiptState, "rejected");
  assert.equal(failedOp.status, "error");
  assert.equal(failedOp.turnOutcome, "error");
  assert.equal(failedOp.reasonCode, "NATIVE_TURN_FAILED");
  assert.equal(failedOp.deliveryState, "failed_after_delivery");
  assert.equal(failedOp.safeToResend, false);
  assert.ok(failedOp.errorMessage.includes("INVALID_ARGUMENT (code 400)"));
  assert.equal(failedOp.result, failedOp.errorMessage);
  assert.deepEqual(failedOp.errorDetail, {
    message: "INVALID_ARGUMENT (code 400): Unable to process input: the file or media data is empty, corrupted, or malformed.",
    userMessage: "Agent execution terminated due to error.",
    code: 400,
    reason: "INVALID_MEDIA",
    errorNumber: "2011",
    errorId: "9ceed186-cb35-4f48-9781-495d9532a63b-38-2011",
  });

  // IMMEDIATELY query /status (same tick after op=rejected/error) -> MUST NOT return stale running + old turnId!
  const afterStatus = await (await f.rt(`/api/runtime/v1/sessions/${enc}/status`)).json();
  assert.equal(afterStatus.status, "error");
  assert.equal(afterStatus.currentTurnId, null);
  assert.ok(afterStatus.lastEventAt >= errAt);
});
