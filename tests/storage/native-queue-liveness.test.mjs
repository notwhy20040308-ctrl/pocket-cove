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

test("a current Codex queue admission stays pending past a day and survives a brief read failure", async t => {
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
      return res.end(JSON.stringify({ result: { data: [{ id: liveTicket }], nextCursor: "more" } }));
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
  const send = (id, ticket) => store.send(sessionId, id, id, () => {},
    () => ({ admissionId: ticket, ticket }), { mode: "queue", canReconcile: true });
  const live = await send("live", liveTicket);
  await send("unverified", "other-ticket");
  await tick(23 * hour + 1000);
  await tick(2 * hour);

  worker.stop();
  await store.close();
  start();
  assert.deepEqual(store.pendingSnapshot(sessionId).pendingOperations.map(row => row.reference), [live.reference]);
  assert.equal(store.getReference(live.reference).receiptState, "queued");
  assert.equal(store.cancelableAdmissionId(sessionId, "live"), liveTicket);

  unavailable = true;
  await tick(21 * hour);
  assert.equal(queueReadFailures, 1);
  assert.equal(store.getReference(live.reference).receiptState, "queued");
  unavailable = false;
  await tick(60_000);

  historyFact = { state: "completed", operationId: "live", sessionId, admissionId: liveTicket, inputId: "native-input" };
  await tick(2 * hour);
  assert.equal(store.getReference(live.reference).receiptState, "completed");
});
