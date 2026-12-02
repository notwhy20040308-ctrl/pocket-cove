import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import test from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { tmpdir } from "node:os";

const base = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
const auth = { "X-Pocket-App-Key": "first-turn-fixture", "Content-Type": "application/json" };
const turn = "first-turn-execution";
function varint(n) {
  const bytes = [];
  while (n >= 128) { bytes.push((n % 128) + 128); n = Math.floor(n / 128); }
  return Buffer.from([...bytes, n]);
}
function field(n, value) {
  const data = Buffer.from(value);
  return Buffer.concat([varint(n * 8 + 2), varint(data.length), data]);
}

for (const fail of [false, true]) test("Antigravity first input before export " +
  (fail ? "surfaces the native executor error" : "opens, completes and replays once"), async t => {
  await mkdir(base, { recursive: true });
  const root = await mkdtemp(join(base, "ag-native-first-"));
  const brain = join(root, "brain"), dbDir = join(root, "conversations");
  await Promise.all([mkdir(brain), mkdir(dbDir)]);
  const rows = {}, steps = [], sent = [];
  let id, db, opened;
  const hub = createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const body = JSON.parse(Buffer.concat(chunks));
    const method = req.url.split("/").at(-1);
    let result;
    if (method === "GetCascadeModelConfigData") {
      result = { clientModelConfigs: [{ modelId: "other", modelOrAlias: { model: "OTHER" } },
        { modelId: "explicit", modelOrAlias: { alias: "explicit-choice" } }],
        defaultOverrideModelConfig: { modelOrAlias: { model: "IDE-DEFAULT" } } };
    } else if (method === "StartCascade") {
      opened = body;
      id = body.cascadeId;
      db = new DatabaseSync(join(dbDir, id + ".db"));
      db.exec("CREATE TABLE trajectory_meta(cascade_id TEXT); CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type INTEGER,status INTEGER,metadata BLOB,step_payload BLOB)");
      db.prepare("INSERT INTO trajectory_meta VALUES (?)").run(id);
      rows[id] = { status:"CASCADE_RUN_STATUS_IDLE", stepCount:0, lastModifiedTime:new Date().toISOString() };
      result = { cascadeId:id };
    } else if (method === "SendUserCascadeMessage") {
      sent.push(body);
      const text = body.items[0].text;
      steps.push({ type:"CORTEX_STEP_TYPE_USER_INPUT", status:"CORTEX_STEP_STATUS_DONE", metadata:{executionId:turn},
        userInput:{userResponse:text} });
      db.prepare("INSERT INTO steps VALUES (0,14,3,NULL,?)").run(field(19,field(2,text)));
      rows[id].stepCount = steps.length;
      result = {};
    } else if (method === "GetAllCascadeTrajectories") result = { trajectorySummaries:rows };
    else if (method === "GetCascadeTrajectorySteps") result = { steps:steps.slice(body.stepOffset,body.limit ? body.stepOffset+body.limit : undefined) };
    res.writeHead(result ? 200 : 404, { "Content-Type":"application/json" }).end(JSON.stringify(result ?? {}));
  }).listen(0,"127.0.0.1");
  await once(hub,"listening");
  t.after(() => { db?.close();hub.closeAllConnections(); return new Promise(resolve=>hub.close(resolve)); });
  const connectionFile=join(root,"hub.json");
  await writeFile(connectionFile,JSON.stringify({ httpPort:hub.address().port,csrfToken:"fixture",lsVersion:"one" }));
  const config={appKey:auth["X-Pocket-App-Key"],stateDir:join(root,"state"),codexHome:root,antigravityBrain:brain,
    antigravityAgentApi:{connectionFile,sessions:new Set()},antigravityUsageSnapshot:null,usageHeatmapPrewarm:false};
  let gateway, origin;
  async function start() {
    gateway=await createGateway(config);gateway.server.listen(0,"127.0.0.1");await once(gateway.server,"listening");
    origin="http://127.0.0.1:"+gateway.server.address().port;
  }
  await start();t.after(()=>gateway.close());
  async function get(path, body) {
    const response=await fetch(origin+path,{headers:auth,...(body ? {method:"POST",body:JSON.stringify(body)} : {})});
    const result=await response.json();
    assert.ok(response.ok,JSON.stringify(result));
    return result;
  }
  const request={agent:"antigravity",workspace:root,initialMessage:"first fixture",operationId:"create-fixture",...(fail?{model:"explicit"}:{})};
  const created=await get("/api/agents/sessions",request);
  assert.equal(created.session.id,"antigravity:"+id);
  assert.equal(opened.workspaceUris.length,1);
  assert.equal(opened.requestedModel,fail?undefined:"IDE-DEFAULT");
  assert.deepEqual(sent[0].cascadeConfig.plannerConfig,fail?{requestedModel:{alias:"explicit-choice"}}:{planModel:"IDE-DEFAULT"});
  const route="/api/agents/sessions/"+encodeURIComponent(created.session.id);
  const state=await get(route+"/status");
  assert.equal(state.status,"idle");
  const initial=await get(route+"/messages");
  assert.deepEqual(initial.messages.map(m=>[m.id,m.role,m.text]),[["ag-0","user","first fixture"]]);
  const inList=await get("/api/agents/sessions?agent=antigravity");
  assert.ok(inList.sessions.some(row=>row.id===created.session.id));
  const receipt=()=>get("/api/operations/"+created.initialOperationId);
  async function waitState(wanted) {
    for(let i=0;i<48;i++) {const r=await receipt();if(r.state===wanted)return r;await delay(150);}
    assert.fail(JSON.stringify(await receipt()));
  }
  await waitState("applied"); // Idle + an acknowledged input alone must not complete.
  if(fail) {
    steps.push({type:"CORTEX_STEP_TYPE_ERROR_MESSAGE",status:"CORTEX_STEP_STATUS_DONE",
      errorMessage:{error:{userErrorMessage:"Execution failed"}}});
    db.prepare("INSERT INTO steps VALUES (1,17,3,NULL,?)").run(field(24,field(3,field(1,"Execution failed"))));
  } else {
    steps.push({type:"CORTEX_STEP_TYPE_PLANNER_RESPONSE",status:"CORTEX_STEP_STATUS_DONE",metadata:{executionId:turn},
      plannerResponse:{response:"first reply"}});
    db.prepare("INSERT INTO steps VALUES (1,15,3,NULL,?)").run(field(20,field(1,"first reply")));
  }
  rows[id].stepCount=2;
  const final=await waitState(fail?"rejected":"completed");
  assert.equal(final.turnOutcome,fail?"error":"completed");
  assert.equal(final.result,fail?"Execution failed":"first reply");
  const page=await get(route+"/messages?limit=1");
  assert.equal(page.messages[0].role,fail?"system":"assistant");
  assert.equal(page.messages[0].text,final.result);
  assert.equal((await get(route+"/messages?before="+page.nextBefore)).messages[0].id,"ag-0");
  if(!fail) {
    assert.equal((await get("/api/agents/sessions",request)).session.id,created.session.id);
    assert.equal(sent.length,1);
    const stream=await fetch(origin+route+"/stream", {headers:{...auth,"Last-Event-ID":initial.latestEventId},signal:AbortSignal.timeout(5000)});
    assert.equal(stream.status,200);
    const reader=stream.body.pipeThrough(new TextDecoderStream()).getReader();
    let wire="";
    try {
      while (!wire.includes('"text":"first reply"')) {
        const {value,done}=await reader.read();
        assert.equal(done,false);
        wire+=value;
      }
      assert.match(wire,/event: message\ndata: [^\n]*"id":"ag-1"/);
    } finally {await reader.cancel();}
    await gateway.close();await start();
    const replay=await get(route+"/messages");
    assert.deepEqual(replay.messages.map(m=>m.id),["ag-0","ag-1"]);
    const logs=join(brain,id,".system_generated","logs");await mkdir(logs,{recursive:true});
    await writeFile(join(logs,"transcript.jsonl"),"");
    assert.equal((await get(route+"/messages")).messages.at(-1).text,"first reply");
    await writeFile(join(logs,"transcript.jsonl"),JSON.stringify({step_index:1,type:"PLANNER_RESPONSE",source:"MODEL",
      content:"first reply",created_at:new Date().toISOString(),status:"DONE"})+"\n");
    const moved=await fetch(origin+route+"/stream",{headers:{...auth,"Last-Event-ID":page.latestEventId}});
    assert.equal(moved.status,410);
    assert.equal((await get(route+"/messages")).messages.at(-1).id,"ag-1");
  }
});

test("unexported SQLite planner rows preserve phase across paging and cursor replay", async () => {
  const { nativeHistory, restoreCachedPhases } = await import("../gateway/adapters/antigravity/native-history.mjs");
  await mkdir(base, { recursive: true });
  const file = join(await mkdtemp(join(base, "ag-planner-phase-")), "session.db");
  const db = new DatabaseSync(file);
  try {
    db.exec("CREATE TABLE trajectory_meta(cascade_id TEXT); INSERT INTO trajectory_meta VALUES ('fixture'); CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type INTEGER,status INTEGER,metadata BLOB,step_payload BLOB)");
    const add = db.prepare("INSERT INTO steps VALUES (?,15,3,NULL,?)");
    const note = field(20, Buffer.concat([field(1, "checking"), field(7, field(1, "call"))]));
    add.run(0, note);
    const first = nativeHistory(file, "fixture");
    assert.equal(first.messages[0].meta.phase, "commentary");
    const legacy = { id: "ag-0", text: "checking" };
    assert.deepEqual(restoreCachedPhases(file, "fixture", [legacy])[0], { ...legacy, meta: { phase: "commentary" } });
    add.run(1, field(20, field(1, "done")));
    const last = nativeHistory(file, "fixture", { limit: 1 });
    assert.equal(last.messages[0].meta.phase, "final_answer");
    assert.deepEqual(nativeHistory(file, "fixture", { before: last.nextBefore }).messages, first.messages);
    assert.deepEqual(nativeHistory(file, "fixture", { after: first.latestEventId }).events[0].message, last.messages[0]);
  } finally { db.close(); }
});

test("repair cache retains commentary after restart and reads pre-phase rows", async () => {
  const { antigravityReplyRepairs } = await import("../gateway/adapters/antigravity/reply-repairs.mjs");
  await mkdir(base, { recursive: true });
  const state = await mkdtemp(join(base, "ag-phase-repair-"));
  const old = new DatabaseSync(join(state, "antigravity-reply-repairs.sqlite"));
  old.exec("CREATE TABLE replies (session_id TEXT,message_id TEXT,text TEXT NOT NULL,step_index INTEGER NOT NULL,created_at TEXT NOT NULL,exported_at INTEGER, PRIMARY KEY(session_id,message_id)) WITHOUT ROWID");
  old.prepare("INSERT INTO replies VALUES (?,?,?,?,?,NULL)").run("fixture", "ag-0", "old", 0, "now");
  old.close();
  const repair = antigravityReplyRepairs(state);
  repair.remember("fixture", [{ id: "ag-1", text: "work", createdAt: "now", meta: { phase: "commentary" } }]);
  repair.close();
  const reopened = antigravityReplyRepairs(state);
  try {
    assert.equal(reopened.unexported("fixture", "ag-1").meta.phase, "commentary");
    assert.equal(reopened.latest("fixture", -1)[0].text, "old");
    assert.equal(reopened.latest("fixture", -1)[1].meta.phase, "commentary");
  } finally { reopened.close(); }
});
