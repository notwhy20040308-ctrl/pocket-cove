import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { once } from "node:events";
import { mkdir, mkdtemp, rm, utimes, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createGateway } from "../../../gateway/create-gateway.mjs";

const appKey = "iss228-test-key";
const threadA = "11111111-1111-4111-8111-111111111111";
const archivedThread = "22222222-2222-4222-8222-222222222222";
const at = (sec) => new Date(Date.UTC(2026, 11, 2, 0, 0, sec)).toISOString();
const jsonl = (rows) => rows.map((row) => JSON.stringify(row)).join("\n") + "\n";

async function openSse(url, headers) {
  const controller = new AbortController();
  const res = await fetch(url, { headers, signal: controller.signal });
  assert.equal(res.status, 200);
  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  const queue = [];

  async function nextEvent(predicate, timeoutMs = 4000) {
    const deadline = Date.now() + timeoutMs;
    while (true) {
      while (queue.length) {
        const frame = queue.shift();
        if (predicate(frame)) return frame;
      }
      const remaining = deadline - Date.now();
      if (remaining <= 0) throw new Error("Timed out waiting for SSE event");
      let timer;
      const chunk = await Promise.race([
        reader.read(),
        new Promise((_, reject) => {
          timer = setTimeout(() => reject(new Error("Timed out waiting for SSE chunk")), remaining);
          timer.unref?.();
        }),
      ]).finally(() => clearTimeout(timer));
      if (chunk.done) throw new Error("SSE stream closed unexpectedly");
      buffer += decoder.decode(chunk.value, { stream: true });
      for (;;) {
        const idx = buffer.indexOf("\n\n");
        if (idx < 0) break;
        const block = buffer.slice(0, idx);
        buffer = buffer.slice(idx + 2);
        let event = "message";
        let data = "";
        for (const line of block.split("\n")) {
          if (line.startsWith("event:")) event = line.slice(6).trim();
          else if (line.startsWith("data:")) data += line.slice(5).trim();
        }
        if (data) queue.push({ event, data: JSON.parse(data) });
      }
    }
  }

  return {
    nextEvent,
    close() {
      controller.abort();
      reader.cancel().catch(() => {});
    },
  };
}

async function setupFixture(t, { sessions = [], source = "vscode", activeRows } = {}) {
  const root = await mkdtemp(join(tmpdir(), "iss228-codex-readonly-"));
  t.after(() => rm(root, { recursive: true, force: true }).catch(() => {}));
  const codexHome = join(root, "codex");
  const sessionsDir = join(codexHome, "sessions");
  const archivedDir = join(codexHome, "archived_sessions");
  const stateDir = join(root, "state");
  await mkdir(sessionsDir, { recursive: true });
  await mkdir(archivedDir, { recursive: true });
  await mkdir(stateDir, { recursive: true });

  const activeLog = join(sessionsDir, threadA + ".jsonl");
  const archivedLog = join(archivedDir, archivedThread + ".jsonl");
  const baseRows = [
    { type: "session_meta", timestamp: at(1), payload: { id: threadA, cwd: root } },
    { type: "event_msg", timestamp: at(2), payload: { type: "task_started", turn_id: "turn-init" } },
    { type: "response_item", timestamp: at(3), payload: { type: "message", role: "user", id: "u1", content: [{ type: "input_text", text: "Hello" }] } },
    { type: "response_item", timestamp: at(4), payload: { type: "message", role: "assistant", phase: "final_answer", id: "a1", content: [{ type: "output_text", text: "Hi" }] } },
    { type: "event_msg", timestamp: at(5), payload: { type: "task_complete", turn_id: "turn-init" } },
  ];
  await writeFile(activeLog, jsonl(activeRows ?? baseRows));
  await writeFile(archivedLog, jsonl([
    { type: "session_meta", timestamp: at(1), payload: { id: archivedThread, cwd: root } },
    ...baseRows.slice(1),
  ]));

  const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  db.exec(`
    CREATE TABLE threads(
      id TEXT PRIMARY KEY,
      title TEXT,
      updated_at INTEGER,
      preview TEXT,
      rollout_path TEXT,
      archived INTEGER,
      cwd TEXT,
      model TEXT,
      source TEXT
    );
  `);
  const insert = db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?,?,?)");
  insert.run(threadA, "Cross Window", Math.floor(Date.parse(at(10)) / 1000), "Hi", activeLog, 0, root, "gpt-5", source);
  insert.run(archivedThread, "Archived Thread", Math.floor(Date.parse(at(9)) / 1000), "Hi", archivedLog, 1, root, "gpt-5", "vscode");
  db.close();

  const token = randomBytes(32).toString("hex");
  const controlFile = join(root, "bridge-ready.json");
  const tokenFile = join(root, "bridge.auth");
  await writeFile(tokenFile, token);

  const state = {
    ownerOnline: true,
    canResumeThread: true,
    threadStatus: "notLoaded",
    model: "gpt-5",
    reasoningEffort: "medium",
    calls: [],
    readInterceptor: null,
    resumeInterceptor: null,
    queueSeq: 0,
  };

  const bridge = createServer(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return res.writeHead(401).end();
    if (!state.ownerOnline) return res.writeHead(503).end(JSON.stringify({ error: "offline" }));
    if (req.url === "/status") {
      return res.end(JSON.stringify({
        initialized: true,
        canCheckModelWrite: true,
        canResumeThread: state.canResumeThread,
        canArchive: true,
        canInterrupt: true,
      }));
    }
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const { method, params } = JSON.parse(Buffer.concat(chunks));
    state.calls.push({ method, params });

    if (method === "thread/read") {
      if (state.readInterceptor) {
        const custom = await state.readInterceptor(params);
        if (custom === "FAIL") return res.writeHead(503).end(JSON.stringify({ error: "stale failure" }));
        if (custom) return res.end(JSON.stringify(custom));
      }
      return res.end(JSON.stringify({
        result: {
          thread: {
            id: params.threadId,
            model: state.model,
            modelProvider: "openai",
            reasoningEffort: state.reasoningEffort,
            status: { type: state.threadStatus },
          },
        },
      }));
    }
    if (method === "model/list") {
      return res.end(JSON.stringify({
        result: {
          data: [
            {
              model: "gpt-5",
              displayName: "GPT-5",
              defaultReasoningEffort: "medium",
              supportedReasoningEfforts: [{ reasoningEffort: "low" }, { reasoningEffort: "medium" }, { reasoningEffort: "high" }],
            },
            {
              model: "gpt-5.4",
              displayName: "GPT-5.4",
              defaultReasoningEffort: "medium",
              supportedReasoningEfforts: [{ reasoningEffort: "medium" }, { reasoningEffort: "high" }],
            },
          ],
        },
      }));
    }
    if (method === "thread/settings/compare-update") {
      if (!["idle", "active"].includes(state.threadStatus)) {
        return res.end(JSON.stringify({ error: { code: "MODEL_SETTINGS_CHANGED" } }));
      }
      if (params.expected && (params.expected.model !== state.model ||
          (params.expected.effort ?? null) !== (state.reasoningEffort ?? null) ||
          (params.expected.provider ?? null) !== "openai")) {
        return res.end(JSON.stringify({ error: { code: "MODEL_SETTINGS_CHANGED" } }));
      }
      state.model = params.model;
      state.reasoningEffort = params.effort;
      state.threadStatus = "idle";
      return res.end(JSON.stringify({
        result: {
          thread: {
            id: params.threadId,
            model: state.model,
            modelProvider: "openai",
            reasoningEffort: state.reasoningEffort,
            status: { type: "idle" },
          },
        },
      }));
    }
    if (method === "thread/resume") {
      if (state.resumeInterceptor) {
        const custom = await state.resumeInterceptor(params);
        if (custom) return res.end(JSON.stringify(custom));
      }
      state.threadStatus = "idle";
      return res.end(JSON.stringify({
        result: {
          thread: {
            id: params.threadId,
            model: state.model,
            modelProvider: "openai",
            reasoningEffort: state.reasoningEffort,
            status: { type: "idle" },
          },
        },
      }));
    }
    if (method === "thread/queue/add") {
      return res.end(JSON.stringify({
        result: { queuedSubmission: { id: "ticket-" + ++state.queueSeq } },
      }));
    }
    if (method === "thread/queue/start") {
      state.threadStatus = "active";
      return res.end(JSON.stringify({
        result: { turn: { id: "resumed-turn-" + state.queueSeq } },
      }));
    }
    res.writeHead(422).end(JSON.stringify({ error: { code: -32601, message: "unexpected " + method } }));
  }).listen(0, "127.0.0.1");
  await once(bridge, "listening");
  t.after(async () => {
    bridge.closeAllConnections();
    await new Promise((resolve) => bridge.close(resolve));
  });

  await writeFile(controlFile, JSON.stringify({
    port: bridge.address().port,
    pid: process.pid,
    nativePid: process.pid,
  }));

  const gateway = await createGateway({
    stateDir,
    codexHome,
    appKey,
    streamWindowMs: 50,
    antigravityBrain: join(root, "ag-brain"),
    codexNativeDesktop: { sessions, controlFile, tokenFile },
  });
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  t.after(async () => {
    gateway.server.closeAllConnections();
    gateway.runtimeServer.closeAllConnections();
    await gateway.close();
  });

  const baseURL = "http://127.0.0.1:" + gateway.server.address().port;
  const headers = { "X-Pocket-App-Key": appKey, Connection: "close" };
  const getJson = async (pathname) => {
    const res = await fetch(baseURL + pathname, { headers });
    return { status: res.status, body: await res.json() };
  };
  const patchJson = async (pathname, payload) => {
    const res = await fetch(baseURL + pathname, {
      method: "PATCH",
      headers: { ...headers, "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    });
    return { status: res.status, body: await res.json() };
  };

  const postJson = async (pathname, payload) => {
    const res = await fetch(baseURL + pathname, {
      method: "POST",
      headers: { ...headers, "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    });
    return { status: res.status, body: await res.json() };
  };

  return { baseURL, headers, state, activeLog, controlFile, getJson, patchJson, postJson };
}

test("ISS-228: cross-window notLoaded thread with canResumeThread stays writable without calling thread/resume on GET /status", async (t) => {
  const { state, getJson } = await setupFixture(t, { sessions: [] });
  state.threadStatus = "notLoaded";
  state.canResumeThread = true;

  const sessionKey = encodeURIComponent("codex:" + threadA);
  const statusRes = await getJson(`/api/agents/sessions/${sessionKey}/status`);
  assert.equal(statusRes.status, 200);
  assert.equal(statusRes.body.writable, true);
  assert.equal(statusRes.body.status, "idle");
  assert.equal(statusRes.body.sendModes.wait.available, true);
  assert.equal(statusRes.body.sendModes.immediate.available, true);
  assert.equal(statusRes.body.sendModes.immediate.target, "new_turn");
  assert.ok(statusRes.body.capabilities.includes("send"));

  const descRes = await getJson(`/api/agents/sessions/${sessionKey}`);
  assert.equal(descRes.status, 200);
  assert.equal(descRes.body.writable, true);

  // Read-only status/describe must NEVER invoke thread/resume.
  assert.equal(state.calls.some((call) => call.method === "thread/resume"), false);
});

test("ISS-228: stale in-flight readOwnerTurn cannot write back ownerOffline after modelSettings.write() invalidation", async (t) => {
  const { state, getJson, patchJson } = await setupFixture(t, { sessions: [threadA] });
  state.threadStatus = "idle";

  const sessionKey = encodeURIComponent("codex:" + threadA);
  const initialSettings = await getJson(`/api/agents/sessions/${sessionKey}/model-settings`);
  assert.equal(initialSettings.status, 200);
  assert.equal(initialSettings.body.writable, true);
  const rev = initialSettings.body.revision;

  // Trigger a slow in-flight readOwnerTurn that will fail AFTER modelSettings.write() finishes.
  const staleGate = Promise.withResolvers();
  const staleStarted = Promise.withResolvers();
  let interceptFirst = true;
  state.readInterceptor = async () => {
    if (!interceptFirst) return null;
    interceptFirst = false;
    staleStarted.resolve();
    await staleGate.promise;
    return "FAIL";
  };

  // Start GET /status -> triggers slow readOwnerTurn (times out after 200ms budget, stays in-flight).
  const firstStatusPromise = getJson(`/api/agents/sessions/${sessionKey}/status`);
  await staleStarted.promise;

  // Perform modelSettings.write() while the stale readOwnerTurn is still in-flight!
  const writeRes = await patchJson(`/api/agents/sessions/${sessionKey}/model-settings`, {
    modelId: "gpt-5.4",
    thinking: "high",
    revision: rev,
    operationId: "op-iss228-model-switch",
  });
  assert.equal(writeRes.status, 200);
  assert.equal(writeRes.body.current.modelId, "gpt-5.4");

  // Now release the stale readOwnerTurn to resolve as ownerOffline!
  staleGate.resolve();
  await firstStatusPromise;
  await new Promise((r) => setTimeout(r, 30));

  // Verify the subsequent GET /status is NOT poisoned by the stale ownerOffline result.
  const afterStatus = await getJson(`/api/agents/sessions/${sessionKey}/status`);
  assert.equal(afterStatus.status, 200);
  assert.equal(afterStatus.body.writable, true);
  assert.equal(afterStatus.body.sendModes.wait.available, true);
  assert.equal(afterStatus.body.sendModes.immediate.available, true);
  assert.equal(afterStatus.body.sendModes.immediate.target, "new_turn");
  assert.notEqual(afterStatus.body.sendModes.immediate.reasonCode, "OWNER_OFFLINE");
});

test("ISS-228: already-connected SSE stream emits updated writable and sendModes without any dummy message", async (t) => {
  const { baseURL, headers, state, getJson } = await setupFixture(t, { sessions: [] });
  // Start with owner offline -> session initially opens as read-only (writable: false).
  state.ownerOnline = false;

  const sessionKey = encodeURIComponent("codex:" + threadA);
  const initialPage = await getJson(`/api/agents/sessions/${sessionKey}/messages`);
  assert.equal(initialPage.status, 200);
  assert.equal(initialPage.body.session.writable, false);
  assert.equal(initialPage.body.session.sendModes.wait.available, false);
  assert.equal(initialPage.body.session.sendModes.wait.reasonCode, "READ_ONLY");

  const sse = await openSse(
    `${baseURL}/api/agents/sessions/${sessionKey}/stream?after=${encodeURIComponent(initialPage.body.latestEventId)}`,
    headers,
  );
  t.after(() => sse.close());

  const firstFrame = await sse.nextEvent((frame) => frame.event === "status");
  assert.equal(firstFrame.data.writable, false);
  assert.equal(firstFrame.data.sendModes.wait.available, false);
  assert.equal(firstFrame.data.sendModes.wait.reasonCode, "READ_ONLY");

  // Owner comes back online with thread in notLoaded (recoverable via canResumeThread) — NO dummy message sent!
  state.ownerOnline = true;
  state.threadStatus = "notLoaded";
  state.canResumeThread = true;

  const recoveredFrame = await sse.nextEvent((frame) => frame.event === "status" && frame.data.writable === true);
  assert.equal(recoveredFrame.data.writable, true);
  assert.equal(recoveredFrame.data.sendModes.wait.available, true);
  assert.equal(recoveredFrame.data.sendModes.immediate.available, true);
  assert.equal(recoveredFrame.data.sendModes.immediate.target, "new_turn");
  assert.ok(recoveredFrame.data.capabilities.includes("send"));
  assert.ok(recoveredFrame.data.capabilities.includes("steer"));
  assert.equal(state.calls.some((call) => call.method === "thread/resume"), false);
});

test("ISS-228: archived Codex session remains writable:false across status, messages, and SSE", async (t) => {
  const { baseURL, headers, state, getJson } = await setupFixture(t, { sessions: [archivedThread] });
  state.ownerOnline = true;
  state.threadStatus = "idle";
  state.canResumeThread = true;

  const archivedKey = encodeURIComponent("codex:" + archivedThread);
  const statusRes = await getJson(`/api/agents/sessions/${archivedKey}/status`);
  assert.equal(statusRes.status, 200);
  assert.equal(statusRes.body.writable, false);
  assert.equal(statusRes.body.sendModes.wait.available, false);
  assert.equal(statusRes.body.sendModes.wait.reasonCode, "READ_ONLY");
  assert.equal(statusRes.body.capabilities.includes("send"), false);

  const pageRes = await getJson(`/api/agents/sessions/${archivedKey}/messages`);
  assert.equal(pageRes.status, 200);
  assert.equal(pageRes.body.session.writable, false);
  assert.equal(pageRes.body.session.sendModes.wait.reasonCode, "READ_ONLY");

  const sse = await openSse(
    `${baseURL}/api/agents/sessions/${archivedKey}/stream?after=${encodeURIComponent(pageRes.body.latestEventId)}`,
    headers,
  );
  t.after(() => sse.close());
  const statusFrame = await sse.nextEvent((frame) => frame.event === "status");
  assert.equal(statusFrame.data.writable, false);
  assert.equal(statusFrame.data.sendModes.wait.available, false);
  assert.equal(statusFrame.data.sendModes.wait.reasonCode, "READ_ONLY");
});

test("notLoaded Codex thread exposes readable & writable model-settings without calling thread/resume on GET, and auto-resumes on PATCH", async (t) => {
  const { state, getJson, patchJson } = await setupFixture(t, { sessions: [] });
  state.threadStatus = "notLoaded";
  state.canResumeThread = true;

  const sessionKey = encodeURIComponent("codex:" + threadA);
  const initial = await getJson(`/api/agents/sessions/${sessionKey}/model-settings`);
  assert.equal(initial.status, 200);
  assert.equal(initial.body.availability, "available");
  assert.equal(initial.body.writable, true);
  assert.equal(initial.body.status, "notLoaded");
  assert.deepEqual(initial.body.current, { modelId: "gpt-5", thinking: "medium" });
  assert.equal(initial.body.options.length, 2);
  assert.deepEqual(initial.body.controls, { model: "select", thinking: "select" });
  // GET must NEVER eagerly resume a notLoaded thread.
  assert.equal(state.calls.some((call) => call.method === "thread/resume"), false);

  // PATCH auto-resumes the notLoaded thread, verifies revision, and updates model settings.
  const updated = await patchJson(`/api/agents/sessions/${sessionKey}/model-settings`, {
    modelId: "gpt-5.4",
    thinking: "high",
    revision: initial.body.revision,
    operationId: "op-notloaded-model-switch-1",
  });
  assert.equal(updated.status, 200);
  assert.equal(updated.body.writable, true);
  assert.equal(updated.body.status, "idle");
  assert.deepEqual(updated.body.current, { modelId: "gpt-5.4", thinking: "high" });
  const writeSeq = state.calls.filter((c) => ["thread/resume", "thread/settings/compare-update"].includes(c.method)).map((c) => c.method);
  assert.deepEqual(writeSeq, ["thread/resume", "thread/settings/compare-update"]);

  // Warm-cached idle thread that unloads to notLoaded before PATCH also auto-resumes and succeeds cleanly.
  state.calls.length = 0;
  state.threadStatus = "notLoaded";
  const second = await patchJson(`/api/agents/sessions/${sessionKey}/model-settings`, {
    modelId: "gpt-5",
    thinking: "low",
    revision: updated.body.revision,
    operationId: "op-notloaded-model-switch-2",
  });
  assert.equal(second.status, 200);
  assert.deepEqual(second.body.current, { modelId: "gpt-5", thinking: "low" });
  const raceSeq = state.calls.filter((c) => ["thread/resume", "thread/settings/compare-update"].includes(c.method)).map((c) => c.method);
  assert.deepEqual(raceSeq, ["thread/settings/compare-update", "thread/resume", "thread/settings/compare-update"]);

  // When bridge lacks canResumeThread, notLoaded still displays current model and catalog in read-only mode.
  state.calls.length = 0;
  state.threadStatus = "notLoaded";
  state.canResumeThread = false;
  const readOnly = await getJson(`/api/agents/sessions/${sessionKey}/model-settings`);
  assert.equal(readOnly.status, 200);
  assert.equal(readOnly.body.availability, "available");
  assert.equal(readOnly.body.writable, false);
  assert.deepEqual(readOnly.body.current, { modelId: "gpt-5", thinking: "low" });
  assert.equal(readOnly.body.options.length, 2);
  assert.deepEqual(readOnly.body.controls, { model: "read_only", thinking: "read_only" });
  assert.equal(state.calls.some((call) => call.method === "thread/resume"), false);
});

test("PATCH /model-settings on notLoaded rejects with 409 MODEL_SETTINGS_CHANGED if model drifted during thread/resume", async (t) => {
  const { state, getJson, patchJson } = await setupFixture(t, { sessions: [] });
  state.threadStatus = "notLoaded";
  state.canResumeThread = true;

  const sessionKey = encodeURIComponent("codex:" + threadA);
  const initial = await getJson(`/api/agents/sessions/${sessionKey}/model-settings`);
  assert.equal(initial.status, 200);
  assert.equal(initial.body.writable, true);

  state.resumeInterceptor = async () => {
    state.threadStatus = "idle";
    state.model = "gpt-5.4";
    state.reasoningEffort = "high";
    return {
      result: {
        thread: {
          id: threadA,
          model: state.model,
          modelProvider: "openai",
          reasoningEffort: state.reasoningEffort,
          status: { type: "idle" },
        },
      },
    };
  };

  const res = await patchJson(`/api/agents/sessions/${sessionKey}/model-settings`, {
    modelId: "gpt-5.4",
    thinking: "medium",
    revision: initial.body.revision,
    operationId: "op-notloaded-drift",
  });
  assert.equal(res.status, 409);
  assert.equal(res.body.code ?? res.body.error, "MODEL_SETTINGS_CHANGED");
  assert.equal(state.calls.some((c) => c.method === "thread/settings/compare-update"), false);
});

test("app-server restart mid-turn converges orphaned desktop rollout to idle, clears zombie progress, and unblocks queue/immediate sends", async (t) => {
  const crashedAt = new Date(Date.now() - 60_000);
  const crashedIso = crashedAt.toISOString();
  const crashedRows = [
    { type: "session_meta", timestamp: crashedIso, payload: { id: threadA, cwd: tmpdir() } },
    { type: "event_msg", timestamp: crashedIso, payload: { type: "task_started", turn_id: "turn-crashed-mid-tool" } },
    { type: "response_item", timestamp: crashedIso, payload: { type: "message", role: "user", id: "u-crash", content: [{ type: "input_text", text: "Run build" }] } },
    { type: "response_item", timestamp: crashedIso, payload: { type: "custom_tool_call", call_id: "call-orphan-1", name: "exec_command", input: JSON.stringify({ cmd: "npm test" }) } },
  ];
  const { state, activeLog, controlFile, getJson, postJson } = await setupFixture(t, {
    sessions: [],
    source: "vscode",
    activeRows: crashedRows,
  });
  // Ensure deterministic mtime ordering: rollout stopped 60s ago, bridge restarted 5s ago.
  const bridgeRestartedAt = new Date(Date.now() - 5_000);
  await utimes(activeLog, crashedAt, crashedAt);
  await utimes(controlFile, bridgeRestartedAt, bridgeRestartedAt);
  state.threadStatus = "notLoaded";
  state.canResumeThread = true;

  const sessionKey = encodeURIComponent("codex:" + threadA);
  const statusRes = await getJson(`/api/agents/sessions/${sessionKey}/status`);
  assert.equal(statusRes.status, 200);
  assert.equal(statusRes.body.status, "idle");
  assert.equal(statusRes.body.currentTurnId, null);
  assert.equal(statusRes.body.writable, true);
  assert.equal(statusRes.body.sendModes.wait.available, true);
  assert.equal(statusRes.body.sendModes.immediate.available, true);
  assert.equal(statusRes.body.sendModes.immediate.target, "new_turn");

  const pageRes = await getJson(`/api/agents/sessions/${sessionKey}/messages`);
  assert.equal(pageRes.status, 200);
  assert.equal(pageRes.body.session.status, "idle");
  assert.equal(pageRes.body.session.currentTurnId, null);
  assert.equal(pageRes.body.progress, undefined);

  // Sending a queued message succeeds immediately without WAITING_FOR_ACTIVE_TURN or TURN_CHANGED deadlock.
  const sent = await postJson(`/api/agents/sessions/${sessionKey}/messages`, {
    operationId: "op-wake-after-restart",
    mode: "queue",
    text: "Resume work after app-server restart",
  });
  assert.equal(sent.status, 202);
  assert.equal(sent.body.receiptState === "applied" || sent.body.receiptState === "queued" || sent.body.receiptState === "accepted", true);
  assert.equal(state.calls.some((c) => c.method === "thread/resume"), true);
  assert.equal(state.calls.some((c) => c.method === "thread/queue/add"), true);
});

test("live CLI rollout stays running when desktop reports notLoaded, while desktop-loaded idle thread converges to idle", async (t) => {
  const recentAt = new Date(Date.now() - 2_000);
  const recentIso = recentAt.toISOString();
  const runningRows = [
    { type: "session_meta", timestamp: recentIso, payload: { id: threadA, cwd: tmpdir() } },
    { type: "event_msg", timestamp: recentIso, payload: { type: "task_started", turn_id: "turn-cli-active" } },
    { type: "response_item", timestamp: recentIso, payload: { type: "custom_tool_call", call_id: "call-cli-1", name: "exec_command", input: JSON.stringify({ cmd: "sleep 30" }) } },
  ];

  // Counterexample 1: source="cli" must NEVER be marked idle just because desktop bridge restarted or reports notLoaded.
  const cliFixture = await setupFixture(t, { sessions: [], source: "cli", activeRows: runningRows });
  const olderRollout = new Date(Date.now() - 30_000);
  const newerBridge = new Date(Date.now() - 2_000);
  await utimes(cliFixture.activeLog, olderRollout, olderRollout);
  await utimes(cliFixture.controlFile, newerBridge, newerBridge);
  cliFixture.state.threadStatus = "notLoaded";
  cliFixture.state.canResumeThread = true;

  const sessionKey = encodeURIComponent("codex:" + threadA);
  const cliStatus = await cliFixture.getJson(`/api/agents/sessions/${sessionKey}/status`);
  assert.equal(cliStatus.status, 200);
  assert.equal(cliStatus.body.status, "running");
  assert.equal(cliStatus.body.currentTurnId, "turn-cli-active");

  // Counterexample 2: source="vscode" rollout written AFTER bridge startup stays running if bridge says notLoaded,
  // but converges immediately to idle once desktop loads it and explicitly reports status="idle".
  const desktopFixture = await setupFixture(t, { sessions: [], source: "vscode", activeRows: runningRows });
  const olderBridge = new Date(Date.now() - 60_000);
  await utimes(desktopFixture.controlFile, olderBridge, olderBridge);
  await utimes(desktopFixture.activeLog, recentAt, recentAt);
  desktopFixture.state.threadStatus = "notLoaded";
  desktopFixture.state.canResumeThread = true;

  const stillRunning = await desktopFixture.getJson(`/api/agents/sessions/${sessionKey}/status`);
  assert.equal(stillRunning.status, 200);
  assert.equal(stillRunning.body.status, "running");
  assert.equal(stillRunning.body.currentTurnId, "turn-cli-active");

  desktopFixture.state.threadStatus = "idle";
  // Wait for 1.5s non-lightweight owner check TTL to expire or check via fresh describe/status.
  await new Promise((r) => setTimeout(r, 1600));
  const convergedIdle = await desktopFixture.getJson(`/api/agents/sessions/${sessionKey}/status`);
  assert.equal(convergedIdle.status, 200);
  assert.equal(convergedIdle.body.status, "idle");
  assert.equal(convergedIdle.body.currentTurnId, null);
});
