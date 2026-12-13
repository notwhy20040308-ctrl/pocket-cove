import test from "node:test";
import { writeDayTotal } from "../../gateway/storage/gateway-index/projections.mjs";
import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openGatewayIndexReader,openGatewayIndexWriter } from "../../gateway/storage/gateway-index.mjs";
import { antigravityUsageKey,codexUsageKey,usageIdentityKey } from "../../gateway/adapters/usage-identities.mjs";
import { buildDailySnapshot, buildRollupSnapshot, publicSnapshot } from "../../gateway/recap/aggregate.mjs";

const source = {platform:"codex",sourceKey:"S",generation:1,timeZone:"UTC",basis:"includes_cache_read",fileIdentity:"file-1"};
const catalog = new Map([["codex",{label:"Codex",inputBasis:source.basis}]]);
const at = Date.parse("2026-11-30T08:00:00Z");
const date = "2026-11-30";
const point = (id,n,extra={}) => ({key:codexUsageKey("s",id),sessionId:"s",sessionTitle:"First",inputTokens:n,
  atMs:at,model:"m",effort:"high",...extra});
const progress = sequence => ({sequence,primary:sequence,secondary:0});
function setup(t) {
  const root = process.env.AGENT_POCKET_EVIDENCE || tmpdir();
  mkdirSync(root,{recursive:true});
  const config={stateDir:mkdtempSync(join(root,"index-b0-"))};
  const h={config,w:openGatewayIndexWriter(config),r:null};
  h.r=openGatewayIndexReader(config);
  t.after(()=>{h.r.close();h.w?.close();rmSync(config.stateDir,{recursive:true,force:true});});
  return h;
}
function totals(h) {
  return [h.r.summary("s")?.total_prompt,h.r.heatmap("codex",date,date,"UTC")[0]?.input_tokens,
    h.r.buckets(date,date,"UTC")[0]?.inputTokens,h.r.watermark("S").active_generation];
}

test("WAL readers keep the old generation across worker death, failed publish, recovery and replay", t=>{
  const h=setup(t);
  h.w.apply(source,{events:[point("A",10),point("B",20)],progress:progress(1)});
  const next={...source,generation:2,fileIdentity:"replacement"};
  h.w.beginRebuild("J",next); h.w.close(); h.w=null;
  const script=`import {openGatewayIndexWriter} from ${JSON.stringify(new URL("../../gateway/storage/gateway-index.mjs",import.meta.url).href)};
    const w=openGatewayIndexWriter(${JSON.stringify(h.config)});
    w.stage("J",${JSON.stringify({batch:0,events:[point("A",15)]})});
    process.exit(17);`;
  const child=spawnSync(process.execPath,["--input-type=module","-e",script],{encoding:"utf8",windowsHide:true});
  assert.equal(child.status,17,child.stderr);
  assert.deepEqual(totals(h),[30,30,30,1]);
  h.w=openGatewayIndexWriter(h.config);
  assert.throws(()=>openGatewayIndexWriter(h.config),/locked|busy/i);
  assert.equal(h.w.stage("J",{batch:0,events:[point("A",15)]}).replayed,true);
  h.w.stage("J",{batch:1,events:[point("C",5)]});
  assert.deepEqual(totals(h),[30,30,30,1]);
  const fault=new DatabaseSync(join(h.config.stateDir,"gateway-index.sqlite"));
  try {
    assert.equal(fault.prepare("PRAGMA journal_mode").get().journal_mode,"wal");
    assert.equal(fault.prepare("SELECT COUNT(*) n FROM sqlite_master WHERE type='table'").get().n,10);
    fault.exec("CREATE TRIGGER interrupt_publish BEFORE UPDATE OF status ON rebuild_jobs BEGIN SELECT RAISE(ABORT,'injected interruption'); END");
    assert.throws(()=>h.w.publish("J",{lastBatch:1,progress:progress(2)}),/injected/);
    assert.deepEqual(totals(h),[30,30,30,1]);
    fault.exec("DROP TRIGGER interrupt_publish");
  } finally {fault.close();}
  const options={lastBatch:1,progress:progress(2)};
  h.r.snapshot(view=>{
    assert.equal(view.summary("s").total_prompt,30);
    h.w.publish("J",options);
    assert.equal(view.heatmap("codex",date,date,"UTC")[0].input_tokens,30);
    assert.equal(view.watermark("S").active_generation,1);
  });
  assert.deepEqual(totals(h),[20,20,20,2]);
  assert.equal(h.w.publish("J",options).replayed,true);
  assert.deepEqual(totals(h),[20,20,20,2]);
  assert.equal(h.r.watermark("S").file_identity,"replacement");
});

test("in-memory native updates, deleted/reused step numbers and a hidden billable receipt",t=>{
  const h=setup(t), native=new DatabaseSync(":memory:");
  t.after(()=>native.close());
  native.exec("CREATE TABLE steps(idx INTEGER PRIMARY KEY, at INTEGER, input INTEGER); INSERT INTO steps VALUES(1,1,10),(2,2,20)");
  const src={...source,platform:"antigravity",basis:"as_reported"};
  const read=()=>native.prepare("SELECT * FROM steps ORDER BY idx").all().map(x=>point("unused",x.input,{
    key:antigravityUsageKey("s",x.idx,x.at),atMs:at+x.at,sessionId:"s"}));
  const first=read()[0].key;
  h.w.apply(src,{events:read(),progress:progress(1)});
  native.exec("UPDATE steps SET input=20 WHERE idx=1");
  h.w.apply(src,{events:read(),progress:progress(2)});
  assert.equal(h.r.summary("s").total_prompt,40);
  native.exec("DELETE FROM steps WHERE idx=1; INSERT INTO steps VALUES(1,3,5)");
  h.w.apply(src,{remove:[first],events:read(),progress:progress(3)});
  assert.equal(h.r.summary("s").total_prompt,25);
  h.w.apply(src,{hide:[read()[0].key],progress:progress(4)});
  assert.equal(h.r.summary("s").latest_input,20);
  assert.equal(h.r.summary("s").total_prompt,25);
  assert.equal(h.r.summary("s").total_calls,2);
  assert.equal(h.w.apply(src,{hide:[read()[0].key],progress:progress(4)}).replayed,true);
  assert.throws(()=>h.w.apply(src,{progress:progress(3)}),/stale/);
  assert.notEqual(usageIdentityKey("synthetic", "one","r"),usageIdentityKey("synthetic", "two","r"));
  assert.notEqual(antigravityUsageKey("s",1,3,"other"),antigravityUsageKey("s",1,3));
  assert.throws(()=>codexUsageKey("s",""),/identity/);
});

test("stale rebuild cannot drop a newer receipt, partial-day publish preserves sibling scopes",t=>{
  const h=setup(t),sibling={...source,sourceKey:"other",coverage:"partial"};
  h.w.apply(source,{events:[point("A",1)],progress:progress(1)});
  h.w.beginRebuild("old",{...source,generation:2});h.w.stage("old",{batch:0,events:[point("A",20)]});
  h.w.apply(source,{events:[point("A",2)],progress:progress(2)});
  assert.throws(()=>h.w.publish("old",{lastBatch:0,progress:progress(3)}),/advanced/);
  h.w.abort("old");
  h.w.beginRebuild("new",{...source,generation:2});h.w.stage("new",{batch:0,events:[point("A",3)]});
  h.w.apply(sibling,{events:[point("Z",9,{sessionId:"other"})],progress:progress(1)});
  h.w.publish("new",{lastBatch:0,progress:progress(3)});
  const [row]=h.r.heatmap("codex",date,date,"UTC");
  assert.equal(row.input_tokens,12);assert.equal(row.coverage,"partial");
  assert.equal(h.r.summary("other").total_prompt,9);
});

test("daily and calendar recap public fields match the existing raw event aggregator",t=>{
  const h=setup(t);
  const opts={timeZone:"UTC",catalog,generatedAt:"2026-12-10T00:00:00Z",status:"live"};
  const first=Date.parse("2026-12-08T09:00:00Z"), second=first+86400000;
  const events=[point("a",10,{atMs:first,effort:"low",model:"provider/M"}),
    point("b",0,{atMs:first+3600000,effort:null,model:"n"}),
    point("c",20,{atMs:second,effort:"high"}),
    point("d",null,{atMs:second+60000,effort:"high",synthetic:true,sessionId:"probe",sessionTitle:"probe"})];
  h.w.apply(source,{events,progress:progress(1)});
  const days=["2026-12-08","2026-12-09"].map(dateStr=>buildDailySnapshot({...opts,dateStr,events:
    events.filter(e=>new Date(e.atMs).toISOString().startsWith(dateStr)).map(e=>({...e,agent:"codex",
      date:dateStr,hour:new Date(e.atMs).getUTCHours()}))}));
  const pub=s=>publicSnapshot(s,{});
  for (const day of days)
    assert.deepEqual(pub(h.r.recap({...opts,period:"day",key:day.key})),pub(day));
  for (const [period,key] of [["week","2026-W50"],["month","2026-12"]]) {
    const actual=h.r.recap({...opts,period,key});
    assert.deepEqual(pub(actual),pub(buildRollupSnapshot({...opts,period,key,dailySnapshots:days})));
    assert.equal(actual.summary.activeSessions,1);
  }
  const rows=h.r.buckets("2026-12-08","2026-12-09","UTC");
  assert.equal(rows.find(x=>x.effort===null).inputTokens,0);
  assert.equal(rows.find(x=>x.synthetic).inputTokens,null);
});

test("moving a late receipt across both a week and month removes the old public totals",t=>{
  const h=setup(t), opts={timeZone:"UTC",catalog,status:"live"};
  const before=Date.parse("2026-11-29T23:00:00Z"), after=Date.parse("2026-12-01T01:00:00Z");
  h.w.apply(source,{events:[point("A",8,{atMs:before})],progress:progress(1)});
  const dates=h.w.apply(source,{events:[point("A",8,{atMs:after})],progress:progress(2)}).affectedDates;
  assert.deepEqual(dates,["2026-11-29","2026-12-01"]);
  for (const [period,key,count] of [["week","2026-W48",0],["week","2026-W49",1],["month","2026-11",0],["month","2026-12",1]])
    assert.equal(h.r.recap({...opts,period,key}).summary.totalRequests,count);
  assert.equal(h.r.heatmap("codex","2026-11-29","2026-11-29","UTC").length,0);
});


test("hidden historical charges survive source replacement; anonymous fallback gives way to native receipt",t=>{
  const h=setup(t), anonymous=point("observation",7,{billableCall:false});
  const actual=point("native",9,{costUsd:0.25,costBasis:"receipt"});
  h.w.apply(source,{events:[anonymous],progress:progress(1)});
  assert.equal(h.r.summary("s").total_calls,0);
  h.w.apply(source,{remove:[anonymous.key],events:[actual],summaries:[{sessionId:"s",fields:{occupied_tokens:9}}],
    progress:progress(2)});
  h.w.apply(source,{hide:[actual.key],progress:progress(3)});
  assert.equal(h.r.summary("s").occupied_tokens,null);
  h.w.beginRebuild("newfile",{...source,fileIdentity:"next",generation:2});
  h.w.stage("newfile",{batch:0,events:[point("later",5)]});
  h.w.publish("newfile",{lastBatch:0,progress:progress(1)});
  const summary=h.r.summary("s");
  assert.equal(summary.latest_input,5);assert.equal(summary.total_prompt,14);
  assert.equal(summary.cost_usd,0.25);assert.equal(summary.priced_calls,1);
  assert.equal(h.r.heatmap("codex",date,date,"UTC")[0].requests,2);
});

test("a time-zone reindex publishes all scopes atomically and can retry a failed group",t=>{
  const h=setup(t);
  const nextZone="Asia/Shanghai",dayEnd=Date.parse("2026-11-30T23:30:00Z");
  const sources=[source,{...source,sourceKey:"T"}];
  for (const src of sources) {
    const event=point(src.sourceKey,4,{sessionId:src.sourceKey,atMs:dayEnd});
    h.w.apply(src,{events:[event],progress:progress(1)});
    h.w.beginRebuild(src.sourceKey,{...src,timeZone:nextZone,generation:2,rulesVersion:2});
    h.w.stage(src.sourceKey,{batch:0,events:[event]});
  }
  const jobs=sources.map(s=>({jobId:s.sourceKey,lastBatch:0,progress:progress(1)}));
  assert.throws(()=>h.w.publishTogether([jobs[0],{...jobs[1],lastBatch:1}]),/incomplete/);
  assert.equal(h.r.heatmap("codex",date,date,"UTC")[0].input_tokens,8);
  h.w.publishTogether(jobs);
  assert.equal(h.r.heatmap("codex",date,date,"UTC").length,0);
  const row=h.r.heatmap("codex","2026-12-01","2026-12-01",nextZone)[0];
  assert.equal(row.input_tokens,8);assert.equal(row.rules_version,2);
  assert.ok(h.w.publishTogether(jobs).every(x=>x.replayed));
});


test("same logical receipt corrected only in effort changes week and month exactly once",t=>{
  const h=setup(t);
  const opts={timeZone:"UTC",catalog,status:"live",generatedAt:"2026-12-10T00:00:00Z"};
  for (const [i,effort] of ["low","high"].entries()) {
    const e=point("identical",10,{effort});
    h.w.apply(source,{events:[e],progress:progress(i+1)});
    const raw=buildDailySnapshot({...opts,dateStr:date,events:[{...e,agent:"codex",date,hour:8}]});
    for (const [period,key] of [["week","2026-W49"],["month","2026-11"]]) {
      const actual=h.r.recap({...opts,period,key});
      assert.deepEqual(actual.thinkingEfforts.map(x=>[x.effort,x.requests]),[[effort,1]]);
      assert.deepEqual(actual,buildRollupSnapshot({...opts,period,key,dailySnapshots:[raw]}));
    }
  }
});

test("a source correction that fails validation cannot partially change receipts or the source cursor",t=>{
  const h=setup(t);
  const src={...source,sourceKey:"instance",platform:"lumi"};
  const a=point("unused",0,{key:usageIdentityKey("synthetic", "instance","native"),sessionId:"lumi:main"});
  h.w.apply(src,{events:[a],progress:progress(1)});
  assert.throws(()=>h.w.apply(src,{events:[{...a,inputTokens:50},{...a,atMs:NaN}],progress:progress(2)}),/atMs/);
  assert.equal(h.r.summary("lumi:main").total_prompt,0);
  assert.equal(h.r.watermark("instance").cursor_primary,1);
  h.w.apply(src,{events:[{...a,inputTokens:12}],progress:progress(2)});
  assert.equal(h.r.summary("lumi:main").total_prompt,12);
  assert.throws(()=>h.w.apply({...src,parserRevision:2},{progress:progress(3)}),/rebuild/);
});

test("daily coverage reads only matching source scopes and preserves partial and stale priorities", t => {
  const h = setup(t);
  h.w.ingestion();
  for (let i=0; i<64; i++) {
    const key = "elsewhere-"+i;
    h.w.apply({...source, sourceKey:key, scopeKey:key, coverage:"stale"}, {events:[],progress:progress(1)});
  }
  const db = new DatabaseSync(join(h.config.stateDir,"gateway-index.sqlite"));
  try {
    // Count actual JSON field evaluations, including any scan over unrelated cursors.
    let reads = 0;
    db.function("json_extract",{deterministic:true,varargs:true},(value,path) => {
      reads++;
      return JSON.parse(value)[path.slice(2)];
    });
    for (const [i,coverage] of ["complete","partial","stale"].entries()) {
      const key = "day-"+i;
      const input = {...source, sourceKey:key, scopeKey:key, coverage};
      h.w.apply(input,{events:[point(key,10,{sessionId:key,key:codexUsageKey(key,"r")})],progress:progress(1)});
      db.exec("DELETE FROM daily_platform_rollup");
      reads = 0;
      writeDayTotal(db,input,"codex",date,"UTC",at);
      const result = db.prepare("SELECT requests,coverage FROM daily_platform_rollup").get();
      assert.equal(result.coverage,coverage);
      assert.equal(result.requests,i+1);
      assert.ok(reads <= 2*(i+1),"read "+reads+" fields for "+(i+1)+" matching scopes");
    }
  } finally { db.close(); }
});
