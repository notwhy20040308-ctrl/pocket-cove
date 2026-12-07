import test from "node:test";
import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { createIndexUsageSource as codex } from "../../gateway/adapters/codex/index-usage-source.mjs";
import { createIndexUsageSource as ag } from "../../gateway/adapters/antigravity/index-usage-source.mjs";
import { createAntigravityUsage } from "../../gateway/adapters/antigravity/usage.mjs";
import { readAgySqlite } from "../../gateway/adapters/antigravity/sqlite-fallback.mjs";
import { rolloutIdentity } from "../../gateway/adapters/codex/rollout-source.mjs";
import { parserVersion, telemetryRevision } from "../../gateway/adapters/codex/telemetry-records.mjs";
import { openGatewayIndexWriter, openGatewayIndexReader } from "../../gateway/storage/gateway-index.mjs";
import { localDate } from "../../gateway/shared/usage-calendar.mjs";
import { sha } from "../../gateway/shared/common.mjs";

const zone = "Asia/Shanghai";
async function fixture() {
  return mkdtemp(join(tmpdir(), "gw-source-"));
}

async function scan(source, cursor, limit = 1, extra = {}) {
  const changes = [];
  for (let i = 0; i < 100; i++) {
    const result = await source.scan({ cursor, limit, timeZone: zone, ...extra });
    changes.push(...result.changes);
    cursor = JSON.parse(JSON.stringify(result.cursor));
    if (result.done) return { ...result, cursor, changes };
  }
  throw Error("scan did not finish");
}

test("Codex retains retired actuals, excludes anonymous snapshots from charges and reconciles edits and deletes", async t => {
  const root = await fixture(), home = join(root, "home"), raw = join(home, "sessions");
  await mkdir(raw, { recursive: true });
  const rollout = join(raw, "main.jsonl");
  await writeFile(rollout, "{}\n");
  const info = await stat(rollout);
  const store = new DatabaseSync(join(home, "state_5.sqlite"));
  store.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,rollout_path TEXT,title TEXT)");
  store.prepare("INSERT INTO threads VALUES(?,?,?)").run("main", rollout, "Native title");
  store.close();
  const db = new DatabaseSync(join(root, "session-telemetry-v" + parserVersion + ".sqlite"));
  t.after(() => db.close());
  db.exec("CREATE TABLE codex_steps(session_id TEXT,seq INTEGER,response_id TEXT,turn_id TEXT,payload TEXT,PRIMARY KEY(session_id,response_id));"
    + "CREATE TABLE codex_cursors(session_id TEXT PRIMARY KEY,file_identity TEXT,byte_offset INTEGER,sampled_size INTEGER,state_json TEXT)");
  db.prepare("INSERT INTO codex_cursors VALUES(?,?,?,?,?)").run("main", rolloutIdentity(info), info.size, info.size,
    JSON.stringify({ version: parserVersion, revision: telemetryRevision, source: { mtimeMs: info.mtimeMs },
      window: 100, latest: { promptTokens: 17 }, retiredTurns: ["old"] }));
  const insert = (id, turn, seq, payload) => db.prepare("INSERT OR REPLACE INTO codex_steps VALUES(?,?,?,?,?)").run(
    "main", seq, id, turn, JSON.stringify({ createdAt: new Date(1700000000000 + seq).toISOString(), ...payload }));
  insert("old", "old", 1, { promptTokens: 11, outputTokens: 0 });
  insert("active", "current", 2, { promptTokens: 17, cachedInputTokens: 0, outputTokens: 3 });
  insert("observation", "observed", 3, { usageBasis: "token_count", promptTokens: 21 });
  const source = codex({ codexHome: home, indexSourceStateDir: root });
  t.after(() => source.close());
  t.after(() => rm(root, { recursive: true, force: true }));
  const first = await scan(source);
  const change = first.changes[0];
  assert.equal(change.events.length, 3);
  assert.deepEqual(change.events.map(e => [e.visibleInBranch, e.billableCall]), [[false,true],[true,true],[true,false]]);
  assert.equal(change.events[0].cachedInputTokens, undefined);
  assert.equal(change.events[1].cachedInputTokens, 0);
  const config = { stateDir: join(root, "index") };
  const writer = openGatewayIndexWriter(config), reader = openGatewayIndexReader(config);
  try {
    writer.apply({ ...change.source, generation: 1 }, { ...change, progress: {sequence: 1} });
    const summary = reader.summary("codex:main");
    assert.equal(summary.total_calls, 2);
    assert.equal(summary.total_prompt, 28);
    assert.equal(summary.window_tokens, 100);
  } finally { reader.close(); writer.close(); }
  insert("next", "next", 4, { outputTokens: 5 });
  const append = await scan(source, first.cursor);
  assert.equal(append.changes[0].replace, false);
  assert.deepEqual(append.changes[0].events.map(e => e.outputTokens), [5]);
  insert("active", "current", 2, { promptTokens: 9, outputTokens: 4 });
  db.prepare("DELETE FROM codex_steps WHERE response_id=?").run("observation");
  const correction = await scan(source, append.cursor);
  assert.equal(correction.changes[0].replace, true);
  assert.deepEqual(correction.changes[0].events.map(e => e.inputTokens), [11, 9, undefined]);
  assert.equal((await scan(source, correction.cursor)).changes.length, 0);
});

const varint = n => {
  const bytes = [];
  for (let rest = BigInt(n); ; rest >>= 7n) {
    bytes.push(Number(rest & 127n) | (rest > 127n ? 128 : 0));
    if (rest <= 127n) return Buffer.from(bytes);
  }
};
const num = (id, value) => Buffer.concat([varint(id * 8), varint(value)]);
const bytes = (id, value) => Buffer.concat([varint(id * 8 + 2), varint(value.length), value]);
function native(file, id, timestamp, size = 2) {
  const db = new DatabaseSync(file);
  db.exec("CREATE TABLE trajectory_meta(cascade_id TEXT); CREATE TABLE steps(idx INTEGER,step_type INTEGER,status INTEGER,metadata BLOB);CREATE TABLE gen_metadata(idx INTEGER,data BLOB)");
  db.prepare("INSERT INTO trajectory_meta VALUES(?)").run(id);
  for (let index=1; index<=size; index++) {
    const meta = bytes(1, num(1, timestamp + index));
    db.prepare("INSERT INTO steps VALUES(?,15,3,?)").run(index, meta);
    const usage = bytes(4, Buffer.concat([num(2, index * 10), num(3, index)]));
    db.prepare("INSERT INTO gen_metadata VALUES(?,?)").run(index, Buffer.concat([bytes(1, usage), num(2, index)]));
  }
  db.close();
}

test("Antigravity merges the same native and monitor receipt once, preserving the exact public monitor heatmap and recap", async t => {
  const root = await fixture();
  const conversations = join(root, "conversations"), second = Math.floor(Date.now() / 1000) - 10;
  await mkdir(conversations);
  native(join(conversations, "traj.db"), "traj", second);
  const config = { stateDir: root, antigravityBrain: join(root, "brain"), antigravityUsageSnapshot: join(root, "status.json") };
  const snapshot = join(root, "trajectory_usage_cache.json");
  const entry = { title: "real title", steps: [{ stepIndex: 1, isComplete: true, createdAtMs: (second + 1) * 1000,
    responseModel: "Gemini", inputTokens: 10, cacheReadTokens: 0, outputTokens: 1 }] };
  await writeFile(snapshot, JSON.stringify({ traj:entry }));
  const legacyDir = join(root, "reference");
  await mkdir(legacyDir);
  const legacy = createAntigravityUsage({...config, stateDir: legacyDir});
  t.after(() => legacy.close());
  t.after(() => rm(root, { recursive: true, force: true }));
  const source = ag(config), first = await scan(source);
  assert.equal(first.changes[0].events.length, 2);
  assert.deepEqual(first.changes[0].events.map(e => e.inputTokens), [10,20]);
  assert.deepEqual(first.changes[0].events.map(e => e.visibleInBranch), [true,true]);
  assert.equal(first.ready.recap, true);
  const {from,to} = first.heatmapSnapshot;
  const reference = await legacy.readHeatmap(from, to, {localDate: ms => localDate(ms, zone)});
  assert.deepEqual(first.heatmapSnapshot.points, reference.points);
  assert.deepEqual(first.recapSnapshot.events, await legacy.readRecapEvents(from,to,zone));
  const idle = await scan(source, first.cursor);
  assert.equal(idle.changes.length, 0);
  assert.equal(idle.heatmapSnapshot, undefined);
  assert.equal(idle.recapSnapshot, undefined);
  entry.steps[0].outputTokens = 4;
  await writeFile(snapshot, JSON.stringify({ traj:entry }));
  const corrected = await scan(source, idle.cursor);
  assert.equal(corrected.heatmapSnapshot.points[0].outputTokens, 4);
  assert.equal(corrected.recapSnapshot.events[0].outputTokens, 4);
  entry.steps[0].outputTokens = 5;
  await writeFile(snapshot, JSON.stringify({ traj:entry }));
  const next = await scan(source,corrected.cursor,1,{previousPublicReceipts:() => assert.fail("reread a committed warm snapshot")});
  assert.equal(next.heatmapSnapshot.points[0].outputTokens,5);
  let reads = 0;
  const replay = await scan(source,corrected.cursor,1,{previousPublicReceipts:() => {
    reads++; return corrected.recapSnapshot.receipts;
  }});
  assert.equal(reads,1);
  assert.deepEqual(replay.recapSnapshot,next.recapSnapshot);
});

test("unconfigured platform supplies no source", () => {
  assert.equal(codex({}), undefined);
  assert.equal(ag({}), undefined);
});

test("Codex manager and desktop ledgers with matching native IDs retain their separate public session keys", async t => {
  const root = await fixture();
  const managed = join(root,"managed"), desktop = join(root,"desktop");
  const prefix = "managed-" + sha(process.platform === "win32" ? managed.toLowerCase() : managed).slice(0,12);
  for (const [home,dir] of [[desktop,root],[managed,join(root,prefix)]]) {
    await mkdir(home,{recursive:true});
    await mkdir(dir,{recursive:true});
    const threads = new DatabaseSync(join(home,"state_5.sqlite"));
    threads.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,rollout_path TEXT); INSERT INTO threads VALUES('local',NULL)");
    threads.close();
    const records = new DatabaseSync(join(dir,"session-telemetry-v"+parserVersion+".sqlite"));
    records.exec("CREATE TABLE codex_steps(session_id TEXT,seq INTEGER,response_id TEXT,turn_id TEXT,payload TEXT, PRIMARY KEY(session_id,response_id));"
      + "CREATE TABLE codex_cursors(session_id TEXT,file_identity TEXT,byte_offset INTEGER,sampled_size INTEGER,state_json TEXT)");
    records.prepare("INSERT INTO codex_steps VALUES('local',1,'call','turn',?)").run(JSON.stringify({
      createdAt:"2026-10-10T00:00:00Z",promptTokens:12,outputTokens:3
    }));
    records.close();
  }
  const source = codex({codexHome:desktop,codexManagedHome:managed,indexSourceStateDir:root});
  t.after(() => source.close());
  t.after(() => rm(root,{recursive:true,force:true}));
  const view = await scan(source);
  assert.deepEqual(view.changes.map(c=>c.events[0].sessionId),["codex:local","codex:"+prefix+"-local"]);
  assert.equal(new Set(view.changes.map(c=>c.events[0].key)).size,2);
  assert.equal(view.ready.heatmap,false);
});

test("a monitor eviction survives restart and an unchanged captured row cannot overwrite a newer observation", async t => {
  const root = await fixture();
  const config = { stateDir: root, antigravityUsageSnapshot: join(root,"snapshot.json") };
  const file = join(root,"trajectory_usage_cache.json");
  const db = new DatabaseSync(join(root,"antigravity-usage-receipts.sqlite"));
  t.after(() => db.close());
  t.after(() => rm(root,{recursive:true,force:true}));
  db.exec("CREATE TABLE receipts(id TEXT PRIMARY KEY,at_ms INTEGER,payload TEXT); CREATE TABLE session_steps(session_id TEXT,receipt TEXT,payload TEXT,PRIMARY KEY(session_id,receipt))");
  const atMs = Date.now() - 5000;
  const key = JSON.stringify(["traj", 1, atMs]);
  const captured = { agent:"antigravity",sessionId:"antigravity:traj",sessionTitle:"Prior",atMs,effort:"high",inputTokens:10 };
  db.prepare("INSERT INTO receipts VALUES(?,?,?)").run(key,atMs,JSON.stringify(captured));
  await writeFile(file,JSON.stringify({traj:{steps:[{stepIndex:1,createdAtMs:atMs,isComplete:true,inputTokens:20},
    {stepIndex:2,createdAtMs:atMs+1,isComplete:true,inputTokens:7}]}}));
  const first=await scan(ag(config));
  assert.equal(first.recapSnapshot.events[0].effort,undefined);
  assert.deepEqual(first.recapSnapshot.events.map(row=>row.inputTokens).sort((a,b)=>a-b),[7,20]);
  const previousPublicReceipts = () => first.recapSnapshot.receipts;
  await writeFile(file,"{}");
  const evicted=await scan(ag(config),first.cursor,1,{previousPublicReceipts});
  assert.equal(evicted.ready.heatmap,true);
  assert.equal(evicted.heatmapSnapshot,undefined);
  assert.equal(evicted.changes[0].retainBilled,true);
  db.prepare("UPDATE receipts SET payload=? WHERE id=?").run(JSON.stringify({...captured,inputTokens:11}),key);
  const corrected=await scan(ag(config),evicted.cursor,1,{previousPublicReceipts});
  assert.equal(corrected.heatmapSnapshot.points[0].inputTokens,18);
  db.prepare("DELETE FROM receipts WHERE id=?").run(key);
  const removed=await scan(ag(config),corrected.cursor,1,{previousPublicReceipts:()=>corrected.recapSnapshot.receipts});
  assert.equal(removed.recapSnapshot.events.length,1);
  assert.equal(removed.heatmapSnapshot.points[0].inputTokens,7);
});

test("Antigravity native tail and rotating verification converge after append, an old generation edit, and deletion", async t => {
  const root = await fixture();
  const file = join(root,"trajectory.db");
  native(file,"trajectory",1700000000,100);
  const cache = {};
  assert.equal((await readAgySqlite(file,"trajectory",cache)).steps.length,100);
  const db = new DatabaseSync(file);
  t.after(() => db.close());
  t.after(() => rm(root,{recursive:true,force:true}));
  db.prepare("DELETE FROM gen_metadata WHERE idx=31").run();
  db.prepare("UPDATE gen_metadata SET data=? WHERE idx=47").run(Buffer.concat([
    bytes(1,bytes(4,num(3,123))),num(2,47)]));
  db.prepare("INSERT INTO steps VALUES(101,15,3,?)").run(bytes(1,num(1,1700000101)));
  db.prepare("INSERT INTO gen_metadata VALUES(101,?)").run(Buffer.concat([
    bytes(1,bytes(4,num(3,44))),num(2,101)]));
  let view = await readAgySqlite(file,"trajectory",cache);
  assert.equal(view.steps.at(-1).outputTokens,44);
  for (let i=0;i<8;i++) view=await readAgySqlite(file,"trajectory",cache);
  assert.equal(view.steps.find(step=>step.rowId===31),undefined);
  assert.equal(view.steps.find(step=>step.rowId===47).outputTokens,123);
  assert.deepEqual(view.steps, (await readAgySqlite(file,"trajectory")).steps);
});

test("a late captured correction outside the first verification page is found while its database stays idle", async t => {
  const root = await fixture();
  const db = new DatabaseSync(join(root,"antigravity-usage-receipts.sqlite"));
  t.after(() => db.close());
  t.after(() => rm(root,{recursive:true,force:true}));
  db.exec("CREATE TABLE receipts(id TEXT PRIMARY KEY,at_ms INTEGER,payload TEXT); CREATE TABLE session_steps(session_id TEXT,receipt TEXT,payload TEXT,PRIMARY KEY(session_id,receipt)); BEGIN");
  const atMs = Date.now()-2000, key = i => JSON.stringify(["one",i,atMs]);
  const put = db.prepare("INSERT INTO receipts VALUES(?,?,?)");
  const event = {agent:"antigravity",sessionId:"antigravity:one",atMs,inputTokens:1};
  for(let i=0;i<520;i++) put.run(key(i),atMs,JSON.stringify(event));
  db.exec("COMMIT");
  const source = ag({stateDir:root,antigravityUsageSnapshot:join(root,"source.json")});
  const initial = await scan(source);
  assert.equal(initial.heatmapSnapshot.points[0].inputTokens,520);
  db.prepare("UPDATE receipts SET payload=? WHERE id=?").run(JSON.stringify({...event,inputTokens:9}),key(519));
  const firstPage = await scan(source,initial.cursor);
  assert.equal(firstPage.heatmapSnapshot,undefined);
  const nextPage = await scan(source,firstPage.cursor);
  assert.equal(nextPage.heatmapSnapshot.points[0].inputTokens,528);
});
