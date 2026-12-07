import assert from "node:assert/strict";
import { mkdtemp, mkdir, readFile, rename, rm, stat, utimes, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createAntigravityPlatform } from "../../../gateway/adapters/antigravity/index.mjs";
import { antigravityTelemetry } from "../../../gateway/adapters/antigravity/telemetry.mjs";
import { antigravityTrajectorySource } from "../../../gateway/adapters/antigravity/trajectory-source.mjs";
import { antigravityTurnUsage } from "../../../gateway/adapters/antigravity/turn-usage.mjs";
import { createAntigravityUsage } from "../../../gateway/adapters/antigravity/usage.mjs";
import { sha } from "../../../gateway/shared/common.mjs";

const concat = (...parts) => Buffer.concat(parts);
const runA = "00000000-0000-4000-8000-000000000001";
const runB = "00000000-0000-4000-8000-000000000002";
const runC = "00000000-0000-4000-8000-000000000003";
const time = 1_800_000_000;
function varint(n) {
  const parts = [];
  for (; n >= 128; n = Math.floor(n / 128)) parts.push(n % 128 + 128);
  return Buffer.from([...parts, n]);
}
function field(id, value) {
  if (typeof value === "number") return concat(varint(id * 8), varint(value));
  const data = Buffer.from(value);
  return concat(varint(id * 8 + 2), varint(data.length), data);
}
function agentMessage(sender, recipient, prompt) {
  const receipt = [field(2, recipient), field(3, sender)];
  if (prompt) {
    const call = concat(field(2, "invoke_subagent"), field(3, JSON.stringify({Prompt: prompt})));
    receipt.push(field(12, field(1, concat(field(1, sender), field(3, call)))));
  }
  return field(114, concat(field(3, "agent_message"), field(4, concat(...receipt))));
}
function counts(output, final, thinking) {
  return concat(field(2, 1000), field(3, output), field(5, 4500), field(9, thinking), field(10, final));
}

async function fixture(t) {
  const root = await mkdtemp(join(tmpdir(), "agy-rounds-"));
  const platforms = [];
  t.after(async () => {
    for (const platform of platforms) platform.close();
    await rm(root, { recursive: true, force: true });
  });
  const brain = join(root, "brain"), conversations = join(root, "conversations");
  const cache = join(root, "trajectory_usage_cache.json");
  await mkdir(brain);
  await mkdir(conversations);
  const config = { antigravityBrain: brain, stateDir: root,
    antigravityUsageSnapshot: join(root, "cli-status-snapshot.json"), antigravityTelemetryCache: cache };
  const summaries = new DatabaseSync(join(root, "conversation_summaries.db"));
  summaries.exec(`CREATE TABLE conversation_summaries(conversation_id,title,parent_conversation_id,nesting_depth,agent_name,status,killed,last_modified_time);
    INSERT INTO conversation_summaries VALUES
    ('root','Root',NULL,0,NULL,'IDLE',0,NULL),
    ('child-b','B','root',1,'B','IDLE',0,'2027-01-15T08:00:00Z'),
    ('child-a','A','root',1,'A','IDLE',0,'2027-01-15T08:00:00Z'),
    ('nested','N','child-a',2,'N','IDLE',0,'2027-01-16T08:00:00Z'),
    ('foreign','F','elsewhere',1,'F','IDLE',0,'2027-01-18T08:00:00Z')`);
  summaries.close();
  const dbOf = (id, actual = id) => {
    const file = join(conversations, id + ".db");
    const db = new DatabaseSync(file);
    db.exec(`CREATE TABLE trajectory_meta(cascade_id);
      CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type,status,metadata,step_payload);
      CREATE TABLE gen_metadata(idx INTEGER PRIMARY KEY,data)`);
    db.prepare("INSERT INTO trajectory_meta VALUES(?)").run(actual);
    const add = db.prepare("INSERT INTO steps VALUES(?,?,?,?,?)");
    const addGen = db.prepare("INSERT INTO gen_metadata VALUES(?,?)");
    const step = (idx, type, { run, gen, origin = id, status = 3, body, usage, sourceIndex = idx, duration,
      created = time + sourceIndex } = {}) => {
      const originMeta = concat(field(2, sourceIndex), field(4, origin), ...(gen === undefined ? [] : [field(3, gen)]));
      const meta = concat(field(1, field(1, created)), field(20, originMeta),
        ...(run ? [field(12, run)] : []), ...(usage ? [field(9, usage)] : []),
        ...(duration ? [field(7, field(1, created + duration))] : []));
      add.run(idx, type, status, meta, body ?? null);
    };
    const input = (idx, run, text, media, options) => step(idx, 14, { run, ...options,
      body: field(19, concat(field(2, text), ...(media ? [field(9, "private-image-bytes")] : []))) });
    const planner = (idx, run, gen, { tools = false, text = "", status, origin, sourceIndex, duration, created } = {}) => step(idx, 15, {
      run, gen, status, origin, sourceIndex, duration, created,
      body: field(20, concat(field(8, text), ...(tools ? [field(7, "private-tool-args")] : []))),
    });
    const generate = (id, run, refs, usage) => addGen.run(id, concat(field(1, field(4, usage)),
      field(2, concat(...refs.map(varint))), field(4, run)));
    return { db, file, step, input, planner, generate };
  };
  const open = () => {
    const platform = createAntigravityPlatform(config, {});
    platforms.push(platform);
    return platform;
  };
  return { config, cache, dbOf, open };
}

test("native repeated step state preserves final text, reported usage and completion once", async t => {
  const { dbOf, open } = await fixture(t);
  const root = dbOf("root");
  root.input(1, runA, "完成一轮");
  root.planner(2, runA, 10, { status: 8, text: "working" });
  root.planner(3, runA, 10, { sourceIndex: 2, status: 3, text: "最终答复", duration: 2 });
  root.planner(4, runA, 10, { sourceIndex: 2, status: 5 });
  root.planner(5, runA, 10, { sourceIndex: 2, status: 8, text: "old partial" });
  root.generate(10, runA, [2], counts(12, 10, 2));
  root.generate(11, runA, [2], counts(12, 10, 2));
  root.input(6, runB, "同号压缩");
  root.step(7, 23, { run: runB, status: 8 });
  root.step(8, 23, { run: runB, sourceIndex: 7, status: 3 });
  root.step(9, 23, { run: runB, sourceIndex: 7, status: 5, usage: counts(35, 29, 6), duration: 3 });
  root.db.close();
  const view = await open().telemetry.read("root");
  const rounds = await view.readTurnUsage({ part: "rounds" });
  const completed = rounds.items.find(row => row.title === "完成一轮");
  assert.equal(completed.status, "completed");
  assert.deepEqual(completed.metrics.finalChars, { value: 4, basis: "measured" });
  assert.deepEqual(completed.metrics.outputTokens, { value: 12, basis: "measured" });
  assert.equal(rounds.epochs.at(-1).inheritedTokens, 29);
  assert.deepEqual(view.steps(20).items.map(step => [step.purpose, step.status, step.outputTokens, step.durationMs]),
    [["compaction", "done", 35, 3000], ["chat", "done", 12, 2000]]);
  assert.equal(view.calls.total, 2);
});

test("ordinary CLEARED mirrors cannot turn an explicit running step into a completed response", async t => {
  const { dbOf, open } = await fixture(t);
  const root = dbOf("root");
  root.input(1, runA, "清理条目先来", false, { status: 5 });
  root.planner(2, runA, 10, { status: 5, text: "earlier snapshot" });
  root.input(3, runA, "清理条目先来", false, { sourceIndex: 1 });
  root.planner(4, runA, 10, { sourceIndex: 2, status: 8, text: "working" });
  root.planner(5, runA, 10, { sourceIndex: 2, status: 5 });
  root.generate(10, runA, [2], counts(9, 7, 2));
  root.db.close();
  const view = await open().telemetry.read("root");
  const rounds = await view.readTurnUsage({ part: "rounds" });
  assert.equal(rounds.items.length, 1);
  assert.equal(rounds.items[0].status, "running");
  assert.equal(rounds.items[0].metrics.finalChars, undefined);
  assert.equal(view.calls.total, 1);
  assert.equal(view.steps(20).items[0].status, "running");
});

test("native replacement drops the CLEARED branch tail but keeps cleared history and fresh receipts", async t => {
  const { dbOf, open } = await fixture(t);
  const root = dbOf("root");
  root.input(1, runC, "保留", false, { status: 5 });
  root.planner(2, runC, 11, { text: "旧历史", status: 5 });
  root.generate(11, runC, [2], counts(11, 9, 2));
  root.step(3, 23, { status: 5, usage: counts(44, 40, 4) });
  root.input(4, runA, "撤回", false, { status: 5 });
  root.planner(5, runA, 12, { text: "废弃回复", status: 5 });
  root.generate(12, runA, [5], counts(16, 15, 1));
  root.step(6, 23, { run: runA, status: 5, usage: counts(55, 50, 5) });
  root.step(7, 101, { run: runA, status: 5, body: agentMessage("child-a", "root") });
  root.input(8, runB, "重发", false, { sourceIndex: 4 });
  root.planner(9, runB, 13, { sourceIndex: 5, text: "新回复" });
  root.generate(13, runB, [5], counts(27, 24, 3));
  root.db.close();
  const view = await open().telemetry.read("root", { turnUsageOnly: true });
  const result = await view.readTurnUsage({ part: "rounds" });
  assert.deepEqual(result.epochs.map(epoch => epoch.epochId), ["ag-start", "ag-compact-3"]);
  const newTurn = result.items.find(row => row.title === "重发");
  assert.deepEqual(newTurn.metrics.outputTokens, { value: 27, basis: "measured" });
  assert.equal(newTurn.status, "completed");
  assert.ok(result.items.some(row => row.title === "保留" && row.metrics.outputTokens?.value === 11));
  assert.ok(result.items.every(row => row.title !== "撤回"));
  const ledger = await open().telemetry.read("root");
  assert.equal(ledger.compactionCount, 1);
  assert.deepEqual(ledger.steps(20).items.filter(step => step.purpose === "chat").map(row => row.outputTokens), [27, 16, 11]);
  assert.equal(ledger.latest.outputTokens, 27);
  const agents = await view.readTurnUsage({ part: "roundAgents" });
  assert.deepEqual(agents.items.map(row => row.agentId), ["main", "child-b"]);
  await assert.rejects(view.readTurnUsage({ part: "rounds", agentScope: "nested" }), { status: 404 });
});

test("Antigravity preserves observed usage when the monitor drops a withdrawn request", async t => {
  const { config, cache } = await fixture(t);
  const timestamp = "2026-11-25T20:00:00.000Z", day = timestamp.slice(0, 10);
  const original = { stepIndex: 2, isComplete: true, createdAt: timestamp, inputTokens: 10, outputTokens: 5 };
  await writeFile(cache, JSON.stringify({ root: { steps: [original, original] } }));
  const first = createAntigravityUsage(config);
  assert.deepEqual((await first.readRecapEvents(day, day, "UTC")).map(step => step.outputTokens), [5]);
  first.close();
  const replacement = { ...original, createdAtMs: Date.parse(timestamp) + 10, outputTokens: 9 };
  await writeFile(cache, JSON.stringify({ root: { steps: [replacement, replacement,
    { ...replacement, stepIndex: 3, isComplete: false }] } }));
  const second = createAntigravityUsage(config);
  try {
    assert.deepEqual((await second.readRecapEvents(day, day, "UTC")).map(step => step.outputTokens), [5, 9]);
    assert.deepEqual((await second.readHeatmap(day, day, { localDate: () => day })).points,
      [{ date: day, measuredRequests: 2, inputTokens: 20, outputTokens: 14 }]);
  } finally { second.close(); }
});

test("Antigravity keeps observed session calls when native rollback erases and reuses SQLite rows", async t => {
  const { dbOf, cache, open } = await fixture(t);
  const root = dbOf("root");
  root.input(1, runA, "保留");
  root.planner(2, runA, 10, { text: "A", duration: 1 });
  root.generate(10, runA, [2], counts(11, 9, 2));
  root.input(3, runB, "撤回");
  root.planner(4, runB, 11, { text: "B", duration: 2 });
  root.generate(11, runB, [4], counts(19, 16, 3));
  const platform = open();
  assert.equal((await platform.telemetry.read("root")).calls.total, 2);

  const rollback = () => root.db.exec("DELETE FROM steps WHERE idx>=3; DELETE FROM gen_metadata WHERE idx>=11");
  rollback();
  root.input(3, runC, "重发", false, { created: time + 30 });
  root.planner(4, runC, 11, { text: "C", duration: 3, created: time + 31 });
  root.generate(11, runC, [4], counts(27, 24, 3));
  const rerun = await platform.telemetry.read("root");
  assert.equal(rerun.calls.total, 3);
  assert.equal(rerun.latest.outputTokens, 27);
  const paged = rerun.steps(1);
  assert.equal(paged.items[0].outputTokens, 27);
  assert.equal(rerun.steps(1, paged.items[0].ordinal).items[0].outputTokens, 19);

  // The monitor can still publish C while native SQLite already reports A.
  await writeFile(cache, JSON.stringify({ root: { diskMtimeMs: Date.now() + 1000, steps: [
    { stepIndex: 2, createdAtMs: (time + 2) * 1000, outputTokens: 11, isComplete: true },
    { stepIndex: 4, createdAtMs: (time + 31) * 1000, outputTokens: 27, isComplete: true },
  ] } }));
  rollback();
  root.db.close();
  platform.close();
  const view = await open().telemetry.read("root");
  assert.equal(view.calls.total, 3);
  assert.equal(view.totals.output, 57);
  assert.equal(view.latest.outputTokens, 11);
  const steps = view.steps(20).items;
  assert.deepEqual(steps.map(step => [step.outputTokens, step.durationMs]), [[27, 3000], [19, 2000], [11, 1000]]);
  assert.equal(new Set(steps.map(step => step.stepId)).size, 3);
  const active = await view.readTurnUsage({ part: "rounds" });
  assert.deepEqual(active.items.map(row => row.title), ["保留"]);
});

test("platform telemetry groups native runs across compaction and counts receipts and final text once", async t => {
  const { dbOf, cache, open } = await fixture(t);
  const root = dbOf("root");
  root.planner(0, undefined, undefined);
  root.generate(50, runB, [0], counts(7, 7, 0));
  root.input(1, runA, "第一条");
  root.planner(2, runA, 51, { tools: true });
  root.generate(51, runA, [2, 3], counts(19, 14, 5));
  root.generate(52, runA, [2], counts(190, 140, 50));
  root.planner(16, runA, 51, {tools:true,sourceIndex:2});
  root.step(3, 132, { run: runA });
  root.input(4, runA, "继续", true);
  root.step(5, 23, { run: runA, status: 5, usage: counts(120, 83, 37) });
  root.step(15, 23, { run: runA, status: 4, usage: counts(50, 40, 10) });
  root.step(7, 101, { run: runA, body: agentMessage("child-a", "root") });
  root.step(6, 101, { run: runA, body: agentMessage("foreign", "root") });
  root.planner(8, runA, 53, { text: "好👩🏽‍💻" });
  root.generate(53, runA, [8], counts(29, 21, 8));
  root.input(9, runB, "下一轮 D:\\workspace\\private.txt");
  root.planner(10, runB, 54, { tools: true, status: 8 });
  root.step(11, 17, { run: runB, status: 4 });
  root.step(12, 23, { origin: "foreign", usage: counts(99, 90, 9) });
  root.planner(13, runB, 55, { origin: "foreign", text: "not-my-output" });
  root.generate(55, runB, [13], counts(999, 990, 9));
  root.step(14, 23);
  root.db.close();
  await writeFile(cache, JSON.stringify({root: {steps: [
    {stepIndex: 8, outputTokens: 200, createdAtMs: (time + 8) * 1000},
    {stepIndex: 10, outputTokens: 3, createdAtMs: (time + 10) * 1000},
  ]}}));

  const view = await open().telemetry.read("root");
  const result = await view.readTurnUsage({ part: "rounds" });
  assert.equal(result.status, "partial");
  assert.ok(result.revision);
  assert.deepEqual(result.items.map(row => [row.title, row.ordinal, row.continuation, row.status]), [
    ["下一轮 [本机路径]", 2, false, "interrupted"],
    ["第一条", 1, true, "completed"],
    ["第一条", 2, false, "continued"],
    ["", 1, false, "unknown"],
  ]);
  const [interrupted, final, before, gap] = result.items;
  assert.equal(final.turnId, before.turnId);
  assert.deepEqual(before.metrics.outputTokens, { value: 19, basis: "measured" });
  assert.deepEqual(before.metrics.userTokens, { value: 5, basis: "partial" });
  assert.deepEqual(before.metrics.toolTokens, { value: null, basis: "unknown" });
  assert.deepEqual(final.metrics.otherInputTokens, { value: null, basis: "unknown" });
  assert.deepEqual(final.metrics.agentReportTokens, { value: null, basis: "unknown" });
  assert.deepEqual(final.metrics.outputTokens, { value: 29, basis: "measured" });
  assert.deepEqual(final.metrics.finalChars, { value: 2, basis: "measured" });
  assert.deepEqual(final.metrics.finalTokens, { value: 21, basis: "measured" });
  assert.deepEqual(final.metrics.processTokens, { value: 8, basis: "measured" });
  assert.deepEqual(gap.metrics.outputTokens, { value: 7, basis: "partial" });
  assert.deepEqual(interrupted.metrics.outputTokens, { value: 3, basis: "measured" });
  assert.deepEqual(result.epochs.map(({epochId, inheritedTokens}) => [epochId, inheritedTokens]), [
    ["ag-start", null], ["ag-compact-5", 83], ["ag-compact-14", null],
  ]);
  assert.doesNotMatch(JSON.stringify(result), /private-|private\.txt|not-my-output|好/);
});

test("trusted family scopes and independent cursors survive gateway reload and replay", async t => {
  const { dbOf, cache, open } = await fixture(t);
  const root = dbOf("root");
  root.input(1, runA, "root one");
  root.planner(2, runA, 11, {text:"first"});
  root.generate(11, runA, [2], counts(11, 9, 2));
  root.input(3, runB, "root two");
  root.planner(4, runB, 12, {text:"last"});
  root.generate(12, runB, [4], counts(15, 13, 2));
  root.db.close();
  const child = dbOf("child-a");
  child.step(0, 101, {run:runA, body:agentMessage("root", "child-a", "独立核实结果")});
  child.planner(1, runA, 1, {origin:"root", text:"inherited"});
  child.generate(1, runA, [1], counts(999, 995, 4));
  child.planner(2, runA, 2, {text:"child"});
  child.generate(2, runA, [2], counts(5, 4, 1));
  child.db.close();
  await writeFile(cache, JSON.stringify({
    root:{subagentRefs:["child-a","foreign","unconfirmed"]},
    elsewhere:{subagentRefs:["unconfirmed"]},
    "child-a":{parentConversationId:"root"},
    foreign:{parentConversationId:"elsewhere",steps:[{stepIndex:1,outputTokens:666}]},
    unconfirmed:{steps:[{stepIndex:2,outputTokens:999}]},
  }));
  const read = (await open().telemetry.read("root")).readTurnUsage;
  const rounds = await read({part:"rounds",limit:1});
  const agents = await read({part:"roundAgents",limit:2});
  assert.equal(agents.status, "ready");
  assert.deepEqual(agents.items.map(row => row.agentId), ["main","nested"]);
  assert.equal(rounds.items[0].title, "root two");

  const reloaded = (await open().telemetry.read("root")).readTurnUsage;
  assert.deepEqual(await reloaded({part:"rounds",limit:1}), rounds);
  const readOlder = {part:"rounds",limit:1,before:rounds.next};
  const lostResponse = await reloaded(readOlder);
  assert.deepEqual(await reloaded(readOlder), lostResponse);
  assert.equal(lostResponse.items[0].title, "root one");
  const agentTail = await reloaded({part:"roundAgents",limit:2,before:agents.next});
  assert.deepEqual(agentTail.items.map(row => row.agentId), ["child-a","child-b"]);
  const assigned = await reloaded({part:"rounds",agentScope:"child-a"});
  assert.equal(assigned.items.length, 1);
  assert.equal(assigned.items[0].title, "独立核实结果");
  assert.deepEqual(assigned.items[0].metrics.outputTokens, { value: 5, basis: "measured" });
  assert.equal(assigned.items[0].status, "completed");
  for (const agentScope of ["foreign","unconfirmed"]) {
    await assert.rejects(reloaded({part:"rounds",agentScope}), { code:"SESSION_NOT_FOUND" });
  }
  for (const query of [
    {part:"roundAgents",before:rounds.next},
    {part:"rounds",agentScope:"child-a",before:rounds.next},
  ]) await assert.rejects(reloaded(query), { code:"INVALID_CURSOR" });
  const direct = (await open().telemetry.read("child-a")).readTurnUsage;
  await assert.rejects(direct(readOlder), { code:"INVALID_CURSOR" });
  assert.deepEqual(await direct({part:"rounds"}), assigned);
});

test("preserves published pages through a native read failure and drops them after owner replacement", async t => {
  const { dbOf, config } = await fixture(t);
  const root = dbOf("root");
  root.input(1, runA, "one");
  root.planner(2, runA, 10, {text:"first"});
  root.generate(10, runA, [2], counts(9, 7, 2));
  root.input(3, runB, "two");
  root.db.close();
  const source = antigravityTrajectorySource(config);
  const resolve = source.resolveNative;
  let busy = false;
  source.resolveNative = id => busy ? Promise.reject(new Error("temporary database failure")) : resolve(id);
  const read = (await antigravityTelemetry(config, source)("root")).readTurnUsage;
  const page = await read({part:"rounds",limit:1});
  const prior = await read({part:"rounds",limit:1,before:page.next});
  const stamp = await stat(root.file);
  await utimes(root.file, stamp.atime, new Date(stamp.mtimeMs + 1000));
  busy = true;
  assert.deepEqual(await read({part:"rounds",limit:1}), {...page,status:"building"});
  assert.deepEqual(await read({part:"rounds",limit:1,before:page.next}), {...prior,status:"building"});
  busy = false;
  assert.deepEqual(await read({part:"rounds",limit:1}), page);

  const writer = new DatabaseSync(root.file);
  writer.exec("UPDATE steps SET status=4 WHERE idx=2");
  writer.close();
  await assert.rejects(read({part:"rounds",limit:1,before:page.next}), { code:"CURSOR_EXPIRED" });
  const replacement = new DatabaseSync(root.file);
  replacement.exec("UPDATE trajectory_meta SET cascade_id='unrelated'");
  replacement.close();
  assert.equal((await read({part:"rounds"})).status, "unavailable");
  assert.equal((await read({part:"roundAgents"})).status, "unavailable");
});

test("monitor-only generations form partial intervals and replay keeps the latest measurement", async t => {
  const { cache, open } = await fixture(t);
  await writeFile(cache, JSON.stringify({ root:{steps:[
    {stepIndex:1,outputTokens:7,turnIndex:1,isTurnStart:true},
    {stepIndex:2,outputTokens:15,turnIndex:2,isTurnStart:true},
    {stepIndex:2,outputTokens:20,turnIndex:2,isTurnStart:true},
    {stepIndex:3,outputTokens:100,isCompactionStep:true,isComplete:false},
    {stepIndex:4,outputTokens:100,isCompactionStep:true,isComplete:true,responseTokens:90},
    {stepIndex:5,outputTokens:10,turnIndex:3,isTurnStart:true},
  ]} }));
  const read = (await open().telemetry.read("root")).readTurnUsage;
  const page = await read({part:"rounds"});
  assert.equal(page.status,"partial");
  assert.deepEqual(page.items.map(row => [row.status,row.metrics.outputTokens]), [
    ["unknown",{value:10,basis:"partial"}],["unknown",{value:27,basis:"partial"}],
  ]);
  assert.equal(page.epochs[1].inheritedTokens, 90);
  assert.deepEqual(await read({part:"rounds"}), page);
});

test("persisted snapshot survives restart while native SQLite is busy and pages without duplicates or gaps", async t => {
  const { dbOf, config } = await fixture(t);
  const root = dbOf("root");
  root.input(1, runA, "first round");
  root.planner(2, runA, 10, { text: "reply one" });
  root.generate(10, runA, [2], counts(9, 7, 2));
  root.input(3, runB, "second round");
  root.planner(4, runB, 11, { text: "reply two" });
  root.generate(11, runB, [4], counts(12, 10, 2));
  root.db.close();

  const source = antigravityTrajectorySource(config);
  const resolve = source.resolveNative;
  let busy = false;
  source.resolveNative = id => busy ? Promise.reject(new Error("SQLITE_BUSY")) : resolve(id);

  const families = new Map([
    ["child-a", { family: { parentSessionId: "antigravity:root", subagentMeta: { role: "A" } }, lastActiveAt: "2027-01-15T08:00:00Z" }],
    ["child-b", { family: { parentSessionId: "antigravity:root", subagentMeta: { role: "B" } }, lastActiveAt: "2027-01-16T08:00:00Z" }],
  ]);
  const makeReader = () => antigravityTelemetry(config, source, () => ({}), () => families);
  const beforeRestart = (await makeReader()("root")).readTurnUsage;
  const page1 = await beforeRestart({ part: "rounds", limit: 1 });
  const page2Expected = await beforeRestart({ part: "rounds", limit: 1, before: page1.next });
  const agents1 = await beforeRestart({ part: "roundAgents", limit: 2 });
  const agents2Expected = await beforeRestart({ part: "roundAgents", limit: 2, before: agents1.next });

  const stamp = await stat(root.file);
  await utimes(root.file, stamp.atime, new Date(stamp.mtimeMs + 1000));
  busy = true;

  const afterRestart = (await makeReader()("root")).readTurnUsage;
  const restartedPage1 = await afterRestart({ part: "rounds", limit: 1 });
  assert.deepEqual(restartedPage1, { ...page1, status: "building" });
  assert.equal(restartedPage1.revision, page1.revision);

  const restartedPage2 = await afterRestart({ part: "rounds", limit: 1, before: page1.next });
  assert.deepEqual(restartedPage2, { ...page2Expected, status: "building" });
  assert.deepEqual(
    [...restartedPage1.items.map(r => r.title), ...restartedPage2.items.map(r => r.title)],
    ["second round", "first round"],
  );
  assert.equal(restartedPage2.next, null);

  const restartedAgents1 = await afterRestart({ part: "roundAgents", limit: 2 });
  assert.deepEqual(restartedAgents1, { ...agents1, status: "building" });
  const restartedAgents2 = await afterRestart({ part: "roundAgents", limit: 2, before: agents1.next });
  assert.deepEqual(restartedAgents2, { ...agents2Expected, status: "building" });
  assert.deepEqual(
    [...restartedAgents1.items.map(r => r.agentId), ...restartedAgents2.items.map(r => r.agentId)],
    ["main", "child-b", "child-a"],
  );

  // Building read must never overwrite persisted ready status on disk.
  const cacheFile = join(config.stateDir, "ag-turn-usage-cache", sha("root") + ".json");
  const persisted = JSON.parse(await readFile(cacheFile, "utf8"));
  assert.equal(persisted.status, "ready");
  assert.equal(persisted.revision, page1.revision);
  assert.equal(persisted.roundAgents.revision, agents1.revision);

  busy = false;
  assert.deepEqual(await afterRestart({ part: "rounds", limit: 1 }), page1);
});

test("file replacement or family change across restart invalidates persisted snapshot and expires old cursor", async t => {
  const { dbOf, config } = await fixture(t);
  const root = dbOf("root");
  root.input(1, runA, "first round");
  root.planner(2, runA, 10, { text: "reply one" });
  root.generate(10, runA, [2], counts(9, 7, 2));
  root.input(3, runB, "second round");
  root.planner(4, runB, 11, { text: "reply two" });
  root.generate(11, runB, [4], counts(12, 10, 2));
  root.db.close();

  const source = antigravityTrajectorySource(config);
  const resolve = source.resolveNative;
  let busy = false;
  source.resolveNative = id => busy ? Promise.reject(new Error("SQLITE_BUSY")) : resolve(id);

  const families = new Map([
    ["child-a", { family: { parentSessionId: "antigravity:root", subagentMeta: { role: "A" } }, lastActiveAt: "2027-01-15T08:00:00Z" }],
  ]);
  const makeReader = () => antigravityTelemetry(config, source, () => ({}), () => families);
  const initial = (await makeReader()("root")).readTurnUsage;
  const page1 = await initial({ part: "rounds", limit: 1 });
  const cacheFile = join(config.stateDir, "ag-turn-usage-cache", sha("root") + ".json");
  assert.ok(await stat(cacheFile));

  // Case 1: family changed across restart -> invalidated while busy, cursor expired once readable.
  families.set("child-b", { family: { parentSessionId: "antigravity:root", subagentMeta: { role: "B" } }, lastActiveAt: "2027-01-16T08:00:00Z" });
  busy = true;
  const afterFamilyChange = (await makeReader()("root")).readTurnUsage;
  assert.equal((await afterFamilyChange({ part: "rounds", limit: 1 })).status, "unavailable");
  await assert.rejects(stat(cacheFile), { code: "ENOENT" });
  busy = false;
  await assert.rejects(afterFamilyChange({ part: "rounds", limit: 1, before: page1.next }), { code: "CURSOR_EXPIRED" });
  const pageAfterFamily = await afterFamilyChange({ part: "rounds", limit: 1 });
  assert.equal(pageAfterFamily.status, "ready");
  assert.notEqual(pageAfterFamily.revision, page1.revision);

  // Case 2: file replaced (new inode/file identity) across restart -> invalidated while busy, cursor expired once readable.
  const replacement = dbOf("root-replacement", "root");
  replacement.input(1, runA, "first round");
  replacement.planner(2, runA, 10, { text: "reply one" });
  replacement.generate(10, runA, [2], counts(9, 7, 2));
  replacement.input(3, runB, "second round");
  replacement.planner(4, runB, 11, { text: "reply two" });
  replacement.generate(11, runB, [4], counts(12, 10, 2));
  replacement.db.close();
  await rename(replacement.file, root.file);

  busy = true;
  const afterReplace = (await makeReader()("root")).readTurnUsage;
  assert.equal((await afterReplace({ part: "rounds", limit: 1 })).status, "unavailable");
  await assert.rejects(stat(cacheFile), { code: "ENOENT" });
  busy = false;
  await assert.rejects(afterReplace({ part: "rounds", limit: 1, before: pageAfterFamily.next }), { code: "CURSOR_EXPIRED" });
  const freshAfterReplace = await afterReplace({ part: "rounds", limit: 1 });
  assert.equal(freshAfterReplace.status, "ready");
  assert.notEqual(freshAfterReplace.revision, pageAfterFamily.revision);
});

test("disk write failure does not clobber last valid persisted snapshot", async t => {
  const { dbOf, config } = await fixture(t);
  const root = dbOf("root");
  root.input(1, runA, "first round");
  root.planner(2, runA, 10, { text: "reply one" });
  root.generate(10, runA, [2], counts(9, 7, 2));
  root.input(3, runB, "second round");
  root.db.close();

  const source = antigravityTrajectorySource(config);
  const read1 = (await antigravityTelemetry(config, source)("root")).readTurnUsage;
  const page1 = await read1({ part: "rounds", limit: 1 });
  const cacheFile = join(config.stateDir, "ag-turn-usage-cache", sha("root") + ".json");
  const goodRaw = await readFile(cacheFile, "utf8");

  // Trigger a native update while simulating a disk write failure during atomic rename.
  const writer = new DatabaseSync(root.file);
  writer.exec("UPDATE steps SET status=4 WHERE idx=2");
  writer.close();
  const stamp = await stat(root.file);
  await utimes(root.file, stamp.atime, new Date(stamp.mtimeMs + 2000));

  const failingReader = antigravityTurnUsage(
    source,
    () => ({}),
    () => ({ members: new Map(), known: false, parent: undefined, mainActivity: undefined }),
    async () => undefined,
    { stateDir: config.stateDir, fs: { rename: async () => { throw new Error("ENOSPC"); } } },
  );
  const updated = await failingReader("root", { part: "rounds", limit: 1 });
  assert.equal(updated.status, "ready");
  // Previous valid persisted snapshot on disk remains completely intact.
  assert.equal(await readFile(cacheFile, "utf8"), goodRaw);
  assert.equal(JSON.parse(goodRaw).revision, page1.revision);
});

test("bare monitor source is never persisted or falsely reused across restart", async t => {
  const { cache, config } = await fixture(t);
  await writeFile(cache, JSON.stringify({ root: { steps: [
    { stepIndex: 1, outputTokens: 7, turnIndex: 1, isTurnStart: true },
    { stepIndex: 2, outputTokens: 15, turnIndex: 2, isTurnStart: true },
  ] } }));
  const source = antigravityTrajectorySource(config);
  const read1 = (await antigravityTelemetry(config, source)("root")).readTurnUsage;
  const monitorPage = await read1({ part: "rounds", limit: 1 });
  assert.equal(monitorPage.status, "partial");

  const cacheDir = join(config.stateDir, "ag-turn-usage-cache");
  const cacheFile = join(cacheDir, sha("root") + ".json");
  await assert.rejects(stat(cacheFile), { code: "ENOENT" });

  // Even if a crafted cache file with source:"monitor" exists on disk, restart must reject and delete it.
  await mkdir(cacheDir, { recursive: true });
  await writeFile(cacheFile, JSON.stringify({
    version: 1,
    sessionId: "root",
    source: "monitor",
    native: true,
    family: "fake",
    subagent: false,
    status: "partial",
    revision: monitorPage.revision,
    items: monitorPage.items,
    epochs: monitorPage.epochs,
  }));

  await writeFile(cache, JSON.stringify({}));
  const read2 = (await antigravityTelemetry(config, source)("root")).readTurnUsage;
  assert.equal((await read2({ part: "rounds", limit: 1 })).status, "unavailable");
  await assert.rejects(stat(cacheFile), { code: "ENOENT" });
});

test("warm Antigravity session receipts incorporate a write by another gateway connection", async t => {
  const { config } = await fixture(t);
  const first = createAntigravityUsage(config), second = createAntigravityUsage(config);
  try {
    const step = (stepIndex, outputTokens) => ({ stepIndex, outputTokens, status: "done",
      createdAt: new Date(1800000000000 + stepIndex).toISOString() });
    assert.deepEqual(first.observeSessionSteps("root", [step(1, 3)]).map(row => row.outputTokens), [3]);
    assert.deepEqual(first.observeSessionSteps("root", []).map(row => row.outputTokens), [3]);
    second.observeSessionSteps("root", [step(1, 4), step(2, 5)]);
    assert.deepEqual(first.observeSessionSteps("root", []).map(row => row.outputTokens), [4, 5]);
  } finally {
    first.close();
    second.close();
  }
});
