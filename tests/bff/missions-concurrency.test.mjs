import { test } from "node:test";
import assert from "node:assert/strict";
import { join } from "node:path";
import { mkdtemp, writeFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { setTimeout as delay } from "node:timers/promises";
import { local } from "../e2e/gateway/fixture.mjs";
import { projectRoutes } from "../../gateway/bff/apm/project-routes.mjs";

async function harness(t) {
  const dir = await mkdtemp(join(tmpdir(),"mission-reads-"));
  const counts = { reads:0, missions:0, projects:0, writes:0 };
  const state = { generation:1 };
  const apm = await local(async (req,res) => {
    req.resume();
    if (req.method !== "GET") {
      counts.writes++;
      state.generation++;
      res.writeHead(200,{"Content-Type":"application/json"}).end('{"ok":true}');
      return;
    }
    counts.reads++;
    const generation=state.generation;
    const fail=state.fail;
    await state.wait;
    res.writeHead(fail ? 503 : 200,{"Content-Type":"application/json","Retry-After":"3"});
    res.end(JSON.stringify({ok:!fail,missions:[],summary:{generation},alerts:[],next_cursor:0}));
  });
  const apmConnectionFile=join(dir,"conn.json");
  await writeFile(apmConnectionFile,JSON.stringify({url:apm.url,token:"test"}));
  const coordination = {
    async projectDirectory(_agent,_limit,options) {
      const generation=state.generation;
      if (options?.includeSubagents) counts.missions++;
      else counts.projects++;
      await state.wait;
      return {sessions:[],state:{projects:[],tasks:[],available:true,projectRevision:String(generation)}};
    },
  };
  const routes=projectRoutes({apmConnectionFile},{coordination,registry:{label:k=>k}});
  const site=await local(async(req,res)=>{
    try { await routes.handle(req,res,new URL(req.url,"http://localhost")); }
    catch {res.writeHead(500).end();}
  });
  t.after(async()=>{
    routes.close();
    await Promise.all([site.close(),apm.close()]);
    await rm(dir,{recursive:true,force:true});
  });
  return {counts,state,request:(path,body)=>fetch(site.url+"/api/workbench/"+path,body && {method:"POST",body})};
}

test("overlapping list reads share APM and directory work, preserving separate native flags", async t=>{
  const {counts,state,request}=await harness(t);
  const hold=Promise.withResolvers();
  state.wait=hold.promise;
  const reads=Array.from({length:6},()=>[request("projects"),request("missions"),request("missions?include_native=0")]).flat();
  try {
    for(let i=0;i<50 && !(counts.projects && counts.missions && counts.reads);i++) await delay(10);
    await delay(40);
    assert.equal(counts.projects,1);
    assert.equal(counts.missions,1,"native directory starts before the upstream returns");
    assert.ok(counts.reads<=2);
  } finally {hold.resolve();}
  for(const response of await Promise.all(reads)) assert.equal(response.status,200);
  assert.equal(counts.missions,1);
  assert.equal(counts.projects,1);
  assert.ok(counts.reads<=2);
});

test("a completed write separates new mission and project snapshots from pending readers",async t=>{
  const {counts,state,request}=await harness(t);
  const hold=Promise.withResolvers();
  state.wait=hold.promise;
  const old=[request("missions"),request("projects")];
  try {
    for(let i=0;i<50 && !(counts.projects && counts.reads);i++) await delay(10);
    assert.equal((await request("missions/one/halt","{}")).status,200);
    state.wait=undefined;
    assert.equal((await (await request("missions")).json()).summary.generation,2);
    assert.equal((await (await request("projects")).json()).projectRevision,"2");
  } finally {hold.resolve();}
  const [first,page]=await Promise.all(old);
  assert.equal((await first.json()).summary.generation,1);
  assert.equal((await page.json()).projectRevision,"1");
  assert.equal(counts.writes,1);
});

test("failed reads keep retry hints and do not poison the next request",async t=>{
  const {state,request}=await harness(t);
  state.fail=true;
  const r=await request("missions");
  assert.equal(r.status,503);
  assert.equal(r.headers.get("retry-after"),"3");
  assert.equal((await r.json()).error,"APM_INTERNAL_ERROR");
  state.fail=false;
  assert.equal((await request("missions")).status,200);
});
