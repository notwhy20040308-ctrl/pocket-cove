import test from "node:test";
import assert from "node:assert/strict";
import { once } from "node:events";
import { spawn } from "node:child_process";
import { randomBytes, randomUUID } from "node:crypto";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { commandPacks, publishPack } from "../gateway/tools/codex-desktop-control/command-packs.mjs";
import { mergeDesktopMenu, registeredCommands } from "../gateway/adapters/codex/registered-commands.mjs";

test("standalone goal declarations enable the native port and keep similarly named workspace skills addressable", async t => {
  const root = await mkdtemp(join(tmpdir(),"pocket-registry-"));
  t.after(() => rm(root,{recursive:true,force:true}));
  const base = join(root,"base.mjs"), extra = join(root,"extra.json");
  await writeFile(base,"export const abi=2,commands=[];");
  const prior = await publishPack(root,base);
  await writeFile(extra,JSON.stringify({id:"pack.mission",name:"mission",effect:"goal.create",description:"Start a mission",argsSpec:"text",requiresArgs:true}));
  const added=await publishPack(root,"--add",extra);
  const snap=await commandPacks(root).snapshot();
  assert.equal(snap.module.goalCommandVersion,1);
  const future={id:"pack.future",name:"future",description:"future",effect:"future.action"};
  const goal={id:"session.goal",name:"goal",description:"Goal",effect:"goal.create",argsSpec:"text",requiresArgs:true};
  const status={commandPackRevision:added.active,commandCatalog:[goal,...snap.definitions,future]};
  const commands=registeredCommands({status,goal:{execute:async()=>({})}});
  const menu=mergeDesktopMenu(commands,[{id:"skill.abc",name:"goal",source:"skill"}]);
  assert.deepEqual(menu.map(row=>[row.id,row.name]),[["session.goal","goal"],["pack.mission","mission"],["skill.abc","skills:goal"]]);
  assert.equal(menu[1].executionKind,"rpc_action");
  await writeFile(join(root,"command-packs","active.json"),"{bad");
  assert.equal((await commandPacks(root).snapshot()).id,prior.active);
  assert.equal((await publishPack(root,"--rollback")).active,prior.active);
});

async function until(read, accepts) {
  for (let retry = 0; retry < 100; retry++) {
    const value = await read();
    if (accepts(value)) return value;
    await delay(50);
  }
  assert.fail("Timed out waiting for bridge state");
}

test("a live bridge upgrades, rejects a bad pack and rolls back while the native owner keeps its approval and an in-flight command", {timeout:20000}, async t => {
  const root = await mkdtemp(join(tmpdir(), "pocket-hot-"));
  const home = join(root, "home");
  const threadId = randomUUID();
  await mkdir(home);
  const marker = join(root, "bridge-ready.json");
  const fixture = join(root, "native.cjs");
  const token = randomBytes(32).toString("hex");
  await writeFile(fixture, `
    const fs = require("node:fs");
    const threadId = process.env.QA_THREAD;
    const send = obj => console.log(JSON.stringify(obj));
    let held;
    require("node:readline").createInterface({input:process.stdin}).on("line", line=>{
      const p=JSON.parse(line);
      if(p.method === "initialize") {
        send({id:p.id,result:{platformFamily:"qa"}});
        send({id:42,method:"item/commandExecution/requestApproval",params:{threadId,turnId:"turn",itemId:"item",cwd:process.cwd(),command:"qa",availableDecisions:["decline","accept"]}});
      } else if(p.method==="thread/read") send({id:p.id,result:{thread:{id:threadId,status:{type:"idle"}}}});
      else if(p.method==="thread/goal/get"){ held=p.id; fs.writeFileSync(process.env.QA_HELD,"1"); }
      else if(p.method==="qa/release") send({id:held,result:{goal:null}});
      else if(p.id===42 && p.result?.decision==="decline") send({method:"serverRequest/resolved",params:{threadId,requestId:42}});
    });`);
  const bridgeFile = new URL("../gateway/tools/codex-desktop-control/stdio-bridge.mjs", import.meta.url);
  const { fileURLToPath } = await import("node:url");
  const bridge = spawn(process.execPath,[fileURLToPath(bridgeFile),fixture],{windowsHide:true,stdio:["pipe","ignore","inherit"],env:{
    ...process.env, CODEX_HOME:home,POCKET_PROBE_ROOT:root,POCKET_PROBE_MODE:"isolated",POCKET_PROBE_TOKEN:token,
    POCKET_PROBE_CODEX:process.execPath,QA_THREAD:threadId,QA_HELD:join(root,"held"),
  }});
  const exit = once(bridge,"exit");
  t.after(async()=>{bridge.stdin.end(); await exit; await rm(root,{recursive:true,force:true});});
  bridge.stdin.write(JSON.stringify({id:1,method:"initialize"})+"\n");
  const binding=await until(()=>readFile(marker,"utf8").then(JSON.parse).catch(()=>null),Boolean);
  const request = async (path, body) => {
    const r=await fetch("http://127.0.0.1:"+binding.port+path,{headers:{"x-pocket-probe":token},...(body && {method:"POST",body:JSON.stringify(body)})});
    assert.equal(r.status,200);
    return r.json();
  };
  const status=()=>request("/status");
  assert.equal((await status()).goalCommandVersion,1);
  const [approval]=(await request("/pending/list",{known:[]})).rows;
  assert.ok(approval.binding);
  const started=request("/control",{method:"thread/goal/get",params:{threadId}});
  await until(()=>readFile(join(root,"held"),"utf8").catch(()=>null),Boolean);
  const staged=join(root,"staged.mjs");
  await writeFile(staged,"export const abi=1,goalCommandVersion=0;export const compact=({startCompact})=>startCompact();");
  const switched=await publishPack(root,staged);
  await until(status,s=>s.commandPackRevision===switched.active && !s.goalCommandVersion);
  bridge.stdin.write(JSON.stringify({method:"qa/release"})+"\n");
  assert.deepEqual((await started).result,{goal:null});
  const row=await request("/pending/read",{binding:approval.binding});
  assert.equal(row.nativeRevision,approval.nativeRevision);
  const answer=await request("/pending/answer",{binding:approval.binding,revision:approval.nativeRevision,answer:{kind:"approval",decision:"deny"},operationId:"qa-decline"});
  assert.ok(answer.acceptedHash);
  await until(()=>request("/pending/read",{binding:approval.binding}),a=>a.confirmedOperationId==="qa-decline");
  const bad={...switched,active:"a".repeat(64),previous:switched.active};
  await writeFile(join(root,"command-packs","active.json"),JSON.stringify(bad));
  await until(status,s=>s.commandPackError==="PACK_REJECTED" && s.commandPackRevision===switched.active);
  await writeFile(join(root,"command-packs","active.json"),JSON.stringify(switched));
  await publishPack(root,"--rollback");
  await until(status,s=>s.commandPackRevision==="builtin" && s.goalCommandVersion===1 && !s.commandPackError);
  const after=JSON.parse(await readFile(marker,"utf8"));
  assert.deepEqual(after,binding);
});
