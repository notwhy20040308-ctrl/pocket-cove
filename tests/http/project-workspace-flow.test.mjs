import { test } from "node:test";
import assert from "node:assert/strict";
import { join } from "node:path";
import { mkdir, mkdtemp, realpath, rm, writeFile } from "node:fs/promises";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { createWorkbenchProvider } from "../../gateway/bff/apm/workbench-provider.mjs";
import { resolveConfiguredDeviceRoots } from "../../gateway/http/device-files.mjs";
import { createServer } from "node:http";
import { onboardProject } from "../../gateway/tools/project-workspace.mjs";
import { fixture } from "../e2e/gateway/fixture.mjs";

async function setup(t, apm) {
  const dir = await mkdtemp(join(await realpath(process.cwd()), ".workspace-flow-"));
  const root = join(dir,"projects");
  await mkdir(root);
  let gateway, server;
  t.after(async () => {
    await gateway?.close();
    server?.closeAllConnections();
    server?.close();
    await rm(dir, {recursive:true, force:true, maxRetries:4, retryDelay:100});
  });
  const listen = async server => {
    await new Promise(res => server.listen(0, "127.0.0.1", res));
    return "http://127.0.0.1:"+server.address().port;
  };
  const cfg = {
    stateDir:join(dir,"state"), workspaceRoots:[root], appKey:"workspace-flow-test-key-12345", usageIndexMode:"legacy",
    codexHome:join(dir,"codex"), antigravityBrain:join(dir,"brain"), antigravityUsageSnapshot:null,
  };
  if (apm) {
    server = createServer(apm);
    cfg.apmConnectionFile=join(dir,"connection.json");
    await writeFile(cfg.apmConnectionFile,JSON.stringify({url:await listen(server),token:"fixture"}));
  }
  gateway=await createGateway(cfg, { workbenchProvider: createWorkbenchProvider });
  const origin=await listen(gateway.server);
  const read=async path=>{
    const response=await fetch(origin+"/api/"+path,{headers:{"x-pocket-app-key":cfg.appKey}});
    assert.equal(response.status,200,path);
    return response.json();
  };
  return {cfg,root,read,gateway,origin};
}

test("local onboarding uses the running gateway, preserves identity on move and hides archived projects", async t=>{
  const {root,read,cfg,gateway}=await setup(t);
  const args={name:"Portable",id:"portable-one"};
  const project=await onboardProject(cfg,args);
  const cwd=join(root,args.name);
  assert.equal(project.cwd,cwd);
  const files=await read("device/files/roots");
  assert.equal(files.gatewayId,project.gatewayId);
  assert.deepEqual(files.roots.map(x=>x.label),["Portable"]);
  await writeFile(join(cwd,"test.md"),"ready");
  const preview=await read("device/files/preview?root="+files.roots[0].id+"&path=test.md");
  assert.match(JSON.stringify(preview),/ready/);
  assert.ok((await read("workbench/projects")).projects.some(p=>p.id===args.id));
  const next=await onboardProject(cfg,{...args,name:"Renamed",cwd:join(root,"Moved")});
  assert.equal(next.id,project.id);
  assert.deepEqual((await read("device/files/roots")).roots.map(x=>x.label),["Moved"]);
  assert.equal((await gateway.projectContext.classify({workspace:next.cwd})).projectId,project.id);
  await onboardProject(cfg,{archive:project.id});
  assert.deepEqual((await read("device/files/roots")).roots,[]);
  assert.ok(!(await read("workbench/projects")).projects.some(p=>p.id===args.id));
  assert.equal((await gateway.projectContext.classify({workspace:next.cwd})).projectId,project.id);
});

test("APM + RuntimeBus onboarding reuses the native session when binding resumes",async t=>{
  let project, lead, starts=0, registrations=0, bindings=0, payload;
  const {cfg,read,root}=await setup(t,async(req,res)=>{
    let data="";
    for await (const chunk of req) data+=chunk;
    const body=data && JSON.parse(data);
    const send=obj=>res.end(JSON.stringify(obj));
    switch (req.url) {
      case "/api/integration/project-state":
        return send({schemaVersion:1,available:true,projects:project?[project]:[],tasks:[],bindings:[]});
      case "/api/command":
        registrations++;
        assert.equal(body.action,"register_project");
        project={id:"stable",name:body.project,workspaceRoots:[body.write_root],registered:true,selectable:true};
        return send({ok:true});
      case "/api/projects/coordinators":return send({items:lead?[lead]:[]});
      case "/api/runtime/v1/sessions":
        assert.equal(req.headers.authorization,"Bearer fixture-runtime");
        if (!payload) { payload=body; starts++; }
        else assert.deepEqual(body,payload);
        return send({session:{sessionKey:"antigravity:fixture"}});
      case "/api/projects/Art/coordinator":
        if (!bindings++) {res.statusCode=503; return send({error:"APM unavailable"});}
        lead={project:"Art",session_id:body.session_id};
        return send({ok:true});
      default:res.writeHead(404).end();
    }
  });
  const {readFile}=await import("node:fs/promises");
  cfg.agentBusUrl=JSON.parse(await readFile(cfg.apmConnectionFile,"utf8")).url;
  cfg.runtimeToken="fixture-runtime";
  const args={name:"Art",platform:"antigravity",source:"fixture",approval:"fixture"};
  await assert.rejects(onboardProject(cfg,args),/APM unavailable/);
  const result=await onboardProject(cfg,args);
  assert.equal(result.id,"stable");
  assert.equal(result.sessionId,"antigravity:fixture");
  assert.deepEqual(await onboardProject(cfg,args),result);
  assert.equal(payload.cwd,join(root,"Art"));
  assert.equal(starts,1);
  assert.equal(registrations,1);
  assert.deepEqual((await read("device/files/roots")).roots.map(r=>r.label),["Art"]);
});

test("one command registers a local project and creates and binds its lead via the real RuntimeBus", async t=>{
  const root=await mkdtemp(join(await realpath(process.cwd()),".workspace-lead-"));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const options={codexManagedInstance:true,workspaceRoots:[root],usageIndexMode:"legacy"};
  const site=await fixture(t,options,cfg=>createGateway(cfg,{workbenchProvider:createWorkbenchProvider}));
  const config={...options,stateDir:join(site.root,"gateway"),runtimeToken:"runtime-fixture-token-independent",agentBusUrl:site.runtimeUrl()};
  const args={name:"Art",platform:"codex"};
  const result=await onboardProject(config,args);
  assert.match(result.sessionId,/^codex:/);
  assert.deepEqual(await onboardProject(config,args),result);
  const page=await (await site.fetcher("/api/workbench/projects?include_coordinators=1")).json();
  assert.ok(page.projects.some(p=>p.id===result.id));
  assert.equal(page.coordinators.items.find(p=>p.project==="Art").sessionId,result.sessionId);
});

test("APM registration appears in device roots without restart and follows move, outage and archive", async t=>{
  let project, offline=false;
  const {root,read,cfg,gateway}=await setup(t,(_,res)=>{
    if (offline) return res.writeHead(503).end();
    res.end(JSON.stringify({schemaVersion:1,available:true,projects:project?[project]:[],tasks:[],bindings:[]}));
  });
  const cwd=join(root,"art");
  const moved=join(root,"new-art");
  await mkdir(cwd);
  await mkdir(moved);
  const list=async()=> (await read("device/files/roots")).roots.map(r=>r.label);
  assert.deepEqual(await list(),[]);
  project={id:"art-id",name:"Art",registered:true,selectable:true,workspaceRoots:[cwd]};
  assert.deepEqual(await list(),["art"]);
  assert.equal((await gateway.projectContext.classify({workspace:cwd})).projectId,"art-id");
  assert.deepEqual(await resolveConfiguredDeviceRoots({...cfg,documentRoots:[]},gateway.projectContext),[]);
  offline=true;
  assert.deepEqual(await list(),["art"]);
  offline=false;
  project={...project,name:"Renamed",workspaceRoots:[moved]};
  assert.deepEqual(await list(),["new-art"]);
  assert.equal((await gateway.projectContext.classify({workspace:moved})).projectId,"art-id");
  project.selectable=false;
  assert.deepEqual(await list(),[]);
});
