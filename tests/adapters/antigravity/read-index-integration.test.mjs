import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, open, rm, stat, utimes, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { antigravityAdapter } from "../../../gateway/adapters/antigravity/adapter.mjs";
import { createAntigravityPlatform } from "../../../gateway/adapters/antigravity/index.mjs";
import { antigravityReplyRepairs } from "../../../gateway/adapters/antigravity/reply-repairs.mjs";
import { antigravityTrajectorySource } from "../../../gateway/adapters/antigravity/trajectory-source.mjs";
import { openReadIndex } from "../../../gateway/storage/read-index/index.mjs";
import { createIoMeter } from "../../helpers/io-meter.mjs";

const id = "read-index-fixture";
const key = "antigravity:" + id;
const at = "2026-11-25T01:00:00.000Z";
const line = record => JSON.stringify(record) + "\n";
const lines = (...rows) => rows.map(line).join("");
const ids = result => result.matches.map(match => match.messageId);
const user = (step_index, content, source = "USER_EXPLICIT") =>
  ({ step_index, type: "USER_INPUT", source, status: "DONE", content, created_at: at });
const planner = (step_index, content, tool_calls) =>
  ({ step_index, type: "PLANNER_RESPONSE", source: "MODEL", status: "DONE", content, created_at: at, tool_calls });
const call = id => ({ id, name: "run_command", args: { CommandLine: "git status" } });

async function fixture(t, { live = false } = {}) {
  const dir = await mkdtemp(join(tmpdir(), "ag-read-index-"));
  const config = { stateDir: dir, antigravityBrain: join(dir, "brain"), antigravityUsageSnapshot: null,
    ...(live && { antigravityAgentApi: { sessions: new Set([id]) } }) };
  const source = antigravityTrajectorySource(config);
  const file = source.transcript(id);
  const path = join(dir, "read-index.sqlite");
  await mkdir(dirname(file), { recursive: true });
  const meter = createIoMeter();
  const measured = meter.wrapReader({ path: file, open: () => open(file, "r"), stat: options => stat(file, options) });
  const measuredSource = {
    ...source,
    async resolveTranscript(sessionId) {
      await source.resolveTranscript(sessionId);
      return measured;
    },
  };
  const ports = [];
  const stores = [];
  t.after(async () => {
    for (const port of ports) await port.close();
    for (const store of stores) await store.close();
    await rm(dir, { recursive: true, force: true });
  });
  return {
    config, file, path, meter,
    index(mode) {
      const store = openReadIndex({ path, mode });
      stores.push(store);
      return store;
    },
    adapter(readIndex, files) {
      const adapter = antigravityAdapter(config, files, undefined, undefined, measuredSource, readIndex);
      ports.push(adapter);
      return adapter;
    },
    platform(readIndex) {
      const platform = createAntigravityPlatform(config, { readIndex });
      ports.push(platform);
      return platform.session;
    },
  };
}

test("opening the latest tools never builds a cold transcript search index", async t => {
  const { adapter, index, file, meter } = await fixture(t);
  const store = index();
  const old = lines(user(1, "Old"), planner(2, "x".repeat(1024 * 1024)));
  await writeFile(file, old + lines(user(3, "Next"), planner(4, "", [call("tail")]), planner(5, "Done")));
  const reader = adapter(store);
  meter.reset();
  assert.deepEqual((await reader.tools(id, "ag-5")).tools.map(tool => tool.id), ["tail"]);
  assert.ok(meter.totalBytesRead < Buffer.byteLength(old));
  assert.ok(!store.getWatermark(key));
  await reader.searchMessages(id, "Done");
  await appendFile(file, lines(planner(6, "", [call("more")])));
  assert.deepEqual((await reader.tools(id, "ag-5")).tools.map(tool => tool.id), ["tail", "more"]);
});

test("Antigravity searches a warm 22 MiB transcript without reading it, then reads exactly the requested turn", async t => {
  const { adapter, index, file, meter } = await fixture(t);
  const filler = (step_index, label) => line({ ...planner(step_index, ""), type: "GENERIC", output: label + "x".repeat(256 * 1024) });
  const before = line(user(1, "Earlier turn")) + Array.from({ length: 44 }, (_, i) => filler(i + 2, "before")).join("");
  const selected = lines(user(46, "全量读 assembleRelease"), planner(47, "", [call("selected")]),
    planner(48, "Please 全量读 and assembleRelease"));
  const after = line(user(49, "Later turn")) + Array.from({ length: 44 }, (_, i) => filler(i + 50, "after")).join("") +
    lines(planner(94, "", [call("adjacent")]), planner(95, "Final reply"));
  await writeFile(file, before + selected + after);
  const size = (await stat(file)).size;
  assert.ok(size >= 20 * 1024 * 1024 && size <= 24 * 1024 * 1024);
  const store = index();
  const indexed = adapter(store);
  const legacy = adapter();
  const expected = new Map();
  for (const query of ["assembleRelease", "全量读", "量读", "absent", "Please 全量读"]) {
    expected.set(query, await legacy.searchMessages(id, query));
  }
  assert.deepEqual(ids(expected.get("量读")), ["ag-48", "ag-46"]);
  assert.deepEqual(await indexed.searchMessages(id, "全量读"), expected.get("全量读"));
  assert.ok(meter.maxSingleReadBytes <= 256 * 1024);
  const restarted = adapter(index());
  for (const [query, result] of expected) {
    meter.reset();
    const start = performance.now();
    assert.deepEqual(await restarted.searchMessages(id, query), result);
    const elapsed = performance.now() - start;
    assert.equal(meter.totalBytesRead, 0, query);
    assert.ok(elapsed < 50, `${query} took ${elapsed.toFixed(1)} ms`);
  }
  assert.deepEqual(await indexed.searchMessages(id, "全量读", { limit: 1 }), {
    matches: expected.get("全量读").matches.slice(0, 1), totalMatched: 2, truncated: true,
  });
  assert.deepEqual(await indexed.searchMessages(id, "全量读", { limit: 1, stopAtFirstMatch: true }), {
    matches: expected.get("全量读").matches.slice(0, 1), totalMatched: 1, truncated: false,
  });

  const expectedTools = await legacy.tools(id, "ag-48");
  assert.deepEqual(expectedTools.tools.map(tool => tool.id), ["selected"]);
  meter.reset();
  assert.deepEqual(await indexed.tools(id, "ag-48"), expectedTools);
  assert.equal(meter.totalBytesRead, Buffer.byteLength(selected));

  const continuation = line(planner(96, "Tail extension"));
  const newTurn = lines(user(97, "Incremental only"), planner(98, "", [call("new-tool")]), planner(99, "New reply"));
  const padding = 4096 - Buffer.byteLength(continuation + newTurn) - Buffer.byteLength(line({ output: "" }));
  await appendFile(file, continuation + newTurn + line({ output: " ".repeat(padding) }));
  meter.reset();
  assert.deepEqual(ids(await indexed.searchMessages(id, "Incremental")), ["ag-97"]);
  assert.ok(meter.totalBytesRead >= 4096 && meter.totalBytesRead <= 16 * 1024);
  assert.ok(meter.maxSingleReadBytes <= 256 * 1024);
  const newStart = size + Buffer.byteLength(continuation);
  assert.deepEqual(store.locateTurnRange(key, "ag-95"), {
    start: Buffer.byteLength(before + selected), end: newStart, partial: false,
  });
  assert.deepEqual(store.locateTurnRange(key, "ag-99"), { start: newStart, end: size + 4096, partial: false });
  meter.reset();
  assert.deepEqual((await indexed.tools(id, "ag-99")).tools.map(tool => tool.id), ["new-tool"]);
  assert.equal(meter.totalBytesRead, size + 4096 - newStart);
});

test("rewrites and physical truncations replace indexed search text and turn coordinates", async t => {
  const { file, index, adapter, meter } = await fixture(t);
  const store = index();
  const indexed = adapter(store);
  const selected = lines(user(1, "old phrase"), planner(2, "", [call("old")]), planner(3, "old reply"));
  await writeFile(file, selected + line(user(4, "discarded tail")));
  assert.deepEqual(ids(await indexed.searchMessages(id, "old phrase")), ["ag-1"]);
  const original = await stat(file);
  const handle = await open(file, "r+");
  try {
    const rewrite = Buffer.from(selected.replaceAll("old", "new"));
    assert.equal(rewrite.length, Buffer.byteLength(selected));
    await handle.write(rewrite, 0, rewrite.length, 0);
  } finally { await handle.close(); }
  await utimes(file, original.atime, new Date(original.mtimeMs + 1000));
  assert.deepEqual(ids(await indexed.searchMessages(id, "new phrase")), ["ag-1"]);
  assert.deepEqual(ids(await indexed.searchMessages(id, "old phrase")), []);
  assert.deepEqual((await indexed.tools(id, "ag-3")).tools.map(tool => tool.id), ["new"]);

  const shortened = lines(user(20, "replacement"), planner(21, "", [call("after-rewind")]));
  await writeFile(file, shortened);
  assert.deepEqual(ids(await indexed.searchMessages(id, "discarded")), []);
  assert.equal(store.locateMessage(key, "ag-3"), undefined);
  meter.reset();
  assert.deepEqual((await indexed.tools(id, "ag-21")).tools.map(tool => tool.id), ["after-rewind"]);
  assert.equal(meter.totalBytesRead, Buffer.byteLength(shortened));
});

test("an indexed locator pointing at a different step falls back and the next request rebuilds", async t => {
  const { file, index, adapter, meter } = await fixture(t);
  await writeFile(file, lines(user(1, "first"), planner(2, "", [call("wanted")]), planner(3, "answer"),
    user(4, "second"), planner(5, "", [call("wrong")])));
  const store = index();
  const indexed = adapter(store);
  await indexed.searchMessages(id, "answer");
  const suspect = adapter({
    ...store,
    locateMessage(sessionKey, anchor) {
      const actual = store.locateMessage(sessionKey, anchor);
      return anchor === "ag-3" ? { ...actual, byte_offset: store.locateMessage(sessionKey, "ag-2").byte_offset } : actual;
    },
  });
  assert.deepEqual((await suspect.tools(id, "ag-3")).tools.map(tool => tool.id), ["wanted"]);
  assert.equal(store.getWatermark(key).state, "stale");
  meter.reset();
  assert.deepEqual(ids(await indexed.searchMessages(id, "answer")), ["ag-3"]);
  assert.equal(meter.totalBytesRead, (await stat(file)).size);
  assert.equal(store.getWatermark(key).state, "ready");
});

test("indexed search restores companion content and merges live replies in legacy order", async t => {
  const { config, file, index, adapter, meter } = await fixture(t, { live: true });
  const store = index();
  const indexed = adapter(store);
  const legacy = adapter();
  const compact = { ...planner(2, "compact <truncated 500 bytes>"), truncated_fields: ["content"] };
  await writeFile(file, lines(user(1, "Exported token"), compact));
  const companion = join(dirname(file), "transcript_full.jsonl");
  await writeFile(companion, line(planner(2, "Companion token")));
  const repairs = antigravityReplyRepairs(config.stateDir);
  repairs.remember(id, [{ id: "ag-3", text: "Live token", createdAt: at }]);
  repairs.close();
  const expected = await legacy.searchMessages(id, "token");
  assert.deepEqual(ids(expected), ["ag-3", "ag-2", "ag-1"]);
  assert.deepEqual(await indexed.searchMessages(id, "token"), expected);
  await writeFile(companion, line(planner(2, "Updated companion token")));
  meter.reset();
  assert.deepEqual(ids(await indexed.searchMessages(id, "Updated companion")), ["ag-2"]);
  assert.ok(meter.totalBytesRead <= Buffer.byteLength(line(compact)) + 2);
});

test("child dispatch uses the visible parent prompt and the legacy search ID", async t => {
  const { config, file, index, adapter } = await fixture(t);
  const parent = "parent-agent";
  const db = new DatabaseSync(join(dirname(config.antigravityBrain), "conversation_summaries.db"));
  try {
    db.exec("CREATE TABLE conversation_summaries(conversation_id,title,parent_conversation_id,agent_name,nesting_depth)");
    db.prepare("INSERT INTO conversation_summaries VALUES (?, ?, ?, ?, 1)").run(id, "child", parent, "child");
  } finally { db.close(); }
  const mail = join(dirname(dirname(file)), "messages");
  await mkdir(mail);
  const receipt = { id: "dispatch", recipient: id, sender: parent, sourceMetadata: { tool: {
    conversationId: parent, toolCall: { name: "invoke_subagent", argumentsJson: JSON.stringify({ Prompt: "Review this dispatch token." }) },
  } } };
  await writeFile(join(mail, "dispatch.json"), JSON.stringify(receipt));
  await writeFile(file, lines({
    step_index: 0, source: "SYSTEM", type: "SYSTEM_MESSAGE", status: "DONE", created_at: at,
    content: "Private wrapper for dispatch token",
  }, planner(1, "Reply")));
  const store = index();
  const indexed = adapter(store);
  const legacy = adapter();
  const expected = await legacy.searchMessages(id, "dispatch token");
  assert.deepEqual(ids(expected), ["ag-0"]);
  assert.equal(expected.matches[0].snippet, "Review this dispatch token.");
  assert.deepEqual(await indexed.searchMessages(id, "dispatch token"), expected);
  const [projected] = store.searchSession(key, "dispatch token");
  assert.equal(projected.role, "user");
  assert.equal(projected.step_index, 0);
  assert.equal(projected.created_at_ms, Date.parse(at));
  assert.deepEqual(ids(await indexed.searchMessages(id, "Private wrapper")), []);
});

test("tool ranges honor implicit native users, phone turns and offset-based anchors", async t => {
  const { file, index, adapter, meter } = await fixture(t);
  const prefix = lines(planner(1, "", [call("orphan")]), planner(2, "An orphan reply"));
  const implicit = lines(user(3, "Implicit boundary", "USER"), planner(4, "", [call("implicit")]));
  const phone = line({
    step_index: 5, source: "SYSTEM", type: "SYSTEM_MESSAGE", status: "DONE", created_at: at,
    content: "The following is a <SYSTEM_MESSAGE> not actually sent by the user.\n\n<SYSTEM_MESSAGE>\n" +
      "[Message] sender=fixture content=[来自手机 AgentPocket · P-ABC]\nPhone turn\n</SYSTEM_MESSAGE>",
  });
  const anonymousCall = line(planner(undefined, "", [call("phone")]));
  const phoneRange = phone + anonymousCall + line(planner(undefined, "Offset-based reply"));
  const anchor = "ag-" + Buffer.byteLength(prefix + implicit + phone + anonymousCall);
  await writeFile(file, prefix + implicit + phoneRange + line(user(6, "Next turn")));
  const indexed = adapter(index());
  const legacy = adapter();
  assert.deepEqual(ids(await indexed.searchMessages(id, "Offset-based")), [anchor]);
  for (const [message, bytes, tool] of [["ag-2", prefix, "orphan"], ["ag-3", implicit, "implicit"], [anchor, phoneRange, "phone"]]) {
    const expected = await legacy.tools(id, message);
    assert.deepEqual(expected.tools.map(item => item.id), [tool]);
    meter.reset();
    assert.deepEqual(await indexed.tools(id, message), expected);
    assert.equal(meter.totalBytesRead, Buffer.byteLength(bytes));
  }
});

test("logical rewinds preserve the legacy reverse search cutoff", async t => {
  const { file, index, adapter } = await fixture(t);
  const indexed = adapter(index());
  const legacy = adapter();
  await writeFile(file, lines(user(1, "surviving token"), planner(2, "earlier"), user(3, "discarded token"),
    planner(4, "prior branch token")));
  await indexed.searchMessages(id, "token");
  await appendFile(file, lines(user(2, "replacement token"), planner(3, "current branch token")));
  const expected = await legacy.searchMessages(id, "token");
  assert.deepEqual(ids(expected), ["ag-3", "ag-2", "ag-1"]);
  assert.deepEqual(await indexed.searchMessages(id, "token"), expected);
});

test("shadow populates the index and serves legacy results while legacy never touches the read-index store", async t => {
  const { file, path, index, adapter, platform, meter } = await fixture(t);
  await writeFile(file, lines(user(1, "Mode check"), planner(2, "", [call("mode-tool")])));
  const legacy = adapter(new Proxy({ mode: "legacy" }, { get(target, property) {
    assert.equal(property, "mode");
    return target.mode;
  } }));
  const expected = await legacy.searchMessages(id, "Mode check");
  const tools = await legacy.tools(id, "ag-2");
  assert.deepEqual(ids(expected), ["ag-1"]);
  assert.deepEqual(tools.tools.map(tool => tool.id), ["mode-tool"]);
  assert.ok(meter.totalBytesRead > 0);
  assert.equal(openReadIndex({ path, mode: "legacy" }), undefined);
  await assert.rejects(stat(path), { code: "ENOENT" });

  const shadowStore = index("shadow");
  const shadow = adapter(shadowStore);
  assert.deepEqual(await shadow.searchMessages(id, "Mode check"), expected);
  assert.deepEqual(shadowStore.searchSession(key, "Mode check").map(row => row.msg_id), ["ag-1"]);
  meter.reset();
  assert.deepEqual(await shadow.searchMessages(id, "Mode check"), expected);
  assert.ok(meter.totalBytesRead > 0);
  meter.reset();
  assert.deepEqual(await shadow.tools(id, "ag-2"), tools);
  assert.ok(meter.totalBytesRead > (await stat(file)).size);

  const unavailable = adapter({ ...shadowStore, mode: "index", getWatermark() { throw new Error("test index unavailable"); } });
  assert.deepEqual(await unavailable.searchMessages(id, "Mode check"), expected);
  assert.deepEqual(await unavailable.tools(id, "ag-2"), tools);
  const platformStore = index();
  platformStore.markStale(key);
  assert.deepEqual(await platform(platformStore).searchMessages(id, "Mode check"), expected);
  assert.equal(platformStore.getWatermark(key).state, "ready");
});
