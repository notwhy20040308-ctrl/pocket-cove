import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { antigravityAdapter } from "../gateway/adapters/antigravity/adapter.mjs";

const parent = "parent-agent", id = "child-agent", at = "2026-11-30T00:00:00Z";
const task = { Role: "界面联调工程师", TypeName: "self", Prompt: "核对菜单布局和窄屏交互。" };
const first = { source: "SYSTEM", type: "SYSTEM_MESSAGE", status: "DONE", content: "wrapper should stay private", step_index: 0, created_at: at };
const call = { name: "read_file", args: { toolSummary: "核对 menu.kt 打开时的初始布局", path: "D:/workspace/example/menu.kt" } };
const tools = { source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE", thinking: "private thought", tool_calls: [call], step_index: 1, created_at: at };
const last = { source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE", content: "已完成", step_index: 2, created_at: at };
const line = row => JSON.stringify(row) + "\n";
const callReceipt = (args, sender = parent) => ({ id: "dispatch", recipient: id, sender,
  sourceMetadata: { tool: { conversationId: sender, toolCall: { name: "invoke_subagent", argumentsJson: JSON.stringify(args) } } } });

async function fixture(t) {
  const root = await mkdtemp(join(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir(), "ag-child-"));
  const brain = join(root, "brain"), child = join(brain,id,".system_generated");
  const mail = join(child,"messages"), logs = join(child,"logs"), file = join(logs,"transcript.jsonl");
  await Promise.all([mkdir(mail,{recursive:true}),mkdir(logs,{recursive:true}),mkdir(join(root,"conversations"))]);
  const index = new DatabaseSync(join(root,"conversation_summaries.db"));
  index.exec("CREATE TABLE conversation_summaries(conversation_id,title,parent_conversation_id,agent_name,nesting_depth)");
  index.prepare("INSERT INTO conversation_summaries VALUES (?,?,?, ?,1)").run(id,"self",parent,"self");
  index.close();
  const adapter = antigravityAdapter({antigravityBrain:brain,stateDir:root,antigravityUsageSnapshot:null});
  t.after(()=>adapter.close());
  return {adapter,root,mail,file};
}

test("verified dispatch, live tool-only steps, final and history pagination share native step IDs",async t=>{
  const {adapter,mail,file}=await fixture(t);
  await writeFile(join(mail,"dispatch.json"),JSON.stringify(callReceipt(task)));
  await writeFile(file,line(first));
  const start=await adapter.page(id,null,16);
  assert.equal(start.session.subagentRole,task.Role);
  assert.deepEqual(start.messages.map(m=>[m.id,m.role,m.text]),[["ag-0","user",task.Prompt]]);
  await appendFile(file,line(tools));
  const change=await adapter.changes(id,start.latestEventId);
  assert.equal(change.events[0].message.meta.phase,"commentary");
  assert.equal(change.events[0].message.text, call.args.toolSummary);
  assert.equal((await adapter.changes(id,change.next)).events.length,0);
  await appendFile(file,line(last));
  const page=await adapter.page(id,null,2);
  assert.deepEqual(page.messages.map(m=>m.id),["ag-1","ag-2"]);
  assert.equal(page.messages[1].meta.phase,"final_answer");
  assert.equal((await adapter.page(id,page.nextBefore,2)).messages[0].text,task.Prompt);
  assert.ok(!JSON.stringify(page.messages).includes("private thought"));
});

test("another parent's receipt cannot label the child or publish a system wrapper; TypeName is the native fallback",async t=>{
  const {adapter,mail,file}=await fixture(t);
  await writeFile(file,line(first));
  const path=join(mail,"dispatch.json");
  await writeFile(path,JSON.stringify(callReceipt(task,"wrong-parent")));
  assert.deepEqual((await adapter.page(id,null,10)).messages,[]);
  assert.equal((await adapter.describe(id)).subagentRole,undefined);
  await writeFile(path,JSON.stringify(callReceipt({...task,Role:"",TypeName:"reviewer"})));
  assert.equal((await adapter.describe(id)).subagentMeta.role,"reviewer");
});

function protobuf(n, data) {
  function uint(value) {
    const buf=[];
    while (value>=128) {buf.push((value%128)+128);value=Math.floor(value/128);}
    return Buffer.from([...buf,value]);
  }
  const raw=Buffer.from(data);
  return Buffer.concat([uint(n*8+2),uint(raw.length),raw]);
}
test("before transcript export SQLite-only child serves the same dispatch, commentary and final",async t=>{
  const {adapter,root}=await fixture(t);
  const db=new DatabaseSync(join(root,"conversations",id+".db"));
  t.after(()=>db.close());
  db.exec("CREATE TABLE trajectory_meta(cascade_id); CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type,status,metadata,step_payload)");
  db.prepare("INSERT INTO trajectory_meta VALUES (?)").run(id);
  const put=db.prepare("INSERT INTO steps VALUES(?,?,3,NULL,?)");
  const tool=Buffer.concat([protobuf(1,parent),protobuf(3,Buffer.concat([protobuf(2,"invoke_subagent"),protobuf(3,JSON.stringify(task))]))]);
  const receipt=Buffer.concat([protobuf(2,id),protobuf(3,parent),protobuf(12,protobuf(1,tool))]);
  put.run(0,101,protobuf(114,Buffer.concat([protobuf(3,"agent_message"),protobuf(4,receipt)])));
  const start=await adapter.page(id,null,4);
  assert.deepEqual(start.messages.map(m=>m.text),[task.Prompt]);
  assert.equal((await adapter.describe(id)).platformTitle,task.Role);
  put.run(1,15,protobuf(20,protobuf(7,Buffer.concat([protobuf(2,call.name),protobuf(3,JSON.stringify(call.args))]))));
  put.run(2,15,protobuf(20,protobuf(8,last.content)));
  const updates=await adapter.changes(id,start.latestEventId);
  assert.deepEqual(updates.events.map(e=>e.message.meta.phase),["commentary","final_answer"]);
  assert.match(updates.events[0].message.text,/menu\.kt/);
  const page=await adapter.page(id,null,2);
  assert.equal((await adapter.page(id,page.nextBefore,2)).messages[0].id,"ag-0");
});
