import { strict as assert } from "node:assert";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { setTimeout as sleep } from "node:timers/promises";
import { usageHeatmap } from "../../gateway/application/usage-heatmap.mjs";
import { createCodexUsage } from "../../gateway/adapters/codex/usage.mjs";
import { createAntigravityUsage } from "../../gateway/adapters/antigravity/usage.mjs";

function heatmapFixture(config, options, extraPlatforms = []) {
  const platforms = [
    { id: "codex", usage: createCodexUsage(config) },
    { id: "antigravity", usage: createAntigravityUsage(config) },
    ...extraPlatforms,
  ];
  const reader = usageHeatmap({ catalog: () => platforms }, options);
  return {
    read: reader.read,
    async close() {
      await reader.close();
      await Promise.all(platforms.map(({ usage }) => usage.close?.()));
    },
  };
}

test("daily measured usage deduplicates Codex responses and preserves gaps and real zero", async (t) => {
  const root = await mkdtemp(join(tmpdir(), "usage-heatmap-"));
  const home = join(root, "codex");
  const stateDir = join(root, "state");
  await mkdir(join(home, "sessions"), { recursive: true });
  await mkdir(stateDir);
  const timestamp = new Date().toISOString();
  const today = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Shanghai", year: "numeric", month: "2-digit", day: "2-digit" }).format(Date.now());
  const yesterday = new Date(Date.parse(today) - 86_400_000).toISOString().slice(0, 10);
  const sqlite = new DatabaseSync(join(home, "state_5.sqlite"));
  sqlite.exec("CREATE TABLE threads (id TEXT, rollout_path TEXT, updated_at_ms INTEGER)");
  const record = JSON.stringify({ type: "token_usage_record", timestamp, payload: { response_id: "response-123",
    usage: { input_tokens: 101, cached_input_tokens: 40, output_tokens: 0 } } }) + "\n";
  const olderTime = new Date(Date.now() - 7 * 86_400_000).toISOString();
  const older = JSON.stringify({ type: "token_usage_record", timestamp: olderTime, payload: {
    response_id: "older-unique", usage: { input_tokens: 91 } } }) + "\n";
  const olderDay = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Shanghai", year: "numeric",
    month: "2-digit", day: "2-digit" }).format(Date.parse(olderTime));
  const legacy = JSON.stringify({ type: "event_msg", timestamp, payload: { type: "token_count",
    info: { last_token_usage: { input_tokens: 101 } } } }) + "\n";
  for (const id of ["original", "fork"]) {
    const path = join(home, "sessions", id + ".jsonl");
    await writeFile(path, older + record + legacy);
    sqlite.prepare("INSERT INTO threads VALUES(?,?,?)").run(id, path, Date.now());
  }
  sqlite.close();
  const agFile = join(root, "trajectory_usage_cache.json");
  await writeFile(agFile, JSON.stringify({ demo: { steps: [
    { stepIndex: 1, isComplete: true, createdAt: timestamp, inputTokens: 24, cacheReadTokens: 90, outputTokens: 6 },
    { stepIndex: 1, isComplete: true, createdAt: timestamp, inputTokens: 24, cacheReadTokens: 90, outputTokens: 6 },
    { stepIndex: 1, isComplete: true, createdAtMs: Date.parse(timestamp) + 1, inputTokens: 12, outputTokens: 4 },
    { stepIndex: 2, isComplete: false, createdAt: timestamp, inputTokens: 44 },
  ] } }));
  const extra = [
    { id: "mock-zero", usage: {
      heatmapMeta: { source: "mock.usage", coverage: "local_measurements", inputBasis: "includes_cache_read" },
      async readHeatmap() { return { points: [{ date: yesterday, requests: 0, measuredRequests: 0 }], complete: true }; },
    } },
    { id: "mock-unsupported", usage: { heatmapMeta: { source: "mock.none", coverage: "none", inputBasis: "unknown" } } },
  ];
  let reader;
  t.after(async () => { await reader?.close(); await rm(root, { recursive: true, force: true }); });
  const config = { stateDir, codexHome: home, antigravityUsageSnapshot: join(root, "cli-status-snapshot.json") };
  const readReady = async () => {
    for (let i = 0; i < 60; i++) {
      const snapshot = await reader.read(2);
      if (snapshot.series.slice(0, 3).every(({ status }) => status === "available")) return snapshot;
      await sleep(40);
    }
    throw Error("Usage projections did not settle");
  };
  reader = heatmapFixture(config, undefined, extra);
  const starting = await reader.read(2);
  assert.equal(starting.schemaVersion, 1);
  assert.ok(["available", "collecting"].includes(starting.series[0].status));
  const result = await readReady();
  assert.deepEqual(result.series[0].points, [{ date: today, measuredRequests: 1, inputTokens: 101, cachedInputTokens: 40, outputTokens: 0 }]);
  assert.deepEqual(result.series[1].points, [{ date: today, measuredRequests: 2, inputTokens: 36, cachedInputTokens: 90, outputTokens: 10 }]);
  assert.deepEqual(result.series[2].points[0], { date: yesterday, requests: 0, measuredRequests: 0 });
  assert.equal(result.series[3].status, "unsupported");
  assert.ok((await reader.read(14)).series[0].points.some(({ date, inputTokens }) => date === olderDay && inputTokens === 91));
  await reader.close();
  reader = heatmapFixture(config, undefined, extra);
  assert.deepEqual((await readReady()).series[0].points, result.series[0].points);
});

test("startup warms the default interval and keeps yesterday's points while midnight and wider reads catch up", async (t) => {
  const requests = [];
  const replies = [];
  const yesterday = "2026-11-23";
  const today = "2026-11-24";
  let now = Date.parse("2026-11-23T15:59:00Z");
  const root = await mkdtemp(join(tmpdir(), "usage-heatmap-rollover-"));
  await writeFile(join(root, "trajectory_usage_cache.json"), JSON.stringify({ demo: { steps: [{
    isComplete: true, stepIndex: 1, createdAt: "2026-11-23T15:48:00Z", inputTokens: 12
  }] } }));
  const asyncSource = {
    id: "mock-async",
    usage: {
      heatmapMeta: { source: "mock.async", coverage: "local_measurements", inputBasis: "includes_cache_read" },
      readHeatmap(from, to) {
        requests.push([from, to]);
        const points = [yesterday, today].filter((date) => date >= from && date <= to)
          .map((date) => ({ date, requests: date === yesterday ? 0 : 2, measuredRequests: 0 }));
        return new Promise((resolve) => replies.push(() => resolve({ points, complete: true })));
      },
    },
  };
  const reader = heatmapFixture({
    antigravityUsageSnapshot: join(root, "status.json"),
  }, { clock: () => now, warmDelayMs: 10, firstWaitMs: 60 }, [asyncSource]);
  t.after(async () => {
    for (const r of replies) r();
    await reader.close();
    await rm(root, { recursive: true, force: true });
  });

  async function waitForRequest(index) {
    for (let i = 0; i < 60 && !requests[index]; i++) await sleep(10);
    assert.ok(requests[index]);
  }
  async function waitForSource(days) {
    for (let i = 0; i < 60; i++) {
      const view = await reader.read(days);
      if (view.series[2].status === "available") return view;
      await sleep(10);
    }
    assert.fail("Async usage source did not finish");
  }

  await waitForRequest(0);
  assert.deepEqual(requests[0], ["2026-10-27", yesterday]);
  const cold = await reader.read(28);
  assert.ok(["collecting", "available"].includes(cold.series[2].status));
  replies[0]();
  const warmed = await waitForSource(28);
  assert.equal(warmed.series[1].status, "available");
  assert.equal(warmed.series[2].points[0].requests, 0);
  assert.equal(requests.length, 1, "warmup and opening the sheet share the same collection");

  now = Date.parse("2026-11-23T16:01:00Z");
  const rollover = await reader.read(28);
  assert.equal(rollover.to, today);
  assert.deepEqual(rollover.series[2].points, warmed.series[2].points);
  assert.equal(rollover.series[2].status, "stale");
  assert.equal(rollover.retryAfterMs, 3000);
  assert.equal(rollover.series[1].status, "stale");
  assert.equal(rollover.series[1].points[0].inputTokens, 12);
  await waitForRequest(1);
  assert.deepEqual(requests[1], ["2026-10-28", today]);

  const wider = await reader.read(90);
  assert.equal(wider.series[2].status, "stale");
  assert.equal(wider.series[2].points[0].requests, 0);
  replies[1]();
  await waitForRequest(2);
  assert.deepEqual(requests[2], ["2026-08-27", today]);
  replies[2]();
  const fresh = await waitForSource(90);
  assert.deepEqual(fresh.series[2].points.map(({ requests }) => requests), [0, 2]);
  assert.equal((await reader.read(2)).series[2].status, "available");
  assert.equal(requests.length, 3);
});

test("a quick source completes on the first read while a stalled source has a bounded wait", async (t) => {
  let stalledCalls = 0;
  let release;
  const root = await mkdtemp(join(tmpdir(), "usage-heatmap-cold-"));
  const clock = () => Date.parse("2026-11-23T15:58:00Z");
  await writeFile(join(root, "trajectory_usage_cache.json"), JSON.stringify({ demo: { steps: [{
    stepIndex: 1, isComplete: true, createdAt: "2026-11-23T15:48:00Z", outputTokens: 30
  }] } }));
  const stalledSource = {
    id: "mock-stalled",
    usage: {
      heatmapMeta: { source: "mock.stalled", coverage: "local_measurements", inputBasis: "includes_cache_read" },
      readHeatmap(_from, _to, { signal }) {
        stalledCalls++;
        return new Promise((resolve) => {
          release = () => resolve({ points: [], complete: true });
          signal?.addEventListener("abort", release, { once: true });
        });
      },
    },
  };
  const reader = heatmapFixture({ antigravityUsageSnapshot: join(root, "status.json") },
    { clock, firstWaitMs: 120 }, [stalledSource]);
  t.after(async () => {
    release?.();
    await reader.close();
    await rm(root, { recursive: true, force: true });
  });
  const started = performance.now();
  const response = await reader.read(28);
  assert.ok(performance.now() - started < 1000, "one slow source should not block the response");
  assert.equal(response.series[1].status, "available");
  assert.equal(response.series[1].points[0].outputTokens, 30);
  assert.equal(response.series[2].status, "collecting");
  assert.equal(response.retryAfterMs, 3000);
  assert.equal(stalledCalls, 1);
});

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
