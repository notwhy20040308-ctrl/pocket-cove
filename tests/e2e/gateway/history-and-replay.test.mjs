import { platformDirectory } from "../../../gateway/adapters/index.mjs";
import { strict as assert } from "node:assert";
import { appendFile, rename, stat, unlink, utimes, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { test } from "node:test";
import { pocketAntigravityInput } from "../../../gateway/adapters/antigravity/native.mjs";
import { permitted as relayPermitted } from "../../../gateway/contracts/mobile-routes.mjs";
import { id, agId, at, path, row, jsonl, fixture, subscribe } from "./fixture.mjs";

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
  const filler = Array.from({length: 160}, (_, step) => ({
    ...reply(step, "x".repeat(4096)), type: "GENERIC",
  }));
  const original = reply(160, "original body");
  const rewritten = { ...original, content: "rewritten now" };
  const compact = { ...original, content: "visible <truncated 32 bytes>" };
  const late = reply(161, "late restored body");
  const get = async () => {
    const res = await f.fetcher(route);
    assert.equal(res.status, 200);
    return (await res.json()).messages.map(({text}) => text);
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
  const internal = (source,kind,id) => {
    const r = row("user", `<codex_internal_context source="${source}">fixture</codex_internal_context>`,id,32);
    r.metadata = {client_authored:false};
    r.payload.internal_chat_message_metadata_passthrough = {
      content_item_kinds:[kind],content_item_metadata:[{provenance:{type:"harness"}}]
    };
    return r;
  };
  const setGoal = internal("user_goal","user.goal","internal-set-goal");
  const continueGoal = internal("goal","goal.internal_context","internal-continue");
  const goalQuote = row("user",continueGoal.payload.content[0].text,"goal-quote",33);
  goalQuote.payload.internal_chat_message_metadata_passthrough = {content_item_kinds:["user.text"]};
  const mixedGoal = internal("goal","goal.internal_context","mixed-goal");
  mixedGoal.payload.content.push({type:"input_text",text:"请继续修复"});
  mixedGoal.payload.internal_chat_message_metadata_passthrough.content_item_kinds.push("user.text");
  await appendFile(f.codexLog,jsonl([legacy,wrappers,setGoal,continueGoal,mixed,quoted,mixedGoal,goalQuote]));
  assert.equal((await stream.next("message")).data.text, "Keep my actual request");
  const mobileEnv = env.replace("D:/fixture", "fixture");
  assert.equal((await stream.next("message")).data.text, mobileEnv);
  assert.equal((await stream.next("message")).data.text, "请继续修复");
  assert.equal((await stream.next("message")).data.text, goalQuote.payload.content[0].text);
  const projected = (await page()).messages;
  assert.ok(!projected.some(m=>["internal-set-goal","internal-continue"].includes(m.id)));
  assert.equal(projected.find(m=>m.id==="mixed-goal")?.text,"请继续修复");
  assert.equal(projected.find(m=>m.id==="goal-quote")?.text,goalQuote.payload.content[0].text);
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

test("SSE merges message updates, replays exact missed suffix after restart and sends heartbeat", {timeout:12000}, async (t) => {
  const f=await fixture(t);
  const name="codex:"+id;
  const initial=await (await f.fetcher(path(name))).json();
  const s=await subscribe(f.fetcher,path(name,"stream"),initial.latestEventId);
  t.after(s.close);
  await s.next("status");
  const xml = "<environment_context>fixture</environment_context>";
  const internal = row("user", xml, "hidden-context", 30);
  const quoted = row("user", xml + "\nThis was visible in my chat.", "user-report", 30);
  internal.payload.internal_chat_message_metadata_passthrough = { content_item_kinds: ["environments.environment_context"] };
  quoted.payload.internal_chat_message_metadata_passthrough = { content_item_kinds: ["user.text"] };
  await appendFile(f.codexLog,jsonl([
    internal,
    row("assistant","a","stream-1",30,"in_progress"),
    row("assistant","ab","stream-1",30,"in_progress"),
    row("assistant","abc","stream-1",30),
  ]));
  const first=await s.next("message");
  assert.equal(first.data.text,"abc");
  assert.equal(first.data.status,"final");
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

  if (platformDirectory.declaration("lumi")) {
    const lumi=await (await f.fetcher(path("lumi:main"))).json();
    const ls=await subscribe(f.fetcher,path("lumi:main","stream"),lumi.latestEventId);
    t.after(ls.close);
    await ls.next("status");
    f.add.run("l3","shared-private","assistant","A live reply","complete",at(35));
    assert.equal((await ls.next("message")).data.id,"l3");
  }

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
