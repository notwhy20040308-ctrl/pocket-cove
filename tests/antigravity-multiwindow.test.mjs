import assert from "node:assert/strict";
import { once } from "node:events";
import { appendFile, mkdir, mkdtemp, utimes, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { pathToFileURL } from "node:url";
import { antigravityAdapter } from "../gateway/adapters/antigravity/adapter.mjs";
import { createGateway } from "../gateway/create-gateway.mjs";
import { tmpdir } from "node:os";

const parent = "parent-session";
async function fixture(t) {
  const base = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(base, { recursive: true });
  const dir = await mkdtemp(join(base, "ag-windows-"));
  const brain = join(dir, "brain");
  const summaries = join(dir, "summaries.db");
  const db = new DatabaseSync(summaries);
  t.after(() => db.close());
  db.exec("CREATE TABLE conversation_summaries(conversation_id TEXT, title TEXT, workspace_uris TEXT, parent_conversation_id TEXT, status TEXT, killed INTEGER)");
  const project = join(dir, "project A");
  const uri = pathToFileURL(project).href;
  db.prepare("INSERT INTO conversation_summaries VALUES (?, 'parent', ?, NULL, 'idle', 0)").run(parent, uri);
  const logs = join(brain, parent, ".system_generated", "logs");
  await mkdir(logs, { recursive: true });
  await writeFile(join(logs, "transcript.jsonl"), "");
  const config = { antigravityBrain: brain, antigravitySummaries: summaries, antigravityUsageSnapshot: null,
    antigravityAgentApi: { daemonDirectory: dir, createIdeVersion: "same" } };
  const adapter = antigravityAdapter(config);
  t.after(() => adapter.close());
  async function hub(number, cwd) {
    const state = { workspaces: [pathToFileURL(cwd).href], calls: [], rows: {
      [parent]: { status: "CASCADE_RUN_STATUS_IDLE", stepCount: 2, lastModifiedTime: "2001-01-01" },
    } };
    const server = createServer(async (req, res) => {
      const method = req.url.split("/").at(-1);
      let json = "";
      for await (const chunk of req) json += chunk;
      const body = JSON.parse(json);
      state.calls.push({ method, body });
      if (method === "ListMcpPrompts" && state.promptsOffline) { res.writeHead(503).end("{}"); return; }
      if (method === "SendUserCascadeMessage" && state.lostReply) { res.destroy(); return; }
      if (method === "SendUserCascadeMessage" && state.rejectCommand) { res.writeHead(400).end("{}"); return; }
      const responses = {
        GetSlashCommands: { commands: state.commands ?? [] },
        GetAllWorkflows: { workflows: state.workflows ?? [] },
        ListMcpPrompts: { prompts: state.prompts ?? [] },
        GetWorkspaceInfos: { workspaceInfos: state.workspaces.map(workspaceUri => ({ workspaceUri })) },
        GetAllCascadeTrajectories: { trajectorySummaries: state.rows },
        GetCascadeModelConfigData: { clientModelConfigs: [{ modelId: "window-" + number, modelOrAlias: { alias: "fast" } }] },
        StartCascade: { cascadeId: body.cascadeId },
        SendUserCascadeMessage: {},
      };
      res.writeHead(Object.hasOwn(responses, method) ? 200 : 404, { "content-type": "application/json" });
      res.end(JSON.stringify(responses[method] ?? {}));
    });
    server.listen(0, "127.0.0.1");
    await once(server, "listening");
    t.after(() => { server.closeAllConnections(); return new Promise(resolve => server.close(resolve)); });
    const file = join(dir, "hub_" + number + ".json");
    await writeFile(file, JSON.stringify({ httpPort: server.address().port, csrfToken: "fixture", lsVersion: "same" }));
    await utimes(file, number, number);
    return state;
  }
  return { adapter, db, dir, project, hub, config, brain };
}

test("Antigravity elects a mirrored owner for delivery and model settings and creates in one matching IDE", async t => {
  const { adapter, dir, project, hub } = await fixture(t);
  const a = await hub(1, project);
  const b = await hub(2, join(dir, "other"));
  async function sendTo(expected, strategy = "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION") {
    const before = expected.calls.length;
    const result = await adapter.send(parent, "next message", "op", "P-J1");
    assert.deepEqual(result, { queueDisposition: "accepted", nativeAccepted: true });
    const writes = expected.calls.slice(before).filter(call => call.method === "SendUserCascadeMessage");
    assert.equal(writes.length, 1);
    assert.equal(writes[0].body.deliveryStrategy, strategy);
  }
  b.rows[parent].stepCount = 8;
  await sendTo(a);
  assert.equal((await adapter.modelSettings.read(parent)).options[0].id, "window-1");
  b.rows[parent].status = "CASCADE_RUN_STATUS_RUNNING";
  await sendTo(b, "MESSAGE_DELIVERY_STRATEGY_WHEN_IDLE");
  b.rows[parent].status = "CASCADE_RUN_STATUS_IDLE";
  await adapter.create({ cwd: project, initialMessage: "new" });
  assert.equal(a.calls.filter(c => c.method === "StartCascade").length, 1);
  assert.equal(b.calls.filter(c => c.method === "StartCascade").length, 0);

  a.workspaces = [];
  await sendTo(b); // Longer trajectory.
  a.rows[parent].stepCount = 8;
  a.rows[parent].lastModifiedTime = "2002-01-01";
  await sendTo(a);
  await adapter.create({ cwd: dir, initialMessage: "new here" });
  assert.equal(a.calls.filter(c => c.method === "StartCascade").length, 2);
  a.rows[parent].lastModifiedTime = b.rows[parent].lastModifiedTime;
  await sendTo(b); // Same revision in both IDEs. Newer registration wins.
  await sendTo(b);
});

test("slash catalog and native commands survive retries, owner changes and gateway reload", async t => {
  const { config, dir, project, hub } = await fixture(t);
  const live = await hub(1, project);
  const mirror = await hub(2, dir);
  live.commands = ["boost", "compact", "goal", "plan", "browser", "grill-me", "learn", "schedule", "teamwork"].map(name => ({
    description: "use " + name, info: { type: "SLASH_COMMAND_TYPE_SYSTEM", name, modelFacingText: "private definition" },
  }));
  live.workflows = [{ name: "compact", description: "user recipe", path: join(project, "workflow.md"), content: "private recipe" }];
  live.prompts = ["first", "first", "second"].map(serverName => ({
    serverName, name: "debug-scene", description: "Inspect the scene", arguments: [{ name: "scene" }],
  }));
  config.antigravityAgentApi.geminiHome = join(dir, "gemini");
  for (const [root, names] of [
    [join(config.antigravityAgentApi.geminiHome, "config/plugins/skillshub/skills"), ["both", "plugin-only"]],
    [join(project, "skills"), ["both", "project-only"]],
  ]) {
    for (const name of names) {
      await mkdir(join(root, name), { recursive: true });
      await writeFile(join(root, name, "SKILL.md"), "---\nname: " + name + "\ndescription: 技能说明\n---\nprivate");
    }
  }
  const appKey = "catalog-fixture";
  let gateway, base;
  async function start() {
    gateway = await createGateway({ ...config, appKey, runtimeToken: "slash-runtime-token", stateDir: join(dir, "state"), codexHome: dir });
    gateway.server.listen(0, "127.0.0.1");
    await once(gateway.server, "listening");
    base = "http://127.0.0.1:" + gateway.server.address().port;
  }
  await start();
  t.after(() => gateway.close());
  const path = "/api/agents/sessions/antigravity%3A" + parent;
  const request = (suffix, options = {}) => fetch(base + suffix, { ...options,
    headers: { "x-pocket-app-key": appKey, "accept-encoding": "identity", ...options.headers } });
  const list = headers => request(path + "/slash-commands", { headers });
  const post = input => request(path + "/slash-commands/execute", { method: "POST", body: JSON.stringify(input) });
  const response = await list();
  const catalog = await response.json();
  assert.equal(response.status, 200, JSON.stringify(catalog));
  const tag = response.headers.get("etag");
  assert.ok(tag);
  assert.ok(!JSON.stringify(catalog).includes("private"));
  const entries = catalog.slashCommands;
  const prompts = entries.filter(row => row.source === "prompt");
  assert.equal(prompts.length, 2);
  assert.deepEqual(prompts.map(row => row.name).sort(), ["first:debug-scene", "second:debug-scene"]);
  assert.ok(prompts.every(row => row.aliases.includes("debug-scene") && row.executionKind === "discovery_only"));
  assert.equal(new Set(prompts.map(row => row.id)).size, 2);
  assert.equal((await post({ commandId: prompts[0].id, operationId: "read-only-mcp" })).status, 422);
  assert.ok(!live.calls.some(call => call.method === "GetMcpPrompt"));
  live.promptsOffline = true;
  const withoutMcp = await (await list()).json();
  assert.deepEqual(withoutMcp.slashCommands, entries.filter(row => row.source !== "prompt"));
  live.promptsOffline = false;
  assert.equal(entries.filter(row => row.name === "compact").length, 2);
  assert.deepEqual(entries.filter(row => row.source === "skill").map(row => row.name).sort(), ["both", "plugin-only", "project-only"]);
  assert.equal(entries.find(row => row.name === "browser").executionKind, "discovery_only");
  assert.equal(entries.find(row => row.name === "model").executionKind, "client_local");
  live.commands.reverse();
  const unchanged = await list({ "if-none-match": tag });
  assert.equal(unchanged.status, 304);
  assert.equal((await unchanged.arrayBuffer()).byteLength, 0);
  assert.equal((await (await list({ "if-none-match": tag, "accept-encoding": "gzip" })).json()).catalogRevision, catalog.catalogRevision);
  for (const view of [path, path + "/status"]) {
    assert.equal((await (await request(view)).json()).slashCatalogRevision, catalog.catalogRevision);
  }
  const directory = await (await request("/api/agents/sessions?agent=antigravity")).json();
  assert.equal(directory.sessions.find(s => s.id === "antigravity:" + parent).slashCatalogRevision, catalog.catalogRevision);
  const cursor = (await (await request(path + "/messages?limit=1")).json()).latestEventId;
  async function openStream() {
    const response = await request(path + "/stream", { headers: { "Last-Event-ID": cursor }, signal: AbortSignal.timeout(5000) });
    assert.equal(response.status, 200);
    return response.body.pipeThrough(new TextDecoderStream()).getReader();
  }
  async function frame(reader, event) {
    let text = "";
    while (true) {
      const chunk = await reader.read();
      assert.equal(chunk.done, false);
      text += chunk.value;
      const packet = text.split("\n\n").slice(0, -1).find(s => s.startsWith("event: " + event + "\n"));
      if (packet) return JSON.parse(packet.split("\n").find(line => line.startsWith("data: ")).slice(6));
    }
  }
  const reader = await openStream();
  try {
    assert.equal((await frame(reader, "status")).slashCatalogRevision, catalog.catalogRevision);
    live.workflows[0].description = "updated recipe";
    const changed = await (await list()).json();
    assert.notEqual(changed.catalogRevision, catalog.catalogRevision);
    assert.equal((await frame(reader, "slashCatalogChanged")).catalogRevision, changed.catalogRevision);
  } finally { await reader.cancel(); }
  const restored = await openStream();
  try {
    assert.notEqual((await frame(restored, "status")).slashCatalogRevision, catalog.catalogRevision);
  } finally { await restored.cancel(); }
  live.workflows[0].description = "user recipe";
  for (const name of ["compact", "plan", "goal", "boost", "grill-me", "learn", "schedule", "teamwork"]) {
    const input = { operationId: "slash-op-" + name, commandId: "session." + name,
      expectedCatalogRevision: catalog.catalogRevision, ...(name === "compact" ? {} : { args: { text: "  task" } }) };
    const replies = await Promise.all([post(input), post(input)]);
    assert.deepEqual(replies.map(r => r.status), [202, 202]);
    const [first, second] = await Promise.all(replies.map(r => r.json()));
    assert.deepEqual(first, second);
    assert.equal(first.startStepIndex, 2);
    assert.equal(first.receiptState, "accepted");
    const writes = live.calls.filter(c => c.method === "SendUserCascadeMessage" && c.body.items[0].item.slashCommand.info.name === name);
    assert.equal(writes.length, 1);
    assert.deepEqual(writes[0].body.items, [{ item: { slashCommand: {
      info: live.commands.find(c => c.info.name === name).info, argumentValues: {} } } }, ...(name === "compact" ? [] : [{ text: "  task" }])]);
  }
  assert.equal((await post({ commandId: "session.compact" })).status, 400);
  for (const row of [entries.find(row => row.name === "both"), entries.find(row => row.source === "workflow")]) {
    const input = { commandId: row.id, operationId: "catalog-exec-" + row.source, expectedEntryRevision: row.entryRevision };
    assert.equal((await post(input)).status, 202);
    const item = live.calls.findLast(c => c.method === "SendUserCascadeMessage").body.items[0].item;
    if (row.source === "skill") assert.equal(item.slashCommand.info.definitionPath, join(project, "skills/both/SKILL.md"));
    else assert.equal(item.recipe.systemPrompt, "private recipe");
  }
  assert.equal((await post({ operationId: "slash-bad-args", commandId: "session.goal" })).status, 422);
  const prior = { operationId: "slash-op-compact", commandId: "session.compact", expectedCatalogRevision: catalog.catalogRevision };
  const saved = await (await post(prior)).json();
  await new Promise(resolve => gateway.runtimeServer.listen(0, "127.0.0.1", resolve));
  const runtimeUrl = "http://127.0.0.1:" + gateway.runtimeServer.address().port +
    "/api/runtime/v1/sessions/antigravity%3A" + parent + "/slash-commands";
  const runtimeHeaders = { authorization: "Bearer slash-runtime-token" };
  assert.equal((await fetch(runtimeUrl, { headers: { "x-pocket-app-key": appKey } })).status, 401);
  assert.equal((await (await fetch(runtimeUrl, { headers: runtimeHeaders })).json()).catalogRevision, catalog.catalogRevision);
  assert.deepEqual(await (await fetch(runtimeUrl + "/execute", { headers: runtimeHeaders, method: "POST", body: JSON.stringify(prior) })).json(), saved);
  const lost = { ...prior, operationId: "slash-lost-reply" };
  const writeCount = () => live.calls.filter(c => c.method === "SendUserCascadeMessage").length;
  live.rejectCommand = true;
  const rejected = await post({ ...prior, operationId: "slash-rejected" });
  assert.equal(rejected.status, 422);
  assert.equal((await rejected.json()).code, "ANTIGRAVITY_COMMAND_REJECTED");
  live.rejectCommand = false;
  live.lostReply = true;
  const beforeLoss = writeCount();
  const uncertain = await (await post(lost)).json();
  assert.equal(uncertain.receiptState, "uncertain");
  assert.equal(uncertain.error, "ANTIGRAVITY_COMMAND_UNCERTAIN");
  await gateway.close();
  await start();
  live.lostReply = false;
  assert.deepEqual(await (await post(lost)).json(), uncertain);
  assert.equal(writeCount(), beforeLoss + 1);
  mirror.rows[parent].status = "CASCADE_RUN_STATUS_RUNNING";
  const latest = await (await list({ "if-none-match": tag })).json();
  assert.notEqual(latest.catalogRevision, catalog.catalogRevision);
  assert.deepEqual(await (await post(prior)).json(), saved);
  const receipt = await (await request("/api/operations/" + prior.operationId)).json();
  assert.deepEqual(receipt.result, saved);
  assert.equal(receipt.receiptState, "accepted");
  const stale = { ...prior, operationId: "slash-new-stale" };
  for (let i = 0; i < 2; i++) {
    const rejection = await post(stale);
    assert.equal(rejection.status, 409);
    const error = await rejection.json();
    assert.equal(error.code, "CATALOG_STALE");
    assert.equal(error.catalogRevision, latest.catalogRevision);
  }
  assert.equal((await (await post({ ...prior, commandId: "session.plan" })).json()).code, "OP_CONFLICT");
  assert.equal(mirror.calls.filter(c => c.method === "SendUserCascadeMessage").length, 0);
});

test("Antigravity history and replay unwrap native user input and preserve literal XML in Markdown and tools", async t => {
  const { adapter, brain } = await fixture(t);
  const logs = join(brain, parent, ".system_generated", "logs");
  const transcript = join(logs, "transcript.jsonl");
  const body = "  Markdown\r\n```xml\r\n</USER_REQUEST>\r\n<ADDITIONAL_METADATA>literal</ADDITIONAL_METADATA>\r\n```  ";
  const wrap = text => ["<USER_REQUEST>", text, "</USER_REQUEST>", "<ADDITIONAL_METADATA>", "private",
    "</ADDITIONAL_METADATA>", "<USER_SETTINGS_CHANGE>", "settings", "</USER_SETTINGS_CHANGE>"].join("\r\n");
  const user = { step_index: 0, type: "USER_INPUT", source: "USER_EXPLICIT", status: "DONE",
    created_at: new Date().toISOString(), content: wrap(body) };
  const planner = { ...user, step_index: 1, type: "PLANNER_RESPONSE", source: "MODEL",
    content: body, tool_calls: [{ name: "run_command", arguments: { command: "echo test" } }] };
  const before = await adapter.page(parent, null, 10);
  await appendFile(transcript, [user, planner].map(row => JSON.stringify(row) + "\n").join(""));
  const page = await adapter.page(parent, null, 10);
  assert.deepEqual(page.messages.map(m => m.text), [body, body]);
  const changes = await adapter.changes(parent, before.latestEventId);
  assert.deepEqual(changes.events.filter(e => e.message).map(e => e.message.text), [body, body]);
  assert.ok(changes.events.some(e => e.activities?.length || e.activity));

  const full = { ...user, step_index: 2 };
  const compact = { ...full, content: "<USER_REQUEST>\npartial<truncated 100 bytes>", truncated_fields: ["content"] };
  await appendFile(transcript, JSON.stringify(compact) + "\n");
  const partial = await adapter.changes(parent, changes.next);
  assert.equal(partial.events.find(e => e.message?.id === "ag-2")?.message.text, "partial<truncated 100 bytes>");
  await writeFile(join(logs, "transcript_full.jsonl"), JSON.stringify(full) + "\n");
  const repaired = await adapter.changes(parent, partial.next);
  assert.equal(repaired.events.find(e => e.message?.id === "ag-2")?.message.text, body);
});

test("Antigravity projects native queue support and counts visible active direct children across session views", async t => {
  const { adapter, db, config, hub, project, brain } = await fixture(t);
  const live = await hub(1, project);
  const child = db.prepare("INSERT INTO conversation_summaries VALUES (?, 'child', NULL, ?, ?, ?)");
  child.run("child-streaming", parent, "streaming", 0);
  child.run("child-waiting", parent, "waiting", 0);
  child.run("child-hub", parent, "idle", 0);
  child.run("child-ended", parent, "CASCADE_RUN_STATUS_IDLE", 0);
  child.run("child-killed", parent, "running", 1);
  child.run("other-parent-child", "other-parent", "running", 0);
  child.run("child-transcript", parent, null, 0);
  const log = join(brain, "child-transcript", ".system_generated", "logs");
  await mkdir(log, { recursive: true });
  await writeFile(join(log, "transcript.jsonl"), JSON.stringify({
    type: "USER_INPUT", source: "USER_EXPLICIT", status: "DONE", created_at: new Date().toISOString(), content: "work",
  }) + "\n");
  live.rows["child-hub"] = { status: "CASCADE_RUN_STATUS_RUNNING" };
  const check = view => {
    assert.equal(view.subagentCount, 6);
    assert.equal(view.activeSubagentCount, 4);
    assert.equal(view.acceptsRunningQueue, false);
  };
  assert.equal(adapter.acceptsRunningQueue(parent), false);
  check(await adapter.describe(parent));
  const page = await adapter.page(parent, null, 1);
  check(page.session);
  check((await adapter.list(5))[0]);
  check(await adapter.changes(parent, page.latestEventId));
  assert.equal(live.calls.filter(c => c.method === "GetCascadeTrajectorySteps").length, 0);
  let time = Date.now();
  t.mock.method(Date, "now", () => time);
  live.rows["child-hub"].status = "CASCADE_RUN_STATUS_IDLE";
  db.prepare("UPDATE conversation_summaries SET status='idle' WHERE conversation_id='child-streaming'").run();
  time += 3000;
  assert.equal((await adapter.describe(parent)).activeSubagentCount, 2);

  const readonly = antigravityAdapter({ ...config, antigravityAgentApi: undefined });
  t.after(() => readonly.close());
  assert.equal(readonly.acceptsRunningQueue(parent), false);
  assert.equal((await readonly.describe(parent)).acceptsRunningQueue, false);
  const local = await readonly.page(parent, null, 1);
  assert.equal(local.session.acceptsRunningQueue, false);
  assert.equal((await readonly.changes(parent, local.latestEventId)).acceptsRunningQueue, false);
});

test("ISS-106 settles a child's asynchronous command only on its own task completion receipt", async t => {
  const { adapter, brain, db, config, dir } = await fixture(t);
  const child = "child-worker";
  db.prepare("INSERT INTO conversation_summaries VALUES (?, 'worker', NULL, ?, NULL, 0)").run(child, parent);
  const logs = join(brain, child, ".system_generated", "logs");
  await mkdir(logs, { recursive: true });
  const transcript = join(logs, "transcript.jsonl");
  const created_at = new Date().toISOString();
  const planner = (step_index, content, tool_calls) => ({ step_index, created_at, source: "MODEL",
    type: "PLANNER_RESPONSE", status: "DONE", content, tool_calls });
  const task = child + "/task-87";
  const receipt = (step_index, sender) => ({ step_index, created_at, source: "SYSTEM", type: "SYSTEM_MESSAGE",
    status: "DONE", content: "The following is a <SYSTEM_MESSAGE> not actually sent by the user.\n\n<SYSTEM_MESSAGE>\n" +
      `[Message] timestamp=${created_at} sender=${sender} priority=MESSAGE_PRIORITY_HIGH content=Task id "${sender}" finished with result:\n` +
      "Command exited with code 1.\n</SYSTEM_MESSAGE>" });
  const append = (...rows) => appendFile(transcript, rows.map(row => JSON.stringify(row) + "\n").join(""));
  await appendFile(join(brain, parent, ".system_generated", "logs", "transcript.jsonl"),
    JSON.stringify({ step_index: 0, created_at, source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE", content: "work" }) + "\n");
  await append(planner(86, "", [{ name: "run_command", args: { CommandLine: "build" } }]),
    { step_index: 87, created_at, source: "MODEL", type: "GENERIC", status: "RUNNING",
      content: `Created At: ${created_at}\nTool is running as a background task with task id: ${task}\nTask Description: build` },
    planner(88, "Waiting for the build.", null), receipt(89, "other-worker/task-87"));
  assert.equal((await adapter.describe(child)).status, "running");
  assert.equal((await adapter.describe(parent)).activeSubagentCount, 1);
  await append(receipt(90, task), planner(91, "", [{ name: "send_message", args: {} }]),
    { step_index: 92, created_at, source: "MODEL", type: "GENERIC", status: "DONE" },
    planner(93, "Reported the result.", null));
  assert.equal((await adapter.describe(child)).status, "idle");
  const parentView = await adapter.describe(parent);
  assert.equal(parentView.status, "running");
  assert.equal(parentView.activeSubagentCount, 0);
  const children = await adapter.list(10, { parentSessionId: "antigravity:" + parent });
  assert.deepEqual(children.map(session => session.status), ["idle"]);
  const tools = await adapter.tools(child, "ag-93");
  assert.equal(tools.tools.find(tool => tool.name === "run_command").status, "failed");

  const appKey = "iss-106-fixture-key";
  const gateway = await createGateway({ ...config, appKey, stateDir: join(dir, "state"), codexHome: dir, usageHeatmapPrewarm: false });
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  t.after(() => gateway.close());
  async function status(id) {
    const response = await fetch("http://127.0.0.1:" + gateway.server.address().port +
      "/api/agents/sessions/antigravity%3A" + id + "/status", { headers: { "X-Pocket-App-Key": appKey } });
    assert.equal(response.status, 200);
    return response.json();
  }
  const ended = await status(child);
  assert.equal(ended.status, "idle");
  assert.notEqual(ended.sendModes.immediate.reasonCode, "TURN_SYNCING");
  assert.equal((await status(parent)).extensions.activeSubagentCount, 0);
  await append(planner(94, "", [{ name: "run_command", args: {} }]),
    { step_index: 95, created_at, source: "MODEL", type: "GENERIC", status: "RUNNING" },
    receipt(96, task), planner(97, "Waiting for the next command.", null));
  assert.equal((await status(child)).status, "running");
  assert.equal((await status(parent)).extensions.activeSubagentCount, 1);
});

test("Antigravity routes a running mobile queue submission to the owning IDE once across retries", async t => {
  const { config, dir, project, hub } = await fixture(t);
  const idle = await hub(1, project);
  const running = await hub(2, dir);
  running.rows[parent].status = "CASCADE_RUN_STATUS_RUNNING";
  const appKey = "ag-multiwindow-fixture";
  const gateway = await createGateway({ ...config, appKey, stateDir: join(dir, "state"), codexHome: dir, usageHeatmapPrewarm: false });
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  t.after(() => gateway.close());
  const route = "http://127.0.0.1:" + gateway.server.address().port + "/api/agents/sessions/antigravity%3A" + parent + "/messages";
  const send = (operationId = "ag-running-queue") => fetch(route, { method: "POST",
    headers: { "X-Pocket-App-Key": appKey, "content-type": "application/json" },
    body: JSON.stringify({ operationId, mode: "queue", text: operationId }) });
  for (let i = 0; i < 2; i++) {
    const response = await send();
    assert.equal(response.status, 202);
    assert.equal((await response.json()).waitReason, "WAITING_FOR_ACTIVE_TURN");
  }
  const behind = await (await send("ag-following")).json();
  assert.equal(behind.waitReason, "WAITING_FOR_QUEUE_HEAD");
  assert.equal(running.calls.some(c => c.method === "SendUserCascadeMessage"), false);
  const page = await fetch(route, { headers: { "X-Pocket-App-Key": appKey } }).then(res => res.json());
  assert.ok(page.session.capabilities.includes("cancelQueued"));
  assert.deepEqual(page.pendingOperations.map(op => [op.operationId, op.canCancel, op.canPromote]),
    [["ag-running-queue", true, true], ["ag-following", true, true]]);

  running.rows[parent].status = "CASCADE_RUN_STATUS_IDLE";
  const writes = () => [...idle.calls, ...running.calls].filter(c => c.method === "SendUserCascadeMessage");
  for (let i = 0; !writes().length && i < 40; i++) await new Promise(resolve => setTimeout(resolve, 150));
  assert.equal(writes().length, 1);
  const [head, follower] = page.pendingOperations;
  const body = writes()[0].body.items[0].text;
  assert.ok(body.includes(`合并 2 条排队消息：${head.reference}、${follower.reference}`));
  assert.match(body, /--- \[1\/2 · P-\w+ · \d\d:\d\d:\d\d\] ---\nag-running-queue\n\n--- \[2\/2 · P-\w+ · \d\d:\d\d:\d\d\] ---\nag-following$/);
  const lookup = ref => fetch(new URL("/api/operations/by-ref/" + ref, route), { headers: { "X-Pocket-App-Key": appKey } }).then(r => r.json());
  for (const row of page.pendingOperations) {
    const receipt = await lookup(row.reference);
    assert.equal(receipt.coalescedBatchId, head.operationId);
    assert.equal(receipt.operationId, row.operationId);
  }
  await send("ag-following");
  assert.equal(writes().length, 1);
  assert.ok(writes().every(({ body }) => body.deliveryStrategy === "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION"));
});

test("Antigravity SSE refreshes the active count when only the child finishes", async t => {
  const { db, config, dir } = await fixture(t);
  db.prepare("INSERT INTO conversation_summaries VALUES (?, 'child', NULL, ?, 'waiting', 0)").run("child-in-stream", parent);
  const appKey = "ag-stream-fixture";
  const gateway = await createGateway({ ...config, antigravityAgentApi: undefined, appKey, stateDir: join(dir, "state"),
    codexHome: dir, usageHeatmapPrewarm: false });
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  t.after(() => gateway.close());
  const session = "http://127.0.0.1:" + gateway.server.address().port + "/api/agents/sessions/antigravity%3A" + parent;
  const stream = await fetch(session + "/stream", { headers: { "X-Pocket-App-Key": appKey }, signal: AbortSignal.timeout(8000) });
  assert.equal(stream.status, 200);
  const reader = stream.body.pipeThrough(new TextDecoderStream()).getReader();
  let pending = "";
  const counts = [];
  try {
    while (counts.at(-1) !== 0) {
      const chunk = await reader.read();
      assert.equal(chunk.done, false);
      pending += chunk.value;
      const frames = pending.split("\n\n");
      pending = frames.pop();
      for (const frame of frames.filter(frame => frame.includes("event: status"))) {
        const payload = JSON.parse(frame.split("\n").find(line => line.startsWith("data: ")).slice(6));
        assert.equal(payload.extensions.subagentCount, 1);
        if (!counts.length) {
          assert.equal(payload.extensions.activeSubagentCount, 1);
          db.exec("UPDATE conversation_summaries SET status='idle' WHERE conversation_id='child-in-stream'");
        }
        counts.push(payload.extensions.activeSubagentCount);
      }
    }
  } finally { await reader.cancel(); }
});
