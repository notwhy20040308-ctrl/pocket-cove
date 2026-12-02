import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { codexTelemetry } from "../gateway/adapters/codex/telemetry.mjs";
import { liveTelemetry } from "../gateway/adapters/codex/live-telemetry.mjs";
import { createCodexPlatform } from "../gateway/adapters/codex/index.mjs";
import { tmpdir } from "node:os";

const timestamp = ms => new Date(1800000000000 + ms).toISOString();
const record = (type, payload, ms) => JSON.stringify({ type, payload, timestamp: timestamp(ms) }) + "\n";
const event = (type, turn_id, ms, extra) => record("event_msg", { type, turn_id, ...extra }, ms);
const usage = { input_tokens: 240, cached_input_tokens: 200, output_tokens: 80, reasoning_output_tokens: 12, total_tokens: 320 };

async function fixture() {
  const parent = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(parent, { recursive: true });
  const root = await mkdtemp(join(parent, "codex-timing-"));
  await mkdir(join(root, "sessions"));
  const file = join(root, "sessions", "test.jsonl");
  const db = new DatabaseSync(join(root, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,rollout_path TEXT,model TEXT)");
  db.prepare("INSERT INTO threads VALUES('test',?,'model')").run(file);
  db.close();
  return { root, file, config: { stateDir: root, codexHome: root } };
}

async function indexed(telemetry) {
  const end = Date.now() + 10000;
  while (Date.now() < end) {
    const view = await telemetry.read("test");
    if (!view.indexing) return view;
    await delay(100);
  }
  assert.fail("timing index did not catch up");
}

test("rollout indexes unique legacy usage, subtracts only an observed delta and prefers native response IDs on replay", async t => {
  const { file, config } = await fixture();
  const snapshot = (turn, ms, total_tokens) => event("token_count", turn, ms, {
    info: { last_token_usage: usage, total_token_usage: { total_tokens } } });
  await writeFile(file, event("task_started", "one", 0) +
    event("token_count", "one", 0, { info: { last_token_usage: { input_tokens: 0, output_tokens: 0, total_tokens: 0 },
      total_token_usage: { total_tokens: 0 } } }) +
    event("agent_reasoning_delta", "other", 10, { delta: "other turn" }) +
    event("agent_message_delta", "one", 1, { delta: "" }) +
    event("agent_reasoning_delta", "one", 10000, { delta: "x" }) +
    snapshot("one", 10600, 320) + snapshot("one", 10700, 320) + event("task_complete", "one", 11000) +
    event("task_started", "two", 12000) +
    record("response_item", { type: "message", role: "assistant", content: [] }, 12500) +
    snapshot("two", 12700, 640) + record("token_usage_record", { turn_id: "two", response_id: "native", usage }, 12900) +
    event("task_complete", "two", 14000));
  const telemetry = codexTelemetry(config);
  t.after(() => telemetry.close());
  const view = await indexed(telemetry);
  const [second, first] = view.steps(10).items;
  assert.equal(view.calls.total, 2);
  assert.equal(view.performance.avgTokPerSec, 80);
  assert.equal(view.performance.speedSamples, 1);
  assert.equal(first.ttftBasis, "observed_delta");
  assert.equal(second.stepId, "native");
  assert.equal(second.tokPerSec, undefined);
  assert.equal(second.totalTokPerSec, 40);
  assert.equal(second.speedBasis, "request_total");
  assert.deepEqual([first.durationMs, first.ttftMs, first.generationMs, first.tokPerSec], [11000, 10000, 1000, 80]);
  assert.deepEqual([first.promptTokens, first.cachedInputTokens, first.outputTokens, first.thinkingTokens], [240, 200, 80, 12]);
});

test("managed app-server timing survives reload, ignores cut streams and joins rollout usage exactly once", async t => {
  const { root, file, config } = await fixture();
  let receive, clock = 0;
  const rpc = { subscribe(fn) { receive = fn; return () => { receive = undefined; }; } };
  const live = liveTelemetry(join(root, "codex-live-timing.sqlite"), rpc, () => clock);
  const emit = (method, turnId, extra = {}) => receive(method, { threadId: "test", turnId, ...extra });
  const start = id => emit("turn/started", id, { turn: { id } });
  const finish = id => emit("turn/completed", id, { turn: { id, status: "completed", durationMs: 5000 } });
  start("cut");
  receive("disconnect", {});
  finish("cut");
  assert.equal(live.read("test", "cut"), undefined);
  start("ok");
  clock = 1000;
  start("ok");
  emit("item/agentMessage/delta", "ok", { delta: "" });
  clock = 4000;
  emit("item/reasoning/textDelta", "ok", { delta: "x" });
  clock = 4500;
  emit("item/agentMessage/delta", "ok", { delta: "x" });
  const notification = { tokenUsage: { last: { inputTokens: 240, cachedInputTokens: 200, outputTokens: 80, reasoningOutputTokens: 12 } } };
  emit("thread/tokenUsage/updated", "ok", notification);
  emit("thread/tokenUsage/updated", "ok", notification);
  assert.equal(live.read("test", "ok").usage.freshInputTokens, 40);
  finish("ok");
  finish("ok");
  live.close();
  await writeFile(file, event("task_started", "ok", 0) +
    record("token_usage_record", { response_id: "one", turn_id: "ok", usage }, 4900) + event("task_complete", "ok", 5000));
  const telemetry = codexTelemetry(config, undefined, rpc);
  t.after(() => telemetry.close());
  const view = await indexed(telemetry);
  const call = view.steps(1).items[0];
  assert.deepEqual([call.durationMs, call.ttftMs, call.generationMs, call.tokPerSec], [5000, 4000, 1000, 80]);
  assert.equal(call.ttftBasis, "observed_delta");
  assert.equal(view.performance.tokPerSec, 80);
  assert.equal(view.calls.total, 1);
});

test("the managed platform receives stdio notifications on its existing RPC connection", async t => {
  const { root, file, config } = await fixture();
  const script = join(root, "app-server-fixture.mjs");
  await writeFile(script, [
    'import { createInterface } from "node:readline";',
    'const send = packet => console.log(JSON.stringify(packet));',
    'createInterface({ input: process.stdin }).on("line", line => {',
    '  const { id, method } = JSON.parse(line);',
    '  if (id === undefined) return;',
    '  if (method === "fixture/turn") {',
    '    const notify = (method, fields) => send({ method, params: { threadId: "test", ...fields } });',
    '    notify("turn/started", { turn: { id: "stdio" } });',
    '    notify("item/agentMessage/delta", { turnId: "stdio", delta: "x" });',
    '    notify("turn/completed", { turn: { id: "stdio", durationMs: 9000, status: "completed" } });',
    '  }',
    '  send({ id, result: {} });',
    '});',
  ].join("\n"));
  await writeFile(file, event("task_started", "stdio", 0) +
    record("token_usage_record", { turn_id: "stdio", response_id: "request", usage }, 8000) +
    event("task_complete", "stdio", 10000));
  const platform = createCodexPlatform({ ...config, codexExe: process.execPath, codexCliArgs: [script],
    codexManagedInstance: true }, {});
  t.after(() => platform.close());
  await platform.session.ensureRpc().call("fixture/turn", {});
  const view = await indexed(platform.telemetry);
  const row = view.steps(1).items[0];
  assert.equal(row.durationMs, 9000);
  assert.equal(row.ttftBasis, "observed_delta");
  assert.equal(row.generationMs, 9000 - row.ttftMs);
  assert.equal(row.tokPerSec, Math.round(800000 / row.generationMs) / 10);
});

test("Codex request timings bind a single sampling attempt and output item to its usage receipt across pages and restarts", async t => {
  const { root, file, config } = await fixture();
  const logs = new DatabaseSync(join(root, "logs_2.sqlite"));
  t.after(() => logs.close());
  logs.exec("CREATE TABLE logs(ts INTEGER,ts_nanos INTEGER,target TEXT,feedback_log_body TEXT,thread_id TEXT,process_uuid TEXT)");
  logs.exec("CREATE INDEX thread_time ON logs(thread_id,ts)");
  const log = logs.prepare("INSERT INTO logs VALUES(?,?,?,?,?,?)");
  const span = ":try_run_sampling_request{turn_id=t model=m}";
  const request = span + ':stream_request:model_client.stream_responses_websocket{websocket.warmup=false}: endpoint="/responses"';
  function insert(ms, target, line, process = "owner") {
    const tick = Date.parse(timestamp(ms));
    log.run(Math.floor(tick / 1000), (tick % 1000) * 1e6, target, line, "test", process);
  }
  const send = (ms) => insert(ms, "feedback_tags", request);
  const emit = (ms, item, process) => insert(ms, "codex_core::stream_events_utils",
    span + ' Output item item_type="reasoning" item_id="' + item + '"', process);
  function receipt(item, ms) {
    return record("response_item", { type: "reasoning", id: item, summary: [] }, ms - 2) +
      record("token_usage_record", { thread_id: "test", turn_id: "t", response_id: "resp-" + item, usage }, ms);
  }
  await writeFile(file, event("task_started", "t", 0) + receipt("first", 1000) +
    record("response_item", { type: "function_call", call_id: "action", name: "read", arguments: "{}" }, 1002) +
    record("response_item", { type: "function_call_output", call_id: "action", output: "ok" }, 3900) +
    receipt("late", 6000) + receipt("retry", 8000) + receipt("wrong-owner", 9000) + event("task_complete", "t", 10000));
  send(100); emit(900, "first");
  send(6100); send(6300); emit(7500, "retry");
  send(8200); emit(8800, "wrong-owner", "another-owner");
  let telemetry = codexTelemetry(config);
  t.after(() => telemetry.close());
  const firstView = await indexed(telemetry);
  const [wrong, retry, late, first] = firstView.steps(10).items;
  assert.deepEqual([wrong.durationMs, retry.durationMs, late.durationMs, first.durationMs], [undefined, undefined, undefined, 900]);
  assert.equal(first.durationBasis, "codex_request_to_usage");
  assert.equal(first.turnDurationMs, 10000);
  assert.equal(first.ttftMs, undefined);
  assert.equal(first.requestWindow, undefined);
  const baseline = await telemetry.read("test");
  send(4000); emit(5300, "late");
  await delay(2150);
  const changed = await telemetry.read("test");
  assert.notEqual(changed.sourceKey, baseline.sourceKey);
  const page = changed.steps(1, retry.ordinal);
  assert.deepEqual([page.items[0].stepId, page.items[0].durationMs], ["resp-late", 2000]);
  assert.deepEqual(changed.rangeSummaries("main", 0, Date.parse(timestamp(11000))).all, {
    callCount: 4, avgCacheHitPct: 83.3, totalDurationMs: 10000,
    totalCachedInputTokens: 800, totalUncachedInputTokens: 160, totalInputTokens: 960,
    totalOutputTokens: 320, totalRequestDurationMs: 2900, timedRequestCount: 2,
  });
  logs.exec("DELETE FROM logs");
  await telemetry.close();
  telemetry = codexTelemetry(config);
  const restored = await indexed(telemetry);
  assert.deepEqual(restored.steps(10).items.map(row => row.durationMs), [undefined, undefined, 2000, 900]);
  insert(11100, "feedback_tags", request.replace("turn_id=t ", "turn_id=solo "));
  insert(11400, "codex_core::stream_events_utils", span.replace("turn_id=t ", "turn_id=solo ") + ' Output item item_type="message" item_id="solo-output"');
  await appendFile(file, event("task_started", "solo", 11000) +
    record("response_item", { type: "message", role: "assistant", id: "solo-output", content: [] }, 12000) +
    record("token_usage_record", { thread_id: "test", turn_id: "solo", response_id: "solo-response", usage }, 12010) +
    event("task_complete", "solo", 12020, { duration_ms: 1020, time_to_first_token_ms: 400 }));
  const single = (await indexed(telemetry)).steps(1).items[0];
  assert.deepEqual([single.durationMs, single.turnDurationMs, single.ttftMs, single.generationMs, single.tokPerSec, single.speedTimingBasis],
    [910, 1020, 400, 620, 129, "turn"]);
});
