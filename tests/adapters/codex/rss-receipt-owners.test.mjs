import assert from "node:assert/strict";
import { test } from "node:test";
import { DatabaseSync } from "node:sqlite";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { createIndexUsageSource } from "../../../gateway/adapters/codex/index-usage-source.mjs";
import { gatewayIndexIngestor } from "../../../gateway/storage/gateway-index-ingestor.mjs";
import { recoveredReceipts, receiptKey, responseId } from "../../../gateway/adapters/codex/receipt-owners.mjs";

const ids = ["resp_0","resp_00","resp_ab","resp_0ab","resp_AB","resp_ab ","0x1ab","427","resp_甲",
  "resp_"+"f".repeat(50), "resp_"+"f".repeat(49)+"e"];

test("packed owner lookup verifies the entire receipt on suffix collisions and releases replaced pages", () => {
  const index = recoveredReceipts();
  const values = Array.from({length: 400}, (_, i) => "resp_" + i.toString(16).padStart(42,"0") + "01234567");
  index.replace("parent",new Map(values.map(key => [key,true])));
  const [a,b] = values;
  index.replace("fork",new Map([[a,false], ["legacy",true]]));
  const native = new Map([[receiptKey(b),"fork"]]);
  const conflicts = index.conflicts(native);
  assert.deepEqual([...conflicts.get(a)], [["parent",true],["fork",false]]);
  assert.deepEqual([...conflicts.get(b)], [["parent",true]]);
  assert.equal(index.members.size,401);
  assert.equal(index.members.has(receiptKey(values.at(-1))),true);
  assert.deepEqual(new Set([...index.members.keys()].map(responseId)),new Set([...values,"legacy"]));
  assert.ok(index.sessions.get("parent").packed?.byteLength <= 26 * values.length);
  index.replace("parent",new Map([["resp_1",true]]));
  assert.equal(index.members.size,3);
  assert.equal(index.members.has(receiptKey(b)),false);
  assert.equal(index.conflicts(native).size,0);
  index.clear();
  assert.equal(index.members.size,0);
});

test("receipt keys are reversible; only exact shared IDs enter the ownership election", () => {
  const index = recoveredReceipts();
  const keys = ids.map(receiptKey);
  assert.equal(new Set(keys).size, ids.length);
  assert.deepEqual(keys.map(responseId),ids);
  const entries = new Map(ids.map(id=>[id,true]));
  index.replace("one",entries);
  assert.equal(index.conflicts(new Map()).size,0);
  index.replace("two",new Map([["resp_00",false]]));
  index.replace("three",new Map([["resp_00",true]]));
  assert.deepEqual(index.conflicts(new Map()).get("resp_00"),new Map([["one",true],["two",false],["three",true]]));
  index.remove("one");
  index.replace("three",new Map([["resp_0",true]]));
  assert.equal(index.conflicts(new Map()).size,0);
  const native=new Map([[receiptKey("resp_00"),"native"],[receiptKey("resp_0"),"three"]]);
  assert.deepEqual(index.conflicts(native),new Map([["resp_00",new Map([["two",false]])]]));
  index.remove("two");
  assert.equal(index.conflicts(native).size,0);
  index.clear();
  assert.equal(index.members.size,0);
});

test("Codex charges the explicit owner once after restart and re-elects on session removal",async t=>{
  const root=await mkdtemp(join(tmpdir(),"owner-fork-"));
  const home=join(root,"codex"), sessions=join(home,"sessions");
  await mkdir(sessions,{recursive:true});
  const config={codexHome:home,stateDir:join(root,"state"),usageTimeZone:"UTC"};
  const threads=new DatabaseSync(join(home,"state_5.sqlite"));
  threads.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,rollout_path TEXT,created_at INTEGER,updated_at INTEGER)");
  const parent="01a20000-0000-7000-8000-000000000002";
  const fork="01a20000-0000-7000-8000-000000000001";
  const at="2026-12-07T07:00:00.000Z";
  const call=(response_id,input_tokens,thread_id)=>JSON.stringify({type:"token_usage_record",timestamp:at,
    payload:{thread_id,response_id,usage:{input_tokens,output_tokens:1}}})+"\n";
  for(const id of [parent,fork]) {
    const file=join(sessions,id+".jsonl");
    const content=id===parent ? call("resp_000a",10,parent) : call("resp_000a",99)+call("resp_a",7,fork);
    await writeFile(file,content);
    threads.prepare("INSERT INTO threads VALUES(?,?,?,?)").run(id,file,Date.parse(at)/1000,Date.parse(at)/1000);
  }
  let source,writer;
  t.after(async()=>{
    await writer?.close();
    threads.close();
    await rm(root,{recursive:true,force:true});
  });
  async function open() {
    await writer?.close();
    source=createIndexUsageSource(config);
    writer=gatewayIndexIngestor(config,[source],{limit:1});
  }
  async function sweep() {
    for(let i=0;i<12;i++) {
      const result=await writer.step(source);
      if(result.done && !result.backfillPending) return;
    }
    assert.fail("unfinished cursor");
  }
  function billed() {
    const db=new DatabaseSync(join(config.stateDir,"gateway-index.sqlite"),{readOnly:true});
    try {return db.prepare("SELECT session_key,contrib_key,input_tokens FROM usage_contributions WHERE counted_request=1 ORDER BY session_key,contrib_key")
      .all().map(r=>[r.session_key, JSON.parse(r.contrib_key)[2], r.input_tokens]);}
    finally{db.close();}
  }
  await open();
  await sweep();
  await sweep();
  const both=[["codex:"+fork,"resp_a",7],["codex:"+parent,"resp_000a",10]];
  assert.deepEqual(billed(),both);
  await open();
  await sweep();
  assert.deepEqual(billed(),both);
  threads.prepare("DELETE FROM threads WHERE id=?").run(parent);
  await sweep();
  await sweep();
  assert.deepEqual(billed(),[["codex:"+fork,"resp_000a",99],["codex:"+fork,"resp_a",7]]);
});
