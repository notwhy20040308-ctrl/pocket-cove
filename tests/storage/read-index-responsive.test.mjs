import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdtemp, rm } from "node:fs/promises";
import { createServer } from "node:http";
import { join } from "node:path";
import test from "node:test";
import { openReadIndex } from "../../gateway/storage/read-index/store.mjs";

const watermark = {
  platform: "codex", source_path: "fixture", file_identity: "one", file_size: 0,
  next_offset: 0, tail_anchor: Buffer.alloc(0), parser_version: 1,
};

test("an independent HTTP read completes during a large history commit", async t => {
  const root = await mkdtemp(join(import.meta.dirname, "read-index-http-"));
  const store = openReadIndex({ path: join(root, "index.sqlite") });
  const server = createServer((req, res) => res.end(store.locateMessage("other", "one")?.msg_id));
  t.after(async () => {
    server.close();
    server.closeAllConnections();
    await store.close();
    await rm(root, { recursive: true, force: true });
  });
  await store.rebuildSession("other", emit => {
    emit({ seq: 1, msg_id: "one" });
    return watermark;
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const url = "http://127.0.0.1:" + server.address().port;
  async function read() {
    const response = await fetch(url);
    assert.equal(response.status, 200);
    assert.equal(await response.text(), "one");
    return performance.now();
  }
  await read();
  let started, request;
  const body = "历史记录全文检索 history projection ".repeat(80);
  const ok = await store.rebuildSession("large", emit => {
    for (let seq = 0; seq < 3200; seq++) emit({ seq, msg_id: "m" + seq, body });
    started = performance.now();
    request = read();
    return watermark;
  });
  const committed = performance.now();
  const readAt = await request;
  t.diagnostic(`HTTP ${Math.round(readAt - started)} ms, commit ${Math.round(committed - started)} ms`);
  assert.ok(ok);
  assert.equal(store.locateMessage("large", "m3199").seq, 3199);
  assert.equal(store.searchSession("large", "全文检索", { limit: 1 })[0].seq, 3199);
  assert.ok(readAt < committed, "HTTP waited for the whole publish transaction");
});

test("a synchronous invalidation wins over a staged append and close drains queued writes", async t => {
  const root = await mkdtemp(join(import.meta.dirname, "read-index-cas-"));
  const path = join(root, "index.sqlite");
  const store = openReadIndex({ path });
  const observer = openReadIndex({ path });
  t.after(async () => {
    await store.close();
    await observer.close();
    await rm(root, { recursive: true, force: true });
  });
  await store.rebuildSession("one", emit => {
    emit({ seq: 1, msg_id: "old", body: "original" });
    return watermark;
  });
  const expected = store.getWatermark("one");
  const append = store.applyAppend("one", emit => {
    emit({ seq: 2, msg_id: "later", body: "never published" });
    assert.equal(store.markStale("one").changes, 1);
    assert.equal(observer.getWatermark("one").state, "stale");
    return watermark;
  }, { expected });
  const rebuild = store.rebuildSession("two", emit => {
    emit({ seq: 1, msg_id: "last", body: "queued" });
    return watermark;
  });
  await Promise.all([store.close(), store.close()]);
  assert.equal(await append, false);
  assert.equal(await rebuild, true);
  assert.equal(observer.getWatermark("one").state, "stale");
  assert.equal(observer.searchSession("two", "queued")[0].msg_id, "last");
});

test("discard an invalidated first generation even with no previous watermark", async t => {
  const root = await mkdtemp(join(import.meta.dirname, "read-index-new-"));
  const store = openReadIndex({ path: join(root, "index.sqlite") });
  t.after(async () => {
    await store.close();
    await rm(root, { recursive: true, force: true });
  });
  const commit = await store.rebuildSession("new", async emit => {
    for (let seq = 0; seq < 40; seq++) await emit({ seq, msg_id: "removed" + seq, body: "before rollback ".repeat(520) });
    store.markStale("new");
    return watermark;
  });
  assert.equal(commit, false);
  assert.equal(store.getWatermark("new"), undefined);
  assert.equal(store.locateMessage("new", "removed0"), undefined);
  assert.equal(await store.rebuildSession("new", emit => {
    emit({ seq: 0, msg_id: "visible" });
    return watermark;
  }), true);
  assert.equal(store.getLastMessage("new").msg_id, "visible");
});

test("a producer abort and a failed publish do not corrupt the previous generation or poison later appends", async t => {
  const root = await mkdtemp(join(import.meta.dirname, "read-index-fail-"));
  const path = join(root, "index.sqlite");
  const store = openReadIndex({ path });
  t.after(async () => {
    await store.close();
    await rm(root, { recursive: true, force: true });
  });
  await store.rebuildSession("one", emit => {
    emit({ seq: 0, msg_id: "old" });
    return watermark;
  });
  const expected = store.getWatermark("one");
  await assert.rejects(store.applyAppend("one", async emit => {
    for (let seq = 1; seq <= 40; seq++) await emit({ seq, msg_id: "aborted" + seq, body: "aborted ".repeat(1100) });
    throw new Error("source replaced");
  }), /source replaced/);
  await assert.rejects(store.applyAppend("one", emit => {
    emit({ seq: 1, msg_id: "partial" });
    emit({ seq: 2, msg_id: "invalid", kind: "invalid" });
    return watermark;
  }), /constraint/i);
  assert.deepEqual(store.getWatermark("one"), expected);
  assert.equal(store.getLastMessage("one").msg_id, "old");
  assert.equal(await store.applyAppend("one", emit => {
    emit({ seq: 1, msg_id: "ok" });
    return watermark;
  }, { expected }), true);
  assert.equal(store.getLastMessage("one").msg_id, "ok");
  await store.close();
  await assert.rejects(store.applyAppend("one", () => watermark), /closed/i);
  const reopened = openReadIndex({ path });
  try { assert.equal(reopened.getLastMessage("one").msg_id, "ok"); }
  finally { await reopened.close(); }
});
