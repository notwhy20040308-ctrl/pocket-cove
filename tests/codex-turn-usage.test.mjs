import { tmpdir } from "node:os";
import { strict as assert } from "node:assert";
import { once } from "node:events";
import { appendFile, mkdir, mkdtemp, rename, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";

const key = "iss257-fixture-app-key";
const at = n => new Date(Date.UTC(2026, 11, 1, 0, 0, n)).toISOString();
const record = (type, payload, n) => JSON.stringify({ type, payload, timestamp: at(n) }) + "\n";
const event = (type, turn_id, n, extra) => record("event_msg", { type, turn_id, ...extra }, n);
const start = (id, n) => event("task_started", id, n);
const end = (id, n) => event("task_complete", id, n);
const item = (payload, n) => record("response_item", payload, n);
const user = (id, text, n, media = []) => item({ type: "message", role: "user", id,
  content: [{ type: "input_text", text }, ...media] }, n);
const final = (id, text, n) => item({ type: "message", role: "assistant", phase: "final_answer",
  id, content: [{ type: "output_text", text }] }, n);
const usage = (output_tokens, input_tokens = 100) => ({ output_tokens, input_tokens,
  cached_input_tokens: 80, reasoning_output_tokens: 2, total_tokens: input_tokens + output_tokens });
const receipt = (response_id, turn_id, detail, n, thread_id) =>
  record("token_usage_record", { response_id, turn_id, thread_id, usage: detail }, n);
const observation = (detail, total_tokens, n) => event("token_count", undefined, n, {
  info: { last_token_usage: detail, total_token_usage: { total_tokens } },
});
const compacted = (id, n) => record("compacted", { compaction_response_id: id, summary_tokens: 18,
  replacement_history: [{ type: "message", role: "user", content: [{ type: "input_text", text: "inherited secret" }] }] }, n);
const meta = (id, n = 0) => record("session_meta", { id, timestamp: at(n) }, n);

async function fixture(t) {
  const base = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-evidence"));
  await mkdir(base, { recursive: true });
  const root = await mkdtemp(join(base, "iss257-rounds-"));
  const home = join(root, "codex"), sessions = join(home, "sessions"), stateDir = join(root, "runtime");
  await mkdir(sessions, { recursive: true });
  await mkdir(stateDir);
  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY, rollout_path TEXT, archived INTEGER, updated_at INTEGER, agent_nickname TEXT, title TEXT, preview TEXT);"
    + "CREATE TABLE thread_spawn_edges(parent_thread_id TEXT,child_thread_id TEXT)");
  const insert = db.prepare("INSERT INTO threads(id,rollout_path,archived,updated_at,agent_nickname) VALUES(?,?,0,?,?)");
  const paths = {};
  for (const [id, label] of [["p", ""], ["a", "安"], ["b", "北"], ["other", "隔离"]]) {
    paths[id] = join(sessions, id + ".jsonl");
    insert.run(id, paths[id], Date.parse(at(id === "other" ? 35 : 30)) / 1000, label);
    await writeFile(paths[id], meta(id));
  }
  db.exec("INSERT INTO thread_spawn_edges VALUES('p','b'),('p','a')");
  t.after(() => db.close());
  const config = { stateDir, codexHome: home, appKey: key, antigravityBrain: join(root, "brain") };
  let gateway, baseURL;
  async function open() {
    gateway = await createGateway(config);
    gateway.server.listen(0, "127.0.0.1");
    await once(gateway.server, "listening");
    baseURL = "http://127.0.0.1:" + gateway.server.address().port;
  }
  async function close() { await gateway?.close(); gateway = undefined; }
  t.after(close);
  async function get(query, { id = "p", auth = key, etag, alias, edge } = {}) {
    const sid = "codex%3A" + id;
    const path = alias ? "/api/timeline?view=session-telemetry&sessionId=" + sid + "&"
      : "/api/agents/sessions/" + sid + "/telemetry?";
    const headers = { "X-Pocket-App-Key": auth, ...(etag ? { "if-none-match": etag } : {}),
      ...(edge ? { "x-pocket-edge": "fixture" } : {}) };
    const response = await fetch(baseURL + path + query, { headers });
    return { status: response.status, etag: response.headers.get("etag"),
      data: response.status === 304 ? null : await response.json() };
  }
  async function ready(query = "include=rounds", options) {
    let result;
    for (let i = 0; i < 50; i++) {
      result = await get(query, options);
      if (result.data?.roundsPage?.status === "ready") return result;
      await delay(100);
    }
    assert.fail("Codex rounds did not publish: " + JSON.stringify(result?.data?.roundsPage ?? result?.data?.error));
  }
  return { db, paths, stateDir, open, close, get, ready };
}

test("Codex round telemetry keeps original actor and sequence through mirrors, retries, forks, compaction and rollback", async t => {
  const f = await fixture(t);
  const output1 = usage(31), output2 = usage(45, 130), output3 = usage(52, 150);
  await appendFile(f.paths.p, [
    start("one", 1),
    user("u1", "第一轮 D:\\Private\\sample.txt", 2,
      [{ type: "input_image", image_url: "data:image/png;base64," + "a".repeat(180000) }]),
    event("item_completed", "one", 3, { item: { type: "UserMessage", id: "mirror-u1",
      content: [{ type: "text", text: "第一轮 D:\\Private\\sample.txt" }] } }),
    final("f1", "中文👩‍💻e\u0301", 4),
    event("item_completed", "one", 4, { item: { type: "AgentMessage", id: "f1", phase: "final_answer",
      content: "中文👩‍💻e\u0301" }, content_token_count: 7 }),
    receipt("r1", "one", output1, 5, "p"),
    observation(output1, output1.total_tokens, 6),
    end("one", 7),
    start("two", 8), user("u2", "第二轮", 9),
    item({ type: "function_call_output", id: "tool", output: "tool-body-do-not-send" }, 10),
    item({ type: "agent_message", id: "report", content: [{ type: "input_text", text: "subagent-report-do-not-send" }] }, 11),
    receipt("r2", "two", output2, 12, "p"),
    observation(output2, output1.total_tokens + output2.total_tokens, 13),
    compacted("compact-two", 14), compacted("compact-two", 15),
    receipt("r2", "two", output2, 16, "p"),
    final("f2", "结束", 17),
    receipt("r3", "two", output3, 18, "p"),
    end("two", 19),
    start("three", 20), user("u3", "中断", 21),
    event("turn_aborted", "three", 22),
  ].join(""));
  await appendFile(f.paths.a, [
    meta("p"), start("inherited", 1), user("parent-user", "inherited secret", 2),
    receipt("parent-receipt", "inherited", usage(99), 3, "p"), end("inherited", 4), compacted("parent-compact", 5),
    event("thread_settings_applied", undefined, 6, { thread_id: "a" }),
    start("child", 7), user("child-user", "代理输入", 8), receipt("child-receipt", "child", usage(20), 9, "a"), end("child", 10),
  ].join(""));
  await f.open();

  assert.equal((await f.get("include=rounds", { auth: "invalid" })).status, 401);
  assert.equal((await f.get("include=rounds", { id: "missing" })).status, 404);
  assert.equal((await f.get("include=rounds&agentScope=other")).status, 404);
  assert.equal((await f.get("")).data.roundsPage, undefined);
  const first = await f.ready("include=rounds&limit=2");
  const { roundsPage: head } = first.data;
  assert.deepEqual(head.items.map(row => [row.turnId, row.ordinal, row.continuation, row.status]),
    [["three", 2, false, "interrupted"], ["two", 1, true, "completed"]]);
  assert.equal(head.items[1].metrics.outputTokens.value, 52);
  assert.deepEqual(head.epochs, [{ epochId: "compact:compact-two", startedAt: at(14), inheritedTokens: 18 }]);
  assert.equal((await f.get("include=rounds&limit=2", { alias: true, etag: first.etag })).status, 304);
  const more = "include=rounds&limit=2&beforeRound=" + encodeURIComponent(head.next);
  const tail = (await f.get(more)).data.roundsPage;
  assert.deepEqual(tail.items.map(row => [row.turnId, row.ordinal, row.continuation, row.status]),
    [["two", 2, false, "continued"], ["one", 1, false, "completed"]]);
  assert.equal(tail.items[0].metrics.outputTokens.value, 45);
  assert.ok(tail.items[0].metrics.toolTokens.value > 0);
  assert.ok(tail.items[0].metrics.agentReportTokens.value > 0);
  assert.deepEqual(tail.items[1].metrics.finalChars, { value: 4, basis: "measured" });
  assert.deepEqual(tail.items[1].metrics.processTokens, { value: 24, basis: "measured" });
  assert.equal(tail.items[1].metrics.userTokens.basis, "partial");
  assert.doesNotMatch(JSON.stringify(tail), /sample\.txt|tool-body|subagent-report|inherited secret|base64/);

  const agents = (await f.get("include=roundAgents&limit=2", { edge: true })).data.roundAgentsPage;
  assert.deepEqual(agents.items.map(row => row.agentId), ["main", "a"]);
  const nextAgent = encodeURIComponent(agents.next);
  assert.deepEqual((await f.get("include=roundAgents&beforeAgent=" + nextAgent)).data.roundAgentsPage.items.map(row => row.agentId), ["b"]);
  assert.equal((await f.get("include=roundAgents&beforeAgent=" + encodeURIComponent(head.next))).data.error, "INVALID_CURSOR");
  const child = (await f.ready("include=rounds&agentScope=a")).data.roundsPage;
  assert.deepEqual(child.items.map(row => [row.turnId, row.ordinal, row.metrics.outputTokens.value]), [["child", 1, 20]]);
  assert.equal((await f.get(more + "&agentScope=a")).data.error, "INVALID_CURSOR");

  await appendFile(f.paths.p, event("thread_rolled_back", undefined, 23, { num_turns: 1 }));
  const oldDuringBuild = await f.get("include=rounds");
  assert.ok(["building", "ready"].includes(oldDuringBuild.data.roundsPage.status));
  assert.deepEqual((await f.ready()).data.roundsPage.items.map(row => row.turnId), ["two", "two", "one"]);
  assert.equal((await f.get(more)).data.error, "INVALID_CURSOR");
  f.db.exec("DELETE FROM thread_spawn_edges WHERE child_thread_id='a'");
  assert.equal((await f.get("include=rounds&agentScope=a")).status, 404);
  assert.equal((await f.get("include=roundAgents&beforeAgent=" + nextAgent)).data.error, "INVALID_CURSOR");
});

test("Codex publishes a new parser snapshot atomically and invalidates the prior source on replacement", async t => {
  const f = await fixture(t);
  await appendFile(f.paths.p, start("p1", 1) + user("u1", "retained", 2) + end("p1", 3));
  await f.open();
  const first = (await f.ready()).data.roundsPage;
  assert.equal(first.items[0].turnId, "p1");
  await f.close();
  const cache = new DatabaseSync(join(f.stateDir, "codex-turn-usage.sqlite"));
  cache.exec("UPDATE rounds_source SET checkpoint=json_set(checkpoint,'$.version',0),"
    + " published=json_set(published,'$.version',0,'$.revision','old-index') WHERE session_id='p'");
  cache.close();
  await f.open();
  const during = (await f.get("include=rounds")).data.roundsPage;
  assert.equal(during.status, "building");
  assert.equal(during.revision, "old-index");
  assert.deepEqual(during.items, first.items);
  const after = (await f.ready()).data.roundsPage;
  assert.deepEqual(after.items, first.items);
  assert.notEqual(after.revision, during.revision);

  const moved = f.paths.p + ".next";
  await writeFile(moved, meta("p") + start("replacement", 3) + end("replacement", 4));
  await rename(moved, f.paths.p);
  const replacing = (await f.get("include=rounds")).data.roundsPage;
  assert.ok(replacing.items.every(row => row.turnId === "replacement"));
  assert.deepEqual((await f.ready()).data.roundsPage.items.map(row => row.turnId), ["replacement"]);
});

test("Codex preserves known measured output around an unsplittable cross-compaction receipt", async t => {
  const f = await fixture(t);
  await appendFile(f.paths.p, [
    start("cross", 1), user("cross-user", "跨段", 2),
    receipt("before", "cross", usage(16), 3),
    item({ type: "reasoning", id: "first-half" }, 4),
    compacted("split", 5),
    receipt("cross-receipt", "cross", usage(55), 6),
    final("later-final", "尾声", 7),
    receipt("after", "cross", usage(19), 8), end("cross", 9),
  ].join(""));
  await f.open();
  const page = (await f.ready()).data.roundsPage;
  assert.deepEqual(page.items.map(row => [row.turnId, row.status, row.metrics.outputTokens]),
    [["cross", "completed", { value: 19, basis: "partial" }], ["cross", "continued", { value: 16, basis: "partial" }]]);
});
