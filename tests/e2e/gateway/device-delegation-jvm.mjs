// The JVM drives the mobile route. This fixture controls only the two local
// gateways and their network faults once the simulated phone has gone away.
import { readFile, writeFile, appendFile } from "node:fs/promises";
import { createHash } from "node:crypto";
import { createInterface } from "node:readline";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { at, fixture, key, id, agId, jsonl, local, row } from "./fixture.mjs";
import { openOutbox } from "../../../gateway/tools/device-handoff/outbox.mjs";

const cleanup = [];
const t = { after: f => cleanup.push(f) };
const emit = data => console.log("DELEGATION " + JSON.stringify(data));
async function until(read) {
  const deadline = Date.now() + 25000;
  do {
    const value = await read();
    if (value) return value;
    await delay(200);
  } while (Date.now()<deadline);
  throw Error("Timed out waiting for computer handoff");
}
const gateway = async site => (await (await site.fetcher("/api/health?readonly=1")).json()).gatewayId;
const work = await fixture(t);
const home = await fixture(t);
const a = await gateway(home), b = await gateway(work);
const path = join(home.root,"profile.json");
const offsets = [];
let restarted = false;
const restart = async () => {
  await work.close();
  await work.start({antigravityBridge:{sessions:new Set([agId]),url:work.bridge}});
};
const proxy = await local(async (req,res)=>{
  try {
    const buffers=[];
    for await (const chunk of req) buffers.push(chunk);
    const body=Buffer.concat(buffers);
    const {input,action}=JSON.parse(body);
    const response=await fetch(work.url()+req.url,{method:"POST",body,
      headers:{"x-pocket-handoff":req.headers["x-pocket-handoff"],"content-type":"application/json"}});
    const data=await response.text();
    if(action==="upload" && input.action==="append") {
      offsets.push(input.offset);
      if (!restarted && response.ok) {
        await restart();
        restarted=true;
        res.destroy(); // first 64 KiB committed, acknowledgement lost
        return;
      }
    }
    res.writeHead(response.status,{"x-pocket-gateway-id":b,"content-type":"application/json"}).end(data);
  } catch { res.destroy(); }
});
let box;
try {
  await restart();
  await home.close();
  await writeFile(home.configFile,JSON.stringify({appKey:key}));
  await home.start({handoffProfile:path,discoverCollaborationPeers:async()=>[
    {gatewayId:b,name:"work",address:"127.0.0.1",port:new URL(proxy.url).port},
  ]});
  const manage=async (site,input)=>{
    const response=await site.fetcher("/m/v1/json/device/collaboration",{method:"POST",
      headers:{"content-type":"application/json"},body:JSON.stringify(input)});
    if(!response.ok) throw Error("Fixture collaboration failed: "+(await response.json()).code);
    return response.json();
  };
  const {linkKey}=await manage(work,{gatewayId:b,peerId:a,action:"grant"});
  await manage(home,{gatewayId:a,peerId:b,action:"connect",linkKey});
  box=openOutbox(join(home.root,"device-outbox"));
  emit({a,b,key,url:home.url(),from:"codex:"+id,to:"antigravity:"+agId});
  for await (const command of createInterface({input:process.stdin})) {
    if (command==="stop") break;
    const sent=await until(()=>work.taps.antigravity[0]);
    const file=sent.text.match(/review\.bin ([^\r\n]+)/)[1];
    const digest=createHash("sha256").update(await readFile(file)).digest("hex");
    const original=await readFile(path,"utf8");
    const offline=JSON.parse(original);
    offline.gateways[a].urls=[];
    await writeFile(path,JSON.stringify(offline));
    await appendFile(work.agLog,jsonl([
      {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(5),step_index:13,execution_id:"execution-411",content:sent.text},
      {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(6),step_index:14,execution_id:"execution-411",content:"review complete"},
    ]));
    let revision=-1;
    await until(()=>{
      const job=box.get(command);
      if (job.revision !== revision) {
        revision=job.revision;
        console.error("Watcher",job.state,job.reason,job.turnId,offsets);
      }
      return job.state==="return_staged" && job.reason==="TARGET_UNREACHABLE";
    });
    await writeFile(path,original);
    const returned=await until(()=>readFile(home.queue,"utf8").catch(()=>null));
    await until(()=>box.get(command).state==="return_accepted");
    const echo=row("user",JSON.parse(returned.trim()).text,"echo",33);
    echo.payload.internal_chat_message_metadata_passthrough={turn_id:"source-turn"};
    await appendFile(home.codexLog,jsonl([
      {type:"event_msg",timestamp:at(32),payload:{type:"task_started",turn_id:"source-turn"}},echo,
      {type:"event_msg",timestamp:at(34),payload:{type:"task_complete",turn_id:"source-turn"}},
    ]));
    const result=await home.fetcher("/api/agents/sessions/codex%3A"+id+"/messages?limit=5");
    const messages=(await result.json()).messages;
    const visible=messages.filter(m=>m.role==="user" && m.reference===box.get(command).returnReference);
    if (visible.length!==1 || visible[0].operationId!==box.get(command).returnId) throw Error("Return operation missing from source history");
    await until(()=>box.get(command).state==="returned");
    emit({offsets,restarted,digest,returned,visible:visible.length,posts:work.taps.antigravity.length});
  }
} finally {
  if (box) {
    for (const job of box.resumable()) box.save(job,{runner:"fixture-done",watchUntil:0});
    box.close();
  }
  await proxy.close();
  for (const close of cleanup.reverse()) await close();
}
