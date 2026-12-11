import { strict as assert } from "node:assert";
import { appendFile, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { test } from "node:test";
import { id, at, path, row, jsonl, response, local, fixture, subscribe } from "./fixture.mjs";

test("ISS-030 Codex offline idle start keeps one operation, path attachment and active-turn guards", { timeout: 25000 }, async t => {
  const f = await fixture(t);
  const key = "codex:" + id;
  const routes = path(key);
  const registration = { sessions: [id], controlFile: join(f.root, "offline-ready.json"), tokenFile: join(f.root, "offline-token") };
  await f.close();
  await f.start({ codexNativeDesktop: registration });
  const boundary = (type, turn) => ({type: "event_msg", timestamp: new Date().toISOString(), payload: {type, turn_id: turn}});
  await appendFile(f.codexLog, jsonl([boundary("task_complete", "last-turn")]));
  const fetchJSON = route => f.fetcher(route).then(res => res.json());
  const direct = await fetchJSON(path(key, "status"));
  const page = await fetchJSON(routes);
  const catalogue = await fetchJSON("/api/agents/sessions?agent=codex");
  const offer = {wireMode: "steer", supported: true, available: true, target: "new_turn"};
  for (const view of [direct, page.session, catalogue.sessions.find(session => session.id === key)]) {
    assert.equal(view.status, "idle");
    assert.deepEqual(view.sendModes.immediate, offer);
  }
  const stream = await subscribe(f.fetcher, path(key, "stream"), page.latestEventId);
  t.after(stream.close);
  assert.deepEqual((await stream.next("status")).data.sendModes.immediate, offer);

  const file = await f.fetcher("/api/attachments", { method: "POST", body: "%PDF-1.4 fixture",
    headers: { "content-type": "application/pdf", "x-attachment-name": "idle-proof.pdf", "x-attachment-session": key },
  });
  assert.equal(file.status, 201);
  const {attachment} = await file.json();
  const input = {operationId: "iss030-offline-idle-file", mode: "steer", text: "Inspect the file", attachments: [attachment.id]};
  const submit = (change = {}) => f.fetcher(routes, {method: "POST", body: JSON.stringify({...input, ...change})});
  const responses = await Promise.all([submit(), submit()]);
  assert.deepEqual(responses.map(r => r.status), [202, 202]);
  const [first, duplicate] = await Promise.all(responses.map(r => r.json()));
  assert.equal(first.requestedMode, "steer");
  assert.equal(first.receiptState, "queued");
  assert.equal(first.startup, "unconfirmed");
  assert.equal(first.reference, duplicate.reference);
  const delivered = (await readFile(f.queue, "utf8")).trim().split("\n").map(JSON.parse);
  assert.equal(delivered.length, 1);
  assert.equal(delivered[0].id, id);
  assert.match(delivered[0].text, /idle-proof\.pdf/);
  await appendFile(f.codexLog, jsonl([boundary("task_started", "actual-active-turn"),
    row("user", delivered[0].text, "id-from-cli", 28)]));
  let frame;
  do { frame = (await stream.next("status")).data; } while (frame.status === "idle");
  assert.equal(frame.status, "running");
  assert.equal(frame.sendModes.immediate.reasonCode, "OWNER_OFFLINE");
  stream.close();
  const echoed = (await fetchJSON(routes)).messages.find(message => message.id === "id-from-cli");
  assert.equal(echoed.text, input.text);
  assert.deepEqual(echoed.attachments.map(item => item.id), [attachment.id]);

  // A stale idle tap and an explicit steer must both fail without enqueueing in a running session.
  const stale = await submit({operationId: "iss030-no-current", attachments: []});
  assert.equal(stale.status, 409);
  assert.equal((await stale.json()).reasonCode, "TURN_CHANGED");
  const active = await submit({operationId: "iss030-active-no-owner", expectedTurnId: "actual-active-turn", attachments: []});
  assert.equal(active.status, 422);
  assert.equal((await active.json()).reasonCode, "CODEX_OWNER_UNAVAILABLE");
  const reused = await submit({mode: "queue"});
  assert.equal(reused.status, 409);
  assert.equal((await reused.json()).error, "OP_CONFLICT");

  await f.close();
  await f.start();
  const replay = await submit();
  assert.equal(replay.status, 202);
  assert.equal((await replay.json()).reference, first.reference);
  assert.equal((await readFile(f.queue, "utf8")).trim().split("\n").length, 1);
  await appendFile(f.codexLog, jsonl([boundary("task_complete", "actual-active-turn")]));
  assert.deepEqual((await fetchJSON(path(key, "status"))).sendModes.immediate, offer);

  const image = await f.fetcher("/api/attachments", {method: "POST", body: Buffer.from("iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", "base64"),
    headers: {"content-type": "image/png", "x-attachment-name": "offline-image.png", "x-attachment-session": key},
  });
  assert.equal(image.status, 201);
  const picture = (await image.json()).attachment;
  const waiting = { operationId: "offline-image-wait", mode: "queue", text: "Keep this image", attachments: [picture.id] };
  const submitted = await submit(waiting);
  assert.equal(submitted.status, 202);
  const queued = await submitted.json();
  assert.equal(queued.reasonCode, "WAITING_FOR_NATIVE_OWNER");
  assert.equal(queued.receiptState, "accepted");
  assert.equal((await (await submit(waiting)).json()).reference, queued.reference);
  assert.equal((await readFile(f.queue, "utf8")).trim().split("\n").length, 1);
});

test("ISS-030 rejects a new turn that starts during queue route preparation", { timeout: 20000 }, async t => {
  const f = await fixture(t);
  const terminal = {type: "event_msg", timestamp: at(28), payload: {type: "task_complete", turn_id: "completed"}};
  await appendFile(f.codexLog, jsonl([terminal]));
  const cli = join(f.root, "idle-race-cli.mjs");
  await writeFile(cli, [
    'import { appendFile } from "node:fs/promises";',
    'const [rollout, queue, ...args] = process.argv.slice(2);',
    'if (args.includes("--help")) {',
    '  const start = {type:"event_msg", timestamp:new Date().toISOString(), payload:{type:"task_started", turn_id:"another-turn"}};',
    '  await appendFile(rollout, JSON.stringify(start) + "\\n");',
    '} else { await appendFile(queue, "unexpected dispatch\\n"); }',
  ].join("\n"));
  await f.close();
  await f.start({codexCliArgs: [cli, f.codexLog, f.queue]});
  const route = path("codex:" + id);
  const input = {operationId:"iss030-start-race", mode:"steer", text:"Start only when idle"};
  const response = await f.fetcher(route, {method:"POST", body:JSON.stringify(input)});
  assert.equal(response.status, 409);
  assert.equal((await response.json()).reasonCode, "TURN_CHANGED");
  const receipt = await f.fetcher("/api/operations/" + input.operationId).then(res => res.json());
  assert.equal(receipt.receiptState, "rejected");
  assert.equal(receipt.requestedMode, "steer");
  await assert.rejects(readFile(f.queue, "utf8"), {code:"ENOENT"});
});

test("ISS-030 / ISS-065 Codex preserves its queued ticket when an inProgress turn has not persisted user items yet", async t => {
  const f = await fixture(t);
  const key = "codex:" + id;
  const token = "b".repeat(64);
  const controlFile = join(f.root, "race-ready.json");
  const tokenFile = join(f.root, "race-token");
  let active = false;
  const submissions = [];
  const withdrawn = [];
  const bridge = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res, 401, {});
    if (req.url === "/status") return response(res, 200, {initialized:true});
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const {method,params} = JSON.parse(Buffer.concat(chunks));
    if (method === "thread/read") return response(res, 200, {result:{thread:{id,status:{type:active ? "active" : "idle"}}}});
    if (method === "thread/queue/add") {
      active = true;
      const ticket = "idle-" + params.clientUserMessageId;
      submissions.push(ticket);
      return response(res, 200, {result:{queuedSubmission:{id:ticket}}});
    }
    if (method === "thread/queue/start") return response(res, 200, {error:{code:"ALREADY_RUNNING"}});
    if (method === "thread/turns/list") return response(res, 200, {result:{data:[{id:"desktop-won",status:"inProgress",items:[]}]}});
    if (method === "thread/queue/delete") {
      withdrawn.push(params.queuedSubmissionId);
      return response(res, 200, {result:{deleted:true}});
    }
    response(res, 422, {});
  });
  t.after(bridge.close);
  await writeFile(controlFile, JSON.stringify({port:Number(new URL(bridge.url).port)}));
  await writeFile(tokenFile, token);
  await f.close();
  await f.start({codexNativeDesktop:{sessions:[id],controlFile,tokenFile}});

  const send = operationId => f.fetcher(path(key), {method:"POST",
    body:JSON.stringify({operationId,mode:"steer",text:"Start only in an idle session"})});
  const first = await send("iss030-preserve-ticket");
  assert.equal(first.status, 202);
  const firstBody = await first.json();
  assert.equal(firstBody.admissionId, "idle-iss030-preserve-ticket");
  assert.deepEqual(withdrawn, []);
  const replay = await send("iss030-preserve-ticket");
  assert.equal(replay.status, 202);
  assert.equal((await replay.json()).reference, firstBody.reference);
  assert.deepEqual(submissions, ["idle-iss030-preserve-ticket"]);
});

test("ISS-030 hides the idle offer when both Codex write routes are unavailable", async t => {
  const f = await fixture(t);
  const key = "codex:" + id;
  await appendFile(f.codexLog,jsonl([{type:"event_msg",timestamp:at(28),payload:{type:"task_complete",turn_id:"old"}}]));
  const registration = {sessions:[id],controlFile:join(f.root,"missing-ready.json"),tokenFile:join(f.root,"missing-token")};
  await f.close();
  await f.start({codexNativeDesktop:registration,codexExe:join(f.root,"missing-codex.exe")});
  const page = await (await f.fetcher(path(key))).json();
  const state = await (await f.fetcher(path(key,"status"))).json();
  assert.equal(page.session.status, "idle");
  assert.equal(page.session.sendModes.immediate.available, false);
  assert.deepEqual(state.sendModes.immediate, page.session.sendModes.immediate);
  const stream = await subscribe(f.fetcher,path(key,"stream"),page.latestEventId);
  try { assert.deepEqual((await stream.next("status")).data.sendModes.immediate,state.sendModes.immediate); }
  finally { stream.close(); }
});

test("ISS-030 emits desktop unavailable and recovered SSE status for the same known turn", { timeout: 12000 }, async t => {
  const f = await fixture(t);
  const sessionId = "codex:" + id;
  const turn = "owner-connection-turn";
  const token = "b".repeat(64);
  const controlFile = join(f.root, "owner-ready.json");
  const tokenFile = join(f.root, "owner-auth");
  let failRead;
  const readPending = new Promise(resolve => { failRead = resolve; });
  let ownerRecovered = false;
  const desktop = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res, 401, {});
    if (req.url === "/status") return response(res, 200, { initialized: true });
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const {method} = JSON.parse(Buffer.concat(chunks));
    if (method === "thread/read") {
      if (!ownerRecovered) {
        await readPending;
        return response(res, 503, {});
      }
      return response(res, 200, {result:{thread:{id,status:{type:"active"}}}});
    }
    if (method === "thread/turns/list") {
      return response(res, 200, {result:{data:[{id:turn,status:"inProgress"}]}});
    }
    return response(res, 422, {});
  });
  t.after(() => { failRead(); return desktop.close(); });
  await writeFile(controlFile, JSON.stringify({port:Number(new URL(desktop.url).port)}));
  await writeFile(tokenFile, token);
  await appendFile(f.codexLog, jsonl([{type:"event_msg",timestamp:at(28),payload:{type:"task_started",turn_id:turn}}]));
  await f.close();
  await f.start({codexNativeDesktop:{sessions:[id],controlFile,tokenFile}});
  const read = route => f.fetcher(route).then(res => res.json());
  const initial = await read(path(sessionId));
  assert.equal(initial.session.currentTurnId, turn);
  assert.equal(initial.session.sendModes.immediate.reasonCode, "TURN_SYNCING");
  const stream = await subscribe(f.fetcher, path(sessionId, "stream"), initial.latestEventId);
  try {
    const waiting = (await stream.next("status")).data;
    assert.equal(waiting.currentTurnId, turn);
    assert.equal(waiting.sendModes.immediate.reasonCode, "TURN_SYNCING");
    failRead();

    let offline;
    do { offline = (await stream.next("status")).data; }
    while (offline.sendModes.immediate.reasonCode !== "OWNER_OFFLINE");
    const status = await read(path(sessionId, "status"));
    const page = (await read(path(sessionId))).session;
    const catalogue = (await read("/api/agents/sessions?agent=codex")).sessions.find(row => row.id === sessionId);
    for (const view of [offline, status, page, catalogue]) {
      assert.equal(view.status, "running");
      assert.equal(view.currentTurnId, turn);
      assert.deepEqual(view.sendModes.immediate,
        {wireMode:"steer",supported:true,available:false,reasonCode:"OWNER_OFFLINE"});
      assert.equal(view.sendModes.wait.available, true);
      assert.ok(!view.capabilities.includes("steer"));
    }

    ownerRecovered = true;
    let recovered;
    do { recovered = (await stream.next("status")).data; }
    while (!recovered.sendModes.immediate.available);
    assert.equal(recovered.currentTurnId, turn);
    assert.deepEqual(recovered.sendModes.immediate,
      {wireMode:"steer",supported:true,available:true,expectedTurnId:turn});
  } finally { stream.close(); }
});

test("ISS-320 Codex sends the native final reply before the terminal status across a full SSE batch", { timeout: 8000 }, async t => {
  const f = await fixture(t);
  const session = "codex:" + id;
  const turn = "iss320-codex-native-turn";
  const boundary = (type, turnId, offset, extra) =>
    ({ type: "event_msg", timestamp: at(offset), payload: { type, turn_id: turnId, ...extra } });
  await appendFile(f.codexLog, jsonl([boundary("task_started", turn, 28)]));
  const page = await f.fetcher(path(session)).then(r => r.json());
  assert.equal(page.session.currentTurnId, turn);
  const stream = await subscribe(f.fetcher, path(session, "stream"), page.latestEventId);
  t.after(stream.close);
  assert.equal((await stream.next("status")).data.status, "running");

  const backlog = Array.from({ length: 102 }, (_, index) => {
    const item = row("assistant", "前置更新 " + index, "iss320-progress-" + index, 29);
    item.payload.phase = "commentary";
    return item;
  });
  const text = "ISS-320 正式回复";
  const final = row("assistant", text, "iss320-codex-reply", 30);
  final.payload.phase = "final_answer";
  final.payload.internal_chat_message_metadata_passthrough = { turn_id: turn };
  await appendFile(f.codexLog, jsonl([...backlog, final, boundary("task_complete", turn, 31, { last_agent_message: text })]));
  const nativeDoneAt = performance.now();
  async function checkOrder(source, started) {
    let finalFrame;
    for (;;) {
      const frame = await source.next();
      if (frame.event === "message" && frame.data.id === final.payload.id) finalFrame = frame;
      if (frame.event === "status" && frame.data.status === "idle") {
        assert.equal(finalFrame?.data.text, text, "the native final body must precede idle after the SSE batch limit");
        t.diagnostic("Source→SSE final " + Math.round(finalFrame.received - started) +
          " ms; SSE final→idle " + Math.round(frame.received - finalFrame.received) + " ms");
        return;
      }
    }
  }
  await checkOrder(stream, nativeDoneAt);
  const reconnectAt = performance.now();
  const replay = await subscribe(f.fetcher, path(session, "stream"), page.latestEventId);
  try { await checkOrder(replay, reconnectAt); }
  finally { replay.close(); }

  for (const [next, finish] of [["no-body", "task_complete"], ["interrupted", "turn_aborted"]]) {
    await appendFile(f.codexLog, jsonl([boundary("task_started", next, 32)]));
    for (;;) {
      const { data } = await stream.next("status");
      if (data.currentTurnId === next) break;
    }
    if (next === "no-body") {
      const activity = row("assistant", "当前轮仍在运行", "iss320-current-progress", 32);
      activity.payload.phase = "commentary";
      await appendFile(f.codexLog, jsonl([boundary("task_complete", turn, 32, { last_agent_message: text }), activity]));
      for (;;) {
        const frame = await stream.next();
        assert.ok(frame.event !== "status" || frame.data.status !== "idle", "a late previous boundary closed the current turn");
        if (frame.event === "message" && frame.data.id === activity.payload.id) break;
      }
      const snapshot = await f.fetcher(path(session)).then(r => r.json());
      assert.equal(snapshot.session.currentTurnId, next);
    }
    await appendFile(f.codexLog, jsonl([boundary(finish, next, 33)]));
    for (;;) {
      const frame = await stream.next();
      assert.notEqual(frame.event, "message", "a terminal event must not replay the former turn's body");
      if (frame.event === "status" && frame.data.status === "idle") {
        assert.equal(frame.data.currentTurnId, null);
        break;
      }
    }
  }
});
