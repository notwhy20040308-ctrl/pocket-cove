import assert from "node:assert/strict";
import { appendFile, mkdir, unlink, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { agId, at, fixture, jsonl, path, subscribe } from "./fixture.mjs";

const route = "antigravity:" + agId;
const streamPath = path(route, "stream");
const input = "USER_INPUT", planner = "PLANNER_RESPONSE", generic = "GENERIC";
const type = { [input]: 14, [planner]: 15, [generic]: 132, SYSTEM_MESSAGE: 101, ERROR_MESSAGE: 17 };
const execution = "native-execution-primary", otherExecution = "native-execution-secondary";
const call = { id: "tool-34", name: "read_file", args: { path: "fixture.txt" } };
const row = (step_index, type, content, extra = {}) => ({
  step_index, type, content, status: "DONE", created_at: at(step_index ?? 0).replace(".000Z", "Z"),
  source: type === input ? "USER_EXPLICIT" : type === "SYSTEM_MESSAGE" ? "SYSTEM" : "MODEL",
  ...extra,
});

function uint(value) {
  const octets = [];
  for (; value > 127; value = Math.floor(value / 128)) octets.push((value % 128) | 128);
  return Buffer.from([...octets, value]);
}

function field(tag, value) {
  if (typeof value === "number") return Buffer.concat([uint(tag * 8), uint(value)]);
  const bytes = Buffer.from(value);
  return Buffer.concat([uint(tag * 8 + 2), uint(bytes.length), bytes]);
}

async function nativeSource(t, f, owner = agId) {
  const dir = join(f.root, "conversations");
  await mkdir(dir);
  const db = new DatabaseSync(join(dir, agId + ".db"));
  t.after(() => db.close());
  db.exec("PRAGMA busy_timeout = 5000;");
  db.exec(`CREATE TABLE trajectory_meta(cascade_id); CREATE TABLE steps(
    idx INTEGER PRIMARY KEY,step_type INTEGER,status INTEGER,metadata BLOB,step_payload BLOB)`);
  db.prepare("INSERT INTO trajectory_meta VALUES (?)").run(owner);
  const insert = db.prepare("INSERT OR REPLACE INTO steps VALUES (?,?,?,?,?)");
  return (record, exec = execution, { status = 3, origin } = {}) => {
    const time = field(1, Buffer.concat([field(1, Date.parse(record.created_at) / 1000), field(2, 250000000)]));
    const metadata = Buffer.concat([time, ...(exec ? [field(12, exec)] : []), ...(origin ? [field(20, field(4, origin))] : [])]);
    const content = record.type === input ? field(19, field(2, record.content))
      : record.type === planner ? field(20, Buffer.concat([field(8, record.content), ...(record.tool_calls ?? [])
        .map(tool => field(7, Buffer.concat([field(1, tool.id ?? ""), field(2, tool.name), field(3, JSON.stringify(tool.args))])))]))
        : record.type === generic && record.tool_call_id ? field(5, field(4, field(1, record.tool_call_id))) : Buffer.alloc(0);
    insert.run(record.step_index, type[record.type], status, metadata, content);
  };
}

async function page(f, { limit = 20, before } = {}) {
  const params = new URLSearchParams({ limit });
  if (before) params.set("before", before);
  const response = await f.fetcher(path(route) + "?" + params);
  assert.equal(response.status, 200);
  return response.json();
}

const identity = item => [item.id, item.turnId ?? null];

test("Antigravity HTTP history pages and SSE message, tool and repair frames share the native input step", { timeout: 10000 }, async t => {
  const f = await fixture(t);
  const put = await nativeSource(t, f);
  const prompt = row(30, input, "synthetic prompt");
  const earlier = row(31, planner, "first reply");
  [prompt, earlier].forEach(item => put(item));
  await writeFile(f.agLog, jsonl([prompt, earlier]));
  const initial = await page(f, { limit: 1 });
  assert.deepEqual(initial.messages.map(identity), [["ag-31", "ag-30"]]);
  assert.deepEqual((await page(f, { limit: 1, before: initial.nextBefore })).messages.map(identity), [["ag-30", "ag-30"]]);

  const stream = await subscribe(f.fetcher, streamPath, initial.latestEventId);
  t.after(stream.close);
  const commentary = row(32, planner, "using a tool", { tool_calls: [{ ...call, id: "tool-33" }] });
  const result = row(33, generic, "synthetic output", { tool_call_id: "tool-33" });
  const finished = row(34, planner, "complete reply after tool");
  const compact = { ...finished, content: "complete reply <truncated 15 bytes>", truncated_fields: ["content"] };
  [commentary, result, finished].forEach(item => put(item));
  await appendFile(f.agLog, jsonl([commentary, result, compact]));

  const scheduled = await stream.next("activity");
  assert.deepEqual(scheduled.data.items.map(item => [item.id, item.state, item.turnId]), [["tool-33", "scheduled", "ag-30"]]);
  assert.deepEqual(identity((await stream.next("message")).data), ["ag-32", "ag-30"]);
  const returned = await stream.next("activity");
  assert.deepEqual(returned.data.items.map(item => [item.id, item.state, item.turnId]), [["tool-33", "returned", "ag-30"]]);
  const partial = await stream.next("message");
  assert.deepEqual(identity(partial.data), ["ag-34", "ag-30"]);
  assert.match(partial.id, /~/);
  stream.close();

  const full = join(f.agLog, "..", "transcript_full.jsonl");
  await writeFile(full, jsonl([finished]));
  const resumed = await subscribe(f.fetcher, streamPath, partial.id);
  t.after(resumed.close);
  const repaired = (await resumed.next("message")).data;
  assert.deepEqual(identity(repaired), ["ag-34", "ag-30"]);
  assert.equal(repaired.text, finished.content);
  assert.deepEqual((await page(f, { limit: 1 })).messages.map(identity), [["ag-34", "ag-30"]]);
  resumed.close();

  const prior = row(35, planner, "older complete reply");
  const latest = row(36, planner, "latest reply");
  [prior, latest].forEach(item => put(item));
  await appendFile(f.agLog, jsonl([{ ...prior, content: "older complete <truncated 5 bytes>" }, latest]));
  const lastPage = await page(f, { limit: 1 });
  const earlierPage = await page(f, { limit: 1, before: lastPage.nextBefore });
  assert.deepEqual(earlierPage.messages.map(identity), [["ag-35", "ag-30"]]);
  const correctionStream = await subscribe(f.fetcher,
    streamPath + "?repairFrom=" + encodeURIComponent(earlierPage.latestEventId), lastPage.latestEventId);
  t.after(correctionStream.close);
  await appendFile(full, jsonl([prior]));
  const correction = (await correctionStream.next("messageCorrection")).data;
  assert.deepEqual(identity(correction), ["ag-35", "ag-30"]);
  assert.equal(correction.text, prior.content);

  const toolOnly = row(37, planner, "", { tool_calls: [{ name: call.name, args: call.args }] });
  put(toolOnly);
  await appendFile(f.agLog, jsonl([{ ...toolOnly, tool_calls: [{ name: call.name, args: { path: JSON.stringify(call.args.path) } }] }]));
  assert.deepEqual((await correctionStream.next("activity")).data.items.map(item => [item.state, item.turnId]), [["scheduled", "ag-30"]]);
});

test("Antigravity omits unproved turns across system, error, interrupt, owner and rollback boundaries", { timeout: 10000 }, async t => {
  const f = await fixture(t);
  const put = await nativeSource(t, f);
  const prompt = row(10, input, "prior input");
  const dead = row(11, planner, "discarded branch");
  const replacement = row(11, planner, "replacement with same step, status and export second");
  const system = row(12, "SYSTEM_MESSAGE", "native system instruction");
  const systemReply = row(13, planner, "system-generated");
  const newExecution = row(14, planner, "another execution");
  const next = row(15, input, "next input");
  const interrupted = row(16, planner, "interrupted", { status: "CANCELED" });
  const afterInterrupt = row(17, planner, "after cancellation");
  const newest = row(18, input, "third input");
  const wrongId = row(19, planner, "wrong raw execution", { executionId: otherExecution });
  const wrongOrigin = row(20, planner, "wrong native owner");
  const wrongScope = row(21, planner, "wrong export owner", { cascadeId: "other-session" });
  const failure = row(22, "ERROR_MESSAGE", "execution failed");
  const afterFailure = row(23, planner, "after error");
  const noStep = row(undefined, planner, "byte offset is not a native step", { created_at: at(24) });
  const noExecution = row(25, planner, "native execution missing");
  const badAnchor = row(26, input, "foreign native input");
  const afterBadAnchor = row(27, planner, "reply after foreign anchor");
  [prompt, replacement, system, systemReply, next, afterInterrupt, newest, wrongId, wrongScope, failure, afterFailure, afterBadAnchor]
    .forEach(item => put(item));
  put(newExecution, otherExecution);
  put(interrupted, execution, { status: 6 });
  put(wrongOrigin, execution, { origin: "other-session" });
  put(noExecution, null);
  put(badAnchor, execution, { origin: "other-session" });
  await writeFile(f.agLog, jsonl([prompt]));
  const initial = await page(f);
  const stream = await subscribe(f.fetcher, streamPath, initial.latestEventId);
  t.after(stream.close);
  await appendFile(f.agLog, jsonl([dead]));
  assert.deepEqual(identity((await stream.next("message")).data), ["ag-11", null]);

  await appendFile(f.agLog, jsonl([replacement, system, systemReply, newExecution, next, interrupted, afterInterrupt,
    newest, wrongId, wrongOrigin, wrongScope, failure, afterFailure, noExecution, badAnchor, afterBadAnchor, noStep]));
  const actual = (await page(f, { limit: 50 })).messages;
  const actualByText = new Map(actual.map(item => [item.text, item.turnId ?? null]));
  assert.equal(actualByText.has(dead.content), false);
  assert.equal(actualByText.get(replacement.content), "ag-10");
  for (const item of [systemReply, newExecution, afterInterrupt, wrongId, wrongOrigin, wrongScope, afterFailure,
    noExecution, badAnchor, afterBadAnchor, noStep]) assert.equal(actualByText.get(item.content), null, item.content);
});

test("SQLite-only HTTP pagination and SSE use the same index without accepting a foreign trajectory", { timeout: 10000 }, async t => {
  const f = await fixture(t);
  const put = await nativeSource(t, f);
  const prompt = row(40, input, "native prompt");
  const reply = row(41, planner, "native reply");
  put(prompt);
  await unlink(f.agLog);
  const initial = await page(f, { limit: 1 });
  assert.deepEqual(initial.messages.map(identity), [["ag-40", "ag-40"]]);
  const sse = await subscribe(f.fetcher, streamPath, initial.latestEventId);
  t.after(sse.close);
  put(reply);
  assert.deepEqual(identity((await sse.next("message")).data), ["ag-41", "ag-40"]);
  assert.deepEqual((await page(f, { limit: 1 })).messages.map(identity), [["ag-41", "ag-40"]]);

  const foreign = await fixture(t);
  const putForeign = await nativeSource(t, foreign, "wrong-trajectory");
  putForeign(prompt);
  putForeign(reply);
  await writeFile(foreign.agLog, jsonl([prompt, reply]));
  assert.deepEqual((await page(foreign)).messages.map(identity), [["ag-40", null], ["ag-41", null]]);
});

test("Transcript-only mode validates explicit execution across pages, ordinary tools and SSE boundaries", { timeout: 10000 }, async t => {
  const f = await fixture(t);
  const first = row(40, input, "user without a native database or execution");
  const unproved = row(41, planner, "response without execution");
  const prompt = row(42, input, "user with a native execution", { execution_id: execution });
  const reply = row(43, planner, "reply with explicit execution", { metadata: { executionId: execution } });
  await writeFile(f.agLog, jsonl([first, unproved, prompt, reply]));
  const initial = await page(f, { limit: 1 });
  assert.deepEqual(initial.messages.map(identity), [["ag-43", "ag-42"]]);
  assert.deepEqual((await page(f, { limit: 3, before: initial.nextBefore })).messages.map(identity),
    [["ag-40", "ag-40"], ["ag-41", null], ["ag-42", "ag-42"]]);

  const sse = await subscribe(f.fetcher, streamPath, initial.latestEventId);
  t.after(sse.close);
  const tool = { ...call, id: "ordinary-call", name: "run_command", args: { command: "synthetic" } };
  const commentary = row(44, planner, "starting a command", { executionId: execution, tool_calls: [tool] });
  const result = row(45, "RUN_COMMAND", "synthetic result", { executionId: execution, tool_call_id: tool.id });
  const system = row(46, "SYSTEM_MESSAGE", "system instruction", { executionId: execution });
  const orphan = row(47, planner, "system continuation that repeated the execution", { executionId: execution });
  const gap = row(51, planner, "unproved after step gap", { executionId: execution });
  await appendFile(f.agLog, jsonl([commentary, result, system, orphan, gap]));
  assert.deepEqual((await sse.next("activity")).data.items.map(item => [item.state, item.turnId]), [["scheduled", "ag-42"]]);
  assert.deepEqual(identity((await sse.next("message")).data), ["ag-44", "ag-42"]);
  assert.deepEqual((await sse.next("activity")).data.items.map(item => [item.state, item.turnId]), [["returned", "ag-42"]]);
  assert.deepEqual(identity((await sse.next("message")).data), ["ag-47", null]);
  assert.deepEqual(identity((await sse.next("message")).data), ["ag-51", null]);
});
