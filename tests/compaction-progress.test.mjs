import assert from "node:assert/strict";
import test from "node:test";
import { EventEmitter } from "node:events";
import { DatabaseSync } from "node:sqlite";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { buildProgress, progressFrame } from "../gateway/application/run-progress.mjs";
import { normalizeCompaction, isCompactionWithinWindow } from "../gateway/contracts/compaction-progress.mjs";
import { wakeCompaction, clearCompaction } from "../gateway/application/compaction-wakeup.mjs";
import { stream } from "../gateway/http/sse.mjs";
import { foldTurn, codexTrace, antigravityTrace, recentCompaction } from "../gateway/adapters/history/run-trace.mjs";
import { activeCheckpoint, isCompactControl } from "../gateway/adapters/antigravity/native-execution.mjs";
import { readAgyCompactionTail } from "../gateway/adapters/antigravity/sqlite-fallback.mjs";

const now = new Date().toISOString();
const session = { id: "codex:t", agent: "codex", status: "running", currentTurnId: "one" };
const active = { state: "active", eventId: "123", startedAt: now, trigger: "manual" };
const completed = { ...active, state: "completed", completedAt: now };

test("only active evidence replaces thinking and approval has precedence", () => {
  const run = buildProgress(session, { compaction: active });
  assert.equal(run.phase, "compacting");
  assert.equal(run.waitReason, "compacting");
  assert.equal(run.activeStepStartedAt, now);
  assert.equal(run.headline, run.waitDetail);
  const approval = buildProgress(session, { pendingApproval: { title: "check" }, phase: "tool", compaction: active });
  assert.equal(approval.phase, "tool");
  assert.equal(approval.waitReason, "approval");
  for (const state of ["completed", "failed"]) {
    const view = buildProgress(session, { compaction: { ...completed, state } }, { compaction: active });
    assert.equal(view.compaction.state, state);
    assert.equal(view.waitReason, "thinking");
    assert.notEqual(view.phase, "compacting");
  }
  assert.equal(isCompactionWithinWindow(completed, Date.parse(now) + 15001), false);
});

test("keep event identity across optional field trimming", () => {
  const compaction = normalizeCompaction({ ...completed, beforeTokens: 514189, afterTokens: 53947, windowTokens: 1000000 });
  assert.equal(compaction.beforePercent, 51.4);
  assert.equal(compaction.afterPercent, 5.4);
  const frame = progressFrame({ compaction, goal: { detail: "x".repeat(8050) }, steps: [{ status: "in_progress" }] });
  assert.equal(frame.compaction.eventId, "123");
  assert.equal(frame.compaction.beforeTokens, undefined);
  assert.equal(frame.steps.length, 1);
  assert.ok(Buffer.byteLength(JSON.stringify(frame)) <= 8192);
});

const id = "qa-cascade", run = "qa-compact-turn";
const input = { type: "USER_INPUT", metadata: { executionId: run }, userInput: { userResponse: "/compact" } };
const checkpoint = { type: "CHECKPOINT", status: "RUNNING", metadata: input.metadata };

test("a command alone, a different system action, an old run or a terminal checkpoint cannot establish active", () => {
  assert.equal(isCompactControl(input), true);
  for (const name of ["swarm", "compact"]) {
    const items = [{ slashCommand: { info: { type: "SLASH_COMMAND_TYPE_SYSTEM", name } } }];
    assert.equal(isCompactControl({ ...input, userInput: { items } }), name === "compact");
  }
  const read = steps => activeCheckpoint(steps, 3, id, run);
  assert.equal(read([input]), undefined);
  assert.equal(read([input, checkpoint]).eventId, "ag-cp-4");
  assert.equal(read([input, checkpoint, input]), undefined);
  assert.equal(read([input, { ...checkpoint, status: "DONE" }]), undefined);
  assert.equal(read([input, { ...checkpoint, metadata: { executionId: "other" } }]), undefined);
});

test("transcript control is only a trigger, terminal checkpoint wins then planner supplies usage", () => {
  const user = antigravityTrace({ type: "USER_INPUT", source: "USER_EXPLICIT", content: "/compact", step_index: 3 }, 0);
  const fold = foldTurn(user);
  assert.equal(user.manualCompact, true);
  assert.equal(fold.snapshot().compaction, undefined);
  const cp = status => antigravityTrace({ type:"CHECKPOINT", step_index: 4, created_at: now, status }, 2);
  fold.apply(cp("RUNNING"));
  assert.equal(fold.snapshot().compaction.state, "active");
  fold.apply(cp("DONE"));
  fold.apply(cp("RUNNING"));
  fold.apply(antigravityTrace({ type:"PLANNER_RESPONSE", source:"MODEL", usage:{input_tokens:53947}, status:"DONE", content:"ok" }, 3));
  assert.equal(fold.snapshot().compaction.state, "completed");
  assert.equal(fold.snapshot().compaction.trigger, "manual");
  assert.equal(fold.snapshot().compaction.afterTokens, 53947);
  assert.equal(fold.snapshot().compaction.beforeTokens, undefined);
  const failed = foldTurn(user);
  failed.apply(cp("ERROR"));
  assert.equal(failed.snapshot().compaction.state, "failed");
});

const row = (type, values = {}) => ({ timestamp: now, type: "event_msg", payload: { type, turn_id: "turn1", ...values } });
const usage = (input_tokens, output_tokens, total_tokens, turn_id) => row("token_count", {
  turn_id, info: { model_context_window: 475000, last_token_usage: { input_tokens, output_tokens, total_tokens } }
});
const start = row("task_started");
const complete = row("item_completed", { item: { type:"ContextCompaction", id:"key" } });
const baseline = usage(0, 0, 35000);
const parse = (record, offset) => codexTrace(record, offset, "thread1");
const fold = rows => {
  const turn = foldTurn(parse(start, 0));
  rows.forEach((record, i) => { const signal = parse(record, i + 1); if (signal) turn.apply(signal); });
  return turn.snapshot().compaction;
};

test("same-turn measured input and reset baseline survive missing compacted rows", () => {
  const before = usage(450000, 120, 450120);
  for (const marker of [[], [{type:"compacted",timestamp:now} ]]) {
    const event = fold([before, baseline, usage(8, 1, 9, "other"), ...marker, complete, baseline]);
    assert.equal(event.beforeTokens, 450000);
    assert.equal(event.afterTokens, 35000);
    assert.equal(event.windowTokens, 475000);
    assert.equal(event.state, "completed");
  }
  assert.equal(fold([baseline, complete, baseline]).beforeTokens, undefined);
  assert.equal(fold([before, complete, usage(0, 1, 42)]).afterTokens, undefined);
  assert.equal(fold([complete, usage(7, 1, 8)]).beforeTokens, undefined);
  assert.equal(fold([row("item_completed", { thread_id:"other", item:complete.payload.item })]), undefined);
  assert.equal(fold([row("task_complete"), complete]), undefined);
});

test("cold tail scan can recover a completed turn and cannot cross another start", async t => {
  const dir = mkdtempSync(join(tmpdir(), "rollout-tail-"));
  t.after(() => rmSync(dir, { recursive:true, force:true }));
  const file = join(dir, "rows.jsonl");
  const records = [start, usage(450000, 3, 450003), complete, baseline, row("task_complete")];
  const read = extra => {
    writeFileSync(file, [...records, ...extra].map(record => JSON.stringify(record) + "\n").join(""));
    return recentCompaction(file, "scope", parse);
  };
  assert.equal((await read([])).afterTokens, 35000);
  assert.equal(await read([row("task_started", { turn_id: "next" })]), undefined);
  assert.equal(await read([{type: "other", payload:"a".repeat(66000)}]), undefined);
});

const concat = (...parts) => Buffer.concat(parts);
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

test("read-only native replay binds cascade, run, source and generation, respects terminal replay", t => {
  const dir = mkdtempSync(join(tmpdir(), "checkpoint-"));
  const file = join(dir, "test.sqlite");
  const db = new DatabaseSync(file);
  t.after(() => { db.close(); rmSync(dir, { recursive:true, force:true }); });
  db.exec(`CREATE TABLE trajectory_meta(cascade_id);
    CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type,status,metadata,step_payload);
    CREATE TABLE gen_metadata(idx INTEGER PRIMARY KEY,data)`);
  db.prepare("INSERT INTO trajectory_meta VALUES(?)").run(id);
  const runId = "00000000-0000-4000-8000-000000000001";
  const other = "00000000-0000-4000-8000-000000000002";
  function insert(idx, type, state, index, generation, owner = runId, origin = id) {
    const source = concat(field(2, index), field(4, origin), field(3, generation));
    const metadata = concat(field(1, field(1, Math.floor(Date.now()/1000))), field(20, source), field(12, owner));
    db.prepare("INSERT INTO steps VALUES(?,?,?,?,?)").run(idx, type, state, metadata, type===14 ? field(19,field(2,"/compact")) : null);
  }
  const usage = (gen, ref, tokens, owner = runId) => {
    const report = concat(field(2, tokens), field(5, 4000));
    db.prepare("INSERT OR REPLACE INTO gen_metadata VALUES(?,?)").run(gen,
      concat(field(1, field(4, report)), field(2, ref), field(4, owner)));
  };
  const read = () => readAgyCompactionTail(file, id);
  insert(1,14,3,1,0);
  assert.equal(read(), undefined);
  insert(2,23,2,2,1);
  assert.equal(readAgyCompactionTail(file, "other"), undefined);
  assert.equal(read().state, "active");
  insert(3,23,3,2,1);
  insert(4,23,2,2,1);
  insert(5,15,3,3,2);
  assert.equal(read().state, "completed");
  assert.equal(read().beforeTokens, undefined);
  usage(1,2,510189);
  usage(2,5,49947);
  assert.equal(read().beforeTokens,514189);
  assert.equal(read().afterTokens,53947);
  assert.equal(read().trigger,"manual");
  usage(2,5,49947,other);
  assert.equal(read().afterTokens,undefined);
  usage(2,7,49947);
  assert.equal(read().afterTokens,undefined);
  insert(6,23,2,4,3,runId,"foreign");
  assert.equal(read().state,"completed");
  insert(7,14,3,1,4,other);
  assert.equal(read(),undefined);
});

class Response extends EventEmitter {
  writableLength = 0;
  frames = [];
  writeHead() {}
  flushHeaders() {}
  write(wire) {
    for (const frame of wire.split("\n\n")) {
      if (frame.startsWith("event: progress\n")) this.frames.push(JSON.parse(frame.split("data: ")[1]));
    }
    return true;
  }
  end() {}
}

test("idle SSE wakes on acceptance, returns terminal and emits a single clear frame", async t => {
  const response = new Response();
  const abort = new AbortController();
  const sessionId = "codex:idle";
  let reads = 0, attempts = 0;
  t.after(() => clearCompaction(sessionId));
  await stream(null, response, { sessionId, signal: abort.signal, after:"0", initialState:"idle",
    maxIdleInterval: 10, interval:5, capabilities:[],
    change() {
      ++attempts;
      if (attempts === 5) wakeCompaction(sessionId);
      if (attempts > 400 || response.frames.length >= 2) abort.abort();
      return {events:[], next:"0", status:"idle"};
    },
    progress() {
      ++reads;
      if (reads === 2) return { schemaVersion:2, sessionId, status:"idle",
        compaction: { ...completed, completedAt: new Date().toISOString() } };
    }
  });
  assert.equal(reads, 3);
  assert.equal(pendingCompaction(sessionId), false);
  assert.deepEqual(response.frames.map(frame => [frame.status,frame.compaction?.state]),
    [["idle","completed"],["idle",undefined]]);
});

test("running-to-idle settlement arrives without an intermediate empty progress frame", async () => {
  const response = new Response();
  const abort = new AbortController();
  let polls = 0;
  await stream(null, response, { sessionId: session.id, signal: abort.signal, after:"0", initialState:"running",
    initialProgress:buildProgress(session,{compaction:active}), initialTurnId:"one", interval:2,
    change() {
      if (++polls > 12 || response.frames.length >= 2) abort.abort();
      return {events:[], next:"0", status:"idle", turnEnded:true, currentTurnId:null};
    },
    progress: () => ({status:"idle", compaction: completed})
  });
  assert.deepEqual(response.frames.map(row => row.compaction?.state), ["active","completed"]);
  assert.equal(response.frames.at(-1).status, "idle");
});

import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdirSync, existsSync } from "node:fs";
import { setTimeout as delay } from "node:timers/promises";
import { desktopControl } from "../gateway/adapters/codex/native-control.mjs";

test("stdio events reach the native control with an empty reply array and remain turn-scoped", {timeout: 10000}, async t => {
  const root = mkdtempSync(join(tmpdir(), "stdio-compact-"));
  const home = join(root, "home");
  mkdirSync(home);
  const controlFile = join(root,"bridge-ready.json");
  const tokenFile = join(root,"bridge.auth");
  const token = "a".repeat(64);
  writeFileSync(tokenFile,token);
  const fake = `require("node:readline").createInterface({input:process.stdin}).on("line", line => {
    const packet = JSON.parse(line);
    if (packet.method === "initialize") console.log(JSON.stringify({id:packet.id,result:{userAgent:"test"}}));
    else if (packet.method === "test") console.log(JSON.stringify(packet.params));
  });`;
  const child = spawn(process.execPath, ["gateway/tools/codex-desktop-control/stdio-bridge.mjs","-e",fake], {
    windowsHide:true, env:{ ...process.env, CODEX_HOME:home, POCKET_PROBE_ROOT:root, POCKET_PROBE_MODE:"test",
      POCKET_PROBE_CODEX: process.execPath, POCKET_PROBE_TOKEN:token }
  });
  t.after(async () => {
    child.stdin.end();
    if (child.exitCode === null) await once(child, "exit");
    rmSync(root, {recursive:true, force:true});
  });
  child.stderr.on("data", data => t.diagnostic(data.toString().slice(0,150)));
  child.stdin.write(JSON.stringify({method:"initialize", id:1, params:{}}) + "\n");
  for(let i=0; i<100 && !existsSync(controlFile) && child.exitCode === null; ++i) await delay(20);
  assert.ok(existsSync(controlFile));
  const api = desktopControl({controlFile, tokenFile});
  const threadId = "00000000-0000-4000-8000-000000000001";
  const turnId = "00000000-0000-4000-8000-000000000002";
  const item = {type:"contextCompaction",id:"tiny"};
  const read = () => api.liveTurnState(threadId,turnId);
  async function send(method, params) {
    const result = once(child.stdout,"data");
    child.stdin.write(JSON.stringify({method:"test",params:{method,params:{threadId,turnId,...params}}}) + "\n");
    await result;
  }
  assert.deepEqual(await read(), {items:[]});
  await send("item/started", {item});
  const event = (await read()).compaction;
  assert.equal(event.state,"active");
  assert.deepEqual(await api.liveReply(threadId,turnId),[]);
  await send("turn/aborted",{turnId:"00000000-0000-4000-8000-000000000003"});
  assert.equal((await read()).compaction.state,"active");
  await send("item/completed", {item});
  assert.equal((await read()).compaction.eventId,event.eventId);
  assert.equal((await read()).compaction.state,"completed");
  await send("item/started", {item:{type:"ContextCompaction",id:"two"}});
  await send("turn/failed");
  assert.equal((await read()).compaction.state,"failed");
});

import { createServer } from "node:http";
import { codexDesktop } from "../gateway/adapters/codex/desktop.mjs";
import { pendingCompaction } from "../gateway/application/compaction-wakeup.mjs";

test("desktop compact receipt needs a distinct observed turn or bridge evidence, with no ordinary input", async t => {
  const root = mkdtempSync(join(tmpdir(),"desktop-progress-"));
  const controlFile = join(root,"session.json"), tokenFile = join(root,"token");
  writeFileSync(tokenFile,"f".repeat(64));
  const id = "00000000-0000-4000-8000-000000000031";
  const next = "00000000-0000-4000-8000-000000000032";
  let status = "idle", turn, compaction;
  const server = createServer(async (req,res) => {
    const send = value => res.end(JSON.stringify(value));
    if (req.url === "/status") return send({initialized:true, canCompact:true});
    if (req.url.startsWith("/live-reply?")) {
      const turnId = new URL(req.url,"http://localhost").searchParams.get("turnId");
      return send({threadId:id,turnId,items:[],compaction});
    }
    let raw="";
    for await (const piece of req) raw+=piece;
    const method = JSON.parse(raw).method;
    if (method === "thread/read") return send({result:{thread:{id,status:{type:status},turns:[{id:"base"}]}}});
    if (method === "thread/turns/list") return send({result:{data:turn?[turn]:[]}});
    send({result:{}});
  }).listen(0,"127.0.0.1");
  await once(server,"listening");
  writeFileSync(controlFile,JSON.stringify({port:server.address().port,liveReplyVersion:1}));
  const client = codexDesktop({codexNativeDesktop:{sessions:[id],controlFile,tokenFile},codexHome:root},async()=>({id}));
  t.after(() => {
    client.close();
    server.closeAllConnections();
    server.close();
    rmSync(root,{recursive:true,force:true});
  });
  const menu = await client.discoverSlashCommands(id);
  const compact = menu.find(item => item.name === "compact");
  const accept = async () => {
    status = "idle";
    const receipt = await compact.execute("",()=>{});
    assert.equal(receipt.receiptState, "accepted");
    assert.ok(Number.isSafeInteger(receipt.acceptedAtMs) && receipt.acceptedAtMs > 0);
    assert.equal(Date.parse(receipt.acceptedAt), receipt.acceptedAtMs);
    assert.ok(pendingCompaction("codex:"+id));
    status = "active";
    return receipt;
  };
  await accept();
  assert.equal(await client.compaction(id),undefined);
  turn = {id:"base", status:"inProgress"};
  assert.equal(await client.compaction(id),undefined);
  turn = {id:next, status:"inProgress",items:[{type:"userMessage"}]};
  assert.equal(await client.compaction(id),undefined);
  assert.equal(pendingCompaction("codex:"+id),false);
  await accept();
  turn = {id:next, status:"inProgress",items:[]};
  const inferred = await client.compaction(id);
  assert.equal(inferred.state,"active");
  assert.equal(inferred.eventId, "cx-cp-" + next + "-thread");
  compaction = { state: "completed", source: "codex.bridge", trigger: "unknown",
    eventId: "cx-cp-" + next + "-item1", completedAt: new Date().toISOString() };
  const finished = await client.compaction(id, next);
  assert.equal(finished.state, "completed");
  assert.equal(finished.eventId, "cx-cp-" + next + "-item1");
  assert.equal(finished.trigger, "manual");
  assert.ok(finished.startedAt);
  compaction = undefined;
  assert.equal(pendingCompaction("codex:"+id),false);
  await accept();
  turn = {id:next, status:"inProgress",items:[]};
  assert.equal((await client.compaction(id)).state,"active");
  client.cancelPendingCompaction(id,new Date().toISOString());
  assert.equal(await client.compaction(id,next),undefined);
  await accept();
  turn = undefined;
  compaction = {...active, startedAt:new Date().toISOString()};
  assert.equal((await client.compaction(id)).state,"active");
  compaction = undefined;
  await client.compaction(id,null,{...completed,completedAt:new Date().toISOString()});
  assert.equal(pendingCompaction("codex:"+id),false);
  t.mock.timers.enable({ apis: ["Date"], now: Date.now() });
  await accept();
  t.mock.timers.tick(180000);
  turn = { id:next, status:"inProgress", items:[] };
  assert.equal(await client.compaction(id),undefined);
  assert.equal(pendingCompaction("codex:"+id),false);
  await accept();
  client.close();
  assert.equal(pendingCompaction("codex:"+id),false);
});

test("clock expiry and merge do not re-activate completed events or leak token values across ids", () => {
  const local = { ...completed, beforeTokens: 514189, windowTokens: 1000000 };
  const view = buildProgress(session, { compaction: local }, { compaction: { ...active, eventId:"another" } });
  assert.equal(view.compaction.eventId,"another");
  assert.equal(view.compaction.beforeTokens,undefined);
  const view2 = buildProgress(session, { compaction: local }, { compaction: { ...active, startedAt:now } });
  assert.equal(view2.compaction.state,"completed");
  assert.equal(view2.compaction.beforePercent,51.4);
  const upgraded = buildProgress(
    session,
    { compaction: { state: "completed", trigger: "unknown", eventId: "cx-cp-t9-item1",
      completedAt: now, beforeTokens: 200000, windowTokens: 400000 } },
    { compaction: { state: "active", trigger: "manual", eventId: "cx-cp-t9-thread", startedAt: now } },
  );
  assert.equal(upgraded.compaction.state, "completed");
  assert.equal(upgraded.compaction.eventId, "cx-cp-t9-item1");
  assert.equal(upgraded.compaction.trigger, "manual");
  assert.equal(upgraded.compaction.beforePercent, 50);
  const isolated = buildProgress(
    session,
    { compaction: { state: "completed", trigger: "manual", eventId: "cx-cp-t9-item1",
      completedAt: now, beforeTokens: 200000, windowTokens: 400000 } },
    { compaction: { state: "active", trigger: "manual", eventId: "cx-cp-t9-item2", startedAt: now } },
  );
  assert.equal(isolated.compaction.eventId, "cx-cp-t9-item2");
  assert.equal(isolated.compaction.beforeTokens, undefined);
  assert.equal(isCompactionWithinWindow(completed, Date.parse(now)+15000),false);
  assert.equal(normalizeCompaction({ ...completed,eventId:"超".repeat(90) })?.state,"completed");
});

test("session-specific acceptance expires without an active observation", async () => {
  const other = "codex:other";
  wakeCompaction(other, 1);
  assert.equal(pendingCompaction("codex:unrelated"),false);
  await delay(5);
  assert.equal(pendingCompaction(other),false);
});
