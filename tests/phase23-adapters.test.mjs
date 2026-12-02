import assert from "node:assert/strict";
import { once } from "node:events";
import { appendFile, mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { antigravityAgentApi } from "../gateway/adapters/antigravity/native.mjs";
import { antigravityAdapter } from "../gateway/adapters/antigravity/adapter.mjs";
import { sha } from "../gateway/shared/common.mjs";

const evidence = resolve(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir());

async function stub(t, handler) {
  const server = createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const body = Buffer.concat(chunks);
    try {
      const result = await handler(req.url, body, req.headers);
      if (!result) { res.destroy(); return; }
      const [status, value] = result;
      res.writeHead(status, { "content-type": "application/json" });
      res.end(JSON.stringify(value));
    } catch (error) {
      res.writeHead(500);
      res.end(String(error));
    }
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => new Promise(resolve => server.close(resolve)));
  return server.address().port;
}

test("Antigravity keeps intermediate prose and a different execution from closing the receipt", async t => {
  const directory = await mkdtemp(join(evidence, "phase23-agy-"));
  const cid = "cascade-fixture-0001", turnA = "execution-A-12345", turnB = "execution-B-67890";
  const text = "a pinned operation";
  const body = "[来自手机 AgentPocket · P-C0]\n" + text;
  const user = { type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE",
    metadata: { executionId: turnA }, userInput: { userResponse: body } };
  const planner = (executionId, response) => ({ type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE",
    metadata: { executionId }, plannerResponse: { response } });
  const tool = { type: "CORTEX_STEP_TYPE_GENERIC", status: "CORTEX_STEP_STATUS_RUNNING", metadata: { executionId: turnA } };
  const brain = join(directory, "brain");
  const logs = join(brain, cid, ".system_generated", "logs");
  await mkdir(logs, { recursive: true });
  const transcript = join(logs, "transcript.jsonl");
  await appendFile(transcript, [
    { step_index: 0, source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE", content: body },
    { step_index: 1, source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE", content: "intermediate prose" }
  ].map(row => JSON.stringify(row)).join("\n") + "\n");
  let status = "CASCADE_RUN_STATUS_RUNNING", steps = [user, planner(turnA, "intermediate prose"), tool];
  const port = await stub(t, (url, payload) => {
    if (url.endsWith("/GetAllCascadeTrajectories")) return [200, { trajectorySummaries: { [cid]: { status, stepCount: steps.length } } }];
    if (url.endsWith("/GetCascadeTrajectorySteps")) return [200, { steps: steps.slice(JSON.parse(payload).stepOffset) }];
    return [404, {}];
  });
  const connectionFile = join(directory, "ide.json");
  await writeFile(connectionFile, JSON.stringify({ httpPort: port, csrfToken: "fixture", lsVersion: "fixture" }));
  const native = antigravityAgentApi({ connectionFile }, undefined);
  const plannerStep = steps[1];
  plannerStep.plannerResponse.toolCalls = [{ id: "read", name: "read_file" }];
  await native.recentState(cid, { includeTurn: true, fresh: true });
  assert.equal(native.watch(cid).snapshot().messages[0].meta.phase, "commentary");
  const operationId = "fixture-agy-correct-turn";
  const observe = context => native.observe(cid, operationId, "P-C0", transcript, undefined, undefined, context);
  const applied = await observe();
  assert.equal(applied.state, "applied");
  assert.equal(applied.turnId, turnA);
  assert.equal(applied.inputId, "agy-step:0");

  const adapter = antigravityAdapter({ antigravityBrain: brain, antigravityUsageSnapshot: null,
    antigravityAgentApi: { connectionFile } });
  t.after(() => adapter.close());
  const page = await adapter.page(cid, null, 2);
  assert.equal(page.session.currentTurnId, turnA);
  await appendFile(transcript, JSON.stringify({ step_index: 3, source: "MODEL", type: "PLANNER_RESPONSE",
    status: "DONE", content: "more prose before the final tool" }) + "\n");
  const batch = await adapter.changes(cid, page.latestEventId);
  assert.equal(batch.events.at(-1).message.text, "more prose before the final tool");
  assert.equal(batch.status, "running");
  assert.equal(batch.currentTurnId, turnA);
  assert.equal(batch.turnEnded, undefined);

  status = "CASCADE_RUN_STATUS_IDLE";
  steps = [user, planner(turnA, "intermediate prose"), { ...user, metadata: { executionId: turnB },
    userInput: { userResponse: "unrelated input" } }, planner(turnB, "unrelated result")];
  assert.equal((await observe(applied)).state, "applied");
  steps = [user, planner(turnA, "native terminal result")];
  const complete = await observe(applied);
  assert.equal(complete.state, "completed");
  assert.equal(complete.turnId, turnA);
  assert.equal(complete.result, "native terminal result");
});


test("Antigravity uses the final transcript reply for a subagent with no live execution", async t => {
  const root = await mkdtemp(join(evidence, "agy-subagent-status-"));
  const id = "child-ended";
  const brain = join(root, "brain");
  const logs = join(brain, id, ".system_generated", "logs");
  await mkdir(logs, { recursive: true });
  const file = join(logs, "transcript.jsonl");
  const summaryFile = join(root, "conversation_summaries.db");
  const summary = new DatabaseSync(summaryFile);
  summary.exec("CREATE TABLE conversation_summaries (conversation_id TEXT, title TEXT, parent_conversation_id TEXT, nesting_depth INTEGER, agent_name TEXT)");
  summary.prepare("INSERT INTO conversation_summaries VALUES (?, ?, ?, ?, ?)").run(id, "Child", "parent", 1, "Reviewer");
  summary.close();
  const port = await stub(t, () => [200, { trajectorySummaries: {} }]);
  const connectionFile = join(root, "owner.json");
  await writeFile(connectionFile, JSON.stringify({ httpPort: port, csrfToken: "fixture", lsVersion: "fixture" }));
  const adapter = antigravityAdapter({ antigravityBrain: brain, antigravitySummaries: summaryFile,
    antigravityAgentApi: { connectionFile, sessions: new Set([id]) } });
  t.after(() => adapter.close());
  async function append(step_index, source, type, data) {
    await appendFile(file, JSON.stringify({ step_index, source, type, status: "DONE",
      created_at: new Date().toISOString(), ...data }) + "\n");
  }
  await append(1, "USER_EXPLICIT", "USER_INPUT", { content: "Review the change." });
  await append(2, "MODEL", "PLANNER_RESPONSE", { content: "", tool_calls: [{ name: "view_file" }] });
  await append(3, "MODEL", "PLANNER_RESPONSE", { content: "  " });
  const before = await adapter.page(id, null, 1);
  assert.equal(before.session.status, "running");

  await append(4, "MODEL", "PLANNER_RESPONSE", { content: "Review completed.", tool_calls: [] });
  const page = await adapter.page(id, null, 1);
  const [row] = await adapter.listSubagents(10, { includeSubagents: true });
  const status = await adapter.describe(id);
  assert.equal(row.id, "antigravity:" + id);
  assert.equal(row.sessionKind, "subagent");
  assert.deepEqual([row.status, page.status, page.session.status, status.status], ["idle", "idle", "idle", "idle"]);
  const history = await adapter.page(id, page.nextBefore, 1);
  assert.equal(history.session.status, "idle");
  assert.equal(history.messages.at(-1).meta.phase, "commentary");
  assert.equal(history.messages.at(-1).id, "ag-2");
  const input = await adapter.page(id, history.nextBefore, 1);
  assert.equal(input.messages.at(-1).role, "user");
  const delta = await adapter.changes(id, before.latestEventId);
  let final = delta;
  for (let n = 0; n < 10 && final.status !== "idle"; n++) {
    await new Promise(resolve => setTimeout(resolve, 15));
    final = await adapter.changes(id, final.next);
  }
  assert.equal(final.status, "idle");
  assert.equal(final.currentTurnId, null);
  assert.equal(final.turnEnded, undefined);
  const readOnly = antigravityAdapter({ antigravityBrain: brain, antigravitySummaries: summaryFile });
  t.after(() => readOnly.close());
  assert.equal((await readOnly.changes(id, before.latestEventId)).status, "idle");

  await append(5, "USER_EXPLICIT", "USER_INPUT", { content: "Check the follow-up." });
  assert.equal((await adapter.describe(id)).status, "running");
  assert.equal((await adapter.page(id, page.nextBefore, 1)).session.status, "running");
});


test("Antigravity refreshes directory membership at 800 ms and on status changes or accepted sends", async t => {
  const root = await mkdtemp(join(evidence, "agy-directory-refresh-"));
  const brain = join(root,"brain");
  const stubPort = await stub(t, () => [200,{ok:true,queued:true,ticket:"native-queue"}]);
  let time = Date.now();
  t.mock.method(Date,"now",() => time);
  const adapter = antigravityAdapter({ antigravityBrain: brain,
    antigravityBridge: { sessions: new Set(["cache-first"]), url: "http://127.0.0.1:" + stubPort } });
  t.after(() => adapter.close());
  async function add(id, role = "assistant") {
    const logs = join(brain,id,".system_generated","logs");
    await mkdir(logs,{recursive:true});
    const file = join(logs,"transcript.jsonl");
    await appendFile(file, JSON.stringify({
      step_index:role==="assistant"?1:2, created_at:new Date(time).toISOString(), status:"DONE", content:role,
      source:role==="assistant"?"MODEL":"USER_EXPLICIT", type:role==="assistant"?"PLANNER_RESPONSE":"USER_INPUT"
    })+"\n");
  }
  const list = async () => (await adapter.list(10)).map(row=>row.id).sort();
  await add("cache-first");
  assert.deepEqual(await list(), ["antigravity:cache-first"]);
  await add("cache-second");
  time += 799;
  assert.deepEqual(await list(), ["antigravity:cache-first"]);
  time++;
  assert.deepEqual(await list(), ["antigravity:cache-first","antigravity:cache-second"]);
  await add("cache-third");
  await add("cache-first","user");
  assert.equal((await adapter.describe("cache-first")).status,"running");
  assert((await list()).includes("antigravity:cache-third"));
  await add("cache-fourth");
  assert(!(await list()).includes("antigravity:cache-fourth"));
  assert.equal((await adapter.send("cache-first","fixture","directory-send","P-D1")).ticket,"native-queue");
  assert((await list()).includes("antigravity:cache-fourth"));
});

test("Antigravity CLI creation only registers IDs returned by its own process", async () => {
  const root = await mkdtemp(join(evidence, "agy-cli-attribution-"));
  const brainDir = join(root, "brain");
  const script = join(root, "cli.mjs");
  await mkdir(brainDir);
  await writeFile(script, [
    'import { mkdir } from "node:fs/promises";',
    'import { join } from "node:path";',
    'import { setTimeout as delay } from "node:timers/promises";',
    'const [brain, , input] = process.argv.slice(2);',
    'const id = input === "silent" ? "unproven-foreign" : "owned-" + input;',
    'await mkdir(join(brain, id));',
    'await delay(input === "first" ? 380 : 280);',
    'if (input !== "silent") process.stdout.write(JSON.stringify({ conversation_id: id }));',
  ].join("\n"));
  const sessions = new Set();
  const native = antigravityAgentApi({ brainDir, sessions, executable: process.execPath, cliArgs: [script, brainDir] });
  const [first, second, silent] = await Promise.allSettled(["first", "second", "silent"].map(initialMessage => native.create({ initialMessage })));
  assert.deepEqual(first.value, { id: "owned-first" });
  assert.deepEqual(second.value, { id: "owned-second" });
  assert.equal(silent.reason.code, "AGY_CREATE_UNCERTAIN");
  assert.deepEqual([...sessions].sort(), ["owned-first", "owned-second"]);
});
