import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { subagentAssignments } from "../../../gateway/adapters/antigravity/subagent-dispatch.mjs";

test("subagentAssignments retains >128 subagents without LRU thrashing and caches negative lookups for missTtlMs", async () => {
  const root = await mkdtemp(join(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir(), "ag-subagent-cache-"));
  try {
    let now = 1_000_000;
    let resolveCalls = 0;
    const parent = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    const source = {
      async resolveNative(id) {
        resolveCalls++;
        return undefined;
      },
    };
    const find = subagentAssignments(root, source, { clock: () => now, missTtlMs: 30_000 });
    const ids = Array.from({ length: 200 }, (_, i) => `11111111-1111-4111-8111-${String(i).padStart(12, "0")}`);

    // First sweep across 200 subagents resolves each once.
    for (const id of ids) {
      await mkdir(join(root, id), { recursive: true });
      const res = await find(id, { parentSessionId: "antigravity:" + parent });
      assert.equal(res, undefined);
    }
    assert.equal(resolveCalls, 200);

    // Second sweep 11 seconds later (simulating periodic polling) must hit negative cache with 0 disk/SQLite scans.
    now += 11_000;
    for (const id of ids) {
      const res = await find(id, { parentSessionId: "antigravity:" + parent });
      assert.equal(res, undefined);
    }
    assert.equal(resolveCalls, 200);

    // After missTtlMs expires, a lookup re-checks the disk so late-arriving receipts are still observed.
    now += 25_000;
    await find(ids[0], { parentSessionId: "antigravity:" + parent });
    assert.equal(resolveCalls, 201);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});
