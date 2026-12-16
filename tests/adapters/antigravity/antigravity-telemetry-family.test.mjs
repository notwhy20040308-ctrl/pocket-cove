import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { mkdtemp, rm, stat, utimes } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { readAgySqlite } from "../../../gateway/adapters/antigravity/sqlite-fallback.mjs";
import { antigravityTelemetry } from "../../../gateway/adapters/antigravity/telemetry.mjs";
import { createAntigravityUsage } from "../../../gateway/adapters/antigravity/usage.mjs";
import { sessionTelemetry } from "../../../gateway/application/session-telemetry.mjs";

const pack = (...values) => Buffer.concat(values);
function varint(n) {
  const out = [];
  for (; n >= 128; n = Math.floor(n / 128)) out.push(n % 128 + 128);
  return Buffer.from([...out, n]);
}
function field(tag, value) {
  if (typeof value === "number") return pack(varint(tag * 8), varint(value));
  const body = Buffer.from(value);
  return pack(varint(tag * 8 + 2), varint(body.length), body);
}

test("observed model reads a linked native tail without rebuilding the ledger; rewind still uses the active branch", async t => {
  const root = await mkdtemp(join(tmpdir(), "agy-model-tail-"));
  const path = join(root, "trajectory.db");
  const db = new DatabaseSync(path);
  t.after(async () => { db.close(); await rm(root, { recursive:true, force:true }); });
  db.exec("CREATE TABLE trajectory_meta(cascade_id); INSERT INTO trajectory_meta VALUES('root'); CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type,status,metadata); CREATE TABLE gen_metadata(idx INTEGER PRIMARY KEY,data)");
  const add = db.prepare("INSERT INTO steps VALUES(?,15,3,?)");
  const gen = db.prepare("INSERT INTO gen_metadata VALUES(?,?)");
  for (const n of [1,2]) {
    add.run(n,field(20,pack(field(2,n),field(3,10+n),field(4,"root"))));
    gen.run(10+n,pack(field(1,pack(field(4,field(2,7)),field(19,"model-"+n),field(21,"Model High"))),field(2,n)));
  }
  let writes = 0;
  const read = antigravityTelemetry({}, { read:async()=>undefined, resolveNative:async()=>path,
    nativeStats:async()=>[await stat(path)] }, undefined, undefined, undefined, undefined,
    { observeSessionSteps(_id, steps) { writes++; return steps; } });
  const platform = {id:"antigravity",telemetry:{supported:true,supportsMainOnly:true,read}};
  const telemetry = sessionTelemetry({ parse:()=>({platform,id:"root"}) });
  const last = await telemetry.readObservedModel("antigravity:root");
  assert.equal(last.actualModelId, "model-2");
  assert.equal(last.thinkingEffort, "high");
  assert.equal(writes, 0);
  const full = await read("root",{mainOnly:true});
  assert.equal(full.calls.total, 2);
  assert.equal(writes, 1);
  db.exec("DELETE FROM gen_metadata WHERE idx=12");
  assert.equal((await telemetry.readObservedModel("antigravity:root")).actualModelId, "model-1");
});

test("native page reuse follows old-row edits, appends and the latest context breakdown", async t => {
  const root = await mkdtemp(join(tmpdir(), "agy-pages-"));
  const path = join(root, "trajectory.db");
  const db = new DatabaseSync(path);
  t.after(async () => { db.close(); await rm(root, { recursive:true, force:true }); });
  db.exec("CREATE TABLE trajectory_meta(cascade_id); INSERT INTO trajectory_meta VALUES('root'); CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type,status,metadata); CREATE TABLE gen_metadata(idx INTEGER PRIMARY KEY,data)");
  const append = n => {
    db.prepare("INSERT INTO steps VALUES(?,15,3,?)").run(n,field(20,pack(field(2,n),field(3,n),field(4,"root"))));
    const breakdown = field(1,pack(field(2,7),field(4,n)));
    const report = field(9,field(10,field(3,breakdown)));
    db.prepare("INSERT INTO gen_metadata VALUES(?,?)").run(n,pack(field(1,pack(field(4,field(2,7)),report)),field(2,n)));
  };
  db.exec("BEGIN");
  for (let i=1;i<=600;i++) append(i);
  db.exec("COMMIT");
  const pages = {};
  const initial = await readAgySqlite(path,"root",undefined,pages);
  assert.equal(initial.steps.at(-1).contextBreakdown.messagesTokens,600);
  assert.ok(pages.steps?.length > 1);
  const retained = pages.steps[1];
  db.exec("UPDATE steps SET status=4 WHERE idx=2");
  append(601);
  const updated = await readAgySqlite(path,"root",undefined,pages);
  assert.equal(pages.steps[1],retained);
  assert.deepEqual(updated,await readAgySqlite(path,"root"));
  assert.equal(updated.steps[1].status,"error");
  assert.equal(updated.steps.at(-1).contextBreakdown.messagesTokens,601);
  db.exec("DELETE FROM gen_metadata WHERE idx>400");
  assert.deepEqual(await readAgySqlite(path,"root",undefined,pages),await readAgySqlite(path,"root"));
});

test("SQLite distinguishes applied checkpoints from failed and unrelated steps, and keeps embedded provider counts", async () => {
  const root = await mkdtemp(join(tmpdir(), "agy-checkpoint-"));
  const path = join(root, "trajectory.db");
  const db = new DatabaseSync(path);
  db.exec("CREATE TABLE trajectory_meta(cascade_id); INSERT INTO trajectory_meta VALUES('root'); CREATE TABLE steps(idx,step_type,status,metadata); CREATE TABLE gen_metadata(idx,data)");
  const add = db.prepare("INSERT INTO steps VALUES(?,?,?,?)");
  const gen = db.prepare("INSERT INTO gen_metadata VALUES(?,?)");
  const usage = pack(field(2,8),field(3,19),field(5,200),field(9,2),field(10,17));
  const meta = (n,origin="root") => pack(field(1,field(1,1800000000+n)),field(20,pack(field(2,n),field(4,origin))));
  add.run(1,15,3,meta(1));
  gen.run(1,pack(field(1,field(4,usage)),field(2,1)));
  add.run(2,23,5,pack(meta(2),field(9,usage)));
  // Its generator references the prompt history, so it must not create a second chat call.
  gen.run(2,pack(field(1,field(4,usage)),field(2,1)));
  add.run(3,23,3,meta(3));
  add.run(4,23,4,meta(4));
  add.run(5,23,3,pack(meta(5,"external"),field(9,usage)));
  add.run(6,23,5,meta(6));
  db.close();
  const view = await readAgySqlite(path,"root");
  assert.equal(view.compactionCount,2);
  assert.equal(view.lastCompactedAt,1800000003000);
  assert.deepEqual(view.steps.map(({stepIndex,isCompactionStep,outputTokens})=>[stepIndex,isCompactionStep,outputTokens]),
    [[1,false,19],[2,true,19]]);
  assert.equal(view.steps[1].responseTokens,17);
});

const row = (stepIndex,inputTokens,cached,outputTokens,window,minutes=0) => ({stepIndex,isComplete:true,inputTokens,
  cacheReadTokens:cached,outputTokens,reportedContextLimitTokens:window,createdAt:1800000000000+minutes*60000});
const family = parent => ({family:{sessionKind:"subagent",parentSessionId:"antigravity:"+parent}});
function service(entries, families) {
  const read = antigravityTelemetry({}, { telemetryFile:"snapshot", read:async()=>({entries,info:{mtimeMs:1}}),
    nativeStats:async()=>[] }, undefined, () => families);
  const platform = {id:"antigravity",telemetry:{supported:true,read},session:{}};
  return sessionTelemetry({parse:()=>({platform,id:"root"})});
}
const id = "antigravity:root";

test("large native telemetry shares in-flight projection, persists receipts and invalidates on update", async t => {
  const dir = await mkdtemp(join(tmpdir(), "agy-projection-"));
  const path = join(dir, "root.db");
  const db = new DatabaseSync(path);
  const config = { stateDir: dir };
  const source = {
    read: async () => undefined,
    nativeStats: async () => [await stat(path)],
    resolveNative: async () => { resolutions++; return path; },
  };
  let resolutions = 0;
  const usage = createAntigravityUsage(config, source);
  const catalog = async () => ({ version: "1", labels: new Map([["raw", "Native high"]]) });
  const read = antigravityTelemetry(config, source, undefined, undefined, undefined, catalog, usage);
  t.after(async () => {
    read.close();
    usage.close();
    db.close();
    await rm(dir, { recursive: true, force: true, maxRetries: 3 });
  });
  db.exec("CREATE TABLE trajectory_meta(cascade_id); INSERT INTO trajectory_meta VALUES('root');" +
    "CREATE TABLE steps(idx,step_type,status,metadata); CREATE TABLE gen_metadata(idx,data);" +
    "CREATE TABLE padding(data); INSERT INTO padding VALUES(zeroblob(8388608))");
  const append = n => {
    db.prepare("INSERT INTO steps VALUES(?,15,3,?)").run(n, field(1,field(1,1800000000+n)));
    const report = pack(field(3,"raw"), field(4,pack(field(2,128),field(3,17),field(5,0))));
    db.prepare("INSERT INTO gen_metadata VALUES(?,?)").run(n,pack(field(1,report),field(2,n)));
  };
  append(1);
  const [a,b] = await Promise.all([read("root"), read("root")]);
  assert.equal(resolutions, 1);
  assert.deepEqual(a.steps(2), b.steps(2));
  assert.equal(a.latest.modelLabel, "Native high");
  assert.equal(a.latest.promptTokens, 128);
  append(2);
  const now = new Date(Date.now() + 2000);
  await utimes(path, now, now);
  const fresh = await read("root");
  assert.equal(fresh.calls.total, 2);
  assert.equal(resolutions, 2);
  const receipts = new DatabaseSync(join(dir,"antigravity-usage-receipts.sqlite"), { readOnly:true });
  try { assert.equal(receipts.prepare("SELECT count(*) n FROM session_steps").get().n, 2); }
  finally { receipts.close(); }
});
const options = (agentScope="all",overrides={}) => ({include:["overview","agents","steps","models"],agentScope,limit:20,...overrides});

test("family totals, agent scopes and stable step cursor preserve the main context window", async t => {
  const entries = {
    root:{steps:[row(1,20,80,30,2000),{...row(2,5,700,24,2000,1),isCompactionStep:true,isComplete:false,responseTokens:22},
      row(3,50,50,20,2000,2)],subagentRefs:[{cascadeId:"child",role:"研究员"},{cascadeId:"unrelated"}]},
    child:{steps:[row(1,400,400,300,1000,3)]},
    nested:{steps:[row(1,600,300,200,3000,4)]},
    unrelated:{steps:[row(1,900,900,900,3000,5)]},
  };
  const telemetry=service(entries,new Map([["child",family("root")],["nested",family("child")],["unrelated",family("other")]]));
  t.after(()=>telemetry.close());
  const context=await telemetry.readL1(id);
  assert.deepEqual([context.contextWindowTokens,context.occupiedTokens,context.usedPercent,context.compactionCount,
    context.availability.subagents],[2000,120,6,1,"available"]);
  assert.deepEqual(context.calls,{total:5,main:3,subagent:2,compaction:1});
  const all=await telemetry.readL2(id,options("all",{limit:1}));
  assert.equal(all.overview.totals.output,574);
  assert.equal(all.overview.usedPercent,6);
  assert.deepEqual(all.agents.map(a=>[a.agentId,a.callCount]),[["main",3],["child",1],["nested",1]]);
  assert.equal(all.agents[1].shortLabel,"研究员");
  assert.equal(all.stepsPage.items[0].agentId,"nested");
  const next=await telemetry.readL2(id,options("all",{beforeStep:all.stepsPage.nextBeforeStep,limit:1}));
  assert.equal(next.stepsPage.items[0].agentId,"child");
  const primary=await telemetry.readL2(id,options("main"));
  assert.deepEqual(primary.overview.calls,{total:3,main:3,subagent:0,compaction:1});
  assert.equal(primary.rangeSummaries.all.callCount,3);
  assert.equal(primary.stepsPage.totalCount,3);
});

test("the compact relay envelope keeps the overview and per-agent totals with a large family", async t => {
  const entries={root:{steps:[row(1,28,44,32,2000)],subagentRefs:[]}};
  const families=new Map();
  for(let i=0;i<150;i++) {
    const child="agent-fixture-"+String(i).padStart(30,"0");
    families.set(child,family("root"));
    entries[child]={steps:[row(2,200,400,800,5000)],wasRunning:false};
  }
  const telemetry=service(entries,families);
  t.after(()=>telemetry.close());
  const result=await telemetry.readL2(id,options("all",{compact:true}));
  assert.equal(result.overview.calls.total,151);
  assert.equal(result.agentsTotalCount??result.agents.length,151);
  assert.ok(result.agents.length>100&&Buffer.byteLength(JSON.stringify(result))<24000);
  assert.equal(result.agents[1].outputTokens,800);
});

test("unrelated usage monitor rewrites do not reread the same native trajectory", async t => {
  const dir = await mkdtemp(join(tmpdir(), "agy-unchanged-native-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const path = join(dir, "trajectory.db");
  const db = new DatabaseSync(path);
  db.exec("CREATE TABLE trajectory_meta(cascade_id); INSERT INTO trajectory_meta VALUES('root');"
    + "CREATE TABLE steps(idx,step_type,status,metadata); CREATE TABLE gen_metadata(idx,data)");
  const add = db.prepare("INSERT INTO steps VALUES(?,?,?,?)");
  const usage = pack(field(2,8),field(3,19),field(5,200),field(9,2),field(10,17));
  add.run(1,15,3,pack(field(1,field(1,1800000000)),field(9,usage)));
  db.close();
  let snapshotVersion = 0, nativeReads = 0;
  const read = antigravityTelemetry({}, {
    telemetryFile: "snapshot",
    read: async () => ({ entries: { root: { steps: [row(1,8,200,19,1000)] } }, info: { mtimeMs: ++snapshotVersion } }),
    nativeStats: async () => [await stat(path)],
    resolveNative: () => { nativeReads++; return path; },
  });
  for (let i = 0; i < 3; i++) assert.equal((await read("root")).source, "antigravity.sqlite");
  assert.equal(nativeReads, 1);
  await utimes(path, 1800001000, 1800001000);
  assert.equal((await read("root")).source, "antigravity.sqlite");
  assert.equal(nativeReads, 2);
});
