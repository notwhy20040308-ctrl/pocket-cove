import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { deliverAsyncAnswer } from "../../../gateway/adapters/codex/async-question.mjs";
import { codexAdapter } from "../../../gateway/adapters/codex/adapter.mjs";
import { createServer } from "node:http";
import { createGateway } from "../../../gateway/create-gateway.mjs";

test("native async question survives live delta, reload and reply without replaying the tool as a message", async t => {
  const home = await mkdtemp(join(tmpdir(), "async-question-"));
  const id = "12345678-0000-4000-8000-0123456789ab";
  await mkdir(join(home, "sessions"));
  const file = join(home, "sessions", "turn.jsonl");
  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,updated_at INT,preview TEXT,rollout_path TEXT,archived INT)");
  db.prepare("INSERT INTO threads VALUES(?, 'Question', 1, '', ?, 0)").run(id, file);
  db.close();
  const line = (type, payload) => JSON.stringify({timestamp:"2026-12-02T11:47:32Z",type,payload}) + "\n";
  const user = (id,text) => line("response_item",{type:"message",id,role:"user",content:[{type:"input_text",text}]});
  await writeFile(file, user("first","Start"));
  const adapter = codexAdapter({codexHome:home});
  t.after(async () => { adapter.close(); await rm(home,{recursive:true,force:true}); });
  const page = await adapter.page(id,null,10);
  const completed = thread_id => line("event_msg",{type:"item_completed",thread_id,turn_id:"turn",
    item:{type:"AgentMessage",id:"call_test",delivery:"async",questions:[{title:"Which?",options:["One","Two"]}],
      content:[{type:"Text",text:"Which?\n- One\n- Two"}]}});
  await appendFile(file,line("response_item",{type:"function_call",name:"request_user_input_async",call_id:"call_test",
    arguments:'{"questions":[{"title":"Which?"}]}'} ) + completed(id + "0") + completed(id));
  const live = await adapter.changes(id,page.latestEventId);
  assert.deepEqual(live.events.map(e => e.message).filter(Boolean).map(m => m.text),["Which?\n- One\n- Two"]);
  const answer = [{questionItemId:'["request_user_input_async","call_test",0]',question:"Which?",answer:"A third way"}];
  await appendFile(file,user("reply","<send_user_message_question_reply>\n"+JSON.stringify(answer)+"\n</send_user_message_question_reply>"));
  const history = (await adapter.page(id,null,10)).messages;
  assert.deepEqual(history.map(m=>m.id),["first","call_test","reply"]);
  assert.equal(history.at(-1).meta.questionAnswer.items[0].writeInText,"A third way");
});

test("native async questions use the mobile pending feed, durable answers and original question IDs", async t => {
  const root = await mkdtemp(join(tmpdir(), "async-pending-"));
  const id = "12345678-0000-4000-8000-0123456789ab";
  const stateDir = join(root, "gateway"), file = join(root, "sessions", "roll.jsonl");
  await mkdir(join(root, "sessions"));
  const db = new DatabaseSync(join(root, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,updated_at INT,preview TEXT,rollout_path TEXT,archived INT)");
  db.prepare("INSERT INTO threads VALUES(?, 'Question', 1, '', ?, 0)").run(id, file);
  db.close();
  const event = (item, thread = id, turn = "turn") => JSON.stringify({ type: "event_msg", timestamp: new Date().toISOString(),
    payload: { type: "item_completed", turn_id: turn, thread_id: thread, item } }) + "\n";
  const question = call => ({ type: "AgentMessage", delivery: "async", id: call,
    questions: [{ title: "Which?", options: ["One", "Two"] }], content: [{ type: "Text", text: "Which?\nOne\nTwo" }] });
  const reply = (text, client_id) => ({ type: "UserMessage", id: "native-" + client_id, client_id, content: [{ type: "text", text }] });
  await writeFile(file, event(question("first")) + event(question("mobile")) + event(question("foreign"), id + "x"));
  let submitted = 0, gateway, base, confirmation, activeTurn;
  const steered = [];
  const native = createServer(async (req, res) => {
    let data = "";
    for await (const part of req) data += part;
    if (req.url === "/status") return res.end(JSON.stringify({ initialized: true }));
    const { method, params } = JSON.parse(data);
    let result;
    if (method === "thread/read") result = { thread: { id, status: { type: activeTurn ? "active" : "idle" } } };
    if (method === "turn/steer") {
      steered.push(params);
      if (params.expectedTurnId !== activeTurn) return res.end(JSON.stringify({ error: { code: -32600 } }));
      await appendFile(file, event(reply(params.input[0].text, params.clientUserMessageId), id, activeTurn));
      result = { turnId: activeTurn };
    }
    if (method === "thread/queue/add") {
      submitted++;
      const { text } = params.input[0];
      confirmation = JSON.stringify({ type: "response_item", timestamp: new Date().toISOString(),
        payload: { type: "message", role: "user", id: "mobile-reply", content: [{ type: "input_text", text }] } }) + "\n" +
        event(reply(text, params.clientUserMessageId));
      result = { queuedSubmission: { id: "ticket" } };
    }
    if (method === "thread/queue/start") result = { turn: { id: "answer-turn" } };
    res.end(JSON.stringify({ result }));
  });
  await new Promise(resolve => native.listen(0, "127.0.0.1", resolve));
  const controlFile = join(root, "owner.json"), tokenFile = join(root, "bridge.auth");
  await writeFile(controlFile, JSON.stringify({ port: native.address().port }));
  await writeFile(tokenFile, "a".repeat(64));
  const key = "synthetic-async-questions";
  async function start(pollMs = 60000) {
    await gateway?.close();
    gateway = await createGateway({ appKey: key, stateDir, codexHome: root,
      codexNativeDesktop: { sessions: [id], controlFile, tokenFile }, antigravityBrain: join(root, "brain"),
      antigravityUsageSnapshot: null, pendingPollMs: pollMs });
    await new Promise(resolve => gateway.server.listen(0, "127.0.0.1", resolve));
    base = "http://127.0.0.1:" + gateway.server.address().port;
  }
  t.after(async () => {
    await gateway?.close();
    await new Promise(resolve => native.close(resolve));
    await rm(root, { recursive: true, force: true });
  });
  const http = async (path, body) => {
    const res = await fetch(base + path, { method: body ? "POST" : "GET",
      headers: { "X-Pocket-App-Key": key }, body: body && JSON.stringify(body) });
    const data = await res.json();
    assert.ok(res.ok, JSON.stringify(data));
    return data;
  };
  const path = "/api/pending-interactions";
  const list = async () => {
    const { items } = await http(path);
    return Promise.all(items.map(async r => (await http(path + "/" + r.interactionId)).interaction));
  };
  await start();
  const initial = await list();
  assert.equal(initial.length, 2);
  const desktop = initial.find(r => JSON.parse(r.question.items[0].id)[1] === "first");
  const answers = [{ questionItemId: desktop.question.items[0].id, question: "Which?", answer: "One" }];
  const desktopText = "<send_user_message_question_reply>\n" + JSON.stringify(answers) + "\n</send_user_message_question_reply>";
  await appendFile(file, event(reply(desktopText, "desktop-client")) + event(question("first")));
  await start();
  const [mobile] = await list();
  assert.equal(mobile.interactionId, initial.find(r => r !== desktop).interactionId);
  assert.equal((await http(path + "/" + desktop.interactionId)).interaction.state, "dismissed_on_desktop");
  assert.equal(mobile.canAnswer, true);
  const q = mobile.question.items[0];
  const input = { operationId: "from-mobile", expectedRevision: mobile.revision,
    answer: { kind: "question", items: [{ id: q.id, optionIds: [q.options[1].id] }] } };
  const url = path + "/" + mobile.interactionId + "/answer";
  const pending = await http(url, input);
  assert.equal(pending.state, "reconciling");
  assert.deepEqual(await http(url, input), pending);
  await appendFile(file, confirmation);
  await start();
  assert.deepEqual(await list(), []);
  const receipt = await http(pending.queryPath);
  assert.equal(receipt.interaction.state, "answered");
  assert.deepEqual(await http(url, input), receipt);
  assert.equal(submitted, 1);
  const history = (await http("/api/agents/sessions/codex%3A" + id + "/messages")).messages;
  assert.deepEqual(history.find(m => m.id === "mobile").meta.question, mobile.question);
  assert.deepEqual(history.find(m => m.id === "mobile-reply").meta.questionAnswer.items[0].selectedLabels, ["Two"]);

  // ISS-298 rollout lines 84, 131, 140 and 186. The async question itself has final_answer phase.
  const ask = call => ({ ...question(call), phase: "final_answer" });
  const final = { type: "AgentMessage", phase: "final_answer", content: [{ type: "Text", text: "装好了。" }] };
  await appendFile(file, event(ask("usb")) + event(final) + event(final, id + "x", "next"));
  await start(60);
  const [usb] = await list();
  assert.ok(usb);
  const before = await http(path);
  const stream = await fetch(base + path + "/stream", { headers: { "X-Pocket-App-Key": key,
    "Last-Event-ID": before.feedId + ":" + before.pendingRevision }, signal: AbortSignal.timeout(6000) });
  const reader = stream.body.getReader();
  await appendFile(file, event(reply("usb调试开启了，来试试", "user-input"), id, "next") +
    event(ask("second-question"), id, "next"));
  let live = "";
  while (!live.includes("pending_interaction.cleared")) live += Buffer.from((await reader.read()).value).toString();
  assert.ok(live.includes(usb.interactionId));
  await reader.cancel();
  await start();
  const [second] = await list();
  assert.equal((await http(path + "/" + usb.interactionId)).interaction.state, "superseded");
  assert.equal(JSON.parse(second.question.items[0].id)[1], "second-question");
  await appendFile(file, event(final, id, "next") + event(final, id, "later"));
  await start();
  assert.deepEqual(await list(), []);
  assert.equal((await http(path + "/" + second.interactionId)).interaction.state, "superseded");

  // An asynchronous question can remain open while the same turn continues working.
  activeTurn = "live-question-turn";
  await appendFile(file, event(ask("active-card"), id, activeTurn));
  await start();
  const [active] = await list();
  const questionId = active.question.items[0].id;
  const answer = { operationId: "active-card-answer", expectedRevision: active.revision,
    answer: { kind: "question", items: [{ id: questionId, optionIds: ["o1"] }] } };
  const submit = path + "/" + active.interactionId + "/answer";
  const accepted = await http(submit, answer);
  assert.equal(accepted.interaction.state, "answered");
  assert.deepEqual(await http(submit, answer), accepted);
  assert.deepEqual(await list(), []);
  assert.equal(submitted, 1);
  assert.equal(steered.length, 1);
  assert.equal(steered[0].threadId, id);
  assert.equal(steered[0].expectedTurnId, activeTurn);
  assert.equal(steered[0].clientUserMessageId, "pocket-question-active-card-answer");
  assert.equal(steered[0].input[0].text, "<send_user_message_question_reply>\n" +
    JSON.stringify([{ questionItemId: questionId, question: "Which?", answer: "Two" }]) +
    "\n</send_user_message_question_reply>");
  activeTurn = undefined;
  await appendFile(file, event(ask("archived"), id, "archive-turn"));
  await start();
  const [archive] = await list();
  const threads = new DatabaseSync(join(root, "state_5.sqlite"));
  threads.prepare("UPDATE threads SET archived=1 WHERE id=?").run(id);
  threads.close();
  await start();
  assert.deepEqual(await list(), []);
  assert.equal((await http(path + "/" + archive.interactionId)).interaction.terminalReason, "session_archived");
});

test("a rejected steer never queues another turn; an idle start race cancels only the admitted answer", async () => {
  const thread = { id:"qa", status:{ type:"active" } };
  const calls = [];
  const submit = rpc => deliverAsyncAnswer(async (method,params) => {
    calls.push([method,params]); return rpc(method,params);
  }, thread,"qa","original-turn","answer","one-operation");
  await assert.rejects(submit(async () => { throw Error("Codex rejected turn/steer"); }), {code:"UPSTREAM_REJECTED"});
  assert.deepEqual(calls.map(c => c[0]), ["turn/steer"]);
  calls.length = 0;
  thread.status.type = "idle";
  await assert.rejects(submit(async method => {
    if (method === "thread/queue/add") return {queuedSubmission:{id:"own-ticket"}};
    if (method === "thread/queue/start") throw Error("competing turn");
    return {deleted:true};
  }), {code:"UPSTREAM_REJECTED"});
  assert.deepEqual(calls.map(c => c[0]), ["thread/queue/add","thread/queue/start","thread/queue/delete"]);
  assert.deepEqual(calls[2][1], {threadId:"qa",queuedSubmissionId:"own-ticket"});
});
