import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { codexDesktop } from "../../gateway/adapters/codex/desktop.mjs";
import { codexSessionCommands } from "../../gateway/adapters/codex/session-commands.mjs";
import { sessionDelivery } from "../../gateway/application/session-delivery.mjs";
import { operations } from "../../gateway/storage/operations.mjs";

async function fixture(t) {
  t.mock.timers.enable({ apis: ["setInterval"] });
  const evidence = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(evidence, { recursive: true });
  const dir = await mkdtemp(join(evidence, "native-queue-liveness-"));
  const controlFile = join(dir, "bridge-ready.json");
  const tokenFile = join(dir, "bridge.auth");
  const thread = "0bc9bfc3-ac8f-4cae-89ff-164de97ce4cd";
  const sessionId = "codex:" + thread;
  const liveTicket = "live-ticket";
  const hour = 60 * 60 * 1000;
  let now = Date.now();
  let unavailable = false;
  let empty = false;
  let queueReadFailures = 0;
  let historyFact;
  let store;
  let worker;
  const server = createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const { method, params } = JSON.parse(Buffer.concat(chunks));
    if (method === "thread/queue/list" && params.threadId === thread && params.limit === 1) {
      if (unavailable) {
        queueReadFailures++;
        return res.writeHead(503).end();
      }
      return res.end(JSON.stringify({ result: empty ? { data: [], nextCursor: null }
        : { data: [{ id: liveTicket }], nextCursor: "more" } }));
    }
    res.writeHead(422).end();
  }).listen(0, "127.0.0.1");
  await once(server, "listening");
  const file = join(dir, "operations.sqlite");
  t.after(async () => {
    worker?.stop();
    await store?.close();
    server.closeAllConnections();
    await new Promise(resolve => server.close(resolve));
    await rm(dir, { recursive: true, force: true });
  });
  await writeFile(tokenFile, "a".repeat(64));
  await writeFile(controlFile, JSON.stringify({ port: server.address().port, pid: process.pid, nativePid: process.pid }));
  const lookup = async () => ({ file: join(dir, "rollout.jsonl") });
  const desktop = codexDesktop({ codexNativeDesktop: { controlFile, tokenFile, sessions: [thread] } }, lookup);
  const adapter = codexSessionCommands({ desktop, get: lookup, bridge: { has: () => false }, config: {},
    codexWorkFact: (_file, _thread, operationId) => operationId === "live" ? historyFact : undefined });
  const start = () => {
    store = operations(file, () => now);
    worker = sessionDelivery({ sends: store, coordination: { peer: () => ({
      observe(id) {
        return adapter.observe(thread, id, store.get(id)?.reference, undefined, false, undefined,
          store.observationContext(id));
      },
    }) } });
  };
  const tick = async delta => {
    now += delta;
    t.mock.timers.tick(250);
    await worker.settled();
  };
  start();
  return { get store() { return store; }, sessionId, tick, hour, liveTicket,
    get queueReadFailures() { return queueReadFailures; },
    restart:async () => { worker.stop(); await store.close(); start(); },
    offline:value => { unavailable = value; }, drain:() => { empty = true; },
    history:value => { historyFact = value; } };
}

test("an unconfirmed inline Codex admission leaves the pending list only after an empty native queue; late history still wins", async t => {
  const f = await fixture(t);
  let dispatched = 0;
  const submit = () => f.store.send(f.sessionId, "live", "hello", () => {}, () => {
    dispatched++;
    return { admissionId:"lost-ticket", startUnconfirmed:true, nativeAccepted:true, idleAdmissionConfirmed:true };
  }, { mode:"steer", canReconcile:true, expectedText:"hello" });
  const send = await submit();
  const waiting = () => f.store.pendingSnapshot(f.sessionId).pendingOperations.map(row => row.reference);
  await f.tick(181000);
  assert.deepEqual(waiting(),[send.reference], "another head with a cursor cannot prove absence");
  f.offline(true);
  await f.tick(31000);
  assert.deepEqual(waiting(),[send.reference]);
  f.offline(false);
  f.drain();
  await f.restart();
  await f.tick(31000);
  assert.deepEqual(waiting(),[]);
  assert.equal(f.store.get("live").receiptState,"uncertain");
  assert.equal(f.store.get("live").waitReason,"NATIVE_INPUT_UNCONFIRMED");
  await assert.rejects(async () => submit(), { code:"DELIVERY_UNCERTAIN" });
  assert.equal(dispatched,1);
  f.history({state:"completed",sessionId:f.sessionId,operationId:"live",desktopInput:true,
    observedText:"hello",turnId:"late-turn",inputId:"late-input"});
  await f.tick(61000);
  assert.equal(f.store.get("live").receiptState,"completed");
});

test("a current Codex queue admission stays pending past a day and survives a brief read failure", async t => {
  const f = await fixture(t);
  const { store, sessionId, tick, hour, liveTicket } = f;
  const send = (id, ticket) => store.send(sessionId, id, id, () => {},
    () => ({ admissionId: ticket, ticket }), { mode: "queue", canReconcile: true });
  const live = await send("live", liveTicket);
  await send("unverified", "other-ticket");
  await tick(23 * hour + 1000);
  await tick(2 * hour);

  await f.restart();
  assert.deepEqual(f.store.pendingSnapshot(sessionId).pendingOperations.map(row => row.reference), [live.reference]);
  assert.equal(f.store.getReference(live.reference).receiptState, "queued");
  assert.equal(f.store.cancelableAdmissionId(sessionId, "live"), liveTicket);

  f.offline(true);
  await tick(21 * hour);
  assert.equal(f.queueReadFailures, 1);
  assert.equal(f.store.getReference(live.reference).receiptState, "queued");
  f.offline(false);
  await tick(60_000);

  f.history({ state: "completed", operationId: "live", sessionId, admissionId: liveTicket, inputId: "native-input" });
  await tick(2 * hour);
  assert.equal(f.store.getReference(live.reference).receiptState, "completed");
});
