import assert from "node:assert/strict";

import { appendFile, mkdir, mkdtemp, utimes, writeFile } from "node:fs/promises";

import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";

import { codexAdapter } from "../../gateway/adapters/codex/adapter.mjs";
import { interruptOwnedTurn } from "../../gateway/adapters/codex/interrupt.mjs";

const evidence = process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-tests");
const now = new Date().toISOString();
const inaccessibleHistory = new Proxy({}, { get() { assert.fail("status must avoid attachment lookups"); } });
async function directory() {
  await mkdir(evidence, { recursive: true });
  return mkdtemp(join(evidence, "runtime-adapters-"));
}

test("Codex probe reads fresh tool activity and pending approval without projecting history", async t => {
  const codexHome = await directory();
  const rollout = join(codexHome, "sessions", "probe.jsonl");
  await mkdir(join(codexHome, "sessions"));
  const threadId = "runtime-codex";
  const turnId = "runtime-probe-turn";
  const rows = [
    { type: "response_item", payload: { type: "message", role: "user", content: [{ type: "input_text", text: "old history" }] } },
    { type: "event_msg", payload: { type: "task_started", turn_id: turnId } },
    { type: "response_item", payload: { type: "function_call", call_id: "permission-1", name: "request_permissions", arguments: '{"title":"Filesystem access"}' } },
  ];
  await writeFile(rollout, rows.map(value => JSON.stringify({ timestamp: now, ...value }) + "\n").join(""));
  const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT,title TEXT,updated_at INTEGER,updated_at_ms INTEGER,preview TEXT,rollout_path TEXT,archived INTEGER,cwd TEXT,model TEXT)");
  db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?,?,?)").run(threadId,"Probe",Date.parse(now)/1000,Date.parse(now),"",rollout,0,codexHome,"test-model");
  db.close();
  const session = codexAdapter({ codexHome, codexExe: process.execPath, codexBridge: { sessions: new Set([threadId]) } }, inaccessibleHistory);
  t.after(() => session.close());
  const read = await session.describe(threadId);
  assert.equal(read.status, "running");
  assert.equal(read.currentTurnId, turnId);
  assert.equal(read.workspace, codexHome);
  assert.equal(read.model, "test-model");
  assert.equal(read.lastEventAt, now);
  assert.equal(read.preview, "");
  const progress = await session.statusProgress(threadId, read);
  assert.equal(progress.waitReason, "approval");
  assert.equal(progress.pendingApproval.title, "Filesystem access");
  assert.equal((await session.interrupt(threadId)).effective, "queue_only");

  const frozenMtime = new Date(Date.parse(now) - 60 * 60 * 1000);
  await utimes(rollout, frozenMtime, frozenMtime);
  assert.equal((await session.describe(threadId)).status, "running");
  const latestEvent = new Date(Date.parse(now) + 1000).toISOString();
  await appendFile(rollout, JSON.stringify({ timestamp: latestEvent, type: "response_item",
    payload: { type: "function_call_output", call_id: "large-tool", output: "x".repeat(320 * 1024) } }) + "\n");
  await utimes(rollout, frozenMtime, frozenMtime);
  const warmStatus = await session.describe(threadId);
  assert.equal(warmStatus.status, "running");
  assert.equal(warmStatus.currentTurnId, turnId);
  assert.equal(warmStatus.lastEventAt, latestEvent);
  const cold = codexAdapter({ codexHome, codexExe: process.execPath, codexBridge: { sessions: new Set([threadId]) } }, inaccessibleHistory);
  t.after(() => cold.close());
  const coldStatus = await cold.describe(threadId);
  assert.equal(coldStatus.status, "running");
  assert.equal(coldStatus.currentTurnId, turnId);
  assert.equal(coldStatus.lastEventAt, latestEvent);
  assert.equal(await cold.statusProgress(threadId, coldStatus), undefined);

  const partialEvent = new Date(Date.parse(latestEvent) + 1000).toISOString();
  await appendFile(rollout, JSON.stringify({ timestamp: partialEvent, type: "response_item", payload: {} }).slice(0, -1));
  await utimes(rollout, frozenMtime, frozenMtime);
  assert.equal((await cold.describe(threadId)).lastEventAt, latestEvent);
});

test("Codex native cancellation targets the verified owner and exact active turn", async () => {
  const calls = [];
  let status = "active";
  let ack = {};
  const rpc = { async call(method, params) {
    calls.push({ method, params });
    if (method === "thread/read") return { thread: { id: params.threadId, status: { type: status } } };
    if (method === "thread/turns/list") return { data: [{ id: "native-turn", status: "inProgress" }] };
    if (method === "turn/interrupt") return ack;
    assert.fail(method);
  } };
  const id = "owned-thread";
  await assert.rejects(interruptOwnedTurn(rpc, id, "previous-turn"), error => error.code === "TURN_CHANGED");
  assert.deepEqual(calls.map(({method}) => method), ["thread/read","thread/turns/list"]);
  assert.equal((await interruptOwnedTurn(rpc, id, "native-turn")).interruptedTurnId, "native-turn");
  assert.deepEqual(calls.at(-1), { method: "turn/interrupt", params: { threadId: id, turnId: "native-turn" } });
  status = "notLoaded";
  assert.equal(await interruptOwnedTurn(rpc, id), undefined);
  assert.equal(calls.at(-1).method, "thread/read");
  status = "active";
  ack = undefined;
  await assert.rejects(interruptOwnedTurn(rpc, id, "native-turn"), error => error.code === "INTERRUPT_UNCONFIRMED");
});
