import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { readFile, truncate, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import { test } from "node:test";
import { fixture, id, key } from "./fixture.mjs";
import { openOutbox, runOne } from "../../../gateway/tools/device-handoff/outbox.mjs";

const MiB=1024*1024;
const sessionId="codex:"+id;

test("regular begin stays at 20 MiB, explicit large file is bounded and scoped",async t=>{
  const f=await fixture(t);
  const limits=(await (await f.fetcher("/api/health?readonly=1")).json()).fileTransfer;
  assert.equal(limits?.maxFileBytes,64*MiB);
  const begin=(size,asFile)=>f.fetcher("/api/attachments/relay",{method:"POST",body:JSON.stringify({
    operationId:randomUUID(), action:"begin", name:"file.zip", sessionId,
    mediaType:"application/zip", byteLength:size, sha256:"e".repeat(64), asFile,
  })});
  assert.equal((await begin(20*MiB+1,undefined)).status,413);
  assert.equal((await begin(64*MiB+1,true)).status,413);
  assert.equal((await begin(64*MiB,true)).status,200);
});

test("large direct handoff negotiates before uploading, resumes at 20 MiB and streams the exact target copy",async t=>{
  const module=process.env.POCKET_FIXTURE_TARGET;
  const factory=module ? (await import(pathToFileURL(module))).createGateway : undefined;
  const f=await fixture(t,{},factory);
  const health=await (await f.fetcher("/api/health?readonly=1")).json();
  const target={gatewayId:health.gatewayId,sessionId};
  const peers={[target.gatewayId]:{urls:[f.url()],appKey:key}};
  const box=openOutbox(join(f.root,"outbox"));
  t.after(()=>box.close());
  const file=join(f.root,"large.zip");
  await writeFile(file,"head");
  const length=process.env.POCKET_FULL_FILE_TEST==="1" ? 64*MiB : 20*MiB+1;
  await truncate(file,length);
  const initial=process.memoryUsage();
  let peak=initial.arrayBuffers;
  const job=await box.submit({id:"large",target,text:"inspect",files:[file]});
  let posted=0,attachment;
  const offsets=[];
  const call=async(url,init)=>{
    const body=init.body && JSON.parse(init.body);
    if(body) posted++;
    if(body?.action==="begin")assert.equal(body.asFile,true);
    if(body?.action==="append"){
      offsets.push(body.offset);
      assert.ok(Buffer.byteLength(body.data,"base64")<=65536);
      peak=Math.max(peak,process.memoryUsage().arrayBuffers);
    }
    const response=await fetch(url,init);
    if(body?.offset===20*MiB-65536){
      assert.equal(response.status,200);
      await response.text();
      throw Error("lost last full chunk acknowledgement");
    }
    if(body?.action==="finish")attachment=(await response.clone().json()).attachment;
    return response;
  };
  const first=await runOne(box,job.id,peers,call);
  if(!health.fileTransfer){
    assert.ok(module,"internal gateway must advertise the larger budget");
    assert.equal(first.reason,"PEER_FILE_LIMIT");
    assert.equal(first.state,"rejected");
    assert.equal(first.maxFileBytes,20*MiB);
    assert.equal(posted,0);
    return;
  }
  assert.equal(first.state,"staged",first.reason);
  assert.equal(offsets.length,320);
  const second=await runOne(box,job.id,peers,call);
  assert.equal(second.state,"accepted",second.reason);
  assert.equal(offsets.length,Math.ceil(length/65536));
  assert.ok(offsets.every((offset,i)=>offset===i*65536));
  assert.equal(attachment.kind,"file");
  assert.equal(attachment.byteLength,length);
  const digest=createHash("sha256");
  const download=await f.fetcher(attachment.url);
  assert.equal(download.status,200);
  for await(const chunk of download.body)digest.update(chunk);
  assert.equal(digest.digest("hex"),job.files[0].sha256);
  assert.equal(attachment.sha256,job.files[0].sha256);
  assert.match(await readFile(f.queue,"utf8"),/large\.zip/);
  t.diagnostic(JSON.stringify({length,chunks:offsets.length,dropAfter:20*MiB,digestMatched:true,
    startRss:initial.rss,endRss:process.memoryUsage().rss,uploadArrayBufferGrowth:peak-initial.arrayBuffers}));
});
