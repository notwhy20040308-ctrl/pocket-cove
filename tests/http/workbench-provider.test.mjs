import { createProjectContext } from "../../gateway/bff/apm/project-context.mjs";
import { createWorkbenchProvider } from "../../gateway/bff/apm/workbench-provider.mjs";
import { json } from "../../gateway/http/json-response.mjs";
import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { mergeMissionsSnapshots, projectNativeMissions } from "../../gateway/bff/native-missions.mjs";

const appKey = "isolated-workbench-provider-key";
const apmToken = "isolated-workbench-apm-token";

async function listen(t, server) {
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => {
    server.closeAllConnections();
    return new Promise(resolve => server.close(resolve));
  });
  return "http://127.0.0.1:" + server.address().port;
}

function jsonl(rows) {
  return rows.map(row => JSON.stringify(row)).join("\n") + "\n";
}

async function seedCodexSubagentFixture(dir, workspaceDir) {
  const codexHome = join(dir, "codex");
  const sessionsDir = join(codexHome, "sessions");
  await mkdir(sessionsDir, { recursive: true });
  await mkdir(workspaceDir, { recursive: true });

  const parentId = "parent-thread-001";
  const childId = "child-subagent-001";
  const parentRollout = join(sessionsDir, "parent.jsonl");
  const childRollout = join(sessionsDir, "child.jsonl");
  const nowIso = new Date().toISOString();

  await writeFile(parentRollout, jsonl([
    { type: "session_meta", payload: { id: parentId, cwd: workspaceDir } },
    { type: "response_item", payload: { type: "message", role: "user", content: [{ type: "input_text", text: "Coordinate native workers" }] }, timestamp: nowIso },
  ]));
  await writeFile(childRollout, jsonl([
    { type: "session_meta", payload: { id: childId, cwd: workspaceDir } },
    { type: "response_item", payload: { type: "message", role: "assistant", content: [{ type: "output_text", text: "Auditing gateway workbench seam" }] }, timestamp: nowIso },
  ]));

  const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  db.exec(`
    CREATE TABLE threads (
      id TEXT PRIMARY KEY,
      title TEXT,
      rollout_path TEXT,
      updated_at INTEGER,
      updated_at_ms INTEGER,
      preview TEXT,
      archived INTEGER,
      cwd TEXT,
      source TEXT,
      attached_thread_parent_id TEXT,
      agent_nickname TEXT
    );
    CREATE TABLE thread_spawn_edges (
      parent_thread_id TEXT,
      child_thread_id TEXT PRIMARY KEY,
      status TEXT
    );
  `);
  const nowSec = Math.floor(Date.now() / 1000);
  const nowMs = nowSec * 1000;
  const insertThread = db.prepare("INSERT INTO threads VALUES (?,?,?,?,?,?,?,?,?,?,?)");
  insertThread.run(parentId, "Main Coordinator", parentRollout, nowSec, nowMs, "Coordinate native workers", 0, workspaceDir, "cli", null, null);
  const subSource = JSON.stringify({ subagent: { thread_spawn: { parent_thread_id: parentId, depth: 1, agent_role: "worker" } } });
  insertThread.run(childId, "Gateway Worker Subagent", childRollout, nowSec, nowMs, "Auditing gateway workbench seam", 0, workspaceDir, subSource, null, "Scout");
  db.prepare("INSERT INTO thread_spawn_edges VALUES (?,?,?)").run(parentId, childId, "open");
  db.close();

  const history = new DatabaseSync(join(codexHome, "thread_history_1.sqlite"));
  history.exec("CREATE TABLE thread_turns(thread_id TEXT, rollout_ordinal INTEGER, status TEXT, PRIMARY KEY(thread_id, rollout_ordinal))");
  history.prepare("INSERT INTO thread_turns VALUES (?,?,?)").run(childId, 1, "inProgress");
  history.close();

  return { codexHome, parentKey: "codex:" + parentId, childKey: "codex:" + childId };
}

test("native children attach only to a unique active team in the same project", () => {
  const native = projectNativeMissions([
    { id: "codex:parent", projectId: "p" },
    { id: "codex:child", parentSessionId: "codex:parent", status: "running" },
  ]);
  const team = { project: "p", coordinator_session_key: "codex:parent", state: "working", members: [] };
  const first = { ...team, mission_id: "A" };
  const second = { ...team, mission_id: "B" };
  const closed = { ...team, mission_id: "C", state: "ended", is_active: false };
  const other = { ...team, mission_id: "D", project: "other" };
  const independent = native.missions[0].mission_id;
  function owner(...missions) {
    return mergeMissionsSnapshots({ missions }, native).missions
      .flatMap(m => m.members.filter(s => s.session_key === "codex:child").map(() => m.mission_id));
  }
  assert.deepEqual(owner(first, second), [independent]);
  assert.deepEqual(owner(second, first), [independent]);
  assert.deepEqual(owner(other, closed), [independent]);
  assert.deepEqual(owner(closed, other, first), ["A"]);
  assert.deepEqual(owner(first, other, closed), ["A"]);
});

test("projectNativeMissions and mergeMissionsSnapshots deduplicate by mission, parent session, and member session", () => {
  const sessions = [
    {
      id: "codex:root-1",
      agent: "codex",
      title: "Primary Coordinator",
      projectId: "agent-pocket",
      sessionKind: "primary",
      status: "idle",
      updatedAt: "2026-12-10T10:00:00.000Z",
    },
    {
      id: "codex:sub-1",
      agent: "codex",
      title: "Subagent Worker A",
      parentSessionId: "codex:root-1",
      sessionKind: "subagent",
      status: "running",
      headline: "Running tests",
      updatedAt: "2026-12-10T10:05:00.000Z",
    },
    {
      id: "codex:sub-nested",
      agent: "codex",
      title: "Nested Reviewer",
      parentSessionId: "codex:sub-1",
      sessionKind: "subagent",
      status: "idle",
      preview: "Review completed cleanly",
      updatedAt: "2026-12-10T10:06:00.000Z",
    },
    {
      id: "antigravity:solo-parent",
      agent: "antigravity",
      title: "Standalone Native Swarm",
      projectId: "demo-app",
      sessionKind: "primary",
      status: "idle",
      updatedAt: "2026-12-10T09:00:00.000Z",
    },
    {
      id: "antigravity:solo-sub",
      agent: "antigravity",
      title: "Approval Needed Subagent",
      parentSessionId: "antigravity:solo-parent",
      sessionKind: "subagent",
      status: "waiting",
      waitReason: "approval",
      pendingApproval: { title: "Allow file write" },
      updatedAt: "2026-12-10T10:07:00.000Z",
    },
  ];

  const projected = projectNativeMissions(sessions);
  assert.equal(projected.ok, true);
  assert.equal(projected.source, "gateway_native");
  assert.equal(projected.missions.length, 2);
  // Attention sorts ahead of working.
  assert.equal(projected.missions[0].mission_id, "native--antigravity--solo-parent");
  assert.equal(projected.missions[0].state, "attention");
  assert.equal(projected.missions[0].members[0].state_reason, "pending_approval");
  assert.equal(projected.missions[0].members[0].headline, "Allow file write");

  assert.equal(projected.missions[1].mission_id, "native--codex--root-1");
  assert.equal(projected.missions[1].state, "working");
  assert.equal(projected.missions[1].counts.total, 2);
  assert.equal(projected.missions[1].counts.working, 1);
  assert.equal(projected.missions[1].counts.ended, 1);

  // Merge with APM mission that shares coordinator_session_key "codex:root-1" and already tracks "codex:sub-1".
  const apmSnapshot = {
    ok: true,
    missions: [
      {
        mission_id: "M-managed-1",
        title: "Managed Swarm",
        project: "agent-pocket",
        coordinator_session_key: "codex:root-1",
        state: "working",
        is_active: true,
        counts: { total: 1, working: 1, standby: 0, attention: 0, ended: 0 },
        eligible_settle_count: 0,
        can_settle_all: false,
        total_tokens: 1200,
        total_calls: 3,
        updated_at: "2026-12-10T10:04:00.000Z",
        members: [
          {
            member_id: "C-1",
            mission_id: "M-managed-1",
            title: "Tracked Worker",
            role: "worker",
            origin: "agentbus",
            platform: "codex",
            session_key: "codex:sub-1",
            state: "working",
            state_reason: "running",
            outcome: "pending",
            usage: { tokens_used: 1200, calls_total: 3 },
            actions: ["view", "send", "halt"],
            updated_at: "2026-12-10T10:04:00.000Z",
          },
        ],
      },
    ],
    summary: {
      total_missions: 1, active_missions: 1, ended_missions: 0,
      total_members: 1, working_members: 1, standby_members: 0, attention_members: 0, ended_members: 0,
      total_tokens: 1200, total_calls: 3,
    },
    alerts: [{ alert_id: "A-1" }],
    next_cursor: 12,
  };

  const merged = mergeMissionsSnapshots(apmSnapshot, projected);
  assert.equal(merged.missions.length, 2);
  assert.deepEqual(merged.alerts, [{ alert_id: "A-1" }]);
  assert.equal(merged.next_cursor, 12);

  // M-managed-1 absorbed codex:sub-nested without duplicating codex:sub-1 or creating a duplicate native--codex--root-1 mission.
  const managed = merged.missions.find(m => m.mission_id === "M-managed-1");
  assert.ok(managed);
  assert.equal(merged.missions.some(m => m.mission_id === "native--codex--root-1"), false);
  assert.deepEqual(managed.members.map(m => m.session_key).sort(), ["codex:sub-1", "codex:sub-nested"]);
  assert.equal(managed.counts.total, 2);
  assert.equal(managed.counts.working, 1);
  assert.equal(managed.counts.ended, 1);
  assert.equal(merged.summary.total_missions, 2);
  assert.equal(merged.summary.attention_members, 1);
  assert.equal(merged.summary.working_members, 1);
  assert.equal(merged.summary.ended_members, 1);
  assert.equal(merged.summary.total_tokens, 1200);
});

test("LocalWorkspaceProvider serves native missions and structured 501 for unsupported ledger routes", async t => {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-local-wb-"));
  const workspaceDir = join(dir, "sample-project");
  const { codexHome, parentKey, childKey } = await seedCodexSubagentFixture(dir, workspaceDir);

  const gateway = await createGateway({
    appKey,
    stateDir: join(dir, "state"),
    defaultWorkspaces: [workspaceDir],
    projectPeers: { "codex:peer-session": { id: "peer-proj", name: "Peer Project" } },
    codexHome,
    antigravityBrain: join(dir, "brain"), antigravityUsageSnapshot: null,
  }, { workbenchProvider: createWorkbenchProvider });
  t.after(async () => {
    await gateway.close();
    await rm(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 }).catch(() => {});
  });
  const base = await listen(t, gateway.server);
  const headers = { "X-Pocket-App-Key": appKey };

  // 1. /api/health advertises LocalWorkspaceProvider capabilities.
  const healthRes = await fetch(base + "/api/health?readonly=1", { headers });
  assert.equal(healthRes.status, 200);
  const health = await healthRes.json();
  assert.deepEqual(health.workbench, {
    provider: "local-workspace",
    capabilities: { projects: true, issues: false, ideas: false, batches: false, missions: true, collab: false },
  });

  // 2. /api/workbench/projects returns local workspace + peer projects and workbench metadata.
  const projectsRes = await fetch(base + "/api/workbench/projects", { headers });
  assert.equal(projectsRes.status, 200);
  const projectsBody = await projectsRes.json();
  assert.equal(projectsBody.ok, true);
  assert.equal(projectsBody.apmAvailable, true);
  assert.deepEqual(projectsBody.workbench, health.workbench);
  assert.ok(projectsBody.projects.some(p => p.id === "sample-project" && p.name === "sample-project"));
  assert.ok(projectsBody.projects.some(p => p.id === "peer-proj" && p.name === "Peer Project"));

  // 3. /api/workbench/directory classifies local workspace session cleanly.
  const dirRes = await fetch(base + "/api/workbench/directory", { headers });
  assert.equal(dirRes.status, 200);
  const dirBody = await dirRes.json();
  const parentSession = dirBody.sessions.find(s => s.id === parentKey);
  assert.ok(parentSession);
  assert.equal(parentSession.projectId, "sample-project");
  assert.equal(parentSession.projectSource, "cwd_prefix");

  // 4. GET /api/workbench/missions projects native subagents directly with zero APM running.
  const missionsRes = await fetch(base + "/api/workbench/missions?include_ended=true", { headers });
  assert.equal(missionsRes.status, 200);
  const missionsBody = await missionsRes.json();
  assert.equal(missionsBody.ok, true);
  assert.equal(missionsBody.source, "gateway_native");
  assert.equal(missionsBody.next_cursor, 0);
  assert.deepEqual(missionsBody.alerts, []);
  assert.equal(missionsBody.missions.length, 1);
  assert.equal(missionsBody.missions[0].mission_id, "native--codex--parent-thread-001");
  assert.equal(missionsBody.missions[0].project, "sample-project");
  assert.equal(missionsBody.missions[0].coordinator_session_key, parentKey);
  assert.equal(missionsBody.missions[0].members.length, 1);
  assert.equal(missionsBody.missions[0].members[0].session_key, childKey);
  assert.equal(missionsBody.missions[0].members[0].origin, "native_subagent");
  assert.equal(missionsBody.missions[0].members[0].role, "subagent");

  // 5. Unsupported ledger routes return clean structured 501 with neutral hop: "workbench_provider".
  for (const [method, path, body] of [
    ["GET", "/api/workbench/issues", undefined],
    ["GET", "/api/workbench/ideas", undefined],
    ["GET", "/api/workbench/batches", undefined],
    ["POST", "/api/workbench/missions/native--codex--parent-thread-001/settle", "{}"],
  ]) {
    const res = await fetch(base + path, {
      method,
      headers: { ...headers, ...(body ? { "Content-Type": "application/json" } : {}) },
      body,
    });
    assert.equal(res.status, 501, `${method} ${path}`);
    assert.equal(res.headers.get("x-pocket-hop"), "workbench_provider");
    assert.equal(res.headers.get("x-pocket-error-code"), "WORKBENCH_CAPABILITY_UNSUPPORTED");
    const err = await res.json();
    assert.equal(err.ok, false);
    assert.equal(err.code, "WORKBENCH_CAPABILITY_UNSUPPORTED");
    assert.equal(err.hop, "workbench_provider");
    assert.equal(err.provider, "local-workspace");
  }

  // 6. Blocked routes still return 404.
  assert.equal((await fetch(base + "/api/workbench/swarm", { headers })).status, 404);
});

test("gateway with apmConnectionFile activates ApmWorkbenchProvider, cuts boomerang, merges native missions, and forwards neutral headers", async t => {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-apm-wb-"));
  const workspaceDir = join(dir, "sample-project");
  const { codexHome, parentKey, childKey } = await seedCodexSubagentFixture(dir, workspaceDir);

  const received = [];
  let roleList;
  const apmServer = createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    received.push({
      method: req.method,
      url: req.url,
      workbenchClient: req.headers["x-workbench-client"],
      legacyMobile: req.headers["x-pocket-mobile"],
      auth: req.headers.authorization,
      body: Buffer.concat(chunks).toString("utf8"),
    });
    const url = new URL(req.url, "http://127.0.0.1");
    if (url.pathname === "/api/projects/coordinators") {
      res.writeHead(200, { "Content-Type": "application/json" });
      return res.end(JSON.stringify({ ok: true, items: [
        { project: "sample-project", session_id: "codex:lead", label: "Owner", aliases: ["alias"], note: "private", roles: roleList },
      ] }));
    }
    if (url.pathname === "/api/coordinator-roles" && req.method === "POST") {
      const { project, action, ...role } = JSON.parse(received.at(-1).body);
      roleList = [{ ...role, revision: 1 }, {...role, gatewayId:"other-host",name:"Other",revision:1}];
      res.writeHead(200, { "Content-Type": "application/json" });
      return res.end(JSON.stringify({ ok:true, roles:roleList.slice(0,1) }));
    }
    if (url.pathname === "/api/integration/project-state") {
      res.writeHead(200, { "Content-Type": "application/json" });
      return res.end(JSON.stringify({
        schemaVersion: 2,
        available: true,
        projects: [{ id: "sample-project", name: "Sample Project", workspace: workspaceDir }],
        tasks: [],
        bindings: [],
        sessionProjectBindings: [],
      }));
    }
    if (url.pathname === "/api/issues" && url.searchParams.get("triggerHeaderCode") === "1") {
      res.writeHead(409, {
        "Content-Type": "application/json",
        "X-APM-Error-Code": "APM_LEDGER_LOCKED",
        "X-Workbench-Error-Code": "WORKBENCH_LOCKED",
      });
      return res.end(JSON.stringify({ message: "账本锁定中" }));
    }
    if (url.pathname === "/api/issues" || url.pathname === "/api/ideas" || url.pathname === "/api/batches") {
      res.writeHead(200, { "Content-Type": "application/json" });
      return res.end(JSON.stringify({ ok: true, items: [{ id: "ITEM-1", project: "sample-project" }], total: 1 }));
    }
    if (url.pathname === "/api/swarm/missions") {
      res.writeHead(200, { "Content-Type": "application/json" });
      return res.end(JSON.stringify({
        ok: true,
        missions: [
          {
            mission_id: "M-apm-1",
            title: "APM Managed Mission",
            project: "sample-project",
            coordinator_session_key: "codex:other-coordinator",
            state: "working",
            is_active: true,
            counts: { total: 1, working: 1, standby: 0, attention: 0, ended: 0 },
            eligible_settle_count: 0,
            can_settle_all: false,
            total_tokens: 500,
            total_calls: 2,
            updated_at: "2026-12-10T10:00:00.000Z",
            members: [
              {
                member_id: "C-apm-1",
                mission_id: "M-apm-1",
                title: "APM Worker",
                role: "worker",
                origin: "agentbus",
                platform: "codex",
                session_key: "codex:apm-worker-1",
                state: "working",
                state_reason: "running",
                outcome: "pending",
                usage: { tokens_used: 500, calls_total: 2 },
                actions: ["view", "send", "halt"],
                updated_at: "2026-12-10T10:00:00.000Z",
              },
            ],
          },
        ],
        summary: {
          total_missions: 1, active_missions: 1, ended_missions: 0,
          total_members: 1, working_members: 1, standby_members: 0, attention_members: 0, ended_members: 0,
          total_tokens: 500, total_calls: 2,
        },
        alerts: [],
        next_cursor: 5,
      }));
    }
    res.writeHead(404, { "Content-Type": "application/json" }).end(JSON.stringify({ error: "not_found" }));
  });
  const apmOrigin = await listen(t, apmServer);
  const apmConnectionFile = join(dir, "apm.json");
  await writeFile(apmConnectionFile, JSON.stringify({ url: apmOrigin, token: apmToken }));

  const gateway = await createGateway({
    appKey,
    apmConnectionFile,
    stateDir: join(dir, "state"),
    codexHome,
    antigravityBrain: join(dir, "brain"), antigravityUsageSnapshot: null,
    lumiDatabase: join(dir, "lumi.sqlite"),
    lumiBaseUrl: "http://127.0.0.1:1",
    fridgeBaseUrl: "http://127.0.0.1:1",
  });
  t.after(async () => {
    await gateway.close();
    await rm(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 }).catch(() => {});
  });
  const base = await listen(t, gateway.server);
  const headers = { "X-Pocket-App-Key": appKey };

  // 1. /api/health advertises ApmWorkbenchProvider with all capabilities enabled.
  const health = await (await fetch(base + "/api/health?readonly=1", { headers })).json();
  assert.deepEqual(health.workbench, {
    provider: "apm",
    capabilities: { projects: true, issues: true, ideas: true, batches: true, missions: true, collab: true },
  });
  const catalogue = await (await fetch(base + "/api/workbench/projects?include_coordinators=1", { headers })).json();
  assert.deepEqual(catalogue.coordinators, { available: true, items: [
    { project: "sample-project", sessionId: "codex:lead", label: "Owner", aliases: ["alias"] },
  ] });
  roleList = [];
  const directory = async () => (await (await fetch(base + "/api/workbench/projects?include_coordinators=1", { headers })).json())
    .coordinators.items[0];
  const published = await directory();
  assert.equal(published.roleGatewayId, health.gatewayId);
  assert.deepEqual(published.roles, []);
  const change = gatewayId => fetch(base + "/api/workbench/coordinator-roles", {
    method:"POST", headers, body:JSON.stringify({gatewayId, id:"R", project:published.project, action:"assign",
      name:"Review", duty:"tests", sessionId:"codex:worker", revision:0, title:"Reviewer"}),
  });
  const count = received.length;
  assert.equal((await change("other-host")).status, 409);
  assert.equal(received.length, count);
  const saved = await change(health.gatewayId);
  assert.equal(saved.status, 200);
  const current = await directory();
  assert.deepEqual(current.roles, (await saved.json()).roles);
  assert.equal(current.sessionId, "codex:lead");
  assert.equal(current.roles.length, 1);
  assert.equal(current.roles[0].revision, 1);

  // 2. Proxies /issues, /ideas, /batches and forwards X-Workbench-Client: mobile.
  for (const area of ["issues", "ideas", "batches"]) {
    const res = await fetch(base + "/api/workbench/" + area, { headers });
    assert.equal(res.status, 200, area);
    const body = await res.json();
    assert.equal(body.ok, true);
    assert.equal(received.at(-1).workbenchClient, "mobile");
    assert.equal(received.at(-1).auth, "Bearer " + apmToken);
  }

  // 3. Accepts neutral X-Workbench-Error-Code / X-APM-Error-Code when JSON omits code.
  const errRes = await fetch(base + "/api/workbench/issues?triggerHeaderCode=1", { headers });
  assert.equal(errRes.status, 409);
  const errBody = await errRes.json();
  assert.equal(errBody.code, "WORKBENCH_LOCKED");

  // 4. GET /api/workbench/missions cuts boomerang (sends include_native=0 to APM) and merges local native mission.
  const missionsRes = await fetch(base + "/api/workbench/missions?include_ended=true&limit=50", { headers });
  assert.equal(missionsRes.status, 200);
  const missionsBody = await missionsRes.json();
  const apmMissionCall = received.findLast(entry => entry.url.startsWith("/api/swarm/missions"));
  assert.ok(apmMissionCall);
  assert.equal(apmMissionCall.workbenchClient, "mobile");
  assert.match(apmMissionCall.url, /include_native=0/);
  assert.match(apmMissionCall.url, /include_native_subagents=0/);

  assert.equal(missionsBody.missions.length, 2);
  assert.equal(missionsBody.next_cursor, 5);
  assert.ok(missionsBody.missions.some(m => m.mission_id === "M-apm-1"));
  const nativeMission = missionsBody.missions.find(m => m.mission_id === "native--codex--parent-thread-001");
  assert.ok(nativeMission);
  assert.equal(nativeMission.coordinator_session_key, parentKey);
  assert.equal(nativeMission.members[0].session_key, childKey);
  assert.equal(missionsBody.summary.total_missions, 2);
  assert.equal(missionsBody.summary.total_members, 2);

  // 5. Explicit include_native=false skips local native subagent merge and passes false to APM.
  const noNativeRes = await fetch(base + "/api/workbench/missions?include_native=false", { headers });
  assert.equal(noNativeRes.status, 200);
  const noNativeBody = await noNativeRes.json();
  assert.equal(noNativeBody.missions.length, 1);
  assert.equal(noNativeBody.missions[0].mission_id, "M-apm-1");
  const noNativeCall = received.findLast(entry => entry.url.startsWith("/api/swarm/missions"));
  assert.match(noNativeCall.url, /include_native=false/);
});

test("a SQLite workbench provider supplies projects and ledger routes across gateway reload", async t => {
  const dir = await mkdtemp(join(tmpdir(), "pocket-injected-workbench-"));
  const config = { stateDir: dir, appKey: "isolated-sqlite-workbench-key", codexHome: dir, antigravityBrain: dir,
    antigravityUsageSnapshot: null, usageIndexMode: "legacy", apmConnectionFile: join(dir, "unused-apm.json") };
  let gateway;
  let closes = 0;
  t.after(async () => { await gateway?.close(); await rm(dir, { recursive: true, force: true }); });

  function workbenchProvider({ config, overrides }) {
    const db = new DatabaseSync(join(dir, "local-workbench.sqlite"));
    db.exec("CREATE TABLE IF NOT EXISTS issues (id TEXT PRIMARY KEY, title TEXT NOT NULL)");
    if (closes === 0) db.prepare("INSERT INTO issues VALUES (?, ?)").run("ISS-1", "Persisted issue");
    const snapshot = () => ({ available: true, projects: [{ id: "local", name: "Local project" }], tasks: [], bindings: [] });
    const projectContext = createProjectContext(config, overrides, {
      snapshot, cached: snapshot, close() { closes++; db.close(); },
    });
    return {
      id: "sqlite",
      projectContext,
      capabilities: () => ({ projects: true, issues: true, ideas: false, batches: false, missions: false }),
      handleRoute(req, res, url) {
        if (req.method !== "GET" || url.pathname !== "/api/workbench/issues") return false;
        json(res, 200, { ok: true, items: db.prepare("SELECT id, title FROM issues").all() });
        return true;
      },
      close: () => projectContext.close(),
    };
  }

  for (let start = 0; start < 2; start++) {
    gateway = await createGateway(config, { workbenchProvider });
    await once(gateway.server.listen(0, "127.0.0.1"), "listening");
    const get = async path => {
      const origin = "http://127.0.0.1:" + gateway.server.address().port;
      const response = await fetch(origin + path, { headers: { "X-Pocket-App-Key": config.appKey } });
      assert.equal(response.status, 200, path);
      return response.json();
    };
    assert.equal((await get("/api/health")).workbench.provider, "sqlite");
    assert.equal((await get("/api/workbench/projects")).workbench.capabilities.issues, true);
    assert.deepEqual((await get("/api/workbench/issues")).items, [{ id: "ISS-1", title: "Persisted issue" }]);
    assert.equal((await gateway.projectState.snapshot()).projects[0].id, "local");
    await gateway.close();
    assert.equal(closes, start + 1);
  }
});
