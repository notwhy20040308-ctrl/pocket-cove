import { strict as assert } from "node:assert";
import { appendFile, mkdir, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { fixtureDirectory, id, agId, at, path, jsonl, response, local, fixture, subscribe } from "./fixture.mjs";

test("ISS-319 Antigravity keeps an applied send visible while native planner text streams", { timeout: 15000 }, async (t) => {
  const root = await fixtureDirectory("ag-stream-");
  const connectionFile = join(root, "hub.json");
  let content = "开始读回 ";
  let complete = false;
  let nativeEnded = false;
  let trajectoryReads = 0;
  const steers = [];
  const nativeTurn = "execution-fixture-active";
  const native = await local(async (req, res) => {
    if (req.headers["x-codeium-csrf-token"] !== "fixture") return response(res, 401, {});
    if (req.url.endsWith("/GetAllCascadeTrajectories")) {
      return response(res, 200, { trajectorySummaries: {
        [agId]: { status: nativeEnded ? "CASCADE_RUN_STATUS_IDLE" : "CASCADE_RUN_STATUS_RUNNING", stepCount: 12 },
      } });
    }
    if (req.url.endsWith("/GetCascadeTrajectorySteps")) {
      trajectoryReads++;
      const chunks = [];
      for await (const piece of req) chunks.push(piece);
      const input = JSON.parse(Buffer.concat(chunks));
      assert.equal(input.cascadeId, agId);
      assert([0, 4].includes(input.stepOffset));
      return response(res, 200, { steps: [
        ...Array.from({ length: 4 - input.stepOffset }, () => ({ type: "CORTEX_STEP_TYPE_GENERIC",
          status: "CORTEX_STEP_STATUS_DONE" })),
        { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_RUNNING",
          metadata: { createdAt: at(15), executionId: "execution-fixture-old" }, plannerResponse: { response: "上一轮" } },
        { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE",
          status: complete ? "CORTEX_STEP_STATUS_DONE" : "CORTEX_STEP_STATUS_GENERATING",
          metadata: { createdAt: at(16), executionId: nativeTurn },
          plannerResponse: { response: content, thinking: "内部思考" } },
        ...Array.from({ length: 6 }, () => ({ type: "CORTEX_STEP_TYPE_GENERIC",
          status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId: nativeTurn } })),
      ] });
    }
    if (req.url.endsWith("/SendUserCascadeMessage")) {
      const chunks = [];
      for await (const piece of req) chunks.push(piece);
      steers.push(JSON.parse(Buffer.concat(chunks)));
      return response(res, 200, {});
    }
    response(res, 404, {});
  });
  t.after(native.close);
  await writeFile(connectionFile, JSON.stringify({ httpPort: Number(new URL(native.url).port), csrfToken: "fixture", lsVersion: "2.34.0" }));
  const f = await fixture(t, { antigravityAgentApi: { connectionFile, sessions: [agId] } });
  const session = "antigravity:" + agId;
  const staleActivity = new DatabaseSync(join(f.root, "conversation_summaries.db"));
  staleActivity.exec("CREATE TABLE conversation_summaries(conversation_id TEXT,title TEXT,status TEXT,step_count INTEGER,not_fully_idle INTEGER)");
  staleActivity.prepare("INSERT INTO conversation_summaries VALUES(?,?,?,?,?)").run(agId,"Stale predecessor","CASCADE_RUN_STATUS_IDLE",11,1);
  t.after(()=>staleActivity.close());
  // Load the cold directory first, as Android does before it reads chat history.
  const routes = ["/api/runtime/v1/sessions?agent=antigravity", "/api/agents/sessions?agent=antigravity"];
  const listViews = await Promise.all(routes.map(async route => {
    const response = await f.fetcher(route);
    assert.equal(response.status, 200);
    return (await response.json()).sessions.find(item => item.id === session);
  }));
  assert.equal(trajectoryReads, 1, "concurrent directories share one native execution read");
  const firstPage = await (await f.fetcher(path(session))).json();
  const status = await (await f.fetcher(path(session, "status"))).json();
  for (const view of [...listViews, firstPage.session, status]) {
    assert.equal(view.status, "running");
    assert.equal(view.currentTurnId, nativeTurn);
    assert.deepEqual(view.sendModes.immediate,
      { wireMode: "steer", supported: true, available: true, expectedTurnId: nativeTurn });
  }
  const stale = await f.fetcher(path(session), {
    method: "POST",
    body: JSON.stringify({ operationId: "iss015-stale-turn", mode: "steer",
      expectedTurnId: "execution-fixture-old", text: "This must stay out of the new round" }),
  });
  assert.equal(stale.status, 409);
  assert.equal((await stale.json()).error, "TURN_CHANGED");
  const upload = await f.fetcher("/api/attachments", { method: "POST", body: "checklist",
    headers: { "content-type": "application/pdf", "x-attachment-name": "checklist.pdf", "x-attachment-session": session } });
  assert.equal(upload.status, 201);
  const { attachment } = await upload.json();
  const pic = await f.fetcher("/api/attachments", { method: "POST", body: Buffer.from("iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", "base64"),
    headers: { "content-type": "image/png", "x-attachment-name": "preview.png", "x-attachment-session": session } });
  assert.equal(pic.status, 201);
  const picture = (await pic.json()).attachment;
  const followUp = { operationId: "active-agy-attachment", mode: "steer", expectedTurnId: nativeTurn,
    text: "Follow this checklist", attachments: [attachment.id, picture.id] };
  let reference;
  for (let retry = 0; retry < 2; retry++) {
    const sent = await f.fetcher(path(session), { method: "POST", body: JSON.stringify(followUp) });
    assert.equal(sent.status, 202);
    const receipt = await sent.json();
    assert.equal(receipt.operationId, followUp.operationId);
    assert.equal(receipt.receiptState, "applied");
    assert.equal(receipt.turnId, nativeTurn);
    reference ??= receipt.reference;
    assert.equal(receipt.reference, reference);
  }
  const afterReceipt = performance.now();
  const pendingPage = await (await f.fetcher(path(session))).json();
  const readMs = Math.round(performance.now() - afterReceipt);
  assert(!pendingPage.messages.some(message => message.text === followUp.text));
  const pending = pendingPage.pendingOperations.find(item => item.operationId === followUp.operationId);
  assert(pending, "applied input must survive history reload before native export");
  assert.deepEqual([pending.receiptState, pending.requestedMode, pending.reference, pending.text, pending.canCancel],
    ["applied", "steer", reference, followUp.text, false]);
  assert.deepEqual(pending.attachments.map(item => item.id), followUp.attachments);
  assert(pending.attachments.every(item => !item.localPath));
  const reopened = await (await f.fetcher(path(session) + "?limit=1")).json();
  assert.deepEqual(reopened.pendingOperations.find(item => item.operationId === followUp.operationId), pending);
  const statusWhilePending = await (await f.fetcher(path(session, "status"))).json();
  assert.deepEqual(statusWhilePending.pendingOperations.find(item => item.operationId === followUp.operationId), pending);
  const otherSession = await (await f.fetcher(path("codex:" + id))).json();
  assert(!otherSession.pendingOperations.some(item => item.operationId === followUp.operationId));
  t.diagnostic("Applied before transcript: GET " + readMs + " ms, native rows 0, pending rows 1");
  assert.equal(steers.length, 1);
  assert.equal(steers[0].cascadeId, agId);
  assert.equal(steers[0].deliveryStrategy, "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
  assert.match(steers[0].items[0].text, /Follow this checklist\n附件\nchecklist\.pdf /);
  assert.doesNotMatch(steers[0].items[0].text, /preview\.png/);
  assert.deepEqual(steers[0].media, [{ mimeType: "image/png", inlineData: "iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", displayName: "preview.png" }]);
  const sse = await subscribe(f.fetcher, path(session,"stream"), firstPage.latestEventId);
  t.after(sse.close);
  const first = (await sse.next("message")).data;
  assert.deepEqual({ id: first.id, text: first.text, status: first.status },
    { id: "ag-5", text: "开始读回 ", status: "streaming" });
  assert(!(await readFile(f.agLog, "utf8")).includes(first.text));
  content += "这段正文。";
  const delta = (await sse.next("delta")).data;
  assert.equal(delta.id, first.id);
  assert.equal(delta.append, "这段正文。");
  complete = true;
  staleActivity.prepare("UPDATE conversation_summaries SET not_fully_idle=0 WHERE conversation_id=?").run(agId);
  await appendFile(f.agLog, jsonl([{step_index:5,type:"PLANNER_RESPONSE",status:"DONE",source:"MODEL",content,created_at:at(16)}]));
  const final = (await sse.next("message")).data;
  assert.equal(final.id, first.id);
  assert.equal(final.text, content);
  assert.equal(final.status, "final");
  const whileRunning = await (await f.fetcher(path(session, "status"))).json();
  assert.equal(whileRunning.status, "running");
  assert.equal(whileRunning.currentTurnId, nativeTurn);
  const endedAt = performance.now();
  nativeEnded = true;
  const terminal = await sse.next("status");
  assert.equal(terminal.data.status, "idle");
  assert.equal(terminal.data.currentTurnId, null);
  const terminalBudgetMs = process.platform === "win32" && process.env.CI ? 2500 : 1200;
  assert(terminal.received - endedAt < terminalBudgetMs, `terminal latency ${Math.round(terminal.received - endedAt)}ms exceeded ${terminalBudgetMs}ms`);
  t.diagnostic("Antigravity terminal ms: " + Math.round(terminal.received - endedAt));
  await appendFile(f.agLog, jsonl([{ step_index: 12, type: "USER_INPUT", status: "DONE", source: "USER_EXPLICIT",
    content: steers[0].items[0].text, created_at: at(17) }]));
  const nativeUser = (await sse.next("message")).data;
  assert.deepEqual([nativeUser.role, nativeUser.reference, nativeUser.text], ["user", reference, followUp.text]);
  const archive = await (await f.fetcher(path(session))).json();
  assert(!archive.pendingOperations.some(item => item.operationId === followUp.operationId));
  const saved = archive.messages.find(message => message.text === followUp.text);
  assert.equal(archive.messages.filter(message => message.reference === reference).length, 1);
  assert.equal(saved.id, nativeUser.id);
  assert.deepEqual(saved?.attachments.map(item => item.id), [attachment.id, picture.id]);
  assert.equal(archive.session.status, "idle");
  assert.equal(archive.session.currentTurnId, null);
  assert.deepEqual(archive.session.sendModes.immediate, { wireMode: "steer", supported: true, available: true, target: "new_turn" });
  assert.equal(archive.messages.filter((item) => item.id === first.id).length, 1);
  await appendFile(f.agLog, jsonl([{ step_index: 13, type: "PLANNER_RESPONSE", status: "DONE", source: "MODEL",
    content: "Later native reply", created_at: at(18) }]));
  sse.close();
  await f.close();
  await f.start({ antigravityAgentApi: { connectionFile, sessions: [agId] } });
  const narrow = await (await f.fetcher(path(session) + "?limit=1")).json();
  assert.equal(narrow.messages[0].text, "Later native reply");
  assert(!narrow.pendingOperations.some(item => item.operationId === followUp.operationId));
});

for (const initiallyObserved of [false, true]) test("Antigravity SSE uses transcript terminal when native observation " +
  (initiallyObserved ? "expires after a failed read" : "was never established"), { timeout: 7000 }, async t => {
  const location = await fixtureDirectory("agy-unobserved-stream-");
  const connectionFile = join(location, "owner.json");
  const runningId = "verified-local-turn";
  let offline = false;
  const native = await local((req, res) => {
    if (!initiallyObserved) return response(res, 200, { trajectorySummaries: {} });
    if (offline) return response(res, 503, {});
    if (req.url.endsWith("GetAllCascadeTrajectories")) return response(res, 200, { trajectorySummaries: {
      [agId]: { status: "CASCADE_RUN_STATUS_RUNNING", stepCount: 14 },
    } });
    if (req.url.endsWith("GetCascadeTrajectorySteps")) return response(res, 200, { steps: [{
      type: "CORTEX_STEP_TYPE_USER_INPUT", metadata: { executionId: runningId },
    }] });
    return response(res, 404, {});
  });
  t.after(native.close);
  await writeFile(connectionFile, JSON.stringify({ httpPort: Number(new URL(native.url).port), csrfToken: "fixture", lsVersion: "fixture" }));
  const f = await fixture(t, { antigravityAgentApi: { connectionFile, sessions: [agId] } });
  const session = "antigravity:" + agId;
  await appendFile(f.agLog, jsonl([
    { step_index: 13, source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE", content: "Review this change" },
    { step_index: 14, source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE", content: "", tool_calls: [{ name: "view_file" }] },
  ]));
  const page = await (await f.fetcher(path(session))).json();
  assert.equal(page.session.status, "running");
  const sse = await subscribe(f.fetcher, path(session, "stream"), page.latestEventId);
  t.after(sse.close);
  const active = (await sse.next("status")).data;
  assert.equal(active.status, "running");
  assert.equal(active.currentTurnId, initiallyObserved ? runningId : null);
  if (initiallyObserved) {
    // Wait for the observer poll as well as the initial read to acquire the native turn.
    for (let i = 0; i < 3; i++) await new Promise(resolve => setTimeout(resolve, 100));
    offline = true;
  }
  const terminal = "Review completed without a live IDE.";
  await appendFile(f.agLog, jsonl([
    { step_index: 15, source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE", content: terminal, tool_calls: [] },
  ]));
  assert.equal((await sse.next("message")).data.text, terminal);
  const start = performance.now();
  let final;
  do { final = (await sse.next("status")).data; } while (final.status !== "idle");
  assert.equal(final.currentTurnId, null);
  assert(performance.now() - start < 2500);
  const details = await (await f.fetcher(path(session, "status"))).json();
  const directory = await (await f.fetcher("/api/agents/sessions?agent=antigravity")).json();
  assert.equal(details.status, "idle");
  assert.equal(directory.sessions.find(row => row.id === session).status, "idle");
});

for (const { title, delayed, reconnect, following = 0, truncated, transientFailure, replies = 1, restart,
  diskUnavailable, missingExport, terminalKind } of [
  {title:"flushes the full native reply before idle when the transcript is still missing it"},
  {title:"ISS-320 holds completion while the native final text is delayed",delayed:true},
  {title:"ISS-320 keeps the native turn active across reconnect before final text",delayed:true,reconnect:true},
  {title:"recovers the streamed reply after more than eight tool steps",following:12},
  {title:"keeps the native terminal body when a truncated transcript lands afterward",truncated:"after"},
  {title:"replaces a truncated transcript when the native terminal body arrives",truncated:"before"},
  {title:"ISS-320 retries the native terminal read after a transient 503",transientFailure:true},
  {title:"ISS-320 completes an explicitly empty native reply without waiting for text",terminalKind:"empty"},
  {title:"ISS-320 ends an interrupted native turn with no final text",terminalKind:"interrupted"},
  {title:"ISS-320 allows a verified background-only foreground finish",terminalKind:"background"},
  {title:"ISS-320 publishes a native error with no reply and keeps that state on a new snapshot",terminalKind:"error"},
  {title:"repairs all seventeen streamed replies and keeps the first through a later compact record",following:12,replies:17,truncated:"after"},
  {title:"replays repaired history from an old compact cursor after the gateway restarts",truncated:"before",restart:true},
  {title:"keeps the final reply in history and SSE across a restart before any transcript export",missingExport:true,replies:2},
  {title:"keeps completed replies in memory when the repair store cannot be opened",truncated:"after",diskUnavailable:true},
]) test("Antigravity " + title, {timeout:15000}, async t => {
  const f = await fixture(t);
  const turn = "terminal-before-export";
  const session = "antigravity:" + agId;
  const prefix = "甲".repeat(1217) + "绑定给";
  const full = prefix + "乙".repeat(293);
  assert.equal(prefix.length, 1220);
  assert.equal(full.length, 1513);
  const stepIndex = 14;
  let finished = false;
  let visibleReplies = 1;
  let terminalReads = 0;
  let postErrorSends = 0;
  const replyIndex = index => stepIndex + 10 * index;
  const stepCount = () => replyIndex(visibleReplies - 1) + 1 + (finished ? following : 0);
  const delayNative = Promise.withResolvers();
  const native = await local(async (req, res) => {
    if (req.headers["x-codeium-csrf-token"] !== "terminal-test") return response(res, 401, {});
    if (req.url.endsWith("/GetAllCascadeTrajectories")) {
      return response(res, 200, {trajectorySummaries:{
        [agId]:{status:finished && terminalKind !== "background" ? "CASCADE_RUN_STATUS_IDLE" : "CASCADE_RUN_STATUS_RUNNING",stepCount:stepCount()},
      }});
    }
    if (req.url.endsWith("/GetCascadeTrajectorySteps")) {
      const parts = [];
      for await (const part of req) parts.push(part);
      const {stepOffset,limit} = JSON.parse(Buffer.concat(parts));
      if (finished && delayed) await delayNative.promise;
      if (finished && ++terminalReads === 1 && transientFailure) return response(res, 503, {});
      const steps = Array.from({length:stepCount()}, () => ({type:"CORTEX_STEP_TYPE_GENERIC",metadata:{executionId:turn}}));
      steps[13] = {type:"CORTEX_STEP_TYPE_USER_INPUT",status:"CORTEX_STEP_STATUS_DONE",metadata:{executionId:turn}};
      for (let index = 0; index < visibleReplies; index++) {
        const step = replyIndex(index);
        steps[step] = {type:"CORTEX_STEP_TYPE_PLANNER_RESPONSE",
          status:finished ? "CORTEX_STEP_STATUS_DONE" : "CORTEX_STEP_STATUS_GENERATING",
          metadata:{executionId:turn,createdAt:at(step + 1)},plannerResponse:{response:finished ? full : prefix}};
      }
      if (finished && terminalKind === "empty") steps[stepIndex].plannerResponse.response = "";
      if (finished && terminalKind === "interrupted") {
        steps[stepIndex] = {type:"CORTEX_STEP_TYPE_GENERIC",status:"CORTEX_STEP_STATUS_CANCELED",metadata:{executionId:turn}};
      }
      if (finished && terminalKind === "background") {
        steps[stepIndex] = {type:"CORTEX_STEP_TYPE_INVOKE_SUBAGENT",status:"CORTEX_STEP_STATUS_DONE",
          metadata:{executionId:turn,createdAt:at(15)}};
      }
      if (finished && terminalKind === "error") {
        steps[stepIndex] = {type:"CORTEX_STEP_TYPE_ERROR_MESSAGE",status:"CORTEX_STEP_STATUS_DONE",
          metadata:{executionId:turn},errorMessage:{error:{userErrorMessage:"Synthetic native error"}}};
      }
      return response(res, 200, {steps:steps.slice(stepOffset, limit ? stepOffset+limit : undefined)});
    }
    if (terminalKind === "error" && req.url.endsWith("/SendUserCascadeMessage")) {
      for await (const _ of req) {}
      postErrorSends++;
      return response(res,200,{});
    }
    return response(res, 404, {});
  });
  t.after(() => { delayNative.resolve(); return native.close(); });
  const connectionFile = join(f.root, "terminal-hub.json");
  await writeFile(connectionFile, JSON.stringify({httpPort:Number(new URL(native.url).port),
    csrfToken:"terminal-test",lsVersion:"2.34.0"}));
  let backgroundActivity;
  if (terminalKind === "background") {
    backgroundActivity = new DatabaseSync(join(f.root, "conversation_summaries.db"));
    backgroundActivity.exec("CREATE TABLE conversation_summaries(conversation_id TEXT,title TEXT,status TEXT,step_count INTEGER,not_fully_idle INTEGER)");
    backgroundActivity.prepare("INSERT INTO conversation_summaries VALUES(?,?,?,?,?)")
      .run(agId, "Background test", "CASCADE_RUN_STATUS_RUNNING", stepCount(), 0);
    t.after(() => backgroundActivity.close());
  }
  await f.close();
  await f.start({antigravityAgentApi:{connectionFile,sessions:[agId]}});
  if (diskUnavailable) await mkdir(join(f.root,"gateway","antigravity-reply-repairs.sqlite"));
  const getPage = () => f.fetcher(path(session)).then(r => r.json());
  const initial = await getPage();
  assert.equal(initial.session.currentTurnId, turn);
  let sse = await subscribe(f.fetcher, path(session, "stream"), initial.latestEventId);
  t.after(() => sse.close());
  const readUntil = async predicate => {
    for (;;) {
      const frame = await sse.next();
      if (predicate(frame)) return frame;
    }
  };
  try {
    await readUntil(frame => frame.event === "status" && frame.data.status === "running");
    const draft = await readUntil(frame => frame.event === "message" && frame.data.id === "ag-14");
    assert.equal(draft.data.status, "streaming");
    assert.equal(draft.data.text, prefix);
    for (let index = 1; index < replies; index++) {
      visibleReplies++;
      const next = await readUntil(frame => frame.event === "message" && frame.data.id === "ag-" + replyIndex(index));
      assert.equal(next.data.status, "streaming");
    }
    const fileRecord = {step_index:stepIndex,type:"PLANNER_RESPONSE",status:"DONE",source:"MODEL",content:full,created_at:at(15)};
    const compact = {...fileRecord,content:prefix+"<truncated 879 bytes>",truncated_fields:["content"]};
    let compactCursor;
    if (truncated === "before") {
      await appendFile(f.agLog, jsonl([compact]));
      const pending = await readUntil(frame => frame.event === "message" && frame.id && frame.data.id === draft.data.id);
      assert.equal(pending.data.text, compact.content);
      compactCursor = pending.id;
    }
    finished = true;
    const hubIdleAt = performance.now();
    const idleFrame = frame => frame.event === "status" && frame.data.status === "idle";
    if (terminalKind) {
      backgroundActivity?.prepare("UPDATE conversation_summaries SET status=?,not_fully_idle=1 WHERE conversation_id=?")
        .run("CASCADE_RUN_STATUS_IDLE", agId);
      const expected = terminalKind === "error" ? "error" : "idle";
      const terminal = await readUntil(frame => {
        assert.ok(frame.event !== "message" || frame.data.status !== "final", "no final body can be fabricated");
        return frame.event === "status" && frame.data.status === expected;
      });
      assert.equal(terminal.data.currentTurnId, null);
      if (terminalKind === "background") assert.equal(terminal.data.extensions.backgroundActive, true);
      assert(terminal.received - hubIdleAt < 1200, "an explicit native terminal should not wait for missing text");
      await new Promise(resolve => setTimeout(resolve, 270));
      const snapshot = (await getPage()).session;
      assert.equal(snapshot.status, expected);
      if (terminalKind === "error") {
        const immediate = { wireMode:"steer", supported:true, available:true, target:"new_turn" };
        assert.deepEqual(terminal.data.sendModes.immediate, immediate);
        assert.deepEqual(snapshot.sendModes.immediate, immediate);
        assert.deepEqual((await (await f.fetcher(path(session,"status"))).json()).sendModes.immediate, immediate);
        const request = { method:"POST", body:JSON.stringify({mode:"steer",operationId:"ag-immediate-after-native-error",text:"QA after error"}) };
        const response = await f.fetcher(path(session),request);
        assert.equal(response.status,202,JSON.stringify(await response.clone().json()));
        assert.equal((await f.fetcher(path(session),request)).status,202);
        assert.equal(postErrorSends,1);
      }
      return;
    }
    if (delayed) {
      if (reconnect) {
        sse.close();
        sse = await subscribe(f.fetcher, path(session, "stream"), initial.latestEventId);
      }
      setTimeout(() => delayNative.resolve(), reconnect ? 600 : 3230).unref();
    }
    const final = await readUntil(frame => {
      assert.ok(!idleFrame(frame), "the final text must precede idle (" + Math.round(frame.received - hubIdleAt) + " ms after Hub idle)");
      return frame.event === "message" && frame.data.id === draft.data.id && frame.data.status === "final";
    });
    assert.equal(final.data.text, full);
    if (!compactCursor) assert.equal(final.id, undefined);
    for (let index = 1; index < replies; index++) {
      const next = await readUntil(frame => frame.event === "message" && frame.data.id === "ag-" + replyIndex(index));
      assert.equal(next.data.status, "final");
      assert.equal(next.data.text, full);
    }
    const idle = await readUntil(idleFrame);
    assert.equal(idle.data.currentTurnId, null);
    if (delayed || transientFailure) {
      t.diagnostic("Hub idle→SSE final " + Math.round(final.received - hubIdleAt) +
        " ms; SSE final→idle " + Math.round(idle.received - final.received) + " ms");
    }
    if (transientFailure) assert.ok(terminalReads >= 2);
    assert.ok(!(await readFile(f.agLog,"utf8")).includes(full));
    if (missingExport) {
      const latest = await f.fetcher(path(session)+"?limit=1").then(r => r.json());
      assert.deepEqual(latest.messages.map(row => [row.id,row.text]), [["ag-" + replyIndex(1),full]]);
      assert.ok(latest.nextBefore);
      const previous = await f.fetcher(path(session)+"?limit=1&before="+encodeURIComponent(latest.nextBefore)).then(r => r.json());
      assert.deepEqual(previous.messages.map(row => [row.id,row.text]), [[draft.data.id,full]]);
      const older = await f.fetcher(path(session)+"?limit=1&before="+encodeURIComponent(previous.nextBefore)).then(r => r.json());
      assert.ok(older.messages.length === 1 && older.messages[0].id !== draft.data.id);
      sse.close();
      await f.close();
      await f.start({antigravityAgentApi:{connectionFile,sessions:[agId]}});
      assert.equal((await getPage()).messages.find(row => row.id === draft.data.id).text, full);
      sse = await subscribe(f.fetcher, path(session, "stream"), initial.latestEventId);
      const replayed = await readUntil(frame => frame.event === "message" && frame.data.id === draft.data.id);
      assert.equal(replayed.data.text, full);
      assert.equal(replayed.id, undefined);
    }
    if (truncated === "after") {
      await appendFile(f.agLog, jsonl([compact]));
      const cursorFrame = await readUntil(frame => frame.event === "message" && frame.id && frame.data.id === draft.data.id);
      assert.equal(cursorFrame.data.text, full);
    }
    if (truncated) {
      const history = (await getPage()).messages.find(row => row.id === draft.data.id);
      assert.equal(history.text, full, "the idle history read must not restore a truncated draft");
      if (restart) {
        sse.close();
        await f.close();
        await f.start({antigravityAgentApi:{connectionFile,sessions:[agId]}});
        const restored = (await getPage()).messages.find(row => row.id === draft.data.id);
        assert.equal(restored.text, full);
        sse = await subscribe(f.fetcher, path(session, "stream"), compactCursor);
        const recovered = await readUntil(frame => frame.event === "message" && frame.data.id === draft.data.id);
        assert.ok(recovered.id);
        assert.equal(recovered.data.text, full);
        return;
      }
      await writeFile(join(f.agLog, "..", "transcript_full.jsonl"), jsonl([fileRecord]));
    } else await appendFile(f.agLog, jsonl([fileRecord]));
    if (!compactCursor) {
      const persisted = await readUntil(frame => frame.event === "message" && frame.data.id === draft.data.id);
      assert.ok(persisted.id, "the native reply must not consume the file cursor");
      assert.equal(persisted.data.text, full);
    }
    const exported = (await getPage()).messages.filter(row => row.id === draft.data.id);
    assert.equal(exported.length, 1);
    assert.equal(exported[0].text, full);
  } finally { sse.close(); }
});
