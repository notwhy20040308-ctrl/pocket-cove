import { platformDirectory } from "../../gateway/adapters/index.mjs";
import { strict as assert } from "node:assert";
import { createServer } from "node:http";
import { once } from "node:events";
import { appendFile, mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { stream } from "../../gateway/http/sse.mjs";
import { cursor, position } from "../../gateway/shared/common.mjs";
import { callRangeBounds, measurement, scaleBucketsExact, summarizeCallRanges, tokens } from "../../gateway/application/telemetry-metrics.mjs";

const at = (seconds) => new Date(Date.UTC(2026, 10, 25, 0, 0, seconds)).toISOString();
const record = (type, payload, when) => JSON.stringify({ type, timestamp: at(when), payload }) + "\n";
const usage = (id, turn, input = 400, output = 70) => ({
  turn_id: turn, response_id: id,
  usage: { input_tokens: input, cached_input_tokens: 0, output_tokens: output, reasoning_output_tokens: 0 },
});
const event = (type, turn_id, fields = {}) => ({ type, turn_id, ...fields });
const key = "session-telemetry-test";

test("telemetry filters short, inconsistent, failed and compacted samples precisely and preserves the token tuple", () => {
  const basis = { outputTokens: 100, durationMs: 500, ttftMs: 0, status: "done", purpose: "chat" };
  assert.deepEqual(measurement(basis), { tokPerSec: 200, totalTokPerSec: undefined, ttftMs: 0, generationMs: 500,
    speedBasis: "generation", speedEligible: true, speedReason: undefined });
  for (const ttftMs of [500, 499.99, 500.01]) {
    const sample = measurement({ ...basis, ttftMs });
    assert.equal(sample.tokPerSec, undefined);
    assert.equal(sample.speedEligible, false);
  }
  for (const [patch, reason] of [[{ durationMs: 499.99 }, "short_timing"], [{ durationNs: 499_999_999n }, "short_timing"],
    [{ ttftMs: 511 }, "inconsistent_timing"], [{ status: "error" }, "error"], [{ status: "interrupted" }, "interrupted"]]) {
    const view = measurement({ ...basis, ...patch });
    assert.equal(view.speedReason, reason);
    assert.equal(view.tokPerSec, undefined);
  }
  for (const [patch, reason] of [[{ outputTokens: 49 }, "short_sample"], [{ purpose: "compaction" }, "compaction"]]) {
    const view = measurement({ ...basis, ...patch });
    assert.equal(view.speedReason, reason);
    assert.equal(view.speedEligible, false);
    assert.ok(view.tokPerSec > 0);
  }
  assert.equal(measurement({ ...basis, ttftMs: 511 }).ttftMs, undefined);
  assert.deepEqual(tokens(20, 80, "excludes_cache_read"), tokens(100, 80, "includes_cache_read"));
  assert.deepEqual(JSON.parse(JSON.stringify(tokens(0, 0, "includes_cache_read"))),
    { promptTokens: 0, freshInputTokens: 0, cachedInputTokens: 0, cacheHitPct: 0 });
  assert.equal(tokens(100, undefined, "includes_cache_read").freshInputTokens, undefined);
  assert.deepEqual(scaleBucketsExact([0, 1, 1, 2], 7), [0, 2, 2, 3]);
  assert.equal(scaleBucketsExact([0], 5), undefined);
});


function varint(value) {
  const result = [];
  for (let rest = BigInt(value); ; rest >>= 7n) {
    result.push(Number(rest & 127n) | (rest > 127n ? 128 : 0));
    if (rest <= 127n) return Buffer.from(result);
  }
}
const num = (id, value) => Buffer.concat([varint(id * 8), varint(value)]);
const msg = (id, value) => {
  const bytes = Buffer.isBuffer(value) ? value : Buffer.from(value);
  return Buffer.concat([varint(id * 8 + 2), varint(bytes.length), bytes]);
};
const concat = (...parts) => Buffer.concat(parts);
function nativeAgyFixture(path) {
  const db = new DatabaseSync(path);
  db.exec("PRAGMA journal_mode=WAL; CREATE TABLE trajectory_meta(cascade_id TEXT); INSERT INTO trajectory_meta VALUES('native'); CREATE TABLE steps(idx INTEGER,step_type INTEGER,status INTEGER,metadata BLOB); CREATE TABLE gen_metadata(idx INTEGER,data BLOB)");
  const add = db.prepare("INSERT INTO steps VALUES(?,15,3,?)");
  const report = db.prepare("INSERT INTO gen_metadata VALUES(?,?)");
  function step(index, origin) {
    const start = 1800000000 + index;
    add.run(index, concat(msg(1,num(1,start)), msg(7,num(1,start+1)),
      msg(20,concat(num(2,index),msg(4,origin)))));
    const bucket = (type, size, ...children) => msg(1, concat(num(2,type),num(4,size),...children));
    const detail = (name, size) => msg(5,concat(msg(1,name),num(3,size)));
    const context = msg(9, msg(10, concat(num(4,2000),msg(3,concat(
      bucket(3,20),bucket(5,0),bucket(7,80,detail("PLANNER_RESPONSE",25),detail("GENERIC",45),detail("USER_INPUT",10)),
    )))));
    const usage = msg(4,concat(msg(1,"native-model"),num(2,90),num(5,10),num(3,60),num(9,0)));
    const chat = concat(usage, context, msg(11,num(2,100_000_000)),msg(19,"native-upstream"));
    report.run(index, concat(msg(1,chat),num(2,index)));
  }
  step(1, "native");
  step(2, "other-session");
  return db;
}

async function listen(server) {
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  return "http://127.0.0.1:" + server.address().port;
}
function close(server) {
  server.closeAllConnections();
  return new Promise(resolve => server.close(resolve));
}
async function waitIndexed(read) {
  let current;
  const end = Date.now() + 10000;
  while (Date.now() < end) {
    current = await read();
    if (!current.indexing) return current;
    await delay(250);
  }
  assert.fail("Codex index did not catch up: " + current?.telemetryRevision);
}

test("normal routes provide telemetry, lossless buckets and conditional reads, with a resumable Codex index", { timeout: 22000 }, async (t) => {
  const parent = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-tests"));
  await mkdir(parent, { recursive: true });
  const root = await mkdtemp(join(parent, "telemetry-"));
  const home = join(root, "codex");
  const sessions = join(home, "sessions");
  const runtime = join(root, "runtime");
  await mkdir(sessions, { recursive: true });
  const roll = join(sessions, "parent.jsonl");
  const child = join(sessions, "child.jsonl");
  const index = new DatabaseSync(join(home, "state_5.sqlite"));
  index.exec("CREATE TABLE threads(id TEXT PRIMARY KEY, rollout_path TEXT, model TEXT, reasoning_effort TEXT); CREATE TABLE thread_spawn_edges(parent_thread_id TEXT,child_thread_id TEXT,status TEXT)");
  index.prepare("INSERT INTO threads VALUES(?,?,?,?)").run("p", roll, "gpt-test", "low");
  index.prepare("INSERT INTO threads VALUES(?,?,?,?)").run("c", child, "gpt-test", "low");
  index.prepare("INSERT INTO thread_spawn_edges VALUES('p','c','closed')").run();
  index.close();
  await writeFile(roll, [
    record("event_msg", event("task_started", "one", { model_context_window: 2000 }), 1),
    record("token_usage_record", usage("r-one", "one"), 2),
    record("token_usage_record", usage("r-one", "one"), 2),
    record("event_msg", event("task_complete", "one", { duration_ms: 11000, time_to_first_token_ms: 10000 }), 3),
    record("event_msg", event("task_started", "two"), 4),
    record("response_item", { type: "function_call" }, 4),
    record("token_usage_record", usage("r-two", "two", 420, 100), 5),
    record("event_msg", event("task_complete", "two", { duration_ms: 2000, time_to_first_token_ms: 800 }), 6),
    record("compacted", { replacement_history: ["x".repeat(17 * 1024 * 1024)], compaction_response_id: "unmeasured",
      latest_token_usage_record: usage("r-two", "two", 420, 100) }, 7),
    record("event_msg", event("token_count", "two", { info: {
      model_context_window: 2000, last_token_usage: { input_tokens: 0, output_tokens: 0, total_tokens: 201 },
    } }), 7),
  ].join(""));
  await writeFile(child, record("event_msg", event("task_started", "child"), 3) +
    record("token_usage_record", usage("child-r", "child", 10, 30), 4) +
    record("event_msg", event("task_complete", "child", { duration_ms: 800, time_to_first_token_ms: 150 }), 5));

  const agy = join(root, "antigravity");
  await mkdir(agy, { recursive: true });
  const telemetryFile = join(agy, "trajectory_usage_cache.json");
  const example = { isComplete: true, stepIndex: 1, modelKey: "model-test", responseModel: "upstream-test",
    modelDisplayName: "Test (High)", createdAt: at(5), inputTokens: 20, cacheReadTokens: 80, outputTokens: 60,
    thinkingTokens: 0, totalDurationSec: 11, nativeTtftSec: 10, reportedContextLimitTokens: 2048, maxContextBudgetTokens: 1800,
    contextBreakdown: { messagesTokens: 70, userInputTokens: 20, assistantTokens: 30, toolResultsTokens: 20,
      systemPromptTokens: 20, userRulesTokens: 10, checkpointTokens: 0, skillsTokens: 0 } };
  await writeFile(telemetryFile, JSON.stringify({
    history: { steps: [{ ...example, totalDurationSec: 1, nativeTtftSec: 0 }], subagentRefs: [] },
    mixed: { steps: [example, { ...example, stepIndex: 2, outputTokens: 120, nativeTtftSec: 5,
      totalDurationSec: 8 }, { ...example, stepIndex: 3, nativeTtftSec: null }], subagentRefs: [] },
    active: { steps: [{ ...example, stepIndex: 4, inputTokens: 40 }], subagentRefs: [] },
    compacted: { steps: [example, { ...example, isCompactionStep: true, stepIndex: 2, outputTokens: 30,
      contextBreakdown: { messagesTokens: 100 } }], subagentRefs: [] },
  }));
  const nativeDir = join(agy, "conversations");
  await mkdir(nativeDir);
  const nativeWriter = nativeAgyFixture(join(nativeDir, "native.db"));
  t.after(() => nativeWriter.close());
  const lumiDb = join(root, "lumi.sqlite");
  const db = new DatabaseSync(lumiDb);
  db.exec("CREATE TABLE requests(id TEXT PRIMARY KEY,conversation_id TEXT,payload TEXT); CREATE TABLE request_details(id TEXT PRIMARY KEY,snapshot TEXT,normalized TEXT); CREATE TABLE compressions(id TEXT PRIMARY KEY,payload TEXT)");
  const insert = db.prepare("INSERT INTO requests VALUES(?,?,?)");
  for (let i = 1; i <= 25; i++) {
    insert.run("l-" + i, "primary", JSON.stringify({ model: "lumi-fixture", purpose: "conversation", status: "complete",
      actualInput: i === 25 ? 100 : 200, cachedInput: 0, output: 0, cost: 0, firstTextMs: 0, latencyMs: 900, window: 1000,
      inputBudget: 900, createdAt: at(i), inputAttribution: {
        perModule: { "runtime.contract": { tokens: 3 }, "skills.catalog": { tokens: 0 }, "history.replay": { tokens: 8 } },
        shared: { tokens: 3 },
      } }));
    db.prepare("INSERT INTO request_details VALUES(?,?,?)").run("l-" + i,
      '{"settings":{"reasoningLevel":"low"}}', '{"usage":{"input":100,"reasoning":0,"cost":{"total":0}}}');
  }
  insert.run("other", "alternate", '{"actualInput":133,"cachedInput":0,"output":100,"window":1000,"status":"complete","latencyMs":12000,"firstTextMs":11000}');
  db.close();
  let active = "primary";
  const lumi = createServer((req, res) => {
    res.setHeader("content-type", "application/json");
    res.end(JSON.stringify({ conversationId: active }));
  });
  const lumiBaseUrl = await listen(lumi);
  let gateway;
  t.after(async () => { await gateway?.close(); await close(lumi); });
  const config = { stateDir: runtime, appKey: key, codexHome: home, codexExe: process.execPath,
    antigravityBrain: join(agy, "brain"), antigravityTelemetryCache: telemetryFile, lumiDatabase: lumiDb,
    lumiBaseUrl, fridgeBaseUrl: lumiBaseUrl };
  let url;
  async function restart() {
    await gateway?.close();
    gateway = await createGateway(config);
    url = await listen(gateway.server);
  }
  await restart();
  const request = (suffix, headers) => fetch(url + suffix, { headers: { "X-Pocket-App-Key": key, ...headers } });
  const route = (id, view="context") => "/api/timeline?view=" + view + "&sessionId=" + encodeURIComponent(id);
  const l1 = async id => (await request(route(id))).json();
  const detail = (id, query="") => request(route(id,"session-telemetry")+query);
  const [codexFirst, ag] = await Promise.all([l1("codex:p"), l1("antigravity:history")]);
  for (const v of [codexFirst, ag]) {
    assert.equal(v.status, "available");
    assert.ok(Buffer.byteLength(JSON.stringify(v)) <= 1200);
    assert.equal(v.performance?.charsPerSec, undefined);
  }
  assert.equal(ag.inputTokens, 100);
  assert.equal(ag.occupiedTokens, 160);
  assert.equal(ag.performance.tokPerSec, 60);
  assert.equal(ag.actualModelId, "upstream-test");
  const hasLumi = Boolean(platformDirectory.declaration("lumi"));
  if (hasLumi) {
    const light = await l1("lumi:main");
    assert.equal(light.status, "available");
    assert.ok(Buffer.byteLength(JSON.stringify(light)) <= 1200);
    assert.equal(light.performance?.charsPerSec, undefined);
    assert.equal(light.cachedInputTokens, 0);
    assert.equal(light.performance.ttfbMs, 0);
    assert.equal(light.cost.latestStepUsd, 0);
  }
  if (platformDirectory.declaration("aistudio")) {
    assert.equal((await l1("aistudio:fixture")).status, "unsupported");
  }
  const ag2 = await (await detail("antigravity:history")).json();
  assert.equal(ag2.buckets.items.reduce((n,b) => n + b.tokens, 0), 160);
  assert.equal(ag2.buckets.items.find(row => row.key === "skills").tokens, 0);
  const mixed = await (await detail("antigravity:mixed", "&include=overview,steps,agents,models")).json();
  assert.equal(mixed.stepsPage.items[2].generationMs, 1000);
  assert.equal(mixed.stepsPage.items[2].durationMs, 11000);
  assert.equal(mixed.stepsPage.items[2].ttftMs, 10000);
  assert.equal(mixed.overview.performance.avgTokPerSec, 45);
  assert.equal(mixed.models[0].avgTokPerSec, 45);
  assert.equal(mixed.agents[0].avgTokPerSec, 45);
  assert.equal(mixed.stepsPage.items[0].tokPerSec, undefined);
  assert.equal(mixed.stepsPage.items[0].totalTokPerSec, 5.5);
  assert.equal(mixed.stepsPage.items[0].speedBasis, "request_total");
  const compressed = await (await detail("antigravity:compacted")).json();
  assert.equal(compressed.buckets.postCompactionInherited, true);
  assert.equal(compressed.buckets.alignedToTokens, 60);
  assert.equal(compressed.buckets.items.find(row => row.key === "memory_summary").tokens, 30);
  assert.equal(compressed.buckets.items.find(row => row.key === "tool_results").tokens, 0);

  const native = await (await detail("antigravity:native")).json();
  assert.equal(native.source, "antigravity.sqlite");
  assert.equal(native.stepsPage.totalCount, 1);
  assert.equal(native.stepsPage.items[0].stepId, "ag-1");
  assert.equal(native.stepsPage.items[0].tokPerSec, 66.7);
  assert.equal(native.buckets.items.find(v => v.key === "tool_results").tokens, 45);
  assert.equal(native.buckets.items.find(v => v.key === "skills").tokens, 0);
  assert.equal(native.buckets.items.reduce((n,b) => n + b.tokens, 0), 160);

  let lumiCursor;
  if (hasLumi) {
    const l2 = await detail("lumi:main", "&limit=50&compact=1");
    const wire = await l2.text();
    const parsed = JSON.parse(wire);
    lumiCursor = parsed.stepsPage.nextBeforeStep;
    assert.ok(Buffer.byteLength(wire) < 24000);
    assert.equal(parsed.stepsPage.items.length, 20);
    assert.equal(parsed.stepsPage.totalCount, 25);
    assert.equal(parsed.rangeSummaries.all.callCount, 25);
    assert.equal(parsed.rangeSummaries.all.totalDurationMs, 25 * 900);
    assert.equal(parsed.rangeSummaries.all.avgCacheHitPct, 0);
    assert.equal(parsed.rangeSummaries.all.totalCachedInputTokens, 0);
    assert.equal(parsed.rangeSummaries.all.totalUncachedInputTokens, 24 * 200 + 100);
    assert.equal(parsed.rangeSummaries.all.totalInputTokens, 24 * 200 + 100);
    assert.equal(parsed.rangeSummaries.all.totalOutputTokens, 0);
    assert.equal(parsed.buckets.items.reduce((n,b) => n + b.tokens, 0), 100);
    const next = await (await detail("lumi:main", "&include=steps&beforeStep=" + parsed.stepsPage.nextBeforeStep)).json();
    assert.deepEqual(next.stepsPage.items.map(row => row.stepId), ["l-5", "l-4", "l-3", "l-2", "l-1"]);
    assert.equal(next.overview, undefined);
    assert.equal((await detail("antigravity:history", "&beforeStep=" + parsed.stepsPage.nextBeforeStep)).status, 400);
    for (const conditional of [
      request(route("lumi:main", "session-telemetry") + "&limit=50&compact=1", { "If-None-Match": l2.headers.get("etag") }),
      detail("lumi:main", "&limit=50&compact=1&ifNoneMatch=" + parsed.telemetryRevision),
    ]) {
      const response = await conditional;
      assert.equal(response.status, 304);
      assert.equal(await response.text(), "");
      assert.equal(response.headers.get("etag"), l2.headers.get("etag"));
    }
    const different = await detail("lumi:main", "&include=buckets&ifNoneMatch=" + parsed.telemetryRevision);
    assert.equal(different.status, 200);
  }
  const alias = await request("/api/agents/sessions/antigravity%3Ahistory/context");
  assert.equal((await alias.json()).inputTokens, 100);

  const done = await waitIndexed(() => l1("codex:p"));
  assert.deepEqual(done.calls, { total: 3, main: 2, subagent: 1, compaction: 0 });
  assert.equal(done.compactionCount, 1);
  assert.equal(done.lastCompactedAt, at(7));
  assert.equal(done.occupiedTokens, 201);
  assert.equal(done.usedPercent, 10.1);
  assert.equal(done.inputTokens, 420);
  assert.equal(done.performance.avgTokPerSec, 70);
  assert.equal(done.performance.speedSamples, 1);
  const primary = await detail("codex:p", "&include=overview&agentScope=main");
  assert.equal(primary.status, 200);
  const primaryView = await primary.json();
  assert.equal(primaryView.agentScope, "main");
  assert.equal(primaryView.overview.calls.total, 2);
  assert.equal(primaryView.overview.platform, undefined);

  const c1 = await (await detail("codex:p", "&include=buckets,steps,agents,models&limit=1")).json();
  assert.equal(c1.buckets.status, "unavailable"); // Compaction without a subsequent input measurement.
  assert.deepEqual(c1.buckets.items, []);
  assert.equal(c1.stepsPage.items[0].stepId, "r-two");
  assert.equal(c1.stepsPage.items[0].tokPerSec, undefined);
  assert.equal(c1.stepsPage.items[0].durationMs, undefined);
  assert.equal(c1.stepsPage.items[0].turnDurationMs, 2000);
  assert.equal(c1.stepsPage.items[0].turnTtftMs, 800);
  const cBefore = c1.stepsPage.nextBeforeStep;
  const legacyCursor = cursor("telemetry:codex:p:all", 1);
  assert.equal((await detail("codex:p", "&include=steps&beforeStep=" + legacyCursor)).status, 400);
  assert.throws(() => position("telemetry:codex:p:all", cBefore), (error) => error.code === "INVALID_CURSOR");
  assert.deepEqual(c1.agents.map(x => x.callCount), [2, 1]);
  assert.equal(c1.models[0].callCount, 3);
  assert.equal(c1.models[0].avgTokPerSec, 70);
  assert.equal(c1.rangeSummaries.all.callCount, 3);
  assert.equal(c1.rangeSummaries.all.totalDurationMs, 13800);
  assert.equal(c1.rangeSummaries.all.totalCachedInputTokens, 0);
  assert.equal(c1.rangeSummaries.all.totalUncachedInputTokens, 830);
  assert.equal(c1.rangeSummaries.all.totalInputTokens, 830);
  assert.equal(c1.rangeSummaries.all.totalOutputTokens, 200);
  const cMainSteps = await (await detail("codex:p", "&include=steps&agentScope=main&limit=1")).json();
  assert.equal(cMainSteps.rangeSummaries.all.callCount, 2);
  assert.equal(cMainSteps.rangeSummaries.all.totalDurationMs, 13000);
  assert.equal(cMainSteps.rangeSummaries.all.totalCachedInputTokens, 0);
  assert.equal(cMainSteps.rangeSummaries.all.totalUncachedInputTokens, 820);
  assert.equal(cMainSteps.rangeSummaries.all.totalInputTokens, 820);
  assert.equal(cMainSteps.rangeSummaries.all.totalOutputTokens, 170);

  await appendFile(roll, record("event_msg", event("task_started", "three"), 8)
    + record("token_usage_record", usage("r-three", "three", 450), 9)
    + record("event_msg", event("task_complete", "three", { duration_ms: 1000, time_to_first_token_ms: 0 }), 10));
  await restart();
  const duringAppend = await (await detail("codex:p", "&include=steps&limit=1")).json();
  assert.equal(duringAppend.indexing, true);
  assert.equal(duringAppend.stepsPage.status, "stale");
  assert.equal(duringAppend.stepsPage.items[0].stepId, "r-two");
  assert.equal(duringAppend.stepsPage.totalCount, 3);
  const updated = await waitIndexed(() => l1("codex:p"));
  assert.equal(updated.calls.total, 4);
  assert.equal(updated.inputTokens, 450);
  const afterCompaction = (await (await detail("codex:p", "&include=buckets&agentScope=main")).json()).buckets;
  assert.equal(afterCompaction.status, "available");
  assert.equal(afterCompaction.alignedToTokens, 450);
  assert.deepEqual(afterCompaction.items.map(row => [row.key, row.tokens]), [["codex_unknown", 450]]);
  assert.notEqual(updated.telemetryRevision, done.telemetryRevision);
  const oldPage = await (await detail("codex:p", "&include=steps&beforeStep=" + cBefore)).json();
  assert.deepEqual(oldPage.stepsPage.items.map(x => x.stepId), ["child-r", "r-one"]);
  const firstCall = oldPage.stepsPage.items[1];
  assert.deepEqual([firstCall.durationMs, firstCall.ttftMs, firstCall.generationMs, firstCall.tokPerSec],
    [11000, 10000, 1000, 70]);
  assert.deepEqual(oldPage.stepsPage.items.map(x => x.isSubagent), [true, false]);
  const own = await (await detail("codex:c", "&include=steps&agentScope=main")).json();
  assert.equal(own.stepsPage.items[0].isSubagent, true);
  assert.equal((await detail("codex:p", "&agentScope=main&beforeStep=" + cBefore)).status, 400);
  if (hasLumi) {
    active = "alternate";
    await delay(1100);
    assert.equal((await detail("lumi:main", "&beforeStep=" + lumiCursor)).status, 400);
    const alternate = await l1("lumi:main");
    assert.equal(alternate.inputTokens, 133);
    assert.equal(alternate.performance.avgTokPerSec, 100);
    assert.equal(alternate.performance.speedBasis, "generation");
  }
});

test("rangeSummaries computes exact today/week/all aggregates respecting tzOffsetMinutes across full history", { timeout: 15000 }, async (t) => {
  // Pure boundary & aggregation check for Monday 2026-11-30 02:00 +08:00 (UTC 2026-11-29 18:00)
  const nowUtc = Date.parse("2026-11-29T18:00:00Z");
  const boundsUtc8 = callRangeBounds(nowUtc, 480);
  assert.equal(boundsUtc8.dayKey, "2026-11-30");
  assert.equal(boundsUtc8.todayStartMs, Date.parse("2026-11-29T16:00:00Z"));
  assert.equal(boundsUtc8.weekStartMs, Date.parse("2026-11-29T16:00:00Z")); // Monday == today

  // Same instant in UTC (Sunday 2026-11-29 18:00Z -> week started Monday 2026-11-23 00:00Z)
  const boundsUtc0 = callRangeBounds(nowUtc, 0);
  assert.equal(boundsUtc0.dayKey, "2026-11-29");
  assert.equal(boundsUtc0.todayStartMs, Date.parse("2026-11-29T00:00:00Z"));
  assert.equal(boundsUtc0.weekStartMs, Date.parse("2026-11-23T00:00:00Z"));

  const samples = [
    { createdAt: "2026-11-29T16:05:00Z", cacheHitPct: 80, durationMs: 1200, promptTokens: 1000, cachedInputTokens: 800, freshInputTokens: 200, outputTokens: 100 }, // today in +08, today in UTC
    { createdAt: "2026-11-29T15:59:59Z", cacheHitPct: 100, durationMs: 3000, promptTokens: 500, cachedInputTokens: 500, freshInputTokens: 0, outputTokens: 200 }, // yesterday in +08 (prev week!), today in UTC
    { createdAt: "2026-11-25T10:00:00Z", cacheHitPct: 50, durationMs: 4000, promptTokens: 600, cachedInputTokens: 300, freshInputTokens: 300, outputTokens: 300 }, // earlier in UTC week, last week in +08
    { createdAt: "2026-11-10T10:00:00Z", cacheHitPct: 0, durationMs: 5000, promptTokens: 400, cachedInputTokens: 0, freshInputTokens: 400, outputTokens: 400 }, // old
  ];
  const sumUtc8 = summarizeCallRanges(samples, nowUtc, 480);
  assert.deepEqual(sumUtc8.today, {
    callCount: 1, avgCacheHitPct: 80, totalDurationMs: 1200,
    totalCachedInputTokens: 800, totalUncachedInputTokens: 200, totalInputTokens: 1000, totalOutputTokens: 100,
  });
  assert.deepEqual(sumUtc8.week, {
    callCount: 1, avgCacheHitPct: 80, totalDurationMs: 1200,
    totalCachedInputTokens: 800, totalUncachedInputTokens: 200, totalInputTokens: 1000, totalOutputTokens: 100,
  });
  assert.deepEqual(sumUtc8.all, {
    callCount: 4, avgCacheHitPct: 57.5, totalDurationMs: 13200,
    totalCachedInputTokens: 1600, totalUncachedInputTokens: 900, totalInputTokens: 2500, totalOutputTokens: 1000,
  });
  assert.equal(sumUtc8.all.totalCachedInputTokens + sumUtc8.all.totalUncachedInputTokens, sumUtc8.all.totalInputTokens);

  const sumUtc0 = summarizeCallRanges(samples, nowUtc, 0);
  assert.deepEqual(sumUtc0.today, {
    callCount: 2, avgCacheHitPct: 90, totalDurationMs: 4200,
    totalCachedInputTokens: 1300, totalUncachedInputTokens: 200, totalInputTokens: 1500, totalOutputTokens: 300,
  });
  assert.deepEqual(sumUtc0.week, {
    callCount: 3, avgCacheHitPct: 76.7, totalDurationMs: 8200,
    totalCachedInputTokens: 1600, totalUncachedInputTokens: 500, totalInputTokens: 2100, totalOutputTokens: 600,
  });
  assert.deepEqual(sumUtc0.all, {
    callCount: 4, avgCacheHitPct: 57.5, totalDurationMs: 13200,
    totalCachedInputTokens: 1600, totalUncachedInputTokens: 900, totalInputTokens: 2500, totalOutputTokens: 1000,
  });

  // Malformed cached > prompt and partial cache-split samples never violate cached + uncached === totalInput
  const clamped = summarizeCallRanges([
    { createdAt: "2026-11-29T16:05:00Z", promptTokens: 100, cachedInputTokens: 140, outputTokens: 20 },
  ], nowUtc, 480);
  assert.deepEqual(clamped.all, {
    callCount: 1, totalCachedInputTokens: 100, totalUncachedInputTokens: 0, totalInputTokens: 100, totalOutputTokens: 20,
  });
  const mixedSplit = summarizeCallRanges([
    { createdAt: "2026-11-29T16:05:00Z", promptTokens: 100, cachedInputTokens: 80, outputTokens: 20 },
    { createdAt: "2026-11-29T16:06:00Z", promptTokens: 50, outputTokens: 10 },
  ], nowUtc, 480);
  assert.deepEqual(mixedSplit.all, { callCount: 2, totalInputTokens: 150, totalOutputTokens: 30 });

  // End-to-end HTTP route check: limit=2 still returns complete rangeSummaries over all 25 calls
  const parent = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-tests"));
  await mkdir(parent, { recursive: true });
  const root = await mkdtemp(join(parent, "telemetry-ranges-"));
  const agy = join(root, "antigravity");
  const runtime = join(root, "runtime");
  await mkdir(agy, { recursive: true });
  const telemetryFile = join(agy, "trajectory_usage_cache.json");
  const nowMs = Date.now();
  const boundsNow = callRangeBounds(nowMs, 480);
  const inToday = new Date(boundsNow.todayStartMs + 60_000).toISOString();
  const oldDay = new Date(boundsNow.weekStartMs - 10 * 86_400_000).toISOString();
  const steps = Array.from({ length: 25 }, (_, i) => ({
    isComplete: true,
    stepIndex: i + 1,
    modelKey: "model-range",
    modelDisplayName: "Range Test",
    createdAt: i < 20 ? oldDay : inToday, // 20 old + 5 today
    inputTokens: 20,
    cacheReadTokens: 80, // 80% cache hit
    outputTokens: 100,
    totalDurationSec: 2, // 2000ms each
    nativeTtftSec: 0.5,
  }));
  await writeFile(telemetryFile, JSON.stringify({ full: { steps, subagentRefs: [] } }));
  const gateway = await createGateway({ stateDir: runtime, appKey: key, codexHome: root,
    antigravityBrain: join(agy, "brain"), antigravityTelemetryCache: telemetryFile });
  t.after(() => gateway.close());
  const url = await listen(gateway.server);
  const fetchTelemetry = (path) => fetch(url + path, { headers: { "X-Pocket-App-Key": key } });

  const res = await fetchTelemetry("/api/timeline?view=session-telemetry&sessionId=antigravity%3Afull&include=overview,steps&limit=2&tzOffsetMinutes=480");
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.stepsPage.items.length, 2);
  assert.equal(body.stepsPage.totalCount, 25);
  assert.deepEqual(body.rangeSummaries.today, {
    callCount: 5, avgCacheHitPct: 80, totalDurationMs: 10000,
    totalCachedInputTokens: 400, totalUncachedInputTokens: 100, totalInputTokens: 500, totalOutputTokens: 500,
  });
  assert.deepEqual(body.rangeSummaries.week, {
    callCount: 5, avgCacheHitPct: 80, totalDurationMs: 10000,
    totalCachedInputTokens: 400, totalUncachedInputTokens: 100, totalInputTokens: 500, totalOutputTokens: 500,
  });
  assert.deepEqual(body.rangeSummaries.all, {
    callCount: 25, avgCacheHitPct: 80, totalDurationMs: 50000,
    totalCachedInputTokens: 2000, totalUncachedInputTokens: 500, totalInputTokens: 2500, totalOutputTokens: 2500,
  });
  assert.equal(
    body.rangeSummaries.all.totalCachedInputTokens + body.rangeSummaries.all.totalUncachedInputTokens,
    body.rangeSummaries.all.totalInputTokens,
  );
  assert.equal(body.rangeSummaries.all.totalInputTokens, body.overview.totals.prompt);
  assert.equal(body.rangeSummaries.all.totalCachedInputTokens, body.overview.totals.cached);
  assert.equal(body.rangeSummaries.all.totalOutputTokens, body.overview.totals.output);
  assert.ok(Buffer.byteLength(JSON.stringify(body.rangeSummaries)) < 600);

  // Direct /telemetry alias endpoint also supports tzOffsetMinutes and returns rangeSummaries
  const direct = await fetchTelemetry("/api/agents/sessions/antigravity%3Afull/telemetry?include=steps&limit=2&tzOffsetMinutes=480");
  assert.equal(direct.status, 200);
  const directBody = await direct.json();
  assert.deepEqual(directBody.rangeSummaries, body.rangeSummaries);

  // Invalid tzOffsetMinutes rejected with 400
  const badTz = await fetchTelemetry("/api/timeline?view=session-telemetry&sessionId=antigravity%3Afull&include=steps&tzOffsetMinutes=9999");
  assert.equal(badTz.status, 400);
});

test("SSE deduplicates context and sends completion after the 400 ms flush window", { timeout: 8000 }, async (t) => {
  let current = "running", finalAt;
  const contextReads = [];
  const server = createServer((req, res) => stream(req, res, {
    after:"initial", initialState:"running", sessionId:"codex:fixture", interval:25,
    change: async () => ({ events: [], next: "initial", status: current }),
    context: async () => {
      contextReads.push({ ms: performance.now(), state: current });
      return { ok:true, schemaVersion:2, telemetryRevision: current === "running" ? "initial" : "completed" };
    },
  }));
  const url = await listen(server);
  t.after(() => close(server));
  const response = await fetch(url, { signal: AbortSignal.timeout(5000) });
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let wire = "";
  try {
    while (!wire.includes('"telemetryRevision":"initial"')) wire += decoder.decode((await reader.read()).value);
    assert.equal(contextReads.length, 1);
    finalAt = performance.now();
    current = "idle";
    while (!wire.includes('"telemetryRevision":"completed"')) wire += decoder.decode((await reader.read()).value);
    assert.equal(contextReads.length, 2);
    assert.ok(contextReads[1].ms - finalAt >= 380);
    assert.ok(contextReads[1].ms - finalAt < 1250);
    assert.equal((wire.match(/event: context/g) ?? []).length, 2);
    assert.match(wire, /"status":"idle"/);
  } finally { await reader.cancel(); }
});
