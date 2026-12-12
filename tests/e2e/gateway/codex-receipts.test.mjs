import { strict as assert } from "node:assert";
import { appendFile, readFile, unlink, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { HttpError } from "../../../gateway/shared/common.mjs";
import { operations } from "../../../gateway/storage/operations.mjs";
import { fixtureDirectory, id, at, path, row, jsonl, response, local, fixture, subscribe } from "./fixture.mjs";

test("history and live native echoes recover the phone operation ID after a lost POST response", { timeout: 12000 }, async t => {
  const f = await fixture(t);
  const session = "codex:" + id;
  const ledger = operations(join(f.root, "gateway", "operations.sqlite"));
  t.after(() => ledger.close());
  const opId = "phone-request-unique", text = "same body";
  const receipt = await ledger.send(session, opId, text, async () => {}, async () => ({ ticket: "native-1" }));
  const history = async () => (await f.fetcher(path(session))).json();
  const stream = await subscribe(f.fetcher, path(session, "stream"), (await history()).latestEventId);
  t.after(stream.close);
  await appendFile(f.codexLog, jsonl([
    row("user", "【AgentPocket " + receipt.reference + "】\n" + text, "with-ref", 45),
    row("user", text, "without-ref", 46),
  ]));
  const nativeEcho = (await stream.next("message")).data;
  assert.equal(nativeEcho.operationId, opId);
  const page = await history();
  assert.equal(page.messages.find(m => m.id === "with-ref").operationId, opId);
  assert.equal(page.messages.find(m => m.id === "without-ref").operationId, undefined);
});

test("Codex sends accepted progress notices once across separate polls, history and SSE replay", { timeout: 12000 }, async (t) => {
  const f = await fixture(t);
  const session = "codex:" + id;
  const noticeText = "已定位到网关进程，正在回读。\n下一步核对中继。";
  const call = (name, callId, args, time, custom = false) => ({
    type: "response_item", timestamp: at(time), payload: {
      type: custom ? "custom_tool_call" : "function_call", name, call_id: callId,
      [custom ? "input" : "arguments"]: args,
    },
  });
  const receipt = (callId, accepted, time) => ({ type: "response_item", timestamp: at(time), payload: {
    type: "function_call_output", call_id: callId, output: JSON.stringify({ accepted }),
  } });
  const history = async () => (await f.fetcher(path(session))).json();
  const cursor = (await history()).latestEventId;
  const stream = await subscribe(f.fetcher, path(session, "stream"), cursor);
  t.after(stream.close);
  const execId = "call-exec";
  await appendFile(f.codexLog, jsonl([
    call("send_message_to_user_async", "call-notice", JSON.stringify({ message: noticeText }), 28),
    call("exec", execId, 'await tools.exec_command({cmd: "python probe.py --secret fixture-secret"})', 29, true),
  ]));
  const title = await stream.next("activity");
  assert.equal(title.data.items[0].id, execId);
  assert.equal(title.data.items[0].title, "运行 Python 脚本");
  assert.equal((await history()).messages.some((msg) => msg.kind === "notice"), false);
  await appendFile(f.codexLog, jsonl([
    call("send_message_to_user_async", "call-rejected", JSON.stringify({ message: "rejected notice" }), 30),
    receipt("call-rejected", false, 31),
    call("ordinary_tool", "call-other", JSON.stringify({ message: "internal tool body" }), 32),
    receipt("call-other", true, 33),
    receipt("call-notice", true, 34),
    row("assistant", "最终回复", "m34", 35),
  ]));
  const live = await stream.next("message");
  assert.deepEqual(live.data, {
    id: "codex-notice-call-notice", role: "assistant", text: noticeText,
    status: "final", createdAt: at(34), kind: "notice",
  });
  assert.equal((await stream.next("message")).data.id, "m34");
  const page = await history();
  assert.deepEqual(page.messages.filter((msg) => msg.kind === "notice"), [live.data]);
  assert.equal(page.messages.some((msg) => /rejected notice|internal tool body/.test(msg.text)), false);
  const trace = async (id) => (await f.fetcher(path(session) + "?view=tools&messageId=" + encodeURIComponent(id))).json();
  const completion = time => ({type:"event_msg", timestamp:at(time), payload:{type:"task_complete"}});
  const openTrace = await trace(live.data.id);
  assert.equal(openTrace.availability, "partial");
  assert.ok(openTrace.tools.some((item) => item.title === "运行 Python 脚本"));
  await appendFile(f.codexLog, jsonl([completion(35)]));
  const fromNotice = await trace(live.data.id);
  assert.equal(fromNotice.availability, "recorded");
  assert.ok(fromNotice.tools.some((item) => item.title === "运行 Python 脚本"));
  assert.deepEqual(fromNotice.tools, (await trace("m34")).tools);
  for (const id of ["codex-notice-call-rejected", "codex-notice-call-other"]) {
    assert.equal((await trace(id)).availability, "unavailable");
  }
  await appendFile(f.codexLog, jsonl([row("user", "下一轮", "next-user", 36),
    row("assistant", "直接回复", "no-tools", 37), completion(38)]));
  const noTools = await trace("no-tools");
  assert.equal(noTools.availability, "recorded");
  assert.deepEqual(noTools.tools, []);
  const continued = await subscribe(f.fetcher, path(session, "stream"), live.id);
  t.after(continued.close);
  assert.equal((await continued.next("message")).data.id, "m34");
  const replay = await subscribe(f.fetcher, path(session, "stream"), cursor);
  t.after(replay.close);
  assert.deepEqual(await replay.next("message").then(({ id, data }) => ({ id, data })), {
    id: live.id, data: live.data,
  });
});

test("Codex mobile send keeps one dispatch and reflects the original desktop reply after restart", async (t) => {
  const f=await fixture(t);
  const text="-message with & cmd-looking input\nplus a newline";
  const name="codex:"+id;
  const results=await Promise.all(Array.from({length:10},()=>f.send(name,text,"mobile-op")));
  assert(results.every((r)=>r.status===202));
  const replies=await Promise.all(results.map((r)=>r.json()));
  assert(replies.every((value)=>value.messageId===replies[0].messageId && value.ticket==="fixture-queued"));
  assert.equal((await f.send(name,"different text","mobile-op")).status,409);
  await f.close();
  await f.start();
  const { nextObservationAt: firstCheckAt, ...firstReceipt } = replies[0];
  const { nextObservationAt: nextCheckAt, ...replayed } = await (await f.send(name,text,"mobile-op")).json();
  assert.deepEqual(replayed, firstReceipt);
  assert(Date.parse(nextCheckAt) >= Date.parse(firstCheckAt));
  const taps=(await readFile(f.queue,"utf8")).trim().split("\n").map(JSON.parse);
  const wireText=`【AgentPocket ${replies[0].reference}】\n${text}`;
  assert.deepEqual(taps,[{id,text:wireText}]);
  const user=row("user",wireText+"\n","fixture-queued",30);
  const complete=(turnId,result)=>({type:"event_msg",timestamp:at(31),
    payload:{type:"task_complete",turn_id:turnId,last_agent_message:result}});
  user.payload.internal_chat_message_metadata_passthrough={turn_id:"desktop-mobile"};
  await appendFile(f.codexLog,jsonl([user,complete("another-turn","Different reply")]));
  const receipt=async()=> (await f.fetcher("/api/operations/mobile-op")).json();
  for(let i=0;i<35 && (await receipt()).receiptState!=="applied";i++){
    await new Promise((resolve)=>setTimeout(resolve,80));
  }
  assert.equal((await receipt()).receiptState,"applied");
  const recent=await (await f.fetcher(path(name)+"?limit=1")).json();
  assert.equal(recent.messages[0].text,text+"\n");
  assert.equal(recent.messages[0].reference,replies[0].reference);
  assert(!recent.pendingOperations.some(item => item.operationId === "mobile-op"));
  await appendFile(f.codexLog,jsonl([complete("desktop-mobile","The original desktop reply")]));
  for(let i=0;i<55 && (await receipt()).receiptState!=="completed";i++){
    await new Promise((resolve)=>setTimeout(resolve,80));
  }
  assert.equal((await receipt()).receiptState,"completed");
  assert.equal((await receipt()).result,"The original desktop reply");
  assert.equal((await readFile(f.queue,"utf8")).trim().split("\n").length,1);
});

test("Codex discovers a desktop owner during operation and falls back without repeating a submission", { timeout: 20000 }, async (t) => {
  const f = await fixture(t);
  const file = join(f.root, "desktop.json");
  const tokenFile = join(f.root, "native.auth");
  const token = "a".repeat(64);
  const enqueued = [];
  let dropReceipt = false;
  const owner = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return res.writeHead(401).end();
    if (req.url === "/status") return response(res, 200, { initialized: true });
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const rpc = JSON.parse(Buffer.concat(chunks));
    let result = {};
    if (rpc.method === "thread/read") {
      result.thread = { id, model: "fixture", status: { type: "idle" } };
    } else if (rpc.method === "thread/queue/add") {
      enqueued.push(rpc.params.clientUserMessageId);
      if (dropReceipt) return res.destroy();
      result.queuedSubmission = { id: "desktop-" + enqueued.length };
    }
    response(res, 200, { result });
  });
  t.after(owner.close);
  await writeFile(tokenFile, token);
  await f.close();
  await f.start({
    codexNativeDesktop: { controlFile: file, tokenFile, sessions: [id] },
  });
  const session = "codex:" + id;
  const send = (operationId, text) => f.fetcher(path(session), {
    method: "POST", body: JSON.stringify({ operationId, text, mode: "queue" }),
  }).then(async (res) => ({ http: res.status, receipt: await res.json() }));
  const health = () => f.fetcher("/api/health").then((res) => res.json());
  const receipt = (operationId) => f.fetcher("/api/operations/" + operationId).then((res) => res.json());
  const waitFor = async (operationId, state) => {
    for (let attempt = 0; attempt < 45; attempt++) {
      if ((await receipt(operationId)).state === state) return;
      await new Promise((done) => setTimeout(done, 100));
    }
    assert.fail("Expected " + operationId + " to reach " + state);
  };
  const readCli = async () => (await readFile(f.queue, "utf8")).trim().split("\n").map(JSON.parse);
  const boundary = (type, turnId) => ({ type: "event_msg", timestamp: new Date().toISOString(),
    payload: { type, turn_id: turnId } });

  assert.equal((await health()).codexNativeControl, false);
  const cli = await send("offline", "First queue request");
  assert.equal(cli.http, 202);
  assert.equal(cli.receipt.state, "queued");
  assert.equal((await send("offline", "First queue request")).receipt.reference, cli.receipt.reference);
  assert.equal((await readCli()).length, 1);
  const consumed = row("user", (await readCli())[0].text, "fixture-queued", 30);
  consumed.payload.internal_chat_message_metadata_passthrough = { turn_id: "offline-turn" };
  await appendFile(f.codexLog, jsonl([consumed, boundary("task_complete", "offline-turn")]));
  await waitFor("offline", "completed");

  await writeFile(file, JSON.stringify({ port: Number(new URL(owner.url).port) }));
  assert.equal((await health()).codexNativeControl, true);
  const native = await send("online", "Native queue request");
  assert.equal(native.receipt.nativeRef, "desktop-1");
  assert.deepEqual(enqueued, ["online"]);
  const nativeUser = row("user", "【AgentPocket 协作 " + native.receipt.reference + "】\nNative queue request", "desktop-message", 32);
  nativeUser.payload.internal_chat_message_metadata_passthrough = {
    turn_id: "online-turn", content_item_metadata: [{ provenance: { type: "user" } }],
  };
  await appendFile(f.codexLog, jsonl([nativeUser, boundary("task_complete", "online-turn")]));
  await waitFor("online", "completed");

  dropReceipt = true;
  const unknown = await send("aborted-response", "Check before retrying");
  assert.equal(unknown.http, 502);
  assert.equal(unknown.receipt.reasonCode, "DELIVERY_UNCERTAIN");
  assert.equal((await send("aborted-response", "Check before retrying")).http, 502);
  assert.equal((await readCli()).length, 1);
  assert.deepEqual(enqueued, ["online", "aborted-response"]);

  const running = "still-running";
  await appendFile(f.codexLog, jsonl([boundary("task_started", running)]));
  await unlink(file);
  await owner.close();
  assert.equal((await health()).codexNativeControl, false);
  const later = await send("later", "Wait for the original turn");
  assert.equal(later.http, 202);
  assert.equal(later.receipt.state, "accepted");
  assert.equal(later.receipt.waitReason, "WAITING_FOR_ACTIVE_TURN");
  assert.equal((await readCli()).length, 1);
  await appendFile(f.codexLog, jsonl([boundary("task_complete", running)]));
  await waitFor("later", "queued");
  const queued = await receipt("later");
  assert.equal(queued.admissionId, "fixture-queued");
  assert.equal(queued.startup, "unconfirmed");
  assert.equal((await send("later", "Wait for the original turn")).receipt.reference, later.receipt.reference);
  assert.deepEqual((await readCli()).map(({ text }) => text.split("\n").at(-1)),
    ["First queue request", "Wait for the original turn"]);
});

test("Codex matches original input to a different native queue ticket after restart", async () => {
  const root = await fixtureDirectory("codex-receipt-");
  const file = join(root, "operations.sqlite");
  const sessionId = "codex:desktop";
  const queued = operations(file);
  const first = await queued.send(sessionId, "first", "Original text", () => {}, () => ({ ticket: "queue-1" }),
    { mode: "queue", expectedText: "Original text", canReconcile: true });
  await queued.send(sessionId, "second", "Next text", () => {
    assert(queued.waitingAhead(sessionId, "second"));
    const error = new HttpError(409, "WAITING_FOR_ACTIVE_TURN");
    throw error;
  }, () => assert.fail("the first input still owns the queue"), { mode: "queue" });
  queued.close();
  const restored = operations(file);
  try {
    const fact = { operationId: "first", sessionId, nativeRef: "msg-1", nativeTurn: "turn-1",
      state: "completed", desktopInput: true, turnOutcome: "completed" };
    restored.observe("first", { ...fact, observedText: "another input" });
    restored.observe("first", { ...fact, desktopInput: false, observedText: "Original text" });
    assert.equal(restored.get("first").state, "queued");
    restored.observe("first", { ...fact, observedText: "Original text" });
    assert.equal(restored.get("first").state, "completed");
    assert.equal(restored.get("first").nativeRef, first.nativeRef);
    assert.equal(restored.waitingAhead(sessionId, "second"), false);

    await restored.send(sessionId, "immediate", "Revision", () => {}, () => ({ ticket: "turn-2", applied: true }),
      { mode: "steer", expectedText: "Revision", expectedTurnId: "turn-2" });
    const steerFact = { ...fact, operationId: "immediate", observedText: "Revision", nativeRef: "msg-2" };
    restored.observe("immediate", steerFact);
    assert.equal(restored.get("immediate").state, "applied");
    restored.observe("immediate", { ...steerFact, nativeTurn: "turn-2" });
    assert.equal(restored.get("immediate").state, "completed");
  } finally { restored.close(); }
});

test("uncertain submission survives time and expires only after a known outcome", async () => {
  const root=await fixtureDirectory("ops-");
  const file=join(root,"operations.sqlite");
  let at=10000, submitted=0;
  let store=operations(file,()=>at);
  const send=()=>store.send("s","op","body",async()=>{},async()=>({ticket:String(++submitted)}));
  const first=await send();
  await store.close();
  store=operations(file,()=>at);
  assert.deepEqual(await send(),first);
  await store.close();
  const db=new DatabaseSync(file);
  db.exec("UPDATE operations SET receipt=NULL");
  db.close();
  store=operations(file,()=>at);
  assert.throws(send,{code:"DELIVERY_UNCERTAIN"});
  assert.equal(submitted,1);
  at+=86400001;
  assert.throws(send,{code:"DELIVERY_UNCERTAIN"});
  assert.equal(submitted,1);
  store.observe("op",{state:"completed",operationId:"op",sessionId:"s",nativeRef:"1",observedText:"body",result:"Verified original delivery"});
  assert.equal(store.get("op").result,"Verified original delivery");
  at+=86400001;
  assert.equal((await send()).ticket,"2");
  await store.close();
});

test("receipt backoff gives later operations a turn even when earlier ones are unconfirmed", async t => {
  const base = await fixtureDirectory("receipt-backoff-");
  let time = 10_000;
  const store = operations(join(base, "operations.sqlite"), () => time);
  t.after(() => store.close());
  for (let number = 0; number < 6; number++) {
    await store.send("fixture:session", "receipt-wait-" + number, "Verify later.",
      async () => {}, async () => ({ ticket: "native-" + number }), { canReconcile:true });
  }
  assert.deepEqual(store.takeDue(4).map(receipt=>receipt.operationId),[0,1,2,3].map(n=>"receipt-wait-"+n));
  assert.deepEqual(store.takeDue(4).map(receipt=>receipt.operationId),[4,5].map(n=>"receipt-wait-"+n));
  assert.deepEqual(store.takeDue(4),[]);
  time += 1000;
  assert.equal(store.takeDue(4).length,4);
});
