import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { once } from "node:events";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { nativeHistory } from "../gateway/adapters/antigravity/native-history.mjs";

const sid = "ask-fixture", key = "iss236-fixture", at = "2026-12-01T02:40:38Z";
const pack = (...fields) => Buffer.concat(fields);
function uint(n) {
  const bytes = [];
  while (n >= 128) { bytes.push(n % 128 + 128); n = Math.floor(n / 128); }
  return Buffer.from([...bytes, n]);
}
function f(tag, raw) {
  if (typeof raw === "number") return pack(uint(tag * 8), uint(raw));
  const bytes = Buffer.from(raw);
  return pack(uint(tag * 8 + 2), uint(bytes.length), bytes);
}
const opt = (id, label) => f(2, pack(f(1,id), f(2,label)));
const questions = pack(
  f(1,pack(f(1,"方向"),opt("one","跨屏拖动"),f(4,"one"),f(5,"方向1是好的"))),
  f(1,pack(f(1,"发光"),opt("a","青色"),opt("b","柔光"),f(3,1),f(4,"b"),f(4,"a"),f(5,"霓虹光得调整下"))),
  f(1,pack(f(1,"还有建议"),f(6,1))),
);
function ask(response, primary=true, tool="ask_question") {
  const evidence = f(5,f(4,f(2,tool)));
  return response ? pack(evidence, primary ? f(147,f(2,f(22,response))) : f(140,f(2,f(6,f(2,response))))) : evidence;
}
const meta = f(8,f(1,1796092838));
async function fixture(t) {
  const root=await mkdtemp(join(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir(),"ag-answers-"));
  const brain=join(root,"brain"), logs=join(brain,sid,".system_generated","logs");
  await Promise.all([mkdir(logs,{recursive:true}),mkdir(join(root,"conversations"))]);
  const file=join(root,"conversations",sid+".db"), db=new DatabaseSync(file);
  t.after(()=>db.close());
  db.exec("CREATE TABLE trajectory_meta(cascade_id); CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type,status,metadata,step_payload)");
  db.prepare("INSERT INTO trajectory_meta VALUES (?)").run(sid);
  const step=db.prepare("INSERT OR REPLACE INTO steps VALUES(?,?,?,?,?)");
  return {db,file,root,brain,log:join(logs,"transcript.jsonl"),step:(i,status,body,type=132,metadata=meta)=>step.run(i,type,status,metadata,body)};
}
const expected={version:1,cancelled:false,items:[
  {prompt:"方向",mode:"single",selectedLabels:["跨屏拖动"],writeInText:"方向1是好的",skipped:false},
  {prompt:"发光",mode:"multi",selectedLabels:["柔光","青色"],writeInText:"霓虹光得调整下",skipped:false},
  {prompt:"还有建议",mode:"text",selectedLabels:[],writeInText:"",skipped:true},
]};
function verify(m,idx) {
  assert.deepEqual([m.id,m.role,m.kind,m.status,m.createdAt],["ag-"+idx,"user","question_answer","final","2026-12-01T02:40:38.000Z"]);
  assert.deepEqual(m.meta.questionAnswer,expected);
  assert.match(m.text,/已选：柔光、青色\n补充：霓虹光得调整下/);
  assert.match(m.text,/还有建议\n已跳过/);
}

test("native history tracks an in-place answer without blocking later messages or losing the resume token",async t=>{
  const {file,step}=await fixture(t);
  step(1,5,ask());
  step(2,3,f(20,f(8,"仍可读取后续消息")),15);
  step(3,3,ask(questions,true,"other_tool"));
  step(4,3,ask(pack(f(1,f(1,"未作答")))));
  const page=opts=>nativeHistory(file,sid,{...opts});
  const first=page();
  assert.deepEqual(first.messages.map(m=>m.id),["ag-2"]);
  assert.match(first.latestEventId,/\.5~1$/);
  step(1,3,ask(questions,false));
  step(5,6,ask());
  step(6,7,ask());
  const change=page({after:first.latestEventId,limit:1});
  verify(change.events[0].message,1);
  const more=page({after:change.events[0].id});
  assert.deepEqual(more.events.map(e=>e.message.id),["ag-5"]);
  assert.deepEqual(more.events[0].message.meta.questionAnswer,{version:1,cancelled:true,items:[]});
  assert.equal(page({after:more.next}).events.length,0);
  const recent=page({limit:1});
  assert.equal(recent.messages[0].id,"ag-5");
  assert.deepEqual(page({before:recent.nextBefore}).messages.map(m=>m.id),["ag-1","ag-2"]);
});

test("exported GENERIC captions use SQLite answers in HTTP history and SSE via the original cursor",async t=>{
  const f=await fixture(t);
  const row=(step_index,type,source,content)=>JSON.stringify({step_index,type,source,status:"DONE",created_at:at,content})+"\n";
  await writeFile(f.log,row(1,"USER_INPUT","USER_EXPLICIT","开始"));
  const gateway=await createGateway({appKey:key,stateDir:f.root,codexHome:f.root,antigravityBrain:f.brain,
    antigravityUsageSnapshot:null,usageHeatmapPrewarm:false,streamWindowMs:30});
  t.after(()=>gateway.close());
  gateway.server.listen(0,"127.0.0.1");await once(gateway.server,"listening");
  const url="http://127.0.0.1:"+gateway.server.address().port+"/api/agents/sessions/antigravity%3A"+sid;
  const get=(path,options={})=>fetch(url+path,{...options,headers:{"X-Pocket-App-Key":key,...options.headers}});
  const initial=await (await get("/messages")).json();
  f.step(2,3,ask(questions));
  await appendFile(f.log,row(2,"GENERIC","MODEL","A1: native export carrying a lossy caption"));
  const live=await get("/stream",{headers:{"Last-Event-ID":initial.latestEventId},signal:AbortSignal.timeout(6000)});
  assert.equal(live.status,200);
  const reader=live.body.pipeThrough(new TextDecoderStream()).getReader();
  try {
    let buffer="";
    for (;;) {
      const {value,done}=await reader.read();
      assert.ok(!done);buffer+=value;
      const packet=buffer.split("\n\n").find(p=>p.includes("event: message")&&p.includes('"kind":"question_answer"'));
      if (!packet) continue;
      verify(JSON.parse(packet.split("\ndata: ")[1]),2);
      break;
    }
  } finally {await reader.cancel();}
  const page=await(await get("/messages?limit=1")).json();
  verify(page.messages[0],2);
  assert.ok(page.nextBefore);
  assert.equal((await(await get("/messages?before="+encodeURIComponent(page.nextBefore))).json()).messages[0].id,"ag-1");
});
