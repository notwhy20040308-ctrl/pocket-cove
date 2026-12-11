import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { codexAdapter } from "../../gateway/adapters/codex/adapter.mjs";
import { mediaRecords } from "../../gateway/adapters/history/media-record.mjs";
import { logPage } from "../../gateway/adapters/history/log-feed.mjs";
import { richMedia } from "../../gateway/application/rich-media.mjs";
import { attachmentDownload } from "../../gateway/contracts/mobile-routes.mjs";
import { richNodes, streamingText } from "../../gateway/application/rich-text.mjs";

const key = "codex:fixture";
const session = { id:key, capabilities:["read"] };
const files = Array.from({length:4}, (_,i) => "![图 " + i + "](D:/artifacts/image-" + i + ".png)").join("\n");
const reply = { id:"old-reply", role:"assistant", status:"final", text:files };
const storage = { probe:async () => "image", render:async () => Buffer.from("sample") };

async function createTempRoot(t, prefix) {
  const sysTmp = tmpdir();
  const fallback = /[\\/]appdata(?:[\\/]|$)/i.test(sysTmp)
    ? resolve(import.meta.dirname, "../..", ".tmp")
    : sysTmp;
  const base = process.env.AGENT_POCKET_EVIDENCE?.trim() || fallback;
  await mkdir(base, { recursive: true });
  const root = await mkdtemp(join(base, prefix));
  const closers = [];
  t.after(async () => {
    for (const close of closers.reverse()) {
      try { await close(); } catch { /* ensure temp dir removal */ }
    }
    await rm(root, { recursive: true, force: true, maxRetries: 10, retryDelay: 50 });
  });
  return { root, defer: fn => closers.push(fn) };
}

test("a large desktop image input keeps its text and serves private attachments from history and live replay", async t => {
  const { root, defer } = await createTempRoot(t, "codex-desktop-image-");
  await mkdir(join(root,"sessions"));
  const file = join(root, "sessions", "history.jsonl");
  const input = (id, content, role = "user") => JSON.stringify({type:"response_item",timestamp:"2026-12-01T03:57:49Z",
    payload:{type:"message",id,role,content}}) + "\n";
  const data = Buffer.alloc(1_201_000, 59);
  const image = {type:"input_image",image_url:"data:image/png;base64," + data.toString("base64")};
  const unsupported = {type:"input_image",image_url:"https://example.org/cannot-be-fetched.png"};
  const textPart = {type:"input_text",text:"文字随桌面图片一起发送"};
  await writeFile(file,input("old",[{type:"input_text",text:"已有文本"}]));
  const db = new DatabaseSync(join(root,"state_5.sqlite"));
  try {
    db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,updated_at INTEGER,updated_at_ms INTEGER,preview TEXT,rollout_path TEXT,archived INTEGER)");
    db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?)").run("fixture","test",0,0,"",file,0);
  } finally { db.close(); }
  const adapter = codexAdapter({codexHome:root});
  defer(() => adapter.close());
  const before = await adapter.page("fixture",null,10);
  const desktop = input("desktop",[textPart,image,unsupported]);
  await appendFile(file, desktop.slice(0,1_100_000));
  const partial = await adapter.changes("fixture",before.latestEventId);
  assert.equal(partial.events.length,0);
  await appendFile(file, desktop.slice(1_100_000) + input("only-image",[image]) +
    input("oversize-other",[{type:"output_text",text:"a".repeat(1_050_000)}],"assistant"));
  const history = await adapter.page("fixture",null,10);
  const live = await adapter.changes("fixture",partial.next);
  assert.deepEqual(history.messages.map(m=>m.id),["old","desktop","only-image"]);
  assert.deepEqual(live.events.map(event=>event.message?.id),["desktop","only-image"]);
  const media = richMedia({gatewayId:"fixture",appKey:"fixture",rootsFor:()=>[],
    peer:()=>({ async mediaSource(id, signal) {
      const view = await adapter.mediaSource("fixture",id,signal);
      return {...view,session:{...view.session,capabilities:["read"]}};
    }}),storage:{...storage,render:async request => {
      assert.deepEqual(request.bytes,data);
      return Buffer.from("fixture thumbnail");
    }}});
  defer(() => media.close());
  const shown = await media.project(key,session,history.messages[1]);
  assert.equal(shown.text,textPart.text);
  assert.equal((await media.project(key,session,history.messages[2])).attachments.length,1);
  assert.equal(shown.attachments.length,1);
  assert.deepEqual(await media.project(key,session,live.events[0].message),shown);
  assert.doesNotMatch(JSON.stringify(shown),/data:image|example\.org/);
  const [{ id:attachmentId, url, thumbUrl }] = shown.attachments;
  assert.equal(attachmentDownload(url),true);
  assert.equal(attachmentDownload(thumbUrl),true);
  const thumb = media.userAttachment(attachmentId,"thumb");
  assert.equal(thumb?.variant,"thumb");
  assert.equal(media.userAttachment(attachmentId,"full")?.variant,"full");
  assert.equal((await media.read(thumb)).bytes.toString(),"fixture thumbnail");
  await assert.rejects(media.read({...thumb,key:"codex:other"}),{status:404});
  await appendFile(file,input("desktop",[textPart]));
  await assert.rejects(media.read(thumb),{status:404});
  assert.equal(media.userAttachment(attachmentId,"thumb"),undefined);
});

test("a cancelled or unavailable source fails closed, and its unchanged ID retries on 200 and 304", async t => {
  let message = reply, mode = "normal", afterFile;
  const reader = { async mediaSource() {
    if (mode === "offline") throw new Error("temporarily offline");
    return { session:{...session,archived:mode === "archived"}, message, provisional:mode === "repairing" };
  } };
  const service = richMedia({gatewayId:"reader",appKey:"fixture",peer:()=>reader,rootsFor:()=>["D:/artifacts"],
    storage:{ probe:async () => { afterFile?.(); return "image"; }, render:async () => { afterFile?.(); return Buffer.from("sample"); } }});
  t.after(service.close);
  const project = async () => ({ key, id:(await service.project(key,session,reply)).richRefs[0].mediaId, variant:"thumb" });
  let route = await project();
  const etag = (await service.read(route)).etag;
  const partial = await service.project(key,session,{...reply,text:"等待来源恢复"},{provisional:true});
  assert.equal(partial.richRefs,undefined);
  for (const validator of [undefined,etag]) {
    await assert.rejects(service.read(route,AbortSignal.abort(),validator),{name:"AbortError"});
    for (const failure of ["offline","repairing"]) {
      mode = failure;
      await assert.rejects(service.read(route,undefined,validator),{status:503});
      mode = "normal";
      afterFile = () => { mode = failure; };
      await assert.rejects(service.read(route,undefined,validator),{status:503});
      afterFile = undefined;
      mode = "normal";
      assert.equal((await service.read(route,undefined,validator)).etag,etag);
    }
    const abort = new AbortController();
    afterFile = () => abort.abort();
    await assert.rejects(service.read(route,abort.signal,validator),{name:"AbortError"});
    afterFile = undefined;
    assert.equal((await service.read(route,undefined,validator)).etag,etag);
  }
  for (const revoke of [() => { message = undefined; }, () => { message = {...reply,text:"新正文"}; }, () => { mode = "archived"; }]) {
    route = await project();
    afterFile = revoke;
    await assert.rejects(service.read(route,undefined,etag),{status:404});
    message = reply;
    mode = "normal";
    afterFile = undefined;
    await assert.rejects(service.read(route,undefined,etag),{status:404});
  }
});

test("page 25, four pictures: count native confirmations separately from file reads, then supersede the old ID", async t => {
  const { root, defer } = await createTempRoot(t, "reader-");
  await mkdir(join(root,"sessions"));
  const file = join(root,"sessions","history.jsonl");
  function row(id,text) {
    return JSON.stringify({type:"response_item",timestamp:"2026-11-29T00:00:00Z",
      payload:{type:"message",role:"assistant",id,phase:"final_answer",content:[{type:"output_text",text}]}});
  }
  const oldIds = files.split("\n").map((_,i) => "old-reply-" + i);
  const images = files.split("\n").map((text,i) => row(oldIds[i],text));
  const history = [...images,...Array.from({length:1200},(_,i)=>row("later-" + i,"ordinary text"))].join("\n") + "\n";
  await writeFile(file,history);
  const db = new DatabaseSync(join(root,"state_5.sqlite"));
  try {
    db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,updated_at INTEGER,updated_at_ms INTEGER,preview TEXT,rollout_path TEXT,archived INTEGER)");
    db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?)").run("fixture","test",0,0,"",file,0);
  } finally { db.close(); }
  const adapter = codexAdapter({codexHome:root});
  defer(() => adapter.close());
  let pages = 0, confirms = 0, probes = 0, renders = 0;
  const reader = {
    async page(before) { pages++; return adapter.page("fixture",before,50); },
    async mediaSource(id,signal) {
      confirms++;
      const view = await adapter.mediaSource("fixture",id,signal);
      return { ...view, session:{...view.session, capabilities:["read"]} };
    },
  };
  const service = richMedia({gatewayId:"deep",appKey:"fixture",peer:()=>reader,rootsFor:()=>["D:/artifacts"],
    storage:{probe:async()=>{probes++; return "image";},render:async()=>{renders++; return Buffer.from("sample");}}});
  defer(() => service.close());
  let page;
  do { page = await reader.page(page?.nextBefore); } while (page.nextBefore);
  assert.equal(pages,25);
  assert.deepEqual(page.messages.map(m => m.id),oldIds);
  const refs = (await Promise.all(page.messages.map(m=>service.project(key,session,m)))).flatMap(m=>m.richRefs);
  assert.equal(refs.length,4);
  const routes = refs.map(r=>({key,id:r.mediaId,variant:"thumb"}));
  pages = probes = 0;
  const results = await Promise.all(routes.map(route=>service.read(route)));
  assert.deepEqual([pages,confirms,renders,probes],[0,8,4,0]);
  t.diagnostic("4 cold reads: 0 history pages, 8 native message confirmations, 4 file renders");
  confirms = renders = 0;
  const cached = await Promise.all(routes.map((route,i)=>service.read(route,undefined,results[i].etag)));
  assert.ok(cached.every(r=>!r.bytes));
  assert.deepEqual([pages,confirms,renders,probes],[0,8,0,4]);
  t.diagnostic("4 conditional reads: 0 history pages, 8 native message confirmations, 4 file identity probes");
  // Count actual JSONL rows as well as adapter calls. The initial cold lookup
  // locates the deep row once. Other IDs already crossed by that scan are seeks.
  let examined = 0;
  const locate = mediaRecords(record=>{ examined++; return record.payload.id; });
  await locate.read(file,oldIds[0]);
  assert.equal(examined,1205);
  examined = 0;
  await Promise.all(oldIds.map(id=>locate.read(file,id)));
  assert.equal(examined,4);
  t.diagnostic("unobserved log: cold index examines 1204 records once, next 4 lookups read 4 records");
  const observed = mediaRecords(record=>{ examined++; return record.payload.id; });
  let cursor;
  do {
    const view = await logPage(file,key,record=>({message:record.payload}),cursor,50,undefined,
      {mediaPage:(info,start)=>observed.page(file,info,start)});
    cursor = view.nextBefore;
  } while (cursor);
  examined = 0;
  await Promise.all(oldIds.map(id=>observed.read(file,id)));
  assert.equal(examined,4);
  t.diagnostic("after normal page-25 navigation: first 4 deep source lookups read 4 exact records, no index rebuild");
  // An in-place old-row edit can keep the same byte count. A newer duplicate ID
  // can also supersede an unmodified old row after the index was built.
  await writeFile(file,history.replace("image-0.png","image-A.png"));
  await assert.rejects(service.read(routes[0],undefined,results[0].etag),{status:404});
  await writeFile(file,history);
  await appendFile(file,row(oldIds[1],"已修订")+"\n");
  await assert.rejects(service.read(routes[1],undefined,results[1].etag),{status:404});
  await writeFile(file,history.replace(images[2]+"\n",""));
  await assert.rejects(service.read(routes[2],undefined,results[2].etag),{status:404});
});

test("streaming commits bounded HTTPS and following prose and withholds unconfirmed local or credential targets", () => {
  for (const text of ["See https://example.org for the guide. All tests passed.","看 https://example.org，测试已通过。",
    "See https://example.org/guide and https://example.org/next for details."]) {
    assert.equal(streamingText(text),text);
    for (let i=0;i<=text.length;i++) assert.ok(text.startsWith(streamingText(text.slice(0,i))));
  }
  const credential = "见 https://reader:secret@example.org/a 然后继续。";
  for (let i=0;i<=credential.length;i++) assert.doesNotMatch(streamingText(credential.slice(0,i)),/reader|secret/);
  assert.equal(streamingText(credential),"见 链接 然后继续。");
  const prefix = "See https://example.org for details. 看 ";
  for (const target of ["D:/artifacts/hidden.png","file:///D:/artifacts/hidden.png","D%3A%2Fartifacts%2Fhidden.png",
    String.raw`\\host\private\hidden.png`,"data:image/png;base64,YWJjZA==","![图](D:/artifacts/hidden.png)"]) {
    for (let i=0;i<=target.length;i++) {
      const shown = streamingText(prefix+target.slice(0,i));
      assert.doesNotMatch(shown,/D:|file:|host|private|hidden|base64|YWJj|%3A/i);
      assert.ok(shown.startsWith(prefix));
    }
  }
  assert.equal(richNodes("See https://example.org guide").find(r=>r.kind === "link").href,"https://example.org/");
});
