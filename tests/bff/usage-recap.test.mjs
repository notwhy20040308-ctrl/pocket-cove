import test from "node:test";
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { DatabaseSync } from "node:sqlite";
import { mkdtemp, rm, readFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { usageRecapRoutes } from "../../gateway/recap/routes.mjs";
import { createUsageRecapService } from "../../gateway/recap/store.mjs";
import { isoWeekKey, isoWeekRange, monthRange, msUntilNextLocalTime } from "../../gateway/shared/usage-calendar.mjs";

const registry = { catalog: () => [
  { id: "codex", label: "Codex", usage: { recapInputBasis: "includes_cache_read" } },
  { id: "antigravity", label: "Antigravity", usage: { recapInputBasis: "as_reported" } },
  { id: "lumi", label: "露米", usage: { recapInputBasis: "includes_cache_read" } },
] };

function makeSampleEvents(dateStr, countFactor = 1) {
  const baseMs = Date.parse(dateStr + "T03:00:00Z"); // 11:00 Asia/Shanghai
  return [
    {
      agent: "codex",
      atMs: baseMs,
      date: dateStr,
      hour: 11,
      model: "gpt-6.2-sol",
      effort: "high",
      inputTokens: 100_000 * countFactor,
      cachedInputTokens: 90_000 * countFactor,
      outputTokens: 2_000 * countFactor,
      thinkingTokens: 800 * countFactor,
      sessionId: "codex:sess-a",
      sessionTitle: "修复网关与热图",
      projectHint: "agent-pocket",
      synthetic: false,
      requests: 12 * countFactor,
    },
    {
      agent: "antigravity",
      atMs: baseMs + 3_600_000,
      date: dateStr,
      hour: 12,
      model: "gemini-4-neon",
      effort: "high",
      inputTokens: 8_000 * countFactor,
      cachedInputTokens: 52_000 * countFactor,
      outputTokens: 1_500 * countFactor,
      thinkingTokens: 300 * countFactor,
      sessionId: "antigravity:traj-1",
      sessionTitle: "安卓玻璃抽屉美化",
      projectHint: "",
      synthetic: false,
      requests: 8 * countFactor,
    },
    {
      agent: "lumi",
      atMs: baseMs + 11 * 3_600_000, // 22:00 Asia/Shanghai
      date: dateStr,
      hour: 22,
      model: "openai-codex/gpt-6.2-sol",
      effort: null,
      inputTokens: 30_000 * countFactor,
      cachedInputTokens: 25_000 * countFactor,
      outputTokens: 400 * countFactor,
      thinkingTokens: 0,
      sessionId: "lumi:main",
      sessionTitle: "露米主对话",
      projectHint: "QQ",
      synthetic: false,
      requests: 5 * countFactor,
    },
  ];
}

test("time utilities compute ISO week, month bounds and next 23:59 delay", () => {
  assert.equal(isoWeekKey("2026-11-25"), "2026-W48");
  const w = isoWeekRange("2026-W48");
  assert.equal(w.from, "2026-11-23");
  assert.equal(w.to, "2026-11-29");
  const m = monthRange("2026-11");
  assert.equal(m.from, "2026-11-01");
  assert.equal(m.to, "2026-11-30");
  // 2026-11-25 13:00:00 Asia/Shanghai = 2026-11-25T05:00:00Z -> 10h 59m until 23:59
  const delay = msUntilNextLocalTime("Asia/Shanghai", Date.parse("2026-11-25T05:00:00Z"), 23, 59);
  assert.equal(delay, (10 * 3600 + 59 * 60) * 1000);
});

test("daily 23:59 archive, backfill, weekly/monthly rollups and byPlatform slices", async () => {
  const dir = await mkdtemp(join(tmpdir(), "recap-test-"));
  try {
    const fixedNow = Date.parse("2026-11-25T15:59:00Z"); // 23:59 Asia/Shanghai
    const service = createUsageRecapService(
      { stateDir: join(dir, "state"), recapDirectory: join(dir, "recaps"), usageTimeZone: "Asia/Shanghai" },
      {
        registry,
        disableTimers: true,
        now: () => fixedNow,
        collectDayEvents: async (_cfg, dateStr) => {
          if (dateStr === "2026-11-24") return makeSampleEvents(dateStr, 1);
          if (dateStr === "2026-11-25") return makeSampleEvents(dateStr, 2);
          return [];
        },
      }
    );

    await service.backfillMissing(2);
    const archived = await service.runDailyArchive("2026-11-25");
    assert.equal(archived.day.status, "archived");
    assert.equal(archived.day.summary.totalRequests, 50);
    assert.equal(archived.day.summary.deltaRequestsPct, 100); // 50 vs 25 on 11-24
    assert.equal(archived.day.thinkingCoverage.reportedRequests, 40);
    assert.equal(archived.day.thinkingCoverage.totalRequests, 50);
    assert.equal(archived.day.topModels[0].model, "gpt-6.2-sol");
    assert.equal(archived.day.topModels[0].requests, 34); // codex 24 + lumi 10
    assert.equal(archived.day.byPlatform.codex.summary.totalRequests, 24);
    assert.equal(archived.day.byPlatform.antigravity.summary.totalRequests, 16);
    assert.equal(archived.day.byPlatform.lumi.summary.totalRequests, 10);

    // Verify weekly rollup aggregates 11-24 (25) + 11-25 (50) = 75
    assert.equal(archived.week.key, "2026-W48");
    assert.equal(archived.week.summary.totalRequests, 75);
    assert.equal(archived.week.summary.activeDays, 2);
    assert.equal(archived.week.topSessions[0].sessionId, "codex:sess-a");
    assert.equal(archived.week.topSessions[0].requests, 36);

    // Verify monthly rollup also equals 75
    assert.equal(archived.month.key, "2026-11");
    assert.equal(archived.month.summary.totalRequests, 75);

    // Verify index.json persisted
    const index = JSON.parse(await readFile(join(dir, "recaps", "index.json"), "utf8"));
    assert.ok(index.availableKeys.day.includes("2026-11-25"));
    assert.ok(index.availableKeys.week.includes("2026-W48"));
    assert.ok(index.availableKeys.month.includes("2026-11"));
    service.stop();
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test("closing the recap service leaves an interrupted archive available for backfill", async () => {
  const dir = await mkdtemp(join(tmpdir(), "recap-abort-"));
  try {
    const collecting = Promise.withResolvers();
    const service = createUsageRecapService({ stateDir: join(dir, "state"), recapDirectory: dir }, {
      registry,
      disableTimers: true,
      collectDayEvents: async (_config, _day, _zone, signal) => {
        const ended = new Promise(resolve => signal.addEventListener("abort", resolve, { once: true }));
        collecting.resolve();
        await ended;
        return [];
      },
    });

    const archive = service.runDailyArchive("2026-11-25");
    const canceled = assert.rejects(archive, { name: "AbortError" });
    await collecting.promise;
    service.stop();
    await canceled;
    await assert.rejects(readFile(join(dir, "daily", "2026-11-25.json")), { code: "ENOENT" });
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test("usageRecapRoutes handles authorized requests, validators, and passes through other routes", async () => {
  const dir = await mkdtemp(join(tmpdir(), "recap-http-"));
  let routes;
  const server = createServer(async (req, res) => {
    if (await routes.handle(req, res, new URL(req.url, "http://127.0.0.1"))) return;
    res.writeHead(200, { "content-type": "application/json" });
    res.end(JSON.stringify({ passthrough: req.url }));
  });
  try {
    const config = {
      stateDir: join(dir, "state"),
      recapDirectory: join(dir, "recaps"),
      usageTimeZone: "Asia/Shanghai",
    };
    routes = usageRecapRoutes(config, {
      registry,
      disableTimers: true,
      now: () => Date.parse("2026-11-25T05:00:00Z"),
      collectDayEvents: async (_cfg, dateStr) => (dateStr === "2026-11-25" ? makeSampleEvents(dateStr, 1) : []),
    });
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    const { port } = server.address();
    const base = `http://127.0.0.1:${port}`;

    // Non-recap route passes through untouched
    const pass = await fetch(`${base}/api/health`).then((r) => r.json());
    assert.equal(pass.passthrough, "/api/health");

    // Authorized returns 200 + ETag + public payload without _rollupBuckets
    const res1 = await fetch(`${base}/api/timeline?view=usage-recap&period=day&key=2026-11-25`);
    assert.equal(res1.status, 200);
    const etag = res1.headers.get("etag");
    assert.match(etag, /^"[a-f0-9]{16,64}"$/);
    const body = await res1.json();
    assert.equal(body.ok, true);
    assert.equal(body.summary.totalRequests, 25);
    assert.equal(body._rollupBuckets, undefined);

    // Conditional request returns 304
    const res304 = await fetch(`${base}/api/timeline?view=usage-recap&period=day&key=2026-11-25`, {
      headers: { "If-None-Match": etag },
    });
    assert.equal(res304.status, 304);

    // Invalid key returns 400
    const bad = await fetch(`${base}/api/timeline?view=usage-recap&period=day&key=not-a-date`);
    assert.equal(bad.status, 400);
  } finally {
    await routes?.close();
    await new Promise((resolve) => server.close(resolve));
    await rm(dir, { recursive: true, force: true });
  }
});

test("an incomplete platform index cannot replace or create an archived recap", async () => {
  const dir = await mkdtemp(join(tmpdir(), "recap-partial-"));
  let complete = false;
  const activeRegistry = { catalog: () => [{ id: "codex", label: "Codex", usage: {
    async readRecapEvents(from, to) {
      const events = makeSampleEvents("2026-11-24", complete ? 2 : 1).filter(event => event.agent === "codex");
      return { events: from <= "2026-11-24" && to >= "2026-11-24" ? events : [], complete };
    },
  } }] };
  const service = createUsageRecapService({ stateDir: dir, recapDirectory: dir }, {
    registry: activeRegistry, now: () => Date.parse("2026-11-25T04:00:00Z"), disableTimers: true,
  });
  const daily = join(dir, "daily", "2026-11-24.json");
  const week = join(dir, "weekly", "2026-W48.json");
  try {
    assert.equal((await service.runDailyArchive("2026-11-24")).indexing, true);
    assert.equal((await service.read({ period: "week", key: "2026-W48" })).payload.indexing, true);
    assert.equal(await service.backfillMissing(2), false);
    await assert.rejects(readFile(daily), { code: "ENOENT" });
    await assert.rejects(readFile(week), { code: "ENOENT" });
    complete = true;
    assert.equal(await service.backfillMissing(2), true);
    assert.equal((await service.read({ key: "2026-11-24" })).payload.status, "archived");
    const retained = await readFile(daily, "utf8");
    complete = false;
    const stale = (await service.read({ key: "2026-11-24", refresh: true })).payload;
    assert.equal(stale.indexing, true);
    assert.equal(stale.summary.totalRequests, JSON.parse(retained).summary.totalRequests);
    assert.equal(await readFile(daily, "utf8"), retained);
  } finally {
    await service.stop();
    await rm(dir, { recursive: true, force: true });
  }
});
