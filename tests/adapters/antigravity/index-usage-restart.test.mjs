import test from "node:test";
import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { createIndexUsageSource } from "../../../gateway/adapters/antigravity/index-usage-source.mjs";
import { snapshotStamp } from "../../../gateway/adapters/antigravity/trajectory-source.mjs";
import { digest } from "../../../gateway/adapters/index-usage-pages.mjs";
import { localDate } from "../../../gateway/shared/usage-calendar.mjs";
import { gatewayIndexIngestor } from "../../../gateway/storage/gateway-index-ingestor.mjs";
import { indexedUsageReads } from "../../../gateway/storage/gateway-index/served-usage.mjs";

async function fixture(t) {
  const root = await mkdtemp(join(tmpdir(), "ag-index-restart-"));
  const config = { stateDir: root, antigravityBrain: join(root, "brain"),
    antigravityUsageSnapshot: join(root, "status.json"), usageTimeZone: timeZone };
  const source = () => createIndexUsageSource(config);
  await mkdir(join(root, "conversations"));
  const db = new DatabaseSync(join(root, "antigravity-usage-receipts.sqlite"));
  db.exec("CREATE TABLE receipts(id TEXT PRIMARY KEY,at_ms INTEGER,payload TEXT); " +
    "CREATE TABLE session_steps(session_id TEXT,receipt TEXT,payload TEXT,PRIMARY KEY(session_id,receipt))");
  t.after(async () => { db.close(); await rm(root, { recursive: true, force: true }); });
  const atMs = Date.now() - 5000;
  const file = join(root, "trajectory_usage_cache.json");
  await writeFile(file, JSON.stringify({ a: { steps: [{ stepIndex: 1, isComplete: true, createdAtMs: atMs, inputTokens: 3 }] } }));
  return { root, file, db, atMs, source, config };
}

const timeZone = "Asia/Shanghai";
async function sweep(source, cursor, previousPublicReceipts) {
  const changes = [];
  for (;;) {
    const page = await source.scan({ cursor, timeZone, limit: 1, previousPublicReceipts });
    changes.push(...page.changes);
    cursor = page.cursor;
    if (page.done) return { ...page, changes };
  }
}

test("a restarted Antigravity source keeps committed monitor receipts across eviction and picks up ledger edits", async t => {
  const { file, db, atMs, source, config } = await fixture(t);
  const key = JSON.stringify(["captured", 2, atMs]);
  const event = { agent: "antigravity", sessionId: "antigravity:captured", atMs, inputTokens: 4 };
  db.prepare("INSERT INTO receipts VALUES(?,?,?)").run(key, atMs, JSON.stringify(event));
  async function run() {
    const scanner = source();
    const ingestor = gatewayIndexIngestor(config, [scanner], { limit: 1 });
    try {
      for (let i = 0; i < 6; i++) if ((await ingestor.step(scanner)).done) return;
      assert.fail("Antigravity sweep did not finish");
    } finally { await ingestor.close(); }
  }
  const usage = indexedUsageReads(config);
  try {
    const day = localDate(atMs, timeZone);
    const hm = () => usage.heatmap("antigravity", day, day, timeZone, { inputBasis: "as_reported", coverage: "local_measurements" });
    const rc = () => usage.recapRange("antigravity", day, day, timeZone);

    await run();
    assert.equal(hm().points[0].inputTokens, 7);
    assert.equal(rc().events.reduce((sum, row) => sum + row.inputTokens, 0), 7);

    await run();
    assert.equal(hm().points[0].inputTokens, 7);

    await writeFile(file, "{}");
    db.prepare("UPDATE receipts SET payload=? WHERE id=?").run(JSON.stringify({ ...event, inputTokens: 10 }), key);
    await run();
    assert.equal(hm().points[0].inputTokens, 13);
    assert.equal(rc().events.reduce((sum, row) => sum + row.inputTokens, 0), 13);
    assert.equal(rc().events.reduce((sum, row) => sum + row.requests, 0), 2);
  } finally {
    usage.close();
  }
});

test("an Antigravity ledger read failure leaves the published heatmap available and recovers on restart", async t => {
  const { db, atMs, source, config } = await fixture(t);
  const key = JSON.stringify(["captured", 2, atMs]);
  const event = { agent: "antigravity", sessionId: "antigravity:captured", atMs, inputTokens: 4 };
  db.prepare("INSERT INTO receipts VALUES(?,?,?)").run(key, atMs, JSON.stringify(event));
  const write = db.prepare("UPDATE receipts SET payload=? WHERE id=?");
  const { stateDir } = config;
  async function run() {
    const scanner = source();
    const ingestor = gatewayIndexIngestor(config, [scanner], { limit: 1 });
    try {
      for (let i = 0; i < 3; i++) if ((await ingestor.step(scanner)).done) return;
      assert.fail("Antigravity did not complete the two-session sweep");
    } finally {
      await ingestor.close();
    }
  }
  await run();

  const file = join(stateDir, "gateway-index.sqlite");
  const index = new DatabaseSync(file, { readOnly: true });
  const usage = indexedUsageReads(config);
  try {
    const day = localDate(atMs, timeZone);
    const heatmap = () => usage.heatmap("antigravity", day, day, timeZone, { inputBasis: "as_reported" });
    const recap = () => usage.recapRange("antigravity", day, day, timeZone);
    const cursor = index.prepare("SELECT cursor_json FROM ingest_state WHERE platform='antigravity'");
    const before = cursor.get().cursor_json;
    assert.equal(heatmap().points[0].inputTokens, 7);

    write.run("{", key);
    await assert.rejects(run(), SyntaxError);
    assert.equal(heatmap().status, "stale");
    assert.equal(heatmap().points[0].inputTokens, 7);
    assert.equal(cursor.get().cursor_json, before);

    write.run(JSON.stringify({ ...event, inputTokens: 10 }), key);
    await run();
    assert.equal(heatmap().status, "available");
    assert.equal(heatmap().points[0].inputTokens, 13);
    assert.equal(recap().events.reduce((total, row) => total + row.inputTokens, 0), 13);
    const contribs = index.prepare("SELECT count(*) AS count FROM usage_contributions WHERE platform='antigravity' AND counted_request=1");
    assert.equal(contribs.get().count, 2);
    await run();
    assert.equal(heatmap().points[0].inputTokens, 13);
    assert.equal(contribs.get().count, 2);
  } finally {
    usage.close();
    index.close();
  }
});

test("historical turn metadata edits leave a large native trajectory closed while token corrections reopen it", async t => {
  const { root, db, atMs, source } = await fixture(t);
  const trajectory = join(root, "conversations", "z.db");
  const native = new DatabaseSync(trajectory);
  native.exec("CREATE TABLE trajectory_meta(cascade_id TEXT); INSERT INTO trajectory_meta VALUES('z'); " +
    "CREATE TABLE steps(idx INTEGER,step_type INTEGER,status INTEGER,metadata BLOB); CREATE TABLE gen_metadata(idx INTEGER,data BLOB)");
  native.close();
  const step = { status: "done", stepIndex: 3, createdAt: new Date(atMs).toISOString(), freshInputTokens: 5, turnIndex: 4 };
  db.prepare("INSERT INTO session_steps VALUES('z','key',?)").run(JSON.stringify(step));
  const first = await sweep(source());
  assert.equal(first.changes.find(c => c.source.sourceKey === "antigravity:z").events[0].inputTokens, 5);
  // Both restarted scans audit "a". Any access to "z" is therefore caused by the ledger edit.
  const cursor = { ...first.cursor, audit: 0 };
  const prepare = DatabaseSync.prototype.prepare;
  let reads = 0;
  t.mock.method(DatabaseSync.prototype, "prepare", function(...args) {
    if (this.location("main") === trajectory) reads++;
    return prepare.apply(this, args);
  });
  const beforeUpgrade = structuredClone(cursor);
  delete beforeUpgrade.publicInput;
  delete beforeUpgrade.agStepStampRevision;
  beforeUpgrade.scopes.z.stamp = digest([
    [snapshotStamp(await stat(trajectory)), "-"], undefined, undefined, [digest(JSON.stringify(step))]
  ]);
  const upgraded = await sweep(source(), beforeUpgrade);
  assert.equal(upgraded.changes.length, 0);
  assert.equal(reads, 0);

  const update = db.prepare("UPDATE session_steps SET payload=? WHERE session_id='z'");
  update.run(JSON.stringify({ ...step, turnIndex: 99, hasToolCalls: true }));
  const metadataOnly = await sweep(source(), cursor);
  assert.equal(metadataOnly.changes.length, 0);
  assert.equal(reads, 0);
  update.run(JSON.stringify({ ...step, freshInputTokens: 12 }));
  const corrected = await sweep(source(), cursor);
  assert.ok(reads > 0);
  assert.equal(corrected.changes[0].events[0].inputTokens, 12);
});

const varint = n => {
  const bytes = [];
  for (let rest = BigInt(n); ; rest >>= 7n) {
    bytes.push(Number(rest & 127n) | (rest > 127n ? 128 : 0));
    if (rest <= 127n) return Buffer.from(bytes);
  }
};
const num = (id, value) => Buffer.concat([varint(id * 8), varint(value)]);
const pbBytes = (id, value) => Buffer.concat([varint(id * 8 + 2), varint(value.length), value]);
function writeNativeTrajectory(file, id, entries) {
  const db = new DatabaseSync(file);
  db.exec("CREATE TABLE IF NOT EXISTS trajectory_meta(cascade_id TEXT); CREATE TABLE IF NOT EXISTS steps(idx INTEGER,step_type INTEGER,status INTEGER,metadata BLOB); CREATE TABLE IF NOT EXISTS gen_metadata(idx INTEGER,data BLOB)");
  if (!db.prepare("SELECT 1 FROM trajectory_meta LIMIT 1").get()) db.prepare("INSERT INTO trajectory_meta VALUES(?)").run(id);
  for (const { index, sec, input, cached = 0, output, displayName } of entries) {
    const meta = pbBytes(1, num(1, sec));
    db.prepare("INSERT INTO steps VALUES(?,15,3,?)").run(index, meta);
    const usage = pbBytes(4, Buffer.concat([num(2, input), num(3, output), ...(cached ? [num(5, cached)] : [])]));
    const chat = Buffer.concat([usage, ...(displayName ? [pbBytes(21, Buffer.from(displayName, "utf8"))] : [])]);
    db.prepare("INSERT INTO gen_metadata VALUES(?,?)").run(index, Buffer.concat([pbBytes(1, chat), num(2, index)]));
  }
  db.close();
}

test("evicting decoded native rows keeps historical usage during subsequent appends", async t => {
  const { root, source } = await fixture(t);
  const scanner = source();
  t.after(() => scanner.close());
  const sec = Math.floor(Date.now() / 1000) - 5;
  const first = join(root, "conversations", "first.db");
  writeNativeTrajectory(first, "first", [{ index: 1, sec, input: 17, output: 1 }]);
  const initial = await sweep(scanner);
  const base = initial.changes.find(c => c.source.sourceKey === "antigravity:first");
  assert.deepEqual(base.events.map(e => e.inputTokens), [17]);
  const big = join(root, "conversations", "big.db");
  writeNativeTrajectory(big, "big", []);
  const db = new DatabaseSync(big);
  db.exec("WITH RECURSIVE s(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM s WHERE i<65536)" +
    " INSERT INTO steps SELECT i,5,3,NULL FROM s");
  db.close();
  const full = await sweep(scanner, initial.cursor);
  writeNativeTrajectory(first, "first", [{ index: 2, sec: sec+1, input: 23, output: 2 }]);
  const appended = await sweep(scanner, full.cursor);
  const change = appended.changes.find(c => c.source.sourceKey === "antigravity:first");
  // A retained prefix must still be recognised after eviction. Losing the
  // first event would produce replace=true and erase the existing ledger.
  assert.equal(change.replace, false);
  assert.deepEqual(change.events.map(e => e.inputTokens), [23]);
});

test("native-only Antigravity trajectories land in heatmap and recap without usage-monitor and adopt conversation titles", async t => {
  const root = await mkdtemp(join(tmpdir(), "ag-native-only-"));
  await mkdir(join(root, "conversations"));
  const second = Math.floor(Date.now() / 1000) - 30;
  const trajFile = join(root, "conversations", "native-1.db");
  writeNativeTrajectory(trajFile, "native-1", [
    { index: 1, sec: second, input: 120, cached: 400, output: 15, displayName: "Gemini 4 Neon (high)" },
  ]);
  const summaries = new DatabaseSync(join(root, "conversation_summaries.db"));
  summaries.exec("CREATE TABLE conversation_summaries(conversation_id TEXT PRIMARY KEY, title TEXT)");
  summaries.prepare("INSERT INTO conversation_summaries VALUES(?,?)").run("native-1", "Native Summary Title");
  summaries.close();

  const config = { stateDir: root, usageTimeZone: timeZone, antigravityBrain: join(root, "brain"), antigravityUsageSnapshot: join(root, "missing", "status.json") };
  const scanner = createIndexUsageSource(config);
  const ingestor = gatewayIndexIngestor(config, [scanner], { limit: 4 });
  const usage = indexedUsageReads(config);
  t.after(async () => { usage.close(); await ingestor.close(); await rm(root, { recursive: true, force: true }); });

  const first = await ingestor.step(scanner);
  assert.equal(first.done, true);
  const day = localDate(second * 1000, timeZone);
  const hm = usage.heatmap("antigravity", day, day, timeZone, { inputBasis: "as_reported", coverage: "local_measurements" });
  const rc = usage.recapRange("antigravity", day, day, timeZone);
  assert.equal(hm.status, "available");
  assert.deepEqual(hm.points, [{ date: day, measuredRequests: 1, inputTokens: 120, cachedInputTokens: 400, outputTokens: 15 }]);
  assert.equal(rc.events.length, 1);
  assert.equal(rc.events[0].sessionTitle, "Native Summary Title");
  assert.equal(rc.events[0].model, "gemini-4-neon");
  assert.equal(rc.events[0].effort, "high");

  // Appending a second native step without any monitor file updates both heatmap and recap.
  writeNativeTrajectory(trajFile, "native-1", [
    { index: 2, sec: second + 5, input: 80, cached: 100, output: 10, displayName: "Gemini 4 Neon (high)" },
  ]);
  await ingestor.step(scanner);
  const hm2 = usage.heatmap("antigravity", day, day, timeZone, { inputBasis: "as_reported", coverage: "local_measurements" });
  const rc2 = usage.recapRange("antigravity", day, day, timeZone);
  assert.deepEqual(hm2.points, [{ date: day, measuredRequests: 2, inputTokens: 200, cachedInputTokens: 500, outputTokens: 25 }]);
  assert.equal(rc2.events[0].requests, 2);
});

test("upgrading a pre-fix index with stale monitor-only rollups backfills today and missing yesterday native contributions", async t => {
  const root = await mkdtemp(join(tmpdir(), "ag-upgrade-migration-"));
  await mkdir(join(root, "conversations"));
  const nowSec = Math.floor(Date.now() / 1000) - 60;
  const yesterdaySec = nowSec - 86_400;
  const today = localDate(nowSec * 1000, timeZone);
  const yesterday = localDate(yesterdaySec * 1000, timeZone);
  writeNativeTrajectory(join(root, "conversations", "sess-a.db"), "sess-a", [
    { index: 1, sec: yesterdaySec, input: 100, output: 10, displayName: "Gemini 4 Neon (high)" },
    { index: 2, sec: yesterdaySec + 10, input: 50, output: 5, displayName: "Gemini 4 Neon (high)" },
    { index: 3, sec: nowSec, input: 300, cached: 900, output: 30, displayName: "Gemini 4 Neon (xhigh)" },
  ]);
  await writeFile(join(root, "trajectory_usage_cache.json"), JSON.stringify({
    "sess-a": { title: "Session A", steps: [{ stepIndex: 1, isComplete: true, createdAtMs: yesterdaySec * 1000, responseModel: "gemini-4-neon", inputTokens: 100, outputTokens: 10 }] },
  }));

  const config = { stateDir: root, usageTimeZone: timeZone, antigravityBrain: join(root, "brain"), antigravityUsageSnapshot: join(root, "status.json") };
  // First ingest so usage_contributions & cursor_json contain all 3 steps (mimicking live .228).
  const initialScanner = createIndexUsageSource(config);
  const initialIngestor = gatewayIndexIngestor(config, [initialScanner], { limit: 4 });
  await initialIngestor.step(initialScanner);
  await initialIngestor.close();

  // Downgrade ingest_state + rollups to exact pre-fix .228 state: nativePoints=true, nativeBuckets=true,
  // yesterday truncated to step 1 (100/10), today completely missing from rollups, legacy ingest_public_receipts present.
  const indexDb = new DatabaseSync(join(root, "gateway-index.sqlite"));
  indexDb.prepare("DELETE FROM daily_platform_rollup WHERE platform='antigravity'").run();
  indexDb.prepare("DELETE FROM daily_rollup_buckets WHERE platform='antigravity'").run();
  indexDb.prepare(`INSERT INTO daily_platform_rollup(platform,date,time_zone,source_name,input_basis,coverage,measured_requests,input_tokens,output_tokens,revision,updated_at_ms)
    VALUES('antigravity',?,?,'antigravity','as_reported','source_days',1,100,10,'old',?)`).run(yesterday, timeZone, Date.now());
  indexDb.prepare(`INSERT INTO daily_rollup_buckets(platform,date,hour,model,effort_key,effort,session_key,session_title,project_hint,synthetic,measure_basis,requests,measured_requests,input_tokens,output_tokens,latest_at_ms,time_zone)
    VALUES('antigravity',?,0,'gemini-4-neon','','','antigravity:sess-a','Session A','',0,'as_reported',1,1,100,10,?,?)`).run(yesterday, yesterdaySec * 1000, timeZone);
  indexDb.prepare(`INSERT INTO ingest_public_receipts(platform,receipt_key,date,payload) VALUES('antigravity','["sess-a",1,1]',?,'{}')`).run(yesterday);
  indexDb.prepare("UPDATE ingest_state SET ready_json=? WHERE platform='antigravity'").run(JSON.stringify({
    heatmap: true, recap: true, context: false, from: yesterday, to: today,
    nativePoints: true, heatmapFrom: yesterday, heatmapTo: today,
    nativeBuckets: true, recapFrom: yesterday, recapTo: today,
  }));
  indexDb.close();

  // Upgrade run: zero source files changed, yet first sweep must adopt ledger ownership and backfill both days!
  const upgradedScanner = createIndexUsageSource(config);
  const upgradedIngestor = gatewayIndexIngestor(config, [upgradedScanner], { limit: 4 });
  const usage = indexedUsageReads(config);
  t.after(async () => { usage.close(); await upgradedIngestor.close(); await rm(root, { recursive: true, force: true }); });
  await upgradedIngestor.step(upgradedScanner);

  const hm = usage.heatmap("antigravity", yesterday, today, timeZone, { inputBasis: "as_reported", coverage: "local_measurements" });
  assert.deepEqual(hm.points, [
    { date: yesterday, measuredRequests: 2, inputTokens: 150, cachedInputTokens: 0, outputTokens: 15 },
    { date: today, measuredRequests: 1, inputTokens: 300, cachedInputTokens: 900, outputTokens: 30 },
  ]);
  const rcToday = usage.recapRange("antigravity", today, today, timeZone);
  assert.equal(rcToday.events.length, 1);
  assert.equal(rcToday.events[0].inputTokens, 300);
  const rcYest = usage.recapRange("antigravity", yesterday, yesterday, timeZone);
  assert.equal(rcYest.events.reduce((sum, row) => sum + row.requests, 0), 2);
  assert.equal(rcYest.events.reduce((sum, row) => sum + row.inputTokens, 0), 150);

  const verifyDb = new DatabaseSync(join(root, "gateway-index.sqlite"), { readOnly: true });
  try {
    const ready = JSON.parse(verifyDb.prepare("SELECT ready_json FROM ingest_state WHERE platform='antigravity'").get().ready_json);
    assert.equal(ready.nativePoints, undefined);
    assert.equal(ready.nativeBuckets, undefined);
    assert.equal(verifyDb.prepare("SELECT count(*) AS n FROM ingest_public_receipts WHERE platform='antigravity'").get().n, 0);
  } finally { verifyDb.close(); }

  // Subsequent idle sweep does not churn.
  const idle = await upgradedIngestor.step(upgradedScanner);
  assert.equal(idle.done, true);
  assert.equal(idle.changes, 0);
});

test("monitor projections keep quoted delimiters, packed sessions, and never accept a truncated file", async t=>{
  const {file,atMs,source}=await fixture(t);
  const scan=source();
  t.after(()=>scan.close());
  const title='nested , } { [ ] " \\ 雪';
  const steps=Array.from({length:48},(_,stepIndex)=>({stepIndex,createdAtMs:atMs+stepIndex,isComplete:true,inputTokens:7}));
  await writeFile(file,"\uFEFF "+JSON.stringify({a:{title,steps},b:{steps:steps.slice(0,1)}},null,2)+"\n");
  const first=await sweep(scan);
  const events=first.changes.flatMap(c=>c.events);
  assert.equal(events.length,49);
  assert.ok(events.some(e=>e.sessionTitle===title));
  await writeFile(file,JSON.stringify({a:{title,steps},b:{steps}}).slice(0,-3));
  const broken=await sweep(scan,first.cursor);
  assert.ok(!broken.changes.some(c=>c.events?.length));
});