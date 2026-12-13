import assert from "node:assert/strict";
import test from "node:test";
import { mkdtemp, open, rm } from "node:fs/promises";
import { endianness, tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { operations } from "../../gateway/storage/operations.mjs";
import { openReadIndex } from "../../gateway/storage/read-index/store.mjs";

// Use WAL-index counters only in this diagnostic fixture. Reading them does not
// itself checkpoint the database, unlike PRAGMA wal_checkpoint(PASSIVE).
async function counters(path) {
  const file = await open(path + "-shm", "r");
  try {
    const b = Buffer.alloc(100);
    await file.read(b, 0, b.length, 0);
    const get = endianness() === "LE" ? n => b.readUInt32LE(n) : n => b.readUInt32BE(n);
    return { frames: get(16), copied: get(96) };
  } finally { await file.close(); }
}

test("large history commits are visible before a background checkpoint and survive reopen", async t => {
  const root = await mkdtemp(join(tmpdir(), "index-checkpoint-"));
  const path = join(root, "read-index.sqlite");
  const session = "codex:large";
  let store = openReadIndex({ path });
  t.after(async () => {
    await store.close();
    await rm(root, { recursive: true, force: true });
  });
  const watermark = {
    platform: "codex", source_path: "fixture", file_identity: "one", file_size: 0,
    next_offset: 0, tail_anchor: Buffer.alloc(0), parser_version: 1,
  };
  const body = "多设备历史预览 ".repeat(65);
  await store.rebuildSession(session, emit => {
    for (let seq = 0; seq < 1650; seq++) emit({ seq, msg_id: "m" + seq, preview_text: body, body });
    return watermark;
  });
  const before = await counters(path);
  assert.ok(before.frames > 1000, JSON.stringify(before));
  assert.equal(before.copied, 0, "reader thread performed checkpoint on commit");
  assert.equal(store.locateMessage(session, "m1649").seq, 1649);
  const until = Date.now() + 15000;
  let now = before;
  while (now.copied < before.frames && Date.now() < until) {
    await delay(150);
    now = await counters(path);
  }
  assert.equal(now.copied, before.frames);
  await store.close();
  store = openReadIndex({ path });
  assert.equal(store.locateMessage(session, "m1649").seq, 1649);
});

test("the durable delivery ledger keeps receipts visible without inline checkpoints", async t => {
  const root = await mkdtemp(join(tmpdir(), "ledger-checkpoint-"));
  const path = join(root, "operations.sqlite");
  let store = operations(path);
  t.after(async () => {
    await store.close();
    await rm(root, { recursive: true, force: true });
  });
  let sends = 0;
  const post = () => store.send("test:one", "unique", "a".repeat(2250000), () => {}, () => {
    sends++;
    return { nativeAccepted: true };
  });
  const receipt = await post();
  const before = await counters(path);
  assert.ok(before.frames > 1000, JSON.stringify(before));
  assert.equal(before.copied, 0, "receipt commit ran its own checkpoint");
  assert.equal(store.get("unique").reference, receipt.reference);
  const until = Date.now() + 15000;
  let now = before;
  while (now.copied < before.frames && Date.now() < until) {
    await delay(150);
    now = await counters(path);
  }
  assert.equal(now.copied, before.frames);
  await store.close();
  store = operations(path);
  assert.equal((await post()).reference, receipt.reference);
  assert.equal(sends, 1);
});
