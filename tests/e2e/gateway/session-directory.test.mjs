import { strict as assert } from "node:assert";
import { appendFile, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { sessionFamily } from "../../../gateway/contracts/session-family.mjs";
import { permitted as relayPermitted } from "../../../gateway/contracts/mobile-routes.mjs";
import { id, agId, at, path, row, jsonl, response, local, fixture } from "./fixture.mjs";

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
  db.exec("PRAGMA busy_timeout = 5000");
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
  async function assertActiveCount(readCount, expected) {
    const deadline = performance.now() + 4500;
    let actual = await readCount();
    while (actual !== expected && performance.now() < deadline) {
      await delay(100);
      actual = await readCount();
    }
    assert.equal(actual, expected);
  }
  for (const catalogue of ["/api/agents/sessions", "/api/runtime/v1/sessions"]) {
    const list = async query => (await (await f.fetcher(catalogue + query)).json()).sessions;
    const codex = await list("?agent=codex&limit=1");
    assert.deepEqual(codex.map(({ id, sessionKind, subagentCount }) => ({ id, sessionKind, subagentCount })),
      [{ id: "codex:" + id, sessionKind: "primary", subagentCount: 1 }]);
    assert.equal(codex[0].activeSubagentCount, 0);
    history.exec("UPDATE thread_turns SET status='inProgress' WHERE rollout_ordinal=2");
    await assertActiveCount(async () => (await list("?agent=codex&limit=1"))[0].activeSubagentCount, 1);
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
  const activeCount = async () => {
    const page = await (await f.fetcher("/api/agents/sessions?agent=codex&limit=1")).json();
    return page.sessions[0].activeSubagentCount;
  };
  const boundary = (type, timestamp = Date.now()) => jsonl([{ type: "event_msg", timestamp: new Date(timestamp).toISOString(),
    payload: { type, turn_id: "fixture-turn" } }]);
  const index = new DatabaseSync(join(f.root, "codex", "state_5.sqlite"));
  t.after(() => index.close());
  index.exec("PRAGMA busy_timeout = 5000");
  const edgeStatus = index.prepare("UPDATE thread_spawn_edges SET status=? WHERE child_thread_id='codex-edge-only'");
  edgeStatus.run("running");
  await assertActiveCount(activeCount, 1);
  edgeStatus.run("closed");
  await assertActiveCount(activeCount, 0);
  edgeStatus.run("open");
  const updated = index.prepare("UPDATE threads SET updated_at=? WHERE id='codex-edge-only'");
  updated.run(1);
  history.exec("UPDATE thread_turns SET status='inProgress' WHERE rollout_ordinal=2");
  await appendFile(codexChild, boundary("task_started", Date.now() - 24 * 3600_000));
  await assertActiveCount(activeCount, 0);
  await appendFile(codexChild, boundary("task_started"));
  await assertActiveCount(activeCount, 1);
  updated.run(Math.floor(Date.now() / 1000));
  history.exec("DROP TABLE thread_turns");
  await assertActiveCount(activeCount, 1);
  await appendFile(codexChild, boundary("task_complete"));
  await assertActiveCount(activeCount, 0);
});


test("ISS-392 Antigravity HTTP pins round-trip through merged desktop annotations", async t => {
  const f = await fixture(t);
  const summaries = new DatabaseSync(join(f.root,"conversation_summaries.db"));
  t.after(() => summaries.close());
  summaries.exec("CREATE TABLE conversation_summaries(conversation_id TEXT PRIMARY KEY,title TEXT,raw_summary BLOB)");
  const persist = summaries.prepare("INSERT OR REPLACE INTO conversation_summaries VALUES(?,?,?)");
  let annotations = { pinned: false, markedAsUnread: true };
  let rejectWrite = false;
  function desktopPin(pinned) {
    annotations = { ...annotations, pinned };
    persist.run(agId, "Synthetic", Buffer.from([122, 2, 96, Number(pinned)]));
  }
  desktopPin(false);
  const hub = await local(async (req, res) => {
    if (req.url.endsWith("/GetAllCascadeTrajectories")) {
      return response(res, 200, { trajectorySummaries: { [agId]: { annotations, status: "CASCADE_RUN_STATUS_IDLE" } } });
    }
    if (req.url.endsWith("/UpdateConversationAnnotations")) {
      const chunks = [];
      for await (const part of req) chunks.push(part);
      const request = JSON.parse(Buffer.concat(chunks));
      if (rejectWrite) return response(res, 503, {});
      if (request.cascadeIds?.[0] !== agId || request.mergeAnnotations !== true) return response(res, 422, {});
      desktopPin(request.annotations.pinned);
      return response(res, 200, {});
    }
    return response(res, 404, {});
  });
  t.after(hub.close);
  const file = join(f.root, "pin-owner.json");
  await writeFile(file, JSON.stringify({ httpPort: Number(new URL(hub.url).port), csrfToken: "fixture", lsVersion: "2.38.0" }));
  await f.close();
  await f.start({ antigravityAgentApi: { connectionFile: file } });
  const pin = path("antigravity:" + agId, "pin");
  const first = async () => (await (await f.fetcher("/api/workbench/directory?agent=antigravity")).json()).sessions[0];
  const patch = (pinned, operationId) => f.fetcher(pin, { method: "PATCH", body: JSON.stringify({ pinned, operationId }) });
  assert.equal((await first()).pinned, false);
  desktopPin(true);
  assert.equal((await first()).pinned, true);
  let result = await patch(false, "native-ag-clear");
  assert.equal(result.status, 200);
  assert.equal((await result.json()).pinSource, "native");
  assert.deepEqual(annotations, { pinned: false, markedAsUnread: true });
  assert.equal((await first()).pinned, false);
  assert.equal((await patch(true, "native-ag-pin")).status, 200);
  assert.equal(annotations.pinned, true);
  desktopPin(false);
  assert.equal((await first()).pinned, false);
  rejectWrite = true;
  assert.equal((await patch(true, "native-ag-retry")).status, 502);
  assert.equal((await first()).pinned, false);
  rejectWrite = false;
  assert.equal((await patch(true, "native-ag-retry")).status, 200);
  assert.equal(annotations.pinned, true);
});

test("ISS-392 Codex pin follows the native section and writes through the desktop owner", async t => {
  const f = await fixture(t);
  const sessionId = "01984de2-0000-7000-8000-000000000001";
  const pinnedSection = "01984de2-8f74-7c91-a3b2-5c5e937cf318";
  const key = "codex:" + sessionId;
  const pin = path(key, "pin");
  const patch = (pinned, operationId) => f.fetcher(pin, {
    method: "PATCH", body: JSON.stringify({ pinned, operationId }),
  });
  await f.close();
  const home = join(f.root, "codex");
  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  t.after(() => db.close());
  db.exec("PRAGMA busy_timeout=1000; ALTER TABLE threads ADD COLUMN thread_section_id TEXT");
  db.prepare("UPDATE threads SET id=? WHERE id=?").run(sessionId, id);
  const recent = db.prepare("INSERT INTO threads (id,title,rollout_path,updated_at,updated_at_ms,preview,archived) VALUES (?,?,?,?,?,?,0)");
  for (let i = 1; i <= 105; i++) {
    recent.run("newer-" + i, "Newer thread", f.codexLog, 1800000000 + i, (1800000000 + i) * 1000, "");
  }
  const setSection = db.prepare("UPDATE threads SET thread_section_id=? WHERE id=?");
  const desktopPin = value => setSection.run(value ? pinnedSection : null, sessionId);
  const state = () => db.prepare("SELECT thread_section_id FROM threads WHERE id=?").get(sessionId).thread_section_id;
  let ownerWrites = 0;
  let pinVersion;
  const bridge = await local(async (req, res) => {
    if (req.url === "/status") return response(res, 200, { initialized: true, pinVersion });
    if (req.url !== "/control") return response(res, 404, {});
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const { method, params } = JSON.parse(Buffer.concat(chunks));
    if (method !== "thread/pin/set" || params.threadId !== sessionId) return response(res, 422, {});
    ownerWrites++;
    desktopPin(params.pinned);
    return response(res, 200, { result: { pinned: params.pinned } });
  });
  t.after(bridge.close);
  const controlFile = join(f.root, "codex-owner.json"), tokenFile = join(f.root, "codex-owner.token");
  await writeFile(controlFile, JSON.stringify({ port: Number(new URL(bridge.url).port) }));
  await writeFile(tokenFile, "a".repeat(64));
  const nativeConfig = { codexNativeDesktop: { controlFile, tokenFile, sessions: [sessionId] } };
  await f.start();
  assert.equal((await patch(true, "old-gateway-override")).status, 200);
  await f.close();
  await f.start(nativeConfig);
  const detail = async () => (await (await f.fetcher(pin)).json()).pinned;
  const list = async () => (await (await f.fetcher("/api/workbench/directory?agent=codex&limit=1")).json()).sessions[0];
  assert.equal(await detail(), false, "old gateway overrides cannot shadow the desktop");
  const pinCapabilities = async () => (await (await f.fetcher("/api/agents/platforms")).json())
    .platforms.find(p => p.id === "codex").capabilities.sessionPin;
  assert.equal((await pinCapabilities()).nativeWrite, false);
  assert.equal((await patch(true, "native-codex-owner-upgrade")).status, 503);
  assert.equal(ownerWrites, 0);
  pinVersion = 1;
  desktopPin(true);
  const listed = await list();
  assert.deepEqual([listed.id, listed.pinned, listed.pinSource], [key, true, "native"]);
  const replies = await Promise.all([patch(false, "native-codex-unpin"), patch(false, "native-codex-unpin")]);
  assert(replies.every(reply => reply.status === 200));
  const receipts = await Promise.all(replies.map(reply => reply.json()));
  assert(receipts.every(receipt => receipt.pinSource === "native"));
  assert.notEqual(receipts[0].replayed, receipts[1].replayed);
  assert.equal(ownerWrites, 1);
  assert.equal(state(), null);
  assert.equal((await list()).pinned, false);
  const result = await patch(true, "native-codex-pin");
  assert.equal(result.status, 200);
  assert.equal(state(), pinnedSection);
  desktopPin(false);
  assert.equal(await detail(), false);
  await f.close();
  await f.start(nativeConfig);
  assert.equal((await (await patch(true, "native-codex-pin")).json()).replayed, true);
  assert.equal(state(), null, "a replay must not re-pin a desktop-unpinned session");
  assert.equal((await patch(false, "native-codex-pin")).status, 409);
  assert.equal((await pinCapabilities()).nativeWrite, true);
});
test("ISS-392 gateway-only platforms use one durable pin store and preserve receipt semantics", async t => {
  const f = await fixture(t);
  await f.close();
  const home = join(f.root, "codex"), file = join(home, "state_5.sqlite");
  const db = new DatabaseSync(file);
  db.exec("ALTER TABLE threads ADD COLUMN is_pinned INTEGER DEFAULT 0");
  const insert = db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?,?)");
  for (let i = 1; i <= 110; i++) {
    insert.run("recent-" + i, "Synthetic " + i, f.codexLog, 1800000000 + i, (1800000000 + i) * 1000, "", 0, 0);
  }
  db.prepare("UPDATE threads SET is_pinned=1 WHERE id=?").run(id);
  db.close();
  await writeFile(join(home, ".codex-global-state.json"), JSON.stringify({ "pinned-thread-ids": [id] }));
  await mkdir(join(f.root, "gateway"), { recursive: true });
  const old = new DatabaseSync(join(f.root, "gateway", "session-pins.sqlite"));
  old.exec("DROP TABLE receipts; CREATE TABLE receipts(operation TEXT PRIMARY KEY,session TEXT NOT NULL,pinned INTEGER NOT NULL,at TEXT)");
  old.prepare("INSERT INTO receipts VALUES (?,?,?,?)").run("legacy-receipt", "codex:" + id, 0, null);
  old.close();
  await f.start();
  const { platforms } = await (await f.fetcher("/api/agents/platforms")).json();
  const caps = agent => platforms.find(p => p.id === agent).capabilities.sessionPin;
  for (const agent of ["codex", "antigravity", ...platforms.filter(p => p.id === "lumi").map(p => p.id)]) {
    assert.deepEqual(caps(agent), { mobileWrite: true, nativeRead: false, nativeWrite: false, nativeTimestamp: false });
  }
  const key = "codex:" + id, pin = path(key, "pin");
  const lists = ["/api/agents/sessions", "/api/workbench/directory"];
  const list = async base => {
    const res = await f.fetcher(base + "?agent=codex&limit=1");
    assert.equal(res.status, 200);
    return (await res.json()).sessions[0];
  };
  const patch = async (pinned, operationId, status = 200) => {
    const res = await f.fetcher(pin, { method: "PATCH", body: JSON.stringify({ pinned, operationId }) });
    assert.equal(res.status, status);
    return res.json();
  };
  const detail = async () => (await (await f.fetcher(pin)).json());
  await patch("false", "pin-invalid", 400);
  assert.equal((await patch(false, "legacy-receipt")).pinSource, "mobile");
  assert.equal((await detail()).pinned, false);
  for (const base of lists) assert.equal((await list(base)).id, "codex:recent-110");
  const visibleRoute = lists[1] + "?agent=codex&limit=1";
  const etag = (await f.fetcher(visibleRoute)).headers.get("etag");
  const conditional = () => f.fetcher(visibleRoute, { headers: { "if-none-match": etag } });
  assert.equal((await conditional()).status, 304);
  const op = await patch(true, "pin-restore");
  assert.equal((await conditional()).status, 200);
  assert.equal((await detail()).pinnedAt, op.pinnedAt);
  assert.equal(new Date(op.pinnedAt).toISOString(), op.pinnedAt);
  assert.equal((await patch(true, "pin-repeat")).pinnedAt, op.pinnedAt);
  await patch(false, "pin-restore", 409);
  for (const base of lists) {
    const row = await list(base);
    assert.deepEqual([row.id, row.pinned, row.pinSource], [key, true, "mobile"]);
  }
  const [a, b] = await Promise.all([patch(false, "pin-clear-two"), patch(false, "pin-clear-two")]);
  assert.notEqual(a.replayed, b.replayed);
  await f.close();
  await f.start({ holdSessionWrites: true });
  const held = await detail();
  assert.deepEqual([held.pinned, held.canPin], [false, false]);
  await patch(true, "pin-held-write", 503);
  assert(relayPermitted("PATCH", pin) && relayPermitted("GET", lists[1]));
  assert(!relayPermitted("POST", pin) && !relayPermitted("PATCH", pin + "?unsafe=1"));
});

test("ISS-125 mobile directory, Antigravity detail and timeline follow durable project decisions", async t => {
  const f = await fixture(t);
  await f.close();
  const session = "antigravity:" + agId;
  const route = "/api/agents/sessions/" + encodeURIComponent(session);
  const summaries = new DatabaseSync(join(f.root, "conversation_summaries.db"));
  summaries.exec("CREATE TABLE conversation_summaries(conversation_id,title,workspace_uris)");
  summaries.prepare("INSERT INTO conversation_summaries VALUES(?,?,?)")
    .run(agId, "Fixture", JSON.stringify([pathToFileURL(f.root).href]));
  summaries.close();
  const state = { schemaVersion: 1, available: true,
    projects: [{ id: "home", name: "Home", workspace: f.root }, { id: "other", name: "Other" },
      { id: "hidden", selectable: false }, { id: "general", name: "Real project named general" }],
    tasks: [{ id: "milestone", projectId: "other", title: "Pending", stage: "in_progress", updatedAt: at(10) }],
    bindings: [], sessionProjectBindings: [], workChangeReceipts: [{ projectId: "", changeId: "global" }],
    sharedChanges: [{ id: "global", projectId: "" }, { id: "repo", resource: { projectId: "home", key: "fixture" } }] };
  const apm = await local((_req, res) => response(res, 200, state));
  t.after(apm.close);
  const file = join(f.root, "apm.json");
  await writeFile(file, JSON.stringify({ url: apm.url, token: "isolated" }));
  const config = { apmConnectionFile: file, projectPeers: { ["ANTIGRAVITY:" + agId]: { id: "other", name: "Other" } } };
  await f.start(config);
  const get = async url => {
    const response = await f.fetcher(url);
    assert.equal(response.status, 200, url);
    return response.json();
  };
  const patch = async (body, status = 200) => {
    const response = await f.fetcher(route + "/project", { method: "PATCH", body: JSON.stringify(body) });
    assert.equal(response.status, status);
    return response.json();
  };
  const catalogue = "/api/workbench/projects";
  const list = "/api/agents/sessions";
  const timeline = "/api/timeline?groupBy=project";
  assert.equal((await get(route)).projectSource, "manual");
  const automatic = await patch({ operationId: "restore", action: "auto" });
  assert.equal(automatic.projectId, "home");
  const [detail, page, directory, groups, picker] = await Promise.all([
    get(route), get(route + "/messages"), get(list + "?projectId=home"), get(timeline + "&projectId=home"), get(catalogue),
  ]);
  for (const row of [detail, page.session, directory.sessions[0], groups.projects[0].entries[0]]) {
    assert.equal(row.projectSource, "cwd_prefix");
    assert.equal(row.projectId, "home");
  }
  for (const view of [detail, page.session, directory, groups, picker]) assert.equal(view.projectRevision, automatic.revision);
  assert.deepEqual(detail.project, { id: "home", name: "Home", color: "#31675C" });
  assert.deepEqual(groups.sharedChanges.map(row => row.id), ["repo"]);
  assert.deepEqual((await get(timeline)).sharedChanges.map(row => row.id), ["global", "repo"]);
  const other = picker.projects.find(p => p.id === "other");
  assert.deepEqual([other.sessionCount, other.activeSessionCount, other.milestoneCount], [0, 0, 1]);
  assert.equal(other.byPlatform.apm.milestoneCount, 1);
  assert.equal(picker.projects.some(p => p.id === "hidden"), false);
  assert.equal((await get(timeline + "&viewVersion=2&projectId=other")).projects[0].entries.length, 1);
  const etag = (await f.fetcher(catalogue)).headers.get("etag");
  assert.equal((await f.fetcher(catalogue, { headers: { "if-none-match": etag } })).status, 304);
  const set = { action: "set", projectId: "other", operationId: "assign" };
  assert.equal((await patch(set)).projectId, "other");
  assert.equal((await patch({ ...set, projectId: "hidden", operationId: "invalid" }, 404)).error, "PROJECT_NOT_FOUND");
  const moved = await f.fetcher(catalogue, { headers: { "if-none-match": etag } });
  assert.equal(moved.status, 200);
  assert.equal((await moved.json()).projects.find(p => p.id === "other").byPlatform.antigravity.sessionCount, 1);
  assert.deepEqual((await get(list + "?projectId=home")).sessions, []);
  assert.equal((await patch({ operationId: "clear", action: "clear" })).projectId, null);
  await f.close();
  await f.start(config);
  assert.equal((await patch(set)).replayed, true);
  assert.equal((await patch({ ...set, projectId: "home" }, 409)).error, "OP_CONFLICT");
  const cleared = await get(route);
  assert.equal(cleared.projectSource, "manual");
  assert.equal(cleared.projectId, null);
  assert.equal(cleared.project, undefined);
  assert.ok((await get(timeline + "&projectId=general")).projects[0].entries.some(e => e.id === session));
  assert.deepEqual((await get(timeline + "&viewVersion=2&projectId=general")).projects, []);
  assert.equal((await get(timeline + "&viewVersion=2&projectId=")).projects[0].id, null);
  assert.equal((await patch({ operationId: "again", action: "auto" })).projectSource, "cwd_prefix");
  await f.close();
  await f.start(config);
  assert.equal((await get(route)).projectSource, "cwd_prefix");
});
