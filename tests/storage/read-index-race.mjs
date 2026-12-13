import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import { openReadIndex } from "../../gateway/storage/read-index/store.mjs";

const root = await mkdtemp(join(import.meta.dirname, "read-index-contend-"));
const path = join(root, "index.sqlite");
const store = openReadIndex({ path });
const probe = new DatabaseSync(path);
const watermark = {
  platform: "codex", source_path: "fixture", file_identity: "one", file_size: 0,
  next_offset: 0, tail_anchor: Buffer.alloc(0), parser_version: 1,
};

try {
  await store.rebuildSession("other", () => watermark);
  let active = true, elapsed;
  const task = store.rebuildSession("big", emit => {
    const body = "hello 历史同步恢复 ".repeat(180);
    for (let seq = 0; seq < 9000; seq++) emit({ seq, msg_id: "m" + seq, body });
    return watermark;
  }).finally(() => { active = false; });
  while (active) {
    await delay(10);
    try {
      probe.exec("BEGIN IMMEDIATE; ROLLBACK");
    } catch (error) {
      if (error.errcode !== 5) throw error;
      const start = performance.now();
      assert.equal(store.markStale("other").changes, 1);
      elapsed = performance.now() - start;
      break;
    }
  }
  assert.ok(await task);
  assert.ok(elapsed !== undefined, "no concurrent write lock observed");
  assert.equal(store.getWatermark("other").state, "stale");
  assert.equal(store.locateMessage("big", "m8999").seq, 8999);
  console.log("Concurrent markStale completed in", Math.round(elapsed), "ms");
} finally {
  await store.close();
  probe.close();
  await rm(root, { recursive: true, force: true });
}
