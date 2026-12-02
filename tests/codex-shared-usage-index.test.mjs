import { strict as assert } from "node:assert";
import { appendFile, mkdir, mkdtemp, readFile, stat, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { codexDatabaseSource } from "../gateway/adapters/codex/database-source.mjs";
import { codexTelemetry } from "../gateway/adapters/codex/telemetry.mjs";
import { parserVersion } from "../gateway/adapters/codex/telemetry-records.mjs";
import { createCodexUsage } from "../gateway/adapters/codex/usage.mjs";
import { localDate } from "../gateway/shared/usage-calendar.mjs";
import { tmpdir } from "node:os";

test("Codex telemetry, heatmap and recap rebuild a versioned shared index and preserve the rollback index", async t => {
  const root = await mkdtemp(join(tmpdir(), "codex-usage-index-"));
  const codexHome = join(root, "codex");
  await mkdir(join(codexHome, "sessions"), { recursive: true });
  const timestamp = "2026-11-25T20:00:00.000Z";
  const day = timestamp.slice(0, 10);
  const file = join(codexHome, "sessions", "session.jsonl");
  const encode = (type, payload) => JSON.stringify({ type, timestamp, payload }) + "\n";
  const usageRecord = (response_id, turn_id, input_tokens) => encode("token_usage_record", {
    response_id, turn_id, usage: { input_tokens, cached_input_tokens: 0, output_tokens: 0 },
  });
  await writeFile(file,
    encode("turn_context", { turn_id: "earlier", model: "model-1", reasoning_effort: "medium" })
    + usageRecord("first", "earlier", 15)
    + encode("turn_context", { turn_id: "later", model: "model-2", effort: "high" }));
  const native = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  native.exec("CREATE TABLE threads(id TEXT, rollout_path TEXT, updated_at_ms INTEGER)");
  native.prepare("INSERT INTO threads VALUES(?,?,?)").run("session", file, Date.parse(timestamp));
  native.close();

  const previousPath = join(root, "session-telemetry.sqlite");
  const previousIndex = new DatabaseSync(previousPath);
  previousIndex.exec("CREATE TABLE codex_cursors(session_id TEXT PRIMARY KEY, file_identity TEXT, byte_offset INTEGER, sampled_size INTEGER, state_json TEXT)");
  const original = await stat(file);
  const identity = original.dev + ":" + original.ino + ":" + original.birthtimeMs;
  previousIndex.prepare("INSERT INTO codex_cursors VALUES(?,?,?,?,?)").run("session", identity,
    original.size, original.size, JSON.stringify({ version: 2, model: "model-2", effort: "high" }));
  previousIndex.close();
  const previousBytes = await readFile(previousPath);
  const rollbackPath = join(root, "session-telemetry-v" + (parserVersion - 1) + ".sqlite");
  await writeFile(rollbackPath, previousBytes);

  const config = { codexHome, stateDir: root };
  const source = codexDatabaseSource(config);
  const telemetry = codexTelemetry(config, source);
  const port = createCodexUsage(config, telemetry);
  t.after(async () => {
    await telemetry.close();
    source.close();
  });

  const readHeatmap = () => port.readHeatmap(day, day, { localDate: at => localDate(at, "UTC") });
  assert.deepEqual((await readHeatmap()).points, [{
    date: day, measuredRequests: 1, inputTokens: 15, cachedInputTokens: 0, outputTokens: 0,
  }]);
  const before = await telemetry.read("session");
  assert.equal(before.stepsStatus, "available");
  assert.equal(before.steps(20).total, 1);

  await appendFile(file, usageRecord("late", "earlier", 25));
  const { events, complete } = await port.readRecapEvents(day, day, "UTC");
  assert.equal(complete, true);
  assert.deepEqual(events.map(({ inputTokens, model, effort }) => [inputTokens, model, effort]), [
    [15, "model-1", "medium"], [25, "model-1", "medium"],
  ]);
  const after = await telemetry.read("session");
  assert.equal(after.stepsStatus, "available");
  assert.equal(after.steps(20).total, 2);
  assert.equal((await readHeatmap()).points[0].inputTokens, 40);
  assert.ok((await stat(join(root, "session-telemetry-v" + parserVersion + ".sqlite"))).isFile());
  assert.deepEqual(await readFile(rollbackPath), previousBytes);
  assert.deepEqual(await readFile(previousPath), previousBytes);
});

test("Codex recap restores the original thread creation bound and leaves empty old dates complete", async t => {
  const root = await mkdtemp(join(tmpdir(), "codex-usage-range-"));
  const sessions = join(root, "sessions");
  await mkdir(sessions);
  const file = join(sessions, "future.jsonl");
  const timestamp = "2026-11-25T20:00:00.000Z";
  const day = timestamp.slice(0, 10);
  const date = Date.parse("2026-11-27T00:00:00Z");
  await writeFile(file, JSON.stringify({ type: "token_usage_record", timestamp,
    payload: { response_id: "late", usage: { input_tokens: 42 } } }) + "\n");
  const native = new DatabaseSync(join(root, "state_5.sqlite"));
  native.exec("CREATE TABLE threads(id TEXT, rollout_path TEXT, updated_at_ms INTEGER, created_at_ms INTEGER)");
  native.prepare("INSERT INTO threads VALUES(?,?,?,?)").run("future", file, date, date);
  native.close();

  const port = createCodexUsage({ codexHome: root, stateDir: root });
  t.after(() => port.close());
  assert.deepEqual(await port.readRecapEvents(day, day, "UTC"), { events: [], complete: true });
  assert.equal((await port.readHeatmap(day, day, { localDate: at => localDate(at, "UTC") })).points[0].inputTokens, 42);
});

test("Codex recap propagates partial and failed scans without discarding sampled events", async () => {
  const atMs = Date.parse("2026-11-25T20:00:00Z");
  const records = [{ row: { id: "fixture" }, step: { stepId: "step-1", promptTokens: 17 }, atMs }];
  const day = "2026-11-25";
  const partial = createCodexUsage({}, { async readUsage() { return { records, complete: false }; } });
  const result = await partial.readRecapEvents(day, day, "UTC");
  assert.equal(result.events[0].inputTokens, 17);
  assert.equal(result.complete, false);

  const failed = createCodexUsage({}, { async readUsage() { throw Error("index unavailable"); } });
  assert.deepEqual(await failed.readRecapEvents(day, day, "UTC"), { events: [], complete: false });
});


test("Codex recap defers a completed index scan when one rollout could not be read", async () => {
  let failed = 1;
  const usage = createCodexUsage({}, {
    readUsage: async () => ({ records: [], complete: true, failed }),
  });
  assert.deepEqual(await usage.readRecapEvents("2026-11-24", "2026-11-25", "Asia/Shanghai"), { events: [], complete: false });
  failed = 0;
  assert.deepEqual(await usage.readRecapEvents("2026-11-24", "2026-11-25", "Asia/Shanghai"), { events: [], complete: true });
});
