import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import fs, { appendFile, mkdir, mkdtemp, open, rm, writeFile } from "node:fs/promises";
import { syncBuiltinESMExports } from "node:module";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import zlib from "node:zlib";
import { createReceiptRecovery, locateRollout } from "../../../gateway/adapters/codex/index-rollout-receipts.mjs";
import { createIndexUsageSource } from "../../../gateway/adapters/codex/index-usage-source.mjs";
import { dateShift, localDate } from "../../../gateway/shared/usage-calendar.mjs";
import { gatewayIndexIngestor } from "../../../gateway/storage/gateway-index-ingestor.mjs";
import { openGatewayIndexReader } from "../../../gateway/storage/gateway-index.mjs";
import { indexedUsageReads } from "../../../gateway/storage/gateway-index/served-usage.mjs";

const zone = "UTC";
const day = offset => dateShift(localDate(Date.now(),zone), offset);
const timestamp = offset => day(offset) + "T12:00:00.000Z";
const id = number => "01a20000-0000-7000-8000-" + String(number).padStart(12, "0");
const line = (type, payload, offset, ordinal) =>
  JSON.stringify({ timestamp:timestamp(offset), ordinal, type, payload }) + "\n";
const call = (owner, response, tokens, offset, ordinal) =>
  line("token_usage_record", { thread_id:owner, response_id:response,
    usage:{ input_tokens:tokens, cached_input_tokens:0, output_tokens:1 } }, offset, ordinal);
const meta = (owner, offset, ordinal, history_base) =>
  line("session_meta", { id:owner, history_mode:"paginated", history_base }, offset, ordinal);

async function nativeHome(home) {
  const sessions = join(home,"sessions");
  await mkdir(sessions,{recursive:true});
  const db = new DatabaseSync(join(home,"state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY, rollout_path TEXT, created_at INTEGER, updated_at INTEGER)");
  const insert = db.prepare("INSERT OR REPLACE INTO threads VALUES(?,?,?,?)");
  return { sessions,
    put(thread, file, first, last=first, delta=0) {
      insert.run(thread,file,Date.parse(timestamp(first))/1000,Date.parse(timestamp(last))/1000+delta);
    },
    close() { db.close(); },
  };
}

async function fixture(t, managed=false) {
  const root = await mkdtemp(join(tmpdir(),"codex-archive-index-"));
  const config = { codexHome:join(root,"desktop"), stateDir:join(root,"isolated-writer"), usageTimeZone:zone,
    ...(managed ? {codexManagedHome:join(root,"managed")} : {}) };
  const desktop = await nativeHome(config.codexHome);
  const worker = managed ? await nativeHome(config.codexManagedHome) : undefined;
  let source, index, reads;
  const start = () => {
    source = createIndexUsageSource(config);
    index = gatewayIndexIngestor(config,[source],{limit:1});
    reads = indexedUsageReads(config);
  };
  const stop = async () => { reads?.close(); await index?.close(); };
  start();
  t.after(async () => {
    await stop(); desktop.close(); worker?.close(); await rm(root,{recursive:true,force:true});
  });
  return { desktop, worker, config,
    async restart() { await stop(); start(); },
    step() { return index.step(source); },
    async sweep() {
      for (let n=0;n<50;n++) {
        const result = await index.step(source);
        if (result.done) return result;
      }
      throw Error("Codex paging did not publish");
    },
    recap(from,to=from) { return reads.recapRange("codex",day(from),day(to),zone); },
    heatmap(from,to=from) { return reads.heatmap("codex",day(from),day(to),zone,
      {coverage:"local_measurements",inputBasis:"includes_cache_read"}); },
  };
}

test("Codex repairs recent archives after publishing, resumes from its cursor and preserves date-specific missing source coverage", {
  skip:!zlib.zstdCompressSync,
}, async t => {
  const f = await fixture(t);
  const recent = join(f.desktop.sessions,"recent.jsonl");
  const older = join(f.desktop.sessions,"older.jsonl.zst");
  const live = join(f.desktop.sessions,"live.jsonl");
  const archived = (thread,response,tokens,offset) => zlib.zstdCompressSync(meta(thread,offset,0)+call(thread,response,tokens,offset,1));
  await writeFile(recent+".zst",archived(id(1),"recent",10,-5));
  await writeFile(older,archived(id(2),"older",20,-15));
  await writeFile(live,call(id(4),"live",40,-1));
  f.desktop.put(id(1),recent,-5);
  f.desktop.put(id(2),older,-15);
  f.desktop.put(id(3),join(f.desktop.sessions,"unavailable.jsonl"),-97);
  f.desktop.put(id(4),live,-1);

  const initial = await f.sweep();
  assert.equal(initial.backfillPending,true);
  assert.deepEqual(f.recap(-5)?.coverageGaps,[{agent:"codex",from:day(-5),to:day(-5)}]);
  assert.equal(f.recap(-5).indexing,true);
  assert.equal(f.recap(-97)?.complete,false);
  assert.equal(f.recap(-97).indexing,undefined);
  assert.deepEqual(f.recap(-96)?.events,[]);
  assert.equal(f.recap(-96).complete,true);

  await f.restart();
  assert.equal((await f.step()).done,false);
  await f.restart();
  const settled = await f.sweep();
  assert.equal(settled.backfillPending,false);
  assert.equal(f.recap(-6,-4)?.complete,true);
  assert.deepEqual(f.recap(-16,-2).events.map(({inputTokens,requests})=>[inputTokens,requests]),[[20,1],[10,1]]);
  assert.deepEqual(f.heatmap(-16,-1)?.points.map(({inputTokens,measuredRequests})=>[inputTokens,measuredRequests]),[[20,1],[10,1],[40,1]]);
  await f.restart();
  assert.equal((await f.sweep()).changes,0);

  await writeFile(recent+".zst",archived(id(1),"recent",15,-5));
  await writeFile(live,call(id(4),"live",40,-1)+call(id(4),"added",11,-1));
  f.desktop.put(id(1),recent,-5,-5,1);
  f.desktop.put(id(4),live,-1,-1,1);
  await f.sweep();
  await f.sweep();
  assert.deepEqual(f.heatmap(-5,-1).points.map(({inputTokens,measuredRequests})=>[inputTokens,measuredRequests]),[[15,1],[51,2]]);
  assert.equal((await f.sweep()).changes,0);
});

test("Codex follows compressed continuation fences beyond sixteen segments and assigns inherited receipts to their native owner", {
  skip:!zlib.zstdCompressSync,
}, async t => {
  const f = await fixture(t);
  const home = f.desktop.sessions;
  const original = id(50), fork = id(51);
  const name = (thread,segment=thread) => join(home,"rollout-2026-10-01T00-00-00-"+thread+(segment===thread?"":"_"+segment)+".jsonl");
  let nextFence;
  for (let i=0;i<20;i++) {
    const segment = id(100+i);
    const prefix = meta(original,-13,2*i,nextFence)+call(original,"included-"+i,2,-12,2*i+1);
    const ignored = call(original,"abandoned-"+i,100,-12,2*i+2);
    const file = name(original,segment);
    await writeFile(file+".zst",zlib.zstdCompressSync(prefix+(i===19 ? "" : ignored)));
    if (i===19) f.desktop.put(original,file,-13,-12);
    nextFence = {thread_id:segment,end_byte_offset:Buffer.byteLength(prefix),end_ordinal_exclusive:2*i+2};
  }
  const forkFile = name(fork);
  // The fork's history points into a segment belonging to the original thread.
  const own = meta(fork,-11,40,nextFence)+call(original,"foreign-copy",900,-11,41)+call(fork,"owned",7,-11,42);
  await writeFile(forkFile+".zst",zlib.zstdCompressSync(own));
  f.desktop.put(fork,forkFile,-11);
  await f.sweep();
  for (let i=0;i<3;i++) await f.sweep();
  const recap = f.recap(-12,-11);
  assert.equal(recap.complete,true);
  assert.deepEqual(recap.events.map(({inputTokens,requests})=>[inputTokens,requests]),[[1940,39],[7,1]]);
  assert.deepEqual(f.heatmap(-12,-11).points.map(({inputTokens})=>inputTokens),[1940,7]);
  const reader = openGatewayIndexReader(f.config);
  try { assert.equal(reader.summary("codex:"+original).latest_input,2); }
  finally { reader.close(); }
});

async function measureFileReads(t, parent, run) {
  let directBytes = 0;
  const streams = [];
  const originalOpen = fs.open;
  const mock = t.mock.method(fs,"open",async (file,...args) => {
    const fd = await originalOpen(file,...args);
    if (file !== parent) return fd;
    let streaming = false;
    const read = fd.read.bind(fd), createReadStream = fd.createReadStream.bind(fd);
    fd.read = async (...params) => {
      const result = await read(...params);
      // FileHandle streams may call fd.read internally. Count each byte only once.
      if (!streaming) directBytes += result.bytesRead;
      return result;
    };
    fd.createReadStream = (...params) => {
      streaming = true;
      const stream = createReadStream(...params);
      streams.push(stream);
      return stream;
    };
    return fd;
  });
  syncBuiltinESMExports();
  try { await run(); }
  finally { mock.mock.restore(); syncBuiltinESMExports(); }
  return streams.reduce((bytes,stream) => bytes + stream.bytesRead,directBytes);
}

test("Codex reuses a dense parent with thousands of receipts on a live append", {
  skip: !zlib.zstdCompressSync,
}, async t => {
  const f = await fixture(t);
  const owner = id(301), child = id(302), count = 4208;
  const stem = join(f.desktop.sessions, "rollout-2026-10-01T00-00-00-" + owner);
  const parent = stem + ".jsonl.zst", leaf = stem + "_" + child + ".jsonl";
  const history = meta(owner, -1, 0) + Array.from({length:count}, (_, i) =>
    call(owner, createHash("sha256").update(String(i)).digest("hex"), i, -1, i + 1)).join("");
  const compressed = zlib.zstdCompressSync(history);
  await writeFile(parent, compressed);
  await writeFile(leaf, meta(owner, -1, count + 1, {
    thread_id:owner, end_byte_offset: Buffer.byteLength(history), end_ordinal_exclusive:count + 1,
  }) + call(owner, "live", 3, -1, count + 2));

  const recovery = createReceiptRecovery(f.config.codexHome, { rollout: async file => file });
  const read = async () => recovery.recover({id:owner}, await locateRollout(leaf));
  let initial, updated;
  const cold = await measureFileReads(t, parent, async () => { initial = await read(); });
  assert.equal(initial.verified, true);
  assert.equal(initial.steps.size, count + 1);
  await appendFile(leaf, call(owner, "next", 7, 0, count + 3));
  const warm = await measureFileReads(t, parent, async () => { updated = await read(); });
  assert.equal(updated.verified, true);
  assert.equal(updated.steps.size, count + 2);
  assert.equal(updated.steps.get("next").promptTokens, 7);
  recovery.clear();
  assert.deepEqual(updated, await read());
  assert(cold - warm >= compressed.length, `dense parent bytes: cold=${cold}, warm=${warm}`);
});

test("an append during recovery leaves the leaf unverified without rereading an unchanged parent", async t => {
  const f = await fixture(t);
  const owner = id(310), child = id(311);
  const stem = join(f.desktop.sessions, "rollout-2026-10-01T00-00-00-" + owner);
  const parent = stem + ".jsonl", leaf = stem + "_" + child + ".jsonl";
  const history = meta(owner, -1, 0) + call(owner, "previous", 19, -1, 1);
  await writeFile(parent, history);
  await writeFile(leaf, meta(owner, -1, 2, {
    thread_id:owner, end_byte_offset:Buffer.byteLength(history), end_ordinal_exclusive:2,
  }) + call(owner, "first", 5, -1, 3));
  let appendDuringRead = false;
  const recovery = createReceiptRecovery(f.config.codexHome, {
    async rollout(path) {
      // The leaf header has been read when the parent is being resolved.
      if (path === parent && appendDuringRead) {
        appendDuringRead = false;
        await appendFile(leaf, call(owner, "later", 9, 0, 4));
      }
      return path;
    },
  });
  const read = async () => recovery.recover({id:owner}, await locateRollout(leaf));
  assert.equal((await read()).verified, true);
  appendDuringRead = true;
  const bytes = await measureFileReads(t, parent, async () => {
    assert.equal((await read()).verified, false);
  });
  let next;
  const settled = await measureFileReads(t, parent, async () => { next = await read(); });
  assert.equal(next.verified, true);
  assert.equal(next.steps.get("later").promptTokens, 9);
  recovery.clear();
  assert.deepEqual(next, await read());
  assert.deepEqual([bytes, settled], [Buffer.byteLength(history), Buffer.byteLength(history)]);

  // A parent changed after lookup cannot be used even when the leaf is stable.
  const originalOpen = fs.open;
  let leafOpens = 0;
  const mutation = t.mock.method(fs, "open", async (file, ...args) => {
    if (file === leaf && ++leafOpens === 2)
      await writeFile(parent, meta(owner, -1, 0) + call(owner, "previous", 29, -1, 1) +
        call(owner, "detached", 2, -1, 2));
    return originalOpen(file, ...args);
  });
  syncBuiltinESMExports();
  try {
    const changed = await read();
    assert.equal(changed.verified, false);
    assert.equal(changed.steps.has("previous"), false);
  } finally { mutation.mock.restore(); syncBuiltinESMExports(); }
  const corrected = await read();
  assert.equal(corrected.verified, true);
  assert.equal(corrected.steps.get("previous").promptTokens, 29);
});

test("Codex avoids rescanning an unchanged compressed parent and rechecks edited leaf bytes and fences", {
  skip:!zlib.zstdCompressSync,
}, async t => {
  const f = await fixture(t);
  const owner = id(200), child = id(201), offset = -5;
  const stem = join(f.desktop.sessions,"rollout-2026-10-01T00-00-00-" + owner);
  const parent = stem + ".jsonl.zst", leaf = stem + "_" + child + ".jsonl";
  const filler = Array.from({length:2000}, (_, i) => line("response_item", {
    type:"other", text:createHash("shake256",{outputLength:1000}).update(String(i)).digest("base64"),
  }, offset, i + 1)).join("");
  const parentPrefix = tokens => meta(owner,offset,0) + filler + call(owner,"parent",tokens,offset,2001);
  const detached = call(owner,"detached",7,offset,2002);
  const ancestor = zlib.zstdCompressSync(parentPrefix(5) + detached);
  const fence = {
    thread_id:owner, end_byte_offset:Buffer.byteLength(parentPrefix(5)), end_ordinal_exclusive:2002,
  };
  const header = base => meta(owner,offset,base.end_ordinal_exclusive,base);
  const pad = i => line("response_item",{type:"other",text:"a".repeat(20000)},offset,i);
  const middle = (tokens,base=fence) => call(owner,"middle",tokens,offset,base.end_ordinal_exclusive + 2);
  const body = (base,tokens) => pad(base.end_ordinal_exclusive + 1) + middle(tokens,base) + pad(base.end_ordinal_exclusive + 3);
  const append = (response,tokens,ordinal) => appendFile(leaf,call(owner,response,tokens,offset,ordinal));
  let version = 0;
  const refresh = () => f.desktop.put(owner,leaf,offset,offset,version++);
  const checkUsage = (inputTokens, requests) => {
    const recap = f.recap(offset);
    assert.equal(recap.complete,true);
    assert.deepEqual(recap.events.map(event => [event.inputTokens,event.requests]),[[inputTokens,requests]]);
  };
  const visible = response => {
    const db = new DatabaseSync(join(f.config.stateDir,"gateway-index.sqlite"),{readOnly:true});
    try {
      return db.prepare("SELECT visible_in_branch FROM usage_contributions WHERE contrib_key=?")
        .get(JSON.stringify(["codex",owner,response]))?.visible_in_branch;
    } finally { db.close(); }
  };
  await writeFile(parent,ancestor);
  await writeFile(leaf,header(fence) + body(fence,10));
  refresh();
  await f.sweep();
  const coldBytes = await measureFileReads(t, parent, f.sweep);
  checkUsage(22,3);
  assert.equal(visible("detached"),0);
  assert(coldBytes >= ancestor.length, `first recovery read only ${coldBytes} parent bytes`);

  await append("append",20,2006);
  refresh();
  const warmBytes = await measureFileReads(t, parent, f.sweep);
  checkUsage(42,4);
  assert(coldBytes - warmBytes >= ancestor.length,
    `append read ${warmBytes} parent bytes after first recovery read ${coldBytes}`);
  t.diagnostic(`Compressed parent bytes in first recovery and append: ${coldBytes}, ${warmBytes}`);

  const fd = await open(leaf,"r+");
  try {
    const position = Buffer.byteLength(header(fence) + pad(2003));
    await fd.write(middle(99),position,"utf8");
  } finally { await fd.close(); }
  await append("after-edit",30,2007);
  refresh();
  await f.sweep();
  checkUsage(161,5);

  await writeFile(parent,zlib.zstdCompressSync(parentPrefix(8) + detached));
  await append("after-parent-edit",40,2008);
  refresh();
  await f.sweep();
  checkUsage(204,6);
  assert.equal(visible("detached"),0);

  const extended = {
    ...fence, end_byte_offset:fence.end_byte_offset + Buffer.byteLength(detached), end_ordinal_exclusive:2003,
  };
  await writeFile(leaf,header(extended) + body(extended,99) +
    call(owner,"append",20,offset,2007) + call(owner,"after-edit",30,offset,2008) + call(owner,"after-parent-edit",40,offset,2009));
  refresh();
  await f.sweep();
  checkUsage(204,6);
  assert.equal(visible("detached"),1);

  await f.restart();
  await append("after-restart",50,2010);
  refresh();
  await f.sweep();
  checkUsage(254,7);
  assert.equal(visible("detached"),1);
});

test("Codex publishes Desktop recap independently of the managed home and delegates overlapping heatmap receipts to native usage", async t => {
  const f = await fixture(t,true);
  const desktop = join(f.desktop.sessions,"calls.jsonl"), managed = join(f.worker.sessions,"calls.jsonl");
  await writeFile(desktop,call(id(1),"desktop",12,-4));
  await writeFile(managed,call(id(1),"managed",34,-4));
  f.desktop.put(id(1),desktop,-4);
  f.worker.put(id(1),managed,-4);
  f.worker.put(id(2),join(f.worker.sessions,"missing.jsonl"),-4);
  await f.sweep();
  const distinct = await f.sweep();
  assert.equal(distinct.ready.heatmap,true);
  assert.equal(f.heatmap(-4).complete,false);
  assert.equal(f.recap(-4).complete,true);
  assert.deepEqual(f.recap(-4).events.map(({inputTokens})=>inputTokens),[12]);
  assert.equal(f.heatmap(-4).points[0].inputTokens,46);

  await f.restart();
  await writeFile(managed,call(id(1),"desktop",12,-4));
  f.worker.put(id(1),managed,-4,-4,1);
  const overlapping = await f.sweep();
  assert.equal(overlapping.ready.heatmap,false);
  assert.deepEqual(f.recap(-4).events.map(({inputTokens})=>inputTokens),[12]);
  assert.equal(f.heatmap(-4),undefined);
});

test("A verified live Codex prefix stays complete while an appended day waits for backfill", async t => {
  const f = await fixture(t);
  const live = join(f.desktop.sessions,"live.jsonl");
  await writeFile(live,call(id(1),"old",40,-11));
  f.desktop.put(id(1),live,-11);
  await f.sweep();
  await f.sweep();
  assert.equal(f.recap(-11).complete,true);

  for (let i=10;i<26;i++) {
    const queued = join(f.desktop.sessions,"queued-"+i+".jsonl");
    await writeFile(queued,call(id(i),"queued-"+i,1,0));
    f.desktop.put(id(i),queued,0);
  }
  await f.sweep();
  await appendFile(live,call(id(1),"appended",11,-1));
  f.desktop.put(id(1),live,-11,-1);
  await f.sweep();
  assert.equal(f.recap(-11).complete,true);
  assert.equal(f.recap(-11).events[0].inputTokens,40);
  assert.deepEqual(f.recap(-1).coverageGaps,[{agent:"codex",from:day(-1),to:day(-1)}]);
  assert.equal(f.recap(-1).indexing,true);
  await f.sweep();
  assert.equal(f.recap(-1).complete,true);
  assert.equal(f.recap(-1).events[0].inputTokens,11);
});

test("receipt recovery keeps split records intact and limits extra reads for short headers", async t => {
  const home = await mkdtemp(join(tmpdir(),"receipt-reads-"));
  t.after(() => rm(home,{recursive:true,force:true}));
  const owner = id(29), leaf = join(home,"rollout-2026-11-24-"+owner+".jsonl");
  const recovery = createReceiptRecovery(home,{async rollout(file){return file;}});
  const initial = meta(owner,0,0);
  const filler = line("response_item",{type:"other",text:""},0,1);
  for (const start of [512*1024-22,512*1024-120]) {
    const padding = "x".repeat(start - Buffer.byteLength(initial+filler));
    const input = initial+line("response_item",{type:"other",text:padding},0,1)+
      line("token_usage_record",{thread_id:owner,response_id:"split",padding:"续".repeat(375000),
        usage:{input_tokens:42,output_tokens:1}},0,2)+call(owner,"last",7,0,3);
    await writeFile(leaf,input);
    const source = await locateRollout(leaf);
    const read = await measureFileReads(t,leaf,async () => {
      const result = await recovery.recover({id:owner},source);
      assert.equal(result.verified,true);
      assert.deepEqual([...result.steps.values()].map(step=>step.promptTokens),[42,7]);
    });
    assert.ok(read >= source.size && read-source.size <= 65536,"extra header bytes: "+(read-source.size));
  }
});
