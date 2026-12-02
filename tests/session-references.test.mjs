import assert from "node:assert/strict";
import { appendFile, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import test from "node:test";
import { codexSessionReferences } from "../gateway/adapters/codex/session-references.mjs";
import { richMedia } from "../gateway/application/rich-media.mjs";
import { referenceGateway } from "./fixtures/session-reference-gateway.mjs";

const source = "12345678-1111-4111-8111-123456789abc", target = "12345678-2222-4222-8222-123456789abc";
const marker = '::created-thread{threadId="' + target + '"}';
const msg = (text, extra) => ({ role: "assistant", id: "reply", status: "final", text, ...extra });
const find = codexSessionReferences(async id => id === target && { title: "DB", file: "qa.jsonl" },
  async () => new Map([[target,"会话 A"]]), id => "codex:managed-home-" + id);

test("native directive needs an exact registered thread, final assistant prose and a standalone line", async () => {
  for (const text of [marker.replace("threadId","clientThreadId"), marker.replace(target,source), marker.slice(0,-1),
    "example " + marker, "    " + marker, "> " + marker, "> quote\n" + marker,
    "~~~js\n" + marker + "\n~~~", "    code\n    " + marker, "<pre>\n" + marker + "\n</pre>",
    "<!-- example\n" + marker + "\n-->", "multiline \x60code\n" + marker + "\nend\x60"]) {
    assert.equal(await find(source, msg(text)), undefined, text);
  }
  for (const extra of [{ role:"user" }, {kind:"notice"}, {kind:"retained_partial"}, {meta:{phase:"commentary"}}, {truncated:true}]) {
    assert.equal(await find(source,msg(marker,extra)),undefined);
  }
  const text = "段落\r\n" + marker + "\r\n后文";
  const {refs:[ref]} = await find(source,msg(text));
  assert.equal(text.slice(ref.start,ref.end),marker);
  assert.equal(ref.sessionId,"codex:managed-home-"+target);
  assert.equal(ref.label,"会话 A");
});

test("unregistered, archived, unreadable and hidden targets preserve the original message", async () => {
  const key = "codex:" + source;
  const session = { id: key, capabilities: ["read"] };
  const targets = [undefined, { archived: 1, file: "archived.jsonl" }, { title: "missing rollout" }];
  for (const targetRow of targets) {
    const refs = codexSessionReferences(async () => targetRow, async () => new Map(), id => "codex:" + id);
    assert.equal(await refs(source, msg(marker)), undefined);
  }

  const hidden = new Set(["codex:managed-home-" + target]);
  const media = richMedia({ gatewayId: "test", appKey: "key", rootsFor: () => [], referencesFor: find, hidden });
  try {
    const reply = await media.project(key, session, msg(marker));
    assert.equal(reply.text, marker);
    assert.equal(reply.richRefs, undefined);
    const other = richMedia({ gatewayId: "test", appKey: "key", rootsFor: () => [] });
    try {
      const native = await other.project("other:source", { id: "other:source", capabilities: ["read"] }, msg(marker));
      assert.equal(native.text, marker);
      assert.equal(native.richRefs, undefined);
    } finally { other.close(); }
  } finally { media.close(); }
});

test("streaming fragments never grant navigation; completion replaces the same ID",async t=>{
  const media=richMedia({gatewayId:"test",appKey:"key",rootsFor:()=>[],referencesFor:find});
  t.after(()=>media.close());
  const key="codex:"+source, session={id:key,capabilities:["read"]};
  const project=(text,extra)=>media.project(key,session,msg(text,extra));
  for (let n=2;n<=marker.length;n++) {
    const part=await project("先读\n"+marker.slice(0,n),{status:"streaming"});
    assert.equal(part.text,"先读\n");assert.equal(part.richRefs,undefined);
  }
  assert.equal((await project(marker+"\n好了",{status:"streaming"})).text,"会话 A\n好了");
  assert.equal((await project(marker.slice(0,-1))).text,marker.slice(0,-1));
  assert.equal((await project(marker)).richRefs[0].sessionId,"codex:managed-home-"+target);
  assert.equal((await project(marker,{role:"user"})).text,marker);
  const foreign=await media.project("other:source",{id:"other:source",capabilities:["read"]},msg(marker));
  assert.equal(foreign.richRefs[0].kind,"session"); // Same projection is available to another native evidence provider.
});

test("mobile history, SSE replay and internal session GET agree on the scoped target and UTF-16 spans",{timeout:10000},async t=>{
  const text="🧪 [目录](https://example.org/a)\n"+marker+"\n[尾部](https://example.org/b)";
  const evidence = process.env.AGENT_POCKET_EVIDENCE;
  const {host,get,file,home,record}=await referenceGateway({root:evidence ?? tmpdir(),source,target,text});
  t.after(async () => {
    await host.close();
    if (!evidence) await rm(home, { recursive: true, force: true });
  });
  const route="/api/agents/sessions/"+encodeURIComponent("codex:"+source);
  const page=await (await get(route+"/messages")).json(), reply=page.messages.at(-1);
  assert.deepEqual(reply.richRefs.map(r=>r.kind),["link","session","link"]);
  for(const r of reply.richRefs) assert.equal(reply.text.slice(r.start,r.end),r.label);
  assert.ok(!reply.text.includes("::created-thread"));assert.equal(reply.richRefs[1].sessionId,"codex:"+target);
  const targetView=await(await get("/api/agents/sessions/"+encodeURIComponent(reply.richRefs[1].sessionId))).json();
  assert.equal(targetView.id,"codex:"+target);
  await appendFile(file,record("second","assistant",text));
  const res=await get(route+"/stream",{headers:{"Last-Event-ID":page.latestEventId},signal:AbortSignal.timeout(6000)});
  const reader=res.body.pipeThrough(new TextDecoderStream()).getReader();
  try {
    let data="";
    while(!data.includes('"id":"second"'))data+=(await reader.read()).value;
    const line=data.split("\n\n").find(frame=>frame.includes("event: message\n")&&frame.includes('"id":"second"'));
    const replay=JSON.parse(line.split("\ndata: ")[1]);
    assert.deepEqual(replay.richRefs,reply.richRefs);assert.equal(replay.text,reply.text);
  } finally {await reader.cancel();}
  const original = (await readFile(file, "utf8")).trim().split("\n").map(line => JSON.parse(line).payload);
  assert.equal(original.find(row => row.id === "reply").content[0].text, text);
  assert.equal(original.find(row => row.id === "second").content[0].text, text);
});
