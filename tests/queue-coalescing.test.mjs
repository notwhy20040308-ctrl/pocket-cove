import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync } from "node:fs";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { operations } from "../gateway/storage/operations.mjs";
import { HttpError } from "../gateway/shared/common.mjs";
import { tmpdir } from "node:os";

const session = "fixture:coalescing";
function queue(t, file = ":memory:") {
  let now = Date.now(), busy = true;
  const calls = [];
  let store = operations(file, () => now);
  t.after(() => store.close());
  async function send(id, text = id, options = {}, hooks = {}) {
    return store.send(session, id, text, async () => {
      const ahead = store.queueHead(session, id);
      if (ahead) throw Object.assign(new HttpError(409, "WAITING_FOR_QUEUE_HEAD", "wait"), { waitingAhead: ahead });
      if (busy) throw new HttpError(409, "WAITING_FOR_ACTIVE_TURN", "busy");
      await hooks.beforeClaim?.();
      return { idleQueue: true };
    }, async (_selection, combined) => {
      calls.push({ id, text: combined ?? text });
      await hooks.afterClaim?.();
      return { turnId: "turn-" + id, applied: combined === undefined };
    }, { mode: "queue", expectedText: text, canReconcile: true, ...options });
  }
  async function drain() {
    for (let i = 0; i < 25; i++) {
      now += 31_000;
      const entries = store.pendingRecovery(16);
      if (!entries.length) return;
      for (const row of entries) await send(row.clientOpId, row.text, row);
    }
    assert.fail("prepared inputs did not drain");
  }
  return { send, drain, calls, get store() { return store; }, idle() { busy = false; now += 31_000; },
    async reopen() { await store.close(); store = operations(file, () => now); } };
}

test("coalesced dispatch keeps every raw input, receipt and native turn across restart", async t => {
  const evidence = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  mkdirSync(evidence, { recursive: true });
  const dir = mkdtempSync(join(evidence, "iss178-"));
  const file = join(dir, "operations.sqlite"), q = queue(t, file);
  const raw = ["  第一行\r\n第二行  ", "B\n", "C"];
  const ids = ["one", "two", "three"];
  const refs = [];
  for (const [i, id] of ids.entries()) refs.push((await q.send(id, raw[i])).reference);
  await q.reopen();
  q.idle();
  await q.send("one", raw[0], {}, { afterClaim() {
    const db = new DatabaseSync(file, { readOnly: true });
    try {
      assert.deepEqual(db.prepare("SELECT phase, coalesced_batch_id, input_text FROM operations ORDER BY rowid").all()
        .map(r => [r.phase, r.coalesced_batch_id, r.input_text]), raw.map(text => ["dispatching", "one", text]));
    } finally { db.close(); }
    assert.equal(q.store.cancelWaiting(session, "two"), false);
  } });
  assert.equal(q.calls.length, 1);
  const message = q.calls[0].text;
  const headers = [...message.matchAll(/^--- \[(\d)\/3 · (P-[\dA-Z]+) · \d\d:\d\d:\d\d\] ---$/gm)];
  assert.equal(message.split("\n")[0], "合并 3 条排队消息：" + refs.join("、"));
  assert.deepEqual(headers.map(h => h[2]), refs);
  for (const [i, h] of headers.entries()) assert.ok(message.slice(h.index + h[0].length + 1).startsWith(raw[i]));
  assert.deepEqual(q.store.pendingSnapshot(session).pendingOperations, []);
  const pending = () => q.store.pendingSnapshot(session, [], { projectHistory: true }).pendingOperations;
  assert.deepEqual(pending().map(row => [row.operationId, row.createdAt, row.receiptState, row.text]),
    ids.map((id, i) => [id, q.store.get(id).createdAt, "applied", raw[i]]));
  for (const id of ids) assert.equal(q.store.get(id).receiptState, "applied");
  await q.reopen();
  const due = q.store.takeDue(4);
  assert.deepEqual(due.map(r => r.operationId), ["one"]);
  assert.equal(q.store.get("two").turnId, "turn-one");
  assert.deepEqual(q.store.recallForTurn(session, "turn-one"), { operationId: "one", reference: refs[0], text: message, attachmentIds: [] });
  q.store.observe("two", { state: "completed", sessionId: session, operationId: "one", turnId: "turn-one",
    nativeRef: "turn-one", observedText: message, result: "done" });
  for (const [i, id] of ids.entries()) {
    const r = q.store.getReference(refs[i]);
    assert.deepEqual([r.operationId, r.coalescedBatchId, r.state, r.result], [id, "one", "completed", "done"]);
    assert.equal(q.store.recallFor(id).text, raw[i]);
    assert.equal((await q.send(id, raw[i])).state, "completed");
  }
  assert.equal(q.calls.length, 1);
  assert.deepEqual(q.store.pendingSnapshot(session).pendingOperations, []);
  assert.deepEqual(pending().map(row => row.operationId), ids);
  const echo = { role: "user", reference: refs[0] };
  q.store.confirmHistory("fixture:other", [echo]);
  assert.deepEqual(pending().map(row => row.operationId), ids);
  const visibleHistory = q.store.confirmHistory(session, [echo]);
  assert.deepEqual(q.store.pendingSnapshot(session, [], { projectHistory: true, visibleHistory }).pendingOperations, []);
  await q.reopen();
  assert.deepEqual(pending(), []);
});

test("attachments, slash, model, isolated and UTF-8 size split FIFO runs", async t => {
  const q = queue(t);
  const groups = [
    [["a"], ["b"]], [["file", { attachmentIds: ["img"] }]], [["c"], ["d"]],
    [["  /compact"]], [["isolated", { isolated: true }]],
    [["m1", { modelProfile: "fast" }], ["m2", { modelProfile: "fast" }]],
    [["n1"], ["n2"]], [["界".repeat(5600)]],
    Array.from({ length: 8 }, (_, i) => ["short" + i]), [["last"]],
    [["separator", { isolated: true }]], [["甲".repeat(3000)]], [["乙".repeat(3000)], ["tail"]],
  ];
  const expected = [];
  let index = 0;
  for (const members of groups) {
    const ids = [];
    for (const [text, opts] of members) {
      const id = "item-" + ++index;
      ids.push(id);
      await q.send(id, text, opts);
    }
    expected.push(ids);
  }
  q.idle();
  await q.drain();
  assert.deepEqual(q.calls.map(c => c.id), expected.map(ids => ids[0]));
  for (const [i, ids] of expected.entries()) {
    const body = q.calls[i].text;
    if (ids.length === 1) assert.equal(body, groups[i][0][0]);
    else {
      assert.ok(Buffer.byteLength(body) <= 16384);
      for (const id of ids) assert.equal(q.store.get(id).coalescedBatchId, ids[0]);
    }
  }
});

test("withdrawal before claim wins independently, dispatch never sends recalled input", async t => {
  const q = queue(t);
  for (const id of ["a", "withdraw", "c"]) await q.send(id);
  q.idle();
  const ready = Promise.withResolvers(), resume = Promise.withResolvers();
  const sending = q.send("a", "a", {}, { async beforeClaim() { ready.resolve(); await resume.promise; } });
  await ready.promise;
  assert.equal(q.store.cancelWaiting(session, "withdraw"), true);
  assert.equal(q.store.recallFor("withdraw").text, "withdraw");
  resume.resolve();
  await sending;
  assert.equal(q.calls.length, 1);
  assert.ok(!q.calls[0].text.includes("withdraw"));
  assert.equal(q.store.get("withdraw").reasonCode, "QUEUE_CLEARED");
  assert.equal(q.store.get("c").coalescedBatchId, "a");
  assert.deepEqual(q.store.pendingSnapshot(session, [], { projectHistory: true }).pendingOperations.map(row => row.operationId),
    ["a", "c"]);
});

test("ISS-319 pending history never resurrects failed, interrupted or expired sends", async t => {
  let now = Date.now();
  const store = operations(":memory:", () => now);
  t.after(() => store.close());
  const submit = id => store.send(session, id, id, async () => {}, async () => ({ applied: true, turnId: "turn-" + id }),
    { mode: "steer", expectedText: id, canReconcile: true });
  const pending = options => store.pendingSnapshot(session, [], { projectHistory: true, ...options }).pendingOperations;
  for (const id of ["failed", "interrupted", "expired", "racing-read"]) await submit(id);
  store.observe("failed", { sessionId: session, operationId: "failed", state: "completed", turnId: "turn-failed",
    turnOutcome: "error", reasonCode: "NATIVE_TURN_FAILED" });
  store.observe("interrupted", { sessionId: session, operationId: "interrupted", state: "completed", turnId: "turn-interrupted",
    turnOutcome: "interrupted" });
  assert.deepEqual(pending().map(row => row.operationId), ["expired", "racing-read"]);
  const readStartedAt = now++;
  store.confirmHistory(session, [{ role: "user", reference: store.get("racing-read").reference }]);
  assert.deepEqual(pending({ readStartedAt }).map(row => row.operationId), ["expired", "racing-read"]);
  assert.deepEqual(pending().map(row => row.operationId), ["expired"]);
  now += 121_000;
  assert.deepEqual(pending(), []);
  assert.equal(store.get("expired").receiptState, "applied");
});

test("ISS-319 an unexported burst preserves existing queued controls", async t => {
  const q = queue(t);
  for (let index = 0; index < 12; index++) {
    const id = "unexported-" + index;
    await q.store.send(session, id, id, async () => {}, async () => ({ applied: true, turnId: "turn-" + id }),
      { mode: "steer", expectedText: id, canReconcile: true });
  }
  await q.send("newly-queued");
  const snapshot = q.store.pendingSnapshot(session, [], { projectHistory: true });
  assert.equal(snapshot.pendingOperationsTruncated, true);
  assert.equal(snapshot.pendingOperations.length, 12);
  assert.equal(snapshot.pendingOperations[0].operationId, "newly-queued");
  assert(snapshot.pendingOperations[0].canCancel);
  assert.deepEqual(snapshot.pendingOperations.slice(1).map(row => row.operationId),
    Array.from({ length: 11 }, (_, index) => "unexported-" + index));
});

test("a lost native reply settles the whole batch from one later observation without resending", async t => {
  const q = queue(t);
  await q.send("head"); await q.send("member"); q.idle();
  await assert.rejects(q.send("head", "head", {}, { afterClaim() { throw Error("reply lost"); } }),
    { code: "DELIVERY_UNCERTAIN" });
  for (const id of ["head", "member"]) assert.equal(q.store.get(id).state, "uncertain");
  assert.deepEqual(q.store.pendingRecovery(4), []);
  q.store.observe("head", { sessionId: session, operationId: "head", state: "completed", nativeRef: "tracked",
    turnId: "confirmed", observedText: q.calls[0].text, result: "received" });
  assert.equal(q.store.get("member").result, "received");
  assert.equal(q.store.pendingSnapshot(session).pendingOperations.length, 0);
  assert.equal(q.calls.length, 1);
});

test("an idle singleton retains the exact adapter input", async t => {
  const q = queue(t); q.idle();
  const receipt = await q.send("single", "  保留原文\n");
  assert.deepEqual(q.calls, [{ id: "single", text: "  保留原文\n" }]);
  assert.equal(receipt.coalescedBatchId, undefined);
});
