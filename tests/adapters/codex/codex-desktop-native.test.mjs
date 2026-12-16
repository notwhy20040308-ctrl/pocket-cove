import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
import { EventEmitter, once } from "node:events";
import { createInterface } from "node:readline";
import { mkdir, mkdtemp, readFile, realpath, rm, symlink, unlink, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import { gunzipSync } from "node:zlib";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { codexSessionCommands } from "../../../gateway/adapters/codex/session-commands.mjs";
import { codexRpc } from "../../../gateway/adapters/codex/rpc.mjs";
import { createGateway } from "../../../gateway/create-gateway.mjs";
import { codexDesktop } from "../../../gateway/adapters/codex/desktop.mjs";
import { desktopControl } from "../../../gateway/adapters/codex/native-control.mjs";

const codexExe = process.env.POCKET_NATIVE_CODEX;
const evidence = process.env.AGENT_POCKET_EVIDENCE;

test("a missing Codex desktop marker retains the last authenticated local control across gateway restart", async (t) => {
  const base = evidence ?? tmpdir();
  await mkdir(base, { recursive: true });
  const root = await mkdtemp(join(base, "desktop-marker-"));
  const controlFile = join(root, "control.json");
  const tokenFile = join(root, "auth");
  const token = randomBytes(32).toString("hex");
  const received = [];
  const server = createServer(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return res.writeHead(401).end();
    if (req.url === "/status") return res.end(JSON.stringify({ initialized: true }));
    const parts = [];
    for await (const body of req) parts.push(body);
    received.push(JSON.parse(Buffer.concat(parts)));
    res.end(JSON.stringify({ result: { owner: "desktop" } }));
  }).listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => { server.closeAllConnections(); server.close(); });
  await writeFile(tokenFile, token);
  const native = desktopControl({ controlFile, tokenFile });
  await assert.rejects(native.status(), { code: "ENOENT" });
  await writeFile(controlFile, JSON.stringify({ port: server.address().port, pid: process.pid, nativePid: process.pid }));
  assert.equal((await native.status()).initialized, true);
  await unlink(controlFile);
  assert.equal((await native.call("thread/read", { threadId: "owned" })).owner, "desktop");

  const restarted = desktopControl({ controlFile, tokenFile });
  assert.equal((await restarted.status()).initialized, true);
  assert.equal((await restarted.call("thread/queue/add", { threadId: "owned" })).owner, "desktop");
  assert.deepEqual(received.map(({ method }) => method), ["thread/read", "thread/queue/add"]);

  await writeFile(tokenFile, "0".repeat(64));
  await assert.rejects(restarted.call("thread/queue/add", { threadId: "owned" }), /HTTP 401/);
  assert.equal(received.length, 2);
});

test("Codex desktop bridge steers the previous window after the desktop selects another chat",
  { skip: !codexExe || !evidence, timeout: 45000 }, async (t) => {
    await mkdir(evidence, { recursive: true });
    const root = await mkdtemp(join(evidence, "native-"));
    const codexHome = join(root, "home");
    const tokenFile = join(root, "auth");
    await mkdir(codexHome);
    const requests = [];
    const skillDir = join(codexHome, "skills", "catalog-test");
    await mkdir(skillDir, { recursive: true });
    await writeFile(join(skillDir, "SKILL.md"), "---\nname: catalog-test\ndescription: Catalog fixture\n---\nNative skill fixture body.");
    const imageInputs = [];
    let wrotePartial = false;
    let releasePartial;
    const partialGate = new Promise(resolve => { releasePartial = resolve; });
    const firstSeen = Promise.withResolvers();
    t.after(firstSeen.resolve);
    t.after(() => releasePartial());
    const steerInputs = [];
  const preserve = [];
    const stamps = {};
    let releaseOriginal;
    const originalTurn = new Promise((resolve) => { releaseOriginal = resolve; });
    t.after(() => releaseOriginal());
    const provider = createServer(async (req, res) => {
      if (!req.url.endsWith("/responses")) return res.writeHead(404).end();
      const chunks = [];
      for await (const chunk of req) chunks.push(chunk);
      const raw = Buffer.concat(chunks);
      const request = JSON.parse(req.headers["content-encoding"] === "gzip" ? gunzipSync(raw) : raw);
      requests.push({ model: request.model, effort: request.reasoning?.effort });
    const user = request.input?.findLast((item) => item.role === "user");
    const lastInput = JSON.stringify(user ?? {});
    imageInputs.push({ hasImage: user?.content?.some(part => part.type === "input_image" && part.image_url?.startsWith("data:image/")) === true,
      hasPathPrompt: user?.content?.some(part => part.type === "input_text" && part.text?.includes("mobile-vision.png")) === true });
    steerInputs.push(lastInput.includes("Use the revised heading"));
    preserve.push((request.input ?? []).some((item) => item.role === "assistant" &&
      JSON.stringify(item.content ?? []).includes("Mobile first portion. Then complete.")) ||
      (JSON.stringify(request.input).includes("Mobile first portion.")));
      const index = requests.length;
      const info = { id: "resp-" + index, object: "response", status: "in_progress", model: request.model, output: [] };
      const output = { id: "msg-" + index, type: "message", role: "assistant", status: "in_progress", content: [] };
      const revised = steerInputs.at(-1);
    const queued = lastInput.includes("Wait for the next turn");
    const reply = queued ? "Queue consumed on the next turn." : revised ? "Revised heading applied."
      : index === 1 ? "Initial readiness." : "Mobile first portion. Then complete.";
      res.writeHead(200, { "content-type": "text/event-stream" });
      const event = (type, data) => res.write("event: " + type + "\ndata: " + JSON.stringify({ type, ...data }) + "\n\n");
      event("response.created", { response: info });
      if (index === 2) {
        const search = { id: "ws-2", type: "web_search_call", status: "in_progress", action: { type: "search", query: "fixture" } };
        event("response.output_item.added", { output_index: 1, item: search });
        await delay(300);
        event("response.output_item.done", { output_index: 1, item: { ...search, status: "completed" } });
      }
      event("response.output_item.added", { output_index: 0, item: output });
    if (revised || queued) {
        event("response.output_text.delta", { item_id: output.id, output_index: 0, content_index: 0, delta: reply });
      } else if (index > 1) {
        event("response.output_text.delta", { item_id: output.id, output_index: 0, content_index: 0, delta: "Mobile first " });
        if (index === 2) await firstSeen.promise;
        event("response.output_text.delta", { item_id: output.id, output_index: 0, content_index: 0, delta: "portion. " });
        wrotePartial = true;
        if (index === 2) await partialGate;
        await delay(600);
        event("response.output_text.delta", { item_id: output.id, output_index: 0, content_index: 0, delta: "Then complete." });
      if (index === 2) await delay(300);
      }
      const completed = { ...output, status: "completed", content: [{ type: "output_text", text: reply, annotations: [] }] };
      event("response.output_item.done", { output_index: 0, item: completed });
    if (index === 2) await originalTurn;
      if (index > 1) stamps.providerEnd = Date.now();
      event("response.completed", { response: { ...info, status: "completed", output: [completed],
        usage: { input_tokens: 15, output_tokens: 5, total_tokens: 20 } } });
      res.end();
    }).listen(0, "127.0.0.1");
    await once(provider, "listening");
    t.after(() => { provider.closeAllConnections(); provider.close(); });
    await writeFile(join(codexHome, "config.toml"), [
      'model_provider = "pocket_test"', 'approval_policy = "never"', 'sandbox_mode = "read-only"',
      "[model_providers.pocket_test]", 'name = "Local wire fixture"',
      'base_url = "http://127.0.0.1:' + provider.address().port + '/v1"',
      'wire_api = "responses"', "request_max_retries = 0", "stream_max_retries = 0",
    ].join("\n"));
    await writeFile(tokenFile, randomBytes(32).toString("hex"));
    const config = { appKey: randomBytes(24).toString("hex"), stateDir: join(root, "gateway"),
      codexExe, codexHome, codexServerCwd: root, antigravityBrain: root,
      lumiBaseUrl: "http://127.0.0.1:1", lumiDatabase: join(root, "disabled"), fridgeBaseUrl: "http://127.0.0.1:1" };
    {
      const bridgeEnv = { POCKET_PROBE_ROOT: root, POCKET_PROBE_CODEX: codexExe, POCKET_PROBE_MODE: "isolated",
        POCKET_PROBE_TOKEN: (await readFile(tokenFile, "utf8")).trim(), NO_PROXY: "127.0.0.1,localhost", no_proxy: "127.0.0.1,localhost" };
      const before = Object.fromEntries(Object.keys(bridgeEnv).map(key => [key, process.env[key]]));
      Object.assign(process.env, bridgeEnv);
      t.after(() => {
        for (const [key, value] of Object.entries(before)) {
          if (value === undefined) delete process.env[key];
          else process.env[key] = value;
        }
      });
    }
    const owner = codexRpc({ ...config, codexManagedInstance: true, codexExe: process.execPath,
      codexCliArgs: [join(import.meta.dirname, "../../../gateway/tools/codex-desktop-control/stdio-bridge.mjs")] });
    const otherOwner = codexRpc({ ...config, codexManagedInstance: true });
    t.after(() => otherOwner.close());
    const nativeEvents = [];
    owner.subscribe((method, detail) => {
      if (method === "error") nativeEvents.push([method, detail.error]);
      else if (method === "turn/completed") nativeEvents.push([method, detail.turn?.status, detail.turn?.id]);
    });
    t.after(() => owner.close());
    const { data } = await owner.call("model/list", { limit: 64 });
    const [first, next] = data.filter((m) => !m.hidden && m.supportedReasoningEfforts?.length > 1);
    const { thread } = await owner.call("thread/start", { cwd: root, model: first.model, excludeTurns: true });
    await owner.call("turn/start", { threadId: thread.id, input: [{ type: "text", text: "Ready check", text_elements: [] }] });
    for (let i = 0; ; i++) {
      const r = await owner.call("thread/read", { threadId: thread.id });
      if (r.thread.status.type === "idle" && requests.length === 1) break;
      assert(i < 60, JSON.stringify({ state: r.thread.status.type, requests, nativeEvents }));
      await delay(100);
    }
    {
      const controlFile = join(root, "bridge-ready.json");
      assert.equal((await desktopControl({ controlFile, tokenFile }).status()).initialized, true);
      config.codexNativeDesktop = { controlFile, tokenFile, sessions: [] };
    }
    const gateway = await createGateway(config);
    gateway.server.listen(0, "127.0.0.1");
    await once(gateway.server, "listening");
    t.after(() => gateway.close());
    const base = "http://127.0.0.1:" + gateway.server.address().port + "/api/agents/sessions/" + encodeURIComponent("codex:" + thread.id);
    const headers = { "x-pocket-app-key": config.appKey };
    const get = (path, init) => fetch(base + path, { ...init, headers: { ...headers, ...init?.headers } });
    const uploaded = await fetch(base.split("/api/agents/")[0] + "/api/attachments", { method: "POST",
      headers: { ...headers, "content-type": "image/png", "x-attachment-name": "mobile-vision.png",
        "x-attachment-session": "codex:" + thread.id },
      body: Buffer.from("iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", "base64"),
    });
    assert.equal(uploaded.status, 201);
    const { attachment } = await uploaded.json();
    const before = await (await get("/model-settings")).json();
    assert.equal(before.current.modelId, first.model);
    assert.equal(before.writeConsistency, "value_checked");
    const desktopControlFixture = desktopControl(config.codexNativeDesktop);
    assert.equal((await desktopControlFixture.status()).canCheckModelWrite, true);
    await assert.rejects(desktopControlFixture.call("thread/settings/compare-update", {
      threadId: thread.id, model: next.model, effort: next.supportedReasoningEfforts[0].reasoningEffort,
      expected: { model: "outdated", effort: before.current.thinking, provider: before.provider },
    }), { code: "MODEL_SETTINGS_CHANGED" });
    assert.equal((await owner.call("thread/read", { threadId: thread.id })).thread.model, first.model);
    const wanted = { revision: before.revision, modelId: next.model, thinking: next.supportedReasoningEfforts[0].reasoningEffort };
    const patch = () => get("/model-settings", { method: "PATCH", headers: { "content-type": "application/json" }, body: JSON.stringify(wanted) });
    const saved = await patch();
    assert.equal(saved.status, 200, JSON.stringify(await saved.clone().json()));
    const readback = await saved.json();
    assert.deepEqual(readback.current, { modelId: wanted.modelId, thinking: wanted.thinking });
    assert.equal((await patch()).status, 409);
    const closeStream = new AbortController();
    const stream = await get("/stream", { signal: closeStream.signal });
    assert.equal(stream.status, 200);
    const frames = [];
    const receiving = (async () => {
      let pending = "";
      for await (const piece of stream.body.pipeThrough(new TextDecoderStream())) {
        pending += piece;
        let end;
        while ((end = pending.indexOf("\n\n")) >= 0) {
          const frame = pending.slice(0, end);
          pending = pending.slice(end + 2);
          const event = /^event: (.*)$/m.exec(frame)?.[1];
          const json = /^data: (.*)$/m.exec(frame)?.[1];
          if (event && json) frames.push({ event, ...JSON.parse(json), receivedAt: Date.now() });
        }
      }
    })().catch(() => {});
    t.after(() => closeStream.abort());
    await delay(650);
    const idleImmediate = (await (await get("/messages")).json()).session.sendModes.immediate;
    assert.equal(idleImmediate.target, "new_turn");
    assert.equal(idleImmediate.available, true);
    assert.equal(idleImmediate.expectedTurnId, undefined);
    assert.equal(frames.find(frame => frame.event === "status")?.sendModes.immediate.target, idleImmediate.target);
    const sendNextTurn = (operationId) => get("/messages", { method: "POST", headers: { "content-type": "application/json" },
      body: JSON.stringify({ operationId, mode: "steer", text: "Verify selected model and effort", attachments: [attachment.id] }) });
    const send = await sendNextTurn("native-next-turn");
    assert.equal(send.status, 202, JSON.stringify(await send.clone().json()));
    const firstReceipt = await send.json();
    {
      assert.ok(["queued", "applied"].includes(firstReceipt.receiptState), JSON.stringify(firstReceipt));
      assert.ok(firstReceipt.admissionId);
      assert.equal(firstReceipt.requestedMode, "steer");
      const repeated = await (await sendNextTurn("native-next-turn")).json();
      assert.equal(repeated.reference, firstReceipt.reference);
      assert.equal(repeated.admissionId, firstReceipt.admissionId);
    }
    let active;
    for (let i = 0; i < 35 && !active; i++) {
      active = frames.find((frame) => frame.event === "status" && frame.steerAvailable && frame.currentTurnId);
      if (!active) await delay(100);
    }
    assert(active?.currentTurnId, "the log stream reports the current round and verifies native steering");
    {
      let confirmed = firstReceipt;
      for (let i = 0; i < 30 && confirmed.receiptState === "queued"; i++) {
        await delay(100);
        confirmed = await (await fetch(new URL("/api/operations/native-next-turn", base), { headers })).json();
      }
      assert.equal(confirmed.receiptState, "applied", JSON.stringify(confirmed));
      assert.equal(confirmed.turnId, active.currentTurnId);
      const stale = await sendNextTurn("stale-idle");
      assert.equal(stale.status, 409);
      assert.equal((await stale.json()).error, "TURN_CHANGED");
    }

    const admitted = await desktopControlFixture.call("thread/queue/add", { threadId: thread.id,
      clientUserMessageId: "iss030-withdraw-real-ticket", input: [{ type: "text", text: "Withdraw this test input", text_elements: [] }] });
    const deletion = { threadId: thread.id, queuedSubmissionId: admitted.queuedSubmission.id };
    assert.equal((await desktopControlFixture.call("thread/queue/delete", deletion)).deleted, true);
    const remaining = await owner.call("thread/queue/list", { threadId: thread.id });
    assert.ok(!remaining.data.some(item => item.id === deletion.queuedSubmissionId));
    await writeFile(join(root, "idle-start-ticket-withdrawal.json"), JSON.stringify({ deleted: true, queued: remaining.data.length }));

    const unowned = await createGateway({ ...config, stateDir: join(root, "unowned-gateway"),
      codexNativeDesktop: undefined });
    unowned.server.listen(0, "127.0.0.1");
    await once(unowned.server, "listening");
    t.after(() => unowned.close());
    const observation = "http://127.0.0.1:" + unowned.server.address().port +
      "/api/agents/sessions/" + encodeURIComponent("codex:" + thread.id);
    const otherStatus = async () => (await otherOwner.call("thread/read", {
      threadId: thread.id, includeTurns: false
    })).thread.status.type;
    assert.equal(await otherStatus(), "notLoaded");
    const observed = await (await fetch(observation + "/messages", { headers })).json();
    assert.equal(observed.progress.turnId, active.currentTurnId);
    assert(!observed.session.capabilities.includes("steer"));
    async function observeAgain(after) {
      const signal = AbortSignal.timeout(3000);
      const response = await fetch(observation + "/stream", { headers: { ...headers, "Last-Event-ID": after }, signal });
      assert.equal(response.status, 200);
      const events = response.body.pipeThrough(new TextDecoderStream()).getReader();
      try {
        let frames = "";
        while (!frames.includes('"steerAvailable":false')) {
          const chunk = await events.read();
          assert(!chunk.done);
          frames += chunk.value;
        }
        assert(frames.includes("event: progress"));
        assert(frames.includes(JSON.stringify(active.currentTurnId)));
        assert.equal(await otherStatus(), "notLoaded", "the observing App Server must never take the thread");
      } finally { await events.cancel(); }
    }
    await observeAgain(observed.latestEventId);
    await observeAgain(observed.latestEventId);
    assert.equal((await owner.call("thread/read", { threadId: thread.id, includeTurns: false })).thread.status.type, "active");
    const prefix = "Mobile first portion. ";
    for (let i = 0; i < 40 && !frames.some(f => f.text === "Mobile first "); i++) await delay(80);
    const firstBody = frames.find(f => f.event === "message" && f.role === "assistant" && f.status === "streaming" && f.text === "Mobile first ");
    assert.ok(firstBody, "the phone receives the provider's exact first body while completion is blocked");
    assert.equal(firstBody.turnId, active.currentTurnId);
    stamps.firstBody = firstBody.receivedAt;
    firstSeen.resolve();
    for (let i = 0; i < 40 && !frames.some(f => f.id === firstBody.id && f.event === "delta"); i++) await delay(80);
    const suffix = frames.find(f => f.id === firstBody.id && f.event === "delta");
    assert.equal(firstBody.text + suffix?.append, prefix);
    stamps.secondBody = suffix.receivedAt;
    {
      const selected = (await owner.call("thread/start", { cwd: root, model: first.model })).thread;
      const before = (await owner.call("thread/read", { threadId: thread.id })).thread.status;
      const answer = await owner.call("thread/unsubscribe", { threadId: thread.id });
      await owner.call("thread/read", { threadId: selected.id });
      await delay(350);
      const after = (await owner.call("thread/read", { threadId: thread.id })).thread.status;
      const loaded = (await owner.call("thread/loaded/list", { limit: 64 })).data;
      const fromPhone = (await (await get("/messages")).json()).session.sendModes.immediate;
      await writeFile(join(root, "background-readback.json"), JSON.stringify({
        selected: selected.id, target: thread.id, activeTurn: active.currentTurnId, before, answer, after, loaded,
        phone: fromPhone,
      }, null, 2));
      assert.equal(fromPhone.available, true, JSON.stringify({ before, answer, after, fromPhone }));
    }
    closeStream.abort();
    await receiving;
    const page = await (await get("/messages")).json();
    assert(page.session.capabilities.includes("steer"));
    const reconnect = new AbortController();
    t.after(() => reconnect.abort());
    const late = await get("/stream", { signal: reconnect.signal });
    assert.equal(late.status, 200);
    const reader = late.body.pipeThrough(new TextDecoderStream()).getReader();
    let lateFrames = "";
    while (!lateFrames.includes('"steerAvailable":true')) {
      const next = await Promise.race([reader.read(), delay(3500).then(() => ({ done: true }))]);
      assert(!next.done, "a phone opening mid-turn must recover the active native turn");
      lateFrames += next.value;
    }
    assert(lateFrames.includes(JSON.stringify(active.currentTurnId)));
    while (!lateFrames.includes(prefix)) {
      const next = await Promise.race([reader.read(), delay(3500).then(() => ({ done: true }))]);
      assert(!next.done, "reconnecting mid-turn must restore the native prefix");
      lateFrames += next.value;
    }
    assert(lateFrames.includes(JSON.stringify(firstBody.id)));
    const enqueue = () => get("/messages", {
      method: "POST", headers: { "content-type": "application/json" },
      body: JSON.stringify({ operationId: "native-queued-followup", mode: "queue", text: "Wait for the next turn", attachments: [attachment.id] }),
    });
    const queued = await (await enqueue()).json();
    assert.equal(queued.requestedMode, "queue");
    assert.equal(queued.receiptState, "queued");
    assert.equal((await (await enqueue()).json()).reference, queued.reference);
    const { data: pending } = await owner.call("thread/queue/list", { threadId: thread.id });
    const pendingInput = pending.filter((entry) => JSON.stringify(entry.input).includes("Wait for the next turn"));
    assert.equal(pendingInput.length, 1);
    assert(pendingInput[0].input.some((part) => ["localImage", "image"].includes(part.type)),
      JSON.stringify(pendingInput[0].input.map(part => ({ type: part.type, keys: Object.keys(part) }))));
    assert.equal(requests.length, 2, "the native queue accepts input without starting a model request during the original turn");
    assert.equal(wrotePartial, true);
    const steer = (operationId, expectedTurnId) => get("/messages", {
      method: "POST", headers: { "content-type": "application/json" },
      body: JSON.stringify({ operationId, mode: "steer", expectedTurnId, text: "Use the revised heading", attachments: [attachment.id] }),
    });
    const refused = await steer("wrong-round", "old-round");
    assert.equal(refused.status, 409);
    assert.equal((await refused.json()).reasonCode, "TURN_CHANGED");
    const inserted = await steer("native-steer", active.currentTurnId);
    assert.equal(inserted.status, 202, JSON.stringify(await inserted.clone().json()));
    const accepted = await inserted.json();
    assert.equal(accepted.receiptState, "applied");
    assert.equal(accepted.requestedMode, "steer");
    assert.equal(accepted.nativeRef, active.currentTurnId);
    assert.equal((await (await steer("native-steer", active.currentTurnId)).json()).messageId, accepted.messageId);
    stamps.releasedProvider = Date.now();
    { releasePartial(); releaseOriginal(); }
    for (let i = 0; i < 40 && !steerInputs.some(Boolean); i++) await delay(100);
    assert(preserve[steerInputs.indexOf(true)], "the next model request sees the old reply as well as the same-turn input");
    releaseOriginal();
    const queueCompleted = async () => {
      {
        const { data } = await owner.call("thread/turns/list", { threadId: thread.id, limit: 6, sortDirection: "desc", itemsView: "notLoaded" });
        const original = data.findIndex(turn => turn.status === "completed" && turn.id === active.currentTurnId);
        return original > 0 && data[0].status === "completed";
      }
      const original = nativeEvents.findIndex(([, state, turnId]) => state === "completed" && turnId === active.currentTurnId);
      return original >= 0 && nativeEvents.slice(original + 1).some(([, state, turnId]) =>
        state === "completed" && turnId !== active.currentTurnId);
    };
    for (let i = 0; i < 40 && !await queueCompleted(); i++) await delay(100);
    assert(await queueCompleted(), "a different turn completes after the original turn");
    const archive = await (await get("/messages")).json();
    reconnect.abort();
    assert.equal(imageInputs.length, requests.length);
    assert.deepEqual(imageInputs.slice(1), Array(requests.length - 1).fill({ hasImage: true, hasPathPrompt: false }));
    for (const text of ["Verify selected model and effort", "Wait for the next turn", "Use the revised heading"]) {
      assert.deepEqual(archive.messages.find(message => message.text === text)?.attachments.map(item => item.id), [attachment.id]);
    }
    await writeFile(join(root, "result.json"), JSON.stringify({
      request: requests[1], wanted, stamps, frames, rejoinedTurn: active.currentTurnId, queued, steer: accepted, steerInputs, preserve, imageInputs, nativeEvents, archive: archive.messages,
    }, null, 2));
    assert(stamps.firstBody <= stamps.secondBody && stamps.secondBody < stamps.releasedProvider);
    assert.equal(archive.messages.filter(m => m.id === firstBody.id && m.text.startsWith(prefix)).length, 1);
    assert.deepEqual(requests[1], { model: wanted.modelId, effort: wanted.thinking });
    assert(frames.some((entry) => entry.event === "progress" && entry.turnId === active.currentTurnId),
      "the ongoing desktop round is published from the log while the provider is still running");
    assert.equal(await otherStatus(), "notLoaded");
    assert.equal(archive.messages.filter(({ text }) => text.endsWith("Use the revised heading")).length, 1);
    assert.equal(archive.messages.filter(({ text }) => text === "Revised heading applied.").length, 1);
    assert.equal(archive.messages.filter(({ text }) => text.startsWith("Mobile first portion.")).length, 1);
    assert.equal(archive.messages.filter(({ text }) => text.endsWith("Wait for the next turn")).length, 1);
    assert.equal(archive.messages.filter(({ text }) => text === "Queue consumed on the next turn.").length, 1);
    assert(await queueCompleted());
    await owner.call("thread/resume", { threadId: thread.id, excludeTurns: true });
    const catalog = await (await get("/slash-commands")).json();
    const compact = catalog.slashCommands.find(row => row.id === "session.compact");
    assert.ok(compact);
    const desktopOnly = catalog.slashCommands.filter(row => row.id.startsWith("desktop."));
    assert.deepEqual(desktopOnly.map(row => row.name).sort(), ["mcp", "pet", "status"]);
    assert.ok(desktopOnly.every(row => row.source === "builtin" && row.executionKind === "discovery_only"));
    const unsupported = await get("/slash-commands/execute", { method: "POST", body: JSON.stringify({
      commandId: "desktop.status", operationId: "desktop-only-status" }) });
    assert.equal(unsupported.status, 422);
    assert.equal((await unsupported.json()).code, "COMMAND_UNSUPPORTED");

    const history = async () => (await owner.call("thread/turns/list", { threadId: thread.id,
      limit: 4, sortDirection: "desc", itemsView: "full" })).data;
    const beforeCompact = new Set((await history()).map(turn => turn.id));
    const runCompact = () => get("/slash-commands/execute", { method: "POST", body: JSON.stringify({
      commandId: compact.id, operationId: "isolated-native-compact", expectedEntryRevision: compact.entryRevision }) });
    const command = await runCompact();
    const receipt = await command.json();
    assert.equal(command.status, 202, JSON.stringify(receipt));
    assert.equal(receipt.receiptState, "accepted");
    assert.deepEqual(await (await runCompact()).json(), receipt);
    let completed;
    for (let i = 0; i < 40 && !completed; i++) {
      completed = (await history()).find(turn => !beforeCompact.has(turn.id) && turn.status === "completed" &&
        turn.items.some(item => item.type === "contextCompaction"));
      if (!completed) await delay(100);
    }
    assert.ok(completed, "a new native contextCompaction completes on the target thread");
    const skill = catalog.slashCommands.find(row => row.name === "catalog-test");
    assert.equal(skill?.executionKind, "rpc_action");
    const runSkill = () => get("/slash-commands/execute", { method: "POST", body: JSON.stringify({
      commandId: skill.id, operationId: "isolated-native-skill", expectedEntryRevision: skill.entryRevision, args: { text: "Catalog check" } }) });
    const skillReceipt = await (await runSkill()).json();
    assert.equal(skillReceipt.receiptState, "accepted", JSON.stringify(skillReceipt));
    assert.deepEqual(await (await runSkill()).json(), skillReceipt);
    await writeFile(join(root, "compact.json"), JSON.stringify({ receipt, turnId: completed.id, status: completed.status }));
  });

test("desktop creates threads in approved workspaces and inherits the active account's local full-access selection", { timeout: 12000 }, async t => {
  const directory = evidence ?? tmpdir();
  const root = await mkdtemp(join(directory, "desktop-create-"));
  const workspace = join(root, "workspace");
  const outside = join(root, "workspace-outside");
  await Promise.all([mkdir(workspace), mkdir(outside)]);
  const config = join(root, "gateway.json");
  const token = randomBytes(32).toString("hex");
  const thread = "01234567-0123-4567-89ab-0123456789ab";
  await Promise.all([
    writeFile(config, JSON.stringify({ defaultWorkspaces: [workspace] })),
    writeFile(join(root, "bridge.auth"), token),
    writeFile(join(root, "sessions.json"), "[]"),
  ]);
  const native = join(root, "mock-native.mjs");
  await writeFile(native, [
    'import { createInterface } from "node:readline";',
    'createInterface({ input: process.stdin }).on("line", line => {',
    '  const { id, method, params } = JSON.parse(line); if (!id) return;',
    '  const thread = { id: "' + thread + '", cwd: params?.cwd, status: { type: "idle" } };',
    '  const result = method === "initialize" ? { userAgent: "fixture" } : method === "thread/queue/add"',
    '    ? { queuedSubmission: { id: "gateway-owned-ticket" } } : method === "thread/queue/delete" ? { deleted: true } : { thread, params };',
    '  process.stdout.write(JSON.stringify({ id, result }) + "\\n");',
    '});',
  ].join("\n"));
  const bridge = new URL("../../../gateway/tools/codex-desktop-control/stdio-bridge.mjs", import.meta.url);
  const child = spawn(process.execPath, [fileURLToPath(bridge), native], { windowsHide: true, stdio: ["pipe", "pipe", "pipe"],
    env: { ...process.env, CODEX_HOME: join(root, "home"), POCKET_PROBE_ROOT: root, POCKET_PROBE_MODE: "desktop",
      POCKET_PROBE_GATEWAY_CONFIG: config, POCKET_PROBE_CODEX: process.execPath } });
  t.after(() => child.stdin.end());
  const initialized = once(child.stdout, "data");
  child.stdin.write(JSON.stringify({ id: 1, method: "initialize" }) + "\n");
  await initialized;
  const controlFile = join(root, "bridge-ready.json"), tokenFile = join(root, "bridge.auth");
  const client = desktopControl({ controlFile, tokenFile });
  let ready;
  for (let i = 0; i < 35 && !ready?.initialized; i++) {
    ready = await client.status().catch(() => undefined);
    if (!ready?.initialized) await delay(25);
  }
  assert.equal(ready?.canCreate, true);
  assert.equal(ready.canCreateConfig, true);
  assert.equal(ready.canResumeConfig, true);
  await assert.rejects(client.call("thread/start", { cwd: outside, ephemeral: false }), /HTTP 403/);
  // Windows TEMP normally lives in AppData, excluded by the project rule.
  const parent = await mkdtemp(join(await realpath(process.cwd()), ".workspace-project-"));
  t.after(() => rm(parent, { recursive: true, force: true }));
  const project = join(parent, "new-project");
  const nested = join(project, "nested");
  const confidential = join(parent, "secrets");
  const escaped = join(parent, "escaped");
  await mkdir(nested, { recursive: true });
  await mkdir(confidential);
  await symlink(outside, escaped, "junction");
  await writeFile(config, JSON.stringify({ defaultWorkspaces: [workspace], workspaceRoots: [parent] }));
  const createAt = cwd => client.call("thread/start", { cwd, ephemeral: false });
  assert.equal((await createAt(project)).thread.cwd, await realpath(project));
  for (const path of [parent, nested, confidential, escaped, outside]) {
    await assert.rejects(createAt(path), /HTTP 403/);
  }
  assert.equal((await createAt(undefined)).thread.cwd, await realpath(workspace));
  await writeFile(config, JSON.stringify({ defaultWorkspaces: [workspace] }));
  await assert.rejects(createAt(project), /HTTP 403/);
  await assert.rejects(client.call("thread/start", { cwd: workspace, ephemeral: false, config: {} }), /HTTP 403/);
  await assert.rejects(client.call("thread/read", { threadId: "11111111-1111-4111-8111-111111111111" }), /HTTP 403/);
  const created = await client.call("thread/start", { cwd: workspace, ephemeral: false });
  assert.equal(created.thread.id, thread);
  assert.equal(created.thread.cwd, await realpath(workspace));
  assert.deepEqual(JSON.parse(await readFile(join(root, "created-sessions.json"), "utf8")), [thread]);
  assert.equal((await client.call("thread/read", { threadId: thread })).thread.id, thread);
  const desktop = codexDesktop({ codexHome: root, codexNativeDesktop: { controlFile, tokenFile, sessions: [thread] } });
  t.after(() => desktop.close());
  const start = async (policy = {}) => (await desktop.createThread({ cwd: workspace, ephemeral: false, ...policy })).params;
  const base = { cwd: await realpath(workspace), ephemeral: false };
  assert.deepEqual(await start(), base);
  const tokenLimits = { model_context_window: 500000, model_auto_compact_token_limit: 400000 };
  assert.deepEqual(await start({ config: tokenLimits }), { ...base, config: tokenLimits });
  const resume = config => client.call("thread/resume", { threadId: thread, config });
  assert.deepEqual((await resume(tokenLimits)).params.config, tokenLimits);
  for (const config of [
    { ...tokenLimits, unrelated: 1 }, JSON.parse('{"__proto__":1}'), { constructor: 1 }, null, [],
    { model_context_window: 4095 }, { model_context_window: 10_000_001 }, { model_auto_compact_token_limit: 1024.5 },
    { model_context_window: "500000" }, { model_auto_compact_token_limit: 1023 },
    { model_context_window: 500000, model_auto_compact_token_limit: 500001 },
  ]) {
    await assert.rejects(start({ config }), /HTTP 403/);
    await assert.rejects(resume(config), /HTTP 422/);
  }
  const preferences = new DatabaseSync(join(root, ".codex-global-state.sqlite"));
  t.after(() => preferences.close());
  preferences.exec("CREATE TABLE settings(scope TEXT, key TEXT, value TEXT, PRIMARY KEY(scope,key))");
  const save = preferences.prepare("INSERT OR REPLACE INTO settings VALUES(?,?,?)");
  const owner = "active-owner";
  const selectionKey = "permission-selection-by-host-id:local";
  const full = JSON.stringify({ kind: "agent-mode", agentMode: "full-access" });
  save.run("global", "electron-renderer-content-owner", JSON.stringify(owner));
  save.run("electron-owner-atoms:other", selectionKey, full);
  assert.deepEqual(await start(), base);
  save.run("electron-owner-atoms:" + owner, selectionKey, full);
  assert.deepEqual(await start(), { ...base, approvalPolicy: "never", sandbox: "danger-full-access" });
  for (const policy of [{ sandbox: "read-only" }, { approvalPolicy: "on-request" }]) {
    assert.deepEqual(await start(policy), { ...base, ...policy });
  }
  for (const selection of [JSON.stringify({ kind: "agent-mode", agentMode: "auto" }),
    JSON.stringify({ kind: "permission-profile", id: ":workspace" }), "invalid"]) {
    save.run("electron-owner-atoms:" + owner, selectionKey, selection);
    assert.deepEqual(await start(), base);
  }
  const deletion = {threadId:thread,queuedSubmissionId:"gateway-owned-ticket"};
  await assert.rejects(client.call("thread/queue/delete", deletion), /HTTP 403/);
  await client.call("thread/queue/add", {threadId:thread,input:[{type:"text",text:"Fixture message"}]});
  await assert.rejects(client.call("thread/queue/delete", {...deletion,queuedSubmissionId:"desktop-ticket"}), /HTTP 403/);
  assert.equal((await client.call("thread/queue/delete", deletion)).deleted,true);
  await assert.rejects(client.call("thread/queue/delete", deletion), /HTTP 403/);
});

test("gateway-owned Codex process survives a busy native queue and exits when it drains", { timeout: 10000 }, async (t) => {
  const root = await mkdtemp(join(evidence ?? tmpdir(), "writer-release-"));
  const script = join(root, "native.mjs");
  const marker = join(root, "pid");
  await writeFile(script, [
    'import { writeFileSync } from "node:fs";',
    'import { createInterface } from "node:readline";',
    'writeFileSync(' + JSON.stringify(marker) + ', String(process.pid));',
    'const reader = createInterface({ input: process.stdin });',
    'const reply = (packet) => process.stdout.write(JSON.stringify(packet) + "\\n");',
    'let state = "idle", methodRace = true;',
    'reader.on("line", line => {',
    '  const { id, method, params } = JSON.parse(line); if (!id) return;',
    '  if (method === "thread/queue/start") state = "active";',
    '  if (method === "fixture/race") {',
    '    state = "idle";',
    '    reply({ method: "turn/completed", params: { threadId: params.threadId } });',
    '  }',
    '  if (method === "thread/queue/list" && state === "idle" && methodRace) {',
    '    state = "active"; methodRace = false;',
    '    reply({ method: "turn/started", params: { threadId: params.threadId } });',
    '  }',
    '  if (method === "fixture/complete") {',
    '    state = "idle";',
    '    reply({ method: "turn/completed", params: { threadId: params.threadId } });',
    '  }',
    '  reply({ id, result: method === "thread/read" ? { thread: { status: { type: state } } }',
    '    : method === "thread/queue/list" ? { data: [] } : {} });',
    '});',
  ].join("\n"));
  const rpc = codexRpc({ codexExe: process.execPath, codexHome: root, codexManagedInstance: true, codexCliArgs: [script] });
  t.after(() => rpc.close());
  const closed = new Promise(resolve => rpc.subscribe(method => { if (method === "disconnect") resolve(); }));
  await rpc.withWriter(async (writer, retain) => {
    retain("isolated");
    await writer.call("thread/queue/start", { threadId: "isolated" });
  });
  await delay(100);
  assert.equal((await rpc.call("thread/read", { threadId: "isolated" })).thread.status.type, "active");
  const before = Number(await readFile(marker, "utf8"));
  process.kill(before, 0);
  await rpc.call("fixture/race", { threadId: "isolated" });
  await delay(150);
  assert.equal((await rpc.call("thread/read", { threadId: "isolated" })).thread.status.type, "active");
  process.kill(before, 0);
  await rpc.call("fixture/complete", { threadId: "isolated" });
  await closed;
  assert.throws(() => process.kill(before, 0), { code: "ESRCH" });
  await rpc.call("thread/read", { threadId: "isolated" });
  assert.notEqual(Number(await readFile(marker, "utf8")), before);
});

test("ISS-392 the real Codex bridge persists native pins and notifies its desktop client",
  { skip: !codexExe || !evidence, timeout: 35000 }, async t => {
    const root = await mkdtemp(join(evidence, "native-pin-"));
    const home = join(root, "home"), workspace = join(root, "work");
    await Promise.all([mkdir(home), mkdir(workspace)]);
    const tokenFile = join(root, "auth"), controlFile = join(root, "bridge-ready.json");
    const token = randomBytes(32).toString("hex");
    await writeFile(tokenFile, token);
    const bridge = new URL("../../../gateway/tools/codex-desktop-control/stdio-bridge.mjs", import.meta.url);
    const child = spawn(process.execPath, [fileURLToPath(bridge), "app-server", "--listen", "stdio://"], {
      cwd: workspace, windowsHide: true, stdio: ["pipe", "pipe", "ignore"],
      env: { ...process.env, CODEX_HOME: home, POCKET_PROBE_ROOT: root, POCKET_PROBE_MODE: "isolated",
        POCKET_PROBE_TOKEN: token, POCKET_PROBE_CODEX: codexExe },
    });
    t.after(() => child.stdin.end());
    const packets = new EventEmitter();
    const stream = createInterface({ input: child.stdout });
    stream.on("line", line => {
      const packet = JSON.parse(line);
      packets.emit(packet.id === undefined ? packet.method : String(packet.id), packet);
    });
    let sequence = 0;
    const send = value => child.stdin.write(JSON.stringify(value) + "\n");
    async function desktopRpc(method, params) {
      const id = ++sequence;
      const deadline = method === "initialize" ? 15000 : 5000;
      const reply = once(packets, String(id), { signal: AbortSignal.timeout(deadline) }).catch(error => {
        throw new Error("No reply from the native desktop for " + method, { cause: error });
      });
      send({ id, method, params });
      const [packet] = await reply;
      assert.equal(packet.error, undefined, JSON.stringify(packet.error));
      return packet.result;
    }
    await desktopRpc("initialize", {
      clientInfo: { name: "iss392-pin-probe", version: "1" },
      capabilities: { experimentalApi: true },
    });
    send({ method: "initialized" });
    const { thread } = await desktopRpc("thread/start", { cwd: workspace, ephemeral: false });
    const threadId = thread.id;
    await desktopRpc("thread/name/set", { threadId, name: "ISS-392 isolated pin proof" });
    const control = desktopControl({ controlFile, tokenFile });
    assert.equal((await control.status()).pinVersion, 1);
    const change = once(packets, "thread/section/changed", { signal: AbortSignal.timeout(4000) });
    assert.deepEqual(await control.call("thread/pin/set", { threadId, pinned: true }), { pinned: true });
    const [notification] = await change;
    assert.equal(notification.params.threadId, threadId);
    const sectionId = notification.params.sectionId;
    assert.equal(typeof sectionId, "string");
    const db = new DatabaseSync(join(home, "state_5.sqlite"), { readOnly: true });
    t.after(() => db.close());
    const section = db.prepare("SELECT thread_section_id FROM threads WHERE id=?");
    assert.equal(section.get(threadId).thread_section_id, sectionId);
    await desktopRpc("thread/section/move", { threadId, sectionId: null });
    assert.equal(section.get(threadId).thread_section_id, null);
    assert.deepEqual(await control.call("thread/pin/set", { threadId, pinned: true }), { pinned: true });
    assert.deepEqual(await control.call("thread/pin/set", { threadId, pinned: false }), { pinned: false });
    assert.equal(section.get(threadId).thread_section_id, null);
  });

test("real Codex empty session remains reopenable after the gateway writer exits",
  { skip: !codexExe || !evidence, timeout: 15000 }, async t => {
    const root = await mkdtemp(join(evidence, "native-empty-"));
    const workspace = join(root, "work");
    await mkdir(workspace);
    await writeFile(join(root, "config.toml"), 'approval_policy = "never"\nsandbox_mode = "read-only"\n');
    const config = { codexExe, codexHome: root, codexManagedInstance: true, codexServerCwd: workspace };
    const first = codexRpc(config);
    const closed = new Promise(resolve => first.subscribe(method => { if (method === "disconnect") resolve(); }));
    const next = codexRpc(config);
    t.after(() => { first.close(); next.close(); });
    const commands = codexSessionCommands({
      config, ensureRpc: () => first, nativeId: /^[a-f0-9-]{36}$/, bridge: { has: () => false },
      get: async id => ({ id }),
      cliReady: async () => true, titles: async () => new Map(), project: async row => row,
    });
    const created = await commands.create({ cwd: workspace });
    await closed;
    const result = await next.withWriter(rpc => rpc.call("thread/resume", {
      threadId: created.id, excludeTurns: true,
    }));
    assert.equal(result.thread.id, created.id);
    assert.equal(result.thread.name, "Codex 会话");
  });

test("an unreachable newly registered desktop owner prevents fallback takeover", async (t) => {
  const root = await mkdtemp(join(evidence ?? tmpdir(), "owner-proof-"));
  const controlFile = join(root, "bridge-ready.json"), tokenFile = join(root, "auth");
  const reserved = createServer().listen(0, "127.0.0.1");
  await once(reserved, "listening");
  const port = reserved.address().port;
  await new Promise(resolve => reserved.close(resolve));
  await writeFile(controlFile, JSON.stringify({ port, nativePid: process.pid }));
  await writeFile(tokenFile, randomBytes(32).toString("hex"));
  const id = "01234567-0123-4567-89ab-0123456789ab";
  const config = { codexNativeDesktop: { controlFile, tokenFile, sessions: [id] } };
  const lookup = async () => ({ file: "fixture" });
  const desktop = codexDesktop(config, lookup);
  t.after(() => desktop.close());
  const commands = codexSessionCommands({ desktop, config, nativeId: /^[a-f0-9-]{36}$/, get: lookup,
    ensureRpc: () => assert.fail("must preserve live desktop writer"), runCli: () => assert.fail("must not resume live owner"),
    bridge: { has: () => false }, cliReady: async () => true, hasActiveTurn: async () => false });
  await assert.rejects(commands.create({}), { code: "CODEX_OWNER_UNAVAILABLE" });
  await assert.rejects(commands.validateSend(id), { code: "WAITING_FOR_NATIVE_OWNER" });
});

test("idle sends verify the original desktop after a bridge deadline", async t => {
  const root = await mkdtemp(join(evidence ?? tmpdir(), "desktop-late-resume-"));
  const controlFile = join(root, "bridge-ready.json"), tokenFile = join(root, "auth");
  const id = "01234567-0123-4567-89ab-0123456789ab";
  const methods = [];
  let timedOut = "thread/resume";
  let reads = 0;
  const server = createServer(async (req, res) => {
    if (req.url === "/status") return res.end(JSON.stringify({ initialized: true, canResumeThread: true }));
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const { method, params } = JSON.parse(Buffer.concat(chunks));
    methods.push(method);
    assert.equal(params.threadId, id);
    if (method === timedOut) return res.writeHead(504).end();
    if (method === "thread/read") {
      const type = ++reads < 3 ? "notLoaded" : "idle";
      return res.end(JSON.stringify({ result: { thread: { id, status: { type } } } }));
    }
    if (method === "thread/queue/add") return res.end(JSON.stringify({ result: { queuedSubmission: { id: "ticket" } } }));
    if (method === "thread/turns/list") {
      return res.end(JSON.stringify({ result: { data: [{ id: "turn", status: "inProgress",
        items: [{ type: "userMessage", clientUserMessageId: "second-operation" }] }] } }));
    }
    assert.equal(method, "thread/queue/start");
    assert.equal(params.queuedSubmissionId, "ticket");
    res.end(JSON.stringify({ result: { turn: { id: "turn" } } }));
  }).listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => { server.closeAllConnections(); server.close(); });
  await writeFile(controlFile, JSON.stringify({ port: server.address().port, pid: process.pid, nativePid: process.pid }));
  await writeFile(tokenFile, randomBytes(32).toString("hex"));
  const desktop = codexDesktop({ codexNativeDesktop: { controlFile, tokenFile, sessions: [id] } }, async () => ({}));
  const result = await desktop.startIdle(id, "probe", "operation", "P-1");
  assert.deepEqual(result, { applied: true, admissionId: "ticket", turnId: "turn" });
  assert.deepEqual(methods, ["thread/read", "thread/resume", "thread/read", "thread/read", "thread/queue/add", "thread/queue/start"]);

  timedOut = "thread/queue/add";
  methods.length = 0;
  const delivered = await desktop.startIdle(id, "second probe", "second-operation", "P-2");
  assert.deepEqual(delivered, { applied: true, turnId: "turn" });
  assert.deepEqual(methods, ["thread/read", "thread/queue/add", "thread/turns/list"]);

  methods.length = 0;
  await assert.rejects(desktop.startIdle(id, "third probe", "third-operation", "P-3"), { upstreamStatus: 504 });
  assert.deepEqual(methods, ["thread/read", "thread/queue/add", "thread/turns/list"]);
});

test("an old or unverified Codex bridge retains read access and receives zero settings writes", async t => {
  const root = await mkdtemp(join(evidence ?? tmpdir(), "checked-owner-required-"));
  const controlFile = join(root, "control.json"), tokenFile = join(root, "auth");
  const id = "01234567-0123-4567-89ab-0123456789ab";
  const methods = [];
  let acknowledged = null;
  let effort = "low";
  const server = createServer(async (req, res) => {
    if (req.url === "/status") {
      methods.push("status");
      const canCheckModelWrite = acknowledged;
      if (canCheckModelWrite === false) return res.writeHead(503).end();
      return res.end(JSON.stringify({ initialized: true, canCheckModelWrite }));
    }
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const { method, params } = JSON.parse(Buffer.concat(chunks));
    methods.push(method);
    if (method === "thread/settings/compare-update") {
      assert.deepEqual(params.expected, { model: "fixture-model", provider: "fixture", effort: "low" });
      effort = params.effort;
      return res.end(JSON.stringify({ result: { thread: { id, model: params.model, reasoningEffort: effort,
        modelProvider: "fixture", status: { type: "idle" } } } }));
    }
    const result = method === "thread/read" ? { thread: { id, model: "fixture-model", modelProvider: "fixture",
      reasoningEffort: effort, status: { type: "idle" } } }
      : { data: [{ model: "gpt-6.2-astra", displayName: "Astra", supportedReasoningEfforts: [] },
        { model: "fixture-model", displayName: "Fixture", defaultReasoningEffort: "low",
        supportedReasoningEfforts: [{ reasoningEffort: "low" }, { reasoningEffort: "high" }] }] };
    res.end(JSON.stringify({ result }));
  }).listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => { server.closeAllConnections(); server.close(); });
  await writeFile(controlFile, JSON.stringify({ port: server.address().port, pid: process.pid, nativePid: process.pid }));
  await writeFile(tokenFile, randomBytes(32).toString("hex"));
  await writeFile(join(root, "models_cache.json"), JSON.stringify({ models: [
    { slug: "gpt-6.2-astra", context_window: 272000 }, { slug: "fixture-model", context_window: 64000 },
  ] }));
  const desktop = codexDesktop({ codexHome: root, codexNativeDesktop: { controlFile, tokenFile, sessions: [id] } }, async () => ({}));
  for (const status of [null, false]) {
    acknowledged = status;
    const view = await desktop.read(id);
    assert.equal(view.current.modelId, "fixture-model");
    assert.deepEqual(view.options.map(option => option.contextWindowTokens), [500000, 64000]);
    assert.equal(view.parameterCapabilities.contextWindowTokens.scope, "create_only");
    assert.equal(view.writable, false);
    assert.equal(view.availability, "read_only");
    assert.equal(view.writeConsistency, undefined);
    await assert.rejects(desktop.write(id, { revision: view.revision, thinking: "high" }),
      { code: "MODEL_SETTINGS_OWNER_UPGRADE_REQUIRED" });
  }
  acknowledged = true;
  const verified = await desktop.read(id);
  assert.equal(verified.writable, true);
  assert(!methods.some(method => method.includes("settings/")));
  methods.length = 0;
  const saved = await desktop.write(id, { revision: verified.revision, thinking: "high" });
  assert.equal(saved.current.thinking, "high");
  assert.deepEqual(methods, ["thread/settings/compare-update"]);
  await assert.rejects(desktop.write(id, { revision: verified.revision, thinking: "high" }), { code: "MODEL_SETTINGS_CHANGED" });
  assert.equal(methods.filter(method => method === "thread/settings/compare-update").length, 1);
});
