import assert from "node:assert/strict";
import { appendFile, copyFile, mkdir, mkdtemp, readFile, rm, unlink, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import zlib from "node:zlib";
import { codexAdapter } from "../../../gateway/adapters/codex/adapter.mjs";
import { codexHistoryBases } from "../../../gateway/adapters/codex/history-base.mjs";
import { logCursor } from "../../../gateway/adapters/history/log-feed.mjs";

const id = "01a22499-f800-7000-8000-000000000101";
const second = "01a22ee6-b000-7000-8000-000000000102";
const third = "01a23933-6800-7000-8000-000000000103";
const at = "2026-11-29T03:48:56Z";
const supportsZstd = typeof zlib.zstdCompressSync === "function";
const line = (ordinal, type, payload) => JSON.stringify({ timestamp: at, ordinal, type, payload }) + "\n";
const owner = { creator_user_id:"fixture-user", creator_account_id:"fixture-account", account_scoped:true };
const meta = (n, fields) => line(n, "session_meta", { id, session_id: id, history_mode: "paginated", ...owner, ...fields });
const msg = (n, name) => line(n, "response_item", { type:"message", id:name, role:"assistant", phase:"final_answer", content:[{type:"output_text",text:name}] });
const branch = (ordinal, parent, prefix, fields) => meta(ordinal, {
  history_base:{ thread_id:parent, end_ordinal_exclusive:ordinal, end_byte_offset:Buffer.byteLength(prefix) }, ...fields,
});

async function fixture(t, { override = {}, middleFields } = {}) {
  const evidence = resolve(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir());
  await mkdir(evidence,{ recursive:true });
  const home = await mkdtemp(join(evidence,"codex-resume-"));
  let adapter;
  t.after(() => {
    adapter?.close();
    assert.equal(dirname(home),evidence);
    return rm(home,{recursive:true,force:true});
  });
  const dir = join(home,"sessions","2026","11","29");
  await mkdir(dir,{recursive:true});
  const root = join(dir,"rollout-2026-11-29T03-48-56-" + id + ".jsonl");
  const middleDir = join(home,"sessions","2026","12","01");
  const leafDir = join(home,"sessions","2026","12","03");
  await Promise.all([mkdir(middleDir,{recursive:true}),mkdir(leafDir,{recursive:true})]);
  const middle = join(middleDir,"rollout-2026-12-01T22-23-58-" + id + "_" + second + ".jsonl");
  const leaf = join(leafDir,"rollout-2026-12-03T23-22-26-" + id + "_" + third + ".jsonl");
  const prefix = meta(0) + msg(1, "old-a") + msg(2,"old-b");
  const end = Buffer.byteLength(prefix);
  await writeFile(root, prefix + msg(3,"abandoned"));
  const middlePrefix = branch(3,id,prefix,middleFields) + msg(4,"middle-a") + msg(5,"middle-b");
  if (middleFields) {
    await writeFile(middle, middlePrefix + msg(6,"middle-abandoned"));
    await writeFile(leaf, branch(6,second,middlePrefix) + msg(7,"new-a"));
  } else {
    await writeFile(middle, meta(3,{history_base:{thread_id:id,end_ordinal_exclusive:3,end_byte_offset:end,...override}}) + msg(4,"new-a"));
  }
  const db = new DatabaseSync(join(home,"state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,updated_at INTEGER,updated_at_ms INTEGER,preview TEXT,rollout_path TEXT,archived INTEGER)");
  db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?)").run(id,"test",0,0,"",middleFields ? leaf : middle,0); db.close();
  adapter = codexAdapter({codexHome:home});
  return {adapter,home,root,end,middle,middleEnd:Buffer.byteLength(middlePrefix),leaf};
}

test("resume crosses the inherited fence in both history pages and replay", async t => {
  const { adapter,root,end } = await fixture(t);
  const first = await adapter.page(id,null,2);
  assert.deepEqual(first.messages.map(m=>m.id),["old-b","new-a"]);
  const second = await adapter.page(id,first.nextBefore,2);
  assert.deepEqual(second.messages.map(m=>m.id),["old-a"]);
  assert.equal(second.nextBefore,null);
  assert.equal((await adapter.mediaSource(id,"old-b")).message.id,"old-b");
  assert.equal((await adapter.mediaSource(id,"abandoned")).message,undefined);
  const rootStart = await logCursor(root,"codex:"+id);
  const old = await adapter.changes(id, rootStart);
  assert.deepEqual(old.events.map(e=>e.message.id),["old-a","old-b"]);
  const fresh = await adapter.changes(id,old.next);
  assert.deepEqual(fresh.events.map(e=>e.message.id),["new-a"]);
  await assert.rejects(adapter.validateCursor(id,rootStart.replace(/\.0$/,"."+(end+1))),{code:"CURSOR_EXPIRED"});
});

test("only attributed heartbeat replies are projected across messages, replay and message lookup", async t => {
  const {adapter, middle} = await fixture(t);
  const cursor = await logCursor(middle, "codex:" + id, true);
  const xml = decision => "<heartbeat>\n<automation_id>automation-2</automation_id>\n<decision>" + decision +
    "</decision>\n<message>两个入口都已恢复。</message>\n</heartbeat>";
  const output = (n, role, turnId, text) => line(n, "response_item", { type:"message", id:"test-" + n,
    role, phase:"final_answer", internal_chat_message_metadata_passthrough:{turn_id:turnId},
    content:[{type:role === "user" ? "input_text" : "output_text",text}] });
  await appendFile(middle, line(5, "event_msg", {type:"task_started",turn_id:second,
    turn_attribution:{turn_id:second,turn_trigger:"automation_heartbeat_scheduled"}}) +
    line(6,"event_msg",{type:"padding",text:"x".repeat(300000)}) +
    output(7,"assistant",second,xml("NOTIFY")) + output(8,"assistant",second,xml("DONT_NOTIFY")) +
    output(9,"user",second,xml("NOTIFY")) + output(10,"assistant",third,xml("NOTIFY")));
  const expected = ["两个入口都已恢复。",xml("NOTIFY"),xml("NOTIFY")];
  const page = await adapter.page(id,null,10);
  assert.deepEqual(page.messages.filter(m=>m.id.startsWith("test-")).map(m=>m.text),expected);
  const replay = await adapter.changes(id,cursor);
  assert.deepEqual(replay.events.flatMap(e=>e.message ? [e.message.text] : []),expected);
  assert.equal((await adapter.mediaSource(id,"test-7")).message.text,expected[0]);
  assert.equal((await adapter.mediaSource(id,"test-8")).message,undefined);
});

test("wrong thread or mismatched ordinal retains only the current segment", async t => {
  for (const override of [{thread_id:second},{end_ordinal_exclusive:30},{end_byte_offset:5}]) {
    const {adapter}=await fixture(t,{override});
    assert.deepEqual((await adapter.page(id,null,30)).messages.map(m=>m.id),["new-a"]);
  }
});

test("two-hop history crosses both fences in pages, replay and media lookup", async t => {
  const { adapter,root,end,middle,middleEnd } = await fixture(t,{middleFields:{}});
  const ids = result => result.messages.map(m => m.id);
  const head = await adapter.page(id,null,1);
  assert.deepEqual(ids(head),["new-a"]);
  const middleHead = await logCursor(middle,"codex:"+id);
  assert.equal(head.nextBefore,middleHead.replace(/\.0$/,"."+middleEnd));
  const crossing = await adapter.page(id,head.nextBefore,3);
  assert.deepEqual(ids(crossing),["old-b","middle-a","middle-b"]);
  assert.deepEqual(ids(await adapter.page(id,crossing.nextBefore,3)),["old-a"]);
  assert.deepEqual(ids(await adapter.page(id,null,10)),["old-a","old-b","middle-a","middle-b","new-a"]);
  for (const name of ["old-b","middle-b","new-a"]) {
    assert.equal((await adapter.mediaSource(id,name)).message.id,name);
  }
  for (const name of ["abandoned","middle-abandoned"]) {
    assert.equal((await adapter.mediaSource(id,name)).message,undefined);
  }
  const rootHead = await logCursor(root,"codex:"+id);
  const old = await adapter.changes(id,rootHead);
  assert.deepEqual(old.events.map(e=>e.message.id),["old-a","old-b"]);
  assert.equal(old.next,middleHead);
  const continued = await adapter.changes(id,old.next);
  assert.deepEqual(continued.events.map(e=>e.message.id),["middle-a","middle-b"]);
  assert.deepEqual((await adapter.changes(id,continued.next)).events.map(e=>e.message.id),["new-a"]);
  for (const [head, fence] of [[rootHead,end],[middleHead,middleEnd]]) {
    const expired = head.replace(/\.0$/,"."+(fence+1));
    await assert.rejects(adapter.validateCursor(id,expired),{code:"CURSOR_EXPIRED"});
    await assert.rejects(adapter.page(id,expired,3),{code:"CURSOR_EXPIRED"});
    await assert.rejects(adapter.changes(id,expired),{code:"CURSOR_EXPIRED"});
  }
});

test("an older compressed Codex file is paged and replayed only up to its recorded rollback fence", { skip: !supportsZstd }, async t => {
  const {adapter,home,root,end,middle,leaf}=await fixture(t,{middleFields:{}});
  const original = await readFile(root);
  await writeFile(root+".zst", zlib.zstdCompressSync(original));
  await unlink(root);
  const first = await adapter.page(id,null,2);
  assert.deepEqual(first.messages.map(m=>m.id),["middle-b","new-a"]);
  const second = await adapter.page(id,first.nextBefore,3);
  assert.deepEqual(second.messages.map(m=>m.id),["old-a","old-b","middle-a"]);
  assert.equal(second.nextBefore,null);
  assert.equal((await adapter.mediaSource(id,"old-b")).message.id,"old-b");
  assert.equal((await adapter.mediaSource(id,"abandoned")).message,undefined);

  const parents = await codexHistoryBases(home)(leaf,id,false);
  const rootStart = await logCursor(parents[1].reader,"codex:"+id);
  const changes = await adapter.changes(id,rootStart);
  assert.deepEqual(changes.events.map(e=>e.message.id),["old-a","old-b"]);
  assert.equal(changes.next, await logCursor(middle,"codex:"+id));
  await assert.rejects(adapter.validateCursor(id,rootStart.replace(/\.0$/,"."+(end+1))),{code:"CURSOR_EXPIRED"});

  await writeFile(root+".zst", zlib.zstdCompressSync(Buffer.from(meta(0,{creator_account_id:"unrelated"}))));
  assert.deepEqual((await adapter.page(id,null,10)).messages.map(m=>m.id),["new-a"]);
});

test("a truncated compressed ancestor leaves current history readable", { skip: !supportsZstd }, async t => {
  const {adapter,root}=await fixture(t);
  const compressed = zlib.zstdCompressSync(await readFile(root));
  await writeFile(root+".zst", compressed.subarray(0, Math.floor(compressed.length / 2)));
  await unlink(root);
  assert.deepEqual((await adapter.page(id,null,10)).messages.map(m=>m.id),["new-a"]);
});

test("an invalid middle segment rejects the entire inherited chain", async t => {
  for (const fields of [
    { creator_account_id:"another-account" },
    { creator_user_id:"another-user" },
    { account_scoped:false },
    { id:second },
    { history_base:{ thread_id:third, end_ordinal_exclusive:3, end_byte_offset:200 } },
    { history_base:{ thread_id:id, end_ordinal_exclusive:3, end_byte_offset:2 } },
  ]) {
    const {adapter}=await fixture(t,{middleFields:fields});
    assert.deepEqual((await adapter.page(id,null,10)).messages.map(m=>m.id),["new-a"]);
  }
});

test("duplicating a parent invalidates a cursor from previously resolved history", async t => {
  const {adapter,middle}=await fixture(t,{middleFields:{}});
  const first = await adapter.page(id,null,1);
  assert.ok(first.nextBefore);
  await copyFile(middle,middle.replace("22-23-58","22-23-59"));
  assert.deepEqual((await adapter.page(id,null,10)).messages.map(m=>m.id),["new-a"]);
  await assert.rejects(adapter.validateCursor(id,first.nextBefore),{code:"INVALID_CURSOR"});
});

test("exactly sixteen parents are allowed and a deeper chain is rejected", async t => {
  const {adapter,home,root,leaf}=await fixture(t,{middleFields:{}});
  const dir = join(home,"sessions","2026","11","29");
  let segment = id;
  let prefix = meta(0) + msg(1,"old-a") + msg(2,"old-b");
  for (let i=0; i<16; i++) {
    const ordinal = 3 + i * 2;
    const next = id.slice(0,-2) + (i + 16).toString(16);
    const content = branch(ordinal,segment,prefix) + msg(ordinal+1,"parent-"+i);
    await writeFile(join(dir,"rollout-2026-11-29T03-48-56-" + id + "_" + next + ".jsonl"),content);
    if (i===14) {
      await writeFile(leaf,branch(ordinal+2,next,content) + msg(ordinal+3,"new-a"));
      assert.equal((await adapter.page(id,null,50)).messages.length,18);
    }
    segment = next;
    prefix = content;
  }
  await writeFile(leaf,branch(35,segment,prefix) + msg(36,"new-a"));
  assert.deepEqual((await adapter.page(id,null,50)).messages.map(m=>m.id),["new-a"]);
  const rootStart = await logCursor(root,"codex:"+id);
  await assert.rejects(adapter.validateCursor(id,rootStart),{code:"INVALID_CURSOR"});
});

test("archived rollouts use the same parent fences and a standalone root reads to its own end", async t => {
  const {adapter,home,root,middle,leaf}=await fixture(t,{middleFields:{}});
  const archive = join(home,"archived_sessions");
  await mkdir(archive);
  await Promise.all([root,middle,leaf].map(file => copyFile(file,join(archive,basename(file)))));
  const db = new DatabaseSync(join(home,"state_5.sqlite"));
  try {
    const pointTo = db.prepare("UPDATE threads SET rollout_path=?, archived=1 WHERE id=?");
    pointTo.run(join(archive,basename(leaf)),id);
    assert.deepEqual((await adapter.page(id,null,10)).messages.map(m=>m.id),["old-a","old-b","middle-a","middle-b","new-a"]);
    pointTo.run(join(archive,basename(root)),id);
    assert.deepEqual((await adapter.page(id,null,10)).messages.map(m=>m.id),["old-a","old-b","abandoned"]);
  } finally { db.close(); }
});
