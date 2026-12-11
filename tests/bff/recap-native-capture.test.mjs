import test from "node:test";
import assert from "node:assert/strict";

import { collectRangeEvents } from "../../gateway/recap/collectors.mjs";

const date = "2026-12-03";
const event = {agent:"codex", date, hour:3, model:"m", sessionId:"codex:s",
  atMs:Date.parse(date+"T03:00:00Z"), inputTokens:10};

test("captures only complete native ranges, with empty days, bucket multiplicity and scan start time",async ()=>{
  const captures=[], nativeReads=[];
  let result={events:[event],complete:false}, indexed;
  const registry={catalog:()=>[{id:"codex",usage:{
    async readRecapEvents() {nativeReads.push(Date.now());return result;}
  }}]};
  const index={recapRange:()=>indexed,captureRecap:(...args)=>captures.push(args)};
  const read=()=>collectRangeEvents(registry,date,"2026-12-05","UTC",undefined,index);
  assert.equal((await read()).complete,false);
  assert.deepEqual(captures,[]);
  result={events:[event,{...event,inputTokens:0}],complete:true};
  assert.deepEqual((await read()).events,result.events);
  const [platform,zone,range]=captures[0];
  assert.equal(platform,"codex");assert.equal(zone,"UTC");
  assert.ok(range.started<=nativeReads[1] && range.started>=nativeReads[0]);
  assert.deepEqual([range.from,range.to,range.events.length],[date,"2026-12-05",1]);
  assert.equal(range.events[0].requests,2);assert.equal(range.events[0].inputTokens,10);
  result=[];
  await read();
  assert.deepEqual(captures[1][2].events,[]);
  indexed={events:[event],complete:true};
  assert.deepEqual((await read()).events,indexed.events);
  assert.equal(nativeReads.length,3);assert.equal(captures.length,2);
});
