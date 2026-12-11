import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { acceptsCapability, authorizeRelayAttempt, canAdmit, capabilityCacheKey, capabilityTarget, checkBodyProgress, checkResponseChunk,
  downloadProfiles, encodedFrameBytes, extendCapability, fallbackAction, gatewayCapability, ingressChains, limits, nextDownloadProfile, nonceClaim, parseTransportTarget,
  requestFrame, requestHeaders, resolveMobileTarget, responseFailure, responsePlan, signatureInputV2, transportVersion, trustedIngress,
  transportContractSha256, wireError, wireHeaders } from "../../gateway/contracts/transport-contract.mjs";
import { maxRequest, permitted } from "../../gateway/contracts/mobile-routes.mjs";
const apkChunkBytes = limits.downloadChunkBytes;
const maxFrame = limits.frameBytes;

const vectors = JSON.parse(await readFile(new URL("../fixtures/transport-v1-vectors.json", import.meta.url)));
const hash = b => createHash("sha256").update(b).digest("hex");
const tag = '"' + "1".repeat(64) + '"';
const route = part => parseTransportTarget("GET","/m/v1/" + part + "/demo");
const id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
function attempt(v) { return { ...vectors.pairing, ...v, body: Buffer.from(v.bodyBase64,"base64") }; }

test("three class prefixes admit only their methods; raw query and path are distinct", () => {
  assert.equal(transportContractSha256,vectors.contractSha256);
  for (const {method,target,expected} of vectors.routes) {
    const parsed = parseTransportTarget(method,target);
    assert.deepEqual(parsed, expected && {method,target,...expected}, method + " " + target);
  }
  const long = "/m/v1/json/demo".padEnd(limits.targetBytes,"a");
  assert.equal(parseTransportTarget("GET",long).target,long);
  assert.equal(parseTransportTarget("GET",long + "x"),null);
  assert.equal(parseTransportTarget("GET","/m/v1/json/demo?q=a+b%2Bc&&x=2?x").query,"q=a+b%2Bc&&x=2?x");
  // The new physical parser can accept an unregistered resource. Only the gateway knows its visibility.
  assert.ok(parseTransportTarget("GET","/m/v1/json/future/resource"));
  assert.equal(permitted("GET",capabilityTarget),false);
});

test("entry validation is independent of business registration, class and profile must match on every entry", () => {
  const registration={kind:"download",profile:"inline"};
  const lookup=(method,resource,query)=> method==="GET" && resource==="demo/object" && query==="variant=1" ? registration : null;
  for (const entry of Object.keys(ingressChains)) {
    assert.equal(resolveMobileTarget("GET","/m/v1/download/inline/demo/object?variant=1",lookup).registered,registration,entry);
    assert.equal(resolveMobileTarget("GET",capabilityTarget,lookup).probe,true);
    for (const wrong of ["json","stream","download/package"])
      assert.equal(resolveMobileTarget("GET","/m/v1/"+wrong+"/demo/object?variant=1",lookup).body.code,"TRANSPORT_CLASS_MISMATCH");
    assert.equal(resolveMobileTarget("GET","/m/v1/json/private-control",lookup).body.code,"MOBILE_ROUTE_NOT_FOUND");
  }
});

test("AP-SIG-V2 vectors verify with public P-256 SPKI and DER, using raw body and target", async () => {
  for (const v of vectors.signatures) {
    const a = attempt(v);
    assert.equal(hash(a.body),v.bodySha256);
    assert.equal(signatureInputV2(a),v.preimage);
    assert.equal(hash(Buffer.from(v.preimage,"utf8")),v.preimageSha256);
    const result = await authorizeRelayAttempt(a,{pairing:vectors.pairing,nowSeconds:+v.timestamp,reserve:()=>true});
    assert.deepEqual(result,{node:a.node,device:a.device});
  }
  const a=attempt(vectors.signatures[1]);
  assert.equal(signatureInputV2({...a,operationId:"unused"}),a.preimage);
  assert.notEqual(signatureInputV2({...a,body:Buffer.concat([a.body,Buffer.from(" ")])}),a.preimage);
});

test("class, profile, raw encoding, method, nonce and meaningful conditional headers are signed", async () => {
  let claims = 0;
  const options = {pairing:vectors.pairing,nowSeconds:1800000000,reserve:()=>{claims++;return true;}};
  for (const [index,changes] of [
    [0,{headers:{"if-none-match":"*"}}],[0,{target:vectors.signatures[0].target.replace("%2F","%2f")}],
    [0,{nonce:"different_attempt_02"}],[0,{timestamp:"1799999999"}],[0,{target:"/m/v1/stream/demo/items"}],
    [1,{method:"PATCH"}],[1,{headers:{prefer:"return=minimal"}}],[2,{body:Buffer.from("{}")}],
    [3,{headers:{"last-event-id":"f:26"}}],[4,{target:vectors.signatures[4].target.replace("/package/","/inline/")}],
    [4,{headers:{range:"bytes=0-"}}],[4,{headers:{...vectors.signatures[4].headers,"if-range":'"older"'}}],
  ]) assert.equal((await authorizeRelayAttempt({...attempt(vectors.signatures[index]),...changes}, options)).body.code,"RELAY_SIGNATURE");
  assert.equal((await authorizeRelayAttempt({...attempt(vectors.signatures[0]),device:"f".repeat(32)},options)).body.code,"DEVICE_AUTH_REQUIRED");
  assert.equal(claims,0);
  assert.throws(()=>signatureInputV2({...attempt(vectors.signatures[0]),body:Buffer.from("x")}));
  assert.throws(()=>signatureInputV2({...attempt(vectors.signatures[0]),headers:{"if-none-match":"a","If-None-Match":"b"}}));
});

test("verified nonce claim is atomic across connections and survives reopening SQLite at the last legal second", async () => {
  const a=attempt(vectors.signatures[0]), {timestamp,firstAccepted,lastAccepted,expiresExclusive}=vectors.nonceWindow;
  const root=await mkdtemp(join(tmpdir(),"transport-b0-")), file=join(root,"claims.sqlite");
  let db=new DatabaseSync(file);
  try {
    db.exec("CREATE TABLE claims(node TEXT,device TEXT,nonce TEXT,expires INTEGER,PRIMARY KEY(node,device,nonce))");
    const reserve = ({node,device,nonce,expiresExclusive}) => db.prepare(
      "INSERT INTO claims VALUES(?,?,?,?) ON CONFLICT DO NOTHING").run(node,device,nonce,expiresExclusive).changes === 1;
    const auth = nowSeconds => authorizeRelayAttempt(a,{pairing:vectors.pairing,nowSeconds,reserve});
    const both=await Promise.all([auth(firstAccepted),auth(firstAccepted)]);
    assert.equal(both.filter(r=>r.device===a.device).length,1);
    assert.equal(both.find(r=>r.body).body.code,"RELAY_REPLAY");
    db.close(); db=new DatabaseSync(file);
    db.prepare("DELETE FROM claims WHERE expires<=?").run(timestamp+90);
    assert.equal((await auth(timestamp+90)).body.code,"RELAY_REPLAY");
    assert.equal(nonceClaim(a,lastAccepted).expiresExclusive,expiresExclusive);
    assert.equal((await auth(timestamp+91)).body.code,"RELAY_SIGNATURE");
    const unavailable=await authorizeRelayAttempt(a,{pairing:vectors.pairing,nowSeconds:timestamp,reserve:()=>{throw Error("offline");}});
    assert.equal(unavailable.body.code,"NONCE_STORE_UNAVAILABLE");
    assert.equal(unavailable.body.delivery,"not_forwarded");
  } finally { db.close(); await rm(root,{recursive:true,force:true}); }
});

test("trusted ingress needs both a loopback peer and its own credential; upstream headers use positive lists", () => {
  const local={entry:"relay",deviceId:"test-device",remoteAddress:"127.0.0.1",expectedToken:"a".repeat(48),suppliedToken:"a".repeat(48)};
  for(const ip of ["127.0.0.1","::ffff:127.0.0.1","::1"]) assert.ok(trustedIngress({...local,remoteAddress:ip}));
  for(const override of [{remoteAddress:"192.0.2.4"},{entry:"lan"},{remoteAddress:"127.7.fake"},{suppliedToken:""},
    {expectedToken:""},{suppliedToken:"x".repeat(48)},{deviceId:undefined}]) assert.equal(trustedIngress({...local,...override}),false);
  const forged={Host:"example.invalid",Authorization:"fake","X-Forwarded-For":"127.0.0.1","X-Pocket-Ingress-Token":"fake",
    "X-Pocket-Edge":"relay","X-Pocket-Device-Id":"fake","Last-Event-ID":"f:4","if-range":tag,"accept-encoding":"gzip"};
  assert.deepEqual(requestHeaders("GET",route("stream"),forged),{"last-event-id":"f:4","accept-encoding":"identity"});
  assert.deepEqual(requestHeaders("GET",route("download/package"),forged),{"if-range":tag,"accept-encoding":"identity"});
  assert.throws(()=>requestHeaders("GET",route("stream"),{"Last-Event-ID":"line\nbreak"}));
});

test("authenticated path probe must match gateway and every hop of the selected entry; cache keys separate origins", () => {
  const keys=new Set();
  for(const [entry,hops] of Object.entries(ingressChains)){
    const scope={entry,gatewayId:"gateway-A",origin:"https://one.example.invalid"};
    const result={status:200,headers:{[wireHeaders.version]:transportVersion,[wireHeaders.gateway]:scope.gatewayId},
      body:{version:transportVersion,entry,hops,gatewayId:scope.gatewayId}};
    let body=gatewayCapability(scope);
    for (const hop of hops.slice(1)) {
      assert.equal(acceptsCapability(scope,{...result,body}),false);
      assert.equal(extendCapability(scope,hop,{...result,body,headers:{}}),null);
      body=extendCapability(scope,hop,{...result,body});
    }
    assert.deepEqual(body,result.body);
    assert.ok(acceptsCapability(scope,result));keys.add(capabilityCacheKey(scope));
    assert.equal(acceptsCapability(scope,{...result,headers:{}}),false);
    assert.equal(acceptsCapability(scope,{...result,body:{ok:true}}),false);
    assert.equal(acceptsCapability(scope,{...result,body:{...result.body,hops:hops.slice(1)}}),false);
    assert.equal(acceptsCapability({...scope,gatewayId:"gateway-B"},result),false);
    keys.add(capabilityCacheKey({...scope,origin:"https://two.example.invalid"}));
    keys.add(capabilityCacheKey({...scope,gatewayId:"gateway-B"}));
  }
  assert.equal(keys.size,9);
  for(const method of ["POST","PATCH"]){
    assert.equal(fallbackAction(method,{capabilityMissing:true}),"query_receipt");
    assert.equal(fallbackAction(method,{capabilityMissing:true,authenticatedNotForwarded:true}),"legacy");
  }
  assert.equal(fallbackAction("GET",{capabilityMissing:true}),"legacy");
});

test("UTF-8 serialization of actual request/chunk shapes fits the WS payload including two layers of base64 for upload", () => {
  assert.equal(limits.requestBytes,maxRequest);assert.equal(limits.frameBytes,maxFrame);assert.equal(limits.downloadChunkBytes,apkChunkBytes);
  const target="/m/v1/json/items".padEnd(limits.targetBytes,"x"), full=Buffer.alloc(limits.requestBytes,32);
  full.write("{}");
  const a=attempt(vectors.signatures[1]);
  const auth={[wireHeaders.nonce]:a.nonce,[wireHeaders.signature]:a.signature,[wireHeaders.device]:a.device,[wireHeaders.timestamp]:a.timestamp};
  const f=requestFrame({method:"PATCH",id,target,body:full,headers:auth});
  assert.equal(Buffer.from(f.body,"base64").length,131072);
  assert.throws(()=>requestFrame({...f,body:Buffer.alloc(131073)}),/RELAY_LIMIT/);
  const bound=encodedFrameBytes(f)-encodedFrameBytes(f.headers)+limits.requestFrameHeadersBytes;
  assert.equal(bound,vectors.budgets.maxRequestFrameBytes);
  assert.equal(maxFrame-bound,vectors.budgets.requestHeadroomBytes);
  assert.throws(()=>requestFrame({method:"POST",id,target,body:full,headers:{...auth,accept:'"'.repeat(2048),prefer:'"'.repeat(2048)}}),/RELAY_LIMIT/);
  const chunkBytes = length => encodedFrameBytes({id,type:"chunk",data:Buffer.alloc(length).toString("base64")});
  for(const [length,expected] of [[limits.ordinaryChunkBytes,vectors.budgets.ordinaryFrameBytes],[apkChunkBytes,vectors.budgets.downloadFrameBytes]])
    assert.equal(chunkBytes(length),expected);
  assert.ok(chunkBytes(vectors.budgets.maxBase64ChunkBytes)<=maxFrame);
  assert.ok(chunkBytes(vectors.budgets.maxBase64ChunkBytes+1)>maxFrame);
  const upload={operationId:"fixture-upload-001",action:"append",offset:0,data:Buffer.alloc(65536).toString("base64")};
  const bytes=Buffer.from(JSON.stringify(upload));assert.equal(bytes.length,vectors.budgets.attachmentChunkJsonBytes);
  assert.ok(encodedFrameBytes(requestFrame({id,method:"POST",target,headers:auth,body:bytes}))<maxFrame);
});

test("JSON and SSE forward metadata, enforce decoded and wire totals incrementally, and abort truncated responses", () => {
  const json=route("json"), stream=route("stream");
  const plan=responsePlan(json,200,{"Content-Type":"application/json; charset=utf-8",Vary:"Accept-Encoding",
    "Content-Encoding":"gzip",ETag:tag,"Cache-Control":"private, no-cache","content-length":"4300"});
  assert.equal(plan.headers.vary,"Accept-Encoding");assert.equal(plan.headers.etag,tag);
  assert.equal(plan.headers["content-encoding"],"gzip");assert.equal(plan.headers["cache-control"],"private, no-cache");
  checkBodyProgress(plan,4300,limits.jsonDecodedBytes,true);
  assert.throws(()=>checkBodyProgress(plan,4300,limits.jsonDecodedBytes+1),/RELAY_RESPONSE_TOO_LARGE/);
  assert.throws(()=>checkBodyProgress(plan,4299,100,true),/MISMATCH/);
  const fixture=Buffer.from(JSON.stringify({text:"x".repeat(1024*1024)}));
  assert.equal(fixture.length,vectors.budgets.legacyLargeJsonBytes);
  const identity=responsePlan(json,200,{"content-type":"application/json"});
  let read=0;
  for(;read<fixture.length;){read+=Math.min(limits.ordinaryChunkBytes,fixture.length-read);checkBodyProgress(identity,read,read);}
  assert.ok(read>maxFrame);
  assert.throws(()=>responsePlan(json,200,{"content-type":"application/json","content-length":String(limits.jsonDecodedBytes+1)}),/TOO_LARGE/);
  checkResponseChunk("json",32768,limits.responseQueueBytes-32768);
  assert.throws(()=>checkResponseChunk("json",32768,limits.responseQueueBytes-32768+1),/TOO_LARGE/);
  assert.throws(()=>checkResponseChunk("stream",32769,0),/MISMATCH/);
  checkResponseChunk("download",limits.downloadChunkBytes,0);
  assert.throws(()=>checkResponseChunk("download",1,0,true),/MISMATCH/);
  const live=responsePlan(stream,200,{"content-type":"text/event-stream; charset=utf-8"});
  assert.equal(live.mode,"stream");checkBodyProgress(live,20*1024*1024,20*1024*1024);
  const expired=responsePlan(stream,410,{"content-type":"application/json","x-pocket-hop":"gateway","x-pocket-error-code":"CURSOR_EXPIRED"});
  assert.equal(expired.mode,"json");assert.equal(expired.headers["x-pocket-error-code"],"CURSOR_EXPIRED");
  assert.throws(()=>responsePlan(stream,200,{"content-type":"application/json"}),/MISMATCH/);
  assert.throws(()=>responsePlan(json,302,{location:"https://example.invalid"}),/MISMATCH/);
  const cached=responsePlan(json,304,{etag:tag});checkBodyProgress(cached,0,0,true);
  assert.throws(()=>checkBodyProgress(cached,1,1));
  assert.equal(responseFailure(false,"RELAY_TRANSPORT_MISMATCH","relay_connector").error.status,502);
  assert.deepEqual(responseFailure(true,"RELAY_RESPONSE_TOO_LARGE","relay_edge"),{action:"abort",cancelUpstream:true});
});

test("independent slots reserve admission for small images even with full non-thumbnail demand", () => {
  const small=route("download/thumb"), json=route("json"), active=[];
  for(const p of ["package","inline","attachment"]){
    const big=route("download/"+p);
    for(let n=0;n<2;n++){assert.ok(canAdmit(big,active));active.push(big);}
    assert.equal(canAdmit(big,active),false);
  }
  const s=route("stream");
  for(let i=0;i<8;i++){assert.ok(canAdmit(s,active));active.push(s);}
  assert.equal(canAdmit(s,active),false);
  while(canAdmit(json,active)) active.push(json);
  assert.equal(active.length,30);
  for(let n=0;n<2;n++){assert.ok(canAdmit(small,active));active.push(small);}
  assert.equal(active.length,32);assert.equal(canAdmit(small,active),false);
  active.splice(0,1);assert.ok(canAdmit(json,active));
  const alwaysReady=new Set(Object.keys(downloadProfiles));
  let previous="thumb";
  const sequence=Array.from({length:8},()=>previous=nextDownloadProfile(alwaysReady,previous));
  assert.deepEqual(sequence,["inline","attachment","package","artifact","thumb","inline","attachment","package"]);
  assert.equal(nextDownloadProfile(new Set(["thumb"]),"thumb"),"thumb");
  assert.equal(nextDownloadProfile(new Set(),"package"),null);
});

test("download profiles enforce MIME, whole representation size, WebP private caching, and exact single ranges", () => {
  for(const [name,p] of Object.entries(downloadProfiles)){
    const d=route("download/"+name);
    const headers={"content-type":p.mime?.[0] ?? "text/plain","content-length":String(p.maxBytes),
      etag:tag,"cache-control":p.mime?.includes("image/webp")?"private, max-age=900, immutable":"private, no-store"};
    const plan=responsePlan(d,200,headers);assert.equal(plan.maxWireBytes,p.maxBytes);
    checkBodyProgress(plan,p.maxBytes,p.maxBytes,true);assert.throws(()=>checkBodyProgress(plan,p.maxBytes-1,p.maxBytes-1,true));
    assert.throws(()=>responsePlan(d,200,{...headers,"content-length":String(p.maxBytes+1)}));
    if(name==="attachment"){
      const {etag,...withoutTag}=headers;
      assert.equal(responsePlan(d,200,withoutTag).headers["content-security-policy"],"default-src 'none'; sandbox");
    } else assert.throws(()=>responsePlan(d,200,{...headers,etag:'"short"'}));
    const partial={...headers,"content-length":"2","content-range":"bytes 4-5/6"};
    if(p.range) {
      for(const range of ["bytes=4-5","bytes=4-","bytes=-2"]) assert.equal(responsePlan(d,206,partial,{range,"if-range":tag}).expectedBytes,2);
      for(const req of [{},{range:"bytes=2-3"},{range:"bytes=4-5","if-range":'"other"'}]) assert.throws(()=>responsePlan(d,206,partial,req));
      assert.throws(()=>responsePlan(d,206,{...partial,"content-range":"bytes 4-5/"+(p.maxBytes+1)},{range:"bytes=4-5"}));
    } else assert.throws(()=>responsePlan(d,206,partial,{range:"bytes=4-5"}));
    if(name==="thumb" || name==="inline") {
      assert.throws(()=>responsePlan(d,200,{...headers,"content-type":"image/png"}));
      assert.throws(()=>responsePlan(d,304,{...headers,"cache-control":"private, max-age=901, immutable"}));
      assert.equal(responsePlan(d,304,headers).headers.etag,tag);
    }
  }
  const pack=route("download/package");
  const invalid=responsePlan(pack,416,{"content-range":"bytes */300","content-type":"application/octet-stream","content-length":"0"});
  assert.equal(invalid.mode,"empty");assert.equal(invalid.headers["content-range"],"bytes */300");
  assert.throws(()=>responsePlan(pack,416,{}));
  assert.equal(responsePlan(pack,200,{"content-type":"application/octet-stream",etag:tag,"content-length":"42"}).mode,"download");
});

test("portable download vector resumes across three ACK chunks and checks the full object digest",()=>{
  for (const {name,maxBytes,canRange,slots} of vectors.profiles) {
    assert.equal(downloadProfiles[name].maxBytes,maxBytes);
    assert.equal(downloadProfiles[name].range,canRange);
    assert.equal(limits.perDownloadProfile,slots);
  }
  const v=vectors.resume, blob=Buffer.alloc(v.bytes), hashState=createHash("sha256");
  for(let i=0;i<blob.length;i++) blob[i]=i%251;
  let chunks=0;
  const etag='"'+v.sha256+'"';
  for(const [start,end] of [[0,v.firstBytes-1],[v.firstBytes,v.bytes-1]]) {
    const plan=responsePlan(route("download/package"),206,{"content-type":"application/octet-stream",etag,
      "content-range":`bytes ${start}-${end}/${v.bytes}`,"content-length":String(end-start+1)},
      {range:`bytes=${start}-${end}`,"if-range":etag});
    let count=0;
    for(let at=start;at<=end;at+=limits.downloadChunkBytes){
      const slice=blob.subarray(at,Math.min(end+1,at+limits.downloadChunkBytes));
      const frame={id,type:"chunk",data:slice.toString("base64")};
      assert.ok(encodedFrameBytes(frame)<=maxFrame);
      hashState.update(Buffer.from(frame.data,"base64"));count+=slice.length;chunks++;
      checkBodyProgress(plan,count,count);
    }
    checkBodyProgress(plan,count,count,true);
  }
  assert.equal(chunks,3);
  assert.equal(hashState.digest("hex"),v.sha256);
});

test("wire errors preserve status, hop, phase, retry and delivery certainty",()=>{
  for(const v of vectors.errors){
    const error=wireError(v.code,v.hop,"fixture message",v.delivery);
    assert.equal(error.status,v.status);
    assert.deepEqual(error.headers,{"x-pocket-hop":v.hop,"x-pocket-error-code":v.code});
    assert.deepEqual(error.body,{ok:false,error:v.code,code:v.code,hop:v.hop,phase:v.phase,upstreamStatus:null,
      retryable:v.retryable,delivery:v.delivery,message:"fixture message"});
  }
});
