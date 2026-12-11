import { ag, call, cd, close, fixture, lines, listen, msg, result, row, when } from "../helpers/run-progress-fixture.mjs";
import { platformDirectory } from "../../gateway/adapters/index.mjs";
import { strict as assert } from "node:assert";
import { createServer } from "node:http";
import { appendFile, mkdir, mkdtemp, utimes, writeFile } from "node:fs/promises";
import { dirname, join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { stream } from "../../gateway/http/sse.mjs";
import { codexAdapter } from "../../gateway/adapters/codex/adapter.mjs";
import { buildProgress, progressFrame } from "../../gateway/application/run-progress.mjs";
import { foldTurn } from "../../gateway/adapters/history/run-trace.mjs";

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
import { mediaRoots } from "../../gateway/contracts/rich-media-roots.mjs";
import { codexCollabActivity, subagentCall } from "../../gateway/adapters/history/subagent-call.mjs";

test("communication targets are single native session keys and inbound links identify the sender", () => {
  const parent = "01234567-0000-4000-8000-0123456789ab", child = "abcdef01-0000-4000-8000-0123456789ab";
  for (const [tool, args, action] of [["send_input", { id: child }, "message"],
    ["wait", { ids: [child] }, "wait"], ["close_agent", { target: child }, "close"]]) {
    const link = subagentCall("codex", tool, args);
    assert.equal(link.targetSessionId, "codex:" + child);
    assert.equal(link.actionKind, action);
  }
  assert.equal(subagentCall("codex", "wait", { ids: [child, parent] }), undefined);
  assert.equal(subagentCall("codex", "send_input", { id: "../" + child }), undefined);
  const spawn = subagentCall("antigravity", "invoke_subagent", { TypeName: "审查", Prompt: "private" }, { agent: child });
  assert.equal(spawn.targetTitle, "审查");
  assert.equal(spawn.targetSessionId, "antigravity:" + child);
  const envelope = { type: "item_completed", thread_id: child, item: { id: "call", type: "CollabAgentToolCall",
    tool: "sendInput", sender_thread_id: parent, receiver_thread_ids: [child], prompt: "D:/private" } };
  const link = codexCollabActivity(envelope, child).subagentLink;
  assert.equal(link.direction, "inbound");
  assert.equal(link.targetSessionId, "codex:" + parent);
  assert.equal(JSON.stringify(link).includes("private"), false);
  assert.equal(codexCollabActivity(envelope, parent), undefined);
});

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

test("Codex native command receipts and reused agent assignments stay in their own turn", async t => {
  const {fetcher, roll} = await fixture(t);
  const turn = "native-activity-turn";
  const agent = "12345678-1111-4111-8111-123456789abc";
  const root = "/api/agents/sessions/codex:p/messages";
  const assignment = call("followup-id", "followup_task", {target:"worker", message:"private assignment"}, 42);
  Object.assign(assignment.payload, {namespace:"collaboration", internal_chat_message_metadata_passthrough:{turn_id:turn}});
  const item = (body, at, nativeTurn = turn, threadId = "p") =>
    cd("item_completed", nativeTurn, at, {thread_id:threadId, item:body});
  const agentItem = {type:"SubAgentActivity", id:"followup-id", kind:"interacted", agent_thread_id:agent, agent_path:"/root/worker"};
  const command = {type:"CommandExecution", id:"exec-id", command:["git","-c","http.extraHeader=Authorization: privateToken","status"],
    env:{pass:"private"}, status:"completed", exit_code:0, aggregated_output:"private output"};
  await appendFile(roll, lines([
    cd("task_started", turn, 40), msg("anchor-native-activity","user",41), assignment,
    item(agentItem,43), result("followup-id","",44),
    cd("item_started",turn,44,{thread_id:"p", item:{...command,status:"in_progress",exit_code:null}}),
    item(command,45),
    item({...command, id:"foreign-thread"},46,turn,"other"),
    item({...command, id:"foreign-turn"},47,"previous"),
    item({...agentItem, id:"foreign-agent", agent_thread_id:"abcdef01-1111-4111-8111-123456789abc"},48,"previous"),
    item({...agentItem, kind:"completed", id:"agent-completed"},49),
  ]));
  const archive = await (await fetcher(root+"?view=tools&messageId=anchor-native-activity")).json();
  assert.deepEqual(archive.tools.map(tool => tool.id), ["followup-id","exec-id","agent-completed"]);
  const [dispatch, commandTool, done] = archive.tools;
  assert.equal(dispatch.name,"followup_task");
  assert.equal(dispatch.subagentLink.actionKind,"spawn");
  assert.equal(dispatch.subagentLink.targetSessionId,"codex:"+agent);
  assert.equal(commandTool.status,"returned");
  assert.equal(commandTool.exitCode,0);
  assert.equal(commandTool.title,"git status");
  assert.equal(done.subagentLink.direction,"inbound");
  assert.ok(!JSON.stringify(archive).includes("private"));
  const page = await (await fetcher(root)).json();
  const linked = page.activities.find(a => a.id === "followup-id");
  assert.equal(linked.subagentLink.actionKind,"spawn");
  assert.equal(linked.turnId,turn);
  assert.equal(page.progress.activities.find(a => a.id === "followup-id").subagentLink.actionKind,"spawn");
  assert.equal(page.progress.activities.filter(a => a.id === "exec-id").length,1);
  assert.ok(!page.progress.activities.some(a => a.id.startsWith("foreign")));
  assert.equal(page.progress.subagents.find(a => a.id === agent).status,"done");
});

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

test("Codex exec child receipts are ordered, lazy and stable across live reconnect and history", {timeout:15000}, async t => {
  const { fetcher, roll } = await fixture(t);
  const session = "codex:p", path = sessionPath(session);
  const turn = "wrapper-turn", id = "parent-script";
  const metadata = { turn_id:turn };
  const start = (id, at) => row("response_item", {type:"custom_tool_call",name:"exec",call_id:id,
    input:'false && tools.exec_command({cmd:"type fabricated.md"})',internal_chat_message_metadata_passthrough:metadata},at);
  const finish = (id, at) => row("response_item",{type:"custom_tool_call_output",call_id:id,
    internal_chat_message_metadata_passthrough:metadata,output:[
      {type:"input_text",text:"Script completed\nWall time 0.1 seconds\nOutput:\n"},
      {type:"input_text",text:'{"chunk_id":"printed","exit_code":91,"output":"private-stdout"}'},
    ]},at);
  const native = (item, at, began = at, thread = "p") => cd("item_completed",turn,at,
    {thread_id:thread,started_at_ms:Date.parse(when(began)),completed_at_ms:Date.parse(when(at)),item});
  const command = (id, cmd, exit_code) => ({type:"CommandExecution",id,command:["C:/Windows/System32/cmd.exe","/c",cmd],
    status:exit_code ? "failed" : "completed",exit_code,aggregated_output:"private-stdout"});
  const read = (id, headers) => fetcher(path + "?view=activity&activityId=" + id,{headers});
  const subscribe = cursor => fetcher(sessionPath(session,"stream"), {headers:{"Last-Event-ID":cursor}}).then(frameReader);
  const matching = async (frames, state) => {
    for (;;) {
      const frame = await frames.next();
      const parent = frame.event === "activity" && frame.data.items.find(r => r.id === id && r.state === state);
      if (parent) return { frame, parent };
    }
  };
  await appendFile(roll, lines([cd("task_complete","now-turn",42),cd("task_started",turn,43),msg("wrapped","user",44)]));
  const first = await fetcher(path+"?limit=1").then(r=>r.json());
  const live = await subscribe(first.latestEventId);
  let resume;
  try {
    await appendFile(roll, lines([start(id,45)]));
    resume = (await matching(live,"running")).frame.id;
    assert.equal((await read(id).then(r=>r.json())).activity.children,undefined);
  } finally { await live.cancel(); }

  await appendFile(roll, lines([
    native(command("too-early","type out-of-scope.txt",0),46,44),
    native(command("command-ok","type D:/private-home/notes.md",0),47),
    native(command("command-ok","type D:/private-home/notes.md",0),48),
    native(command("wrong-thread","git status",4),49,49,"other"),
    native(command("command-failed","git ls-files gateway/contracts | rg -i pattern",1),50),
    native(command("command-unknown","curl --header Authorization:sensitive-arg https://private.example/",undefined),51),
    native({type:"FileChange",id:"patch-result",status:"completed",changes:{
      "D:/private-home/new.md":{type:"add",content:"confidential line\nnext\n"},
      "D:/private-home/edit.md":{type:"update",unified_diff:"--- a/edit.md\n+++ b/edit.md\n@@ -1 +1 @@\n-old\n+new\n"},
      "D:/private-home/old.md":{type:"delete",content:"removed"},
      "D:/private-home/.env":{type:"add",content:"confidential line\n"},
    }},52),
    finish(id,53),
  ]));
  const reconnected = await subscribe(resume);
  try {
    const {parent} = await matching(reconnected,"returned");
    assert.equal(parent.exitCode,undefined);
    assert.equal(parent.children,undefined);
  } finally { await reconnected.cancel(); }
  const response = await read(id);
  const wire = await response.text();
  assert.doesNotMatch(wire,/private|confidential|sensitive|fabricated|\.env|too-early|wrong-thread/);
  const detail = JSON.parse(wire).activity;
  assert.equal(detail.state,"returned");
  assert.equal(detail.exitCode,undefined);
  assert.deepEqual(detail.children.map(c=>[c.kind,c.command,c.target,c.exitCode,c.added,c.removed,c.state]),[
    ["command","type","notes.md",0,undefined,undefined,"returned"],
    ["command","git ls-files · rg","contracts",1,undefined,undefined,"failed"],
    ["command","curl",undefined,undefined,undefined,undefined,"returned"],
    ["file",undefined,"new.md",undefined,2,0,"returned"],
    ["file",undefined,"edit.md",undefined,1,1,"returned"],
    ["file",undefined,"old.md",undefined,0,1,"returned"],
    ["file",undefined,undefined,undefined,1,0,"returned"],
  ]);
  assert.deepEqual(await read(id).then(r=>r.json()),JSON.parse(wire));
  assert.equal((await read(id,{"If-None-Match":response.headers.get("etag")})).status,304);

  await appendFile(roll, lines([
    start("overlapping",54),start("ambiguous",55),
    native(command("unassigned","git status",7),56),
    finish("ambiguous",57),finish("overlapping",58),
    result("atomic-first","Process exited with code 3",59),
    cd("task_complete",turn,60),
  ]));
  for (const ambiguous of ["ambiguous","overlapping"]) {
    const activity = (await read(ambiguous).then(r=>r.json())).activity;
    assert.equal(activity.state,"returned");
    assert.equal(activity.children,undefined);
  }
  const history = await fetcher(path+"?view=tools&messageId=wrapped").then(r=>r.json());
  assert.equal(history.complete,true);
  const parent = history.tools.find(entry=>entry.id === id);
  assert.equal(parent.status,"returned");
  assert.equal(parent.exitCode,undefined);
  assert.equal(parent.children,undefined);
  assert.deepEqual(await read(id).then(r=>r.json()),JSON.parse(wire));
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
  agDb.exec("ALTER TABLE conversation_summaries ADD COLUMN parent_conversation_id; ALTER TABLE conversation_summaries ADD COLUMN agent_name; UPDATE conversation_summaries SET parent_conversation_id='parent',agent_name='7242ac81-ec9a-4667-b45c-dbb728f34b88'");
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

test("platform descriptions and linked tools survive directory, detail, older pages and stream reconnect", async t => {
  const { fetcher, roll, agLog, home } = await fixture(t);
  const get = async path => {
    const response = await fetcher(path);
    assert.equal(response.status, 200);
    return response.json();
  };
  const peers = (await get("/api/agents/platforms")).platforms;
  assert.deepEqual(peers.map(p => [p.id, p.platformMeta.createPolicySupported, p.platformMeta.requiresInitialMessage,
    p.platformMeta.archiveMode, p.accountQuota.quotaModel]), [
    ["codex", true, false, "native", "windowed"], ["antigravity", false, true, "hidden_local", "bucketed"],
    ["lumi", false, false, "hidden_local", "windowed"], ["aistudio", false, false, "hidden_local", "none"],
  ].filter(([id]) => platformDirectory.declaration(id)));
  const target = "abcdef01-0000-4000-8000-0123456789ab";
  const index = new DatabaseSync(join(home, "state_5.sqlite"));
  index.prepare("INSERT INTO threads(id,agent_role,title,archived,updated_at) VALUES(?, '分析', 'Fixture', 0, 0)").run(target);
  index.close();
  if (platformDirectory.declaration("lumi")) {
    const account = await get("/api/agents/accounts/lumi%3Alocal");
    assert.equal(account.quotaModel, "windowed");
    assert.ok(Array.isArray(account.quotaPools));
  }
  const codex = sessionPath("codex:p");
  const cursor = (await get(codex)).latestEventId;
  await appendFile(roll, lines([
    call("spawn-link", "spawn_agent", { task_name: "Scout", message: "private task" }, 41),
    result("spawn-link", JSON.stringify({ agent_id: target, agent_nickname: "Nova" }), 42),
    msg("after-link", "assistant", 43),
  ]));
  const latest = await get(codex + "?limit=1");
  const link = { targetSessionId: "codex:" + target, targetTitle: "Nova", direction: "outbound",
    actionKind: "spawn", summary: "派发任务 · Nova" };
  const from = items => items.find(i => i.id === "spawn-link")?.subagentLink;
  assert.deepEqual(from(latest.progress.activities), link);
  assert.deepEqual(from((await get(codex + "?before=" + latest.nextBefore)).activities), link);
  assert.deepEqual(from((await get(codex + "?view=tools&messageId=current")).tools), link);
  assert.deepEqual((await get(codex + "?view=activity&activityId=spawn-link")).activity.subagentLink, link);
  const detail = await get("/api/agents/sessions/codex%3Ap");
  const directory = (await get("/api/agents/sessions?agent=codex")).sessions.find(s => s.id === "codex:p");
  for (const session of [detail, directory, latest.session]) {
    assert.deepEqual(session.platformMeta, peers[0].platformMeta);
    assert.deepEqual(session.accountQuota, { quotaModel: "windowed", accountRef: null });
    assert.deepEqual(session.subagentLink, link);
  }
  const streamUrl = sessionPath("codex:p", "stream");
  for (let replay = 0; replay < 2; replay++) {
    const live = frameReader(await fetcher(streamUrl, { headers: { "Last-Event-ID": cursor } }));
    try {
      let frame;
      do { frame = await live.next(); } while (frame.event !== "activity" || !frame.id || !from(frame.data.items));
      assert.deepEqual(from(frame.data.items), link);
    } finally { await live.cancel(); }
  }
  await appendFile(roll, lines([call("send-link", "send_input", { id: target, message: "private" }, 45)]));
  const send = (await get(codex + "?view=activity&activityId=send-link")).activity.subagentLink;
  assert.equal(send.targetTitle, "分析");
  assert.equal(send.actionKind, "message");
  await appendFile(agLog, lines([ag(29, "PLANNER_RESPONSE", 41, { tool_calls: [
    { id: "ag-link", name: "send_message", args: { Recipient: target, Role: "审查", Content: "D:/private/secret" } },
    { id: "bad-link", name: "send_message", args: { Recipient: "D:/private" } },
  ]})]));
  const trace = await get(sessionPath("antigravity:test") + "?view=tools&messageId=ag-21");
  const agLink = trace.tools.find(tool => tool.id === "ag-link").subagentLink;
  assert.deepEqual(agLink, { ...link, targetSessionId: "antigravity:" + target, targetTitle: "审查",
    actionKind: "message", summary: "传递消息 · 审查" });
  assert.equal(trace.tools.find(tool => tool.id === "bad-link").subagentLink, undefined);
});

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

test("原生审批在进入分组或置顶后由 rollout 进度补足", async t => {
  const {fetcher} = await fixture(t);
  const key = "codex:p", path = "/api/agents/session-groups";
  async function request(url, method="GET", input) {
    const res = await fetcher(url, {method, body:JSON.stringify(input)});
    assert.ok(res.ok, "status " + res.status + " for " + url);
    return res.json();
  }
  const progress = (await request(sessionPath(key) + "?limit=1")).progress;
  assert.equal(progress.waitReason, "approval");
  assert.equal(progress.pendingApproval.kind, "user_input");
  assert.equal((await request(path)).members[key], undefined);
  const pin = "/api/agents/sessions/codex%3Ap/pin";
  await request(pin, "PATCH", {pinned:true,operationId:"test-group-pin"});
  const pinned = (await request(path)).members[key];
  assert.ok(pinned.pinned && pinned.pending);
  await request(pin, "PATCH", {pinned:false,operationId:"test-group-unpin"});
  assert.equal((await request(path)).members[key], undefined);
  const group = await request(path, "POST", {name:"Pending",expectedRevision:0});
  await request(path + "/batch-assign", "POST", {groupId:group.groupId,expectedRevision:1,sessionIds:[key]});
  const assigned = await request(path);
  assert.ok(assigned.members[key].pending && !assigned.members[key].pinned);
  assert.equal(assigned.groups[0].pendingCount, 1);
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
  const hasLumi = Boolean(platformDirectory.declaration("lumi"));
  const [codex, agy, lumi] = await Promise.all(["codex:p","antigravity:test", ...(hasLumi ? ["lumi:main"] : [])].map(read));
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
  if (lumi) {
    assert.deepEqual(lumi.progress.lumi.pipeline.map(s=>s.phase),["compile","model"]);
    assert.equal(lumi.progress.lumi.pipeline[0].durationMs,0);
    assert.equal(lumi.progress.lumi.pipeline[1].durationMs,undefined);
    assert.deepEqual(lumi.progress.lumi.upcomingTimers.map(t=>t.id),["future-0","future-1","future-2"]);
    assert.equal([...lumi.progress.lumi.upcomingTimers[0].title].length,36);
    assert.deepEqual(lumi.progress.extensions,{pipelineName:"私聊回复",upcomingTimer:lumi.progress.lumi.upcomingTimers[0].title,personaRevision:"19"});
    const combined = lumi.messages.find(m=>m.id==="lumi-pr:lumi-multi");
    assert.equal(combined.text,"第一段\n\n第二段");
    assert.deepEqual(combined.meta,{sourceChannel:"qq",segmentTotal:2});
  }
  for(const data of [codex, agy, lumi].filter(Boolean)) assert.ok(Buffer.byteLength(JSON.stringify(data.progress)) <8192);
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
  if (hasLumi) assert.equal(cards.find(s=>s.id==="lumi:main").turnStartedAt,when(10));

  const contexts=await Promise.all(["codex:p","antigravity:test", ...(hasLumi ? ["lumi:main"] : [])].map(async id=>{
    const reply=await fetcher("/api/timeline?view=context&sessionId="+encodeURIComponent(id));
    const raw=await reply.text();
    assert.ok(Buffer.byteLength(raw)<1200);
    return JSON.parse(raw);
  }));
  assert.deepEqual(contexts[0].environment,{workspace:"project-fixture",branch:"candidate/example",worktree:true,mode:"plan",
    permission:"full",permissionSource:"rollout",permissionEffective:"last_turn"});
  assert.ok(contexts[0].alerts.some(x=>x.code==="near_compaction"));
  assert.ok(contexts[0].alerts.some(x=>x.code==="cache_drop"));
  assert.equal(contexts[1].environment.workspace,"antigravity-fixture");
  assert.ok(contexts[1].alerts.some(x=>x.code==="model_rerouted"));
  if (hasLumi) assert.equal(contexts[2].environment.personaRevision,19);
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
  const data = { status: "running", lumi: legacy, activities: [] };
  const policy = { key: "lumi", limits: { pipeline: 12 } };
  const fits = progressFrame({ ...data, extensions: { label: "字".repeat(300) } }, policy);
  assert.equal(fits.extensions.label.length, 300);
  assert(Buffer.byteLength(JSON.stringify(fits.extensions)) <= 1024);
  const oversized = progressFrame({ ...data, extensions: { label: "字".repeat(350) } }, policy);
  assert.equal(oversized.extensions, undefined);
  assert.deepEqual(oversized.lumi, legacy);
  const cycle = {};
  cycle.self = cycle;
  assert.deepEqual(progressFrame({ ...data, extensions: cycle }, policy).lumi, legacy);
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

test("expanded activity reads paged native command output and preserves the collapsed contract", { timeout: 15000 }, async t => {
  const { fetcher, roll } = await fixture(t);
  const scope = sessionPath("codex:p") + "?view=activity&activityId=exec-native-output";
  const member = (phase, at, fields) => cd(phase, "now-turn", at, {
    thread_id: "p",
    item: {
      id: "exec-native-output", type: "CommandExecution",
      command: ["C:/Windows/System32/cmd.exe", "/c", "node --test"],
      ...fields,
    },
  });
  const firstText = "x".repeat(16383) + "📎";
  await appendFile(roll, lines([
    member("item_started", 45, { status: "in_progress", aggregated_output: "开始\n" }),
  ]));
  const read = (suffix = "", headers) => fetcher(scope + suffix, { headers });
  const collapsed = (await (await read()).json()).activity;
  assert.equal(collapsed.execution, undefined);
  const running = (await (await read("&includeOutput=1&outputOffset=0")).json()).activity.execution;
  assert.equal(running.state, "running");
  assert.equal(running.command, "node --test");
  assert.equal(running.page.text, "开始\n");
  assert.equal(running.page.stream, "combined");

  const longText = "开始\n" + firstText + "\n结束";
  await appendFile(roll, lines([
    member("item_completed", 46, { status: "completed", exit_code: 0,
      stdout: longText, stderr: "stderr line\nAPP_KEY=synthetic-secret\n" }),
  ]));
  const url = "&includeOutput=1&outputStream=stdout&outputOffset=" + running.page.endOffset;
  const res = await read(url, { "Accept-Encoding": "gzip" });
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("content-encoding"), "gzip");
  const done = (await res.json()).activity.execution;
  assert.equal(done.state, "returned");
  assert.equal(done.exitCode, 0);
  assert.equal(done.page.text, "x".repeat(16383));
  assert.equal(done.page.endOffset, running.page.endOffset + Buffer.byteLength(done.page.text));
  assert.deepEqual(done.streams.map(s => s.name), ["stdout", "stderr"]);
  const second = (await (await read("&includeOutput=1&outputStream=stdout&outputOffset=" + done.page.endOffset)).json()).activity.execution;
  assert.equal(second.page.text, "📎\n结束");
  assert.equal(second.page.nextOffset, null);
  const stderr = (await (await read("&includeOutput=1&outputStream=stderr")).json()).activity.execution;
  assert.equal(stderr.page.text, "stderr line\nAPP_KEY=[REDACTED]\n");
  assert.equal(stderr.page.redacted, true);
  assert.equal((await read(url, { "Accept-Encoding": "gzip", "If-None-Match": res.headers.get("etag") })).status, 304);
  assert.equal((await read("&includeOutput=1&outputOffset=-1")).status, 400);
  assert.equal((await read("&outputOffset=0")).status, 400);
  assert.equal((await read("&includeOutput=1&childId=other")).status, 400);
  const other = sessionPath("antigravity:test") + "?view=activity&activityId=exec-native-output&includeOutput=1";
  assert.equal((await fetcher(other)).status, 404);
});

test("Codex and Antigravity tool return values stay scoped and keep their native representation", { timeout: 15000 }, async t => {
  const { fetcher, roll, agLog } = await fixture(t);
  const codeResult = { ok: true, rows: [1, 2, 3] };
  await appendFile(roll, lines([
    call("exec-json-result", "search_query", { query: "fixture" }, 45),
    result("exec-json-result", JSON.stringify(codeResult), 46),
  ]));
  await appendFile(agLog, lines([
    ag(31,"PLANNER_RESPONSE",45,{tool_calls:[{id:"ag-command-output",name:"run_command",args:{CommandLine:"node --test"}}]}),
    ag(32,"RUN_COMMAND",46,{call_id:"ag-command-output",output:{exitCode:3,output:"original stdout and stderr together"}}),
  ]));

  const read = async (session, id, fields = "") => {
    const url = sessionPath(session) + "?view=activity&activityId=" + id + "&includeOutput=1" + fields;
    const r = await fetcher(url);
    assert.equal(r.status, 200);
    return (await r.json()).activity.execution;
  };
  const structured = await read("codex:p", "exec-json-result", "&outputStream=result");
  assert.equal(structured.page.format, "json");
  assert.deepEqual(JSON.parse(structured.page.text), codeResult);
  const agy = await read("antigravity:test", "ag-command-output");
  assert.equal(agy.command, "node --test");
  assert.equal(agy.exitCode, 3);
  assert.equal(agy.page.stream, "combined");
  assert.equal(agy.page.text, "original stdout and stderr together");
  const noStderr = await read("antigravity:test", "ag-command-output", "&outputStream=stderr");
  assert.equal(noStderr.page, undefined);
});
