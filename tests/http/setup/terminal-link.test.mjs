import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, writeFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { randomUUID } from "node:crypto";
import { execFileSync } from "node:child_process";
import { terminalLink, terminalCardPath } from "../../../gateway/tools/device-handoff/terminal-link.mjs";
import { enrollment } from "../../../gateway/tools/setup/terminal-enrollment.mjs";

test("a discovered PC receives only its invitation; explicit local confirmation makes an independent OpenSSH destination", async t => {
  const base = await mkdtemp(join(tmpdir(),"terminal link "));
  t.after(()=>rm(base,{recursive:true,force:true,maxRetries:4}));
  const make = async (name, ip) => {
    const stateDir = await mkdtemp(join(base,name));
    const gatewayId = randomUUID();
    await writeFile(join(stateDir,"gateway-id"), gatewayId);
    return {stateDir,gatewayId, name, ip,
      node:{ID:randomUUID(),OS:"windows",HostName:name,UserID:7,Online:true,TailscaleIPs:[ip]}};
  };
  const home=await make("home","100.80.0.1"), work=await make("work","100.80.0.2");
  let offline=false;
  const client=(local,peer)=>terminalLink(local,{
    readStatus:async()=>({BackendState:"Running",Self:local.node,Peer:{peer:peer.node}}),
    discover:async()=>[{name:peer.name,address:peer.ip,gatewayId:peer.gatewayId}],
    request:async (url,init)=>{
      if (offline) throw Error("offline");
      assert.equal(url,"http://"+peer.ip+":8899"+terminalCardPath);
      assert.equal(init.method,"POST");
      const result=await peer.link.card(JSON.parse(init.body),local.ip,peer.ip);
      return Response.json(result,{status:result?200:404,headers:{"x-pocket-gateway-id":peer.gatewayId}});
    },
  });
  home.link=client(home,work);
  work.link=client(work,home);
  const offer=await home.link.offer("work");
  assert.equal(offer.status,"waiting_for_local_approval");
  assert.equal((await home.link.offer("work")).fingerprint,offer.fingerprint);
  assert.equal(await home.link.card(randomUUID(),work.ip,home.ip),null);
  await assert.rejects(home.link.connection(work.gatewayId),/WAITING_FOR_LOCAL_APPROVAL/);
  const hostFile=join(base,"host");
  execFileSync("ssh-keygen",["-q","-t","ed25519","-N","","-f",hostFile],{windowsHide:true});
  const hostKey=await readFile(hostFile+".pub","utf8");
  let installs=0;
  const ui=enrollment(work,{link:work.link,user:async()=>({account:"developer",administrator:true}),
    install:async item=>{
      installs++;
      assert.equal(item.ip,home.ip);
      assert.equal(item.address,work.ip);
      assert.equal(item.fingerprint,offer.fingerprint);
      assert.match(item.key,/^ssh-ed25519 /);
      return {ok:true,hostKey};
    }});
  const pending=await ui.pending();
  assert.equal(pending.requests.length,1);
  const input={account:"developer",gatewayId:home.gatewayId,fingerprint:offer.fingerprint};
  assert.equal((await ui.confirm(input)).code,"ADMIN_CONFIRMATION_REQUIRED");
  assert.equal(installs,0);
  assert.equal((await ui.confirm({...input,administrator:true})).ok,true);
  assert.equal(installs,1);
  assert.deepEqual(await ui.peers(async()=>[]),[{name:home.name,gatewayId:home.gatewayId,incomingOnly:true}]);
  const liveHome = {name:home.name,gatewayId:home.gatewayId,address:home.ip};
  assert.deepEqual(await ui.peers(async()=>[liveHome]),[liveHome]);
  assert.deepEqual(await ui.peers(async()=>[{...liveHome,gatewayId:work.gatewayId}]),[{...liveHome,gatewayId:work.gatewayId}]);
  const args=await home.link.connection(work.gatewayId);
  assert.equal(args.at(-1),work.ip);
  assert.equal(args.at(-2),"developer");
  assert.ok(args.includes("HostKeyAlias="+work.gatewayId));
  const output=execFileSync("ssh",["-G",...args],{encoding:"utf8",windowsHide:true,stdio:["ignore","pipe","pipe"]});
  assert.match(output,/^user developer\r?$/m);
  assert.match(output,/^hostname 100\.80\.0\.2\r?$/m);
  // Switching direction must not reuse the first grant, even between the same PCs.
  const local = enrollment(home,{link:home.link,user:async()=>({account:"homeuser",administrator:false}),
    install:async item=>{
      assert.equal(item.ip,work.ip);
      assert.equal(item.address,home.ip);
      assert.notEqual(item.fingerprint,offer.fingerprint);
      return {ok:true,hostKey};
    }});
  assert.deepEqual((await local.pending()).outgoing,[{gatewayId:work.gatewayId,status:"configured"}]);
  assert.equal((await ui.request(home.gatewayId)).status,"waiting_for_local_approval");
  assert.deepEqual((await ui.pending()).outgoing,[{gatewayId:home.gatewayId,status:"requested"}]);
  const [reverse] = (await local.pending()).requests;
  assert.equal(reverse.accepted,false);
  assert.equal((await ui.pending()).requests[0].accepted,true);
  assert.equal((await local.confirm({...reverse,account:"homeuser",administrator:false})).code,"CONFIGURED");
  assert.equal((await ui.request(home.gatewayId)).status,"configured");
  assert.deepEqual((await work.link.connection(home.gatewayId)).slice(-2),["homeuser",home.ip]);
  assert.equal(installs,1);
  offline=true;
  assert.deepEqual(await home.link.connection(work.gatewayId),args);
});
