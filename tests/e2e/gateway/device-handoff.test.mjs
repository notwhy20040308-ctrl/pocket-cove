import assert from "node:assert/strict";
import { test } from "node:test";
import { execFile, spawn } from "node:child_process";
import { createInterface } from "node:readline";
import { promisify } from "node:util";
import { fileURLToPath } from "node:url";
import { appendFile, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import { fixture, id, agId, at, key, jsonl } from "./fixture.mjs";
import { openOutbox, runOne } from "../../../gateway/tools/device-handoff/outbox.mjs";

async function pair(t) {
  const home = await fixture(t);
  const module = process.env.POCKET_FIXTURE_TARGET;
  const factory = module ? (await import(pathToFileURL(module))).createGateway : undefined;
  const work = await fixture(t, {}, factory);
  await work.close();
  await work.start({ antigravityBridge: { sessions: new Set([agId]), url: work.bridge } });
  async function getId(g) {
    return (await (await g.fetcher("/api/health?readonly=1")).json()).gatewayId;
  }
  const a = await getId(home), b = await getId(work);
  assert.ok(a && b && a !== b);
  const peers = {
    [a]: { urls: [home.url()], appKey: key },
    [b]: { urls: [work.url()], appKey: key },
  };
  const source = { gatewayId:a, sessionId:"codex:" + id };
  const target = { gatewayId:b, sessionId:"antigravity:" + agId };
  const spool = join(home.root, "outbox");
  const box = openOutbox(spool);
  t.after(() => box.close());
  return { home, work, box, peers, source, target, spool };
}

test("staged work survives loss of the upload acknowledgement, duplicate submit, restart and lost send response", async t => {
  const { home, work, source, target, peers, box, spool } = await pair(t);
  const file = join(home.root, "review.txt");
  const original = Buffer.alloc(100000, 65);
  await writeFile(file, original);
  const input = { id:"review-1", source, target, text:"请检查文件", files:[file] };
  await box.submit(input);
  await box.submit(input);
  await assert.rejects(box.submit({ ...input, text:"另一条" }));
  const posted = [];
  let loseChunk = true, loseSend = true;
  const request = async (url, init) => {
    const res = await fetch(url, init);
    if (init.body) {
      const payload = JSON.parse(init.body);
      if (payload.action === "append") {
        posted.push(payload.offset);
        if (loseChunk) { loseChunk = false; await res.text(); throw Error("dropped"); }
      }
      if (url.endsWith("/messages") && loseSend) {
        loseSend = false;
        assert.equal(payload.isolated,true);
        await res.text();
        throw Error("response lost");
      }
    }
    return res;
  };
  assert.equal((await runOne(box, input.id, peers, request)).state, "staged");
  assert.deepEqual(posted, [0]);
  await writeFile(file, "edited after enqueue");
  box.close();
  const resumed = openOutbox(spool);
  t.after(() => resumed.close());
  const step = () => runOne(resumed, input.id, peers, request);
  assert.equal((await step()).state, "checking");
  assert.deepEqual(posted, [0, 65536]);
  assert.equal(work.taps.antigravity.length, 1);
  const sent = work.taps.antigravity[0];
  assert.match(sent.text, /请检查文件/);
  const path = sent.text.match(/review\.txt ([^\r\n]+)/)[1];
  assert.deepEqual(await readFile(path), original);
  const pending = await step();
  assert.equal(pending.state, "checking", "丢应答后不能仅凭同号回执认领任务");
  await appendFile(work.agLog, jsonl([
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(4),step_index:13,execution_id:"execution-1",content:sent.text},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(5),step_index:14,execution_id:"execution-1",content:"still working",tool_calls:[{name:"test"}]},
  ]));
  assert.equal((await step()).state, "running");
  await assert.rejects(readFile(home.queue),{code:"ENOENT"});
  await appendFile(work.agLog, jsonl([
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(6),step_index:15,execution_id:"execution-1",content:"报告合格"},
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(7),step_index:16,execution_id:"execution-2",content:"另一轮"},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(8),step_index:17,execution_id:"execution-2",content:"无关结果"},
  ]));
  const done = await step();
  assert.equal(done.state, "return_accepted", JSON.stringify(done));
  assert.equal(done.targetState,"completed");
  assert.equal(done.turnId,"ag-13");
  await step();
  assert.equal(work.taps.antigravity.length,1);
  const returns = (await readFile(home.queue,"utf8")).trim().split("\n").map(JSON.parse);
  assert.equal(returns.length,1);
  assert.match(returns[0].text,/报告合格/);
  assert.ok(returns[0].text.includes("[查看目标会话](conversation://gateway/" + target.gatewayId + "/" + target.sessionId + ")"));
  assert.doesNotMatch(returns[0].text,/无关结果|still working/);
  const confirmed = await runOne(resumed, input.id, peers, async (url, init) => {
    if(!url.endsWith("/api/operations/"+done.returnId)) return fetch(url,init);
    return Response.json({operationId:done.returnId,sessionId:source.sessionId,receiptState:"applied"},
      {headers:{"x-pocket-gateway-id":source.gatewayId}});
  });
  assert.equal(confirmed.state,"returned");
});

test("offline destination cannot be replaced by a different gateway with an identical session ID", async t => {
  const { box, peers, source, target, work, home } = await pair(t);
  const input = { id:"route", target:{...target, sessionId:source.sessionId}, text:"hello" };
  await box.submit(input);
  peers[target.gatewayId].urls = [home.url()];
  assert.equal((await runOne(box,input.id,peers)).state,"staged");
  assert.equal(box.cancel(input.id).state,"cancelled");
  peers[target.gatewayId].urls = [work.url()];
  assert.equal((await runOne(box,input.id,peers)).state,"cancelled");
  assert.equal(work.taps.antigravity.length,0);
  await assert.rejects(readFile(home.queue),{code:"ENOENT"});
});

test("terminal delivery is distinct from a completed review and an error is not a successful result",async t=>{
  const {box,peers,target}=await pair(t);
  for (const [id, turnOutcome, state] of [["delivered",null,"checking"],["failed","error","failed"]]) {
    await box.submit({id,target,text:"check"});
    const job=await runOne(box,id,peers,(url,init)=>url.endsWith("/messages")
      ? Response.json({operationId:id,sessionId:target.sessionId,receiptState:"completed",turnOutcome},
        {headers:{"x-pocket-gateway-id":target.gatewayId}})
      : fetch(url,init));
    assert.equal(job.state,state);
  }
});

test("missing receipt after a possible send never triggers automatic re-post", async t => {
  const { box, peers, target } = await pair(t);
  await box.submit({id:"lost",target,text:"one"});
  let writes=0;
  const loss = async (url,init) => {
    if (init.body) { writes++; throw Error("connection lost"); }
    return fetch(url,init);
  };
  for (let i=0;i<3;i++) assert.equal((await runOne(box,"lost",peers,loss)).state,"checking");
  assert.equal(writes,1);
});

test("two controllers only dispatch once, repeated file delivery reuses confirmed bytes on this gateway",async t=>{
  const {box,peers,target,work,home,spool} = await pair(t);
  const second = openOutbox(spool);
  t.after(()=>second.close());
  const file=join(home.root,"reused.txt");
  await writeFile(file,"content");
  const item={id:"one",target,text:"look",files:[file]};
  await box.submit(item);
  await Promise.all([runOne(box,item.id,peers),runOne(second,item.id,peers)]);
  await runOne(box,item.id,peers);
  assert.equal(work.taps.antigravity.length,1);
  await box.submit({...item,id:"two"});
  let chunks=0;
  await runOne(box,"two",peers,async(url,init)=>{
    if(init.body && JSON.parse(init.body).action==="append") chunks++;
    return fetch(url,init);
  });
  assert.equal(chunks,0);
  assert.equal(work.taps.antigravity.length,2);
});

test("agent CLI imports a pairing file without echoing keys and runs a queued handoff outside the UI",async t=>{
  const {home, work, target} = await pair(t);
  const profile = join(home.root,"peers.json"), file = join(home.root,"pair.txt");
  const cli = fileURLToPath(new URL("../../../gateway/tools/device-handoff/cli.mjs", import.meta.url));
  async function call(...args) {
    const {stdout} = await promisify(execFile)(process.execPath,[cli,...args,"--profile",profile]);
    assert.ok(!stdout.includes(key));
    return JSON.parse(stdout.trim());
  }
  await writeFile(file,"pocketcove://pair?" + new URLSearchParams({gid:target.gatewayId,key,lan:work.url()}));
  await assert.rejects(call("pair","--connection-file",file,"--url",home.url(),"--alias","work"));
  const paired = await call("pair","--connection-file",file,"--alias","work");
  assert.equal(paired.gatewayId,target.gatewayId);
  assert.ok(!(await readFile(profile,"utf8")).includes(key));
  const href = "conversation://gateway/" + target.gatewayId + "/" + target.sessionId;
  assert.equal((await call("link","--gateway","work","--session",target.sessionId)).href,href);
  const noAlias = await call("submit","--id","by-link","--to",href,"--text","check","--stage");
  assert.deepEqual(noAlias.target, target);
  await assert.rejects(call("submit","--id","wrong-device","--to",href.replace(target.gatewayId,"11111111-2222-4333-8444-555555555555"),"--text","check","--stage"));
  await assert.rejects(call("submit","--id","no-device","--to","conversation://" + target.sessionId,"--text","check","--stage"));
  await call("cancel","--id","by-link");
  await call("bind","--alias","reviewer","--gateway","work","--session",target.sessionId);
  const directory = await call("directory");
  assert.equal(directory.gateways[0].connectionLoaded,true);
  assert.deepEqual(directory.destinations,[{alias:"reviewer", ...target}]);
  assert.ok(!JSON.stringify(directory).includes(file));
  const item = await call("submit","--id","tool-one","--to","reviewer","--text","check","--stage");
  assert.equal(item.state,"staged");
  assert.equal(item.autoResumeUntil,null);
  assert.deepEqual(await call("run","--once"),[]);
  assert.equal(work.taps.antigravity.length,0);
  await call("bind","--alias","reviewer","--gateway","work","--session","codex:"+id,"--duty","复审");
  const changed = await call("directory");
  assert.equal(changed.destinations[0].duty,"复审");
  assert.equal(changed.destinations[0].sessionId,"codex:"+id);
  assert.deepEqual((await call("status","--id","tool-one")).target,target);
  assert.equal(work.taps.antigravity.length,0);
  assert.equal((await call("run","--id","tool-one","--once")).state,"accepted");
  await call("run","--id","tool-one","--once");
  assert.equal(work.taps.antigravity.length,1);
  await call("submit","--id","cancel-one","--to","reviewer","--text","cancel","--stage");
  await call("cancel","--id","cancel-one");
  assert.equal((await call("run","--id","cancel-one","--once")).state,"cancelled");
});

test("a coordinator hands a file to the paired reviewer and receives the result after submit exits", async t => {
  const {home, work, source, target} = await pair(t);
  const profile = join(home.root, "directory.json");
  const cli = fileURLToPath(new URL("../../../gateway/tools/device-handoff/cli.mjs", import.meta.url));
  async function call(...args) {
    const {stdout} = await promisify(execFile)(process.execPath, [cli, ...args, "--profile", profile]);
    return JSON.parse(stdout);
  }
  for (const [name, peer, owner, alias] of [["home", home, source, "lead"], ["work", work, target, "reviewer"]]) {
    const path = join(home.root, name + "-link.txt");
    await writeFile(path, "pocketcove://pair?" + new URLSearchParams({gid:owner.gatewayId, key, lan:peer.url()}));
    await call("pair", "--alias", name, "--connection-file", path);
    await call("bind", "--gateway", name, "--alias", alias, "--session", owner.sessionId);
  }
  const file = join(home.root, "report.txt");
  const requestId = "review-001";
  await writeFile(file, "version-1");
  const request = await call("submit", "--id", requestId, "--to", "reviewer", "--from", "lead",
    "--file", file, "--text", "检查并回报发现");
  const observer = openOutbox(join(home.root, "device-outbox"));
  t.after(() => {
    try { observer.save(observer.get(requestId), {runner:"fixture-finished", watchUntil:0}); }
    finally { observer.close(); }
  });
  assert.equal(request.state, "staged");
  assert.deepEqual(request.target, target);
  assert.deepEqual(request.source, source);
  async function until(predicate) {
    const end = Date.now() + 12000;
    while (!predicate() && Date.now() < end) await new Promise(resolve => setTimeout(resolve, 200));
    assert.ok(predicate(), observer.get(requestId).state);
  }
  await until(() => work.taps.antigravity.length === 1);
  const sent = work.taps.antigravity[0];
  assert.equal(await readFile(sent.text.match(/report\.txt ([^\r\n]+)/)[1], "utf8"), "version-1");
  await appendFile(work.agLog, jsonl([
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(4),step_index:13,execution_id:"review-001",content:sent.text},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(5),step_index:14,execution_id:"review-001",content:"review complete"},
  ]));
  await until(() => observer.get(requestId).state === "return_accepted");
  const result = await call("result", "--id", requestId);
  assert.equal(result.answer, "review complete");
  assert.equal(result.turnId, "ag-13");
  const returns = (await readFile(home.queue, "utf8")).trim().split("\n").map(JSON.parse);
  assert.equal(returns.length, 1);
  assert.match(returns[0].text, /review complete/);
  assert.equal(work.taps.antigravity.length, 1);
});

test("desktop pairing entry connects a profile including paths with spaces, no task is dispatched", {
  skip: !process.env.POCKET_PAIR_PYTHON,
},async t=>{
  const {home, work, target} = await pair(t);
  const profile = join(home.root,"local user","peer.json");
  const file = join(home.root,"工位 配对.txt");
  await writeFile(file,"pocketcove://pair?" + new URLSearchParams({gid:target.gatewayId,key,ts:work.url(),pub:home.url()}));
  const script = fileURLToPath(new URL("../../../gateway/tools/device-handoff/pair.pyw",import.meta.url));
  const {stdout}=await promisify(execFile)(process.env.POCKET_PAIR_PYTHON,["-B","-X","utf8","-c",
    "import runpy,sys;print(runpy.run_path(sys.argv[1])['configure']('work',sys.argv[2],'','reviewer',sys.argv[3]))",
    script,file,target.sessionId], {env:{...process.env,AGENT_POCKET_HANDOFF_PROFILE:profile}});
  assert.ok(stdout.includes(target.gatewayId.slice(0,12)) && !stdout.includes(key));
  const saved=JSON.parse(await readFile(profile,"utf8"));
  assert.deepEqual(saved.destinations.reviewer,target);
  assert.deepEqual(saved.gateways[target.gatewayId].urls,[work.url()]);
  assert.equal(work.taps.antigravity.length,0);
});

test("an operation conflict never takes ownership of someone else's receipt",async t=>{
  const {box,peers,target,source,work,home}=await pair(t);
  const existing=await work.send(target.sessionId,"another task","duplicate");
  assert.equal(existing.status,202);
  await box.submit({id:"duplicate",text:"new task",target,source});
  const first=await runOne(box,"duplicate",peers);
  assert.equal(first.reason,"OP_CONFLICT");
  assert.equal(first.state,"rejected");
  assert.equal((await runOne(box,"duplicate",peers)).state,"rejected");
  assert.equal(work.taps.antigravity.length,1);
  await assert.rejects(readFile(home.queue),{code:"ENOENT"});
});

test("lost conflict cannot bind another receipt with the same id",async t=>{
  const {box,peers,target,work}=await pair(t);
  assert.equal((await work.send(target.sessionId,"different","same-id")).status,202);
  await box.submit({id:"same-id",text:"new",target});
  await runOne(box,"same-id",peers,async(url,init)=>{
    const res=await fetch(url,init);
    if(init.body){assert.equal(res.status,409);await res.text();throw Error("lost");}
    return res;
  });
  const result=await runOne(box,"same-id",peers);
  assert.equal(result.state,"checking");
  assert.equal(result.reference,undefined);
  assert.equal(work.taps.antigravity.length,1);
});

test("a long result still fits the return gateway and is preserved in the outbox",async t=>{
  const {box,peers,target,source,home}=await pair(t);
  const item=await box.submit({id:"long",text:"read",source,target});
  box.save(item,{state:"return_staged",answer:"😀".repeat(6000)});
  const result=await runOne(box,"long",peers);
  assert.equal(result.state,"return_accepted");
  const message=JSON.parse(await readFile(home.queue,"utf8")).text;
  assert.match(message,/摘录/);
  assert.ok(!message.includes("�") && message.isWellFormed());
  assert.equal(box.get("long").answer.length,12000);
});

test("a delayed reply spanning the sixth history page is checked without replay",async t=>{
  const {box,peers,target}=await pair(t);
  const job=await box.submit({id:"deep",text:"check",target});
  box.save(job,{state:"checking",attempted:Date.now()});
  const http=(url,init)=>{
    assert.ok(!init.body);
    if(!url.includes("/messages?"))return fetch(url,init);
    const index=Number(new URL(url).searchParams.get("before")||1);
    const messages=index===6 ? [{role:"user",turnId:"same",text:job.marker+"\ncheck"}] :
      index===4 ? [{role:"assistant",turnId:"same",status:"final",meta:{phase:"final_answer"},text:"deep answer"}] : [];
    return Response.json({messages,nextBefore:index<6?index+1:null},{headers:{"x-pocket-gateway-id":target.gatewayId}});
  };
  assert.equal((await runOne(box,"deep",peers,http)).state,"checking");
  assert.equal((await runOne(box,"deep",peers,http)).answer,"deep answer");
});

test("a final answer missing the native execution binding remains unconfirmed",async t=>{
  const {box,peers,target,work,source,home}=await pair(t);
  await box.submit({id:"unbound",target,source,text:"check"});
  await runOne(box,"unbound",peers);
  await appendFile(work.agLog,jsonl([
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(4),step_index:13,content:work.taps.antigravity[0].text},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(5),step_index:14,content:"unbound"},
  ]));
  const result=await runOne(box,"unbound",peers);
  assert.equal(result.state,"checking");
  assert.equal(result.reason,"AMBIGUOUS_TURN");
  await assert.rejects(readFile(home.queue),{code:"ENOENT"});
});

test("a controller takeover during POST cannot erase an explicit rejection",async t=>{
  const {box,peers,target}=await pair(t);
  const job=await box.submit({id:"takeover",text:"check",target});
  let posts=0;
  const dispatch=()=>runOne(box,job.id,peers,async(url,init)=>{
    if(!init.body)return fetch(url,init);
    posts++;
    box.save(box.get(job.id),{runner:"new-controller"});
    return Response.json({error:"REJECTED_INPUT"},{status:422,headers:{"x-pocket-gateway-id":target.gatewayId}});
  });
  assert.equal((await dispatch()).state,"rejected");
  assert.equal((await dispatch()).reason,"REJECTED_INPUT");
  assert.equal(posts,1);
});

test("a running watcher follows a corrected address only for the original gateway", {timeout:18000}, async t=>{
  const {home, work, target, peers, box, spool}=await pair(t);
  const path=join(home.root,"routes.json");
  const conn=join(home.root,"work-link.json");
  const cli=fileURLToPath(new URL("../../../gateway/tools/device-handoff/cli.mjs",import.meta.url));
  const setRoutes=gateways=>writeFile(path,JSON.stringify({outbox:spool,destinations:{},gateways}));
  const entry={alias:"work",connectionFile:conn};
  await writeFile(conn,JSON.stringify({appKey:key,gatewayId:target.gatewayId}));
  await setRoutes({[target.gatewayId]:{...entry,urls:[home.url()]}});
  await box.submit({target,text:"check",id:"update-route",automatic:false});
  const worker=spawn(process.execPath,[cli,"run","--id","update-route","--profile",path],
    {windowsHide:true,stdio:["ignore","pipe","ignore"]});
  const lines=createInterface({input:worker.stdout});
  t.after(()=>{lines.close(); if (worker.exitCode===null) worker.kill();});
  const events=lines[Symbol.asyncIterator]();
  const next=async()=>JSON.parse((await events.next()).value);
  assert.equal((await next()).reason,"GATEWAY_MISMATCH");
  await setRoutes({});
  assert.equal((await next()).reason,"TARGET_NOT_CONFIGURED");
  assert.equal(work.taps.antigravity.length,0);
  await setRoutes({[target.gatewayId]:{...entry,urls:peers[target.gatewayId].urls}});
  assert.equal((await next()).state,"accepted");
  assert.equal(work.taps.antigravity.length,1);
  assert.equal(home.taps.antigravity.length,0);
});

test("gateway restart picks up only its own automatic jobs without replaying a lost POST", async t=>{
  const {home, work, target, source, peers, box, spool}=await pair(t);
  const path=join(home.root,"boot.json");
  const keyFile=join(home.root,"work.json");
  await writeFile(keyFile,JSON.stringify({appKey:key,gatewayId:target.gatewayId}));
  await writeFile(path,JSON.stringify({
    outbox:spool, destinations:{}, gateways:{
      [source.gatewayId]:{alias:"home",urls:peers[source.gatewayId].urls,connectionFile:home.configFile},
      [target.gatewayId]:{alias:"work",urls:peers[target.gatewayId].urls,connectionFile:keyFile},
    },
  }));
  const op={target,text:"check",automatic:true};
  await box.submit({...op,id:"automatic"});
  await box.submit({...op,id:"manual",automatic:false});
  await box.submit({...op,id:"aborted"});
  box.cancel("aborted");
  const stale=await box.submit({...op,id:"stale"});
  box.save(stale,{watchUntil:Date.now()-1});
  await box.submit({...op,id:"unknown"});
  await runOne(box,"unknown",peers,async(url,init)=>{
    if (init.body) throw Error("POST response lost");
    return fetch(url,init);
  });
  const { resumeHandoffs }=await import("../../../gateway/tools/device-handoff/resume.mjs");
  const identity={stateDir:join(home.root,"gateway"),configFile:home.configFile};
  assert.equal(await resumeHandoffs({...identity,configFile:keyFile},path),undefined);
  assert.equal(work.taps.antigravity.length,0);
  const worker=await resumeHandoffs(identity,path);
  assert.ok(worker);
  const limit=Date.now()+8000;
  while (box.get("automatic").state!=="accepted" && Date.now()<limit)
    await new Promise(resolve=>setTimeout(resolve,150));
  for(const id of ["automatic","unknown"]) {
    const job=box.get(id);
    box.save(job,{runner:"stopped-for-fixture"});
  }
  assert.equal(box.get("automatic").state,"accepted");
  assert.equal(box.get("manual").state,"staged");
  assert.equal(box.get("aborted").state,"cancelled");
  assert.equal(box.get("stale").state,"staged");
  assert.equal(box.get("unknown").state,"checking");
  assert.equal(work.taps.antigravity.length,1);
  await new Promise((resolve,reject)=>worker.once("exit",code=>code===0 ? resolve() : reject(Error("worker failed"))));
});

test("an expired receipt can recover only by the original marker and exact turn",async t=>{
  const {box,peers,target,work}=await pair(t);
  const job=await box.submit({id:"late",target,text:"read"});
  await runOne(box,"late",peers);
  const retry=()=>runOne(box,"late",peers,async(url,init)=>
    url.includes("/api/operations/") ? Response.json({error:"OPERATION_NOT_FOUND"},
      {status:404,headers:{"x-pocket-gateway-id":target.gatewayId}}) : fetch(url,init));
  const turn=(text,idx)=>[
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(idx),step_index:idx,execution_id:"matching-"+idx,content:text},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(idx+1),step_index:idx+1,execution_id:"matching-"+idx,content:"answer "+idx},
  ];
  await appendFile(work.agLog,jsonl(turn("unrelated quote: "+job.marker,20)));
  assert.equal((await retry()).state,"checking");
  await appendFile(work.agLog,jsonl(turn(work.taps.antigravity[0].text,22)));
  const completed=await retry();
  assert.equal(completed.state,"completed");
  assert.equal(completed.answer,"answer 22");
  assert.equal(work.taps.antigravity.length,1);
});
