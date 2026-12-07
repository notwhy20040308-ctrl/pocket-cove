import { strict as assert } from "node:assert";
import { createServer } from "node:http";
import { once } from "node:events";
import { appendFile, mkdir, mkdtemp, rm, utimes, writeFile } from "node:fs/promises";
import { dirname, join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import { after, test } from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { stream } from "../gateway/http/sse.mjs";
import { codexAdapter } from "../gateway/adapters/codex/adapter.mjs";
import { buildProgress, progressFrame } from "../gateway/application/run-progress.mjs";
import { foldTurn } from "../gateway/adapters/history/run-trace.mjs";

test("tool sequence survives preview eviction, duplicate signals and starts over on the next turn", () => {
  const session = { id: "codex:t", agent: "codex", status: "running", currentTurnId: "one" };
  const start = { boundary: "start", turnId: "one" };
  const activity = i => ({ activity: { id: "tool-" + i, name: "exec", state: "returned" } });
  const turn = foldTurn(start);
  for (let i = 1; i <= 115; i++) turn.apply(activity(i));
  const snapshot = () => buildProgress(session, turn.snapshot());
  const frame = snapshot();
  assert.equal(frame.observedActivityCount, 115);
  assert.ok(frame.activities.length <= 40);
  assert.equal(frame.activities.at(-1).activityOrdinal, 115);
  turn.apply(activity(1));
  assert.equal(snapshot().observedActivityCount, 115);
  assert.equal(snapshot().activities.at(-1).activityOrdinal, 115);
  assert.equal(snapshot().activities.some(row => row.id === "tool-1"), false);
  assert.equal(foldTurn(start).snapshot().observedActivityCount, 0);
  const partial = foldTurn();
  partial.apply(activity(115));
  assert.equal(partial.snapshot().observedActivityCount, undefined);
  assert.equal(partial.snapshot().activities[0].activityOrdinal, undefined);
});
import { mediaRoots } from "../gateway/contracts/rich-media-roots.mjs";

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

function frameReader(response) {
  const reader = response.body.getReader();
  const text = new TextDecoder();
  let buffer = "";
  return {
    async next() {
      while (!buffer.includes("\n\n")) {
        const part = await reader.read();
        assert.equal(part.done,false);
        buffer += text.decode(part.value,{stream:true});
      }
      const end = buffer.indexOf("\n\n");
      const raw = buffer.slice(0,end);
      buffer = buffer.slice(end+2);
      return { event:/^event: (.+)$/m.exec(raw)?.[1], id:/^id: (.+)$/m.exec(raw)?.[1], data:JSON.parse(/^data: (.+)$/m.exec(raw)?.[1]), bytes:Buffer.byteLength(raw+"\n\n") };
    },
    cancel: () => reader.cancel(),
  };
}

async function fixture(t, { toolImages = false } = {}) {
  const evidence = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(import.meta.dirname, "..", "tmp-run-progress"));
if (!process.env.AGENT_POCKET_EVIDENCE) after(() => rm(evidence, { recursive: true, force: true }).catch(() => {}));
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
    call("approval","request_user_input_async",{questions:[{header:"确认范围",question:"是否继续当前计划？"}]},39),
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
  const slowHelp = join(root,"slow-help.mjs");
  await writeFile(slowHelp, 'setTimeout(() => {}, 1600);');
  const gateway = await createGateway({stateDir:join(root,"state"),codexHome:home,codexExe:process.execPath,
    codexCliArgs:[slowHelp],
    appKey:fixtureKey,antigravityBrain:brain,antigravityTelemetryCache:agCache,
    ...(toolImages ? { richMediaRoots:{ "antigravity:test":[join(root,"artifacts")] } } : {}),
    streamWindowMs:35});
  t.after(async ()=>{gateway.server.closeAllConnections(); await gateway.close();});
  const url = await listen(gateway.server);
  const fetcher = (path,opts={}) => fetch(url+path,{signal:AbortSignal.timeout(6000),...opts,
    headers:{"X-Pocket-App-Key":fixtureKey,...opts.headers}});
  return {fetcher,roll,agLog,home,agy};
}

test("project tool roots cover direct worktrees and respect session overrides", () => {
  const base = "D:/projects/demo", parent = "E:/reviews/demo", images = "D:/fixtures/demo/artifacts";
  const cfg = { defaultWorkspaces:[base], toolMediaWorkspaces:{[base]:{worktreeParent:parent, roots:[images]}} };
  const key = "codex:fixture", tree = parent + "/topic";
  assert.ok(mediaRoots(cfg, key, base).includes(images));
  const roots = mediaRoots(cfg, key, tree);
  assert.ok(roots.includes(images));
  assert.ok(roots.includes("E:\\reviews\\demo\\topic\\var\\previews"));
  assert.ok(roots.includes("E:\\reviews\\demo\\topic\\artifacts"));
  assert.deepEqual(mediaRoots(cfg, key, tree.replace("demo/", "demo-other/")), []);
  assert.deepEqual(mediaRoots({...cfg,defaultWorkspaces:[]}, key, tree), []);
  assert.deepEqual(mediaRoots({ ...cfg, richMediaRoots:{[key]:[]} }, key, tree), []);
});

test("mobile activity media uses the native result or typed image input and rechecks each grant", { skip:process.platform !== "win32" }, async t => {
  const { fetcher, home, roll, agLog } = await fixture(t, { toolImages:true });
  const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEklEQVR4nGOsV/RiYGBgYgADAAtXAO7UqZAJAAAAAElFTkSuQmCC", "base64");
  const assets = join(dirname(home), "artifacts"), image = join(assets, "review.png");
  await mkdir(assets);
  await writeFile(image, png);
  const key = "codex:p", id = "review-wrapper", agKey = "antigravity:test";
  const wrapper = { type:"custom_tool_call", name:"exec", call_id:id,
    input:'image((await tools.view_image({path:"D:/fixture/review.png"})).image_url)' };
  const data = "data:image/png;base64," + png.toString("base64");
  const output = { type:"custom_tool_call_output", call_id:id, output:[
    { type:"input_text", text:"x".repeat(1100000) }, { type:"input_image", image_url:data, detail:"original" }] };
  await appendFile(roll, lines([row("response_item",wrapper,40),row("response_item",output,41)]));
  await appendFile(agLog, lines([ag(27,"PLANNER_RESPONSE",42,{tool_calls:[{name:"read_file",args:{Path:JSON.stringify(image)}}]})]));
  const scope = sid => "/api/agents/sessions/" + encodeURIComponent(sid);
  const details = async (sid, callId) => (await (await fetcher(scope(sid) + "/messages?view=activity&activityId=" + callId)).json()).activity;
  for (const [sid, anchor, callId, role] of [[key,"current",id,"output"],[agKey,"ag-20","ag-27-0","input"]]) {
    const list = await (await fetcher(scope(sid) + "/messages?view=tools&messageId=" + anchor)).json();
    const entry = list.tools.find(x => x.id === callId);
    assert.ok(entry);
    assert.doesNotMatch(JSON.stringify(list), /data:image|mediaId/);
    const first = await details(sid, callId);
    assert.equal(first.id,callId);
    assert.equal(first.media?.length,1,JSON.stringify(first));
    const [ref] = first.media;
    assert.equal(ref.role,role);
    assert.equal(ref.label,"review.png");
    assert.equal(ref.availability,"available");
    assert.match(ref.mediaId,/^[\w-]{22}$/);
    assert.deepEqual((await details(sid, callId)).media,first.media);
    const route = scope(sid) + "/media/" + ref.mediaId;
    const thumb = await fetcher(route + "/thumb");
    assert.equal(thumb.status,200);
    const preview = Buffer.from(await thumb.arrayBuffer());
    assert.equal(preview.toString("ascii",8,12),"WEBP");
    assert.ok(preview.length <= 65536);
    const etag = thumb.headers.get("etag");
    const same = await fetcher(route + "/thumb",{headers:{"If-None-Match":etag}});
    assert.equal(same.status,304);
    assert.equal((await same.arrayBuffer()).byteLength,0);
    const full = await fetcher(route + "/full");
    assert.equal(full.status,200);
    assert.ok((await full.arrayBuffer()).byteLength <= 4194304);
    assert.equal((await fetcher(scope(sid === key ? agKey : key) + "/media/" + ref.mediaId + "/thumb")).status,404);
    if (sid === key) {
      // The script still names the same file. A text-only replacement revokes its output grant.
      await appendFile(roll,lines([row("response_item",{...output,output:[{type:"input_text",text:data}]},43)]));
    } else await writeFile(image, "replaced");
    const revoked = await fetcher(route + "/thumb",{headers:{"If-None-Match":etag}});
    assert.ok([404,410].includes(revoked.status));
    assert.equal((await details(sid,callId)).media,undefined);
  }
});

test("tool summaries, details and retries share stable session activity IDs", async t => {
  const { fetcher, roll } = await fixture(t);
  const session = "codex:p", id = "failed-tests";
  const secret = "private-marker-126";
  const output = "Process exited with code 1\n" + "x".repeat(12000) + "\nError: expected 2 tests\nAPP_KEY=" + secret;
  await appendFile(roll, lines([
    call(id, "functions.exec", { code: 'text(await tools.exec_command({cmd:"node --test"}))' }, 40),
    result(id, output, 41),
  ]));
  const page = await (await fetcher(sessionPath(session))).json();
  const activity = page.progress.activities.find(row => row.id === id);
  assert.equal(activity.detailSummary, "命令 · node --test");
  assert.equal(activity.detailAvailable, true);
  assert.equal(activity.state, "failed");
  assert.equal(activity.exitCode, 1);
  assert.ok(!JSON.stringify(page).includes("expected 2 tests"));
  const url = sessionPath(session) + "?view=activity&activityId=" + id;
  const response = await fetcher(url);
  const bytes = await response.text();
  assert.ok(Buffer.byteLength(bytes) <= 4096);
  assert.ok(!bytes.includes(secret));
  assert.match(JSON.parse(bytes).activity.output, /expected 2 tests/);
  assert.deepEqual(await (await fetcher(url)).json(), JSON.parse(bytes));
  assert.equal((await fetcher(url, {headers: {"If-None-Match": response.headers.get("etag")}})).status, 304);
  assert.equal((await fetcher(sessionPath("antigravity:test") + "?view=activity&activityId=" + id)).status, 404);
  assert.equal((await fetcher(sessionPath("aistudio:synthetic") + "?view=activity&activityId=" + id)).status, 404);
  const ag = await (await fetcher(sessionPath("antigravity:test") + "?view=activity&activityId=ag-21-4")).json();
  assert.equal(ag.activity.input, "node --test");
  assert.equal(ag.activity.state, "running");
});

test("mobile tool summaries and detail redact local paths on the fields Android displays", async t => {
  const { fetcher, roll } = await fixture(t);
  const session = "codex:p", id = "media-test";
  const path = sessionPath(session);
  const first = await (await fetcher(path)).json();
  const live = frameReader(await fetcher(sessionPath(session,"stream"), {headers:{"Last-Event-ID":first.latestEventId}}));
  try {
    await appendFile(roll,lines([
      call(id,"exec_command",{cmd:"node D:/synthetic-hidden/check.mjs"},40),
      result(id,"Process exited with code 1\nFailure: D:/synthetic-hidden/results.txt",41),
    ]));
    let activity;
    do {
      const frame = await live.next();
      if (frame.event === "activity") activity = frame.data.items.find(item => item.id === id && item.detailSummary);
    } while (!activity);
    const detail = (await (await fetcher(path + "?view=activity&activityId=" + id)).json()).activity;
    assert.equal(detail.id,id);
    assert.equal(detail.exitCode,1);
    assert.match(detail.input,/check\.mjs/);
    assert.match(detail.output,/results\.txt/);
    for (const target of [path + "?view=tools&messageId=current",sessionPath(session,"turns/current/tools")]) {
      const trace = (await (await fetcher(target)).json()).tools.find(tool => tool.id === id);
      assert.ok(trace);
      assert.equal(trace.detailSummary,activity.detailSummary);
      assert.doesNotMatch(JSON.stringify([trace.detailSummary,trace.summary,trace.title,detail.input,detail.output]),/synthetic-hidden/);
      assert.equal(trace.input,undefined);
      assert.equal(trace.output,undefined);
      assert.equal(trace.richRefs,undefined);
    }
    assert.equal(detail.richRefs,undefined);
  } finally { await live.cancel(); }
});

test("tool ownership follows the executing session across page, live delta, trace and detail", async t => {
  const { fetcher, roll, home, agy } = await fixture(t);
  const db = new DatabaseSync(join(home,"state_5.sqlite"));
  db.exec("ALTER TABLE thread_spawn_edges DROP COLUMN status");
  db.prepare("UPDATE threads SET agent_role='审查' WHERE id='child'").run();
  db.close();
  const agDb = new DatabaseSync(join(agy,"conversation_summaries.db"));
  agDb.exec("ALTER TABLE conversation_summaries ADD COLUMN parent_conversation_id; ALTER TABLE conversation_summaries ADD COLUMN agent_name; UPDATE conversation_summaries SET parent_conversation_id='parent',agent_name='00000000-0000-4000-8000-000000000099'");
  agDb.close();
  const childFile = roll + "-not-present";
  await writeFile(childFile,lines([cd("task_started","review",30), msg("child-msg","user",31),
    call("child-read","read_file",{path:"sample.txt"},32),result("child-read","ok",33)]));
  await appendFile(roll,lines([call("parent-spawn","spawn_agent",{task_name:"child"},40)]));

  const get = async (sid, query = "") => (await fetcher(sessionPath(sid) + query)).json();
  const assertOwner = (row, isSubagent, role) => {
    assert.equal(row.isSubagent, isSubagent);
    assert.equal(row.subagentRole, role);
  };
  const parent = await get("codex:p");
  assertOwner(parent.progress.activities.find(x => x.id === "parent-spawn"), false, null);
  const child = await get("codex:child");
  assertOwner(child.progress.activities[0], true, "审查");
  assertOwner((await get("codex:child","?view=activity&activityId=child-read")).activity,true,"审查");
  assertOwner((await get("codex:child","?view=tools&messageId=child-msg")).tools[0],true,"审查");
  const live = frameReader(await fetcher(sessionPath("codex:child","stream"), {headers: {"Last-Event-ID":child.latestEventId}}));
  try {
    await appendFile(childFile,lines([call("next","shell",{cmd:"git status"},34),result("next","ok",35)]));
    let frame;
    do { frame = await live.next(); } while (frame.event !== "activity" || !frame.data.items.some(x => x.id === "next"));
    assertOwner(frame.data.items.find(x => x.id === "next"), true, "审查");
  } finally { await live.cancel(); }
  const ag = await get("antigravity:test");
  assertOwner(ag.progress.activities.at(-1),true,null);
  assertOwner((await get("antigravity:test","?view=activity&activityId=ag-21-4")).activity,true,null);
  const metrics = await (await fetcher("/api/timeline?view=session-telemetry&sessionId=antigravity%3Atest&include=steps")).json();
  assertOwner(metrics.stepsPage.items[0],true,null);
});

const sessionPath = (s, p="messages") => "/api/agents/sessions/" + encodeURIComponent(s) + "/" + p;

test("Codex keeps the active turn when a large status-free tail hides its boundary", {timeout:12000}, async t=>{
  const {fetcher,roll}=await fixture(t);
  const session="codex:p", turn="large-tail-turn";
  const adapter=codexAdapter({codexHome:dirname(dirname(roll))});
  t.after(()=>adapter.close());
  const largeOutput = () => ({type:"response_item",timestamp:new Date().toISOString(),
    payload:{type:"custom_tool_call_output",call_id:"large-tail",output:"x".repeat(512*1024)}});
  const boundary = (kind, turnId) => ({type:"event_msg",timestamp:new Date().toISOString(),
    payload:{type:kind,turn_id:turnId}});
  const listing=()=>fetcher("/api/agents/sessions?agent=codex").then(r=>r.json())
    .then(x=>x.sessions.find(row=>row.id===session));
  const page=()=>fetcher(sessionPath(session)+"?limit=1").then(r=>r.json());
  await appendFile(roll,lines([boundary("task_started",turn),largeOutput()]));

  const [active,first]=await Promise.all([listing(),page()]);
  assert.equal(active.status,"running");
  assert.equal(active.currentTurnId,turn);
  assert.equal(first.session.status,"running");
  const live=await adapter.changes("p",first.latestEventId);
  assert.equal(live.status,"running");
  assert.equal(live.currentTurnId,turn);

  await appendFile(roll,lines([boundary("task_complete",turn),largeOutput()]));
  const done=await adapter.changes("p",live.next);
  assert.equal(done.status,"idle");
  assert.equal(done.currentTurnId,null);
  assert.equal((await listing()).status,"idle");

  const next="next-tail-turn";
  await appendFile(roll,lines([boundary("task_started",next),largeOutput()]));
  const restarted=await adapter.changes("p",done.next);
  assert.equal(restarted.status,"running");
  assert.equal(restarted.currentTurnId,next);
  await appendFile(roll,lines([boundary("turn_aborted",next),largeOutput()]));
  assert.equal((await adapter.changes("p",restarted.next)).status,"idle");
});

test("Codex active rollout beats frozen Windows mtime across list, first page and SSE", {timeout:12000}, async t=>{
  const {fetcher,roll}=await fixture(t);
  const session="codex:p", turn="frozen-mtime-turn";
  const old=new Date(Date.now()-60*60*1000);
  const page=()=>fetcher(sessionPath(session)+"?limit=1").then(res=>res.json());
  await appendFile(roll,lines([{type:"event_msg", timestamp:old.toISOString(),
    payload:{type:"task_started",turn_id:turn}}]));
  await utimes(roll,old,old);
  const before=await page();
  assert.equal(before.session.status,"unknown");
  const live=frameReader(await fetcher(sessionPath(session,"stream"),{headers:{"Last-Event-ID":before.latestEventId}}));
  try {
    await appendFile(roll,lines([{type:"response_item",timestamp:new Date().toISOString(),
      payload:{type:"function_call",call_id:"fresh-tool",name:"exec_command",arguments:'{"cmd":"git status"}'}}]));
    await utimes(roll,old,old);
    const [current,listing]=await Promise.all([page(),fetcher("/api/agents/sessions?agent=codex").then(res=>res.json())]);
    assert.equal(current.session.status,"running");
    assert.equal(current.session.currentTurnId,turn);
    assert.equal(current.progress.activities[0].id,"fresh-tool");
    assert.equal(listing.sessions.find(item=>item.id===session).status,"running");
    let frame;
    do {frame=await live.next();} while(frame.event!=="progress"||frame.data.status!=="running");
    assert.equal(frame.data.turnId,turn);
    await appendFile(roll,lines([{type:"event_msg",timestamp:new Date().toISOString(),
      payload:{type:"task_complete",turn_id:turn}}]));
    await utimes(roll,old,old);
    do {frame=await live.next();} while(frame.event!=="progress"||frame.data.status!=="idle");
    assert.equal((await page()).session.status,"idle");
  } finally {await live.cancel();}
});

test("first message page and SSE frame zero show already dispatched tools for the actual current turn", {timeout:15000},async t=>{
  const {fetcher,roll,agLog}=await fixture(t);
  async function read(s) {
    const start = performance.now();
    const data = await (await fetcher(sessionPath(s)+"?limit=1")).json();
    assert.ok(performance.now()-start < 1000, "local first page");
    assert.equal(data.progress.status,"running");
    return data;
  }
  const [codex,agy] = await Promise.all(["codex:p","antigravity:test"].map(read));
  assert.equal(codex.progress.turnId,"now-turn");
  assert.equal(codex.progress.turnStartedAt,when(30));
  assert.equal(codex.progress.lastEventAt,when(39));
  assert.equal(codex.progress.goal.title,"核对跨平台进度");
  assert.equal(codex.progress.waitReason,"approval");
  assert.equal(codex.progress.pendingApproval.kind,"user_input");
  assert.deepEqual(codex.progress.extensions,{sandbox:"danger-full-access",approvalPolicy:"never",branch:"candidate/example"});
  assert.deepEqual(codex.messages.find(m=>m.id==="current-note").meta,{phase:"commentary",approval:"approved"});
  const agHistory = await (await fetcher(sessionPath("antigravity:test")+"?limit=6")).json();
  assert.deepEqual(agHistory.messages.find(m=>m.id==="ag-11").meta,{phase:"final_answer",artifactRef:"design-v1.md"});
  assert.equal(codex.progress.subagents[0].id,"child");
  assert.deepEqual(codex.progress.changes.docs.map(d=>d.path),["docs/update.md"]);
  assert.deepEqual(codex.progress.changes.commits,[{sha:"e123456",summary:"核对版本"}]);
  assert.ok(!codex.progress.activities.some(row=>row.id==="old-edit"));
  assert.equal(agy.progress.focus,"核对包体积");
  assert.equal(agy.progress.headline,"核对包体积");
  assert.equal(agy.session.runHeadline,agy.progress.headline);
  assert.equal(agy.session.turnStartedAt,agy.progress.turnStartedAt);
  assert.equal(agy.progress.goal.title,"当前任务");
  assert.equal(agy.progress.steps[1].status,"in_progress");
  assert.equal(agy.progress.activities.find(x=>x.name==="run_command").state,"running");
  assert.equal(agy.progress.changes.docs[0].path,"D:/workspace/antigravity-fixture/report.md");
  for(const data of [codex,agy]) assert.ok(Buffer.byteLength(JSON.stringify(data.progress)) <8192);
  const history = await (await fetcher(sessionPath("codex:p")+"?before="+codex.nextBefore)).json();
  assert.equal(history.progress,undefined);
  assert.equal(history.session.runHeadline,undefined);

  await appendFile(roll,lines([result("approval","Success",41)]));
  const start = performance.now();
  const res = await fetcher(sessionPath("codex:p","stream"),{headers:{"Last-Event-ID":codex.latestEventId}});
  const frames=frameReader(res);
  try {
    const got=await frames.next();
    assert.equal(got.event,"progress");
    assert.ok(performance.now()-start <1000);
    assert.ok(got.bytes<8192);
    assert.equal(got.data.waitReason,"subagent");
    assert.equal(got.data.pendingApproval,undefined);
    const compat=await frames.next();
    assert.equal(compat.event,"activity");
    assert.ok(compat.data.items.some(row=>row.id==="patch"&&row.state==="returned"));
    await appendFile(roll,lines([result("wait",'{"status":{"child":{"completed":"done"}}}',43),cd("task_complete","now-turn",44)]));
    let final;
    while (final?.status!=="idle") {
      const frame=await frames.next();
      if(frame.event==="progress") final=frame.data;
    }
    assert.equal(final.turnId,"now-turn");
    assert.equal(final.waitReason,undefined);
  } finally { await frames.cancel(); }
  const [archive,old]=await Promise.all(["current","old-msg"].map(async id=>
    (await fetcher(sessionPath("codex:p")+"?view=tools&messageId="+id)).json()));
  assert.deepEqual(archive.changes.files.map(x=>x.path),["docs/update.md","gateway/index.mjs"]);
  assert.deepEqual(old.changes.files.map(x=>x.path),["docs/old.md"]);

  const af=frameReader(await fetcher(sessionPath("antigravity:test","stream")));
  try {
    assert.equal((await af.next()).data.focus,"核对包体积");
    assert.equal((await af.next()).event,"activity");
    await appendFile(agLog,lines([ag(27,"GENERIC",27,{status:"DONE",tool_call_id:"ag-21-4",content:"Process exited with code 0"})]));
    let changed;
    while(changed?.state!=="returned") {
      const event=await af.next();
      if(event.event==="progress") changed=event.data.activities.find(x=>x.id==="ag-21-4");
    }
  } finally {await af.cancel();}
  const listing=await (await fetcher("/api/agents/sessions")).json();
  const cards=Array.isArray(listing.sessions)?listing.sessions:listing.items;
  assert.equal(cards.find(s=>s.id==="codex:p").runHeadline,undefined);
  assert.equal(cards.find(s=>s.id==="antigravity:test").runHeadline,"核对包体积");

  const contexts=await Promise.all(["codex:p","antigravity:test"].map(async id=>{
    const reply=await fetcher("/api/timeline?view=context&sessionId="+encodeURIComponent(id));
    const raw=await reply.text();
    assert.ok(Buffer.byteLength(raw)<1200);
    return JSON.parse(raw);
  }));
  assert.deepEqual(contexts[0].environment,{workspace:"project-fixture",branch:"candidate/example",worktree:true,mode:"plan",permission:"full",permissionSource:"rollout",permissionEffective:"last_turn"});
  assert.ok(contexts[0].alerts.some(x=>x.code==="near_compaction"));
  assert.ok(contexts[0].alerts.some(x=>x.code==="cache_drop"));
  assert.equal(contexts[1].environment.workspace,"antigravity-fixture");
  assert.ok(contexts[1].alerts.some(x=>x.code==="model_rerouted"));
  const detail=await (await fetcher("/api/timeline?view=session-telemetry&sessionId=antigravity%3Atest&include=overview")).json();
  assert.equal(detail.environment.workspace,"antigravity-fixture");
  assert.ok(detail.alerts.some(x=>x.code==="model_rerouted"));
});

test("frame zero precedes change reads, and routine tool changes are coalesced while a changed plan is delivered", {timeout:7500}, async t=>{
  let release, checks=0, state=0;
  const gate=new Promise(resolve=>{release=resolve;});
  t.after(()=>release());
  const payload=(n)=>({schemaVersion:2,sessionId:"codex:test",platform:"codex",status:"running",turnId:"t",
    activities:[{id:"call",kind:"tool",name:"test",state:n?"returned":"running"}],
    steps:[{id:"s",title:n===2?"新的计划":"原计划",status:"in_progress"}]});
  const host=createServer((req,res)=>stream(req,res,{
    after:"same",initialState:"running",initialProgress:payload(0),sessionId:"codex:test",interval:20,
    change:async()=>{checks++;await gate;return {events:[],next:"same",status:"running"};},
    progress:async()=>payload(state),
  }));
  t.after(()=>close(host));
  const res=await fetch(await listen(host),{signal:AbortSignal.timeout(5000)});
  const read=frameReader(res);
  try {
    assert.equal((await read.next()).event,"progress");
    assert.equal((await read.next()).event,"activity");
    assert.equal((await read.next()).event,"plan");
    assert.equal(checks,1);
    const start=performance.now();
    state=1;
    release();
    let event;
    do {event=await read.next();} while(event.event!=="progress");
    assert.equal(event.data.activities[0].state,"returned");
    assert.ok(performance.now()-start>=335, "400 ms coalescing measured from first frame");
    state=2;
    do {event=await read.next();} while(event.event!=="progress");
    assert.equal(event.data.steps[0].title,"新的计划");
  } finally {await read.cancel();}
});

test("progress frames stay below the budget and an old turn cannot leak into its successor",()=>{
  const shifted = buildProgress({id:"codex:test",agent:"codex",currentTurnId:"new",status:"running"},
    {nativeTurn:"old",activities:[{id:"old-tool",state:"running"}]});
  assert.equal(shifted.turnId,"new");
  assert.equal(shifted.activities,undefined);
  const frame=progressFrame({schemaVersion:2,sessionId:"codex:test",platform:"codex",status:"running",activities:Array.from({length:80},(_,i)=>({
    id:"id"+i,title:"原生工具标题".repeat(15),summary:"原生工具回执".repeat(15),state:"returned",kind:"tool"
  })),changes:{files:Array.from({length:30},(_,i)=>({path:"目录/".repeat(80)+i,basename:"文件",op:"edit",count:1})),commits:[],docs:[]}});
  assert.ok(Buffer.byteLength(JSON.stringify(frame))<8192);
  assert.ok(frame.activities.length<=40);
  assert.equal(frame.activities.at(-1).id,"id79");
});

test("opaque slots count UTF-8 bytes and keep legacy progress through invalid metadata", () => {
  const legacy = { pipeline: [{ phase: "model", label: "推理" }] };
  const data = { status: "running", custom: legacy, activities: [] };
  const policy = { key: "custom", limits: { pipeline: 12 } };
  const fits = progressFrame({ ...data, extensions: { label: "字".repeat(300) } }, policy);
  assert.equal(fits.extensions.label.length, 300);
  assert(Buffer.byteLength(JSON.stringify(fits.extensions)) <= 1024);
  const oversized = progressFrame({ ...data, extensions: { label: "字".repeat(350) } }, policy);
  assert.equal(oversized.extensions, undefined);
  assert.deepEqual(oversized.custom, legacy);
  const cycle = {};
  cycle.self = cycle;
  assert.deepEqual(progressFrame({ ...data, extensions: cycle }, policy).custom, legacy);
  assert.equal(progressFrame({ ...data, extensions: cycle }, policy).extensions, undefined);
});

test("Antigravity restores mid-turn text and the plan, and archives the same settled tools", {timeout: 12000}, async t => {
  const {fetcher, agLog} = await fixture(t);
  const route = sessionPath("antigravity:test");
  const full = join(dirname(agLog), "transcript_full.jsonl");
  const user = ag(800, "USER_INPUT", 40, { source: "USER_EXPLICIT", content: "执行检查" });
  const calls = [
    { name: "update_steps", arguments: { steps: [
      { title: "跳过可选检查", status: "skipped" },
      { title: "取消旧命令", status: "cancelled" },
      { title: "执行主检查", status: "in_progress" },
    ] } },
    { name: "update_focus", arguments: { focus: "复核执行结果" } },
    { id: "native-command", name: "run_command", args: { CommandLine: "node --test" } },
  ];
  const reply = ag(801, "PLANNER_RESPONSE", 41, { content: "中途正文完整保留。", tool_calls: calls });
  const compact = { ...reply, content: "中途正文<truncated 12 bytes>", tool_calls: [], truncated_fields: ["content", "tool_calls"] };
  const after = [
    ag(802, "GENERIC", 41, { content: "Created At: " + when(41) + "\nCompleted At: " + when(42) }),
    ag(803, "GENERIC", 41, { tool_call_id: "id-only-on-result", finished_at: when(43) }),
    ag(807, "TOOL_RESULT", 43, { tool_call_id: "native-command", status: "FAILED", started_at: when(42), finished_at: when(45) }),
    ag(809, "PLANNER_RESPONSE", 47, { tool_calls: [{ name: "run_command", args: { CommandLine: "echo check" } }] }),
    ag(810, "GENERIC", 47, { status: "PENDING" }),
    ag(811, "PLANNER_RESPONSE", 49, { content: "命令正在等待执行，稍后继续。" }),
  ];
  await writeFile(agLog, lines([user]));
  const firstPage = await fetcher(route).then(r => r.json());
  const live = frameReader(await fetcher(sessionPath("antigravity:test", "stream"), {
    headers: { "Last-Event-ID": firstPage.latestEventId },
  }));
  let beforeResult;
  try {
    await appendFile(agLog, lines([compact, ...after]));
    let event;
    do { event = await live.next(); } while (event.event !== "message" || event.data.id !== "ag-801");
    assert.match(event.data.text, /<truncated/);

    const cold = await fetcher(route).then(r => r.json());
    assert.equal(cold.session.status, "running");
    assert.equal(cold.progress.steps, undefined);
    await writeFile(full, lines([reply]));

    const restored = await fetcher(route).then(r => r.json());
    assert.equal(restored.session.status, "running");
    assert.equal((await fetcher(sessionPath("antigravity:test", "status")).then(r => r.json())).status, "running");
    assert.equal(restored.messages.find(m => m.id === "ag-801").text, reply.content);
    assert.equal(restored.messages.find(m => m.id === "ag-801").meta.phase, "commentary");
    assert.equal(restored.progress.turnId, "ag-800");
    assert.equal(restored.progress.focus, "复核执行结果");
    assert.deepEqual(restored.progress.steps.map(s => s.status), ["skipped", "canceled", "in_progress"]);
    assert.equal(restored.progress.activities.find(a => a.name === "update_steps").durationMs, 1000);
    const history = await fetcher(route + "?view=tools&messageId=ag-801").then(r => r.json());
    assert.equal(history.availability, "recorded");
    assert.equal(history.complete, false);
    assert.deepEqual(history.steps, restored.progress.steps);
    assert.deepEqual(history.tools.map(a => [a.name, a.status, a.durationMs]), [
      ["update_steps", "returned", 1000], ["update_focus", "returned", 2000],
      ["run_command", "failed", 3000], ["run_command", "scheduled", undefined],
    ]);
    assert.equal(history.tools[2].finishedAt, when(45));
    do { event = await live.next(); } while (event.event !== "progress" || !event.data.steps?.length);
    assert.deepEqual(event.data.steps, history.steps);
    await appendFile(agLog, lines([ag(810, "GENERIC", 48, { status: "RUNNING" })]));
    const running = await fetcher(route).then(r => r.json());
    assert.equal(running.session.status, "running");
    assert.equal(running.progress.activities.at(-1).state, "running");
    beforeResult = running.latestEventId;
    await appendFile(agLog, lines([ag(810, "GENERIC", 50, { output: { exitCode: 9 } })]));
    let terminalActivity;
    do {
      event = await live.next();
      if (event.event === "activity") {
        terminalActivity ??= event.data.items.find(item => item.id === "ag-809-0" && item.state === "failed");
      }
    } while (event.event !== "status" || event.data.status !== "idle");
    assert.equal(terminalActivity?.durationMs, 2000);
    assert.equal((await fetcher(route).then(r => r.json())).session.status, "idle");
  } finally { await live.cancel(); }

  await appendFile(agLog, lines([
    ag(812, "PLANNER_RESPONSE", 51, { content: "本轮结束。" }),
    ag(813, "USER_INPUT", 52, { source: "USER_EXPLICIT", content: "新一轮" }),
  ]));
  const prior = await fetcher(route + "?view=tools&messageId=ag-812").then(r => r.json());
  assert.equal(prior.complete, true);
  assert.deepEqual([prior.tools.at(-1).status, prior.tools.at(-1).durationMs], ["failed", 2000]);
  assert.equal((await fetcher(route).then(r => r.json())).progress.steps, undefined);
  const replay = frameReader(await fetcher(sessionPath("antigravity:test", "stream"), {
    headers: { "Last-Event-ID": beforeResult },
  }));
  try {
    let previousResult;
    let event;
    do {
      event = await replay.next();
      if (event.event === "activity") previousResult ??= event.data.items.find(item => item.id === "ag-809-0" && item.state === "failed");
    } while (event.event !== "message" || event.data.id !== "ag-813");
    assert.equal(previousResult?.durationMs, 2000);
  } finally { await replay.cancel(); }
});

test("progress payload keeps all normalized steps while verbose ancillary rows are trimmed", () => {
  const steps = Array.from({length: 20}, (_, i) => ({id: "step-" + i,
    title: "界面步骤".repeat(20), status: i === 19 ? "in_progress" : "done"}));
  const activities = Array.from({length: 40}, (_, i) => ({id: "tool-" + i, title: "活动".repeat(90), state: "returned"}));
  const changes = {files: Array.from({length: 20}, () => ({path: "路径/".repeat(100)})),
    commits: Array.from({length: 5}, () => ({subject: "提交".repeat(80)}))};
  const frame = progressFrame({sessionId: "antigravity:test", status: "running", steps, activities, changes});
  assert.ok(Buffer.byteLength(JSON.stringify(frame)) < 8192);
  assert.deepEqual(frame.steps, steps);
});

test("Antigravity stream can resume between a tool activity and its companion message", {timeout: 10000}, async t => {
  const {fetcher, agLog} = await fixture(t);
  const session = "antigravity:test";
  await writeFile(agLog, lines([ag(501, "USER_INPUT", 40, {source: "USER_EXPLICIT", content: "核对工具"})]));
  const page = await fetcher(sessionPath(session)).then(r => r.json());
  const subscribe = cursor => fetcher(sessionPath(session, "stream"), {
    headers: {"Last-Event-ID": cursor},
  }).then(frameReader);
  const first = await subscribe(page.latestEventId);
  let resume = page.latestEventId;
  try {
    await appendFile(agLog, lines([ag(502, "PLANNER_RESPONSE", 41, {
      content: "先读文件再继续。", tool_calls: [{name: "read_file"}],
    })]));
    let event;
    do {
      event = await first.next();
      if (event.id) resume = event.id;
    } while (event.event !== "activity" || !event.data.items?.some(tool => tool.id === "ag-502-0"));
    assert.equal(resume, page.latestEventId);
  } finally { await first.cancel(); }

  const replay = await subscribe(resume);
  try {
    let event;
    do { event = await replay.next(); } while (event.event !== "message");
    assert.equal(event.data.meta.phase, "commentary");
    assert.equal(event.data.id, "ag-502");
    assert.equal(event.data.text, "先读文件再继续。");
    assert.notEqual(event.id, resume);
  } finally { await replay.cancel(); }
});

test("phone history retains tool narration and the final in order across refresh and pagination", async t => {
  const { fetcher, agLog } = await fixture(t);
  const route = sessionPath("antigravity:test");
  const user = ag(0, "USER_INPUT", 0, { source: "USER_EXPLICIT", content: "check" });
  const note = ag(1, "PLANNER_RESPONSE", 1, { content: "reading input", tool_calls: [{ name: "read_file" }] });
  const second = ag(2, "PLANNER_RESPONSE", 2, { content: "checking output", truncated_fields: ["tool_calls"] });
  const final = ag(3, "PLANNER_RESPONSE", 3, { content: "ok", artifact_id: "result.md" });
  await writeFile(agLog, lines([user, note, second]));
  const active = await (await fetcher(route)).json();
  assert.equal(active.progress.focus, second.content);
  assert.deepEqual(active.messages.map(m => m.id), ["ag-0", "ag-1", "ag-2"]);
  await appendFile(agLog, lines([final]));
  const page = await (await fetcher(route)).json();
  assert.deepEqual(page.messages.map(m => m.id), ["ag-0", "ag-1", "ag-2", "ag-3"]);
  assert.deepEqual(page.messages[3].meta, { phase: "final_answer", artifactRef: "result.md" });
  assert.deepEqual(page.messages.slice(1, 3).map(m => [m.id, m.meta.phase, m.text]),
    [["ag-1", "commentary", note.content], ["ag-2", "commentary", second.content]]);
  const latest = await (await fetcher(route + "?limit=1")).json();
  const older = await (await fetcher(route + "?limit=2&before=" + latest.nextBefore)).json();
  assert.deepEqual(older.messages, page.messages.slice(1, 3));
  assert.ok(older.nextBefore);
});

test("live tool-call discovery reclassifies a visible draft even with identical text", { timeout: 5000 }, async t => {
  let phase, text = "checking", status = "streaming";
  const draft = { id: "planner", role: "assistant", text: "checking", status: "streaming" };
  const host = createServer((req, res) => stream(req, res, {
    sessionId: "test", initialState: "running", after: "0", interval: 20,
    change: async () => ({ next: "0", status: "running", events: [],
      liveMessages: [{ ...draft, text, status, ...(phase ? { meta: { phase } } : {}) }] }),
  }));
  const url = await listen(host);
  t.after(() => close(host));
  const streamFrames = frameReader(await fetch(url));
  try {
    let frame;
    do { frame = await streamFrames.next(); } while (frame.event !== "message");
    assert.equal(frame.data.id, "planner");
    phase = "commentary";
    do { frame = await streamFrames.next(); } while (frame.event !== "message");
    assert.equal(frame.data.text, "checking");
    assert.deepEqual([frame.data.id, frame.data.meta.phase], ["planner", "commentary"]);
    text += " again";
    do { frame = await streamFrames.next(); } while (frame.event !== "delta");
    assert.deepEqual([frame.data.id, frame.data.append], ["planner", " again"]);
    status = "final";
    do { frame = await streamFrames.next(); } while (frame.event !== "message");
    assert.deepEqual([frame.data.id, frame.data.text, frame.data.status, frame.data.meta.phase],
      ["planner", "checking again", "final", "commentary"]);
  } finally { await streamFrames.cancel(); }
});
