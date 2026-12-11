import assert from "node:assert/strict";
import { mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import test from "node:test";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { pendingStore } from "../../gateway/storage/pending-interactions.mjs";
import { decodeQuestion } from "../../gateway/adapters/antigravity/pending-interactions.mjs";
import { validateAnswer } from "../../gateway/contracts/pending-interactions.mjs";
import { pendingPath as path } from "../../gateway/contracts/mobile-routes.mjs";
import { permitted, requestLimit, streamPath } from "../../gateway/contracts/mobile-routes.mjs";

const session = "isolated-cascade", key = "synthetic-pair-credential";
function step(index = 23) {
  return { status: "CORTEX_STEP_STATUS_WAITING", metadata: { executionId: "execution",
    sourceTrajectoryStepInfo: { cascadeId: session, trajectoryId: "child-trajectory", stepIndex: index } },
    generic: { name: "ask_question", args: { ArgumentsJson: JSON.stringify({ questions: [
      { Question: "Pick one", Options: ["First", "Second"] },
      { question: "Choose several", isMultiSelect: true, options: [{ id: "a", text: "A", recommended: true }, { id: "b", text: "B" }] },
      { question: "Comment" },
    ] }) } } };
}
function completed(row, responses) {
  row.status = "CORTEX_STEP_STATUS_DONE";
  row.completedInteractions = [{ response: { askQuestion: { responses } } }];
}
async function listen(server) {
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  return server.address().port;
}
async function environment(t, options = {}) {
  const parent = process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-tests");
  await mkdir(parent, { recursive: true });
  const root = await mkdtemp(join(parent, "pending-"));
  const state = { rows: [step()], writes: [] };
  const hub = createServer(async (req, res) => {
    let data = "";
    for await (const chunk of req) data += chunk;
    const input = JSON.parse(data);
    assert.equal(req.headers["x-codeium-csrf-token"], state.credential ?? "test");
    assert.equal(req.headers["connect-protocol-version"], "1");
    const method = req.url.split("/").at(-1);
    let output;
    if (method === "GetAllCascadeTrajectories") output = { trajectorySummaries: { [session]: {
      status: "CASCADE_RUN_STATUS_RUNNING", stepCount: 420 } } };
    if (method === "GetCascadeTrajectorySteps") {
      assert.equal(input.cascadeId, session); assert.equal(input.stepOffset, 372);
      assert.ok(!Object.hasOwn(input, "limit"));
      output = { steps: state.rows };
    }
    if (method === "HandleCascadeUserInteraction") {
      state.writes.push(input);
      if (state.onWrite) return state.onWrite(res, input);
      const row = state.rows.find(s => s.metadata.sourceTrajectoryStepInfo.stepIndex === input.interaction.stepIndex);
      completed(row, input.interaction.askQuestion.responses);
      output = {};
    }
    res.writeHead(output ? 200 : 404).end(JSON.stringify(output ?? {}));
  });
  const connectionFile = join(root, "hub.json");
  const httpPort = await listen(hub);
  async function owner(credential) {
    state.credential = credential;
    await writeFile(connectionFile, JSON.stringify({ httpPort, csrfToken: credential, lsVersion: "2.34.0" }));
  }
  await owner("test");
  let gateway, origin;
  async function start(extra = {}) {
    await gateway?.close();
    gateway = await createGateway({ appKey: key, stateDir: root, codexHome: root, antigravityBrain: root,
      antigravityUsageSnapshot: null, runtimeToken: "runtime-synthetic-credential", lumiDatabase: join(root, "unused.sqlite"),
      lumiBaseUrl: "http://127.0.0.1:1", pendingPollMs: options.pollMs ?? 60000, ...extra,
      antigravityAgentApi: { connectionFile, sessions: [session], pendingInteractions: {
        enabled: options.enabled ?? true, readOnly: options.readOnly ?? false } } });
    origin = "http://127.0.0.1:" + await listen(gateway.server);
  }
  t.after(async () => { await gateway?.close(); hub.closeAllConnections(); await new Promise(resolve => hub.close(resolve)); });
  await start();
  const request = (suffix = "", opts = {}) => fetch(origin + path + suffix, { ...opts,
    headers: { "X-Pocket-App-Key": key, ...opts.headers } });
  const read = async suffix => (await request(suffix)).json();
  const submit = (id, data) => request("/" + id + "/answer", { method: "POST", body: JSON.stringify(data) });
  const card = async () => {
    const { items: [first] } = await read("");
    return (await read("/" + first.interactionId)).interaction;
  };
  return { start, state, request, read, card, submit, owner };
}
function submission(c, operationId = "operation-1234") {
  const [first, multi, last] = c.question.items;
  return { operationId, expectedRevision: c.revision, answer: { kind: "question", items: [
    { id: multi.id, optionIds: ["a","b"], text: "extra" }, { id: first.id, optionIds: ["2"] }, { id: last.id, skipped: true },
  ] } };
}

test("only complete native waiting questions produce cards and writes follow declared choices", () => {
  const s = step();
  assert.equal(decodeQuestion({ ...s, metadata: {} }, session, "owner", true), undefined);
  for (const key of ["cascadeId","trajectoryId","stepIndex"]) {
    const invalid = structuredClone(s); delete invalid.metadata.sourceTrajectoryStepInfo[key];
    assert.equal(decodeQuestion(invalid, session, "owner", true), undefined);
  }
  assert.equal(decodeQuestion({ ...s, generic: { name: "ask_question" } }, session, "owner", true), undefined);
  assert.equal(decodeQuestion({ ...s, status: "CORTEX_STEP_STATUS_CLEARED" }, session, "owner", true).item, undefined);
  const { item } = decodeQuestion(s, session, "owner", true);
  assert.deepEqual(item.question.items.map(q => q.mode), ["single","multi","text"]);
  assert.equal(item.question.items[1].options[0].recommended, true);
  const answer = submission(item).answer;
  validateAnswer(item, answer);
  for (const bad of [{ optionIds: ["missing"] }, { optionIds: ["a","a"] }, { skipped: true }, { text: "题".repeat(3000) }]) {
    const copy = structuredClone(answer); Object.assign(copy.items[0], bad);
    assert.throws(() => validateAnswer(item, copy), { code: "INVALID_ANSWER" });
  }
  assert.throws(() => validateAnswer(item, { ...answer, items: [answer.items[1],answer.items[1],answer.items[2]] }));
  const approval = { kind: "approval", approval: { decisions: [{ id: "deny" }] } };
  validateAnswer(approval, { kind: "approval", decision: "deny" });
  assert.throws(() => validateAnswer(approval, { kind: "approval", decision: "allow_once" }));
});

test("mobile whitelist fixes methods, raw targets, body budget and global stream", () => {
  const dismiss = path + "/pi_test/dismiss";
  assert.equal(permitted("POST", dismiss), true);
  assert.equal(requestLimit("POST", dismiss), 16384);
  assert.equal(permitted("GET", dismiss), false);
  assert.equal(permitted("POST", dismiss + "?mode=delete"), false);
  assert.ok(streamPath.test(path + "/stream"));
  assert.equal(requestLimit("POST", path + "/pi_test/answer"), 16384);
  for (const [method, suffix] of [["GET","?unknown=1"],["GET","?status=pending&status=pending"],
    ["GET","/pi_%252f"],["POST","/pi_test/answer?x=1"],["POST","/stream"],["GET","/operations"],["GET","/../health"]])
    assert.equal(permitted(method, path + suffix), false);
});

for (const mode of ["skip", "delete"]) test(mode + " retracts over resumed SSE and survives owner rediscovery", async t => {
  const f = await environment(t), page = await f.read("");
  const [c] = page.items;
  const path = "/" + c.interactionId + "/dismiss";
  const input = { mode, expectedRevision: c.revision, operationId: "dismiss-test" };
  const send = async data => f.request(path, { method: "POST", body: JSON.stringify(data) });
  assert.equal((await send({ ...input, operationId: "wrong-revision", expectedRevision: c.revision + 1 })).status, 409);
  assert.equal((await send({ ...input, mode: "invalid" })).status, 400);
  const res = await send(input);
  assert.equal(res.status, 200);
  const receipt = await res.json();
  assert.equal(receipt.interaction.state, mode === "skip" ? "skipped" : "deleted");
  assert.deepEqual(await (await send(input)).json(), receipt);
  assert.equal((await send({ ...input, mode: mode === "skip" ? "delete" : "skip" })).status, 409);
  const stream = await f.request("/stream", { headers: { "Last-Event-ID": page.feedId + ":" + page.pendingRevision },
    signal: AbortSignal.timeout(3000) });
  const reader = stream.body.getReader();
  let frame = "";
  while (!frame.includes("data: ")) frame += Buffer.from((await reader.read()).value).toString();
  assert.match(frame, /pending_interaction\.cleared/);
  assert.ok(frame.includes(c.interactionId));
  await reader.cancel();
  await f.start();
  assert.deepEqual((await f.read("")).items, []);
  assert.deepEqual(await (await send(input)).json(), receipt);
  assert.deepEqual(await f.read("/operations/" + input.operationId), receipt);
  assert.equal((await f.request("/" + c.interactionId)).status, mode === "skip" ? 200 : 410);
  assert.equal((await f.read("?status=all")).items.length, mode === "skip" ? 1 : 0);
  assert.deepEqual(f.state.writes, []);
});

test("authenticated LAN answers use native triple, durable CAS receipts and snapshot pagination", async t => {
  const f = await environment(t);
  f.state.rows.push(step(26), { ...step(91), status: "CORTEX_STEP_STATUS_CLEARED" });
  await f.start();
  assert.equal((await f.request("", { headers: { "X-Pocket-App-Key": "other" } })).status, 401);
  const page = await f.request("?limit=1"), first = await page.json();
  assert.ok(Number.isSafeInteger(first.pendingRevision) && first.pendingRevision > 0);
  assert.equal(Object.hasOwn(first, "asOfSeq"), false);
  assert.equal(first.items.length, 1); assert.ok(first.nextCursor);
  assert.equal((await f.request("?limit=1", { headers: { "If-None-Match": page.headers.get("etag") } })).status, 304);
  const c = (await f.read("/" + first.items[0].interactionId)).interaction, data = submission(c);
  assert.equal((await f.submit(c.interactionId, { ...data, expectedRevision: undefined })).status, 400);
  const accepted = await (await f.submit(c.interactionId, data)).json();
  assert.equal(accepted.interaction.state, "answered");
  assert.equal(f.state.writes.length, 1);
  const { cascadeId, interaction } = f.state.writes[0];
  assert.equal(cascadeId, session); assert.equal(interaction.trajectoryId, "child-trajectory");
  assert.ok([23,26].includes(interaction.stepIndex));
  assert.deepEqual(interaction.askQuestion.responses.map(r => [r.question,r.selectedOptionIds,r.writeInResponse,r.skipped]),
    [["Pick one", ["2"], "", false], ["Choose several", ["a","b"], "extra", false], ["Comment", [], "", true]]);
  const page2 = await f.read("?limit=1&cursor=" + first.nextCursor);
  assert.equal(page2.pendingRevision, first.pendingRevision); assert.equal(page2.nextCursor, null);
  assert.equal((await f.read("?status=answered")).items.length, 1);
  assert.equal((await f.read("?sessionId=other")).items.length, 0);
  assert.equal((await f.submit(c.interactionId, { ...data, expectedRevision: 999 })).status, 409);
  await f.start();
  assert.deepEqual(await (await f.submit(c.interactionId, data)).json(), accepted);
  assert.deepEqual(await f.read("/operations/" + data.operationId), accepted);
  const reordered = structuredClone(data);
  reordered.answer.items.reverse();
  reordered.answer.items.find(i => i.optionIds?.length === 2).optionIds.reverse();
  assert.deepEqual(await (await f.submit(c.interactionId, reordered)).json(), accepted);
  assert.equal((await f.read("")).feedId, first.feedId); assert.equal(f.state.writes.length, 1);
});

test("desktop wins before mobile submit, old and withdrawn questions disappear over resumed SSE", async t => {
  const f = await environment(t, { pollMs: 40 });
  const c = await f.card(), page = await f.read("");
  completed(f.state.rows[0], [{ selectedOptionIds: ["1"] }]);
  const response = await f.submit(c.interactionId, submission(c));
  const receipt = await response.json();
  assert.equal(response.status, 409); assert.equal(receipt.error, "INTERACTION_RESOLVED");
  assert.equal(receipt.interaction.state, "dismissed_on_desktop"); assert.equal(f.state.writes.length, 0);
  async function event(cursor) {
    const r = await f.request("/stream", { headers: { "Last-Event-ID": cursor }, signal: AbortSignal.timeout(3000) });
    const reader = r.body.getReader(); let text = "";
    while (!text.includes("data: ")) text += Buffer.from((await reader.read()).value).toString();
    await reader.cancel(); return text;
  }
  const frame = await event(page.feedId + ":" + page.pendingRevision);
  assert.match(frame, /pending_interaction\.resolved/); assert.match(frame, /"priority":"blocking"/);
  assert.ok(!frame.includes("Pick one"));
  assert.match(await event("old-feed:1"), /pending_interaction\.reset/);
  const after = await f.read("");
  f.state.rows.push(step(99));
  const live = await event(after.feedId + ":" + after.pendingRevision);
  assert.match(live, /pending_interaction\.upsert/);
  f.state.rows.at(-1).status = "CORTEX_STEP_STATUS_CLEARED";
  assert.match(await event(live.match(/id: ([^\n]+)/)[1]), /pending_interaction\.cleared/);
});

test("pending native approvals remain visible even when the owner cannot accept writes", async t => {
  const f = await environment(t, { readOnly: true });
  const approval = step();
  delete approval.generic;
  approval.requestedInteraction = { runCommand: {} };
  approval.runCommand = { proposedCommandLine: "echo fixture", cwd: "D:/qa" };
  f.state.rows = [approval];
  await f.start();
  const card = (await f.read("")).items.find(c => c.kind === "approval");
  assert.ok(card);
  for (const mode of ["skip", "delete"]) {
    const response = await f.request("/" + card.interactionId + "/dismiss", { method: "POST",
      body: JSON.stringify({ mode, expectedRevision: card.revision, operationId: "protect-" + mode }) });
    assert.equal((await response.json()).error, "DISMISS_NOT_ALLOWED");
  }
  assert.equal((await f.read("/" + card.interactionId)).interaction.state, "pending");
  assert.deepEqual(f.state.writes, []);
});

test("ambiguous native write survives reconnect and SQLite restart without another dispatch", async t => {
  const f = await environment(t);
  const c = await f.card(), data = submission(c);
  const gate = Promise.withResolvers(), arrived = Promise.withResolvers();
  f.state.onWrite = async res => { arrived.resolve(); await gate.promise; res.destroy(); };
  const submitting = f.submit(c.interactionId, data);
  await arrived.promise;
  assert.equal((await f.submit(c.interactionId, data)).status, 202);
  const conflict = await f.submit(c.interactionId, { ...data, operationId: "concurrent-other" });
  assert.equal((await conflict.json()).error, "INTERACTION_IN_FLIGHT");
  gate.resolve();
  assert.equal((await submitting).status, 202);
  await f.start();
  assert.equal((await f.submit(c.interactionId, data)).status, 202);
  assert.equal((await f.read("/" + c.interactionId)).interaction.canAnswer, false);
  completed(f.state.rows[0], f.state.writes[0].interaction.askQuestion.responses);
  await f.start(); await f.read("");
  const reconciled = await f.read("/operations/" + data.operationId);
  assert.equal(reconciled.interaction.terminalReason, "closed_origin_unknown");
  assert.equal(f.state.writes.length, 1);
});

test("a native desktop write between preflight and dispatch returns the winner even after LS reports 500", async t => {
  const f = await environment(t);
  const c = await f.card(), input = submission(c);
  f.state.onWrite = (res, body) => {
    const responses = structuredClone(body.interaction.askQuestion.responses);
    responses[0].selectedOptionIds = ["1"];
    completed(f.state.rows[0], responses);
    res.writeHead(500).end('{"code":"unknown"}');
  };
  const first = await f.submit(c.interactionId, input);
  const receipt = await first.json();
  assert.equal(first.status, 409); assert.equal(receipt.interaction.state, "dismissed_on_desktop");
  assert.deepEqual(await (await f.submit(c.interactionId, input)).json(), receipt);
});

test("reissued question at the same source index supersedes its prior callback", async t => {
  const f = await environment(t);
  f.state.rows[0] = step(0);
  f.state.rows[0].metadata.toolCall = { id: "first", name: "ask_question" };
  await f.start();
  const first = await f.card();
  f.state.rows[0].metadata.toolCall.id = "second";
  const stale = await f.submit(first.interactionId, submission(first));
  assert.equal((await stale.json()).interaction.state, "superseded");
  await f.start();
  const replacement = await f.card();
  assert.notEqual(replacement.interactionId, first.interactionId);
  await f.submit(replacement.interactionId, submission(replacement, "new-callback"));
  assert.equal(f.state.writes[0].interaction.stepIndex, 0);
});

test("missing tail or changed IDE owner keeps the old binding read-only", async t => {
  const f = await environment(t);
  const original = await f.card();
  f.state.rows = [];
  const unavailable = await f.submit(original.interactionId, submission(original));
  assert.equal(unavailable.status, 503);
  assert.equal((await f.read("/" + original.interactionId)).interaction.availability, "stale");
  f.state.rows = [step()];
  await f.start();
  const restored = await f.card();
  assert.equal(restored.interactionId, original.interactionId); assert.ok(restored.canAnswer);
  await f.owner("new-owner");
  assert.equal((await f.submit(restored.interactionId, submission(restored, "owner-switched"))).status, 503);
  assert.deepEqual(f.state.writes, []);
});

test("dispatching survives an interrupted writer and retention advances the persistent cursor floor", async () => {
  const parent = process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-tests");
  await mkdir(parent, { recursive: true });
  const file = join(await mkdtemp(join(parent, "pending-recovery-")), "pending.sqlite");
  let db = pendingStore(file);
  const native = decodeQuestion(step(), session, "owner", true);
  const card = db.transaction(() => db.save(null, native.binding, native.key, { ...native.item, state: "pending" }));
  db.reserve("operation-crash", card.interactionId, "signature");
  db.close(); db = pendingStore(file);
  try {
    assert.equal(db.active(card.interactionId).stage, "reconciling");
    assert.equal(db.receipt(db.op("operation-crash")).status, 202);
    db.transaction(() => {
      db.save(db.get(card.interactionId), native.binding, native.key, { state: "expired" });
      db.finish("operation-crash", 409, { error: "INTERACTION_RESOLVED" });
    });
    const high = db.seq(); db.prune(Date.now() + 8 * 86400_000);
    assert.equal(db.floor(), high); assert.equal(db.seq(), high); assert.ok(db.gone(card.interactionId));
    assert.equal(db.eventsAfter(0).length, 0); assert.equal(db.op("operation-crash"), undefined);
    assert.equal(db.transaction(() => db.save(null, native.binding, native.key, native.item)), undefined);
  } finally { db.close(); }
});

test("changed native choices and paused writes fail before dispatch, feature flags govern discovery", async t => {
  const f = await environment(t); const c = await f.card();
  f.state.rows[0].askQuestion = { questions: [{ question: "New?", options: [] }] };
  const change = await f.submit(c.interactionId, submission(c));
  assert.equal((await change.json()).error, "INTERACTION_CHANGED");
  await f.start({ holdSessionWrites: true });
  const latest = await f.card(); assert.equal(latest.canAnswer, false);
  assert.equal((await f.submit(latest.interactionId, { ...submission(c, "paused-write"), expectedRevision: latest.revision })).status, 503);
  assert.equal(f.state.writes.length, 0);
  const ro = await environment(t, { readOnly: true });
  assert.equal((await ro.card()).canAnswer, false);
  const off = await environment(t, { enabled: false });
  assert.deepEqual((await off.read("")).items, []);
});
