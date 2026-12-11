import { strict as assert } from "node:assert";
import { createHash, randomUUID } from "node:crypto";
import { appendFile, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { attachmentStorage, filePrompt } from "../../../gateway/storage/attachments.mjs";
import { id, agId, path, row, jsonl, response, local, fixture, subscribe } from "./fixture.mjs";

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
  files.rememberDesktop(session, "captured", "caption from first attachment", [a], "P-10");
  files.rememberDesktop(session, "captured", "   ", [b], "P-11");
  files.close();
  const db = new DatabaseSync(join(directory, "index.sqlite"));
  db.exec("DELETE FROM retained_attachment");
  db.close();
  const restored = await attachmentStorage(directory);
  try {
    assert.equal(restored.desktop(session, filePrompt("legacy", [legacy])).attachments[0].id, older);
    assert.equal(restored.desktop(session, "captured", "P-10").attachments[0].id, first);
    const native = restored.desktop(session, "captured\n", "P-11");
    assert.equal(native.text, "   ");
    assert.equal(native.attachments[0].id, second);
    assert.equal(restored.desktop(session, "captured", "P-12"), undefined);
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
  const wrongSession = await f.fetcher(path("antigravity:" + agId), {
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
  const name = "断线续传.bin";
  const upload = async (body, status = 200) => {
    const response = await f.fetcher("/api/attachments/relay", { method: "POST",
      body: JSON.stringify({ operationId, ...body }) });
    const data = await response.json();
    assert.equal(response.status, status, JSON.stringify(data));
    return data;
  };
  const start = { action: "begin", name, sessionId, mediaType: "application/octet-stream", byteLength: bytes.length,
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
  const emergency = sessions.find(p => p.id === "lumi:main");
  if (emergency) assert(emergency.capabilities.includes("emergencyStop"));
  assert(!sessions.find(p=>p.id===session).capabilities.includes("emergencyStop"));
});

test("computer delivery stays with the original task across retry and gateway restart", async (t) => {
  const f = await fixture(t);
  const peer = "codex:" + id, other = "antigravity:" + agId;
  const work = { projectId:"pocket", taskId:"artifact-fixture", generation:1 };
  const apm = await local((req, res) => {
    if (req.url !== "/api/integration/project-state") return response(res,404,{ok:false});
    if (req.headers.authorization !== "Bearer fixture-apm-token") return response(res,401,{ok:false});
    return response(res,200,{
      schemaVersion:1, available:true, projects:[{id:"pocket",name:"AgentPocket"}],
      tasks:[{id:work.taskId,projectId:work.projectId,title:"原任务",stage:"in_progress",generation:work.generation}],
      bindings:[{sessionId:peer,taskId:work.taskId,generation:work.generation}],
    });
  });
  t.after(apm.close);
  const apmConnectionFile = join(f.root,"apm-connection.json");
  await writeFile(apmConnectionFile, JSON.stringify({url:apm.url,token:"fixture-apm-token"}));
  const runtimeToken = "scoped-receipt-fixture-key";
  const overrides = { runtimeToken, apmConnectionFile, controlToken:"fixture-artifact-control" };
  await f.close();
  await f.start(overrides);
  const bytes = Buffer.from("original PDF bytes");
  const attachment = (await (await f.fetcher("/api/attachments", {
    method:"POST", body:bytes, headers:{"content-type":"application/pdf","x-attachment-name":"report.pdf","x-attachment-session":peer},
  })).json()).attachment;
  const history = async () => (await f.fetcher(path(peer))).json();
  const initial = await history();
  const live = await subscribe(f.fetcher,path(peer,"stream"),initial.latestEventId);
  t.after(live.close);
  const command = { operationId:"fixture-artifact-publication", sessionId:peer, attachments:[attachment.id], work };
  const publish = (value, auth=true) => f.fetcher("/__agent_pocket/artifacts", {
    method:"POST", body:JSON.stringify(value), headers:auth ? {"x-pocket-control":overrides.controlToken} : {},
  });
  assert.equal((await publish(command,false)).status,401);
  assert.equal((await publish({ ...command, sessionId:other })).status,409);
  const first = await publish(command);
  assert.equal(first.status,201);
  const item = (await first.json()).message;
  const streamed = await live.next("message");
  assert.equal(streamed.id,undefined);
  assert.equal(streamed.data.id,item.id);
  live.close();
  await f.close();
  await f.start(overrides);
  const retry = await publish(command);
  assert.equal(retry.status,200);
  assert.equal((await retry.json()).message.id,item.id);
  assert.equal((await publish({ ...command, sourceMessageId:"changed-source" })).status,409);
  const restarted = await history();
  assert.equal(restarted.latestEventId,initial.latestEventId);
  assert.equal(restarted.messages.filter(({ id }) => id===item.id).length,1);
  const task = await (await f.fetcher(path(peer,"artifacts")+"?taskId="+work.taskId)).json();
  assert.deepEqual(task.deliveries,[item]);
  const reconnect = await subscribe(f.fetcher,path(peer,"stream"),initial.latestEventId);
  t.after(reconnect.close);
  assert.equal((await reconnect.next("message")).data.id,item.id);
  reconnect.close();
  assert.deepEqual(Buffer.from(await (await f.fetcher(attachment.url)).arrayBuffer()),bytes);
  const op = "fixture-working-receipt";
  const sent = await f.fetcher(path(peer), {method:"POST",body:JSON.stringify({
    operationId:op, mode:"queue", text:"Receipt fixture", work,
  })});
  const original = await sent.json();
  assert.equal(sent.status,202,JSON.stringify(original));
  assert.deepEqual(original.work,work);
  const routes = ["/api/runtime/v1/operations/" + op, "/api/runtime/v1/operations/by-ref/" + original.reference];
  for (const route of routes) {
    const entry = await fetch(f.runtimeUrl()+route,{headers:{authorization:"Bearer "+runtimeToken}});
    assert.equal(entry.status,200);
    assert.equal((await entry.json()).work,undefined);
  }
  const bySession = await fetch(f.runtimeUrl()+"/api/runtime/v1/sessions/"+encodeURIComponent(peer)+"/operations",{headers:{authorization:"Bearer "+runtimeToken}});
  const operations = (await bySession.json()).operations;
  assert(operations.some(receipt=>receipt.operationId===op));
  assert.equal(operations.find(receipt=>receipt.operationId===op).work,undefined);
});
