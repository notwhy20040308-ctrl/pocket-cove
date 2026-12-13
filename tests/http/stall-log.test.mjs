import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { setTimeout as delay } from "node:timers/promises";
import { createMetrics } from "../../gateway/http/metrics.mjs";

test("the watchdog keeps overlapping slow requests while its previous append is pending", async t => {
  const stateDir = await mkdtemp(join(tmpdir(), "watchdog-"));
  const metrics = createMetrics(200, { stateDir });
  t.after(async () => {
    metrics.close();
    await rm(stateDir, { recursive: true, force: true });
  });
  for (const ms of [18042, 30122, 1700]) {
    metrics.request(ms, false, { method: "GET", path: "/api/health", status: 200 });
  }
  const file = join(stateDir, "perf-watchdog.jsonl");
  const until = Date.now() + 1800;
  let rows = [];
  do {
    await delay(40);
    const text = await readFile(file, "utf8").catch(() => "");
    if (text.endsWith("\n")) rows = text.trim().split("\n").map(line => JSON.parse(line));
  } while (rows.length < 3 && Date.now() < until);
  assert.deepEqual(rows.map(row => row.ms), [18042, 30122, 1700]);
});
