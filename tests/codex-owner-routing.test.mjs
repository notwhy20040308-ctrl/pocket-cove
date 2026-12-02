import assert from "node:assert/strict";
import { mkdir, mkdtemp, readFile, appendFile, writeFile } from "node:fs/promises";
import { once } from "node:events";
import { createServer } from "node:http";
import { createGateway } from "../gateway/create-gateway.mjs";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createCodexPlatform } from "../gateway/adapters/codex/index.mjs";
import { codexConfig } from "../gateway/adapters/codex/config.mjs";
import { tmpdir } from "node:os";

const evidence = resolve(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir());
const sharedThread = "same-native-id";
async function makeHome(root, name, text, id = sharedThread) {
  const home = join(root, name);
  const sessions = join(home, "sessions");
  await mkdir(sessions, { recursive: true });
  const rollout = join(sessions, "thread.jsonl");
  await writeFile(rollout, JSON.stringify({
    type: "response_item", timestamp: "2026-11-26T02:00:00.000Z",
    payload: { role: "user", type: "message", id: "native-item", content: [{ type: "input_text", text }] }
  }) + "\n");
  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT,title TEXT,rollout_path TEXT,updated_at INTEGER,updated_at_ms INTEGER,preview TEXT,archived INTEGER,cwd TEXT)");
  db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?,?)")
    .run(id, name, rollout, 1795658400, 1795658400000, text, 0, root);
  db.close();
  return home;
}

test("Codex keeps desktop and explicitly created workers in their original home", async t => {
  const root = await mkdtemp(join(evidence, "codex-owner-routing-"));
  const desktop = await makeHome(root, "desktop", "desktop history");
  const managed = await makeHome(root, "worker", "worker history");
  const queue = join(root, "queue.jsonl");
  const config = { stateDir: join(root, "gateway"), codexHome: desktop, codexManagedHome: managed,
    codexExe: process.execPath, codexCliArgs: [join(import.meta.dirname, "fake-codex.mjs"), queue] };
  const scopes = new Map();
  const files = { desktop: (scope, text, ref) => scopes.get(JSON.stringify([scope, text, ref])) };
  const platform = createCodexPlatform(config, { files });
  t.after(() => platform.close());
  const rows = await platform.session.list(10);
  assert.equal(rows.length, 2);
  const personal = rows.find(row => !row.instanceId);
  const worker = rows.find(row => row.instanceId);
  const health = await platform.session.health();
  assert.equal(health.ready, true);
  assert.equal(health.capabilities.canCreate, false);
  assert.equal(health.capabilities.canArchive, false);
  assert.equal(personal.canArchive, false);
  assert.equal(worker.canArchive, true);
  assert.equal((await platform.session.describe(sharedThread)).canArchive, false);
  assert.equal((await platform.session.describe(worker.id.slice(6))).canArchive, true);
  assert.equal(personal.id, "codex:" + sharedThread);
  assert.match(worker.id, /^codex:managed-[a-f0-9]{12}-same-native-id$/);
  assert.equal((await platform.session.page(sharedThread, null, 10)).messages[0].text, "desktop history");
  assert.equal((await platform.session.page(worker.id.slice(6), null, 10)).messages[0].text, "worker history");
  const workerKey = worker.id.slice(6);
  assert.equal((await platform.session.directoryMember(workerKey, {})).id, worker.id);
  const workerSource = await platform.session.mediaSource(workerKey, "native-item");
  assert.equal(workerSource.session.id, worker.id);
  assert.equal(workerSource.message.text, "worker history");
  const input = (text, ref, id) => JSON.stringify({
    type: "response_item", timestamp: "2026-11-26T02:00:01.000Z",
    payload: { role: "user", type: "message", id,
      content: [{ type: "input_text", text: "【AgentPocket " + ref + "】\n" + text }, { type: "input_image" }] },
  }) + "\n";
  const cursor = (await platform.session.page(worker.id.slice(6), null, 10)).latestEventId;
  scopes.set(JSON.stringify([worker.id, "   ", "P-F1"]), { text: "   ", attachments: [{ id: "worker-image" }] });
  const record = input("   ", "P-F1", "worker-image-row");
  await appendFile(join(managed, "sessions", "thread.jsonl"), record);
  await appendFile(join(desktop, "sessions", "thread.jsonl"), record);
  const workerPage = await platform.session.page(worker.id.slice(6), null, 10);
  const image = workerPage.messages.find(m => m.id === "worker-image-row");
  assert.deepEqual([image?.text, image?.attachments], ["   ", [{ id: "worker-image" }]]);
  const live = await platform.session.changes(worker.id.slice(6), cursor);
  assert.deepEqual(live.events.find(event => event.message?.id === "worker-image-row")?.message, image);
  assert.equal((await platform.session.page(sharedThread, null, 10)).messages.some(m => m.id === "worker-image-row"), false);
  await assert.rejects(platform.session.create({ cwd: root }), { code: "CODEX_OWNER_UNAVAILABLE" });
  await assert.rejects(platform.session.archive(sharedThread), { code: "CODEX_OWNER_UNAVAILABLE" });
  const checkpoints = [];
  const created = await platform.session.create({ cwd: root, purpose: "managed", title: "managed creation",
    onCreated: (id, session) => checkpoints.push({ id, session }) });
  assert.equal(checkpoints.length, 1);
  assert.equal(checkpoints[0].id, created.id);
  assert.equal(checkpoints[0].session.id, created.session.id);
  assert.equal(created.session.instanceId, worker.instanceId);
  assert.match((await readFile(queue + ".thread-starts.jsonl", "utf8")).trim(), /"ephemeral":false/);

  const appeared = await platform.session.list(10);
  assert.equal(appeared.filter(row => row.id === "codex:" + sharedThread).length, 1);
  assert(appeared.some(row => row.id === created.session.id));
  const route = await platform.session.validateSend(sharedThread, null);
  assert.equal(route.kind, "native-queue-only");
  const delivered = await platform.session.send(sharedThread, "safe offline queue", "original-id", "P-TEST", [], false, "queue", route);
  assert.equal(delivered.admissionId, "fixture-queued");
  assert.equal(delivered.startUnconfirmed, true);
  assert.match(await readFile(queue, "utf8"), /safe offline queue/);
});

test("Codex managed data rejects a shared or nested home", async () => {
  const root = await mkdtemp(join(evidence, "codex-home-isolation-"));
  const shared = join(root, "desktop");
  const nested = join(shared, "worker");
  await mkdir(nested, { recursive: true });
  const prior = process.env.CODEX_HOME;
  process.env.CODEX_HOME = shared;
  try {
    assert.throws(() => codexConfig({ codexManagedHome: shared }, () => undefined), /separate/);
    assert.throws(() => codexConfig({ codexManagedHome: nested }, () => undefined), /separate/);
    assert.throws(() => codexConfig({ codexManagedHome: root }, () => undefined), /separate/);
  } finally {
    if (prior === undefined) delete process.env.CODEX_HOME;
    else process.env.CODEX_HOME = prior;
  }
});

test("Codex history and changes clean legacy project envelopes while preserving explicit user XML", async t => {
  const root = await mkdtemp(join(evidence, "codex-legacy-body-"));
  const home = await makeHome(root, "desktop", "First");
  const platform = createCodexPlatform({ stateDir: join(root, "gateway"), codexHome: home }, {});
  t.after(() => platform.close());
  const page = () => platform.session.page(sharedThread, null, 10);
  const cursor = (await page()).latestEventId;
  const envelope = "# AGENTS.md instructions for work\n\n<INSTRUCTIONS>\nProject rules\n</INSTRUCTIONS>";
  const pageXml = "<external_codex_apps_open_page>private selection</external_codex_apps_open_page>";
  const records = [envelope + "\nActual request", pageXml, pageXml].map((text, i) => ({
    type: "response_item", timestamp: "2026-11-26T02:00:01.000Z",
    payload: { role: "user", type: "message", id: "legacy-" + i, content: [{ type: "input_text", text }],
      ...(i === 2 ? { internal_chat_message_metadata_passthrough: { content_item_kinds: ["user.text"] } } : {}) }
  }));
  await appendFile(join(home, "sessions", "thread.jsonl"), records.map(row => JSON.stringify(row) + "\n").join(""));
  const changes = await platform.session.changes(sharedThread, cursor);
  assert.deepEqual(changes.events.map(entry => entry.message?.text), ["Actual request", pageXml]);
  assert.deepEqual((await page()).messages.map(m => m.text), ["First", "Actual request", pageXml]);
});

test("first HTTP send discovers an unregistered idle thread and replays its ticket while the user item is pending", async t => {
  const root = await mkdtemp(join(evidence, "codex-discover-send-"));
  const id = "11111111-1111-4111-8111-111111111111";
  const codexHome = await makeHome(root, "desktop", "Earlier request", id);
  const calls = [];
  let active = false;
  const bridge = createServer(async (req, res) => {
    if (req.url === "/status") return res.end(JSON.stringify({ initialized: true }));
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const { method, params } = JSON.parse(Buffer.concat(chunks));
    calls.push(method);
    assert.equal(params.threadId, id);
    let result;
    switch (method) {
      case "thread/read": result = { thread: { id, status: { type: active ? "active" : "idle" } } }; break;
      case "thread/queue/add": active = true; result = { queuedSubmission: { id: "issued-ticket" } }; break;
      case "thread/queue/start": result = {}; break;
      case "thread/turns/list": result = { data: [{ id: "turn", status: "inProgress", items: [] }] }; break;
      default: return res.writeHead(422).end();
    }
    res.end(JSON.stringify({ result }));
  }).listen(0, "127.0.0.1");
  await once(bridge, "listening");
  t.after(() => { bridge.closeAllConnections(); bridge.close(); });
  const controlFile = join(root, "control.json"), tokenFile = join(root, "token");
  await writeFile(controlFile, JSON.stringify({ port: bridge.address().port }));
  await writeFile(tokenFile, "a".repeat(64));
  const gateway = await createGateway({ appKey: "fixture", stateDir: join(root, "gateway"), codexHome,
    codexNativeDesktop: { controlFile, tokenFile, sessions: [] }, antigravityBrain: root });
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  t.after(() => gateway.close());
  const url = "http://127.0.0.1:" + gateway.server.address().port + "/api/agents/sessions/codex%3A" + id + "/messages";
  const send = () => fetch(url, { method: "POST", headers: { "content-type": "application/json", "x-pocket-app-key": "fixture" },
    body: JSON.stringify({ mode: "steer", operationId: "first-direct-send", text: "Begin" }) });
  for (let i = 0; i < 2; i++) {
    const response = await send();
    const receipt = await response.json();
    assert.equal(response.status, 202, JSON.stringify(receipt));
    assert.equal(receipt.receiptState, "queued");
    assert.equal(receipt.admissionId, "issued-ticket");
  }
  assert.equal(calls.filter(method => method === "thread/queue/add").length, 1);
  assert.ok(!calls.includes("thread/resume") && !calls.includes("thread/queue/delete"));
});
