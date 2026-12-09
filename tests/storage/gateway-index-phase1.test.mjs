import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { gatewayIndexIngestor } from "../../gateway/storage/gateway-index-ingestor.mjs";
import { indexedUsageReads } from "../../gateway/storage/gateway-index/served-usage.mjs";
import { sessionTelemetry } from "../../gateway/application/session-telemetry.mjs";
import { usageHeatmap } from "../../gateway/application/usage-heatmap.mjs";
import { createUsageRecapService } from "../../gateway/recap/store.mjs";

const date="2026-12-07", at=Date.parse(date+"T08:00:00Z");
const source={platform:"sample",sourceKey:"sample:one",basis:"as_reported"};
const ready={heatmap:true,recap:true};
const meta={inputBasis:"as_reported",coverage:"source_days"};
const fact=(key,inputTokens)=>({key,inputTokens,sessionId:"sample:one",atMs:at,model:"m"});
const page=(cursor,events,more={})=>({cursor,done:true,ready,changes:events ? [{source,events}] : [],...more});
function harness(t) {
  const config={stateDir:mkdtempSync(join(tmpdir(),"gw-phase1-")),usageTimeZone:"UTC"};
  config.recapDirectory=join(config.stateDir,"recaps");
  const r=indexedUsageReads(config);
  let next;
  const scanner={platform:"sample",scan:args=>next(args)};
  const h={config,r,writer:gatewayIndexIngestor(config,[scanner]),async run(fn){
    next=typeof fn==="function" ? fn : ()=>fn;return h.writer.step(scanner);
  },async restart(){await h.writer.close();h.writer=gatewayIndexIngestor(config,[scanner]);}};
  t.after(async()=>{r.close();await h.writer.close();rmSync(config.stateDir,{force:true,recursive:true});});
  return h;
}
test("a resumed scan publishes its pages together and preserves the last complete reader on failure",async t=>{
  const h=harness(t);
  const read=()=>h.r.heatmap("sample",date,date,"UTC",meta);
  await h.run(page(1,[fact("a",10)]));
  await h.run(page(2,[fact("a",20)],{done:false}));
  assert.equal(read().points[0].inputTokens,10);
  await h.restart();
  await assert.rejects(h.run(({cursor})=>{assert.equal(cursor,2);throw Error("source interrupted");}));
  assert.equal(read().status,"stale");
  assert.equal(read().points[0].inputTokens,10);
  assert.equal(h.r.recapRange("sample",date,date,"UTC"),undefined);
  await h.run(({cursor})=>{assert.equal(cursor,2);return page(3,[fact("b",5)]);});
  assert.equal(read().points[0].inputTokens,25);
  assert.equal(h.r.recapRange("sample",date,date,"UTC").events[0].requests,2);
});
test("independent public heatmap and recap survive unrelated native contributions and process restart",async t=>{
  const h=harness(t);
  const heatmapSnapshot={from:date,to:date,points:[{date,requests:2,inputTokens:10}]};
  const recapSnapshot={from:date,to:date,events:[{...fact("a",8),agent:"sample",date,hour:8}]};
  await h.run(page(1,[fact("a",100)],{heatmapSnapshot,recapSnapshot}));
  await h.run(page(2,[fact("b",200)]));
  await h.restart();
  let calls=0;
  const native=()=>{calls++;throw Error("unexpected raw scan");};
  const registry={catalog:()=>[{id:"sample",label:"Sample",usage:{heatmapMeta:meta,readHeatmap:native,readRecapEvents:native}}]};
  const heatmap=usageHeatmap(registry,{timeZone:"UTC",clock:()=>at,usageIndex:h.r});
  assert.deepEqual((await heatmap.read(1)).series[0].points,heatmapSnapshot.points);
  await heatmap.close();
  const recap=createUsageRecapService(h.config,{registry,indexedUsage:h.r,disableTimers:true,now:()=>at});
  const report=await recap.read({period:"day",key:date});
  assert.equal(report.payload.summary.totalRequests,1);
  assert.equal(h.r.recapRange("sample",date,date,"UTC").events[0].inputTokens,8);
  await recap.stop();
  assert.equal(calls,0);
  for (const mode of ["shadow","legacy"]) {
    const r=indexedUsageReads({...h.config,usageIndexMode:mode});
    assert.equal(r.heatmap("sample",date,date,"UTC",meta),undefined);r.close();
  }
});
test("L1 survives a new application instance with complete native fields and invalidates on a corrected receipt",async t=>{
  const h=harness(t);
  await h.run(page(1,[fact("a",100)]));
  let calls=0;
  const platform={id:"sample",telemetry:{supported:true,read:()=>{calls++;return {window:1000,occupied:110,
    latest:{promptTokens:100},totals:{prompt:100},observedAt:new Date(at).toISOString()};}}};
  const registry={parse:()=>({platform,id:"one"})};
  const open=()=>sessionTelemetry(registry,new Set(),{context:h.r.context,record:h.writer.rememberContext});
  let telemetry=open();
  const before=await telemetry.readL1("sample:one");await telemetry.close();
  assert.equal(calls,1);telemetry=open();
  assert.deepEqual(await telemetry.readL1("sample:one"),JSON.parse(JSON.stringify(before)));
  assert.equal(calls,1);
  await h.run(page(2,[fact("a",200)]));
  assert.equal(h.r.context("sample:one"),undefined);
  await telemetry.close();
});
test("native receipt identity and source digest survive a writer restart and same-key date correction",async t=>{
  const h=harness(t);
  const first={...fact("r",8),agent:"sample"};
  const key="monitor:r";
  const snapshot=(event,day,capturedDigest)=>({from:"2026-12-06",to:date,
    events:[{...event,date:day,hour:8}],receipts:[{key,event,capturedDigest}]});
  await h.run(page(1,[],{recapSnapshot:snapshot(first,date,"a")}));
  await h.restart();
  await h.run(({previousPublicReceipts})=>{
    assert.deepEqual(previousPublicReceipts(date,date),[{key,event:first,capturedDigest:"a"}]);
    return page(2,[],{recapSnapshot:snapshot({...first,atMs:at-86400000},"2026-12-06","b")});
  });
  await h.run(({previousPublicReceipts})=>{
    assert.equal(previousPublicReceipts(date,date).length,0);
    assert.equal(previousPublicReceipts("2026-12-06","2026-12-06")[0].capturedDigest,"b");
    return page(3,[]);
  });
});
test("completed fallback recap certifies each day and loses only the dates corrected by the next ingestion",async t=>{
  const h=harness(t);
  await h.run(page(1,[fact("raw",7)],{ready:{}}));
  const from="2026-12-06",to=date;
  const events=[{...fact("measured",5),date,agent:"sample",hour:8,requests:2}];
  h.writer.captureRecap("sample","UTC",{from,to,events,started:Date.now()});
  await h.restart();
  assert.equal(h.r.recapRange("sample",from,to,"UTC").events[0].requests,2);
  const later=Date.now()+1;
  h.writer.captureRecap("sample","UTC",{from:date,to:date,started:later,events:[{...events[0],requests:4}]});
  h.writer.captureRecap("sample","UTC",{from,to,started:later-1,events});
  assert.equal(h.r.recapRange("sample",date,date,"UTC").events[0].requests,4);
  await h.run(page(2,[fact("raw",12)],{ready:{}}));
  assert.equal(h.r.recapRange("sample",from,to,"UTC"),undefined);
  assert.deepEqual(h.r.recapRange("sample",from,from,"UTC").events,[]);
  h.writer.captureRecap("sample","UTC",{from,to,events,started:1});
  assert.equal(h.r.recapRange("sample",date,date,"UTC"),undefined);
});
test("a restarted, incomplete heatmap keeps its measured points and resumes the native query",async t=>{
  const h=harness(t);
  h.writer.captureHeatmap("sample","UTC",{from:date,to:date,started:Date.now(),complete:false,points:[{date,inputTokens:32}]});
  await h.restart();
  let done, calls=0;
  const pending=new Promise(resolve=>{done=resolve;});
  const registry={catalog:()=>[{id:"sample",usage:{heatmapMeta:meta,readHeatmap:()=>{calls++;return pending;}}}]};
  const hmap=usageHeatmap(registry,{timeZone:"UTC",clock:()=>at,usageIndex:h.r});
  const view=(await hmap.read(1)).series[0];
  assert.equal(view.indexing,true);assert.equal(view.status,"stale");assert.equal(view.points[0].inputTokens,32);assert.equal(calls,1);
  done({complete:true,points:[{date,inputTokens:40}]});await hmap.close();
});
test("completed native fallback heatmap reopens immediately while incomplete source coverage remains unavailable to recap",async t=>{
  const h=harness(t);
  const from=date,to=date;
  h.writer.captureHeatmap("sample","UTC",{from,to,points:[{date,inputTokens:0}]});
  await h.run(page(1,[fact("x",123)],{ready:{heatmap:false,recap:false}}));await h.restart();
  assert.deepEqual(h.r.heatmap("sample",from,to,"UTC",meta).points,[{date,inputTokens:0}]);
  assert.equal(h.r.recapPlatforms(["sample"],from,to,"UTC"),undefined);
});

test("releasing nativePoints and nativeBuckets adopts ledger projections without needing new source changes",async t=>{
  const h=harness(t),older="2026-12-06";
  const heatmapSnapshot={from:older,to:date,points:[{date:older,requests:1,inputTokens:10}]};
  const recapSnapshot={from:older,to:date,events:[{...fact("old",10),agent:"sample",date:older,hour:8,atMs:at-86400000}],
    receipts:[{key:"pub:old",event:{...fact("old",10),agent:"sample",atMs:at-86400000}}]};
  await h.run(page(1,[{...fact("a",40),atMs:at-86400000},fact("b",90)],{heatmapSnapshot,recapSnapshot}));
  assert.deepEqual(h.r.heatmap("sample",older,date,"UTC",meta).points.map(p=>[p.date,p.inputTokens]),[[older,10]]);
  assert.equal(h.r.recapRange("sample",date,date,"UTC").events.length,0);
  await h.run(page(2,[],{ready:{heatmap:true,recap:true,to:date,nativePoints:false,nativeBuckets:false}}));
  assert.deepEqual(h.r.heatmap("sample",older,date,"UTC",meta).points.map(p=>[p.date,p.inputTokens]),[[older,40],[date,90]]);
  assert.equal(h.r.recapRange("sample",date,date,"UTC").events[0].inputTokens,90);
  assert.equal(h.r.recapRange("sample",older,older,"UTC").events[0].inputTokens,40);
});
