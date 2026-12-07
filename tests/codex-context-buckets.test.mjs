import assert from "node:assert/strict";
import { test } from "node:test";
import { consume, finishLargeRecord, largeRecordHeader, latestUsage } from "../gateway/adapters/codex/telemetry-records.mjs";
import { codexContextBuckets } from "../gateway/adapters/codex/context-buckets.mjs";
import { countVisibleText } from "../gateway/adapters/codex/local-token-count.mjs";

function rollout(countText) {
  const state = {};
  let offset = 0;
  const output = { step() {}, tool() {}, compaction() {}, countText };
  const push = (type, payload) => consume({ type, payload, at: new Date(++offset * 1000).toISOString() }, state, output, offset);
  const receipt = (id, input, output, thinking = 0, cached = 0) => push("token_usage_record", {
    response_id: id, usage: { input_tokens: input, cached_input_tokens: cached, output_tokens: output, reasoning_output_tokens: thinking },
  });
  const rows = () => codexContextBuckets(state, latestUsage(state));
  const sizes = () => Object.fromEntries(rows().map(row => [row.key.replace("codex_", ""), row.tokens]));
  return { state, push, receipt, rows, sizes };
}

test("uses measured prompt growth and event roles, independent of text size or language", () => {
  for (const body of ["甲", "abc".repeat(100_000)]) {
    const r = rollout();
    r.receipt("a", 1000, 40, 10, 900);
    assert.deepEqual(r.rows()[0].children.map(c => c.tokens), [900, 100]);
    r.push("response_item", { type: "function_call_output", output: body });
    r.push("response_item", { type: "reasoning" });
    r.push("response_item", { type: "function_call" });
    r.receipt("b", 1120, 25);
    r.receipt("b", 1120, 25);
    assert.deepEqual(r.sizes(), { unknown: 1010, assistant: 30, tool: 80 });
    r.push("response_item", { type: "message", role: "user", content: body });
    r.receipt("c", 1200, 10, 0, 1190);
    assert.deepEqual(r.sizes(), { unknown: 1010, assistant: 55, tool: 80, user: 55 });
  }
});

test("mixed input stays unattributed, large records retain role and compaction resets the baseline", () => {
  const r = rollout();
  r.receipt("a", 500, 10);
  for (const item of [{ type: "message", role: "user" }, { type: "custom_tool_call_output" }]) {
    const head = largeRecordHeader(JSON.stringify({ type: "response_item", payload: item }));
    r.push("response_item", finishLargeRecord(head, "").payload);
  }
  r.receipt("b", 600, 20);
  assert.deepEqual(r.sizes(), { unknown: 590, assistant: 10 });
  r.push("compacted", {});
  assert.equal(r.rows(), undefined);
  r.receipt("c", 310, 15);
  assert.deepEqual(r.sizes(), { unknown: 310 });
  r.push("response_item", { type: "agent_message" });
  r.receipt("d", 410, 10);
  assert.deepEqual(r.sizes(), { unknown: 310, assistant: 15, subagent: 85 });
  r.push("turn_context", { model: "different" });
  r.receipt("e", 490, 30);
  assert.deepEqual(r.sizes(), { unknown: 490 });
  r.receipt("f", 250, 1);
  assert.deepEqual(r.sizes(), { unknown: 250 });
});

test("a legacy token count exposes real cache measurements without guessing content", () => {
  const r = rollout();
  r.push("event_msg", { type: "token_count", info: { last_token_usage: { input_tokens: 80, cached_input_tokens: 31 } } });
  assert.deepEqual(r.sizes(), { unknown: 80 });
  assert.deepEqual(r.rows()[0].children.map(c => c.tokens), [31, 49]);
  r.push("event_msg", { type: "thread_rolled_back", num_turns: 1 });
  assert.equal(r.rows(), undefined);
});

test("first prompt separates project rules and user text in the same block, skills and tool schemas", () => {
  const r = rollout(countVisibleText);
  const rules = "# AGENTS.md instructions\n<INSTRUCTIONS>项目规则</INSTRUCTIONS>";
  const skill = "<skills_instructions>目录</skills_instructions>";
  const tool = { name: "mcp__sample", tools: [] };
  r.push("session_meta", { base_instructions: { text: "hello world" } });
  r.push("response_item", { type: "message", role: "user", content: [{ text: rules + "\n你好世界" }] });
  r.push("response_item", { type: "message", role: "developer", content: [{ text: skill }] });
  r.push("response_item", { type: "additional_tools", tools: [tool] });
  r.receipt("first", 1000, 13);
  const sizes = r.sizes();
  assert.equal(sizes.base, 2);
  assert.equal(sizes.user, 2);
  assert.equal(sizes.project, countVisibleText(rules));
  assert.equal(sizes.skills, countVisibleText(skill));
  assert.equal(sizes.schema, countVisibleText(JSON.stringify(tool)));
  assert.equal(Object.values(sizes).reduce((a,b) => a+b), 1000);
  assert.ok(sizes.unknown > 0);
  assert.ok(!JSON.stringify(r.state).includes("项目规则"));
});

test("mixed inputs are capped to the receipt, tool returns join by call ID, cache and generated calls stay separate", () => {
  const r = rollout(countVisibleText);
  const item = payload => r.push("response_item", payload);
  item({ type: "function_call", name: "exec_command", call_id: "a", arguments: "hello world" });
  item({ type: "custom_tool_call", name: "apply_patch", call_id: "b", input: "hello world" });
  r.receipt("first", 100, 5, 1, 50);
  item({ type: "custom_tool_call_output", call_id: "b", output: "hello world" });
  item({ type: "function_call_output", call_id: "a", output: "hello world" });
  item({ type: "message", role: "user", content: [{ text: "你好世界" }] });
  item({ type: "message", role: "assistant", content: [{ text: "current response" }] });
  r.receipt("second", 108, 150, 10, 107);
  assert.deepEqual(r.sizes(), { unknown: 101, assistant: 4, tool: 2, user: 1 });
  const tools = r.rows().find(row => row.key === "codex_tool").children;
  assert.deepEqual(Object.fromEntries(tools.map(x => [x.id, x.tokens])), { "tool.terminal": 1, "tool.patch": 1 });
  assert.deepEqual(r.rows().find(row => row.key === "codex_assistant").children.map(x => x.id), ["assistant.call"]);
});

test("legacy receipts gauge new mixed input once; compaction uses only retained visible history", () => {
  const r = rollout(countVisibleText);
  const observation = (input_tokens, total_tokens) => r.push("event_msg", { type: "token_count", info: {
    last_token_usage: { input_tokens, output_tokens: 2, reasoning_output_tokens: 0 }, total_token_usage: { total_tokens },
  } });
  r.push("response_item", { type: "message", role: "user", content: "hello world" });
  observation(100, 102);
  r.push("response_item", { type: "custom_tool_call_output", output: "hello world" });
  observation(100, 102);
  observation(110, 214);
  assert.deepEqual(r.sizes(), { unknown: 98, user: 2, assistant: 2, tool: 8 });
  r.push("compacted", { replacement_history: [
    { type: "message", role: "assistant", content: [{ text: "hello world" }] },
    { type: "compaction", encrypted_content: "x".repeat(10000) },
  ] });
  r.push("event_msg", { type: "token_count", info: { last_token_usage: { input_tokens: 0, output_tokens: 0 } } });
  assert.equal(r.rows(), undefined);
  observation(45, 261);
  assert.deepEqual(r.sizes(), { unknown: 43, assistant: 2 });
  assert.equal(r.rows()[0].children[0].id, "unknown.compaction");
});
