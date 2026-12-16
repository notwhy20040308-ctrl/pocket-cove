import { tmpdir } from "node:os";
import { strict as assert } from "node:assert";
import { createServer } from "node:http";
import { mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { once } from "node:events";
import { DatabaseSync } from "node:sqlite";
import { createGateway } from "../../../gateway/create-gateway.mjs";

const evidenceRoot = resolve(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir());

export async function fixtureDirectory(prefix) {
  await mkdir(evidenceRoot, { recursive: true });
  return mkdtemp(join(evidenceRoot, prefix));
}

export const key = "fixture-key-not-a-real-secret";
export const id = "codex-fixture";
export const agId = "antigravity-fixture";
export const at = (val) => new Date(Date.UTC(2026, 10, 22, 0, 0, val)).toISOString();
export const path = (name, action = "messages") => "/api/agents/sessions/" + encodeURIComponent(name) + "/" + action;
export const row = (role, text, id, s, status = "completed") => ({
  type: "response_item", timestamp: at(s), payload: { type: "message", role, id, status,
    content: [{ type: role === "user" ? "input_text" : "output_text", text }] },
});
export const jsonl = (rows) => rows.map((value) => JSON.stringify(value) + "\n").join("");

export function response(res, status, data, headers = {}) {
  res.writeHead(status, { "content-type": "application/json", ...headers }).end(JSON.stringify(data));
}

export async function local(handler) {
  const server = createServer(handler);
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  return { url: "http://127.0.0.1:" + server.address().port,
    close: () => new Promise((done) => { server.close(done); server.closeAllConnections(); }) };
}

export async function fixture(t,initial={},factory=createGateway) {
  const root = await fixtureDirectory("checks-");
  const home = join(root,"codex");
  await mkdir(join(home,"sessions"),{recursive:true});
  const codexLog = join(home,"sessions","session.jsonl");
  await writeFile(codexLog,jsonl(Array.from({length:27},(_,i) => row(i%2 ? "assistant" : "user", i === 26 ? "字".repeat(13000) : "message " + i,"m"+i,i))));
  const index = new DatabaseSync(join(home,"state_5.sqlite"));
  index.exec("CREATE TABLE threads(id TEXT,title TEXT,rollout_path TEXT,updated_at INTEGER,updated_at_ms INTEGER,preview TEXT,archived INTEGER)");
  index.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?)").run(id,"Codex test",codexLog,1795305600,1795305600000,"a".repeat(200),0);
  index.close();

  const brain = join(root,"brain");
  const agDir = join(brain,agId,".system_generated","logs");
  const agLog = join(agDir,"transcript.jsonl");
  await mkdir(agDir,{recursive:true});
  await writeFile(agLog,jsonl([
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(1),step_index:10,content:"Antigravity question"},
    {source:"MODEL",type:"GENERIC",status:"DONE",created_at:at(2),step_index:11,content:"internal operation"},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(3),step_index:12,content:"Antigravity answer"},
  ]));

  const taps={antigravity:[]};
  const stub=await local(async (req,res) => {
    const chunks=[];
    for await (const part of req) chunks.push(part);
    const raw=Buffer.concat(chunks).toString("utf8");
    if (req.url === "/health") return response(res,200,{ok:true});
    if (req.url === "/sessions/"+agId+"/messages") {
      taps.antigravity.push(JSON.parse(raw));
      return response(res,202,{ok:true,queued:true,ticket:"ag-queued"});
    }
    return response(res,404,{ok:false});
  });
  const queue=join(root,"codex-queue.jsonl");
  // The HTTP fixture isolates usage snapshots inside its temp root so it never touches host desktop databases.
  const config={appKey:key,runtimeToken:"runtime-fixture-token-independent",stateDir:join(root,"gateway"),codexHome:home,codexExe:process.execPath,
    codexCliArgs:[join(import.meta.dirname,"../../fixtures/fake-codex.mjs"),queue],
    antigravityBrain:brain,antigravityUsageSnapshot:join(root,"cli-status-snapshot.json"),pingMs:95};
  const configFile = join(root, "gateway.json");
  await writeFile(configFile, JSON.stringify({ codexStopSessions: initial.codexStopSessions ?? [] }));
  config.configFile = configFile;
  let run;
  async function start(overrides={},entry=factory) {
    run=await entry({...config,...overrides});
    run.server.listen(0,"127.0.0.1");
    await once(run.server,"listening");
    run.runtimeServer.listen(0,"127.0.0.1");
    await once(run.runtimeServer,"listening");
    return run;
  }
  await start(initial);
  t.after(async()=>{await run.close();await stub.close();});
  const url=()=> "http://127.0.0.1:"+run.server.address().port;
  const runtimeUrl=()=> "http://127.0.0.1:"+run.runtimeServer.address().port;
  const fetcher=(route,options={})=> route.startsWith("/api/runtime/v1/")
    ? fetch(runtimeUrl()+route,{...options,headers:{authorization:"Bearer "+(initial.runtimeToken ?? config.runtimeToken),...options.headers}})
    : fetch(url()+route,{...options,headers:{"X-Pocket-App-Key":key,...options.headers}});
  const send=(name,text,clientOpId)=> fetcher(path(name),{method:"POST",body:JSON.stringify({text,clientOpId})});
  return { root,url,runtimeUrl,fetcher,send,queue,codexLog,agLog,taps,start, configFile,
    close:()=>run.close(), bridge:stub.url };
}
export async function subscribe(fetcher,route,after) {
  const controller=new AbortController();
  const start=await fetcher(route,{signal:controller.signal,headers:after ? {"Last-Event-ID":after} : {}});
  assert.equal(start.status,200);
  assert.match(start.headers.get("content-type"),/text\/event-stream/);
  assert.equal(start.headers.get("x-accel-buffering"),"no");
  const reader=start.body.getReader();
  const decoder=new TextDecoder();
  let buffer="";
  async function next(type, checkSkipped) {
    for (;;) {
      const end=buffer.indexOf("\n\n");
      if (end<0) {
        const read=await reader.read();
        if (read.done) throw Error("stream ended before "+type);
        buffer+=decoder.decode(read.value,{stream:true});
        continue;
      }
      const lines=buffer.slice(0,end).split("\n");
      buffer=buffer.slice(end+2);
      const kind=lines.find((line)=>line.startsWith("event: "))?.slice(7);
      if (type===undefined || kind===type) return {event:kind,id:lines.find((line)=>line.startsWith("id: "))?.slice(4),
        data:JSON.parse(lines.find((line)=>line.startsWith("data: ")).slice(6)),received:performance.now()};
      checkSkipped?.(kind);
    }
  }
  return { next, close:()=>controller.abort() };
}
