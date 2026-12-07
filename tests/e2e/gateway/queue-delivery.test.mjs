import { strict as assert } from "node:assert";
import { appendFile, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { operations } from "../../../gateway/storage/operations.mjs";
import { fixtureDirectory, id, agId, at, path, row, jsonl, response, local, fixture, subscribe } from "./fixture.mjs";

for (const localForeground of ["IDLE", "RUNNING"]) test("ISS-011 / ISS-017 routes only-background sends when local flag is " + localForeground, {timeout:12000}, async t => {
  const f = await fixture(t);
  const id = "antigravity:" + agId;
  const db = new DatabaseSync(join(f.root,"conversation_summaries.db"));
  db.exec("CREATE TABLE conversation_summaries(conversation_id TEXT,title TEXT,status TEXT,step_count INTEGER,not_fully_idle INTEGER)");
  db.prepare("INSERT INTO conversation_summaries VALUES(?,?,?,?,?)").run(agId,"Background task","CASCADE_RUN_STATUS_" + localForeground,3,1);
  t.after(()=>db.close());
  let hubStatus = "CASCADE_RUN_STATUS_RUNNING";
  const requests=[], stateDir = join(f.root,"gateway");
  const hub = await local(async(req,res)=>{
    let raw="";for await(const c of req)raw+=c;
    const name=req.url.split("/").at(-1);
    if(name==="GetAllCascadeTrajectories")return response(res,200,{trajectorySummaries:{[agId]:{status:hubStatus,stepCount:3}}});
    if (name === "StreamAgentStateUpdates") {
      const request = JSON.parse(raw.slice(5));
      assert.equal(request.conversationId, agId);
      assert.equal(request.initialStepsPageBounds.endIndexExclusive, 0);
      const text = Buffer.from(requests[0].items[0].text);
      assert(text.length < 120);
      const input = localForeground === "IDLE"
        ? Buffer.concat([Buffer.from([0x12, text.length]), text])
        : Buffer.concat([Buffer.from([0x1a, text.length + 2, 0x0a, text.length]), text]);
      const step = Buffer.concat([Buffer.from([0x9a, 0x01, input.length]), input]);
      const queued = { id: "native-head", deliveryStrategy: "MESSAGE_DELIVERY_STRATEGY_WHEN_IDLE", stepPayload: step.toString("base64") };
      const frame = Buffer.from(JSON.stringify({ update: { conversationId: agId,
        pendingAgentMessagesUpdate: { indices: [0], totalLength: 1, pendingAgentMessages: [queued] } } }));
      const header = Buffer.alloc(5);
      header.writeUInt32BE(frame.length, 1);
      res.writeHead(200, { "Content-Type": "application/connect+json" });
      res.write(header.subarray(0, 2));
      res.end(Buffer.concat([header.subarray(2), frame]));
      return;
    }
    if(name==="GetCascadeTrajectorySteps")return response(res,200,{steps: [{
      type: "CORTEX_STEP_TYPE_RUN_COMMAND", status: "CORTEX_STEP_STATUS_DONE", runCommand: { isDaemon: true },
      metadata: { executionId: "background-run-001", createdAt: new Date(Date.now()-5000).toISOString() }
    }]});
    if(name==="SendUserCascadeMessage"){requests.push(JSON.parse(raw));return response(res,200,{});}
    return response(res,404,{});
  });
  t.after(hub.close);
  const connectionFile=join(f.root,"owner.json");
  await writeFile(connectionFile,JSON.stringify({httpPort:Number(new URL(hub.url).port),csrfToken:"fixture",lsVersion:"fixture"}));
  await f.close();
  const opts={antigravityAgentApi:{connectionFile,sessions:new Set([agId])}};
  await f.start(opts);
  const json=async (url, method="GET", value)=>{const reply=await f.fetcher(url,{method,body:value&&JSON.stringify(value),headers:value&&{"content-type":"application/json"}});return {http:reply.status,...await reply.json()};};
  const getOp=op=>json("/api/operations/"+op);
  const send=(operationId,text)=>json(path(id),"POST",{operationId,mode:"queue",text});
  const action=(operationId,target,action)=>json(path(id),"POST",{operationId,queueAction:{operationId:target,action}});
  const page=await json(path(id));
  const status=await json(path(id,"status"));
  const directory=(await json("/api/agents/sessions?agent=antigravity")).sessions.find(item=>item.id===id);
  for (const view of [page.session,status,directory]) {
    assert.equal(view.status,"idle");
    assert.equal(view.sendModes.wait.available,true);
    assert.equal(view.sendModes.immediate.target,"new_turn");
    assert.deepEqual(view.extensions,{foregroundStatus:"idle",backgroundActive:true,subagentCount:0,activeSubagentCount:0});
  }
  assert.equal(status.currentTurnId,null);
  assert.equal(status.sendModes.immediate.available,true);
  assert.equal(status.sendModes.wait.available,true);
  assert.equal(page.session.currentTurnId,null);
  assert.equal(directory.currentTurnId,null);
  assert.equal(directory.runHeadline,"后台任务进行中");
  assert.equal(status.headline,"后台任务进行中");
  const live=await subscribe(f.fetcher,path(id,"stream"),page.latestEventId);
  t.after(live.close);
  const foreground = (await live.next("status")).data;
  assert.equal(foreground.status,"idle");
  assert.equal(foreground.extensions.backgroundActive,true);
  assert.equal(foreground.sendModes.wait.available,true);
  assert.equal(foreground.sendModes.immediate.target,"new_turn");
  await appendFile(f.agLog,jsonl([{step_index:2,source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(4),content:"Foreground finished"}]));
  const ended = await live.next("message");
  assert.equal(ended.data.text,"Foreground finished");
  const head=await send("iss011-unconfirmed-head","one");
  assert.equal(head.receiptState,"queued");
  assert.equal(head.queueDisposition,"native_queued");
  assert.equal(requests[0].deliveryStrategy,"MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
  const second=await send("iss011-following","two");
  // P0-3 + ISS-064: idle foreground with active background uses NEXT_INVOCATION and releases queue head immediately.
  assert.equal(second.receiptState,"queued");
  assert.equal(second.queueDisposition,"native_queued");
  assert.equal(second.waitingAhead,undefined);
  assert.equal(second.waitReason,undefined);
  assert.equal(requests.length,2);
  assert.match(requests[1].items[0].text,/\ntwo$/);
  for (const url of [path(id), path(id,"status")]) {
    const { pendingOperations } = await json(url);
    assert.deepEqual(pendingOperations.map(op => [op.reference, op.receiptState, op.text]),
      [[head.reference, "queued", "one"], [second.reference, "queued", "two"]]);
  }
  assert(!(await json(path(id,"status"))).capabilities.includes("cancelQueued"));
  const checked=await action("iss011-check-command","iss011-unconfirmed-head","check");
  assert.equal(checked.operation.receiptState,"queued");
  const skipped=await action("iss011-skip-command","iss011-unconfirmed-head","skip");
  assert.equal(skipped.operation.queueDisposition,"skipped");
  assert(!(await json(path(id))).pendingOperations.some(item=>item.reference===head.reference));
  assert.equal((await send("iss011-unconfirmed-head","one")).http,409);
  const input = { operationId: "background-immediate-new-turn", mode: "steer", text: "Start a new foreground turn" };
  const mobilePath = path(id).replace("/api/", "/m/v1/json/");
  const immediate = await json(mobilePath, "POST", input);
  assert.equal(immediate.http, 202);
  assert.equal(immediate.receiptState, "accepted");
  assert.equal((await json(mobilePath, "POST", input)).reference, immediate.reference);
  assert.equal(requests.length, 3);
  assert.equal(requests[2].deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
  assert.match(requests[2].items[0].text, /Start a new foreground turn$/);
  hubStatus = "CASCADE_RUN_STATUS_IDLE";
  db.prepare("UPDATE conversation_summaries SET status=\'CASCADE_RUN_STATUS_IDLE\',not_fully_idle=0 WHERE conversation_id=?").run(agId);
  for (;;) {
    const event = (await live.next("status")).data;
    if (event.extensions?.backgroundActive !== false) continue;
    assert.equal(event.status,"idle");
    break;
  }
  live.close();
  await f.close();await f.start(opts);
  assert.equal(requests.length,3);
});

test("ISS-011 dispatches the next Codex queue operation after its unconfirmed start expires", {timeout:10000}, async t => {
  const f=await fixture(t), session="codex:"+id;
  const send=(operationId,text)=>f.fetcher(path(session),{method:"POST",body:JSON.stringify({operationId,text,mode:"queue"})});
  const op=async id=>(await f.fetcher("/api/operations/"+id)).json();
  const first=await (await send("codex-unconfirmed-head","Head input")).json();
  assert.equal(first.startup,"unconfirmed");
  const next=await (await send("codex-follower-after-head","Follow-up input")).json();
  assert.equal(next.waitingAhead,first.reference);
  const db=new DatabaseSync(join(f.root,"gateway","operations.sqlite"));
  db.prepare("UPDATE operations SET submitted_at=?, next_check=0 WHERE operation_id=?").run(Date.now()-181000,first.operationId);
  db.close();
  let view;
  for(let i=0;i<40;i++){
    view=await op(next.operationId);
    if(view.receiptState==="queued")break;
    await new Promise(resolve=>setTimeout(resolve,50));
  }
  assert.equal((await op(first.operationId)).receiptState,"uncertain");
  assert.equal(view.receiptState,"queued");
  assert.equal((await send(first.operationId,"Head input")).status,409);
  const sent=(await readFile(f.queue,"utf8")).trim().split("\n");
  assert.equal(sent.filter(line=>line.includes("Head input")).length,1);
  assert.equal(sent.filter(line=>line.includes("Follow-up input")).length,1);
  for (const endpoint of [path(session), path(session, "status")]) {
    const view = await (await f.fetcher(endpoint)).json();
    assert(!view.pendingOperations.some(item => item.operationId === first.operationId));
  }
  await appendFile(f.codexLog, jsonl([
    { type: "event_msg", payload: { type: "task_started", turn_id: "late-turn" } },
    row("user", "【AgentPocket 协作 " + first.reference + "】\nHead input", "late-committed-input", 33),
    { type: "response_item", payload: { type: "custom_tool_call_output", output: "x".repeat(1024 * 1024 + 128) } },
  ]));
  const late = new DatabaseSync(join(f.root,"gateway","operations.sqlite"));
  late.prepare("UPDATE operations SET late_check=NULL,next_check=NULL WHERE operation_id=?").run(first.operationId);
  late.close();
  // Restart migrates older released receipts whose checks were previously stopped.
  await f.close();
  await f.start();
  let reconciled;
  for (let i = 0; i < 40; i++) {
    reconciled = await op(first.operationId);
    if (reconciled.receiptState === "applied") break;
    await new Promise(resolve => setTimeout(resolve, 50));
  }
  assert.equal(reconciled.receiptState, "applied");
  assert.equal(reconciled.nativeRef, "late-committed-input");
  await appendFile(f.codexLog, jsonl([
    { type: "event_msg", payload: { type: "task_complete", turn_id: "late-turn", last_agent_message: "Reconciled final" } },
  ]));
  const stillLate = new DatabaseSync(join(f.root, "gateway", "operations.sqlite"));
  const check = stillLate.prepare("SELECT next_check,late_check FROM operations WHERE operation_id=?").get(first.operationId);
  assert.equal(check.next_check, null);
  assert(Number.isFinite(check.late_check));
  stillLate.prepare("UPDATE operations SET late_check=0 WHERE operation_id=?").run(first.operationId);
  stillLate.close();
  for (let i = 0; i < 40; i++) {
    reconciled = await op(first.operationId);
    if (reconciled.receiptState === "completed") break;
    await new Promise(resolve => setTimeout(resolve, 50));
  }
  assert.equal(reconciled.receiptState, "completed");
  assert.equal(reconciled.result, "Reconciled final");
  assert.equal((await readFile(f.queue, "utf8")).trim().split("\n").length, sent.length);
});

test("a waiting dispatch cannot stall same-turn steering, and old applied receipts stop polling", async (t) => {
  const dir = await fixtureDirectory("delivery-lanes-");
  let now = Date.now();
  const delivery = operations(join(dir, "ops.sqlite"), () => now);
  const release = Promise.withResolvers();
  const started = Promise.withResolvers();
  const session = "codex:background-one";
  t.after(() => { release.resolve(); delivery.close(); });
  const queue = delivery.send(session, "waiting-op", "for the next turn", async () => {}, async () => {
    started.resolve();
    await release.promise;
    return { ticket: "native-queue", startUnconfirmed: true };
  }, { mode: "queue", canReconcile: true });
  await started.promise;
  let inserts = 0;
  const steer = () => delivery.send(session, "immediate-op", "background correction", async () => {}, async () => {
    inserts++;
    return { ticket: "native-turn", applied: true };
  }, { mode: "steer", expectedTurnId: "native-turn", canReconcile: true, expectedText: "background correction" });
  const receipt = await Promise.race([steer(), new Promise((_, reject) => {
    const timer = setTimeout(() => reject(Error("Steer was stuck behind the running wait submission")), 500);
    timer.unref();
  })]);
  assert.equal(receipt.receiptState, "applied");
  assert.equal((await steer()).messageId, receipt.messageId);
  assert.equal(inserts, 1);
  release.resolve();
  assert.equal((await queue).startup, "unconfirmed");
  now += 60 * 60 * 1000 + 1;
  assert(!delivery.takeDue(8).some(item => item.operationId === "immediate-op"));
  assert.equal(delivery.get("immediate-op").terminalTracking, "paused");
  delivery.observe("immediate-op", {
    sessionId: session, operationId: "immediate-op", nativeRef: "native-turn", state: "completed",
    observedText: "background correction",
  });
  assert.equal(delivery.get("immediate-op").receiptState, "completed");
  assert.equal(delivery.get("immediate-op").terminalTracking, undefined);
});

test("mobile queue survives restart without delivering into the running desktop turn", async (t) => {
  const f = await fixture(t);
  const peer = "codex:" + id;
  const put = (type) => appendFile(f.codexLog, jsonl([{type:"event_msg",timestamp:at(32),payload:{type}}]));
  const data = JSON.stringify({operationId:"mobile-queue-after-turn",text:"Once after the current turn.",mode:"queue"});
  const send = () => f.fetcher(path(peer), {method:"POST",body:data});
  await put("task_started");
  const first = await (await send()).json();
  assert.equal(first.reasonCode,"WAITING_FOR_ACTIVE_TURN");
  assert.equal(first.requestedMode,"queue");
  assert.equal(first.receiptState,"accepted");
  assert.equal(await readFile(f.queue,"utf8").catch(()=>"."),".");
  await f.close();
  await f.start();
  assert.equal((await (await send()).json()).reference,first.reference);
  assert.equal(await readFile(f.queue,"utf8").catch(()=>"."),".");
  await put("task_complete");
  for(let i=0;i<28;i++) {
    if((await readFile(f.queue,"utf8").catch(()=>"")).trim())break;
    await new Promise(r=>setTimeout(r,100));
  }
  const calls=(await readFile(f.queue,"utf8")).trim().split("\n").map(JSON.parse);
  assert.equal(calls.length,1);
  assert.match(calls[0].text,/Once after the current turn/);
  const final=await (await send()).json();
  assert.equal(final.reference,first.reference);
  assert.equal(final.receiptState,"queued");
});

test("ISS-035 retries the owned Codex ticket when the desktop thread goes into the background", async t => {
  const f = await fixture(t);
  const token = "a".repeat(64);
  const tokenFile = join(f.root, "queue-recovery-token");
  const controlFile = join(f.root, "queue-recovery-control.json");
  const requests = [];
  const session = "codex:" + id;
  let ownerState = "idle";
  let allowStart = false;
  const owner = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res,401,{});
    if (req.url === "/status") return response(res,200,{initialized:true});
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const call = JSON.parse(Buffer.concat(chunks));
    requests.push(call);
    if (call.method === "thread/read") return response(res,200,{result:{thread:{id,status:{type:ownerState}}}});
    if (call.method === "thread/queue/add") return response(res,200,{result:{queuedSubmission:{id:"owned-background-ticket"}}});
    if (call.method === "thread/queue/start") {
      if (!allowStart) return response(res,200,{error:{code:"OWNER_NOT_READY"}});
      ownerState = "active";
      return response(res,200,{result:{turn:{id:"started-in-background"}}});
    }
    return response(res,422,{});
  });
  t.after(owner.close);
  await writeFile(tokenFile, token);
  await writeFile(controlFile, JSON.stringify({port:Number(new URL(owner.url).port)}));
  await f.close();
  const binding = { codexNativeDesktop:{sessions:[id],controlFile,tokenFile} };
  await f.start(binding);
  const data = JSON.stringify({operationId:"iss035-original",mode:"queue",text:"Wake the background queue once"});
  const send = () => f.fetcher(path(session),{method:"POST",body:data});
  const first = await (await send()).json();
  assert.equal(first.admissionId,"owned-background-ticket");
  assert.equal(first.receiptState,"queued");
  ownerState = "notLoaded";
  allowStart = true;
  await f.close();
  await f.start(binding);
  assert.equal((await (await send()).json()).reference,first.reference);
  for (let i = 0; i < 38 && ownerState !== "active"; i++) {
    await new Promise(resolve => setTimeout(resolve,80));
  }
  assert.equal(ownerState,"active");
  assert.equal(requests.filter(request => request.method === "thread/queue/add").length,1);
  const starts = requests.filter(request => request.method === "thread/queue/start");
  assert.equal(starts.length,2);
  assert.ok(starts.every(({params}) => params.threadId === id && params.queuedSubmissionId === first.admissionId));
  assert.equal(requests.some(request => ["thread/resume","turn/start"].includes(request.method)),false);
});

for (const mode of ["queue", undefined]) test("Codex native " + (mode ?? "default") +
    " send can be recalled and promoted only before the admitted ticket is consumed", async t => {
  const f = await fixture(t);
  const token = "a".repeat(64);
  const tokenFile = join(f.root, "cancel-native-token");
  const controlFile = join(f.root, "cancel-native-control.json");
  const queueDeletes = [];
  const added = [];
  let foregroundFinished = false;
  const steers = [];
  let rejectSteer = false;
  let deletable = false;
  const session = "codex:" + id;
  const owner = await local(async (req,res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res,401,{});
    if (req.url === "/status") return response(res,200,{initialized:true});
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const {method,params} = JSON.parse(Buffer.concat(chunks));
    if (method === "thread/read") return response(res,200,{result:{thread:{id,status:{type:"active"}}}});
    if (method === "thread/turns/list") return response(res,200,{result:{data:[{id:"current-turn",status:foregroundFinished ? "completed" : "inProgress"}]}});
    if (method === "turn/steer") {
      steers.push(params);
      if (rejectSteer) return response(res,200,{error:{code:"TURN_BUSY"}});
      return response(res,200,{result:{turnId:params.expectedTurnId}});
    }
    if (method === "thread/queue/add") {
      added.push(params);
      return response(res,200,{result:{queuedSubmission:{id:"native-pending-edit"}}});
    }
    if (method === "thread/queue/start") return response(res,200,{error:{code:"TURN_ACTIVE"}});
    if (method === "thread/queue/delete") {
      queueDeletes.push(params);
      return response(res,200,{result:{deleted:deletable}});
    }
    return response(res,422,{});
  });
  t.after(owner.close);
  await writeFile(tokenFile,token);
  await writeFile(controlFile,JSON.stringify({port:Number(new URL(owner.url).port)}));
  await f.close();
  await f.start({codexNativeDesktop:{sessions:[id],controlFile,tokenFile}});
  const post = body => f.fetcher(path(session),{method:"POST",body:JSON.stringify(body)});
  const entry = {operationId:"cancel-native-original",mode,isolated:mode === "queue",text:"Keep the exact editable draft."};
  const accepted = await (await post(entry)).json();
  assert.equal(accepted.queueDisposition,"native_queued");
  assert.equal(accepted.requestedMode, mode);
  const db = new DatabaseSync(join(f.root, "gateway", "operations.sqlite"));
  t.after(() => db.close());
  const restoreLegacy = operationId => {
    if (mode === undefined) db.prepare("UPDATE operations SET queue_disposition=NULL WHERE operation_id=? AND dispatch_mode IS NULL").run(operationId);
  };
  restoreLegacy(entry.operationId);
  const cancel = operationId => post({operationId,queueAction:{operationId:entry.operationId,action:"cancel"}});
  const busy = await cancel("cancel-native-first");
  assert.equal(busy.status,409);
  assert.equal((await busy.json()).code,"QUEUE_ACTION_CONFLICT");
  const status = await (await f.fetcher("/api/operations/"+entry.operationId)).json();
  assert.equal(status.admissionId, accepted.admissionId);
  assert.equal(status.receiptState, "queued");
  deletable = true;
  const cancelled = await cancel("cancel-native-success");
  assert.equal(cancelled.status,200);
  const result = await cancelled.json();
  assert.equal(result.operation.queueDisposition,"cancelled");
  assert.equal(result.operation.text,entry.text);
  assert.equal(result.recalledInput.reference,accepted.reference);
  assert.deepEqual((await (await cancel("cancel-native-success")).json()).recalledInput,result.recalledInput);
  assert.deepEqual(queueDeletes,[{threadId:id,queuedSubmissionId:"native-pending-edit"},{threadId:id,queuedSubmissionId:"native-pending-edit"}]);

  const next = { ...entry, operationId: "promote-native-original" };
  assert.equal((await (await post(next)).json()).queueDisposition, "native_queued");
  restoreLegacy(next.operationId);
  if (mode === undefined) {
    db.prepare("UPDATE operations SET outcome='accepted' WHERE operation_id=?").run(next.operationId);
    const deleteCount = queueDeletes.length;
    for (const [column, value, original] of [
      ["phase", "dispatching", "recorded"], ["admission_id", " ", "native-pending-edit"],
      ["input_id", "consumed-input", null], ["turn_id", "started-turn", null],
      ["coalesced_batch_id", next.operationId, null], ["dispatch_mode", "steer", null],
      ["queue_disposition", "released", null], ["history_visible_at", Date.now(), null],
      ["input_text", "", next.text],
    ]) {
      const update = db.prepare(`UPDATE operations SET ${column}=? WHERE operation_id=?`);
      update.run(value, next.operationId);
      const op = (await (await f.fetcher(path(session,"status"))).json()).pendingOperations.find(item => item.operationId === next.operationId);
      assert.ok(!op?.canPromote, column);
      if (column !== "input_text") assert.ok(!op?.canCancel, column);
      const refused = await post({ operationId: "protect-native-" + column,
        queueAction: { operationId: next.operationId, action: "promote" } });
      assert.equal(refused.status, column === "dispatch_mode" ? 404 : 409, column);
      update.run(original, next.operationId);
    }
    assert.equal(queueDeletes.length, deleteCount);
    assert.equal(steers.length, 0);
  }
  const pending = await (await f.fetcher(path(session,"status"))).json();
  assert.ok(pending.capabilities.includes("cancelQueued"));
  const row = pending.pendingOperations.find(op => op.operationId === next.operationId);
  assert.equal(row.canCancel, true);
  assert.equal(row.canPromote, true);
  const promote = operationId => post({ operationId, queueAction: { operationId: next.operationId, action: "promote" } });
  deletable = false;
  const lost = await promote("native-already-consumed");
  assert.equal(lost.status, 409);
  assert.equal((await lost.json()).code, "QUEUE_ACTION_CONFLICT");
  assert.equal(steers.length, 0);
  deletable = true;
  const promoted = await (await promote("promote-native-success")).json();
  assert.equal(promoted.operation.queueDisposition, "cancelled");
  assert.equal(promoted.promoted.turnId, "current-turn");
  assert.equal(promoted.recalledInput.text, next.text);
  assert.deepEqual((await (await promote("promote-native-success")).json()).promoted, promoted.promoted);
  assert.equal(steers.length, 1);
  assert.equal(steers[0].expectedTurnId, "current-turn");
  assert.ok(steers[0].input[0].text.endsWith(next.text));

  rejectSteer = true;
  const failed = { ...entry, operationId: "native-failed-promotion" };
  assert.equal((await (await post(failed)).json()).queueDisposition, "native_queued");
  const fail = () => post({ operationId: "promote-native-failed", queueAction: { operationId: failed.operationId, action: "promote" } });
  const firstFailure = await fail();
  assert.ok(firstFailure.status >= 400);
  const failure = await firstFailure.json();
  assert.equal(failure.ok, false);
  assert.equal(failure.operation.queueDisposition, "cancelled");
  assert.equal(failure.recalledInput.text, failed.text);
  assert.deepEqual(failure.recalledInput.attachmentIds, []);
  assert.equal(failure.code, failure.promotionError.code);
  const retry = await fail();
  assert.equal(retry.status, firstFailure.status);
  assert.deepEqual((await retry.json()).recalledInput, failure.recalledInput);
  assert.equal(steers.length, 2);

  // The owner can still report an active thread after its foreground turn ends.
  const additionsBefore = added.length;
  const pendingText = {operationId:"wait-foreground", mode:"queue", text:"Handle the singleton after this turn."};
  const waiting = await (await post(pendingText)).json();
  assert.equal(waiting.waitReason, "WAITING_FOR_ACTIVE_TURN");
  assert.equal(added.length, additionsBefore);
  await appendFile(f.codexLog, jsonl([{type:"event_msg", timestamp:at(28), payload:{type:"task_complete", turn_id:"current-turn"}}]));
  foregroundFinished = true;
  for (let i = 0; i < 50 && added.length === additionsBefore; i++) await new Promise(resolve => setTimeout(resolve, 100));
  assert.equal(added.length, additionsBefore + 1);
  assert.equal(added.at(-1).clientUserMessageId, pendingText.operationId);
  assert.ok(added.at(-1).input[0].text.endsWith("\n" + pendingText.text));
});
