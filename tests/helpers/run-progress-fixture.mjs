import { createServer } from "node:http";
import { once } from "node:events";
import { mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { createGateway } from "../../gateway/create-gateway.mjs";

const when = (n) => new Date(Date.UTC(2026, 10, 25, 2, 0, n)).toISOString();
const row = (type, payload, at) => ({ type, payload, timestamp: when(at) });
const cd = (type, turn, at, extra = {}) => row("event_msg", { type, turn_id: turn, ...extra }, at);
const call = (id, name, args, at) => row("response_item", { type:"function_call", call_id:id, name, arguments:JSON.stringify(args) }, at);
const result = (id, text, at) => row("response_item", { type:"function_call_output", call_id:id, output:text }, at);
const msg = (id, role, at) => row("response_item", { type:"message", id, role, content: [{ type:"input_text", text:id }] }, at);
const lines = (records) => records.map(r=>JSON.stringify(r)+"\n").join("");
const ag = (step_index, type, at, rest = {}) => ({ step_index, type, status:"DONE", created_at:when(at), source:"MODEL", ...rest });
const fixtureKey = "progress-fixture-key";

async function listen(server) {
  server.listen(0,"127.0.0.1");
  await once(server,"listening");
  return "http://127.0.0.1:" + server.address().port;
}
const close = (server) => { server.closeAllConnections(); return new Promise(resolve => server.close(resolve)); };

async function fixture(t, { toolImages = false, mobileIngressTokens } = {}) {
  const systemTmp = tmpdir();
  const defaultEvidence = !/[\\/]appdata(?:[\\/]|$)/i.test(systemTmp)
    ? join(systemTmp, "agent-pocket-tests")
    : resolve(import.meta.dirname, "../..", ".tmp");
  const evidence = resolve(process.env.AGENT_POCKET_EVIDENCE ?? defaultEvidence);
  await mkdir(evidence,{recursive:true});
  const root = await mkdtemp(join(evidence,"run-progress-"));
  const home = join(root,"codex"), agy = join(root,"agy"), brain = join(agy,"brain");
  const agLogs = join(brain,"test",".system_generated","logs");
  await Promise.all([mkdir(join(home,"sessions"),{recursive:true}),mkdir(agLogs,{recursive:true})]);
  const roll = join(home,"sessions","codex.jsonl"), agLog = join(agLogs,"transcript.jsonl");
  const index = new DatabaseSync(join(home,"state_5.sqlite"));
  index.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,rollout_path TEXT,updated_at INT,updated_at_ms INT,preview TEXT,archived INT,cwd TEXT,git_branch TEXT,sandbox_policy TEXT,approval_mode TEXT,agent_nickname TEXT,agent_role TEXT,created_at_ms INT,model TEXT); CREATE TABLE thread_attachments(thread_id TEXT,attachment_type TEXT,payload TEXT); CREATE TABLE thread_spawn_edges(parent_thread_id TEXT,child_thread_id TEXT,status TEXT)");
  const insert = index.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
  const t0 = Date.parse(when(0));
  insert.run("p","Fixture",roll,t0/1000,Date.parse(when(20)),"Fixture",0,"D:/workspace/project-fixture",null,
    '{"type":"danger-full-access"}',"never",null,null,t0,"gpt-fixture");
  insert.run("child","Child",roll+"-not-present",t0/1000,Date.parse(when(36)),"Child",0,"D:/workspace/project-fixture","candidate/example",
    '{"type":"read-only"}',"never","审查窗口",null,Date.parse(when(35)),"gpt-fixture");
  index.prepare("INSERT INTO thread_spawn_edges VALUES('p','child','running')").run();
  const linkedRoot = join(root,"linked");
  const linkedGit = join(root,"git-worktree");
  await Promise.all([mkdir(linkedRoot),mkdir(linkedGit)]);
  await Promise.all([writeFile(join(linkedRoot,".git"),"gitdir: "+linkedGit),
    writeFile(join(linkedGit,"HEAD"),"ref: refs/heads/candidate/example")]);
  index.prepare("INSERT INTO thread_attachments VALUES('p','worktree',?)").run(JSON.stringify({root:linkedRoot}));
  index.close();
  const goals = new DatabaseSync(join(home,"goals_1.sqlite"));
  goals.exec("CREATE TABLE thread_goals(thread_id TEXT,objective TEXT,status TEXT,updated_at_ms INT)");
  goals.prepare("INSERT INTO thread_goals VALUES('p','核对跨平台进度','active',?)").run(Date.parse(when(34)));
  goals.close();
  await writeFile(roll,lines([
    cd("task_started","past",1),msg("old-msg","user",2),
    call("old-edit","apply_patch","*** Update File: docs/old.md\n",3),result("old-edit","Success",4),
    cd("turn_aborted","past",5),
    row("compacted",{message:"x".repeat(9*1024*1024)},6),
    cd("task_started","now-turn",30,{model_context_window:50000}),
    row("turn_context",{turn_id:"now-turn",cwd:"D:/workspace/project-fixture",collaboration_mode:{mode:"plan"},
      sandbox_policy:{type:"danger-full-access"},approval_policy:"never",model:"gpt-fixture"},31),
    msg("current","user",31),
    row("response_item",{type:"message",role:"assistant",id:"current-note",phase:"commentary",approval:"approved",
      content:[{type:"output_text",text:"原生过程播报"}]},32),
    call("plan","update_plan",{ plan:[{ step:"检查脚本",status:"completed" },{ step:"运行回归",status:"in_progress" }] },32),
    result("plan","Success",33),
    call("patch","apply_patch",{patch:"*** Add File: docs/update.md\n*** Update File: gateway/index.mjs\n"},34),
    result("patch","Success",35),
    call("commit","exec_command",{cmd:"git commit -m test"},36),
    result("commit","Process exited with code 0\n[local e123456] 核对版本",37),
    call("wait","wait",{ids:["child"]},38),
    call("approval","request_user_input",{questions:[{header:"确认范围",question:"是否继续当前计划？"}]},39),
    row("token_usage_record",{ response_id:"api-usage",turn_id:"now-turn",
      usage:{input_tokens:45001,cached_input_tokens:1000,output_tokens:87,reasoning_output_tokens:0} },40),
  ]));
  const summaries = new DatabaseSync(join(agy,"conversation_summaries.db"));
  summaries.exec("CREATE TABLE conversation_summaries(conversation_id TEXT,title TEXT,workspace_uris TEXT)");
  summaries.prepare("INSERT INTO conversation_summaries VALUES('test','AGY',?)").run('["file:///D:/workspace/antigravity-fixture"]');
  summaries.close();
  await writeFile(agLog,lines([
    ag(10,"USER_INPUT",1,{source:"USER_EXPLICIT",content:"上一轮"}),
    ag(11,"PLANNER_RESPONSE",2,{content:"上一轮回答",artifact_id:"design-v1.md"}),
    ag(20,"USER_INPUT",20,{source:"USER_EXPLICIT",content:"现在生成进度"}),
    ag(21,"PLANNER_RESPONSE",21,{tool_calls:[
      {name:"task_boundary",args:{TaskName:"当前任务",TaskSummary:"核对调度",Mode:"verification"}},
      {name:"update_steps",args:{steps:JSON.stringify([{title:"读取来源",status:"done"},{title:"核对包体积",status:"in_progress"}])}},
      {name:"update_focus",args:{focus:JSON.stringify(JSON.stringify("核对包体积"))}},
      {name:"write_file",args:{Path:JSON.stringify("D:\\workspace\\antigravity-fixture\\report.md")}},
      {name:"run_command",args:{CommandLine:"node --test"}},
    ]}),
    ...[22,23,24,25].map(i=>ag(i,"GENERIC",i,{content:"完成"})),
    ag(26,"GENERIC",26,{status:"RUNNING",content:"正在运行"}),
  ]));
  const agCache = join(agy,"trajectory_usage_cache.json");
  await writeFile(agCache,JSON.stringify({test:{steps:[{stepIndex:1,isComplete:true,modelKey:"selected",
    responseModel:"actual",inputTokens:30,cacheReadTokens:0,outputTokens:60,totalDurationSec:1,createdAt:when(1)}]}}));
  const lumi = join(root,"lumi.sqlite");
  const db = new DatabaseSync(lumi);
  db.exec("CREATE TABLE messages(id TEXT,conversation_id TEXT,role TEXT,text TEXT,status TEXT,created_at TEXT); CREATE TABLE kv(key TEXT,value TEXT); CREATE TABLE runs(id TEXT,conversation_id TEXT,payload TEXT); CREATE TABLE timers(id TEXT,label TEXT,due_at TEXT,status TEXT); CREATE TABLE persona_history(revision INT); CREATE TABLE requests(id TEXT,conversation_id TEXT,payload TEXT); CREATE TABLE request_details(id TEXT,snapshot TEXT,normalized TEXT); CREATE TABLE compressions(id TEXT,payload TEXT)");
  db.prepare("INSERT INTO messages VALUES(?,?,?,?,?,?)").run("lm","l-chat","user","露米实际入口","complete",when(10));
  db.prepare("INSERT INTO runs VALUES(?,?,?)").run("l-run","l-chat",JSON.stringify({id:"l-run",status:"running",startedAt:when(10),pipelineName:"私聊回复",steps:[
    {id:"compile",phase:"compile",label:"编译上下文",status:"complete",durationMs:0,startedAt:when(10),finishedAt:when(11)},
    {id:"module:k",phase:"module",label:"内部细项",status:"complete",durationMs:10,startedAt:when(11)},
    {id:"model",phase:"model",label:"模型推理",status:"running",durationMs:1000,startedAt:when(12)},
  ]}));
  db.prepare("INSERT INTO runs VALUES(?,?,?)").run("not-this-turn","l-chat",JSON.stringify({id:"not-this-turn",status:"running",
    startedAt:when(18),steps:[{id:"decoy",phase:"tool",label:"另一个运行",status:"running",startedAt:when(18)}]}));
  const putTimer = db.prepare("INSERT INTO timers VALUES(?,?,?,?)");
  putTimer.run("past","过去",new Date(Date.now()-60_000).toISOString(),"scheduled");
  putTimer.run("executed","已执行",new Date(Date.now()+60_000).toISOString(),"fired");
  for(let i=0;i<5;i++) putTimer.run("future-"+i, i===0 ? "天气".repeat(35)+"。 第二行" : "计划"+i,
    new Date(Date.now()+100_000+i*1000).toISOString(),"scheduled");
  db.prepare("INSERT INTO persona_history VALUES(0),(19)").run();
  db.prepare("INSERT INTO kv VALUES(?,?)").run("private-reply:lumi-multi",JSON.stringify({id:"lumi-multi",conversation:"l-chat",
    createdAt:when(20),origin:{platform:"qq"},segments:["第一段","第二段"]}));
  db.prepare("INSERT INTO requests VALUES(?,?,?)").run("usage","l-chat",JSON.stringify({
    model:"lumi",actualInput:200,cachedInput:0,output:0,window:1000,inputBudget:900,status:"complete",createdAt:when(19)
  }));
  db.close();
  const upstream = createServer((_req,res)=>{
    res.writeHead(200,{"content-type":"application/json"});
    res.end(JSON.stringify({conversationId:"l-chat",activeTurnId:"l-run",status:"running",deliveryModes:["steer","queue"]}));
  });
  const upstreamUrl = await listen(upstream);
  t.after(()=>close(upstream));
  const slowHelp = join(root,"slow-help.mjs");
  await writeFile(slowHelp, 'setTimeout(() => {}, 1600);');
  const gateway = await createGateway({stateDir:join(root,"state"),codexHome:home,codexExe:process.execPath,
    codexCliArgs:[slowHelp],
    appKey:fixtureKey,mobileIngressTokens,antigravityBrain:brain,antigravityTelemetryCache:agCache,
    ...(toolImages ? { richMediaRoots:{ "antigravity:test":[join(root,"artifacts")] } } : {}),
    lumiDatabase:lumi,lumiBaseUrl:upstreamUrl,fridgeBaseUrl:upstreamUrl,streamWindowMs:35});
  t.after(()=>gateway.close());
  const url = await listen(gateway.server);
  const fetcher = (path,opts={}) => fetch(url+path,{signal:AbortSignal.timeout(6000),...opts,
    headers:{"X-Pocket-App-Key":fixtureKey,...opts.headers}});
  return {fetcher,roll,agLog,home,agy,root,url};
}

export { ag, call, cd, close, fixture, fixtureKey, lines, listen, msg, result, row, when };
