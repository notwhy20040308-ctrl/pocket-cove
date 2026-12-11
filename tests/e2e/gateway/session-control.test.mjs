import { platformDeclarations } from "../../../gateway/adapters/index.mjs";
import { strict as assert } from "node:assert";
import { appendFile, readFile } from "node:fs/promises";
import { join } from "node:path";
import { test } from "node:test";
import { sessionMutations } from "../../../gateway/storage/session-mutations.mjs";
import { key, id, agId, at, path, row, jsonl, fixture, subscribe } from "./fixture.mjs";

test("phone tool details resolve the selected native turn without adjacent work", async (t) => {
  const f = await fixture(t);
  const turn = (name, tool, from) => [
    { type:"event_msg", payload:{type:"task_started",turn_id:name} },
    row("user", "question", name+"-in", from),
    { type:"response_item", timestamp:at(from + 1), payload:{type:"function_call",name:tool,call_id:"reused",arguments:"private request"} },
    { type:"response_item", timestamp:at(from + 4), payload:{type:"function_call_output",call_id:"reused",output:"private output"} },
    row("assistant", "reply", name+"-out", from + 5),
    { type:"event_msg", payload:{type:"task_complete",turn_id:name} },
  ];
  await appendFile(f.codexLog, jsonl([...turn("first", "read_file", 31), ...turn("second", "shell", 42)]));
  await appendFile(f.agLog, jsonl([
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",step_index:41,created_at:at(51),content:"new turn"},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",step_index:42,created_at:at(52),tool_calls:[{name:"list_files",args:{private:"value"}}]},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",step_index:43,created_at:at(54),content:"answer"},
  ]));
  const trace = async (session, message) => (await f.fetcher(path(session,"turns/"+message+"/tools"))).json();
  const first = await trace("codex:"+id,"first-out");
  assert.equal(first.availability,"recorded");
  assert.deepEqual(first.tools.map(({name,status,durationMs})=>[name,status,durationMs]),[["read_file","returned",3000]]);
  assert(!JSON.stringify(first).includes("private"));
  assert.equal((await trace("codex:"+id,"second-in")).tools[0].name,"shell");
  assert.equal((await trace("codex:"+id,"ag-43")).availability,"unavailable");
  const agSession = "antigravity:" + agId;
  const legacy = await trace(agSession, "ag-43");
  assert.equal(legacy.tools[0].status, "scheduled");
  const projected = await (await f.fetcher(path(agSession) + "?view=tools&messageId=ag-43")).json();
  assert.equal(projected.sessionId, agSession);
  assert.equal(projected.messageId, "ag-43");
  assert.deepEqual(projected.tools, legacy.tools);
});

test("a connected phone gets tool activity with cursors and no raw arguments or outputs", async (t) => {
  const f = await fixture(t);
  const peer = "codex:" + id;
  const start = (await (await f.fetcher(path(peer))).json()).latestEventId;
  const stream = await subscribe(f.fetcher,path(peer,"stream"),start);
  let reconnected;
  try {
    await appendFile(f.codexLog, jsonl([
      { type:"event_msg",timestamp:at(29),payload:{type:"task_started"} },
      { type:"response_item",timestamp:at(30),payload:{type:"function_call",name:"read_file",call_id:"same-call",arguments:"private"} }
    ]));
    const call = await stream.next("activity");
    assert.deepEqual(call.data.items.map(({id,name,state})=>({id,name,state})),[{id:"same-call",name:"read_file",state:"running"}]);
    assert(!JSON.stringify(call.data).includes("private"));
    const working = await stream.next("status");
    assert.equal(working.data.detail, "正在调用工具 · 读取文件");
    stream.close();
    await appendFile(f.codexLog,jsonl([
      { type:"response_item",timestamp:at(31),payload:{type:"function_call_output",call_id:"same-call",output:"private"} },
      row("assistant","finished","reply",32),
      { type:"event_msg",timestamp:at(33),payload:{type:"task_complete"} }
    ]));
    reconnected = await subscribe(f.fetcher,path(peer,"stream"),call.id);
    const returned = await reconnected.next("activity");
    assert.equal(returned.data.items[0].state,"returned");
    assert(!JSON.stringify(returned.data).includes("private"));
    assert.equal((await reconnected.next("message")).data.text,"finished");
  } finally { stream.close(); reconnected?.close(); }
});

test("AgentBus v1 discovery, lightweight status, scoped bearer, and idempotent queue interrupt", { timeout: 12000 }, async t => {
  const token = "agentbus-isolated-runtime-bearer";
  const f = await fixture(t, { runtimeToken: token });
  const session = "codex:" + id;
  const v1 = "/api/runtime/v1";
  const sessionRoute = v1 + "/sessions/" + encodeURIComponent(session);
  const api = (route, options={}) => fetch(f.runtimeUrl()+route, { ...options, headers: {
    authorization: "Bearer " + token, "content-type": "application/json", ...options.headers,
  } });
  const discovered = await (await api(v1+"/platforms")).json();
  assert.deepEqual(discovered.platforms.map(platform => platform.id), platformDeclarations.map(platform => platform.id));
  const codex = discovered.platforms.find(platform => platform.id === "codex");
  assert.equal(codex.ready, true);
  assert.equal(codex.capabilities.firstMessage, "after-create");
  const browserPlatform = discovered.platforms.find(platform => platform.id === "aistudio");
  if (browserPlatform) assert.equal(browserPlatform.ready, false);
  assert.equal((await api("/api/app/updates/current")).status, 404);
  assert.equal((await api("/api/ext/fridge/v1/snapshot")).status, 404);
  assert.equal((await api("/api/timeline")).status, 404);
  assert.equal((await fetch(f.runtimeUrl()+v1+"/platforms")).status, 401);
  assert.equal((await fetch(f.runtimeUrl()+v1+"/platforms",{headers:{"X-Pocket-App-Key":key}})).status, 401);
  assert.equal((await fetch(f.runtimeUrl()+v1+"/platforms",{headers:{authorization:"Bearer "+key}})).status, 401);
  assert.equal((await fetch(f.url()+v1+"/platforms",{headers:{authorization:"Bearer "+token}})).status, 404);
  assert.equal((await fetch(f.url()+"/api/health",{headers:{authorization:"Bearer "+token}})).status, 401);

  const raw = await (await api(sessionRoute)).json();
  assert.equal(raw.sessionKey, session);
  assert.equal(raw.platform, "codex");
  assert.equal(raw.nativeId, id);
  assert.equal(Object.hasOwn(raw,"messages"), false);
  const list = await (await api(v1 + "/sessions?platform=codex")).json();
  assert.deepEqual(list.sessions.map(row => row.sessionKey), [session]);
  const status = await (await api(sessionRoute + "/status")).json();
  assert.equal(status.status, "idle");
  assert.equal(typeof status.lastEventAt, "string");
  assert.equal(Object.hasOwn(status, "messages"), false);
  assert.equal((await api(sessionRoute + "/steer", {method:"POST", body:JSON.stringify({
    operationId: "runtime-steer-noowner", text: "Cannot steer an unowned session.", expectedTurnId: "fixture-turn",
  })})).status, 409);

  const begin = { type:"event_msg", timestamp:new Date().toISOString(), payload:{ type:"task_started", turn_id:"fixture-active-runtime" } };
  await appendFile(f.codexLog,jsonl([begin]));
  const activeResponse = await api(sessionRoute + "/status");
  const active = await activeResponse.json();
  assert.equal(activeResponse.status, 200, JSON.stringify(active));
  assert.equal(active.status, "running");
  assert.equal(active.currentTurnId, "fixture-active-runtime");
  const sendOperation = "apm:queue-in-busy-turn";
  const payload = { operationId:sendOperation, mode:"queue", text:"Wait until it ends." };
  const waiting = await api(sessionRoute + "/messages", {method:"POST",body:JSON.stringify(payload)});
  assert.equal(waiting.status, 202, await waiting.text());
  const ctrl = version => api(sessionRoute + "/interrupt", { method:"POST", body:JSON.stringify(version) });
  const keep = await (await ctrl({ operationId:"interrupt-leave-queue", clearQueue:false })).json();
  assert.equal(keep.clearedQueueCount, 0);
  const command = { operationId:"interrupt-clear-queue", clearQueue:true };
  const result = await (await ctrl(command)).json();
  assert.deepEqual([result.sessionKey, result.effective, result.clearedQueueCount], [session, "queue_only", 1]);
  const repeated = await (await ctrl(command)).json();
  assert.equal(repeated.replayed,true);
  assert.equal(repeated.clearedQueueCount,1);
  assert.equal((await ctrl({ ...command, clearQueue:false })).status,409);
  const receipt = await (await api(v1+"/operations/"+encodeURIComponent(sendOperation))).json();
  assert.equal(receipt.sessionKey, session);
  assert.equal(receipt.receiptState,"rejected");
  assert.equal(await readFile(f.queue,"utf8").catch(()=>""),"");
});

test("a held model PATCH leaves its operation ID unclaimed on both listeners", async t => {
  const f = await fixture(t, { holdSessionWrites: true });
  const operationId = "model-save-during-cutover";
  for (const [base, opBase] of [["/api/agents", "/api"], ["/api/runtime/v1", "/api/runtime/v1"]]) {
    const reply = await f.fetcher(base + "/sessions/" + encodeURIComponent("codex:" + id) + "/model-settings", {
      method: "PATCH", body: JSON.stringify({ operationId, revision: "stale", modelId: "fixture" }),
    });
    assert.equal(reply.status, 503);
    assert.equal((await reply.json()).code, "SESSION_WRITES_HELD");
    assert.equal((await f.fetcher(opBase + "/operations/" + operationId)).status, 404);
  }
});

test("pre-upgrade explicit interrupt receipts replay across both aliases", async t => {
  const f = await fixture(t);
  const key = "antigravity:" + agId;
  const previous = sessionMutations(join(f.root, "gateway", "session-mutations.sqlite"));
  const input = {operationId:"old-explicit-stop", mode:"interrupt_turn", expectedTurnId:"old-interrupt-turn"};
  const stored = {stopped:true, effective:"native_interrupt", interruptedTurnId:input.expectedTurnId, clearedQueueCount:0};
  await previous.run(key + ":stop", input, () => stored);
  await previous.run(key + ":interrupt", {...input, operationId:"old-explicit-interrupt", clearQueue:false}, () => stored);
  await previous.close();

  for (const [action, body] of [
    ["stop", input],
    ["interrupt", input],
    ["interrupt", {...input, operationId:"old-explicit-interrupt", clearQueue:false}],
  ]) {
    const response = await f.fetcher(path(key, action), {method:"POST", body:JSON.stringify(body)});
    assert.equal(response.status,200);
    assert.deepEqual(await response.json(), {ok:true, ...stored, replayed:true});
  }
  const conflicting = await f.fetcher(path(key, "interrupt"), {method:"POST",
    body:JSON.stringify({...input, clearQueue:true})});
  assert.equal(conflicting.status,409);
  assert.equal((await conflicting.json()).code,"OP_CONFLICT");
});
