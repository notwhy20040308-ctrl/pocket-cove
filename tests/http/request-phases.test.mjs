import test from "node:test";
import { Worker } from "node:worker_threads";
import { once } from "node:events";
import { setTimeout as delay } from "node:timers/promises";
import assert from "node:assert/strict";
import { createMetrics } from "../../gateway/http/metrics.mjs";
import { fixture, id } from "../e2e/gateway/fixture.mjs";


test("metrics distinguish live worker heaps from the main isolate and discard exited workers", {
  skip:typeof Worker.prototype.getHeapStatistics !== "function",
},async t=>{
  const worker = new Worker("setInterval(()=>{},10000)",{eval:true});
  const id = worker.threadId;
  const metrics=createMetrics(200);
  t.after(async()=>{metrics.close();await worker.terminate();});
  await once(worker,"online");
  let sample;
  for (let i=0;i<50 && !sample;i++) {
    const memory=metrics.snapshot(0).memory;
    sample=memory.threads.find(row=>row.threadId===id);
    if (!sample) await delay(10);
  }
  assert.ok(sample?.heapUsedMb>0);
  assert.ok(sample.physicalHeapMb>0);
  await worker.terminate();
  assert.equal(metrics.snapshot(0).memory.threads.some(row=>row.threadId===id),false);
});

test("normal long polls are visible separately, errors stay visible and latency reflects interactive traffic",t=>{
  const m=createMetrics(200);
  t.after(()=>m.close());
  const poll={method:"GET",path:"/api/local/example/pending-signal",status:200,longPoll:true};
  m.request(25011,false,poll);
  m.request(100,false,{method:"POST",path:"/api/agents/sessions/codex%3Aexample/messages",status:202});
  m.request(901,false,{method:"GET",path:"/api/agents/sessions/codex%3Aexample/messages?view=activity&activityId=secret",status:200});
  const {http,watchdog}=m.snapshot(0);
  assert.equal(http.totalRequests,3);
  assert.equal(http.p95LatencyMs,901);
  assert.equal(watchdog.alertCount,1);
  assert.equal(http.longPoll.totalRequests,1);
  assert.ok(http.routes.some(r=>r.kind==="long_poll" && r.p95LatencyMs===25011));
  assert.ok(http.routes.some(r=>r.method==="POST" && r.path==="/api/agents/sessions/:id/messages" && r.totalRequests===1));
  const [alert]=watchdog.recentAlerts;
  assert.equal(alert.path,"/api/agents/sessions/:id/messages");
  assert.equal(alert.view,"activity");
  assert.equal(alert.method,"GET");
  assert.doesNotMatch(JSON.stringify(http),/secret|codex%3A/);
  m.request(1010,true,{...poll,status:503});
  assert.equal(m.snapshot(0).watchdog.recentAlerts.at(-1).status,503);
});

test("mobile gateway separates history and submission stages for the same route",async t=>{
  const g=await fixture(t);
  const slow=g.fetcher("/api/agents/sessions/codex%3A"+id+"/messages?limit=2");
  assert.equal((await slow).status,200);
  const response=await g.send("codex:"+id,"test","phases-1");
  assert.equal(response.status,202);
  const metrics=await (await g.fetcher("/api/metrics")).json();
  const route=method=>metrics.http.routes.find(row=>row.method===method && row.path==="/api/agents/sessions/:id/messages");
  assert.ok(route("GET").phasesMs.history>=0);
  assert.ok(route("GET").phasesMs.serialize>=0);
  assert.ok(route("POST").phasesMs.submit>=0);
  assert.equal(route("GET").phasesMs.submit,undefined);
});
