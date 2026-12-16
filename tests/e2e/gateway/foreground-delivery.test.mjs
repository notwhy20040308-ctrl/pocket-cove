import {fixture,id,row,jsonl,at} from "./fixture.mjs";
import {createGateway} from "../../../gateway/create-gateway.mjs";
import {readFile,appendFile} from "node:fs/promises";
import {test} from "node:test";
import assert from "node:assert/strict";

test("phone can send, recover a lost response and read a reply while an activity and foreground directory refresh overlap", {timeout:15000},async t=>{
  const wait=Promise.withResolvers(), started=Promise.withResolvers();
  const g=await fixture(t,{},async config=>{
    const host=await createGateway(config);
    const adapter=host.registry.parse("codex:"+id).platform.session;
    const original=adapter.activitySource.bind(adapter);
    adapter.activitySource=async(...args)=>{
      started.resolve();
      await wait.promise;
      return original(...args);
    };
    return host;
  });
  const api="/m/v1/json/";
  const path=api+"agents/sessions/"+encodeURIComponent("codex:"+id)+"/messages";
  const payload={operationId:"resume-one",mode:"queue",text:"check a single submission"};
  const post=()=>g.fetcher(path,{method:"POST",headers:{"content-type":"application/json"},body:JSON.stringify(payload)});
  const action="example";
  const event=(type,data,n)=>({type,timestamp:at(n),payload:data});
  await appendFile(g.codexLog,jsonl([
    event("event_msg",{type:"task_started",turn_id:"initial"},27),
    row("user","initial","question",28),
    event("response_item",{type:"function_call",call_id:action,name:"exec_command",arguments:JSON.stringify({cmd:"echo example"})},29),
    event("response_item",{type:"function_call_output",call_id:action,output:"example"},30),
    event("event_msg",{type:"task_complete",turn_id:"initial"},31),
  ]));
  const pending=g.fetcher(path+"?view=activity&activityId="+action+"&includeOutput=1");
  try {
    await Promise.race([started.promise,pending.then(r=>assert.fail("detail returned early: "+r.status))]);
    const directory=g.fetcher(api+"agents/sessions?agent=all&limit=40");
    const first=await post();
    assert.equal(first.status,202);
    await first.arrayBuffer(); // simulate an acknowledgement lost before the client applies it
    const receipt=await g.fetcher(api+"operations/"+payload.operationId);
    assert.equal(receipt.status,200);
    const reference=(await receipt.json()).reference;
    assert.ok(reference);
    const repeat=await post();
    assert.equal((await repeat.json()).reference,reference);
    const delivered=(await readFile(g.queue,"utf8")).trim().split("\n").map(JSON.parse);
    assert.equal(delivered.length,1);
    const user=row("user",delivered[0].text,"input",33);
    const reply=row("assistant","received once","reply",34);
    reply.payload.phase="final_answer";
    for(const item of [user,reply]) item.payload.internal_chat_message_metadata_passthrough={turn_id:"resume-turn"};
    await appendFile(g.codexLog,jsonl([
      event("event_msg",{type:"task_started",turn_id:"resume-turn"},32),user,reply,
      event("event_msg",{type:"task_complete",turn_id:"resume-turn",last_agent_message:"received once"},35),
    ]));
    const history=await (await g.fetcher(path+"?limit=5")).json();
    assert.equal(history.messages.filter(m=>m.role==="user" && m.reference===reference).length,1);
    assert.equal(history.messages.at(-1).text,"received once");
    assert.equal(history.messages.at(-1).turnId,"resume-turn");
    assert.equal((await directory).status,200);
  } finally {
    wait.resolve();
  }
  const detail=await pending;
  assert.equal(detail.status,200);
  assert.equal((await detail.json()).activity.id,action);
});
