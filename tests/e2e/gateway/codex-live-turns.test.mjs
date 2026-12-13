import { strict as assert } from "node:assert";
import { appendFile, utimes, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { fixtureDirectory, id, agId, at, path, row, jsonl, response, local, fixture, subscribe } from "./fixture.mjs";

test("registered Codex turn is available in snapshots before the stream connects", async (t) => {
  const f = await fixture(t, { codexStopSessions: [id] });
  const sessionId = "codex:" + id;
  const active = "current-codex-turn";
  await appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: at(28),
    payload: { type: "task_started", turn_id: active } }]));
  const toolResult = { type: "response_item", timestamp: at(28),
    payload: { type: "function_call_output", call_id: "large-output", output: "x".repeat(320 * 1024) } };
  await appendFile(f.codexLog, jsonl([toolResult]));
  const list = async () => {
    const data = await (await f.fetcher("/api/agents/sessions?agent=codex")).json();
    return data.sessions.find((item) => item.id === sessionId);
  };
  const summary = await list();
  const page = await (await f.fetcher(path(sessionId))).json();
  assert.equal(summary.status, "running");
  assert.ok(summary.capabilities.includes("steer"));
  assert.equal(summary.currentTurnId, active);
  assert.equal(page.session.currentTurnId, active);
  assert.equal(page.session.status, summary.status);
  await appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: at(29),
    payload: { type: "task_complete", turn_id: active } }]));
  const finished = await list();
  assert.equal(finished.status, "idle");
  assert.equal(finished.currentTurnId, null);
});

test("Codex immediate selection survives idle and a desktop owner that replies after the page budget", { timeout: 12000 }, async (t) => {
  const f = await fixture(t);
  const token = "a".repeat(64);
  const controlFile = join(f.root, "desktop-control.json");
  const tokenFile = join(f.root, "desktop-auth");
  const sessionId = "codex:" + id;
  const turn = "current-native-turn";
  const delivered = [];
  const newTurns = [];
  let nativeTurn;
  const owner = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res, 401, {});
    if (req.url === "/status") return response(res, 200, { initialized: true });
    const parts = [];
    for await (const part of req) parts.push(part);
    const { method, params } = JSON.parse(Buffer.concat(parts));
    if (method === "thread/read") return response(res, 200, { result: {
      thread: { id, model: "test-model", status: { type: nativeTurn ? "active" : "idle" } }
    } });
    if (method === "thread/turns/list") {
      await new Promise(resolve => setTimeout(resolve, 380));
      return response(res, 200, { result: { data: [{ id: nativeTurn, status: "inProgress" }] } });
    }
    if (method === "thread/queue/add") {
      newTurns.push(params);
      return response(res, 200, { result: { queuedSubmission: { id: "attachment-ticket" } } });
    }
    if (method === "thread/queue/start") {
      assert.equal(params.queuedSubmissionId, "attachment-ticket");
      return response(res, 200, { result: { turn: { id: "attachment-turn" } } });
    }
    if (method === "turn/steer") {
      if (params.expectedTurnId !== nativeTurn) return response(res, 200, { error: { code: -32600 } });
      delivered.push(params);
      return response(res, 200, { result: { turnId: nativeTurn } });
    }
    return response(res, 422, {});
  });
  t.after(owner.close);
  await writeFile(tokenFile, token);
  await writeFile(controlFile, JSON.stringify({ port: Number(new URL(owner.url).port) }));
  await f.close();
  await f.start({ codexNativeDesktop: { sessions: [id], controlFile, tokenFile } });
  const page = async () => (await f.fetcher(path(sessionId))).json();
  const idle = await page();
  assert.deepEqual(idle.session.sendModes.immediate,
    { wireMode: "steer", supported: true, available: true, target: "new_turn" });
  assert.equal(idle.session.sendModes.wait.available, true);
  const bigImage = Buffer.concat([Buffer.from("89504e470d0a1a0a", "hex"), Buffer.alloc(540 * 1024)]);
  const { attachment } = await (await f.fetcher("/api/attachments", { method: "POST", body: bigImage,
    headers: { "content-type": "image/png", "x-attachment-name": "codex-photo.png", "x-attachment-session": sessionId } })).json();
  const withImage = { operationId: "batch-001-codex-image", text: "See image", mode: "steer", attachments: [attachment.id] };
  const imageSend = payload => f.fetcher(path(sessionId), { method: "POST", body: JSON.stringify(payload) });
  assert.equal((await (await imageSend(withImage)).json()).receiptState, "applied");
  assert.equal((await imageSend(withImage)).status, 202);
  assert.equal(newTurns.length, 1);
  assert.match(newTurns[0].input[0].text, /\nSee image$/);
  assert.equal(newTurns[0].input[1]?.type, "localImage");
  assert.deepEqual(await readFile(newTurns[0].input[1].path), bigImage);
  assert.equal(newTurns[0].clientUserMessageId, withImage.operationId);
  assert.equal((await imageSend({ ...withImage, attachments: [] })).status, 409);
  const stream = await subscribe(f.fetcher, path(sessionId, "stream"), idle.latestEventId);
  t.after(stream.close);
  assert.deepEqual((await stream.next("status")).data.sendModes.immediate, idle.session.sendModes.immediate);
  nativeTurn = turn;
  await appendFile(f.codexLog, jsonl([
    { type: "event_msg", timestamp: at(28), payload: { type: "task_started", turn_id: turn } },
    row("assistant", "Already displayed", "visible-first", 29)
  ]));
  const syncing = await stream.next("status");
  assert.deepEqual(syncing.data.sendModes.immediate,
    { wireMode: "steer", supported: true, available: false, reasonCode: "TURN_SYNCING" });
  const active = await stream.next("status");
  assert.deepEqual(active.data.sendModes.immediate,
    { wireMode: "steer", supported: true, available: true, expectedTurnId: turn });
  const snapshot = await page();
  assert.deepEqual(snapshot.session.sendModes.immediate, active.data.sendModes.immediate);
  assert(snapshot.messages.some(message => message.id === "visible-first"));
  const send = (operationId, expectedTurnId) => f.fetcher(path(sessionId), {
    method: "POST", body: JSON.stringify({ operationId, expectedTurnId, text: "Add this to the current turn", mode: "steer" }),
  });
  const busyImage = { ...withImage, operationId: "batch-001-codex-busy-image", expectedTurnId: turn, text: "" };
  const imageResult = await imageSend(busyImage);
  assert.equal(imageResult.status, 202);
  assert.equal((await imageResult.json()).receiptState, "applied");
  assert.equal((await imageSend(busyImage)).status, 202);
  const conflicting = await imageSend({ ...busyImage, text: "Changed payload" });
  assert.equal(conflicting.status, 409);
  assert.equal((await conflicting.json()).error, "OP_CONFLICT");
  assert.equal(delivered.length, 1);
  assert.equal(delivered[0].expectedTurnId, turn);
  assert.equal(delivered[0].clientUserMessageId, busyImage.operationId);
  assert.match(delivered[0].input[0].text, /\n请看这份附件。$/);
  assert.deepEqual(delivered[0].input.slice(1), newTurns[0].input.slice(1));
  await appendFile(f.codexLog, jsonl([row("user", delivered[0].input[0].text, "busy-attachment", 29)]));
  const saved = (await page()).messages.find(message => message.id === "busy-attachment");
  assert.equal(saved?.text, "");
  assert.deepEqual(saved?.attachments.map(item => item.id), [attachment.id]);
  const otherUpload = await f.fetcher("/api/attachments", { method: "POST", body: "other image",
    headers: { "content-type": "image/png", "x-attachment-name": "other.png",
      "x-attachment-session": "antigravity:" + agId } });
  assert.equal(otherUpload.status, 201);
  const otherItem = (await otherUpload.json()).attachment;
  const wrongScope = await imageSend({ ...busyImage, operationId: "codex-attachment-other-session", attachments: [otherItem.id] });
  assert.equal(wrongScope.status, 404);
  assert.equal((await wrongScope.json()).error, "ATTACHMENT_NOT_FOUND");
  assert.equal(delivered.length, 1);
  const changed = await imageSend({ ...withImage, operationId: "batch-001-codex-image-turn-changed" });
  assert.equal(changed.status, 409);
  assert.equal((await changed.json()).error, "TURN_CHANGED");
  assert.equal(newTurns.length, 1);
  const wrong = await imageSend({ ...busyImage, operationId: "p89-wrong-turn", expectedTurnId: "old-turn" });
  assert.equal(wrong.status, 409);
  assert.equal((await wrong.json()).error, "TURN_CHANGED");
  const hit = await send("p89-current-turn", turn);
  assert.equal(hit.status, 202);
  assert.equal((await hit.json()).receiptState, "applied");
  assert.equal((await send("p89-current-turn", turn)).status, 202);
  assert.equal(delivered.length, 2);
  assert.equal(delivered[1].expectedTurnId, turn);
  assert.equal(await readFile(f.queue, "utf8").catch(() => ""), "");
  nativeTurn = undefined;
  await appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: at(30),
    payload: { type: "task_complete", turn_id: turn } }]));
  let ended;
  do { ended = (await stream.next("status")).data; } while (ended.status === "running");
  assert.deepEqual(ended.sendModes.immediate, idle.session.sendModes.immediate);
  stream.close();
});

test("a loaded Codex turn can receive immediate input before its background rollout catches up", { timeout: 10000 }, async (t) => {
  const f = await fixture(t);
  const token = "b".repeat(64);
  const controlFile = join(f.root, "background-control.json");
  const tokenFile = join(f.root, "background-auth");
  const sessionId = "codex:" + id;
  const nativeTurn = "background-actual-turn";
  let loaded = true;
  let turnVisible = true;
  let observedInput;
  const server = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res, 401, {});
    if (req.url === "/status") return response(res, 200, { initialized: true });
    const bytes = [];
    for await (const part of req) bytes.push(part);
    const { method, params } = JSON.parse(Buffer.concat(bytes));
    if (method === "thread/read") {
      return response(res, 200, { result: { thread: { id, status: { type: loaded ? "active" : "notLoaded" } } } });
    }
    if (method === "thread/turns/list") {
      return response(res, 200, { result: { data: turnVisible ? [{ id: nativeTurn, status: "inProgress" }] : [] } });
    }
    if (method === "turn/steer") {
      if (!loaded || params.expectedTurnId !== nativeTurn) return response(res, 200, { error: { code: -32600 } });
      observedInput = params;
      return response(res, 200, { result: { turnId: nativeTurn } });
    }
    return response(res, 422, {});
  });
  t.after(server.close);
  const terminal = (turnId) => ({ type: "event_msg", timestamp: at(28), payload: { type: "task_complete", turn_id: turnId } });
  await appendFile(f.codexLog, jsonl([terminal("previous-background-turn")]));
  await writeFile(tokenFile, token);
  await writeFile(controlFile, JSON.stringify({ port: Number(new URL(server.url).port) }));
  await f.close();
  await f.start({ codexNativeDesktop: { sessions: [id], controlFile, tokenFile } });
  const current = async () => (await f.fetcher(path(sessionId))).json();
  const history = await current();
  assert.equal(history.session.status, "running");
  assert.deepEqual(history.session.sendModes.immediate,
    { wireMode: "steer", supported: true, available: true, expectedTurnId: nativeTurn });
  const stream = await subscribe(f.fetcher, path(sessionId, "stream"), history.latestEventId);
  t.after(stream.close);
  assert.deepEqual((await stream.next("status")).data.sendModes.immediate, history.session.sendModes.immediate);
  const sent = await f.fetcher(path(sessionId), { method: "POST", body: JSON.stringify({
    operationId: "p8c-background-turn", mode: "steer", expectedTurnId: nativeTurn, text: "Adjust the running turn",
  }) });
  assert.equal(sent.status, 202);
  assert.equal((await sent.json()).nativeRef, nativeTurn);
  assert.equal(observedInput.threadId, id);
  assert.equal(observedInput.expectedTurnId, nativeTurn);
  turnVisible = false;
  const blocked = await f.fetcher(path(sessionId), {method:"POST", body:JSON.stringify({
    operationId:"iss030-native-active-without-id", mode:"steer", text:"This must not be queued",
  })});
  assert.equal(blocked.status, 409);
  assert.equal((await blocked.json()).reasonCode, "TURN_CHANGED");
  turnVisible = true;
  await appendFile(f.codexLog, jsonl([terminal(nativeTurn)]));
  const finished = await current();
  assert.equal(finished.session.status, "idle");
  assert.equal(finished.session.sendModes.immediate.target, "new_turn");
  loaded = false;
  stream.close();
});

test("Codex desktop conditionally steers an unlisted turn and does not resend after losing its acknowledgement", async (t) => {
  const f = await fixture(t);
  const token = "c".repeat(64);
  const controlFile = join(f.root, "condition-control.json");
  const tokenFile = join(f.root, "condition-auth");
  const session = "codex:" + id;
  const first = "conditional-first-turn";
  const replacement = "conditional-replacement-turn";
  const race = "conditional-turn-changed";
  const lost = "conditional-lost-ack";
  const attempts = [];
  const applied = [];
  let switchedPort;
  let active = first;
  let turnVisible = false;
  const owner = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res, 401, {});
    if (req.url === "/status") return response(res, 200, { initialized: true });
    const bytes = [];
    for await (const part of req) bytes.push(part);
    const { method, params } = JSON.parse(Buffer.concat(bytes));
    if (method === "thread/read") {
      if (switchedPort) await writeFile(controlFile, JSON.stringify({ port: switchedPort }));
      return response(res, 200, { result: { thread: { id, status: { type: "active" } } } });
    }
    if (method === "thread/turns/list") return response(res, 200, { result: {
      data: turnVisible ? [{ id: active, status: "inProgress" }] : [],
    } });
    if (method !== "turn/steer") return response(res, 422, {});
    const { threadId, expectedTurnId, clientUserMessageId } = params;
    assert.equal(threadId, id);
    attempts.push(clientUserMessageId);
    if (clientUserMessageId === race) active = replacement;
    if (expectedTurnId !== active) {
      turnVisible = true;
      return response(res, 200, { error: { code: -32600, message: "Expected turn does not match active turn" } });
    }
    applied.push([clientUserMessageId, active]);
    if (clientUserMessageId === lost) return res.destroy();
    return response(res, 200, { result: { turnId: active } });
  });
  t.after(owner.close);
  await writeFile(tokenFile, token);
  await writeFile(controlFile, JSON.stringify({ port: Number(new URL(owner.url).port) }));
  const options = { codexNativeDesktop: { sessions: [id], controlFile, tokenFile } };
  await f.close();
  await f.start(options);
  const send = (operationId, expectedTurnId) => f.fetcher(path(session), {
    method: "POST", body: JSON.stringify({ operationId, expectedTurnId, text: "Steer this turn", mode: "steer" }),
  });
  const hit = await send("conditional-accepted", first);
  assert.equal(hit.status, 202);
  assert.equal((await hit.json()).nativeRef, first);
  const refused = await send(race, first);
  assert.equal(refused.status, 409);
  assert.equal((await refused.json()).reasonCode, "TURN_CHANGED");

  const failure = await send(lost, replacement);
  assert.equal(failure.status, 502);
  const readReceipt = async () => (await (await f.fetcher("/api/operations/" + lost)).json());
  const original = await readReceipt();
  assert.equal(original.receiptState, "uncertain");
  assert.equal((await send(lost, replacement)).status, 502);
  await f.close();
  await f.start(options);
  assert.equal((await send(lost, replacement)).status, 502);
  const replayed = await readReceipt();
  assert.equal(replayed.receiptState, "uncertain");
  assert.equal(replayed.reference, original.reference);

  let unexpectedSwitchRequests = 0;
  const switched = await local((_req, res) => {
    unexpectedSwitchRequests++;
    return response(res, 422, {});
  });
  t.after(switched.close);
  switchedPort = Number(new URL(switched.url).port);
  const ownerChanged = await send("conditional-owner-changed", replacement);
  assert.equal(ownerChanged.status, 409);
  assert.equal((await ownerChanged.json()).reasonCode, "CODEX_OWNER_CHANGED");
  assert.equal(unexpectedSwitchRequests, 0);
  assert.deepEqual(attempts, ["conditional-accepted", race, lost]);
  assert.deepEqual(applied, [["conditional-accepted", first], [lost, replacement]]);
});

test("Codex discovery enrolls the chosen live turn on first steer and clears stale activity", async (t) => {
  const token = "fixture-control-token";
  const f = await fixture(t, { codexStopDiscover: true, controlToken: token });
  const session = "codex:" + id;
  const turn = "desktop-discovered-turn";
  await appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: at(28),
    payload: { type: "task_started", turn_id: turn } }]));
  const before = await (await f.fetcher(path(session))).json();
  assert.ok(before.session.capabilities.includes("steer"));
  assert.equal(before.session.currentTurnId, turn);
  assert.deepEqual(JSON.parse(await readFile(f.configFile, "utf8")).codexStopSessions, []);
  const input = { text: "Follow up inside this turn", mode: "steer", expectedTurnId: turn,
    operationId: "discovered-steer-operation-01" };
  const send = () => f.fetcher(path(session), { method: "POST", body: JSON.stringify(input) });
  const offer = await send();
  assert.equal(offer.status, 202);
  const receipt = await offer.json();
  assert.equal((await (await send()).json()).reference, receipt.reference);
  assert.deepEqual(JSON.parse(await readFile(f.configFile, "utf8")).codexStopSessions, [id]);
  const claim = () => f.fetcher("/__agent_pocket/codex-stop", {
    method: "POST", headers: { "X-Pocket-Control": token },
    body: JSON.stringify({ sessionId: id, turnId: turn })
  });
  assert.match((await (await claim()).json()).continuation, /Follow up inside this turn/);
  assert.equal((await (await claim()).json()).continuation, undefined);

  const old = new Date(Date.now() - 2 * 60 * 60 * 1000);
  await utimes(f.codexLog, old, old);
  const stale = await (await f.fetcher(path(session))).json();
  assert.equal(stale.session.status, "unknown");
  assert.equal(stale.session.currentTurnId, null);
  await appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: at(29),
    payload: { type: "task_complete", turn_id: turn } }]));
  await utimes(f.codexLog, old, old);
  const finished = await (await f.fetcher(path(session))).json();
  assert.equal(finished.session.status, "idle");
  assert.equal(finished.session.currentTurnId, null);
});

test("Codex expires silent exec runs and keeps their history outside the default directory", async t => {
  const f = await fixture(t);
  await f.close();
  const home = join(f.root, "codex");
  const index = new DatabaseSync(join(home, "state_5.sqlite"));
  index.exec("ALTER TABLE threads ADD COLUMN source TEXT");
  index.exec("ALTER TABLE threads ADD COLUMN cwd TEXT");
  const insert = index.prepare("INSERT INTO threads(id,title,rollout_path,updated_at,updated_at_ms,preview,archived,source,cwd) VALUES (?,?,?,?,?,'',0,?,?)");
  const time = Date.now();
  const seconds = Math.floor(time / 1000);
  const live = "exec-active";
  const silent = "exec-silent";
  const done = "exec-ended";
  const boundary = (type, id, time) => ({
    type: "event_msg", timestamp: new Date(time).toISOString(), payload: { type, turn_id: id + "-turn" },
  });
  for (const [key, offset, source] of [[done,3,"exec"],[silent,2,"exec"],[live,1,"exec"]]) {
    const file = join(home, "sessions", key + ".jsonl");
    const started = boundary("task_started", key, time - (key === live ? 10_000 : 241_000));
    const events = key === done ? [started, boundary("task_complete", key, time - 230_000)] : [started];
    await writeFile(file, jsonl(events));
    if (key === live) {
      const old = new Date(time - 241_000);
      await utimes(file, old, old);
    }
    insert.run(key, key, file, seconds + offset, (seconds + offset) * 1000, source,
      "D:/workspace/demo-repo/var/lives/main/workspace");
  }
  index.prepare("UPDATE threads SET source='cli', updated_at=?, updated_at_ms=? WHERE id=?").run(seconds, seconds * 1000, id);
  index.close();
  const start = boundary("task_started", id, time - 241_000);
  await appendFile(f.codexLog, jsonl([start]));
  await f.start();
  const key = nativeId => "codex:" + nativeId;
  async function directory(base, opts) {
    const result = await f.fetcher(base + "/sessions?agent=codex&" + opts);
    assert.equal(result.status, 200);
    return (await result.json()).sessions;
  }
  const lookup = async (key, suffix) => {
    const res = await f.fetcher("/api/runtime/v1/sessions/" + encodeURIComponent(key) + suffix);
    assert.equal(res.status, 200);
    return await res.json();
  };
  const visible = await directory("/api/agents", "limit=2");
  assert.deepEqual(visible.map(({ id, status }) => [id,status]), [[key(live),"running"],[key(id),"running"]]);
  const extra = await directory("/api/runtime/v1", "limit=8&includeExec=true");
  assert.equal(extra.find(row => row.id === key(done)).status, "idle");
  assert.equal(extra.find(row => row.id === key(silent)).status, "unknown");
  for (const id of [key(silent), key(done)]) {
    const [status, page] = await Promise.all([lookup(id,"/status"),lookup(id,"/messages?limit=1")]);
    assert.equal(status.status, id === key(silent) ? "unknown" : "idle");
    assert.equal(page.session.status, status.status);
    assert.equal(status.currentTurnId, null);
  }
  await appendFile(join(home, "sessions", live + ".jsonl"), jsonl([boundary("task_complete", live, time)]));
  assert.deepEqual((await directory("/api/runtime/v1","limit=2")).map(row=>row.id),[key(id)]);
});

test("Codex SSE reports interrupt availability only while the native owner verifies the active turn", { timeout: 6500 }, async t => {
  const location = await fixtureDirectory("codex-control-stream-");
  const controlFile = join(location, "owner.json"), tokenFile = join(location, "owner.auth");
  const token = "b".repeat(64), turnId = "codex-active-native";
  let active = false;
  const owner = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return res.writeHead(401).end();
    if (req.url === "/status") return response(res, 200, { initialized: true, canInterrupt: true });
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const { method } = JSON.parse(Buffer.concat(chunks));
    if (method === "thread/read") return response(res, 200, { result: {
      thread: { id, model: "fixture", status: { type: active ? "active" : "idle" } },
    } });
    if (method === "thread/turns/list") return response(res, 200, { result: {
      data: [{ id: turnId, status: active ? "inProgress" : "completed" }],
    } });
    return response(res, 422, {});
  });
  t.after(owner.close);
  await writeFile(tokenFile, token);
  await writeFile(controlFile, JSON.stringify({ port: Number(new URL(owner.url).port) }));
  const f = await fixture(t, { codexNativeDesktop: { sessions: [id], controlFile, tokenFile } });
  const session = "codex:" + id;
  const head = await (await f.fetcher(path(session))).json();
  assert(!head.session.capabilities.includes("interruptTurn"));
  const sse = await subscribe(f.fetcher, path(session, "stream"), head.latestEventId);
  t.after(sse.close);
  const idle = (await sse.next("status")).data;
  assert(!idle.capabilities.includes("interruptTurn"));
  const append = type => appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: new Date().toISOString(),
    payload: { type, turn_id: turnId } }]));
  active = true;
  await append("task_started");
  let live;
  do { live = (await sse.next("status")).data; } while (!live.capabilities.includes("interruptTurn"));
  assert.equal(live.currentTurnId, turnId);
  assert.equal(live.status, "running");
  active = false;
  await append("task_complete");
  let done;
  do { done = (await sse.next("status")).data; } while (done.capabilities.includes("interruptTurn"));
  assert.equal(done.status, "idle");
  assert.equal(done.currentTurnId, null);
});
