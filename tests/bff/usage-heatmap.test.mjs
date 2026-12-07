import { strict as assert } from "node:assert";
import { test } from "node:test";
import { usageHeatmap } from "../../gateway/application/usage-heatmap.mjs";

test("usage indexes on demand and pauses partial collection after readers leave", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let now = Date.parse("2026-12-07T12:00:00Z");
  let reads = 0;
  const reader = usageHeatmap({ catalog: () => [{
    id: "codex", usage: { heatmapMeta: {}, supportsAsyncIndex: true,
      async readHeatmap() { reads++; return { points: [], complete: false }; } }
  }] }, { clock: () => now });
  t.after(() => reader.close());
  t.mock.timers.tick(7000);
  assert.equal(reads, 0);
  await reader.read(28);
  assert.equal(reads, 1);
  now += 31_000;
  t.mock.timers.tick(7000);
  await Promise.resolve();
  assert.equal(reads, 1);
  await reader.read(28);
  assert.equal(reads, 2);
});
