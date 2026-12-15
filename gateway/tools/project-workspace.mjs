// Local project onboarding. RuntimeBus owns native creation, APM owns its
// registry when configured. Neither the phone nor a second PC holds a path map.
import { mkdir, realpath, stat } from "node:fs/promises";
import { join, relative, resolve, basename } from "node:path";
import { pathToFileURL } from "node:url";
import { parseArgs } from "node:util";
import { readConfig } from "../config.mjs";
import { sessionProjectOverrides } from "../storage/session-project-overrides.mjs";
import { loadGatewayId } from "../storage/gateway-identity.mjs";
import { workspaceProject } from "../contracts/document-roots.mjs";
import { buildLocalWorkspaceProjects } from "../contracts/workbench-port.mjs";
import { workspaceKey } from "../shared/workspace-path.mjs";
import { splitSessionKey } from "../contracts/session-key.mjs";
import { sha } from "../shared/common.mjs";

async function request(origin,headers,path,body,method=body?"POST":"GET") {
  const res=await fetch(origin+path,{method,headers:{"content-type":"application/json",...headers},
    signal:AbortSignal.timeout(25000),redirect:"error",body:body && JSON.stringify(body)});
  const data=await res.json();
  if (!res.ok || data.ok===false) throw Error(data.message || data.detail || data.error || "HTTP "+res.status);
  return data;
}

async function prepareDirectory(config,options) {
  const first=config.workspaceRoots?.[0];
  const raw=options.cwd || (first && basename(options.name)===options.name && join(first,options.name));
  if (!raw) throw Error("Specify --cwd or configure workspaceRoots");
  const cwd=resolve(raw);
  const explicit=config.defaultWorkspaces?.some(x=>workspaceKey(resolve(x))===workspaceKey(cwd));
  if (!explicit && !workspaceProject(config,cwd,{platform:process.platform}))
    throw Error("Select a first-level project in workspaceRoots or an explicit default workspace");
  if (!explicit && relative(resolve(cwd,".."),await realpath(resolve(cwd,"..")))) throw Error("Project parent is redirected");
  await mkdir(cwd,{recursive:true});
  const actual=await realpath(cwd);
  if (relative(cwd,actual) || !(await stat(actual)).isDirectory()) throw Error("Use the actual project directory");
  return actual;
}

async function ensureCoordinator(config,project,options,existing) {
  if (existing) {
    if (options.session && options.session!==existing) throw Error("Coordinator already exists; use handoff");
    return existing;
  }
  const runtime=Boolean(config.runtimeToken);
  const origin=runtime && config.agentBusUrl || "http://127.0.0.1:"+config.port;
  const headers=runtime ? {authorization:"Bearer "+config.runtimeToken} : {"x-pocket-app-key":config.appKey};
  const route=runtime ? "/api/runtime/v1/sessions" : "/api/agents/sessions";
  if (options.session) {
    const row=await request(origin,headers,route+"/"+encodeURIComponent(options.session));
    const session=row.session ?? row;
    if ((session.sessionKey ?? session.id)!==options.session ||
        workspaceKey(session.cwd ?? session.workspace)!==workspaceKey(project.cwd)) throw Error("Session workspace mismatch");
    return options.session;
  }
  if (!options.platform) return;
  const operationId="workspace-"+sha(JSON.stringify([project.gatewayId,project.id,"lead"])).slice(0,32);
  const result=await request(origin,headers,route,{operationId,agent:options.platform,cwd:project.cwd,
    title:project.name+" · "+(options.label || "Coordinator"),...(options.model && {model:options.model})});
  const key=result.session?.sessionKey ?? result.session?.id ?? result.sessionId;
  if (result.canResume || splitSessionKey(key)?.platform!==options.platform) throw Error("Session not confirmed: "+operationId);
  return key;
}

async function registerApm(config,options,context) {
  const {readApmConnection}=await import("../bff/apm/project-source.mjs");
  const {origin,headers}=await readApmConnection(config.apmConnectionFile);
  const api=(...args)=>request(origin,headers,...args);
  const projects=async()=>{
    const snapshot=await api("/api/integration/project-state");
    if (!snapshot.available) throw Error("APM project state unavailable");
    return snapshot.projects.filter(p=>p.registered && p.selectable!==false);
  };
  const match=rows=>rows.find(p=>(p.name || p.id).toLowerCase()===options.name.toLowerCase());
  const owns=p=>(p.workspaceRoots ?? [p.workspace]).some(x=>workspaceKey(x)===workspaceKey(context.cwd));
  const current=await projects();
  let project=match(current);
  if (!project) {
    if (current.some(owns)) throw Error("Workspace already registered under another name");
    if (!options.source || !options.approval) throw Error("APM registration needs --source and --approval references");
    const evidence=join(context.cwd,".evidence");
    await mkdir(evidence,{recursive:true});
    await api("/api/command",{
      action:"register_project",operation_id:"workspace-"+sha(context.gatewayId+":"+workspaceKey(context.cwd)+":"+options.name).slice(0,32),
      project:options.name,write_root:context.cwd,evidence_root:evidence,
      source_ref:options.source,approval_ref:options.approval,
    });
    project=match(await projects());
  }
  if (!project || !owns(project)) throw Error("APM did not confirm this project directory");
  const link={...context,id:project.id,name:project.name || project.id};
  const existing=async()=> (await api("/api/projects/coordinators")).items
    .find(row=>row.project.toLowerCase()===link.name.toLowerCase())?.session_id;
  const prior=await existing();
  const sessionId=await ensureCoordinator(config,link,options,prior);
  if (sessionId && !prior) {
    const latest=await existing();
    if (latest && latest!==sessionId) throw Error("APM coordinator changed; retained existing assignment");
    if (!latest) await api("/api/projects/"+encodeURIComponent(link.name)+"/coordinator",
      {session_id:sessionId,label:options.label || link.name+" Coordinator"},"PUT");
    if (await existing()!==sessionId) throw Error("Coordinator binding not confirmed");
  }
  return {...link,sessionId,provider:"apm"};
}

export async function onboardProject(config,options) {
  if (!options.name?.trim() && !options.archive) throw Error("Specify --name");
  if (options.archive && config.apmConnectionFile) throw Error("Archive a managed project in APM");
  const gatewayId=await loadGatewayId(config.stateDir);
  const cwd=options.archive ? undefined : await prepareDirectory(config,options);
  if (config.apmConnectionFile) return registerApm(config,options,{gatewayId,cwd});
  const store=sessionProjectOverrides(join(config.stateDir,"session-projects.sqlite"));
  try {
    if (options.archive) {
      store.archiveLocal(options.archive);
      return {gatewayId,id:options.archive,archived:true};
    }
    const rows=store.localProjects();
    const sameRoot=row=>workspaceKey(row.workspace)===workspaceKey(cwd);
    const legacy=buildLocalWorkspaceProjects(config);
    const prior=rows.find(sameRoot) ?? legacy.find(sameRoot);
    const id=options.id || prior?.id || "local-"+sha(options.name).slice(0,20);
    if (prior && prior.id!==id || legacy.some(p=>p.id===id && !sameRoot(p))) throw Error("Project identity conflict");
    const old=rows.find(p=>p.id===id);
    if (old && !sameRoot(old) && !options.id) throw Error("Moving a project requires its --id");
    const project={gatewayId,id,name:options.name,cwd,provider:"local-workspace"};
    const save=coordinator=>store.registerLocal({id,name:project.name,workspace:cwd,coordinator});
    save(old?.coordinator);
    const sessionId=await ensureCoordinator(config,project,options,old?.coordinator);
    if (sessionId && !old?.coordinator) save(sessionId);
    return {...project,sessionId};
  } finally {store.close();}
}

if (process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href) {
  const options=Object.fromEntries(["config","name","cwd","platform","session","model","id","label","archive","source","approval"]
    .map(key=>[key,{type:"string"}]));
  const {values}=parseArgs({options});
  try {
    const config=await readConfig(values.config);
    console.log(JSON.stringify(await onboardProject(config,values)));
  } catch (error) {
    console.error(error.message);
    process.exitCode=1;
  }
}
