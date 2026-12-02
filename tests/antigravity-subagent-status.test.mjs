import { tmpdir } from "node:os";
import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";

const evidence = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-tests"));
const directory = "/api/agents/sessions";
const sessionPath = id => directory + "/" + encodeURIComponent("antigravity:" + id);

test("Antigravity parents, child rows, details and an open SSE stream agree when children are killed", async t => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "agy-child-status-"));
  const brain = join(root, "brain");
  const summaries = join(root, "conversation_summaries.db");
  const db = new DatabaseSync(summaries);
  t.after(() => db.close());
  db.exec(`CREATE TABLE conversation_summaries (conversation_id TEXT PRIMARY KEY, title TEXT,
    parent_conversation_id TEXT, nesting_depth INTEGER, agent_name TEXT, status TEXT, killed INTEGER)`);
  const add = db.prepare("INSERT INTO conversation_summaries VALUES (?, ?, ?, ?, ?, ?, ?)");
  const parent = "parent-status", stopped = "child-stopped", worker = "child-worker";
  add.run(parent, "Parent", null, 0, "main", "CASCADE_RUN_STATUS_IDLE", 0);
  add.run(stopped, "Stopped", parent, 1, "Reviewer", "CASCADE_RUN_STATUS_IDLE", 1);
  add.run(worker, "Worker", parent, 1, "Implementer", "CASCADE_RUN_STATUS_RUNNING", 0);
  const created_at = new Date().toISOString();
  const message = (step_index, source, type, content, more) =>
    JSON.stringify({ step_index, source, type, content, created_at, status: "DONE", ...more }) + "\n";
  for (const id of [parent, stopped, worker]) {
    const logs = join(brain, id, ".system_generated", "logs");
    await mkdir(logs, { recursive: true });
    await writeFile(join(logs, "transcript.jsonl"),
      message(1, "USER_EXPLICIT", "USER_INPUT", "Do the work.") +
      (id === parent ? message(2, "MODEL", "PLANNER_RESPONSE", "Done.") :
        message(2, "MODEL", "PLANNER_RESPONSE", "", { tool_calls: [{ name: "view_file" }] })));
  }
  const executionId = "fixture-running-execution";
  const trajectorySummaries = Object.fromEntries([stopped, worker].map(id => [id, {
    status: "CASCADE_RUN_STATUS_RUNNING", stepCount: 2
  }]));
  const owner = createServer((req, res) => {
    res.setHeader("Content-Type", "application/json");
    res.end(JSON.stringify(req.url.endsWith("/GetAllCascadeTrajectories") ? { trajectorySummaries } : {
      steps: [{ type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId }, userInput: { userResponse: "Do the work." } },
        { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_RUNNING", metadata: { executionId }, plannerResponse: { response: "Starting." } }]
    }));
  });
  owner.listen(0, "127.0.0.1");
  await once(owner, "listening");
  t.after(() => { owner.closeAllConnections(); owner.close(); });
  const connectionFile = join(root, "owner.json");
  await writeFile(connectionFile, JSON.stringify({ httpPort: owner.address().port, csrfToken: "fixture", lsVersion: "fixture" }));
  const appKey = "fixture";
  const gateway = await createGateway({ appKey, stateDir: join(root, "state"), codexHome: join(root, "codex"),
    antigravityBrain: brain, antigravitySummaries: summaries, antigravityUsageSnapshot: null, usageHeatmapPrewarm: false,
    antigravityAgentApi: { connectionFile, sessions: new Set([stopped, worker]) }, streamWindowMs: 50 });
  t.after(() => gateway.close());
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  const origin = "http://127.0.0.1:" + gateway.server.address().port;
  const get = path => fetch(origin + path, { headers: { "X-Pocket-App-Key": appKey }, signal: AbortSignal.timeout(12_000) });
  async function json(path) {
    const res = await get(path);
    assert.equal(res.status, 200);
    return res.json();
  }
  const listPath = directory + "?agent=antigravity&includeSubagents=true&parentSessionId=" + encodeURIComponent("antigravity:" + parent);
  async function compare(active, statuses) {
    const session = await json(sessionPath(parent));
    const { sessions } = await json(listPath);
    assert.equal(session.subagentCount, 2);
    assert.equal(session.activeSubagentCount, active);
    assert.deepEqual(Object.fromEntries(sessions.map(row => [row.id.split(":")[1], row.status])), statuses);
    for (const [id, expected] of Object.entries(statuses)) {
      const detail = await json(sessionPath(id));
      assert.equal(detail.status, expected);
      assert.equal(detail.currentTurnId, expected === "idle" ? null : executionId);
    }
  }

  await compare(1, { [stopped]: "idle", [worker]: "running" });
  const res = await get(sessionPath(worker) + "/stream");
  assert.equal(res.status, 200);
  const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = "";
  let killed = false, idle;
  try {
    while (!idle) {
      const { done, value } = await reader.read();
      assert.equal(done, false);
      buffer += value;
      for (let end; (end = buffer.indexOf("\n\n")) >= 0;) {
        const frame = buffer.slice(0, end);
        buffer = buffer.slice(end + 2);
        if (!frame.startsWith("event: status\ndata: ")) continue;
        const state = JSON.parse(frame.slice("event: status\ndata: ".length));
        if (!killed) {
          assert.equal(state.status, "running");
          assert.equal(state.currentTurnId, executionId);
          db.prepare("UPDATE conversation_summaries SET killed = 1 WHERE conversation_id = ?").run(worker);
          killed = true;
        } else if (state.status === "idle") idle = state;
      }
    }
    assert.equal(idle.currentTurnId, null);
    await compare(0, { [stopped]: "idle", [worker]: "idle" });
  } finally {
    await reader.cancel();
  }
});
