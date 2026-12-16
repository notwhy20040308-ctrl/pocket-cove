import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { test } from "node:test";
import { appendFile, readFile, writeFile, symlink, unlink } from "node:fs/promises";
import { join } from "node:path";
import { fixture, id, agId, at, key, jsonl, row } from "./fixture.mjs";
import { openOutbox, runOne } from "../../../gateway/tools/device-handoff/outbox.mjs";
import { profile, outboxForHost, registerHandoff } from "../../../gateway/tools/device-handoff/profile.mjs";
import { discoveryReader, discoverGateways } from "../../../gateway/tools/device-handoff/discover.mjs";

test("phone checks one gateway while another PC is slow, without losing the complete directory", async t => {
  const home=await fixture(t);
  const gatewayId=(await (await home.fetcher("/api/health?readonly=1")).json()).gatewayId;
  await home.close();
  const peerId="bf73f0a9-7151-4085-80af-c64a102d1653";
  const otherId="7951fd13-590f-4de6-b7a0-a89347ddd7a4";
  const hold=Promise.withResolvers();
  const pc=(ID,ip)=>({ID,UserID:7,Online:true,HostName:ID,OS:"windows",TailscaleIPs:[ip]});
  const readStatus=async()=>({BackendState:"Running",Self:pc("self","100.90.1.1"),
    Peer:[pc("slow","100.90.1.2"),pc("work","100.90.1.3")]});
  const request=async url=>{
    const slow=new URL(url).hostname==="100.90.1.2";
    if (slow) await hold.promise;
    return new Response(null,{status:401,headers:{"x-pocket-gateway-id":slow?otherId:peerId}});
  };
  const discover=discoveryReader(options=>discoverGateways({...options,readStatus,request}));
  await home.start({handoffProfile:join(home.root,"profile.json"),discoverCollaborationPeers:discover});
  const all=discover();
  const check=id=>home.fetcher("/m/v1/json/device/collaboration",{
    method:"POST",headers:{"Content-Type":"application/json"},
    body:JSON.stringify({action:"prepare",gatewayId,peerId:id}),
  });
  const timeout=setTimeout(()=>hold.resolve(),1500);
  try {
    const finished=Promise.race([check(peerId).then(r=>r.json()),hold.promise.then(()=>null)]);
    const result=await finished;
    assert.ok(result?.ok && result.connected===false,"target should be found before the unrelated PC replies");
  } finally {
    clearTimeout(timeout);
    hold.resolve();
  }
  assert.deepEqual((await all).map(p=>p.gatewayId),[otherId,peerId]);
});

test("launcher junction and canonical config share the outbox, another config cannot claim it", async t => {
  const site=await fixture(t);
  const id=(await (await site.fetcher("/api/health?readonly=1")).json()).gatewayId;
  const dir=join(site.root,"gateway");
  const path=join(site.root,"profile.json");
  const alias=join(site.root,"alias");
  const canonical=join(dir,"gateway.json");
  await writeFile(canonical,"{}");
  await symlink(dir,alias,"junction");
  try {
    const owner={gatewayId:id,stateDir:dir,configFile:join(alias,"gateway.json"),port:8899};
    const target={gatewayId:"office",name:"office"};
    const conn={file:join(site.root,"test-link.json"),urls:["http://localhost"],linkKey:"fixture"};
    await registerHandoff(path,{...owner,configFile:canonical},target,conn);
    await registerHandoff(path,owner,target,conn);
    assert.equal(await outboxForHost(path,owner),join(site.root,"device-outbox"));
    const other={...owner,configFile:join(site.root,"other.json")};
    await writeFile(other.configFile,"{}");
    assert.equal(await outboxForHost(path,other),undefined);
    await assert.rejects(registerHandoff(path,other,target,conn),/PROFILE_CONFLICT/);
  } finally { await unlink(alias); }
});

test("phone authorizes one direction once; PCs transfer and return only that turn after phone leaves", async t => {
  const work = await fixture(t);
  await work.close();
  await work.start({antigravityBridge:{sessions:new Set([agId]),url:work.bridge}});
  const getId = async g => (await (await g.fetcher("/api/health?readonly=1")).json()).gatewayId;
  const b = await getId(work);
  const home = await fixture(t);
  const path = join(home.root,"profile.json");
  await home.close();
  await writeFile(home.configFile,JSON.stringify({appKey:key}));
  await home.start({handoffProfile:path, discoverCollaborationPeers:async () => [
    {address:"127.0.0.1",port:new URL(work.url()).port,gatewayId:b,name:"office"},
  ]});
  const a = await getId(home);
  async function mobile(g,action,linkKey) {
    const response=await g.fetcher("/m/v1/json/device/collaboration",{method:"POST",
      headers:{"Content-Type":"application/json"},
      body:JSON.stringify({action,gatewayId:g===home?a:b,peerId:g===home?b:a,linkKey})});
    const result=await response.json();
    assert.equal(response.status,200,result.error);
    assert.equal(result.gatewayId,g===home?a:b);
    return result;
  }
  assert.equal((await mobile(home,"prepare")).connected,false);
  const {linkKey}=await mobile(work,"grant");
  assert.ok(linkKey && linkKey!==key);
  assert.equal((await mobile(work,"grant")).linkKey,linkKey);
  assert.equal((await mobile(home,"connect",linkKey)).connected,true);
  assert.equal((await mobile(home,"prepare")).connected,true);
  const state=await profile(path);
  assert.equal(state.peers[b].appKey,undefined);
  const box=openOutbox(state.dir);
  t.after(()=>box.close());
  const file=join(home.root,"brief.txt");
  await writeFile(file,"sample");
  const source={gatewayId:a,sessionId:"codex:"+id}, target={gatewayId:b,sessionId:"antigravity:"+agId};
  const op="job-1";
  await box.submit({id:op,source,target,text:"review",files:[file]});
  const first=await runOne(box,op,state.currentPeer);
  assert.equal(first.state,"accepted",JSON.stringify(first));
  assert.equal(work.taps.antigravity.length,1);
  const sent=work.taps.antigravity[0];
  assert.equal(await readFile(sent.text.match(/brief\.txt ([^\r\n]+)/)[1],"utf8"),"sample");
  await appendFile(work.agLog,jsonl([
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(4),step_index:13,execution_id:"execution-1",content:sent.text},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(5),step_index:14,execution_id:"execution-1",content:"received"},
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(6),step_index:15,execution_id:"execution-2",content:"other"},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(7),step_index:16,execution_id:"execution-2",content:"unrelated"},
  ]));
  const next=await runOne(box,op,(await profile(path)).currentPeer);
  assert.equal(next.state,"return_accepted",JSON.stringify(next));
  assert.equal(next.answer,"received");
  assert.match(await readFile(home.queue,"utf8"),/received/);
  const headers={"x-pocket-handoff":linkKey};
  assert.equal((await fetch(work.url()+"/api/health",{headers})).status,401);
  const result=()=>fetch(work.url()+"/api/device/handoff",{method:"POST",headers,
    body:JSON.stringify({...target,action:"result",sourceId:a,operationId:op})});
  const answer=await result();
  assert.equal(answer.status,200);
  assert.doesNotMatch(await answer.text(),/unrelated|other/);
  // The workstation actually runs Codex. Restart it on a different port,
  // lose the HTTP acknowledgement and recover via its original native turn.
  await work.close();
  await work.start();
  assert.equal((await mobile(home,"prepare")).connected,true);
  const second="codex-2";
  await box.submit({id:second,target:{gatewayId:b,sessionId:source.sessionId},text:"check",files:[]});
  const lost=await runOne(box,second,state.currentPeer,async (url,init)=>{
    const response=await fetch(url,init);
    if (JSON.parse(init.body).action==="post") {
      await response.text();
      throw Error("lost acknowledgement");
    }
    return response;
  });
  assert.equal(lost.state,"checking");
  const submitted=JSON.parse((await readFile(work.queue,"utf8")).trim());
  const input=row("user",submitted.text,"in",32);
  const reply=row("assistant","verified","out",34);
  for (const item of [input,reply]) item.payload.internal_chat_message_metadata_passthrough={turn_id:"codex-review"};
  reply.payload.phase="final_answer";
  await appendFile(work.codexLog,jsonl([
    {type:"event_msg",timestamp:at(31),payload:{type:"task_started",turn_id:"codex-review"}},
    input,reply,
    {type:"event_msg",timestamp:at(35),payload:{type:"task_complete",turn_id:"codex-review"}},
  ]));
  const confirmed=await runOne(box,second,state.currentPeer);
  assert.equal(confirmed.answer,"verified",JSON.stringify(confirmed));
  assert.equal((await readFile(work.queue,"utf8")).trim().split("\n").length,1);
  await mobile(work,"revoke");
  assert.equal((await result()).status,403);
  await mobile(home,"disconnect");
  assert.equal(await state.currentPeer(b),undefined);
  assert.ok(await state.currentPeer(a));
});

test("paired phone exits after durable handoff; watcher posts once and returns only the anchored reply", async t => {
  const work = await fixture(t);
  await work.close();
  await work.start({antigravityBridge:{sessions:new Set([agId]),url:work.bridge}});
  const home = await fixture(t);
  const gateway = async site => (await (await site.fetcher("/api/health?readonly=1")).json()).gatewayId;
  const a=await gateway(home), b=await gateway(work);
  const sid="codex:"+id, path=join(home.root,"profile.json");
  await home.close();
  await writeFile(home.configFile,JSON.stringify({appKey:key}));
  await home.start({handoffProfile:path,projectPeers:{[sid]:{id:"art",name:"Art"}},discoverCollaborationPeers:async()=>[
    {name:"office",gatewayId:b,address:"127.0.0.1",port:new URL(work.url()).port},
  ]});
  const api=async (site,route,payload,expected=200)=>{
    const res=await site.fetcher("/m/v1/json/device/"+route,payload ? {
      method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(payload),
    } : {});
    const value=await res.json();
    assert.equal(res.status,expected,JSON.stringify(value));
    return value;
  };
  const list="delegations?gatewayId="+a+"&sessionId="+encodeURIComponent(sid);
  assert.deepEqual((await api(home,list)).peers,[]);
  const {linkKey}=await api(work,"collaboration",{action:"grant",gatewayId:b,peerId:a});
  await api(home,"collaboration",{action:"connect",gatewayId:a,peerId:b,linkKey});
  assert.deepEqual((await api(home,list)).peers,[b]);
  const payload={gatewayId:a,sessionId:sid,operationId:"phone-1",target:{gatewayId:b,sessionId:"antigravity:"+agId},text:"review"};
  const posted=await api(home,"delegations",payload);
  assert.equal(posted.delegation.state,"staged");
  assert.equal(posted.delegation.sourceProjectId,"art");
  assert.equal((await api(home,"delegations",payload)).delegation.operationId,payload.operationId);
  await api(home,"delegations",{...payload,text:"different"},409);
  const until=async read=>{
    const end=Date.now()+15000;
    while(Date.now()<end) {
      const value=await read();
      if(value) return value;
      await new Promise(resolve=>setTimeout(resolve,250));
    }
    assert.fail("Watcher did not finish");
  };
  // No mobile requests until the return has actually reached the source.
  const sent=await until(()=>work.taps.antigravity[0]);
  assert.ok(sent.text.includes("conversation://gateway/"+a+"/"+sid));
  assert.ok(sent.text.includes('"art"'));
  await appendFile(work.agLog,jsonl([
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(4),step_index:13,execution_id:"execution-1",content:sent.text},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(5),step_index:14,execution_id:"execution-1",content:"report ready"},
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(6),step_index:15,execution_id:"execution-2",content:"next"},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(7),step_index:16,execution_id:"execution-2",content:"not ours"},
  ]));
  const answer=await until(()=>readFile(home.queue,"utf8").catch(()=>null));
  assert.match(answer,/report ready/);
  assert.doesNotMatch(answer,/not ours/);
  assert.equal(answer.trim().split("\n").length,1);
  const [job]=(await api(home,list)).delegations;
  assert.equal(job.answer,"report ready");
  assert.equal(job.turnId,"ag-13");
  assert.equal(work.taps.antigravity.length,1);
  await api(home,"delegations/phone-1/cancel",{gatewayId:a,sessionId:sid},409);
  const box=openOutbox((await profile(path)).dir);
  try { box.save(box.get("phone-1"),{runner:"fixture-done",watchUntil:0}); }
  finally { box.close(); }

  // Same size, different content after the original phone upload.
  const operationId = randomUUID();
  async function upload(action, input={}) {
    const res=await home.fetcher("/m/v1/json/attachments/relay",{method:"POST",headers:{"content-type":"application/json"},
      body:JSON.stringify({operationId,action,...input})});
    assert.equal(res.status,200);
    return res.json();
  }
  const bytes=Buffer.from("first");
  await upload("begin",{name:"review.txt",mediaType:"text/plain",sessionId:sid,byteLength:bytes.length,
    sha256:createHash("sha256").update(bytes).digest("hex")});
  await upload("append",{data:bytes.toString("base64"),offset:0});
  const {attachment}=await upload("finish");
  const sourceFile=join(home.root,"gateway","attachments",attachment.createdAt.slice(0,7),attachment.id+".txt");
  assert.deepEqual(await readFile(sourceFile),bytes);
  await writeFile(sourceFile,"other");
  const changed=await api(home,"delegations",{...payload,operationId:"changed",attachmentIds:[attachment.id]},409);
  assert.equal(changed.code,"SOURCE_CHANGED");
  assert.equal((await api(home,list)).delegations.length,1);

  await work.close();
  const pending={...payload,operationId:"pending-1"};
  assert.equal((await api(home,"delegations",pending)).delegation.state,"staged");
  const cancel="delegations/pending-1/cancel";
  await api(home,cancel,{gatewayId:a,sessionId:"codex:not-the-sender"},404);
  const cancelled=await api(home,cancel,{gatewayId:a,sessionId:sid});
  assert.equal(cancelled.delegation.state,"cancelled");
  assert.equal((await api(home,"delegations",pending)).delegation.state,"cancelled");
  assert.equal(work.taps.antigravity.length,1);
});
