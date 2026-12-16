import assert from "node:assert/strict";
import { appendFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { operations } from "../../../gateway/storage/operations.mjs";
import { fixture, id, agId, path, row, jsonl, subscribe, local, response } from "./fixture.mjs";

for (const channel of ["HTTP", "SSE"]) {
  test(channel + " identifies the native echo during write contention and settles it without another send", {timeout: 12000}, async t => {
    const f = await fixture(t);
    const session = "codex:" + id;
    const file = join(f.root, "gateway", "operations.sqlite");
    const ledger = operations(file);
    const db = new DatabaseSync(file);
    t.after(async () => { db.close(); await ledger.close(); });
    const input = "delivery-echo-" + channel;
    const text = "receipt under load";
    let dispatches = 0;
    const send = () => ledger.send(session, input, text, () => {}, () => {
      dispatches++;
      return { ticket: "native-1" };
    });
    const receipt = await send();
    const history = async () => {
      const r = await f.fetcher(path(session));
      const body = await r.json();
      assert.equal(r.status, 200, body.error);
      return body;
    };
    const before = await history();
    assert(before.pendingOperations.some(p => p.id === input));
    const stream = channel === "SSE" ? await subscribe(f.fetcher, path(session,"stream"), before.latestEventId) : null;
    if (stream) t.after(stream.close);
    const visible = () => db.prepare("SELECT history_visible_at FROM operations WHERE operation_id=?").get(input).history_visible_at;
    db.exec("BEGIN IMMEDIATE");
    try {
      await appendFile(f.codexLog, jsonl([row("user","【AgentPocket " + receipt.reference + "】\n" + text,"echo",45)]));
      if (stream) assert.equal((await stream.next("message")).data.operationId,input);
      const page = await history();
      assert.equal(page.messages.filter(m => m.operationId === input).length,1);
      assert(!page.pendingOperations.some(p => p.id === input));
      assert.equal(visible(),null);
      const status = await f.fetcher(path(session,"status"));
      assert.equal(status.status,200);
      assert(!(await status.json()).pendingOperations.some(p => p.id === input));
    } finally { db.exec("ROLLBACK"); }
    const deadline = Date.now() + 3500;
    while (visible() === null && Date.now() < deadline) await delay(180);
    assert(visible() > 0);
    assert.equal((await send()).reference,receipt.reference);
    assert.equal(dispatches,1);
  });
}

test("ledger contention keeps receipts readable and prevents false asynchronous admission", async t => {
  const sent = [];
  const bridge = await local(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    if (req.url === "/sessions/" + agId + "/messages") {
      sent.push(JSON.parse(Buffer.concat(chunks).toString("utf8")));
      return response(res, 202, { ok: true, queued: true, ticket: "ag-queued" });
    }
    return response(res, 404, {});
  });
  t.after(bridge.close);
  const f = await fixture(t, { antigravityBridge: { url: bridge.url, sessions: new Set([agId]) } });
  const db = new DatabaseSync(join(f.root,"gateway","operations.sqlite"));
  t.after(()=>db.close());
  const submit = (opId,text="isolated input") => f.fetcher(path("antigravity:" + agId), {
    method:"POST",headers:{Prefer:"respond-async"},
    body: JSON.stringify({text,operationId:opId})
  });
  const first = await submit("accepted-before-contention");
  assert.equal(first.status,202);
  const receipt = await first.json();
  const deadline = Date.now()+2500;
  while (!sent.length && Date.now()<deadline) await delay(40);
  assert.equal(sent.length,1);
  await delay(60);
  db.exec("BEGIN IMMEDIATE");
  try {
    const replay = await submit("accepted-before-contention");
    assert.equal(replay.status,202);
    assert.equal((await replay.json()).reference,receipt.reference);
    assert.equal((await submit("accepted-before-contention","different")).status,409);
    const busy = await submit("contention-fresh");
    assert.equal(busy.status,503);
    assert.equal((await busy.json()).error,"QUEUE_BUSY");
    assert.equal(sent.length,1);
    assert.equal(db.prepare("SELECT count(*) n FROM operations WHERE operation_id=?").get("contention-fresh").n,0);
  } finally { db.exec("ROLLBACK"); }
  assert.equal((await submit("contention-fresh")).status,202);
  const end = Date.now()+2500;
  while (sent.length < 2 && Date.now()<end) await delay(40);
  assert.equal(sent.length,2);
});

test("a brief writer yields to the event loop at admission and at native acceptance", async t => {
  const bridge = await local(async (req, res) => {
    for await (const _ of req) {}
    if (req.url === "/sessions/" + agId + "/messages") {
      return response(res, 202, { ok: true, queued: true, ticket: "ag-queued" });
    }
    return response(res, 404, {});
  });
  t.after(bridge.close);
  const f = await fixture(t, { antigravityBridge: { url: bridge.url, sessions: new Set([agId]) } });
  const file = join(f.root,"gateway","operations.sqlite");
  const db = new DatabaseSync(file);
  const ledger = operations(file);
  t.after(async () => { db.close(); await ledger.close(); });
  const hold = () => {
    db.exec("BEGIN IMMEDIATE");
    return delay(40).then(()=>db.exec("ROLLBACK"));
  };
  const first = hold();
  const r = await f.fetcher(path("antigravity:" + agId), {method:"POST", headers:{Prefer:"respond-async"},
    body:JSON.stringify({operationId:"busy-short",text:"short stall"})});
  await first;
  assert.equal(r.status,202);
  assert.equal((await r.json()).operationId,"busy-short");
  let release, calls=0;
  const send = () => ledger.send("test:target","receipt-busy","hello", () => {}, () => {
    calls++;
    release = hold();
    return {applied:true, turnId:"native"};
  });
  const result = await send();
  await release;
  assert.equal(result.receiptState,"applied");
  assert.equal((await send()).reference,result.reference);
  assert.equal(calls,1);
});

test("a blocked native result never repeats dispatch, even on reopen", async t => {
  const f = await fixture(t);
  const file = join(f.root, "gateway", "operations.sqlite");
  const db = new DatabaseSync(file);
  let ledger = operations(file), calls = 0;
  t.after(async () => { db.close(); await ledger.close(); });
  const send = () => ledger.send("test:echo", "lost-lock", "test", () => {}, () => {
    calls++;
    db.exec("BEGIN IMMEDIATE");
    return { applied: true };
  });
  let reference;
  try {
    await assert.rejects(send(), error => {
      reference = error.receipt?.reference;
      return Boolean(reference) && error.code === "DELIVERY_UNCERTAIN" && error.receipt.receiptState === "uncertain";
    });
  } finally { db.exec("ROLLBACK"); }
  await ledger.close();
  ledger = operations(file);
  assert.throws(send, error => error.receipt?.reference === reference && error.receipt.receiptState === "uncertain");
  ledger.confirmHistory("test:echo", [{role:"user", reference}]);
  assert.equal((await send()).receiptState,"completed");
  assert.equal(calls,1);
});

test("a disconnected sender can reopen the right gateway and replay once after a real socket cut", {timeout: 15000}, async t => {
  const received = Promise.withResolvers();
  const release = Promise.withResolvers();
  const posted = [];
  const native = await local(async (req,res) => {
    if (req.url !== "/sessions/" + agId + "/messages") return response(res,404,{});
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    posted.push(JSON.parse(Buffer.concat(chunks)));
    received.resolve();
    await release.promise;
    response(res,202,{ok:true,ticket:"original-ticket",queued:true});
  });
  t.after(native.close);
  const config = {antigravityBridge:{url:native.url,sessions:new Set([agId])}};
  const home = await fixture(t,config);
  const work = await fixture(t);
  const session = "antigravity:" + agId;
  const operationId = "same-thread-after-cut";
  const body = JSON.stringify({text:"first request",operationId});
  const post = signal => home.fetcher(path(session),{method:"POST",body,signal});
  const receipt = "/api/operations/"+operationId;
  const disconnect = new AbortController();
  const first = post(disconnect.signal);
  try {
    await Promise.race([received.promise,first.then(async res => assert.fail("premature response "+res.status+" "+await res.text()))]);
    disconnect.abort();
    await assert.rejects(first,{name:"AbortError"});
    const away = await work.fetcher(path(session));
    assert.equal(away.status,200);
    assert.equal((await away.json()).session.id,session);
    const wrong = await work.fetcher(receipt);
    assert.equal(wrong.status,404);
    await wrong.text();
  } finally { release.resolve(); }
  const replay = async () => {
    const res = await post(t.signal);
    const operation = await res.json();
    assert.equal(res.status,202,JSON.stringify(operation));
    assert.equal(operation.operationId,operationId);
    assert.equal(operation.nativeRef,"original-ticket");
    assert.ok(operation.reference);
    return operation;
  };
  const ack = await replay();
  const second = await home.fetcher(receipt);
  assert.equal(second.status,200);
  assert.equal((await second.json()).reference,ack.reference);
  await home.close();
  await home.start(config);
  assert.equal((await replay()).reference,ack.reference);
  assert.equal(posted.length,1);
  assert.ok(posted[0].text.includes("first request"));
  assert.equal(work.taps.antigravity.length,0);
});
