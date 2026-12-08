import assert from 'node:assert/strict';
import { once } from 'node:events';
import { appendFile, mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { createAgentControl } from '../gateway/create-agent-control.mjs';
import { codexWorkFact } from '../gateway/adapters/codex/adapter.mjs';
import { codexPlatform } from '../gateway/adapters/codex/index.mjs';
import { operations } from '../gateway/storage/operations.mjs';
import { sessionDelivery } from '../gateway/application/session-delivery.mjs';
import { createCoordination } from '../gateway/application/coordination.mjs';
import { test } from 'node:test';
import { HttpError } from '../gateway/shared/common.mjs';
import { tmpdir } from "node:os";

function deliveryFixture(store, adapter, files, capabilities = {}) {
  const platform = { session: adapter, capabilities };
  const registry = { get: () => platform, parse: () => ({ platform, id: "test" }) };
  return createCoordination({ registry, files, deliveries: store });
}

test("a temporary Codex owner read failure or unknown turn keeps the gateway head editable", async t => {
  let now = 0, status = "running", outage = false;
  const store = operations(":memory:", () => now);
  t.after(() => store.close());
  const delivered = [];
  const peer = deliveryFixture(store, {
    prepareSend() { return { acceptsRunningQueue: true }; },
    describe() {
      if (outage) throw Error("owner read timed out");
      return { status, activeSubagentCount: 2 };
    },
    validateSend() {},
    send(_id, text) { delivered.push(text); return { admissionId: "native" }; },
  }, undefined, codexPlatform.capabilities).peer("fixture:test");
  const send = () => peer.enqueue({ clientOpId: "follow-up", text: "after the foreground" });
  let state = await send();
  assert.equal(state.waitReason, "WAITING_FOR_ACTIVE_TURN");
  outage = true;
  now += 31000;
  assert.equal((await send()).waitReason, "WAITING_FOR_NATIVE_OWNER");
  status = "unknown"; outage = false; now += 31000;
  assert.equal((await send()).waitReason, "WAITING_FOR_NATIVE_OWNER");
  assert.equal(store.hasCancelableQueue("fixture:test"), true);
  assert.deepEqual(delivered, []);
  status = "idle"; now += 31000;
  assert.equal((await send()).queueDisposition, "native_queued");
  assert.deepEqual(delivered, ["after the foreground"]);
});

test("waiting with a queue start dispatches an immediate new turn once and checks for a competing turn", async (t) => {
  const store = operations(":memory:", Date.now);
  t.after(() => store.close());
  const deliveries = [];
  let turnId = null, startDuringPreparation = false, idleQueueStart = true;
  const peer = deliveryFixture(store, {
    describe: () => ({ agent: "antigravity", id: "antigravity:test", updatedAt: new Date().toISOString(),
      writable: true, status: "waiting", currentTurnId: turnId, idleQueueStart, steerSupported: true }),
    validateSend() {
      if (startDuringPreparation) turnId = "new-foreground";
    },
    send(_id, _text, op) {
      deliveries.push(op);
      return { applied: true, turnId: "started-by-phone" };
    },
  }).peer("antigravity:test");
  const send = operationId => peer.steer({ operationId, expectedTurnId: null, text: "Start now" });
  const receipt = await send("waiting-immediate");
  assert.equal(receipt.receiptState, "applied");
  assert.equal((await send("waiting-immediate")).reference, receipt.reference);
  assert.deepEqual(deliveries, ["waiting-immediate"]);

  const queued = await peer.enqueue({ clientOpId: "waiting-queue", text: "Continue now" });
  assert.equal(queued.receiptState, "applied");
  idleQueueStart = false;
  await assert.rejects(send("waiting-unknown"), { code: "STEER_UNAVAILABLE" });
  idleQueueStart = true;
  startDuringPreparation = true;
  await assert.rejects(send("waiting-raced"), { code: "TURN_CHANGED" });
  assert.deepEqual(deliveries, ["waiting-immediate", "waiting-queue"]);
});

test("recovery rejects an expired attachment once and wakes its deferred successor", async t => {
  t.mock.timers.enable({ apis: ["setInterval"] });
  let now = 0;
  const store = operations(":memory:", () => now);
  const sent = [];
  const adapter = {
    describe: async () => ({ status: "running" }),
    validateSend() {},
    send(_id, _text, op) { sent.push(op); return { nativeAccepted: true }; },
  };
  let resolutions = 0;
  const coordination = deliveryFixture(store, adapter, {
    resolve() { resolutions++; throw new HttpError(404, "ATTACHMENT_NOT_FOUND", "附件已过期"); },
  }, { attachmentMode: "local_path" });
  const session = "fixture:test";
  const peer = coordination.peer(session);
  // A previous gateway stored the attachment-expanded transport hash before deferring.
  await store.send(session, "head", "one", () => { throw new HttpError(409, "WAITING_FOR_ACTIVE_TURN", "busy"); },
    () => assert.fail(), { mode: "queue", attachmentIds: ["expired"], expectedText: "one\n附件\nold path" });
  now = 700;
  const behind = await peer.enqueue({ clientOpId: "behind", text: "two" });
  assert.equal(behind.waitingAhead, store.get("head").reference);
  adapter.describe = async () => ({ status: "idle" });
  const worker = sessionDelivery({ coordination, sends: store });
  try {
    now = 1000;
    t.mock.timers.tick(250);
    await worker.settled();
    assert.equal(store.get("head").receiptState, "rejected");
    assert.equal(store.get("head").reasonCode, "ATTACHMENT_NOT_FOUND");
    assert.deepEqual(store.pendingRecovery(4).map(row => row.clientOpId), ["behind"]);
    for (let tick = 0; tick < 3; tick++) {
      t.mock.timers.tick(250);
      await worker.settled();
    }
    assert.deepEqual(sent, ["behind"]);
    assert.equal(resolutions, 1);
    await assert.rejects(Promise.resolve().then(() => peer.steer({ operationId: "steer", expectedTurnId: null, text: "one", attachmentIds: ["expired"] })),
      { code: "ATTACHMENT_NOT_FOUND" });
    assert.equal(store.get("steer").receiptState, "rejected");
  } finally { worker.stop(); await store.close(); }
});

test("a promote racing a claimed dispatch leaves the original delivery in control", async t => {
  const store = operations(":memory:");
  t.after(() => store.close());
  const claimed = Promise.withResolvers(), finish = Promise.withResolvers();
  const raw = { id: "fixture:test", agent: "fixture", status: "idle", writable: true, idleQueueStart: true };
  const sent = [];
  const adapter = {
    describe: async () => raw, validateSend() {},
    async send(_id, text) { sent.push(text); claimed.resolve(); await finish.promise; return { applied: true }; },
  };
  const coordination = deliveryFixture(store, adapter);
  const delivery = sessionDelivery({ coordination, sends: store });
  t.after(delivery.stop);
  const submission = coordination.peer(raw.id).enqueue({ clientOpId: "original", text: "send once" });
  try {
    await claimed.promise;
    const [row] = store.pendingSnapshot(raw.id, [], { canSteer: true, hasCancelNative: true }).pendingOperations;
    assert.deepEqual([row.canCancel, row.canPromote], [false, false]);
    assert.equal((await delivery.queueAction(raw.id, "original", "promote")).changed, false);
  } finally {
    finish.resolve();
    await submission;
  }
  assert.deepEqual(sent, ["send once"]);
});

for (const asyncFailure of [false, true]) {
  test(`worker records unexpected ${asyncFailure ? "asynchronous" : "synchronous"} preparation failures`, async t => {
    t.mock.timers.enable({ apis: ["setInterval"] });
    let now = 0;
    const store = operations(":memory:", () => now);
    await store.send("fixture:test", "orphan", "input", () => { throw new HttpError(409, "WAITING_FOR_ACTIVE_TURN", "busy"); },
      () => assert.fail(), { mode: "queue" });
    let calls = 0;
    const coordination = { peer() { return { send() {
      calls++;
      const error = new HttpError(404, "SESSION_NOT_FOUND", "gone");
      if (asyncFailure) return Promise.reject(error);
      throw error;
    } }; } };
    const worker = sessionDelivery({ coordination, sends: store });
    try {
      now = 1000;
      for (let tick = 0; tick < 2; tick++) {
        t.mock.timers.tick(250);
        await worker.settled();
      }
      assert.equal(store.get("orphan").reasonCode, "SESSION_NOT_FOUND");
      assert.equal(calls, 1);
    } finally { worker.stop(); await store.close(); }
  });
}

test("running queue follows session facts, adapter defaults and explicit native admission without an ID", async t => {
  let now = 0;
  const store = operations(":memory:", () => now);
  t.after(() => store.close());
  const raw = { id: "fixture:test", agent: "fixture", status: "running", writable: true };
  const sent = [];
  const adapter = {
    describe(id) { assert.equal(id, "test"); return raw; },
    page() { assert.fail("queue admission read a transcript page"); },
    validateSend() {}, canReconcile: () => true,
    send(_id, _text, op) { sent.push(op); return op === "a" ? { queueDisposition: "accepted" } : { nativeAccepted: true }; },
  };
  const peer = deliveryFixture(store, adapter, undefined, { acceptsRunningQueue: true }).peer(raw.id);
  const enqueue = clientOpId => peer.enqueue({ clientOpId, text: clientOpId });
  assert.equal((await peer.describe()).sendModes.wait.queueBehavior, "direct_native");
  for (const id of ["a", "b", "c"]) {
    const result = await enqueue(id);
    assert.equal(result.admissionId, undefined);
    assert.equal(result.queueDisposition, "native_queued");
    assert.ok(result.nextObservationAt);
  }
  assert.deepEqual(sent, ["a", "b", "c"]);
  now += 180_000;
  assert.equal(store.settleUnconfirmed(raw.id, "a"), false);
  adapter.acceptsRunningQueue = async id => { assert.equal(id, "test"); return false; };
  assert.equal((await peer.describe()).sendModes.wait.queueBehavior, "wait_turn_end");
  raw.acceptsRunningQueue = true;
  assert.equal((await peer.describe()).sendModes.wait.queueBehavior, "direct_native");
  assert.equal((await enqueue("d")).queueDisposition, "native_queued");
  raw.acceptsRunningQueue = false;
  assert.equal((await enqueue("e")).waitReason, "WAITING_FOR_ACTIVE_TURN");
  assert.deepEqual(sent, ["a", "b", "c", "d"]);
  now += 500;
  assert.equal((await enqueue("f")).waitReason, "WAITING_FOR_QUEUE_HEAD");
  raw.acceptsRunningQueue = true;
  now += 500;
  assert.equal((await enqueue("e")).queueDisposition, "native_queued");
  assert.deepEqual(store.pendingRecovery(4).map(row => row.clientOpId), ["f"]);
  assert.equal((await enqueue("f")).queueDisposition, "native_queued");
});

test("ISS-042 reconciles a provisional ticket for a session's first message with its exact native input", async t => {
  const store = operations(":memory:");
  t.after(() => store.close());
  const sessionId = "codex:first-message", operationId = "create-first-message";
  await store.send(sessionId, operationId, "First task", () => {}, () => ({
    ticket: "submission-id", startUnconfirmed: true,
  }), { canReconcile: true });
  const fact = { sessionId, operationId, state: "applied", nativeRef: "msg-first", inputId: "msg-first" };
  for (const incomplete of [fact, { ...fact, observedText: "Different task" },
    { ...fact, inputId: undefined, observedText: "First task" }]) {
    store.observe(operationId, incomplete);
    assert.equal(store.pendingSnapshot(sessionId).pendingOperations[0]?.operationId, operationId);
  }
  store.observe(operationId, { ...fact, observedText: "First task" });
  assert.equal(store.get(operationId).nativeRef, "msg-first");
  assert.equal(store.get(operationId).receiptState, "applied");
  assert.deepEqual(store.pendingSnapshot(sessionId).pendingOperations, []);
});

for (const startUnconfirmed of [true, false]) {
  test(`ISS-041 reconciles a historical first admission after restart and follows only its interrupted turn (startUnconfirmed=${startUnconfirmed})`, async t => {
    const root = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
    await mkdir(root, { recursive: true });
    const dir = await mkdtemp(join(root, "first-admission-"));
    const file = join(dir, "operations.sqlite"), log = join(dir, "rollout.jsonl");
    const id = "first-admission", session = "codex:" + id, op = "create-first-admission";
    const text = "Run the first task", admissionId = "submission-1";
    const first = operations(file);
    const { reference } = await first.send(session, op, text, () => {}, () => ({ admissionId, startUnconfirmed }), { canReconcile: true });
    await first.close();
    const store = operations(file);
    t.after(() => store.close());
    const event = (type, turn_id, extra) => ({ type: "event_msg", payload: { type, turn_id, ...extra } });
    const input = (id, ref, body) => ({ type: "response_item", payload: { type: "message", role: "user", id,
      content: [{ type: "input_text", text: `【AgentPocket ${ref}】\n${body}` }] } });
    const lines = (...rows) => rows.map(row => JSON.stringify(row)).join("\n") + "\n";
    const scan = () => codexWorkFact(log, id, op, reference, undefined, true, false, store.observationContext(op));
    const read = () => store.get(op);

    assert.equal(read().requestedMode, undefined);
    await writeFile(log, lines(event("task_started", "turn-a"), input("msg-original", reference, "Different task")));
    store.observe(op, await scan());
    assert.equal(read().receiptState, "queued");
    const original = lines(event("task_started", "turn-a"), input("msg-original", reference, text));
    const continued = lines(event("turn_aborted", "turn-a"), event("task_started", "turn-b"));
    await writeFile(log, original + continued + lines(input("msg-copy", reference, text)));
    assert.equal(await scan(), undefined, "two matching inputs in different turns cannot bind an unclaimed admission");

    await writeFile(log, original);
    const matched = await scan();
    for (const incomplete of [{ ...matched, turnId: undefined }, { ...matched, observedText: undefined }]) {
      store.observe(op, incomplete);
      assert.equal(read().receiptState, "queued");
    }
    store.observe(op, matched);
    assert.equal(read().receiptState, "applied");
    assert.deepEqual(store.observationContext(op), { admissionId, inputId: "msg-original", turnId: "turn-a", nativeTarget: undefined });
    assert.equal(read().nativeRef, admissionId);
    store.observe(op, { state: "completed", operationId: op, sessionId: session, nativeRef: "msg-original",
      inputId: "msg-original", observedText: text, turnId: "turn-b", result: "Other turn's result" });
    assert.equal(read().receiptState, "applied");

    await appendFile(log, continued + lines(input("msg-continued", "P-2", text),
      event("task_complete", "turn-b", { last_agent_message: "Other turn's result" })));
    store.observe(op, await scan());
    assert.equal(read().receiptState, "completed");
    assert.equal(read().turnId, "turn-a");
    assert.equal(read().turnOutcome, "interrupted");
    assert.equal(read().result, undefined);
    assert.deepEqual(store.pendingSnapshot(session).pendingOperations, []);
  });
}

test("ISS-037 restores only a matching native queue entry after 180 seconds and preserves late observation", async t => {
  let now = Date.now();
  const store = operations(":memory:", () => now);
  t.after(() => store.close());
  const session = "antigravity:long-turn", id = "long-turn-input", text = "Still queued";
  const { reference } = await store.send(session, id, text, () => {}, () => ({}),
    { mode: "queue", canReconcile: true, expectedText: text });
  const [awaiting] = store.pendingSnapshot(session, [], { canSteer: true, hasCancelNative: true }).pendingOperations;
  assert.deepEqual([awaiting.canCancel, awaiting.canPromote], [false, false]);
  now += 180_000;
  assert.equal(store.settleUnconfirmed(session, id), true);
  const receipt = store.get(id);
  const snapshot = inputs => store.pendingSnapshot(session, inputs).pendingOperations;
  assert.deepEqual(snapshot([{ reference, text: "Edited in the desktop" }]), []);
  assert.deepEqual(snapshot([]), []);
  const confirmed = [{ reference, text }];
  assert.deepEqual(snapshot(confirmed).map(op => [op.operationId, op.receiptState]), [[id, "queued"]]);
  const [late] = store.pendingSnapshot(session, confirmed, { canSteer: true, hasCancelNative: true }).pendingOperations;
  assert.deepEqual([late.canCancel, late.canPromote], [false, false]);
  assert.deepEqual(store.pendingSnapshot("antigravity:other", confirmed).pendingOperations, []);
  assert.deepEqual(store.get(id), receipt);
  now = Date.parse(receipt.nextObservationAt);
  assert.deepEqual(store.takeDue(4).map(op => op.operationId), [id]);
  store.observe(id, { sessionId: session, operationId: id, state: "applied", nativeRef: "step", observedText: text });
  assert.deepEqual(snapshot(confirmed), []);
});

test('ISS-011 protects scoped queue replays and prioritizes live operations within the observation budget', async () => {
  const evidence = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(evidence,{recursive:true});
  const root = await mkdtemp(join(evidence,'queue-invariants-'));
  const file = join(root, 'operations.sqlite');
  const store = operations(file);
  const session = 'antigravity:review-credential-session';
  const original = 'review-work-item';
  const work = { projectId: 'fixture-project', taskId: 'fixture-task', generation: 1 };
  await store.send(session, original, 'test', () => {
    throw new HttpError(409, 'WAITING_FOR_ACTIVE_TURN', 'fixture');
  }, () => assert.fail('no test operation should reach a real platform'), { mode: 'queue', work });

  const crowdedSession = 'antigravity:review-crowded-session';
  for (let index = 0; index < 12; index++) {
    const id = `expired-head-${index}`;
    await store.send(crowdedSession, id, 'test', () => {}, () => ({}), { mode: 'queue', canReconcile: true });
    assert.equal(store.settleUnconfirmed(crowdedSession, id, 0), true);
  }
  await store.send(crowdedSession, 'new-active-head', 'new active input', () => {}, () => ({}), { mode: 'queue', canReconcile: true });
  const {pendingOperations:snapshot,pendingOperationsTruncated} = store.pendingSnapshot(crowdedSession);
  assert.equal(pendingOperationsTruncated,undefined);
  assert.deepEqual(snapshot.map(item => item.operationId), ['new-active-head']);
  assert.equal(store.get('expired-head-0').receiptState, 'uncertain');

  const lostReplySession = 'antigravity:review-lost-reply';
  await assert.rejects(store.send(lostReplySession, 'lost-reply', 'test', () => {}, () => {
    throw new HttpError(502, 'DELIVERY_UNCERTAIN', 'fixture native response lost');
  }, { mode: 'queue', canReconcile: true }));
  await assert.rejects(store.send(lostReplySession, 'without-reconciliation','test',()=>{},()=>{
    throw new HttpError(502, 'DELIVERY_UNCERTAIN', 'fixture without native reconciliation');
  }, {mode:'queue',canReconcile:false}));
  assert(store.pendingSnapshot(lostReplySession).pendingOperations.some(row=>row.operationId==='without-reconciliation'));
  assert.equal(store.get('lost-reply').receiptState, 'uncertain');
  assert.equal(store.pendingSnapshot(lostReplySession).pendingOperations[0]?.operationId, 'lost-reply');
  const settled = store.settleUnconfirmed(lostReplySession, 'lost-reply', 0);
  const db = new DatabaseSync(file);
  const row = db.prepare('SELECT next_check,late_check,wait_reason FROM operations WHERE operation_id=?').get('lost-reply');
  assert.equal(settled,true);
  assert.equal(row.next_check,null, 'the .65 scheduler cannot consume a released receipt');
  assert(row.late_check > Date.now());
  assert.equal(row.wait_reason,'NATIVE_INPUT_UNCONFIRMED');

  db.prepare('UPDATE operations SET next_check=? WHERE outcome IN (?, ?, ?) AND next_check IS NOT NULL').run(Date.now() + 60000, 'accepted', 'uncertain', 'queued');
  db.close();
  await store.close();

  const appKey = 'isolated-app-key-fixture';
  const runtimeToken = 'isolated-runtime-key-fixture';
  const run = await createAgentControl({
    appKey, runtimeToken, stateDir: root, codexHome: join(root, 'codex'),
    antigravityBrain: join(root, 'brain'), antigravityUsageSnapshot: null,
  });
  try {
    run.server.listen(0, '127.0.0.1');
    await once(run.server, 'listening');
    const base = 'http://127.0.0.1:' + run.server.address().port;
    run.runtimeServer.listen(0, '127.0.0.1');
    await once(run.runtimeServer, 'listening');
    const runtime = 'http://127.0.0.1:' + run.runtimeServer.address().port;
    const actionId = 'review-action-operation';
    const post = async (prefix, token) => {
      const response = await fetch((prefix === '/api/runtime/v1' ? runtime : base) + prefix + '/sessions/' + encodeURIComponent(session) + '/messages', {
        method: 'POST', headers: token ? { authorization: 'Bearer ' + token } : {},
        body: JSON.stringify({ operationId: actionId, queueAction: { action: 'cancel', operationId: original } }),
      });
      return { status: response.status, body: await response.json() };
    };
    const unauthenticated = await post('/api/agents', undefined);
    const app = await post('/api/agents', appKey);
    const replay = await post('/api/runtime/v1', runtimeToken);
    const read = async id => {
      const reply = await fetch(runtime + '/api/runtime/v1/operations/' + id, {
        headers: { authorization: 'Bearer ' + runtimeToken },
      });
      return { status: reply.status, body: await reply.json() };
    };
    const originalLookup = await read(original);
    const actionLookup = await read(actionId);
      assert.equal(unauthenticated.status, 401);
    assert.equal(app.status, 200);
    assert.equal(replay.status, 200);
    assert.equal(app.body.operation.work, undefined);
    const appOriginal = await fetch(base + '/api/operations/' + original, { headers: { authorization: 'Bearer ' + appKey } });
    assert.deepEqual((await appOriginal.json()).work, work);
    assert.equal(replay.body.operation.work, undefined);
    assert.equal(originalLookup.body.work, undefined);
    assert.equal(actionLookup.body.result.operation.work, undefined);
  } finally {
    await run.close();
  }

});

test("ISS-011 uses the same timeout with provisional tickets and preserves confirmed admission", async () => {
  const evidence=process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(evidence,{recursive:true});
  const root=await mkdtemp(join(evidence,"codex-provisional-ticket-"));
  let now=Date.now();const file=join(root,"operations.sqlite");
  const first=operations(file,()=>now),session="codex:fixture-shared-queue";
  const start=await first.send(session,"provisional-ticket","Original",()=>{},()=>({ticket:"native-queue-ticket",startUnconfirmed:true}),
    {mode:"queue",canReconcile:true,expectedText:"Original"});
  const confirmed=await first.send(session,"known-ticket","Confirmed",()=>{},()=>({ticket:"native-confirmed-ticket"}),
    {mode:"queue",canReconcile:true,expectedText:"Confirmed"});
  assert.equal(start.startup,"unconfirmed");
  await first.close();
  const resumed=operations(file,()=>now);
  try {
    now+=179_999;assert.equal(resumed.settleUnconfirmed(session,start.operationId),false);
    now+=1;assert.equal(resumed.settleUnconfirmed(session,start.operationId),true);
    assert.equal(resumed.get(start.operationId).receiptState,"uncertain");
    assert.equal(resumed.get(start.operationId).nativeRef,"native-queue-ticket");
    resumed.observe(start.operationId,{state:"queued",sessionId:session,operationId:start.operationId,nativeRef:"native-queue-ticket"});
    assert.equal(resumed.get(start.operationId).receiptState,"uncertain");
    assert.equal(resumed.queueHead(session, confirmed.operationId), undefined);
    assert.equal(resumed.settleUnconfirmed(session,confirmed.operationId),false);
    const late={state:"applied",sessionId:session,operationId:start.operationId,nativeRef:"native-rollout-input"};
    resumed.observe(start.operationId,{...late,observedText:"Other text"});
    assert.equal(resumed.get(start.operationId).receiptState,"uncertain");
    resumed.observe(start.operationId,{...late,observedText:"Original"});
    assert.equal(resumed.get(start.operationId).receiptState,"applied");
    assert.equal(resumed.get(start.operationId).nativeRef,"native-rollout-input");
    now += 60 * 60 * 1000;
    resumed.takeDue(4);
    const paused = resumed.get(start.operationId);
    assert.equal(paused.terminalTracking,"paused");
    assert.equal(resumed.isLateObservation(start.operationId),true);
    resumed.observe(start.operationId,{...late,state:"completed",observedText:"Original",result:"Final"});
    assert.equal(resumed.get(start.operationId).receiptState,"completed");
    assert.equal(resumed.get(start.operationId).result,"Final");
  } finally {await resumed.close();}
});

test("ISS-034 retires legacy unmonitored queued rows older than 24h while keeping active scheduled rows", async () => {
  const { DatabaseSync } = await import("node:sqlite");
  const evidence = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "iss034-legacy-queued-"));
  const file = join(root, "operations.sqlite");
  let now = Date.now();

  const first = operations(file, () => now);
  const session = "codex:legacy-main";
  await first.send(session, "recent-active-op", "Still active", () => {}, () => ({ ticket: "t-active" }), {
    mode: "queue",
    canReconcile: true,
    expectedText: "Still active",
  });
  await first.close();

  // Inject a 5-day-old pre-migration legacy queued row (dispatch_mode=NULL, next_check=NULL, late_check=NULL)
  const raw = new DatabaseSync(file);
  const fiveDaysAgo = now - 5 * 24 * 60 * 60 * 1000;
  raw.prepare(`INSERT INTO operations
    (key, fingerprint, created, operation_id, session_id, updated, outcome, reference, phase, receipt)
    VALUES ('legacy-pa-key', 'fp-pa', ?, 'legacy-pa-id', ?, ?, 'queued', 'P-A', 'recorded', ?)`)
    .run(fiveDaysAgo, session, fiveDaysAgo, JSON.stringify({ ticket: "legacy-ticket" }));
  raw.close();

  const reopened = operations(file, () => now);
  try {
    const snap = reopened.pendingSnapshot(session);
    const ids = snap.pendingOperations.map((op) => op.operationId);
    assert.ok(!ids.includes("legacy-pa-id"), `Legacy zombie P-A leaked into pendingOperations: ${ids}`);
    assert.ok(ids.includes("recent-active-op"), `Active scheduled op should remain in pendingOperations: ${ids}`);
    const verifyBeforeSweep = new DatabaseSync(file);
    const retiredRow = verifyBeforeSweep.prepare("SELECT outcome, queue_disposition FROM operations WHERE reference='P-A'").get();
    verifyBeforeSweep.close();
    assert.equal(retiredRow.outcome, "rejected");
    assert.equal(retiredRow.queue_disposition, "expired");
    assert.equal(reopened.getReference("P-A"), undefined);
  } finally {
    await reopened.close();
  }
});


test("P-36D settles 504-timed-out ticketless steer out of pendingOperations, caps late_check at 1h, and allows explicit skip", async t => {
  t.mock.timers.enable({ apis: ["setInterval"] });
  let now = Date.now();
  const sessionId = "antigravity:p36d-session";
  const store = operations(":memory:", () => now, { observesTicketlessSteer: id => id === sessionId });
  const delivery = sessionDelivery({
    sends: store,
    coordination: {
      peer: () => ({
        async observe() { return undefined; },
      }),
    },
  });
  t.after(async () => {
    delivery.stop();
    await store.close();
  });

  // 1. Simulate 504 UPSTREAM_TIMEOUT on a ticketless steer (P-36D exact failure shape)
  await assert.rejects(
    () => store.send(sessionId, "op-timeout-steer", "连网关都连不上呢", () => {}, () => {
      throw new HttpError(504, "UPSTREAM_TIMEOUT", "等待本机服务超时");
    }, { mode: "steer", canReconcile: true, expectedText: "连网关都连不上呢" }),
    (err) => err.status === 504 && err.code === "UPSTREAM_TIMEOUT",
  );
  assert.equal(store.get("op-timeout-steer").receiptState, "uncertain");
  assert.equal(store.pendingSnapshot(sessionId).pendingOperations.length, 1);

  // After 180s confirmation window, worker settles it to NATIVE_INPUT_UNCONFIRMED and drops it from pendingOperations
  now += 181_000;
  t.mock.timers.tick(250);
  await delivery.settled();
  const settled = store.get("op-timeout-steer");
  assert.equal(settled.receiptState, "uncertain");
  assert.equal(settled.waitReason, "NATIVE_INPUT_UNCONFIRMED");
  assert.deepEqual(store.pendingSnapshot(sessionId).pendingOperations, []);

  // After 1h, late_check stops polling a steer instead of zombie-polling for 24h (P-34K)
  now += 61 * 60 * 1000;
  t.mock.timers.tick(250);
  await delivery.settled();
  assert.equal(store.get("op-timeout-steer").nextObservationAt, undefined);

  // 2. Explicit queueAction(skip) immediately dismisses a fresh uncertain steer and stops observation
  await assert.rejects(
    () => store.send(sessionId, "op-dismiss-steer", "另一条超时插队", () => {}, () => {
      throw new HttpError(504, "UPSTREAM_TIMEOUT", "等待本机服务超时");
    }, { mode: "steer", canReconcile: true, expectedText: "另一条超时插队" }),
    { code: "UPSTREAM_TIMEOUT" },
  );
  assert.equal(store.pendingSnapshot(sessionId).pendingOperations.length, 1);
  const skipped = await delivery.queueAction(sessionId, "op-dismiss-steer", "skip");
  assert.equal(skipped.changed, true);
  assert.equal(skipped.receipt.queueDisposition, "skipped");
  assert.equal(skipped.receipt.nextObservationAt, undefined);
  assert.deepEqual(store.pendingSnapshot(sessionId).pendingOperations, []);
});

test("interrupted Antigravity steer releases pending visibility and still reconciles a late echo", async t => {
  const dir = await mkdtemp(join(tmpdir(), "interrupted-steer-"));
  let now = Date.now();
  const sessionId = "antigravity:test", operationId = "interrupted", text = "Continue the task";
  const open = name => operations(join(dir, name), () => now, { observesTicketlessSteer: id => id === sessionId });
  const source = open("source.sqlite");
  const entered = Promise.withResolvers();
  const release = Promise.withResolvers();
  const result = source.send(sessionId, operationId, text, () => {}, () => {
    entered.resolve();
    return release.promise;
  }, { mode: "steer", canReconcile: true, expectedText: text });
  t.after(async () => { release.resolve({}); await result; await source.close(); });
  await entered.promise;
  const snapshot = new DatabaseSync(join(dir, "source.sqlite"));
  snapshot.prepare("VACUUM INTO ?").run(join(dir, "restart.sqlite"));
  snapshot.close();
  const restarted = open("restart.sqlite");
  t.after(async () => {
    await restarted.close();
    await rm(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 50 });
  });

  assert.equal(restarted.get(operationId).receiptState, "uncertain");
  assert.equal(restarted.pendingSnapshot(sessionId).pendingOperations.length, 1);
  now += 180_000;
  assert.equal(source.settleUnconfirmed(sessionId, operationId), false, "live native call still owns this send");
  assert.deepEqual(restarted.takeDue(4).map(receipt => receipt.operationId), [operationId]);
  assert.equal(restarted.settleUnconfirmed(sessionId, operationId), true);
  assert.equal(restarted.get(operationId).waitReason, "NATIVE_INPUT_UNCONFIRMED");
  assert.deepEqual(restarted.pendingSnapshot(sessionId).pendingOperations, []);

  now += 60_000;
  assert.deepEqual(restarted.takeDue(4).map(receipt => receipt.operationId), [operationId]);
  const evidence = { operationId, sessionId, state: "completed", inputId: "agy-step:321" };
  restarted.observe(operationId, { ...evidence, observedText: "different text" });
  assert.equal(restarted.get(operationId).receiptState, "uncertain");
  restarted.observe(operationId, { ...evidence, observedText: text });
  assert.equal(restarted.get(operationId).receiptState, "completed");
});
