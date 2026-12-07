import assert from "node:assert/strict";
import { randomBytes, randomUUID } from "node:crypto";
import { mkdtemp, readFile, rm, stat } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setImmediate } from "node:timers/promises";
import { gunzipSync } from "node:zlib";
import test from "node:test";
import { performanceReports } from "../../gateway/storage/performance-reports.mjs";
import { permitted, performanceReportsPath as path, requestLimit } from "../../gateway/contracts/mobile-routes.mjs";
import { fixture } from "../e2e/gateway/fixture.mjs";

const raw = await readFile(new URL("../fixtures/performance-report-v1.json", import.meta.url), "utf8");
const sample = JSON.parse(raw);
const encode = data => Buffer.from(JSON.stringify(data));
const max = 96 * 1024;

test("authenticated direct and mobile uploads preserve the original, reject conflicts, versions and oversized bodies", async t => {
  const f = await fixture(t);
  const post = (body, target=path) => f.fetcher(target, { method: "POST", headers: { "content-type": "application/json" }, body });
  assert.equal((await fetch(f.url()+path, { method:"POST", body:raw })).status, 401);
  assert.deepEqual(await (await post(raw.padEnd(max))).json(), { ok:true, reportId:sample.reportId, status:"stored" });
  assert.deepEqual(await (await post(JSON.stringify(sample), "/m/v1/json/app/performance/reports")).json(),
    { ok:true, reportId:sample.reportId, status:"alreadyStored" });
  const db = new DatabaseSync(join(f.root, "gateway", "diagnostics", "performance.sqlite"), { readOnly: true });
  try {
    const stored = db.prepare("SELECT raw_json FROM reports WHERE report_id=?").get(sample.reportId);
    assert.equal(gunzipSync(stored.raw_json).toString("utf8"), raw.padEnd(max));
  } finally { db.close(); }
  const conflict = await post(JSON.stringify({ ...sample, collectorVersion: "changed" }));
  assert.equal(conflict.status, 409);
  assert.equal((await conflict.json()).code, "REPORT_CONFLICT");
  const unsupported = await post('{"schemaVersion":2}');
  assert.equal(unsupported.status, 422);
  assert.deepEqual((await unsupported.json()).supportedVersions, [1]);
  assert.equal((await post(raw.padEnd(max+1))).status, 413);
  assert.equal((await post('{"schemaVersion":1}')).status, 400);
  assert.equal(permitted("POST",path), true);
  assert.equal(requestLimit("POST",path), max);
  for (const [method,suffix] of [["GET",""],["POST","/"],["POST","?x=y"],["DELETE",""]])
    assert.equal(permitted(method,path+suffix), false);
});

test("snapshot plus scene rows commit together; reopened writers replay the same report", async t => {
  const root = await mkdtemp(join(tmpdir(),"pocket-perf-"));
  const file = join(root,"diagnostics","performance.sqlite");
  let store = performanceReports(root, { enableCompression: true });
  t.after(async () => { store.close(); await rm(root,{force:true,recursive:true}); });
  assert.equal(store.accept(Buffer.from(raw))[1].status, "stored");
  store.close(); store=performanceReports(root);
  assert.equal(store.accept(encode(sample))[1].status, "alreadyStored");
  const db = new DatabaseSync(file);
  try {
    const snapshot = db.prepare("SELECT raw_json,typeof(raw_json) AS storage FROM reports").get();
    assert.equal(snapshot.storage, "blob");
    assert.ok(snapshot.raw_json.byteLength < Buffer.byteLength(raw));
    assert.equal(gunzipSync(snapshot.raw_json).toString("utf8"), raw);
    const scene=db.prepare("SELECT * FROM scene_stats").get();
    assert.deepEqual(JSON.parse(gunzipSync(scene.scene_json)), sample.scenes[0]);
    assert.equal(JSON.parse(gunzipSync(scene.stats_json))[0].maxFrameUs,54000);
    assert.deepEqual(JSON.parse(scene.actions_json), ["chat.scroll"]);
    db.exec("CREATE TRIGGER broken BEFORE INSERT ON scene_stats BEGIN SELECT RAISE(FAIL,'interrupted'); END");
    assert.throws(() => store.accept(encode({...sample,reportId:randomUUID()})), /interrupted/);
    assert.equal(db.prepare("SELECT count(*) AS n FROM reports").get().n,1);
    db.exec("DROP TRIGGER broken");
  } finally { db.close(); }
});

test("legacy text replays before maintenance and migrates without changing report bytes", async t => {
  const root = await mkdtemp(join(tmpdir(), "pocket-perf-legacy-"));
  const file = join(root, "diagnostics", "performance.sqlite");
  let store = performanceReports(root, { enableCompression: false });
  t.after(async () => { store.close(); await rm(root, { force: true, recursive: true }); });
  assert.equal(store.accept(Buffer.from(raw))[1].status, "stored");
  store.close();
  const db = new DatabaseSync(file);
  try {
    store = performanceReports(root, { enableCompression: true });
    assert.equal(store.accept(encode(sample))[1].status, "alreadyStored");
    assert.equal(store.accept(encode({ ...sample, collectorVersion: "changed" }))[0], 409);
    assert.equal(db.prepare("SELECT typeof(raw_json) AS storage FROM reports").get().storage, "text");
    await setImmediate();
    const snapshot = db.prepare("SELECT raw_json,typeof(raw_json) AS storage FROM reports").get();
    assert.equal(snapshot.storage, "blob");
    assert.equal(gunzipSync(snapshot.raw_json).toString("utf8"), raw);
    assert.equal(store.accept(encode(sample))[1].status, "alreadyStored");
    assert.equal(db.prepare("SELECT count(*) AS n FROM scene_stats").get().n, 1);
    store.close();
    store = performanceReports(root, { enableCompression: false });
    assert.equal(store.accept(encode(sample))[1].status, "alreadyStored");
    const newId = randomUUID();
    assert.equal(store.accept(encode({ ...sample, reportId: newId }))[1].status, "stored");
    assert.equal(db.prepare("SELECT typeof(raw_json) AS storage FROM reports WHERE report_id=?").get(newId).storage, "blob");
  } finally { db.close(); }
});

test("legacy migration yields between transactions and resumes after closing the store", async t => {
  const root = await mkdtemp(join(tmpdir(), "pocket-perf-legacy-batch-"));
  const file = join(root, "diagnostics", "performance.sqlite");
  let store = performanceReports(root, { enableCompression: true });
  t.after(async () => { store.close(); await rm(root, { force: true, recursive: true }); });
  const payloads = [raw, ...Array.from({ length: 8 }, () => JSON.stringify({ ...sample, reportId: randomUUID() }))];
  for (const payload of payloads) {
    assert.equal(store.accept(Buffer.from(payload))[1].status, "stored");
  }
  store.close();
  const db = new DatabaseSync(file);
  try {
    const update = db.prepare("UPDATE reports SET raw_json=? WHERE report_id=?");
    for (const payload of payloads.slice(0, -1)) update.run(payload, JSON.parse(payload).reportId);
    const lastId = JSON.parse(payloads.at(-1)).reportId;
    const legacy = db.prepare("SELECT scene_json,stats_json FROM scene_stats WHERE report_id=?").get(lastId);
    db.prepare("UPDATE scene_stats SET scene_json=?,stats_json=? WHERE report_id=?").run(
      gunzipSync(legacy.scene_json).toString("utf8"), gunzipSync(legacy.stats_json).toString("utf8"), lastId);
    const old = () => db.prepare(`SELECT count(DISTINCT report_id) AS n FROM reports JOIN scene_stats USING(report_id)
      WHERE typeof(raw_json)='text' OR typeof(scene_json)='text' OR typeof(stats_json)='text'`).get().n;
    store = performanceReports(root);
    await setImmediate();
    assert.equal(old(), 1);
    assert.equal(store.accept(Buffer.from(payloads.at(-1)))[1].status, "alreadyStored");
    store.close();
    await setImmediate();
    assert.equal(old(), 1);
    store = performanceReports(root);
    await setImmediate();
    assert.equal(old(), 0);
    assert.equal(db.prepare("SELECT count(*) AS n FROM reports").get().n, payloads.length);
    const migrated = db.prepare("SELECT scene_json,stats_json FROM scene_stats WHERE report_id=?").get(lastId);
    assert.deepEqual(gunzipSync(migrated.scene_json), gunzipSync(legacy.scene_json));
    assert.deepEqual(gunzipSync(migrated.stats_json), gunzipSync(legacy.stats_json));
  } finally { db.close(); }
});

test("retention removes oldest receipts and their scenes, keeping the SQLite file within budget",async t=>{
  const root=await mkdtemp(join(tmpdir(),"pocket-perf-retention-"));
  let now=1000;
  const maxBytes=160*1024;
  const store=performanceReports(root,{maxAgeMs:100,maxBytes,clock:()=>now,enableCompression:true});
  t.after(async()=>{store.close();await rm(root,{recursive:true,force:true});});
  function put() {
    const reportId=randomUUID();
    assert.equal(store.accept(encode({...sample,reportId,extra:randomBytes(36000).toString("base64")}))[1].status,"stored");
    return reportId;
  }
  const first=put(); now+=101; const second=put();
  const file=join(root,"diagnostics","performance.sqlite");
  const db=new DatabaseSync(file,{readOnly:true});
  try {
    const has=id=>!!db.prepare("SELECT 1 FROM reports WHERE report_id=?").get(id);
    assert.equal(has(first),false);
    assert.equal(has(second),true);
    let latest;
    for(let i=0;i<8;i++){now++;latest=put();}
    assert.equal(has(second),false);
    assert.equal(has(latest),true);
    assert.equal(db.prepare("SELECT count(*) AS n FROM scene_stats LEFT JOIN reports USING(report_id) WHERE raw_json IS NULL").get().n,0);
    assert.ok((await stat(file)).size<=maxBytes);
  } finally { db.close(); }
});
