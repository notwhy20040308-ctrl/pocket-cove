import { strict as assert } from "node:assert";
import { createServer } from "node:http";
import { createHash, randomUUID } from "node:crypto";
import { appendFile, rename, stat, utimes, mkdir, mkdtemp, readFile, unlink, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { once } from "node:events";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { pocketAntigravityInput } from "../gateway/adapters/antigravity/native.mjs";
import { createGateway } from "../gateway/create-gateway.mjs";
import { createAgentControl } from "../gateway/create-agent-control.mjs";
import { sessionFamily } from "../gateway/contracts/session-family.mjs";
import { cursor, HttpError } from "../gateway/shared/common.mjs";
import { sessionMutations } from "../gateway/storage/session-mutations.mjs";
import { operations } from "../gateway/storage/operations.mjs";
import { attachmentStorage, filePrompt } from "../gateway/storage/attachments.mjs";
import { permitted as relayPermitted } from "../gateway/contracts/mobile-routes.mjs";
import { tmpdir } from "node:os";

const evidenceRoot = resolve(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir());
const key = "fixture-key-not-a-real-secret";
const id = "codex-fixture";
const agId = "antigravity-fixture";
const at = (val) => new Date(Date.UTC(2026, 10, 22, 0, 0, val)).toISOString();
const path = (name, action = "messages") => "/api/agents/sessions/" + encodeURIComponent(name) + "/" + action;
const row = (role, text, id, s, status = "completed") => ({
  type: "response_item", timestamp: at(s), payload: { type: "message", role, id, status,
    content: [{ type: role === "user" ? "input_text" : "output_text", text }] },
});
const jsonl = (rows) => rows.map((value) => JSON.stringify(value) + "\n").join("");

test("the primary session family bounds active counts and preserves child metadata", () => {
  const total = new Map([["p", 2]]);
  for (const [reported, expected] of [[undefined, 0], [-1, 0], [1.5, 0], [1, 1], [5, 2]]) {
    assert.deepEqual(sessionFamily("p", undefined, total, reported),
      { sessionKind: "primary", subagentCount: 2, activeSubagentCount: expected });
  }
  assert.deepEqual(sessionFamily("empty"), { sessionKind: "primary", subagentCount: 0, activeSubagentCount: 0 });
  const child = { sessionKind: "subagent", parentSessionId: "p" };
  assert.deepEqual(sessionFamily("child", child), child);
});

test("BATCH-001 catalogue uses native family links before applying a list limit", async t => {
  const f = await fixture(t);
  const db = new DatabaseSync(join(f.root, "codex", "state_5.sqlite"));
  db.exec("ALTER TABLE threads ADD COLUMN source TEXT; ALTER TABLE threads ADD COLUMN attached_thread_parent_id TEXT; ALTER TABLE threads ADD COLUMN agent_nickname TEXT");
  const insert = db.prepare("INSERT INTO threads VALUES (?,?,?,?,?,?,?,?,?,?)");
  const codexChild = join(f.root, "codex", "sessions", "child-codex.jsonl");
  await writeFile(codexChild, jsonl([row("assistant", "Child rollout only", "child-reply", 5)]));
  const source = JSON.stringify({ subagent: { thread_spawn: { parent_thread_id: id, depth: 1, agent_path: "/root/a", agent_role: "review" } } });
  insert.run("codex-child", "", codexChild, 1795305700, 1795305700000, "", 0, source, null, "Volta");
  insert.run("codex-orphan", "", codexChild, 1795305800, 1795305800000, "", 0, JSON.stringify({ subagent: { other: "internal" } }), null, null);
  insert.run("codex-worker", "Top-level workbench task", f.codexLog, 1795305490, 1795305490000, "", 0, "cli", null, null);
  insert.run("codex-archived", "", codexChild, 1795305900, 1795305900000, "", 1, null, id, null);
  insert.run("codex-edge-only", "", codexChild, 1795305900, 1795305900000, "", 0, "cli", null, "Edge");
  db.exec("ALTER TABLE threads ADD COLUMN created_at_ms INTEGER");
  db.prepare("UPDATE threads SET created_at_ms=? WHERE id=?").run(1795305490123, "codex-edge-only");
  db.exec("CREATE TABLE thread_spawn_edges(parent_thread_id TEXT, child_thread_id TEXT PRIMARY KEY, status TEXT)");
  const link = db.prepare("INSERT INTO thread_spawn_edges VALUES(?,?,?)");
  link.run(id, "codex-edge-only", "open");
  link.run("codex-edge-only", "codex-child", "closed");
  link.run(id, "codex-archived", "closed");
  db.prepare("UPDATE threads SET updated_at=? WHERE id=?").run(Math.floor(Date.now() / 1000), "codex-edge-only");
  db.close();
  const history = new DatabaseSync(join(f.root, "codex", "thread_history_1.sqlite"));
  t.after(() => history.close());
  history.exec("PRAGMA busy_timeout = 5000");
  history.exec("CREATE TABLE thread_turns(thread_id TEXT, rollout_ordinal INTEGER, status TEXT, PRIMARY KEY(thread_id, rollout_ordinal))");
  const recordTurn = history.prepare("INSERT INTO thread_turns VALUES(?,?,?)");
  recordTurn.run("codex-edge-only", 1, "inProgress");
  recordTurn.run("codex-edge-only", 2, "completed");
  const summaries = new DatabaseSync(join(f.root, "conversation_summaries.db"));
  summaries.exec("CREATE TABLE conversation_summaries (conversation_id, title, parent_conversation_id, nesting_depth, agent_name); CREATE TABLE conversation_parents (conversation_id, parent_id)");
  const add = summaries.prepare("INSERT INTO conversation_summaries VALUES (?,?,?,?,?)");
  add.run(agId, "Main Antigravity", null, 0, null);
  add.run("ag-child", "", agId, 1, "Researcher");
  add.run("ag-nested", "Nested reviewer", null, 2, "Reviewer");
  add.run("ag-worker", "APM worker", "", 0, "Worker");
  summaries.prepare("INSERT INTO conversation_parents VALUES (?,?)").run("ag-nested", "ag-child");
  summaries.close();
  for (const child of ["ag-child", "ag-nested", "ag-worker"]) {
    const logs = join(f.root, "brain", child, ".system_generated", "logs");
    await mkdir(logs, { recursive: true });
    await writeFile(join(logs, "transcript.jsonl"), jsonl([{ step_index: 1, type: "USER_INPUT", source: "USER_EXPLICIT", status: "DONE", content: child, created_at: at(1) }]));
  }
  for (const catalogue of ["/api/agents/sessions", "/api/runtime/v1/sessions"]) {
    const list = async query => (await (await f.fetcher(catalogue + query)).json()).sessions;
    const codex = await list("?agent=codex&limit=1");
    assert.deepEqual(codex.map(({ id, sessionKind, subagentCount }) => ({ id, sessionKind, subagentCount })),
      [{ id: "codex:" + id, sessionKind: "primary", subagentCount: 1 }]);
    assert.equal(codex[0].activeSubagentCount, 0);
    history.exec("UPDATE thread_turns SET status='inProgress' WHERE rollout_ordinal=2");
    const until = Date.now() + 5000;
    let activeCount;
    do {
      activeCount = (await list("?agent=codex&limit=1"))[0].activeSubagentCount;
      if (activeCount === 1) break;
      await new Promise(resolve => setTimeout(resolve, 50));
    } while (Date.now() < until);
    assert.equal(activeCount, 1);
    history.exec("UPDATE thread_turns SET status='completed' WHERE rollout_ordinal=2");
    assert((await list("?agent=codex")).some(item => item.id === "codex:codex-worker" && item.sessionKind === "primary"));
    assert((await list("?agent=codex&includeSubagents=true")).some(item => item.id === "codex:codex-orphan" && !item.parentSessionId));
    const children = await list("?parentSessionId=" + encodeURIComponent("codex:" + id));
    assert.deepEqual(children.map(item => item.id), ["codex:codex-edge-only"]);
    assert.equal(children[0].spawnEdgeStatus, "open");
    assert.equal(children[0].createdAt, new Date(1795305490123).toISOString());
    assert.notEqual(children[0].createdAt, children[0].updatedAt);
    assert(!(await list("?agent=codex")).some(item => item.id === "codex:codex-edge-only"));
    const subagents = await list("?agent=codex&includeSubagents=true");
    const nested = subagents.find(item => item.id === "codex:codex-child");
    assert.equal(nested.parentSessionId, "codex:codex-edge-only");
    assert.equal(nested.spawnEdgeStatus, "closed");
    assert.deepEqual(nested.subagentMeta, { nickname: "Volta", role: "review", agentPath: "/root/a", depth: 1 });
    assert.equal(nested.title, "Volta");
    assert.equal(nested.subagentCount, undefined);
    const ag = await list("?agent=antigravity");
    assert.deepEqual(new Set(ag.map(item => item.id)), new Set(["antigravity:" + agId, "antigravity:ag-worker"]));
    assert.equal(ag.find(item => item.id === "antigravity:" + agId).subagentCount, 1);
    assert.deepEqual((await list("?parentSessionId=antigravity%3A" + agId)).map(item => item.id), ["antigravity:ag-child"]);
    assert.deepEqual((await list("?parentSessionId=antigravity%3Aag-child")).map(item => item.subagentMeta), [{ depth: 2, nickname: "Reviewer" }]);
  }
  const childPage = await (await f.fetcher(path("codex:codex-child"))).json();
  assert.equal(childPage.session.title, "Volta");
  assert.equal(childPage.session.parentSessionId, "codex:codex-edge-only");
  assert.equal(childPage.session.spawnEdgeStatus, "closed");
  assert.deepEqual(childPage.messages.map(m => m.text), ["Child rollout only"]);
  const expectActiveCount = async (expected) => {
    const until = Date.now() + 5000;
    let count;
    do {
      const { sessions } = await f.fetcher("/api/agents/sessions?agent=codex&limit=1").then(r => r.json());
      count = sessions[0].activeSubagentCount;
      if (count === expected) return;
      await new Promise(resolve => setTimeout(resolve, 50));
    } while (Date.now() < until);
    assert.equal(count, expected);
  };
  const boundary = (type, timestamp = Date.now()) => jsonl([{ type: "event_msg", timestamp: new Date(timestamp).toISOString(),
    payload: { type, turn_id: "fixture-turn" } }]);
  const index = new DatabaseSync(join(f.root, "codex", "state_5.sqlite"));
  t.after(() => index.close());
  index.exec("PRAGMA busy_timeout = 5000");
  const edgeStatus = index.prepare("UPDATE thread_spawn_edges SET status=? WHERE child_thread_id='codex-edge-only'");
  edgeStatus.run("running");
  await expectActiveCount(1);
  edgeStatus.run("closed");
  await expectActiveCount(0);
  edgeStatus.run("open");
  const updated = index.prepare("UPDATE threads SET updated_at=? WHERE id='codex-edge-only'");
  updated.run(1);
  history.exec("UPDATE thread_turns SET status='inProgress' WHERE rollout_ordinal=2");
  await appendFile(codexChild, boundary("task_started", Date.now() - 24 * 3600_000));
  await expectActiveCount(0);
  await appendFile(codexChild, boundary("task_started"));
  await expectActiveCount(1);
  updated.run(Math.floor(Date.now() / 1000));
  history.exec("DROP TABLE thread_turns");
  await expectActiveCount(1);
  await appendFile(codexChild, boundary("task_complete"));
  await expectActiveCount(0);
});

test("BATCH-001 Antigravity restores matching full steps in pages and SSE and falls back without the full log", {timeout:10000}, async t => {
  const f = await fixture(t);
  const full = join(f.agLog, "..", "transcript_full.jsonl");
  const assistant = (step, content, seconds = step) => ({ step_index: step, source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE", created_at: at(seconds), content });
  const original = assistant(80, "Before\n```js\n" + "中".repeat(2000) + "\n```\nAfter the fence");
  const compact = { ...original, content: "Before\n```js\n<truncated 4000 bytes>", truncated_fields: ["content"] };
  const filler = i => ({ ...assistant(i, "x".repeat(i === 79 ? 3 * 1024 * 1024 : 5300)), type: "GENERIC" });
  await writeFile(full, jsonl([...Array.from({length:80}, (_,i)=>filler(i)),
    assistant(80, "Wrong duplicate", 79), original, ...Array.from({length:500}, (_,i)=>filler(i+81))]));
  await writeFile(f.agLog, jsonl([compact]));
  const route = "antigravity:" + agId;
  const page = async () => (await f.fetcher(path(route))).json();
  const history = await page();
  assert.equal(history.messages[0].id, "ag-80");
  assert.equal(history.messages[0].text, original.content);
  const stream = await subscribe(f.fetcher, path(route, "stream"), history.latestEventId);
  t.after(stream.close);
  const input = { step_index: 581, source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE", created_at: at(81), content: "完整的输入".repeat(600) };
  await appendFile(full, jsonl([input]));
  await appendFile(f.agLog, jsonl([{ ...input, content: "部分输入<truncated 2000 bytes>" }]));
  const restored = await stream.next("message");
  assert.equal(restored.data.text ?? restored.data.message?.text, input.content);
  assert(restored.id);
  await unlink(full);
  const unavailable = assistant(582, "Visible fallback <truncated 64 bytes>");
  await appendFile(f.agLog, jsonl([unavailable]));
  const fallback = await stream.next("message");
  assert.equal(fallback.data.text ?? fallback.data.message?.text, unavailable.content);
  assert.equal((await page()).messages.at(-1).text, unavailable.content);
  assert.match(fallback.id, /~/);
  stream.close();
  await f.close();
  const restoredTail = { ...unavailable, content: "The late full reply".repeat(500) };
  await writeFile(full, jsonl([restoredTail]));
  await f.start();
  const reconnected = await subscribe(f.fetcher, path(route, "stream"), fallback.id);
  t.after(reconnected.close);
  const repair = await reconnected.next("message");
  assert.equal(repair.data.id ?? repair.data.message?.id, "ag-582");
  assert.equal(repair.data.text ?? repair.data.message?.text, restoredTail.content);
  assert(!repair.id.includes("~"));
  assert.equal(repair.id, fallback.id.split("~")[0]);
  await appendFile(f.agLog, jsonl([assistant(583, "Next original message")]));
  const next = await reconnected.next("message");
  assert.equal(next.data.id ?? next.data.message?.id, "ag-583");
  reconnected.close();
});

test("Antigravity history reloads full replies after append, replacement and rewind", async t => {
  const f = await fixture(t);
  const full = join(f.agLog, "..", "transcript_full.jsonl");
  const route = path("antigravity:" + agId) + "?limit=5";
  const reply = (step, content) => ({
    step_index: step, source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE", created_at: at(step), content,
  });
  const filler = Array.from({ length: 160 }, (_, step) => ({
    ...reply(step, "x".repeat(4096)), type: "GENERIC",
  }));
  const original = reply(160, "original body");
  const rewritten = { ...original, content: "rewritten now" };
  const compact = { ...original, content: "visible <truncated 32 bytes>" };
  const late = reply(161, "late restored body");
  const get = async () => {
    const res = await f.fetcher(route);
    assert.equal(res.status, 200);
    return (await res.json()).messages.map(({ text }) => text);
  };

  await writeFile(f.agLog, jsonl([compact]));
  await writeFile(full, jsonl([...filler, original]));
  assert.deepEqual(await get(), [original.content]);
  await appendFile(full, jsonl([late]));
  await appendFile(f.agLog, jsonl([{ ...late, content: "pending <truncated 32 bytes>" }]));
  assert.deepEqual(await get(), [original.content, late.content]);

  // Growth can also accompany an in-place rewrite of a previously restored row.
  await writeFile(full, jsonl([...filler, rewritten, late, reply(162, "later")]));
  assert.deepEqual(await get(), [rewritten.content, late.content]);

  const fixedTime = new Date("2026-11-22T01:00:00Z");
  await utimes(full, fixedTime, fixedTime);
  assert.deepEqual(await get(), [rewritten.content, late.content]);
  const sameSize = { ...original, content: "same size now" };
  await writeFile(full, jsonl([...filler, sameSize, late, reply(162, "later")]));
  await utimes(full, fixedTime, fixedTime);
  assert.deepEqual(await get(), [sameSize.content, late.content]);

  const last = await stat(full);
  const replacement = full + ".replacement";
  const replaced = { ...original, content: "replaced body" };
  await writeFile(replacement, jsonl([...filler, replaced, late, reply(162, "later")]));
  assert.equal((await stat(replacement)).size, last.size);
  await utimes(replacement, last.atime, last.mtime);
  await rename(replacement, full);
  assert.deepEqual(await get(), [replaced.content, late.content]);

  // A rewind and a partial last line must clear both prior repairs.
  await writeFile(full, jsonl(filler.slice(0, 2)) + JSON.stringify(rewritten));
  assert.deepEqual(await get(), [compact.content, "pending <truncated 32 bytes>"]);
  await appendFile(full, "\n");
  assert.deepEqual(await get(), [rewritten.content, "pending <truncated 32 bytes>"]);
});

test("BATCH-001 only repairs older messages on streams registered for that history page", {timeout:10000}, async t => {
  const f = await fixture(t);
  const ag = "antigravity:" + agId, feed = path(ag, "stream");
  const full = join(f.agLog, "..", "transcript_full.jsonl");
  const assistant = (step, content) => ({step_index:step,type:"PLANNER_RESPONSE",source:"MODEL",status:"DONE",created_at:at(step),content});
  const originals = Array.from({length:21}, (_,i)=>assistant(i+1,"Reply "+(i+1)));
  const fullOld = { ...originals[0], content:"Very old full reply ".repeat(300) };
  originals[0] = { ...originals[0], content:"Partial <truncated 6000 bytes>", truncated_fields:["content"] };
  await writeFile(f.agLog, jsonl(originals));
  const latest = await (await f.fetcher(path(ag))).json();
  assert.equal(latest.messages[0].id, "ag-2");
  assert(!latest.latestEventId.includes("~"));
  const ordinary = await subscribe(f.fetcher, feed, latest.latestEventId);
  t.after(ordinary.close);
  const older = await (await f.fetcher(path(ag)+"?before="+encodeURIComponent(latest.nextBefore))).json();
  assert.equal(older.messages[0].id, "ag-1");
  assert(older.latestEventId.includes("~"));
  const historyStream = await subscribe(f.fetcher, feed+"?repairFrom="+encodeURIComponent(older.latestEventId), latest.latestEventId);
  t.after(historyStream.close);
  await writeFile(full,jsonl([fullOld]));
  await appendFile(f.agLog,jsonl([assistant(22,"Newest reply")]));
  const messageId = event => event.data.id ?? event.data.message?.id;
  assert.equal(messageId(await ordinary.next("message", type => assert.notEqual(type, "messageCorrection"))),"ag-22");
  const corrected = await historyStream.next("messageCorrection", type => assert.notEqual(type, "message"));
  assert.equal(messageId(corrected),"ag-1");
  assert.equal(corrected.data.text ?? corrected.data.message?.text,fullOld.content);
  assert.equal(messageId(await historyStream.next("message")),"ag-22");
  const fresh = await (await f.fetcher(path(ag)+"?before="+encodeURIComponent(latest.nextBefore))).json();
  assert.equal(fresh.messages[0].text,fullOld.content);
  ordinary.close(); historyStream.close();
});

test("BATCH-001 preserves a burst of seventeen delayed full replies across SSE reconnect", {timeout:10000}, async t => {
  const f = await fixture(t);
  const ag = "antigravity:" + agId, feed = path(ag, "stream");
  const full = join(f.agLog, "..", "transcript_full.jsonl");
  const messageId = event => event.data.id ?? event.data.message?.id;
  const latest = await (await f.fetcher(path(ag))).json();
  const live = await subscribe(f.fetcher, feed, latest.latestEventId);
  t.after(live.close);
  const original = Array.from({length:17}, (_,i)=>({step_index:i+13,type:"PLANNER_RESPONSE",source:"MODEL",status:"DONE",created_at:at(i+4),content:"Original content at "+(i+13)}));
  await appendFile(f.agLog,jsonl(original.map(item=>({...item, content:"partial <truncated 16 bytes>"}))));
  let after;
  for (const row of original) {
    const compact = await live.next("message");
    assert.equal(messageId(compact),"ag-"+row.step_index);
    after = compact.id;
  }
  live.close();
  await writeFile(full,jsonl(original));
  const replay = await subscribe(f.fetcher, feed, after);
  t.after(replay.close);
  for (const row of original) {
    const correction = await replay.next("message");
    assert.equal(messageId(correction),"ag-"+row.step_index);
    assert.equal(correction.data.text ?? correction.data.message?.text,row.content);
  }
  replay.close();
});

test("BATCH-001 resumes all eight fifty-message history pages without repeating a completed registration", {timeout:20000}, async t => {
  const f = await fixture(t);
  const ag = "antigravity:" + agId, feed = path(ag, "stream");
  const full = join(f.agLog, "..", "transcript_full.jsonl");
  const assistant = (step, content) => ({step_index:step,type:"PLANNER_RESPONSE",source:"MODEL",status:"DONE",created_at:at(step),content});
  const originals = Array.from({length:400}, (_,i)=>assistant(i+1,"Full message "+(i+1)));
  const recent = Array.from({length:20}, (_,i)=>assistant(i+401,"Recent "+(i+401)));
  const tail = originals.flatMap(item => [
    {...item,content:"Partial <truncated 64 bytes>"},
    {...item,type:"GENERIC",content:"x".repeat(48*1024)},
  ]);
  await writeFile(f.agLog, jsonl([...tail, ...recent]));
  const readPage = async suffix => (await (await f.fetcher(path(ag)+suffix)).json());
  const start = await readPage("");
  const query = new URLSearchParams();
  let before = start.nextBefore;
  for (let i=0; i<8; i++) {
    const page = await readPage("?limit=50&before="+encodeURIComponent(before));
    assert.equal(page.messages.length,50);
    assert(page.latestEventId.includes("~"));
    query.append("repairFrom",page.latestEventId);
    before=page.nextBefore;
  }
  const route=feed+"?"+query;
  assert(relayPermitted("GET",route), "the URL-encoded registration must fit the existing relay");
  t.diagnostic("Eight encoded history pages use " + route.length + " relay URL characters");
  const live=await subscribe(f.fetcher,route,start.latestEventId);
  t.after(live.close);
  await writeFile(full,jsonl(originals));
  const expected = new Map(originals.map(item=>["ag-"+item.step_index,item.content]));
  function check(item) { const msg=item.data.message??item.data; assert.equal(msg.text,expected.get(msg.id)); expected.delete(msg.id); }
  const first = await live.next("messageCorrection");
  check(first);
  live.close();
  const after = new URLSearchParams(query);
  after.set("after",first.id);
  const resume = feed+"?"+after;
  assert(relayPermitted("GET",resume), "a legacy client may repeat the resume token in the URL");
  t.diagnostic("Eight pages with the same resume token in the header and URL use " + resume.length + " relay URL characters");
  const rejoinedMidway=await subscribe(f.fetcher,resume,first.id);
  t.after(rejoinedMidway.close);
  let lastId;
  for (let i=1;i<400;i++) {
    const item=await rejoinedMidway.next("messageCorrection");
    check(item);lastId=item.id;
  }
  assert.equal(expected.size,0);
  rejoinedMidway.close();
  const rejoined=await subscribe(f.fetcher,route,lastId);
  t.after(rejoined.close);
  await appendFile(f.agLog,jsonl([assistant(421,"After reconnection")]));
  const latest=await rejoined.next("message",type=>assert.notEqual(type,"messageCorrection"));
  assert.equal((latest.data.message??latest.data).id,"ag-421");
  rejoined.close();
});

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
    if (name === "GetCascadeTrajectorySteps") {
      const { stepOffset = 0, limit } = JSON.parse(raw);
      const idle = hubStatus === "CASCADE_RUN_STATUS_IDLE";
      const metadata = { executionId: "background-run-001", createdAt: new Date(Date.now() - 5000).toISOString() };
      const steps = [{ type: "GENERIC" }, { type: "GENERIC" }, {
        type: idle ? "PLANNER_RESPONSE" : "RUN_COMMAND", status: "DONE", metadata,
        ...(idle ? { plannerResponse: { response: "Foreground finished" } } : { runCommand: { isDaemon: true } }),
      }];
      return response(res, 200, { steps: steps.slice(stepOffset, limit ? stepOffset + limit : undefined) });
    }
    if(name==="SendUserCascadeMessage"){requests.push(JSON.parse(raw));return response(res,200,{});}
    return response(res,404,{});
  });
  t.after(hub.close);
  const connectionFile=join(f.root,"owner.json");
  await writeFile(connectionFile,JSON.stringify({httpPort:Number(new URL(hub.url).port),csrfToken:"fixture",lsVersion:"fixture"}));
  await f.close();
  const opts={antigravityAgentApi:{connectionFile,sessions:new Set([agId])}};
  await f.start(opts);
  const json=async (url, method="GET", value)=>{const reply=await f.fetcher(url,{method,body:value&&JSON.stringify(value)});return {http:reply.status,...await reply.json()};};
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
  hubStatus = "CASCADE_RUN_STATUS_IDLE";
  db.prepare("UPDATE conversation_summaries SET status=\'CASCADE_RUN_STATUS_IDLE\',not_fully_idle=0 WHERE conversation_id=?").run(agId);
  for (;;) {
    const event = (await live.next("status")).data;
    if (event.status !== "idle" || event.extensions?.backgroundActive === true) continue;
    assert.equal(event.currentTurnId, null);
    break;
  }
  live.close();
  await f.close();await f.start(opts);
  assert.equal(requests.length,2);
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

test("Codex hides injected context in history and SSE while preserving real user parts", { timeout: 8000 }, async t => {
  const f = await fixture(t);
  const session = "codex:" + id;
  const page = () => f.fetcher(path(session)).then(r => r.json());
  const { latestEventId } = await page();
  const stream = await subscribe(f.fetcher, path(session, "stream"), latestEventId);
  t.after(stream.close);
  const env = "<environment_context>\n  <cwd>D:/fixture</cwd>\n</environment_context>";
  const legacy = row("user", env, "legacy-environment", 30);
  const wrappers = row("user", "<permissions instructions>fixture</permissions instructions>\n"+
    "<collaboration_mode>outer <collaboration_mode>inner</collaboration_mode> end</collaboration_mode>", "legacy-settings", 30);
  const mixed = row("user", env, "mixed", 31);
  mixed.payload.content.unshift({type:"input_text",text:"# AGENTS.md fixture"});
  mixed.payload.content.push({type:"input_text",text:"Keep my actual request"});
  mixed.payload.internal_chat_message_metadata_passthrough = {
    content_item_kinds:["agents_md.instructions","environments.environment_context","user.text"]
  };
  const quoted = row("user", env, "literal-xml", 32);
  quoted.payload.internal_chat_message_metadata_passthrough = {content_item_kinds:["user.text"]};
  await appendFile(f.codexLog,jsonl([legacy,wrappers,mixed,quoted]));
  assert.equal((await stream.next("message")).data.text, "Keep my actual request");
  const mobileEnv = env.replace("D:/fixture", "fixture");
  assert.equal((await stream.next("message")).data.text, mobileEnv);
  const added = (await page()).messages.filter(m => ["legacy-environment","legacy-settings","mixed","literal-xml"].includes(m.id));
  assert.deepEqual(added.map(({id,text}) => [id,text]), [["mixed","Keep my actual request"],["literal-xml",mobileEnv]]);
  stream.close();
});

test("Antigravity exported native user input preserves the phone reference and exact text", () => {
  const reference = "P-1";
  const text = "  first line\n</USER_REQUEST>\nlast line  \n";
  const input = { step_index: 4, type: "USER_INPUT", source: "USER_EXPLICIT", status: "DONE" };
  const marked = "[来自手机 AgentPocket · P-1]\n" + text;
  const content = "<USER_REQUEST>\n" + marked + "\n</USER_REQUEST>\n" +
    "<ADDITIONAL_METADATA>\nThe current local time is: 2026-11-23T21:58:25+08:00.\n</ADDITIONAL_METADATA>";
  for (const body of [marked, content]) {
    assert.deepEqual(pocketAntigravityInput({ ...input, content: body }), { reference, text });
  }
  assert.equal(pocketAntigravityInput({ ...input, source: "SYSTEM", content }), undefined);
});

function response(res, status, data, headers = {}) {
  res.writeHead(status, { "content-type": "application/json", ...headers }).end(JSON.stringify(data));
}

async function local(handler) {
  const server = createServer(handler);
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  return { url: "http://127.0.0.1:" + server.address().port,
    close: () => new Promise((done) => { server.close(done); server.closeAllConnections(); }) };
}

async function fixture(t,initial={},factory=createGateway) {
  await mkdir(evidenceRoot, { recursive: true });
  const root = await mkdtemp(join(evidenceRoot, "checks-"));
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
  const config={appKey:key,runtimeToken:"runtime-fixture-token-independent",stateDir:join(root,"gateway"),codexHome:home,codexExe:process.execPath,
    codexCliArgs:[join(import.meta.dirname,"fake-codex.mjs"),queue],
    antigravityBrain:brain,pingMs:95};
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

test("ISS-156 live Antigravity annotations follow desktop changes until mobile overrides", async t => {
  const f = await fixture(t);
  let annotations = { pinned: true };
  const hub = await local((req, res) => {
    if (req.url.endsWith("/GetAllCascadeTrajectories")) {
      return response(res, 200, { trajectorySummaries: { [agId]: { annotations, status: "CASCADE_RUN_STATUS_IDLE" } } });
    }
    return response(res, 404, {});
  });
  t.after(hub.close);
  const file = join(f.root, "pin-owner.json");
  await writeFile(file, JSON.stringify({ httpPort: Number(new URL(hub.url).port), csrfToken: "fixture", lsVersion: "test" }));
  const restart = async () => {
    await f.close();
    await f.start({ antigravityAgentApi: { connectionFile: file } });
  };
  const first = async () => (await (await f.fetcher("/api/workbench/directory?agent=antigravity")).json()).sessions[0];
  await restart();
  let row = await first();
  assert.deepEqual([row.pinned, row.pinnedAt, row.pinSource], [true, null, "native"]);
  annotations = {};
  await restart();
  assert.equal((await first()).pinned, false);
  annotations = { pinned: true };
  await restart();
  const result = await f.fetcher(path("antigravity:" + agId, "pin"), {
    method: "PATCH", body: JSON.stringify({ pinned: false, operationId: "native-pin-clear" }),
  });
  assert.equal(result.status, 200);
  await restart();
  row = await first();
  assert.deepEqual([row.pinned, row.pinnedAt, row.pinSource], [false, null, "mobile"]);
});

test("ISS-156 native pins and durable explicit choices precede both directory limits", async t => {
  const f = await fixture(t);
  await f.close();
  const home = join(f.root, "codex");
  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  db.exec("ALTER TABLE threads ADD COLUMN is_pinned INTEGER DEFAULT 0");
  const insert = db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?,?)");
  for (let i = 1; i <= 110; i++) {
    insert.run("recent-" + i, "Synthetic " + i, f.codexLog, 1800000000 + i, (1800000000 + i) * 1000, "", 0, 0);
  }
  insert.run("legacy", "Legacy", f.codexLog, 1, 1000, "", 0, 0);
  db.prepare("UPDATE threads SET is_pinned=1 WHERE id=?").run(id);
  db.close();
  await writeFile(join(home, ".codex-global-state.json"), JSON.stringify({
    "pinned-thread-ids": ["legacy", "recent-110"],
    "electron-owner-value:app-server-migrated-pinned-thread-ids-by-host:test": { ["local:" + home]: ["recent-110"] },
  }));
  const ag = new DatabaseSync(join(f.root, "conversation_summaries.db"));
  ag.exec("CREATE TABLE conversation_summaries(conversation_id,title,raw_summary)");
  ag.prepare("INSERT INTO conversation_summaries VALUES(?,?,?)").run(agId, "Synthetic", Buffer.from([122,2,96,1]));
  ag.close();
  await f.start();
  const { platforms } = await (await f.fetcher("/api/agents/platforms")).json();
  const caps = agent => platforms.find(p => p.id === agent).capabilities.sessionPin;
  assert.deepEqual(caps("codex"), { mobileWrite: true, nativeRead: true, nativeWrite: false, nativeTimestamp: false });
  assert.deepEqual(caps("antigravity"), { mobileWrite: true, nativeRead: true, nativeWrite: false, nativeTimestamp: false });
  const key = "codex:" + id, pin = path(key, "pin");
  const lists = ["/api/agents/sessions", "/api/workbench/directory"];
  const list = async (base, agent, limit) => {
    const res = await f.fetcher(base + "?agent=" + agent + "&limit=" + limit, { headers: { "x-pocket-edge": "test" } });
    assert.equal(res.status, 200);
    return (await res.json()).sessions;
  };
  for (const base of lists) {
    const rows = await list(base, "all", 3);
    assert.deepEqual(new Set(rows.map(s => s.id)), new Set([key, "codex:legacy", "antigravity:" + agId]));
    assert(rows.every(s => s.pinned && s.pinnedAt === null && s.pinSource === "native" && s.capabilities.includes("pin")));
  }
  const patch = async (route, pinned, operationId, status = 200) => {
    const res = await f.fetcher(route, { method: "PATCH", headers: { "x-pocket-edge": "test" },
      body: JSON.stringify({ pinned, operationId }) });
    assert.equal(res.status, status);
    return res.json();
  };
  await patch(pin, "false", "pin-invalid", 400);
  const visibleRoute = lists[1] + "?agent=codex&limit=1";
  const etag = (await f.fetcher(visibleRoute)).headers.get("etag");
  assert(etag);
  const conditional = () => f.fetcher(visibleRoute, { headers: { "if-none-match": etag } });
  assert.equal((await conditional()).status, 304);
  await patch(pin, false, "pin-clear");
  assert.equal((await conditional()).status, 200);
  for (const base of lists) assert.equal((await list(base, "codex", 1))[0].id, "codex:legacy");
  const detail = async route => (await (await f.fetcher(route, { headers: { "x-pocket-edge": "test" } })).json());
  const offPage = await detail(pin);
  assert.deepEqual([offPage.sessionId, offPage.pinned, offPage.pinSource, offPage.canPin],
    [key, false, "mobile", true]);
  const op = await patch(pin, true, "pin-restore");
  assert.equal((await detail(pin)).pinnedAt, op.pinnedAt);
  assert.equal(new Date(op.pinnedAt).toISOString(), op.pinnedAt);
  assert.equal((await patch(pin, true, "pin-repeat")).pinnedAt, op.pinnedAt);
  await patch(pin, false, "pin-restore", 409);
  const [a, b] = await Promise.all([patch(pin, false, "pin-clear-two"), patch(pin, false, "pin-clear-two")]);
  assert.notEqual(a.replayed, b.replayed);
  await f.close();
  await f.start();
  assert.equal((await patch(pin, true, "pin-restore")).replayed, true);
  for (const base of lists) assert.equal((await list(base, "codex", 1))[0].id, "codex:legacy");
  await writeFile(join(home, ".codex-global-state.json"), JSON.stringify({ "pinned-thread-ids": [] }));
  for (const base of lists) {
    const [first] = await list(base, "codex", 1);
    assert.equal(first.id, "codex:recent-110");
    assert.equal(first.pinned, false);
  }
  await patch(pin, true, "pin-final");
  for (const base of lists) {
    const [first] = await list(base, "all", 1);
    assert.equal(first.id, key);
    assert.equal(first.pinSource, "mobile");
  }
  await f.close();
  await f.start({ holdSessionWrites: true });
  const held = await detail(pin);
  assert.deepEqual([held.pinned, held.canPin], [true, false]);
  await patch(pin, false, "pin-held-write", 503);
  assert(relayPermitted("PATCH", pin) && relayPermitted("GET", lists[1]));
  assert(!relayPermitted("POST", pin) && !relayPermitted("PATCH", pin + "?unsafe=1"));
});

async function subscribe(fetcher,route,after) {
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
  const fromNotice = await trace(live.data.id);
  assert.equal(fromNotice.availability, "recorded");
  assert.ok(fromNotice.tools.some((item) => item.title === "运行 Python 脚本"));
  assert.deepEqual(fromNotice.tools, (await trace("m34")).tools);
  for (const id of ["codex-notice-call-rejected", "codex-notice-call-other"]) {
    assert.equal((await trace(id)).availability, "unavailable");
  }
  await appendFile(f.codexLog, jsonl([row("user", "下一轮", "next-user", 36),
    row("assistant", "直接回复", "no-tools", 37)]));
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


test("ISS-319 Antigravity keeps an applied send visible while native planner text streams", { timeout: 15000 }, async (t) => {
  const root = await mkdtemp(join(evidenceRoot, "ag-stream-"));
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
  assert(terminal.received - endedAt < 400);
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

test("a waiting dispatch cannot stall same-turn steering, and old applied receipts stop polling", async (t) => {
  const dir = await mkdtemp(join(evidenceRoot, "delivery-lanes-"));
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

test("authentication, summaries, paging and truncation on real file and DB boundaries", async (t) => {
  const f=await fixture(t);
  assert.equal((await fetch(f.url()+"/api/health")).status,401);
  assert.equal((await fetch(f.url()+"/api/agents/sessions")).status,401);
  const health=await (await f.fetcher("/api/health")).json();
  assert.equal(health.app,"agent-pocket-gateway");
  assert(Object.values(health.adapters).every((value)=>value.ready));
  const list=await (await f.fetcher("/api/agents/sessions")).json();
  assert.deepEqual(new Set(list.sessions.map((item)=>item.agent)),new Set(["codex","antigravity"]));
  assert(list.sessions.every((item)=>item.preview.length<=120 && !("messages" in item)));
  const name="codex:"+id;
  const first=await (await f.fetcher(path(name))).json();
  assert.deepEqual(first.messages.map((item)=>item.id),Array.from({length:20},(_,i)=>"m"+(i+7)));
  assert.equal(first.messages.at(-1).text.length,12000);
  assert.equal(first.messages.at(-1).truncated,true);
  const old=await (await f.fetcher(path(name)+"?before="+first.nextBefore)).json();
  assert.deepEqual(old.messages.map((item)=>item.id),Array.from({length:7},(_,i)=>"m"+i));
  assert.equal(old.nextBefore,null);
  assert.equal((await f.fetcher(path("antigravity:"+agId)+"?before="+first.nextBefore)).status,400);
  const ag=await (await f.fetcher(path("antigravity:"+agId))).json();
  assert.deepEqual(ag.messages.map((item)=>item.role),["user","assistant"]);
  assert.equal(ag.session.writable,false);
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

test("Antigravity bridge enables mobile sends once registered", async (t) => {
  const f = await fixture(t);
  const ag = "antigravity:" + agId;
  assert.equal((await f.send(ag, "send", "no-bridge")).status, 409);
  assert.equal((await (await f.fetcher(path("codex:" + id, "stop"), { method: "POST" })).json()).stopped, false);
  await f.close();
  await f.start({ antigravityBridge: { url: f.bridge, sessions: new Set([agId]) } });
  assert.equal((await (await f.fetcher(path(ag))).json()).session.writable, true);
  assert.equal((await f.send(ag, "hello from mobile", "ag-1")).status, 202);
  assert.deepEqual(f.taps.antigravity, [{ text: "[来自手机 AgentPocket]\nhello from mobile", clientOpId: "ag-1" }]);
});
test("SSE merges message updates, replays exact missed suffix after restart and sends heartbeat", {timeout:12000}, async (t) => {
  const f=await fixture(t);
  const name="codex:"+id;
  const initial=await (await f.fetcher(path(name))).json();
  const xml = "<environment_context>fixture</environment_context>";
  const internal = row("user", xml, "hidden-context", 30);
  const quoted = row("user", xml + "\nThis was visible in my chat.", "user-report", 30);
  internal.payload.internal_chat_message_metadata_passthrough = { content_item_kinds: ["environments.environment_context"] };
  quoted.payload.internal_chat_message_metadata_passthrough = { content_item_kinds: ["user.text"] };
  // Commit all four JSONL lines before opening the SSE poll loop so Linux ext4 4KB page-boundary
  // writes cannot expose `ab` (page 10) before `abc` (straddling page 10->11) to a concurrent stat().
  await appendFile(f.codexLog,jsonl([
    internal,
    row("assistant","a","stream-1",30,"in_progress"),
    row("assistant","ab","stream-1",30,"in_progress"),
    row("assistant","abc","stream-1",30),
  ]));
  const s=await subscribe(f.fetcher,path(name,"stream"),initial.latestEventId);
  t.after(s.close);
  const first=await s.next("message");
  assert.equal(first.data.text,"abc");
  assert.equal(first.data.status,"final");
  await s.next("status");
  assert((await s.next("ping", kind => assert.notEqual(kind, "message"))).data.t>0);
  await appendFile(f.codexLog,jsonl([quoted]));
  assert.equal((await s.next("message")).data.id,"user-report");
  const refreshed=await (await f.fetcher(path(name))).json();
  assert(!refreshed.messages.some(({id})=>id==="hidden-context"));
  assert.equal(refreshed.messages.at(-1).text, quoted.payload.content[0].text);
  s.close();
  await appendFile(f.codexLog,jsonl([row("assistant","d","stream-2",31)]));
  await f.close();
  await f.start();
  const restored=await subscribe(f.fetcher,path(name,"stream"),refreshed.latestEventId);
  t.after(restored.close);
  assert.equal((await restored.next("message")).data.id,"stream-2");

  const ag=await (await f.fetcher(path("antigravity:"+agId))).json();
  const as=await subscribe(f.fetcher,path("antigravity:"+agId,"stream"),ag.latestEventId);
  t.after(as.close);
  await as.next("status");
  const partial=JSON.stringify({source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(36),step_index:13,content:"new Antigravity reply"});
  await appendFile(f.agLog,partial.slice(0,-2));
  await new Promise((done)=>setTimeout(done,225));
  await appendFile(f.agLog,partial.slice(-2)+"\n");
  assert.equal((await as.next("message")).data.text,"new Antigravity reply");
});

test("Codex matches original input to a different native queue ticket after restart", async () => {
  await mkdir(evidenceRoot, { recursive: true });
  const root = await mkdtemp(join(evidenceRoot, "codex-receipt-"));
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
  await mkdir(evidenceRoot,{recursive:true});
  const root=await mkdtemp(join(evidenceRoot,"ops-"));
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

test("native and legacy desktop attachment mappings pin only attachment IDs after restart", async (t) => {
  const f = await fixture(t);
  const session = "codex:" + id;
  const upload = async (name) => {
    const res = await f.fetcher("/api/attachments", { method: "POST", body: "fixture content",
      headers: { "content-type": "image/png", "x-attachment-name": name, "x-attachment-session": session } });
    assert.equal(res.status, 201);
    return (await res.json()).attachment.id;
  };
  const older = await upload("legacy.png");
  const first = await upload("first.png");
  const second = await upload("second.png");
  await f.close();
  const directory = join(f.root, "gateway", "attachments");
  const files = await attachmentStorage(directory);
  const [legacy, a, b] = files.resolve([older, first, second], session);
  files.rememberDesktop(session, filePrompt("legacy", [legacy]), "legacy", [legacy]);
  files.rememberDesktop(session, "captured", "caption from first attachment", [a], "P-5");
  files.rememberDesktop(session, "captured", "   ", [b], "P-6");
  files.close();
  const db = new DatabaseSync(join(directory, "index.sqlite"));
  db.exec("DELETE FROM retained_attachment");
  db.close();
  const restored = await attachmentStorage(directory);
  try {
    assert.equal(restored.desktop(session, filePrompt("legacy", [legacy])).attachments[0].id, older);
    assert.equal(restored.desktop(session, "captured", "P-5").attachments[0].id, first);
    const native = restored.desktop(session, "captured\n", "P-6");
    assert.equal(native.text, "   ");
    assert.equal(native.attachments[0].id, second);
    assert.equal(restored.desktop(session, "captured", "P-7"), undefined);
  } finally { restored.close(); }
  const inspected = new DatabaseSync(join(directory, "index.sqlite"), { readOnly: true });
  try {
    assert.deepEqual(inspected.prepare("SELECT id FROM retained_attachment ORDER BY id").all().map(row => row.id),
      [older, first, second].sort());
  } finally { inspected.close(); }
});

test("mobile attachments keep their bytes, original message and operation across restart", async (t) => {
  const f = await fixture(t);
  const session = "codex:" + id;
  const bytes = Buffer.from("需要审核的附件\n", "utf8");
  const upload = await f.fetcher("/api/attachments", {
    method: "POST", body: bytes, headers: {
      "content-type": "text/plain", "x-attachment-name": encodeURIComponent("验收说明.txt"),
      "x-attachment-session": session,
    },
  });
  assert.equal(upload.status, 201);
  const { attachment: item } = await upload.json();
  assert.equal(item.name, "验收说明.txt");
  assert.equal(item.byteLength, bytes.length);
  assert.equal(item.localPath, undefined);
  const wrongSession = await f.fetcher(path("antigravity:other-session"), {
    method:"POST", body: JSON.stringify({operationId:"bad-scope", attachments:[item.id]}),
  });
  assert.equal(wrongSession.status, 404);
  assert.equal((await fetch(f.url()+item.url)).status, 401);
  const downloaded = await f.fetcher(item.url);
  assert.equal(downloaded.headers.get("content-type"), "text/plain");
  assert.deepEqual(Buffer.from(await downloaded.arrayBuffer()), bytes);
  const input = { operationId:"mobile-paper", text:"", attachments:[item.id] };
  const submit = (value) => f.fetcher(path(session), {method:"POST", body:JSON.stringify(value)});
  const before = await (await f.fetcher(path(session))).json();
  const send = await submit(input);
  assert.equal(send.status, 202);
  const receipt = await send.json();
  const [native] = (await readFile(f.queue, "utf8")).trim().split("\n").map(JSON.parse);
  assert.match(native.text, /验收说明\.txt.+\.txt/);
  await appendFile(f.codexLog, jsonl([row("user",native.text,"media-native",28)]));
  const replay = await subscribe(f.fetcher,path(session,"stream"),before.latestEventId);
  try {
    const event = await replay.next("message");
    const visible = event.data.message ?? event.data;
    assert.equal(visible.attachments[0].id, item.id);
    assert.equal(visible.text, "");
  } finally { replay.close(); }
  await f.close();
  await f.start();
  assert.equal((await (await submit(input)).json()).reference, receipt.reference);
  assert.equal((await submit({...input, text:"another original"})).status, 409);
  const page = await (await f.fetcher(path(session))).json();
  const media = page.messages.at(-1);
  assert.equal(media.id, "media-native");
  assert.equal(media.text, "");
  assert.equal(media.attachments[0].id,item.id);
  assert.equal((await readFile(f.queue,"utf8")).trim().split("\n").length,1);
});
test("relay upload resumes by acknowledged bytes and produces one session-bound attachment", async (t) => {
  const f = await fixture(t);
  const operationId = randomUUID();
  const sessionId = "codex:" + id;
  const bytes = Buffer.alloc(96 * 1024, 61);
  bytes[65536] = 44;
  const name = "断线续传.txt";
  const upload = async (body, status = 200) => {
    const response = await f.fetcher("/api/attachments/relay", { method: "POST",
      body: JSON.stringify({ operationId, ...body }) });
    const data = await response.json();
    assert.equal(response.status, status, JSON.stringify(data));
    return data;
  };
  const start = { action: "begin", name, sessionId, mediaType: "text/plain", byteLength: bytes.length,
    sha256: createHash("sha256").update(bytes).digest("hex") };
  const first = { action: "append", offset: 0, data: bytes.subarray(0, 65536).toString("base64") };
  assert.equal((await upload(start)).received, 0);
  assert.equal((await upload(first)).received, 65536);

  await f.close();
  await f.start();
  assert.equal((await upload(start)).received, 65536);
  assert.equal((await upload(first)).received, 65536);
  assert.equal((await upload({ ...first, data: Buffer.alloc(65536).toString("base64") }, 409)).error, "UPLOAD_OFFSET");
  await upload({ ...start, sessionId: "antigravity:" + agId }, 409);
  await upload({ action: "finish" }, 409);
  await upload({ action: "append", offset: 65536, data: bytes.subarray(65536).toString("base64") });
  const { attachment } = await upload({ action: "finish" });
  assert.equal(attachment.kind, "file");
  assert.equal(attachment.name, name);
  assert.equal((await upload({ action: "finish" })).attachment.id, attachment.id);
  assert.equal((await upload(start)).attachment.id, attachment.id);
  assert.deepEqual(Buffer.from(await (await f.fetcher(attachment.url)).arrayBuffer()), bytes);
  const message = { operationId: randomUUID(), attachments: [attachment.id] };
  const submit = (session, input) => f.fetcher(path(session), { method: "POST", body: JSON.stringify(input) });
  const other = await submit("antigravity:" + agId, message);
  assert.equal(other.status, 404);
  const conflict = await submit(sessionId, message);
  assert.equal(conflict.status, 409);
  assert.equal((await conflict.json()).error, "OP_CONFLICT");
  const accepted = await submit(sessionId, { ...message, operationId: randomUUID() });
  assert.equal(accepted.status, 202);
  assert((await readFile(f.queue, "utf8")).includes(name));
});

test("multipart attachment succeeds and a streaming over-limit upload leaves no committed file", async (t) => {
  const f = await fixture(t);
  const form = new FormData();
  form.append("file", new Blob(["same bytes"], {type:"text/plain"}), "a.txt");
  const upload = await f.fetcher("/api/attachments",{method:"POST",body:form});
  assert.equal(upload.status,201);
  const {attachment} = await upload.json();
  assert.equal(await (await f.fetcher(attachment.url)).text(),"same bytes");
  let m = 0;
  const stream = new ReadableStream({pull(c) {
    if (m++ < 21) c.enqueue(new Uint8Array(1024 * 1024));
    else c.close();
  }});
  const rejected = await f.fetcher("/api/attachments",{method:"POST",duplex:"half",body:stream, headers:{
    "content-type":"application/octet-stream","x-attachment-name":"over.bin",
  }});
  assert.equal(rejected.status,413);
  assert.equal((await rejected.json()).error,"ATTACHMENT_TOO_LARGE");
});

test("known partial output streams real suffixes, and reconnect restores through a whole message", async (t) => {
  const f = await fixture(t);
  const session = "codex:" + id;
  const current = await (await f.fetcher(path(session))).json();
  const status = (type) => ({type:"event_msg",timestamp:at(27),payload:{type}});
  const response = row("assistant", "你", "same", 28, "in_progress");
  const live = await subscribe(f.fetcher,path(session,"stream"),current.latestEventId);
  let reconnect;
  try {
    await appendFile(f.codexLog,jsonl([status("task_started"),response]));
    const first = await live.next("message");
    assert.equal(first.data.text,"你");
    await appendFile(f.codexLog,jsonl([row("assistant", "你好👋", "same", 29,"in_progress")]));
    const delta = await live.next("delta");
    assert.equal(delta.data.append,"好👋");
    assert.equal(delta.data.id,"same");
    reconnect = await subscribe(f.fetcher,path(session,"stream"),first.id);
    const replay = await reconnect.next("message");
    assert.equal(replay.data.text,"你好👋");
    assert.equal(replay.data.id,"same");
    await appendFile(f.codexLog,jsonl([row("assistant", "你好👋，到啦", "same",30),status("task_complete")]));
    const completed = await live.next("message");
    assert.equal(completed.data.text,"你好👋，到啦");
    let frame;
    do { frame=await live.next("telemetry"); } while (frame.data.phase !== "final");
    assert.equal(frame.data.basis,"gateway");
    assert.equal(frame.data.chars,6);
    assert(frame.data.ttfbMs >= 0 && frame.data.upstreamLatencyMs >= 0);
    const perf = await (await f.fetcher("/api/metrics")).json();
    assert.equal(perf.streams.active,2);
    assert.equal(perf.streams.totalOpened,2);
    assert(perf.memory.rssMb>0);
    assert(perf.http.totalRequests >= 1);
    assert(perf.streams.avgTtfbMs >= 0);
  } finally { reconnect?.close(); live.close(); }
});

test("attachment retention reclaims expired drafts, and preserves on-the-wire originals", async (t) => {
  let now = Date.UTC(2026, 10, 22);
  const opts = { attachmentsQuotaBytes: 20, attachmentClock: () => now };
  const f = await fixture(t,opts);
  const session = "codex:" + id;
  async function upload(name) {
    return f.fetcher("/api/attachments", { method:"POST", body:"abcdef",
      headers:{"x-attachment-name":name,"content-type":"text/plain"} });
  }
  const sent = (await (await upload("sent.txt")).json()).attachment;
  const d1 = (await (await upload("draft1.txt")).json()).attachment;
  const d2 = (await (await upload("draft2.txt")).json()).attachment;
  const post = await f.fetcher(path(session),{method:"POST",body:JSON.stringify({
    operationId:"retain-sent",text:"attached",attachments:[sent.id],
  })});
  assert.equal(post.status,202);
  const capped = await upload("not-admitted.txt");
  assert.equal(capped.status,507);
  for (const item of [sent,d1,d2]) assert.equal(await (await f.fetcher(item.url)).text(),"abcdef");
  await f.close();
  await f.start(opts);
  now += 25 * 60 * 60 * 1000;
  const admitted = await upload("next.txt");
  assert.equal(admitted.status,201);
  assert.equal((await f.fetcher(d1.url)).status,404);
  assert.equal((await f.fetcher(d2.url)).status,404);
  assert.equal(await (await f.fetcher(sent.url)).text(),"abcdef");
  const sessions = (await (await f.fetcher("/api/agents/sessions")).json()).sessions;
  assert(!sessions.find(p=>p.id===session).capabilities.includes("emergencyStop"));
});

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

test("registered Codex turn is available in snapshots before the stream connects", async (t) => {
  const f = await fixture(t, { codexStopSessions: [id] });
  const sessionId = "codex:" + id;
  const active = "current-codex-turn";
  await appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: at(28),
    payload: { type: "task_started", turn_id: active } }]));
  const toolResult = { type: "response_item", timestamp: at(28),
    payload: { type: "function_call_output", call_id: "large-output", output: "x".repeat(320 * 1024) } };
  await appendFile(f.codexLog, jsonl([toolResult]));
  const list = async () => {
    const data = await (await f.fetcher("/api/agents/sessions?agent=codex")).json();
    return data.sessions.find((item) => item.id === sessionId);
  };
  const summary = await list();
  const page = await (await f.fetcher(path(sessionId))).json();
  assert.equal(summary.status, "running");
  assert.ok(summary.capabilities.includes("steer"));
  assert.equal(summary.currentTurnId, active);
  assert.equal(page.session.currentTurnId, active);
  assert.equal(page.session.status, summary.status);
  await appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: at(29),
    payload: { type: "task_complete", turn_id: active } }]));
  const finished = await list();
  assert.equal(finished.status, "idle");
  assert.equal(finished.currentTurnId, null);
});

test("Codex immediate selection survives idle and a desktop owner that replies after the page budget", { timeout: 12000 }, async (t) => {
  const f = await fixture(t);
  const token = "a".repeat(64);
  const controlFile = join(f.root, "desktop-control.json");
  const tokenFile = join(f.root, "desktop-auth");
  const sessionId = "codex:" + id;
  const turn = "current-native-turn";
  const delivered = [];
  const newTurns = [];
  let nativeTurn;
  const owner = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res, 401, {});
    if (req.url === "/status") return response(res, 200, { initialized: true });
    const parts = [];
    for await (const part of req) parts.push(part);
    const { method, params } = JSON.parse(Buffer.concat(parts));
    if (method === "thread/read") return response(res, 200, { result: {
      thread: { id, model: "test-model", status: { type: nativeTurn ? "active" : "idle" } }
    } });
    if (method === "thread/turns/list") {
      await new Promise(resolve => setTimeout(resolve, 380));
      return response(res, 200, { result: { data: [{ id: nativeTurn, status: "inProgress" }] } });
    }
    if (method === "thread/queue/add") {
      newTurns.push(params);
      return response(res, 200, { result: { queuedSubmission: { id: "attachment-ticket" } } });
    }
    if (method === "thread/queue/start") {
      assert.equal(params.queuedSubmissionId, "attachment-ticket");
      return response(res, 200, { result: { turn: { id: "attachment-turn" } } });
    }
    if (method === "turn/steer") {
      delivered.push(params);
      return response(res, 200, { result: { turnId: params.expectedTurnId } });
    }
    return response(res, 422, {});
  });
  t.after(owner.close);
  await writeFile(tokenFile, token);
  await writeFile(controlFile, JSON.stringify({ port: Number(new URL(owner.url).port) }));
  await f.close();
  await f.start({ codexNativeDesktop: { sessions: [id], controlFile, tokenFile } });
  const page = async () => (await f.fetcher(path(sessionId))).json();
  const idle = await page();
  assert.deepEqual(idle.session.sendModes.immediate,
    { wireMode: "steer", supported: true, available: true, target: "new_turn" });
  assert.equal(idle.session.sendModes.wait.available, true);
  const { attachment } = await (await f.fetcher("/api/attachments", { method: "POST", body: Buffer.from("iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", "base64"),
    headers: { "content-type": "image/png", "x-attachment-name": "codex-photo.png", "x-attachment-session": sessionId } })).json();
  const withImage = { operationId: "batch-001-codex-image", text: "See image", mode: "steer", attachments: [attachment.id] };
  const imageSend = payload => f.fetcher(path(sessionId), { method: "POST", body: JSON.stringify(payload) });
  assert.equal((await (await imageSend(withImage)).json()).receiptState, "applied");
  assert.equal((await imageSend(withImage)).status, 202);
  assert.equal(newTurns.length, 1);
  assert.match(newTurns[0].input[0].text, /See image/);
  assert.equal(newTurns[0].input[1].type, "localImage");
  assert.deepEqual(await readFile(newTurns[0].input[1].path), Buffer.from("iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", "base64"));
  assert.equal(newTurns[0].clientUserMessageId, withImage.operationId);
  assert.equal((await imageSend({ ...withImage, attachments: [] })).status, 409);
  const stream = await subscribe(f.fetcher, path(sessionId, "stream"), idle.latestEventId);
  t.after(stream.close);
  assert.deepEqual((await stream.next("status")).data.sendModes.immediate, idle.session.sendModes.immediate);
  nativeTurn = turn;
  await appendFile(f.codexLog, jsonl([
    { type: "event_msg", timestamp: at(28), payload: { type: "task_started", turn_id: turn } },
    row("assistant", "Already displayed", "visible-first", 29)
  ]));
  const syncing = await stream.next("status");
  assert.deepEqual(syncing.data.sendModes.immediate,
    { wireMode: "steer", supported: true, available: false, reasonCode: "TURN_SYNCING" });
  const active = await stream.next("status");
  assert.deepEqual(active.data.sendModes.immediate,
    { wireMode: "steer", supported: true, available: true, expectedTurnId: turn });
  const snapshot = await page();
  assert.deepEqual(snapshot.session.sendModes.immediate, active.data.sendModes.immediate);
  assert(snapshot.messages.some(message => message.id === "visible-first"));
  const send = (operationId, expectedTurnId) => f.fetcher(path(sessionId), {
    method: "POST", body: JSON.stringify({ operationId, expectedTurnId, text: "Add this to the current turn", mode: "steer" }),
  });
  const busyImage = { ...withImage, operationId: "batch-001-codex-busy-image", expectedTurnId: turn, text: "" };
  const imageResult = await imageSend(busyImage);
  assert.equal(imageResult.status, 202);
  assert.equal((await imageResult.json()).receiptState, "applied");
  assert.equal((await imageSend(busyImage)).status, 202);
  const conflicting = await imageSend({ ...busyImage, text: "Changed payload" });
  assert.equal(conflicting.status, 409);
  assert.equal((await conflicting.json()).error, "OP_CONFLICT");
  assert.equal(delivered.length, 1);
  assert.equal(delivered[0].expectedTurnId, turn);
  assert.equal(delivered[0].clientUserMessageId, busyImage.operationId);
  assert.match(delivered[0].input[0].text, /请看这份附件。$/);
  assert.equal(delivered[0].input[1].type, "localImage");
  assert.deepEqual(await readFile(delivered[0].input[1].path), Buffer.from("iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", "base64"));
  const exported = row("user", delivered[0].input[0].text, "busy-attachment", 29);
  exported.payload.content.push({ type: "input_image", image_url: delivered[0].input[1].path });
  await appendFile(f.codexLog, jsonl([exported]));
  const saved = (await page()).messages.find(message => message.id === "busy-attachment");
  assert.equal(saved?.text, "");
  assert.deepEqual(saved?.attachments.map(item => item.id), [attachment.id]);
  const otherUpload = await f.fetcher("/api/attachments", { method: "POST", body: "other image",
    headers: { "content-type": "image/png", "x-attachment-name": "other.png",
      "x-attachment-session": "antigravity:" + agId } });
  assert.equal(otherUpload.status, 201);
  const otherItem = (await otherUpload.json()).attachment;
  const wrongScope = await imageSend({ ...busyImage, operationId: "codex-attachment-other-session", attachments: [otherItem.id] });
  assert.equal(wrongScope.status, 404);
  assert.equal((await wrongScope.json()).error, "ATTACHMENT_NOT_FOUND");
  assert.equal(delivered.length, 1);
  const changed = await imageSend({ ...withImage, operationId: "batch-001-codex-image-turn-changed" });
  assert.equal(changed.status, 409);
  assert.equal((await changed.json()).error, "TURN_CHANGED");
  assert.equal(newTurns.length, 1);
  const wrong = await imageSend({ ...busyImage, operationId: "p89-wrong-turn", expectedTurnId: "old-turn" });
  assert.equal(wrong.status, 409);
  assert.equal((await wrong.json()).error, "TURN_CHANGED");
  const hit = await send("p89-current-turn", turn);
  assert.equal(hit.status, 202);
  assert.equal((await hit.json()).receiptState, "applied");
  assert.equal((await send("p89-current-turn", turn)).status, 202);
  assert.equal(delivered.length, 2);
  assert.equal(delivered[1].expectedTurnId, turn);
  assert.equal(await readFile(f.queue, "utf8").catch(() => ""), "");
  nativeTurn = undefined;
  await appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: at(30),
    payload: { type: "task_complete", turn_id: turn } }]));
  assert.deepEqual((await stream.next("status")).data.sendModes.immediate, idle.session.sendModes.immediate);
  stream.close();
});

test("a loaded Codex turn can receive immediate input before its background rollout catches up", { timeout: 10000 }, async (t) => {
  const f = await fixture(t);
  const token = "b".repeat(64);
  const controlFile = join(f.root, "background-control.json");
  const tokenFile = join(f.root, "background-auth");
  const sessionId = "codex:" + id;
  const nativeTurn = "background-actual-turn";
  let loaded = true;
  let turnVisible = true;
  let observedInput;
  const server = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res, 401, {});
    if (req.url === "/status") return response(res, 200, { initialized: true });
    const bytes = [];
    for await (const part of req) bytes.push(part);
    const { method, params } = JSON.parse(Buffer.concat(bytes));
    if (method === "thread/read") {
      return response(res, 200, { result: { thread: { id, status: { type: loaded ? "active" : "notLoaded" } } } });
    }
    if (method === "thread/turns/list") {
      return response(res, 200, { result: { data: turnVisible ? [{ id: nativeTurn, status: "inProgress" }] : [] } });
    }
    if (method === "turn/steer") {
      observedInput = params;
      return response(res, 200, { result: { turnId: params.expectedTurnId } });
    }
    return response(res, 422, {});
  });
  t.after(server.close);
  const terminal = (turnId) => ({ type: "event_msg", timestamp: at(28), payload: { type: "task_complete", turn_id: turnId } });
  await appendFile(f.codexLog, jsonl([terminal("previous-background-turn")]));
  await writeFile(tokenFile, token);
  await writeFile(controlFile, JSON.stringify({ port: Number(new URL(server.url).port) }));
  await f.close();
  await f.start({ codexNativeDesktop: { sessions: [id], controlFile, tokenFile } });
  const current = async () => (await f.fetcher(path(sessionId))).json();
  const history = await current();
  assert.equal(history.session.status, "running");
  assert.deepEqual(history.session.sendModes.immediate,
    { wireMode: "steer", supported: true, available: true, expectedTurnId: nativeTurn });
  const stream = await subscribe(f.fetcher, path(sessionId, "stream"), history.latestEventId);
  t.after(stream.close);
  assert.deepEqual((await stream.next("status")).data.sendModes.immediate, history.session.sendModes.immediate);
  const sent = await f.fetcher(path(sessionId), { method: "POST", body: JSON.stringify({
    operationId: "p8c-background-turn", mode: "steer", expectedTurnId: nativeTurn, text: "Adjust the running turn",
  }) });
  assert.equal(sent.status, 202);
  assert.equal((await sent.json()).nativeRef, nativeTurn);
  assert.equal(observedInput.threadId, id);
  assert.equal(observedInput.expectedTurnId, nativeTurn);
  turnVisible = false;
  const blocked = await f.fetcher(path(sessionId), {method:"POST", body:JSON.stringify({
    operationId:"iss030-native-active-without-id", mode:"steer", text:"This must not be queued",
  })});
  assert.equal(blocked.status, 409);
  assert.equal((await blocked.json()).reasonCode, "TURN_CHANGED");
  turnVisible = true;
  await appendFile(f.codexLog, jsonl([terminal(nativeTurn)]));
  const finished = await current();
  assert.equal(finished.session.status, "idle");
  assert.equal(finished.session.sendModes.immediate.target, "new_turn");
  loaded = false;
  stream.close();
});

test("Codex discovery enrolls the chosen live turn on first steer and clears stale activity", async (t) => {
  const token = "fixture-control-token";
  const f = await fixture(t, { codexStopDiscover: true, controlToken: token });
  const session = "codex:" + id;
  const turn = "desktop-discovered-turn";
  await appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: at(28),
    payload: { type: "task_started", turn_id: turn } }]));
  const before = await (await f.fetcher(path(session))).json();
  assert.ok(before.session.capabilities.includes("steer"));
  assert.equal(before.session.currentTurnId, turn);
  assert.deepEqual(JSON.parse(await readFile(f.configFile, "utf8")).codexStopSessions, []);
  const input = { text: "Follow up inside this turn", mode: "steer", expectedTurnId: turn,
    operationId: "discovered-steer-operation-01" };
  const send = () => f.fetcher(path(session), { method: "POST", body: JSON.stringify(input) });
  const offer = await send();
  assert.equal(offer.status, 202);
  const receipt = await offer.json();
  assert.equal((await (await send()).json()).reference, receipt.reference);
  assert.deepEqual(JSON.parse(await readFile(f.configFile, "utf8")).codexStopSessions, [id]);
  const claim = () => f.fetcher("/__agent_pocket/codex-stop", {
    method: "POST", headers: { "X-Pocket-Control": token },
    body: JSON.stringify({ sessionId: id, turnId: turn })
  });
  assert.match((await (await claim()).json()).continuation, /Follow up inside this turn/);
  assert.equal((await (await claim()).json()).continuation, undefined);

  const old = new Date(Date.now() - 2 * 60 * 60 * 1000);
  await utimes(f.codexLog, old, old);
  const stale = await (await f.fetcher(path(session))).json();
  assert.equal(stale.session.status, "unknown");
  assert.equal(stale.session.currentTurnId, null);
  await appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: at(29),
    payload: { type: "task_complete", turn_id: turn } }]));
  await utimes(f.codexLog, old, old);
  const finished = await (await f.fetcher(path(session))).json();
  assert.equal(finished.session.status, "idle");
  assert.equal(finished.session.currentTurnId, null);
});


test("standalone control reads, sends, confirms, and streams with mobile config present", { timeout: 12000 }, async t => {
  const f = await fixture(t, { appReleaseDirectory: "unread-releases" }, createAgentControl);
  const session = "codex:" + id;
  const health = await (await f.fetcher("/api/health")).json();
  assert.deepEqual(Object.keys(health.adapters).sort(), ["antigravity", "codex"]);
  for (const route of ["/api/timeline", "/api/timeline?view=notifications", "/api/app/updates/current", "/api/app/ui-config"]) {
    assert.equal((await f.fetcher(route)).status, 404, route);
  }
  const sessions = await (await f.fetcher("/api/agents/sessions")).json();
  assert(sessions.sessions.some(row => row.id === session));
  const first = await (await f.fetcher(path(session))).json();
  assert(first.messages.length > 0);
  const s = await subscribe(f.fetcher,path(session,"stream"),first.latestEventId);
  t.after(s.close);
  await s.next("status");
  await appendFile(f.codexLog,jsonl([row("assistant","standalone update","standalone-frame",30)]));
  assert.equal((await s.next("message")).data.id,"standalone-frame");
  s.close();
  assert.equal((await f.send(session,"standalone dispatch","direct-standalone-fixture")).status,202);
  const receipt = await f.fetcher("/api/operations/direct-standalone-fixture");
  assert.equal(receipt.status,200);
  assert.equal((await receipt.json()).sessionId, session);
});


test("mobile composition still exposes releases, UI config and their SSE events", { timeout: 12000 }, async t => {
  const f = await fixture(t);
  await f.close();
  const snapshots = join(f.root, "app-releases");
  await mkdir(snapshots);
  const version = {
    packageName: "com.agentpocket.app", versionName: "fixture", versionCode: 99, bytes: 3,
    sha256: "a".repeat(64), signerSha256: "b".repeat(64), publishedAt: at(1),
  };
  const ui = { schema: 1, revision: 7, grant: {payload:"x", signature:"y"}, config: {payload:"x", signature:"z"} };
  await Promise.all([
    writeFile(join(snapshots, "current.json"), JSON.stringify(version)),
    writeFile(join(snapshots, "99.json"), JSON.stringify(version)),
    writeFile(join(snapshots, "99.apk"), "apk"),
    writeFile(join(snapshots, "ui-config.json"), JSON.stringify(ui)),
  ]);
  await f.start({ appReleaseDirectory: snapshots });
  const current = await (await f.fetcher("/api/app/updates/current")).json();
  assert.equal(current.versionCode, 99);
  assert.equal(current.uiConfig.revision, 7);
  assert.equal((await f.fetcher(current.downloadPath, {method:"HEAD"})).status, 200);
  const s = await subscribe(f.fetcher, path("codex:"+id,"stream"));
  t.after(s.close);
  await s.next("status");
  assert.equal((await s.next("appUpdate")).data.versionCode, 99);
  assert.equal((await s.next("uiConfig")).data.revision, 7);
  const configPath = "/api/app/ui-config";
  const first = await f.fetcher(configPath);
  assert.equal(first.status, 200);
  assert.deepEqual((await first.json()).config, ui.config);
  const tag = first.headers.get("etag");
  assert.ok(tag, "UI config should support conditional reads");
  const headers = { "If-None-Match": tag };
  const cached = await f.fetcher(configPath, { headers });
  assert.equal(cached.status, 304);
  assert.equal(cached.headers.get("etag"), tag);
  assert.equal((await cached.arrayBuffer()).byteLength, 0);
  await writeFile(join(snapshots, "ui-config.json"), JSON.stringify({ ...ui, revision: 8 }));
  const updated = await f.fetcher(configPath, { headers });
  assert.equal(updated.status, 200);
  assert.notEqual(updated.headers.get("etag"), tag);
  assert.equal((await updated.json()).revision, 8);
});


test("both theme URL forms return the stable object's exact bounded bytes", async t => {
  const f = await fixture(t);
  await f.close();
  const releases = join(f.root, "theme-test");
  const objects = join(releases, "themes", "objects");
  await mkdir(objects, {recursive:true});
  const bytes = Buffer.from(JSON.stringify({ schema: 1, name: "fixture-theme", surfaces: { panel: "drawer" } }));
  const hash = createHash("sha256").update(bytes).digest("hex");
  const object = join(objects, hash + ".json");
  await writeFile(object, bytes);
  await f.start({appReleaseDirectory:releases});
  const route = "/api/app/themes/" + hash + ".json", dev = route+"?channel=dev";
  const response = await f.fetcher(dev);
  assert.equal(response.status,200);
  assert.equal(response.headers.get("content-type"),"application/json; charset=utf-8");
  assert.equal(Number(response.headers.get("content-length")),bytes.length);
  assert.deepEqual(Buffer.from(await response.arrayBuffer()),bytes);
  const etag = response.headers.get("etag");
  assert.equal(etag,'"'+hash+'"');
  const same = await f.fetcher(dev,{headers:{"If-None-Match":etag}});
  assert.equal(same.status,304);
  assert.equal((await same.arrayBuffer()).byteLength,0);
  assert.equal((await fetch(f.url()+dev)).status,401);
  assert.deepEqual(Buffer.from(await (await f.fetcher(route)).arrayBuffer()), bytes);
  for (const target of [route+"?channel=dev&x=1", dev.replace(hash,hash.toUpperCase())])
    assert.equal((await f.fetcher(target)).status,404);
  assert.equal(relayPermitted("GET",dev),true);
  assert.equal(relayPermitted("GET",route),true);
  assert.equal(relayPermitted("POST",dev),false);
  assert.equal(relayPermitted("GET",route+"?channel=dev&x=1"),false);
  for (const replacement of [Buffer.alloc(bytes.length, 32), Buffer.alloc(65537, 32)]) {
    await writeFile(object,replacement);
    assert.equal((await f.fetcher(dev,{headers:{"If-None-Match":etag}})).status,503);
  }
});

test("legacy release URLs resolve to stable manifests, APKs, deltas and SSE events", async t => {
  const f = await fixture(t);
  await f.close();
  const root = join(f.root, "paired-releases");
  const dev = join(root, "dev");
  await mkdir(dev, { recursive: true });
  const stableHash = "d".repeat(64), devHash = "e".repeat(64);
  const apk = { packageName: "com.agentpocket.app", versionCode: 99, versionName: "99", publishedAt: at(1),
    signerSha256: "a".repeat(64), sha256: "b".repeat(64), bytes: 3, deltas: [{ sha256: stableHash, bytes: 2 }] };
  const envelope = value => ({ payload: Buffer.from(JSON.stringify(value)).toString("base64url"), signature: "fixture" });
  const config = (channel, revision) => {
    const scope = { channel, packageName: apk.packageName };
    return { schema: 1, channel, revision, grant: envelope(scope), config: envelope({ ...scope, revision }) };
  };
  const stableUi = config("stable", 2);
  const devUi = config("dev", 7);
  const devApk = { ...apk, versionCode: 100, channel: "dev", sha256: "c".repeat(64), deltas: [{ sha256: devHash, bytes: 2 }] };
  devApk.signedUpdate = { grant: devUi.grant, release: envelope({ ...devApk, downloadPath: "/api/app/updates/100/apk?channel=dev" }) };
  for (const [dir, record, ui, bytes, delta] of [[root, apk, stableUi, "rel", "rx"], [dev, devApk, devUi, "dev", "dx"]]) {
    const version = record.versionCode;
    await writeFile(join(dir, "current.json"), JSON.stringify(record));
    await writeFile(join(dir, version + ".json"), JSON.stringify(record));
    await writeFile(join(dir, "ui-config.json"), JSON.stringify(ui));
    await writeFile(join(dir, version + ".apk"), bytes);
    await writeFile(join(dir, version + "." + record.deltas[0].sha256 + ".bsdiff"), delta);
  }
  await f.start({ appReleaseDirectory: root });
  const current = "/api/app/updates/current", configPath = "/api/app/ui-config", query = "?channel=dev";
  const apkPath = "/api/app/updates/99/apk", deltaPath = "/api/app/updates/99/delta/" + stableHash;
  for (const target of [current, configPath, apkPath, deltaPath]) {
    const canonical = await f.fetcher(target);
    const alias = await f.fetcher(target + query);
    assert.equal(canonical.status, 200);
    assert.equal(alias.status, 200);
    assert.deepEqual(Buffer.from(await alias.arrayBuffer()), Buffer.from(await canonical.arrayBuffer()));
    const tag = canonical.headers.get("etag");
    assert.ok(tag);
    assert.equal(alias.headers.get("etag"), tag);
    assert.equal((await f.fetcher(target + query, { headers: { "If-None-Match": tag } })).status, 304);
    assert.equal((await fetch(f.url() + target + query)).status, 401);
    assert.equal((await f.fetcher(target + "?channel=typo")).status, 400);
  }
  const manifest = await (await f.fetcher(current + query)).json();
  assert.equal(manifest.channel, "stable");
  assert.equal(manifest.versionCode, 99);
  assert.equal(manifest.downloadPath, apkPath);
  assert.deepEqual(manifest.uiConfig, stableUi);
  const head = await f.fetcher(apkPath + query, { method: "HEAD" });
  assert.equal(head.status, 200);
  const range = await f.fetcher(apkPath + query, { headers: { "If-Range": head.headers.get("etag"), Range: "bytes=1-" } });
  assert.equal(range.status, 206);
  assert.equal(await range.text(), "el");
  assert.equal(await (await f.fetcher(deltaPath + query)).text(), "rx");
  for (const target of ["/api/app/updates/100/apk", "/api/app/updates/100/delta/" + devHash])
    assert.equal((await f.fetcher(target + query)).status, 404);
  const stream = await subscribe(f.fetcher, path("codex:" + id, "stream") + query);
  t.after(stream.close);
  await stream.next("status");
  const announcement = (await stream.next("appUpdate")).data;
  assert.equal(announcement.versionCode, 99);
  assert.equal(announcement.downloadPath, apkPath);
  assert.deepEqual((await stream.next("uiConfig")).data, stableUi);
  stream.close();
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
  assert.equal(discovered.platforms.length, 2);
  const codex = discovered.platforms.find(platform => platform.id === "codex");
  assert.equal(codex.ready, true);
  assert.equal(codex.capabilities.firstMessage, "after-create");
  assert.equal((await api("/api/app/updates/current")).status, 404);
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


test("receipt backoff gives later operations a turn even when earlier ones are unconfirmed", async t => {
  await mkdir(evidenceRoot, { recursive:true });
  const base = await mkdtemp(join(evidenceRoot, "receipt-backoff-"));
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


test("Codex expires silent exec runs and keeps their history outside the default directory", async t => {
  const f = await fixture(t);
  await f.close();
  const home = join(f.root, "codex");
  const index = new DatabaseSync(join(home, "state_5.sqlite"));
  index.exec("ALTER TABLE threads ADD COLUMN source TEXT");
  index.exec("ALTER TABLE threads ADD COLUMN cwd TEXT");
  const insert = index.prepare("INSERT INTO threads(id,title,rollout_path,updated_at,updated_at_ms,preview,archived,source,cwd) VALUES (?,?,?,?,?,'',0,?,?)");
  const time = Date.now();
  const seconds = Math.floor(time / 1000);
  const live = "exec-active";
  const silent = "exec-silent";
  const done = "exec-ended";
  const boundary = (type, id, time) => ({
    type: "event_msg", timestamp: new Date(time).toISOString(), payload: { type, turn_id: id + "-turn" },
  });
  for (const [key, offset, source] of [[done,3,"exec"],[silent,2,"exec"],[live,1,"exec"]]) {
    const file = join(home, "sessions", key + ".jsonl");
    const started = boundary("task_started", key, time - (key === live ? 10_000 : 241_000));
    const events = key === done ? [started, boundary("task_complete", key, time - 230_000)] : [started];
    await writeFile(file, jsonl(events));
    if (key === live) {
      const old = new Date(time - 241_000);
      await utimes(file, old, old);
    }
    insert.run(key, key, file, seconds + offset, (seconds + offset) * 1000, source,
      "D:/workspace/example-project/workspace");
  }
  index.prepare("UPDATE threads SET source='cli', updated_at=?, updated_at_ms=? WHERE id=?").run(seconds, seconds * 1000, id);
  index.close();
  const start = boundary("task_started", id, time - 241_000);
  await appendFile(f.codexLog, jsonl([start]));
  await f.start();
  const key = nativeId => "codex:" + nativeId;
  async function directory(base, opts) {
    const result = await f.fetcher(base + "/sessions?agent=codex&" + opts);
    assert.equal(result.status, 200);
    return (await result.json()).sessions;
  }
  const lookup = async (key, suffix) => {
    const res = await f.fetcher("/api/runtime/v1/sessions/" + encodeURIComponent(key) + suffix);
    assert.equal(res.status, 200);
    return await res.json();
  };
  const visible = await directory("/api/agents", "limit=2");
  assert.deepEqual(visible.map(({ id, status }) => [id,status]), [[key(live),"running"],[key(id),"running"]]);
  const extra = await directory("/api/runtime/v1", "limit=8&includeExec=true");
  assert.equal(extra.find(row => row.id === key(done)).status, "idle");
  assert.equal(extra.find(row => row.id === key(silent)).status, "unknown");
  for (const id of [key(silent), key(done)]) {
    const [status, page] = await Promise.all([lookup(id,"/status"),lookup(id,"/messages?limit=1")]);
    assert.equal(status.status, id === key(silent) ? "unknown" : "idle");
    assert.equal(page.session.status, status.status);
    assert.equal(status.currentTurnId, null);
  }
  await appendFile(join(home, "sessions", live + ".jsonl"), jsonl([boundary("task_complete", live, time)]));
  assert.deepEqual((await directory("/api/runtime/v1","limit=2")).map(row=>row.id),[key(id)]);
});

for (const initiallyObserved of [false, true]) test("Antigravity SSE uses transcript terminal when native observation " +
  (initiallyObserved ? "expires after a failed read" : "was never established"), { timeout: 7000 }, async t => {
  const location = await mkdtemp(join(evidenceRoot, "agy-unobserved-stream-"));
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

test("Codex SSE reports interrupt availability only while the native owner verifies the active turn", { timeout: 6500 }, async t => {
  const location = await mkdtemp(join(evidenceRoot, "codex-control-stream-"));
  const controlFile = join(location, "owner.json"), tokenFile = join(location, "owner.auth");
  const token = "b".repeat(64), turnId = "codex-active-native";
  let active = false;
  const owner = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return res.writeHead(401).end();
    if (req.url === "/status") return response(res, 200, { initialized: true, canInterrupt: true });
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const { method } = JSON.parse(Buffer.concat(chunks));
    if (method === "thread/read") return response(res, 200, { result: {
      thread: { id, model: "fixture", status: { type: active ? "active" : "idle" } },
    } });
    if (method === "thread/turns/list") return response(res, 200, { result: {
      data: [{ id: turnId, status: active ? "inProgress" : "completed" }],
    } });
    return response(res, 422, {});
  });
  t.after(owner.close);
  await writeFile(tokenFile, token);
  await writeFile(controlFile, JSON.stringify({ port: Number(new URL(owner.url).port) }));
  const f = await fixture(t, { codexNativeDesktop: { sessions: [id], controlFile, tokenFile } });
  const session = "codex:" + id;
  const head = await (await f.fetcher(path(session))).json();
  assert(!head.session.capabilities.includes("interruptTurn"));
  const sse = await subscribe(f.fetcher, path(session, "stream"), head.latestEventId);
  t.after(sse.close);
  const idle = (await sse.next("status")).data;
  assert(!idle.capabilities.includes("interruptTurn"));
  const append = type => appendFile(f.codexLog, jsonl([{ type: "event_msg", timestamp: new Date().toISOString(),
    payload: { type, turn_id: turnId } }]));
  active = true;
  await append("task_started");
  let live;
  do { live = (await sse.next("status")).data; } while (!live.capabilities.includes("interruptTurn"));
  assert.equal(live.currentTurnId, turnId);
  assert.equal(live.status, "running");
  active = false;
  await append("task_complete");
  let done;
  do { done = (await sse.next("status")).data; } while (done.capabilities.includes("interruptTurn"));
  assert.equal(done.status, "idle");
  assert.equal(done.currentTurnId, null);
});

test("ISS-030 Codex offline idle start keeps one operation, path attachment and active-turn guards", { timeout: 12000 }, async t => {
  const f = await fixture(t);
  const key = "codex:" + id;
  const routes = path(key);
  const registration = { sessions: [id], controlFile: join(f.root, "offline-ready.json"), tokenFile: join(f.root, "offline-token") };
  await f.close();
  await f.start({ codexNativeDesktop: registration });
  const boundary = (type, turn) => ({type: "event_msg", timestamp: new Date().toISOString(), payload: {type, turn_id: turn}});
  await appendFile(f.codexLog, jsonl([boundary("task_complete", "last-turn")]));
  const fetchJSON = route => f.fetcher(route).then(res => res.json());
  const direct = await fetchJSON(path(key, "status"));
  const page = await fetchJSON(routes);
  const catalogue = await fetchJSON("/api/agents/sessions?agent=codex");
  const offer = {wireMode: "steer", supported: true, available: true, target: "new_turn"};
  for (const view of [direct, page.session, catalogue.sessions.find(session => session.id === key)]) {
    assert.equal(view.status, "idle");
    assert.deepEqual(view.sendModes.immediate, offer);
  }
  const stream = await subscribe(f.fetcher, path(key, "stream"), page.latestEventId);
  t.after(stream.close);
  assert.deepEqual((await stream.next("status")).data.sendModes.immediate, offer);

  const file = await f.fetcher("/api/attachments", {method: "POST", body: "Offline attachment",
    headers: {"content-type": "text/plain", "x-attachment-name": "idle-proof.txt", "x-attachment-session": key},
  });
  assert.equal(file.status, 201);
  const {attachment} = await file.json();
  const input = {operationId: "iss030-offline-idle-image", mode: "steer", text: "Inspect the image", attachments: [attachment.id]};
  const submit = (change = {}) => f.fetcher(routes, {method: "POST", body: JSON.stringify({...input, ...change})});
  const responses = await Promise.all([submit(), submit()]);
  assert.deepEqual(responses.map(r => r.status), [202, 202]);
  const [first, duplicate] = await Promise.all(responses.map(r => r.json()));
  assert.equal(first.requestedMode, "steer");
  assert.equal(first.receiptState, "queued");
  assert.equal(first.startup, "unconfirmed");
  assert.equal(first.reference, duplicate.reference);
  const delivered = (await readFile(f.queue, "utf8")).trim().split("\n").map(JSON.parse);
  assert.equal(delivered.length, 1);
  assert.equal(delivered[0].id, id);
  assert.match(delivered[0].text, /idle-proof\.txt/);
  await appendFile(f.codexLog, jsonl([boundary("task_started", "actual-active-turn"),
    row("user", delivered[0].text, "id-from-cli", 28)]));
  let frame;
  do { frame = (await stream.next("status")).data; } while (frame.status === "idle");
  assert.equal(frame.status, "running");
  assert.equal(frame.sendModes.immediate.reasonCode, "OWNER_OFFLINE");
  stream.close();
  const echoed = (await fetchJSON(routes)).messages.find(message => message.id === "id-from-cli");
  assert.equal(echoed.text, input.text);
  assert.deepEqual(echoed.attachments.map(item => item.id), [attachment.id]);

  // A stale idle tap and an explicit steer must both fail without enqueueing in a running session.
  const stale = await submit({operationId: "iss030-no-current", attachments: []});
  assert.equal(stale.status, 409);
  assert.equal((await stale.json()).reasonCode, "TURN_CHANGED");
  const active = await submit({operationId: "iss030-active-no-owner", expectedTurnId: "actual-active-turn", attachments: []});
  assert.equal(active.status, 422);
  assert.equal((await active.json()).reasonCode, "CODEX_OWNER_UNAVAILABLE");
  const reused = await submit({mode: "queue"});
  assert.equal(reused.status, 409);
  assert.equal((await reused.json()).error, "OP_CONFLICT");

  await f.close();
  await f.start();
  const replay = await submit();
  assert.equal(replay.status, 202);
  assert.equal((await replay.json()).reference, first.reference);
  assert.equal((await readFile(f.queue, "utf8")).trim().split("\n").length, 1);
  await appendFile(f.codexLog, jsonl([boundary("task_complete", "actual-active-turn")]));
  assert.deepEqual((await fetchJSON(path(key, "status"))).sendModes.immediate, offer);
});

test("ISS-030 rejects a new turn that starts during queue route preparation", { timeout: 8000 }, async t => {
  const f = await fixture(t);
  const terminal = {type: "event_msg", timestamp: at(28), payload: {type: "task_complete", turn_id: "completed"}};
  await appendFile(f.codexLog, jsonl([terminal]));
  const cli = join(f.root, "idle-race-cli.mjs");
  await writeFile(cli, [
    'import { appendFile } from "node:fs/promises";',
    'const [rollout, queue, ...args] = process.argv.slice(2);',
    'if (args.includes("--help")) {',
    '  const start = {type:"event_msg", timestamp:new Date().toISOString(), payload:{type:"task_started", turn_id:"another-turn"}};',
    '  await appendFile(rollout, JSON.stringify(start) + "\\n");',
    '} else { await appendFile(queue, "unexpected dispatch\\n"); }',
  ].join("\n"));
  await f.close();
  await f.start({codexCliArgs: [cli, f.codexLog, f.queue]});
  const route = path("codex:" + id);
  const input = {operationId:"iss030-start-race", mode:"steer", text:"Start only when idle"};
  const response = await f.fetcher(route, {method:"POST", body:JSON.stringify(input)});
  assert.equal(response.status, 409);
  assert.equal((await response.json()).reasonCode, "TURN_CHANGED");
  const receipt = await f.fetcher("/api/operations/" + input.operationId).then(res => res.json());
  assert.equal(receipt.receiptState, "rejected");
  assert.equal(receipt.requestedMode, "steer");
  await assert.rejects(readFile(f.queue, "utf8"), {code:"ENOENT"});
});

test("ISS-030 / ISS-065 Codex preserves its queued ticket when an inProgress turn has not persisted user items yet", async t => {
  const f = await fixture(t);
  const key = "codex:" + id;
  const token = "b".repeat(64);
  const controlFile = join(f.root, "race-ready.json");
  const tokenFile = join(f.root, "race-token");
  let active = false;
  const submissions = [];
  const withdrawn = [];
  const bridge = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res, 401, {});
    if (req.url === "/status") return response(res, 200, {initialized:true});
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const {method,params} = JSON.parse(Buffer.concat(chunks));
    if (method === "thread/read") return response(res, 200, {result:{thread:{id,status:{type:active ? "active" : "idle"}}}});
    if (method === "thread/queue/add") {
      active = true;
      const ticket = "idle-" + params.clientUserMessageId;
      submissions.push(ticket);
      return response(res, 200, {result:{queuedSubmission:{id:ticket}}});
    }
    if (method === "thread/queue/start") return response(res, 200, {error:{code:"ALREADY_RUNNING"}});
    if (method === "thread/turns/list") return response(res, 200, {result:{data:[{id:"desktop-won",status:"inProgress",items:[]}]}});
    if (method === "thread/queue/delete") {
      withdrawn.push(params.queuedSubmissionId);
      return response(res, 200, {result:{deleted:true}});
    }
    response(res, 422, {});
  });
  t.after(bridge.close);
  await writeFile(controlFile, JSON.stringify({port:Number(new URL(bridge.url).port)}));
  await writeFile(tokenFile, token);
  await f.close();
  await f.start({codexNativeDesktop:{sessions:[id],controlFile,tokenFile}});

  const send = operationId => f.fetcher(path(key), {method:"POST",
    body:JSON.stringify({operationId,mode:"steer",text:"Start only in an idle session"})});
  const first = await send("iss030-preserve-ticket");
  assert.equal(first.status, 202);
  const firstBody = await first.json();
  assert.equal(firstBody.admissionId, "idle-iss030-preserve-ticket");
  assert.deepEqual(withdrawn, []);
  const replay = await send("iss030-preserve-ticket");
  assert.equal(replay.status, 202);
  assert.equal((await replay.json()).reference, firstBody.reference);
  assert.deepEqual(submissions, ["idle-iss030-preserve-ticket"]);
});

test("ISS-030 hides the idle offer when both Codex write routes are unavailable", async t => {
  const f = await fixture(t);
  const key = "codex:" + id;
  await appendFile(f.codexLog,jsonl([{type:"event_msg",timestamp:at(28),payload:{type:"task_complete",turn_id:"old"}}]));
  const registration = {sessions:[id],controlFile:join(f.root,"missing-ready.json"),tokenFile:join(f.root,"missing-token")};
  await f.close();
  await f.start({codexNativeDesktop:registration,codexExe:join(f.root,"missing-codex.exe")});
  const page = await (await f.fetcher(path(key))).json();
  const state = await (await f.fetcher(path(key,"status"))).json();
  assert.equal(page.session.status, "idle");
  assert.equal(page.session.sendModes.immediate.available, false);
  assert.deepEqual(state.sendModes.immediate, page.session.sendModes.immediate);
  const stream = await subscribe(f.fetcher,path(key,"stream"),page.latestEventId);
  try { assert.deepEqual((await stream.next("status")).data.sendModes.immediate,state.sendModes.immediate); }
  finally { stream.close(); }
});

test("ISS-030 emits desktop unavailable and recovered SSE status for the same known turn", { timeout: 12000 }, async t => {
  const f = await fixture(t);
  const sessionId = "codex:" + id;
  const turn = "owner-connection-turn";
  const token = "b".repeat(64);
  const controlFile = join(f.root, "owner-ready.json");
  const tokenFile = join(f.root, "owner-auth");
  let failRead;
  const readPending = new Promise(resolve => { failRead = resolve; });
  let ownerRecovered = false;
  const desktop = await local(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return response(res, 401, {});
    if (req.url === "/status") return response(res, 200, { initialized: true });
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const {method} = JSON.parse(Buffer.concat(chunks));
    if (method === "thread/read") {
      if (!ownerRecovered) {
        await readPending;
        return response(res, 503, {});
      }
      return response(res, 200, {result:{thread:{id,status:{type:"active"}}}});
    }
    if (method === "thread/turns/list") {
      return response(res, 200, {result:{data:[{id:turn,status:"inProgress"}]}});
    }
    return response(res, 422, {});
  });
  t.after(() => { failRead(); return desktop.close(); });
  await writeFile(controlFile, JSON.stringify({port:Number(new URL(desktop.url).port)}));
  await writeFile(tokenFile, token);
  await appendFile(f.codexLog, jsonl([{type:"event_msg",timestamp:at(28),payload:{type:"task_started",turn_id:turn}}]));
  await f.close();
  await f.start({codexNativeDesktop:{sessions:[id],controlFile,tokenFile}});
  const read = route => f.fetcher(route).then(res => res.json());
  const initial = await read(path(sessionId));
  assert.equal(initial.session.currentTurnId, turn);
  assert.equal(initial.session.sendModes.immediate.reasonCode, "TURN_SYNCING");
  const stream = await subscribe(f.fetcher, path(sessionId, "stream"), initial.latestEventId);
  try {
    const waiting = (await stream.next("status")).data;
    assert.equal(waiting.currentTurnId, turn);
    assert.equal(waiting.sendModes.immediate.reasonCode, "TURN_SYNCING");
    failRead();

    let offline;
    do { offline = (await stream.next("status")).data; }
    while (offline.sendModes.immediate.reasonCode !== "OWNER_OFFLINE");
    const status = await read(path(sessionId, "status"));
    const page = (await read(path(sessionId))).session;
    const catalogue = (await read("/api/agents/sessions?agent=codex")).sessions.find(row => row.id === sessionId);
    for (const view of [offline, status, page, catalogue]) {
      assert.equal(view.status, "running");
      assert.equal(view.currentTurnId, turn);
      assert.deepEqual(view.sendModes.immediate,
        {wireMode:"steer",supported:true,available:false,reasonCode:"OWNER_OFFLINE"});
      assert.equal(view.sendModes.wait.available, true);
      assert.ok(!view.capabilities.includes("steer"));
    }

    ownerRecovered = true;
    let recovered;
    do { recovered = (await stream.next("status")).data; }
    while (!recovered.sendModes.immediate.available);
    assert.equal(recovered.currentTurnId, turn);
    assert.deepEqual(recovered.sendModes.immediate,
      {wireMode:"steer",supported:true,available:true,expectedTurnId:turn});
  } finally { stream.close(); }
});

for (const { title, delayed, reconnect, following = 0, truncated, transientFailure, replies = 1, restart, diskUnavailable, missingExport } of [
  {title:"flushes the full native reply before idle when the transcript is still missing it"},
  {title:"flushes the displayed reply before idle when the native read is slow",delayed:true},
  {title:"replays the terminal reply when a stream reconnects during the native read",delayed:true,reconnect:true},
  {title:"recovers the streamed reply after more than eight tool steps",following:12},
  {title:"keeps the native terminal body when a truncated transcript lands afterward",truncated:"after"},
  {title:"replaces a truncated transcript when the native terminal body arrives",truncated:"before"},
  {title:"retries the native terminal read after a transient 503",transientFailure:true},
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
  const replyIndex = index => stepIndex + 10 * index;
  const stepCount = () => replyIndex(visibleReplies - 1) + 1 + (finished ? following : 0);
  const delayNative = Promise.withResolvers();
  const terminalRequested = Promise.withResolvers();
  const native = await local(async (req, res) => {
    if (req.headers["x-codeium-csrf-token"] !== "terminal-test") return response(res, 401, {});
    if (req.url.endsWith("/GetAllCascadeTrajectories")) {
      return response(res, 200, {trajectorySummaries:{
        [agId]:{status:finished ? "CASCADE_RUN_STATUS_IDLE" : "CASCADE_RUN_STATUS_RUNNING",stepCount:stepCount()},
      }});
    }
    if (req.url.endsWith("/GetCascadeTrajectorySteps")) {
      const parts = [];
      for await (const part of req) parts.push(part);
      const {stepOffset,limit} = JSON.parse(Buffer.concat(parts));
      if (finished && delayed) {
        terminalRequested.resolve();
        await delayNative.promise;
      }
      if (finished && ++terminalReads === 1 && transientFailure) return response(res, 503, {});
      const steps = Array.from({length:stepCount()}, () => ({type:"CORTEX_STEP_TYPE_GENERIC",metadata:{executionId:turn}}));
      steps[13] = {type:"CORTEX_STEP_TYPE_USER_INPUT",status:"CORTEX_STEP_STATUS_DONE",metadata:{executionId:turn}};
      for (let index = 0; index < visibleReplies; index++) {
        const step = replyIndex(index);
        steps[step] = {type:"CORTEX_STEP_TYPE_PLANNER_RESPONSE",
          status:finished ? "CORTEX_STEP_STATUS_DONE" : "CORTEX_STEP_STATUS_GENERATING",
          metadata:{executionId:turn,createdAt:at(step + 1)},plannerResponse:{response:finished ? full : prefix}};
      }
      return response(res, 200, {steps:steps.slice(stepOffset, limit ? stepOffset+limit : undefined)});
    }
    return response(res, 404, {});
  });
  t.after(() => { delayNative.resolve(); return native.close(); });
  const connectionFile = join(f.root, "terminal-hub.json");
  await writeFile(connectionFile, JSON.stringify({httpPort:Number(new URL(native.url).port),
    csrfToken:"terminal-test",lsVersion:"2.34.0"}));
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
    const idleFrame = frame => frame.event === "status" && frame.data.status === "idle";
    const isFinalDraft = frame => frame.event === "message" && frame.data.id === draft.data.id && frame.data.status === "final";
    let earlyFinal;
    if (delayed) {
      await terminalRequested.promise;
      let reconnecting;
      if (reconnect) {
        sse.close();
        reconnecting = subscribe(f.fetcher, path(session, "stream"), initial.latestEventId);
      }
      delayNative.resolve();
      if (reconnecting) sse = await reconnecting;
    }
    if (transientFailure) {
      const idle = await readUntil(frame => {
        if (transientFailure && isFinalDraft(frame)) earlyFinal = frame;
        return idleFrame(frame);
      });
      assert.equal(idle.data.currentTurnId, null);
    }
    const final = earlyFinal ?? await readUntil(frame => {
      if (!transientFailure) assert.ok(!idleFrame(frame), "the final text must precede idle");
      return isFinalDraft(frame);
    });
    assert.equal(final.data.text, full);
    if (!compactCursor) assert.equal(final.id, undefined);
    for (let index = 1; index < replies; index++) {
      const next = await readUntil(frame => frame.event === "message" && frame.data.id === "ag-" + replyIndex(index));
      assert.equal(next.data.status, "final");
      assert.equal(next.data.text, full);
    }
    if (!transientFailure) assert.equal((await readUntil(idleFrame)).data.currentTurnId, null);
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

test("Codex native queue cancel retains the original input only after the ticket is deleted", async t => {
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
  const entry = {operationId:"cancel-native-original",mode:"queue",isolated:true,text:"Keep the exact editable draft."};
  const accepted = await (await post(entry)).json();
  assert.equal(accepted.queueDisposition,"native_queued");
  const cancel = operationId => post({operationId,queueAction:{operationId:entry.operationId,action:"cancel"}});
  const busy = await cancel("cancel-native-first");
  assert.equal(busy.status,409);
  assert.equal((await busy.json()).code,"QUEUE_ACTION_CONFLICT");
  const status = await (await f.fetcher("/api/operations/"+entry.operationId)).json();
  assert.equal(status.queueDisposition,"native_queued");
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
  const pending = await (await f.fetcher(path(session,"status"))).json();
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
