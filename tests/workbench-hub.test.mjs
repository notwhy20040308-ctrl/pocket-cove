import assert from "node:assert/strict";
import {once} from "node:events";
import {existsSync} from "node:fs";
import {mkdtemp, rm, writeFile} from "node:fs/promises";
import {tmpdir} from "node:os";
import {join} from "node:path";
import test from "node:test";
import {readConfig} from "../gateway/config.mjs";
import {createGateway} from "../gateway/create-gateway.mjs";
import {gatewayPermitted} from "../gateway/contracts/mobile-routes.mjs";
import {hubEnablePath,hubStatusPath} from "../gateway/contracts/workbench-hub.mjs";

async function profile(t, name, extra = {}) {
  const dir = await mkdtemp(join(tmpdir(), "pocket-hub-"+name+"-"));
  const file = join(dir,"gateway.json"), appKey = "isolated-local-workbench-"+name;
  await writeFile(file,JSON.stringify({appKey,...extra}));
  const cfg = {...await readConfig(file), codexHome:dir, antigravityBrain:dir, antigravityUsageSnapshot:null};
  let gateway, base;
  async function stop() {
    if (gateway) { gateway.server.closeAllConnections(); await gateway.close(); gateway = null; }
  }
  async function start() {
    gateway = await createGateway(cfg);
    gateway.server.listen(0,"127.0.0.1");
    await once(gateway.server,"listening");
    base = "http://127.0.0.1:"+gateway.server.address().port;
  }
  async function request(path, method = "GET", data, headers = {}) {
    const r = await fetch(base+path,{method,headers:{"X-Pocket-App-Key":appKey,"Content-Type":"application/json",...headers},
      ...(data !== undefined ? {body:JSON.stringify(data)} : {})});
    return {status:r.status,data:await r.json()};
  }
  t.after(async () => { await stop(); await rm(dir,{recursive:true,force:true}); });
  await start();
  return {cfg, start, stop, request};
}

test("authenticated opt-in is durable and scoped to the paired instance",async t => {
  const a = await profile(t,"a"), b = await profile(t,"b");
  assert.ok(gatewayPermitted("POST",hubEnablePath));
  assert.ok(gatewayPermitted("GET",hubStatusPath));
  assert.ok(!gatewayPermitted("GET",hubEnablePath));
  const first = (await a.request(hubStatusPath)).data;
  assert.equal(first.status,"disabled");
  assert.equal((await a.request(hubEnablePath,"POST",{},{"X-Pocket-App-Key":"wrong"})).status,401);
  assert.equal((await a.request(hubEnablePath,"POST",{port:8766})).status,422);
  assert.equal((await b.request(hubEnablePath,"POST",{},{"X-Pocket-Expected-Gateway-Id":first.gatewayId})).status,409);
  assert.equal((await a.request(hubEnablePath,"POST",{},{"X-Pocket-Expected-Hub-Mode":"external"})).data.code,"HUB_MODE_CHANGED");
  assert.ok(!existsSync(join(a.cfg.stateDir,"workbench-local.sqlite")));
  const enabled = await Promise.all([a.request(hubEnablePath,"POST",{}),a.request(hubEnablePath,"POST",{})]);
  assert.ok(enabled.every(r=>r.status===200 && r.data.status==="ready" && r.data.gatewayId===first.gatewayId));
  const list = await a.request("/api/workbench/issues");
  assert.deepEqual(list.data.items ?? list.data.issues, []);
  const staleHeaders = {"X-Pocket-Expected-Hub-Mode":"external","If-None-Match":"*"};
  assert.equal((await a.request("/api/workbench/issues","GET",undefined,staleHeaders)).status,409);
  const issue = await a.request("/api/workbench/issues","POST",{title:"Pairing QA",project:"sample"});
  assert.ok([200,201].includes(issue.status),JSON.stringify(issue));
  assert.equal((await b.request("/api/workbench/issues")).data.code,"APM_DISABLED");
  assert.equal((await b.request(hubStatusPath)).data.enabled,false);
  await a.stop(); await a.start();
  const after = await a.request("/api/workbench/issues?project=sample");
  assert.equal((after.data.items ?? after.data.issues)[0].title,"Pairing QA");
  assert.equal((await a.request("/api/health?readonly=1")).data.capabilities.apm,true);
});

test("an unavailable explicitly configured provider never creates a replacement ledger",async t => {
  const a=await profile(t,"external",{apmConnectionFile:"missing.json"});
  const state=(await a.request(hubEnablePath,"POST",{})).data;
  assert.equal(state.status,"unavailable");
  assert.equal(state.mode,"external");
  assert.equal(state.enabled,false);
  assert.ok(!existsSync(join(a.cfg.stateDir,"workbench-local.sqlite")));
});
