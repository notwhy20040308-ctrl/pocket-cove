import { strict as assert } from "node:assert";
import { mkdtempSync, rmSync } from "node:fs";
import { appendFile, mkdir, mkdtemp, rm, stat, utimes, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join, dirname } from "node:path";
import { tmpdir } from "node:os";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { antigravityAdapter, collapseRolledBackMessages } from "../gateway/adapters/antigravity/adapter.mjs";
import { nativeHistory } from "../gateway/adapters/antigravity/native-history.mjs";
import { antigravityReplyRepairs } from "../gateway/adapters/antigravity/reply-repairs.mjs";
import { antigravityTrajectorySource } from "../gateway/adapters/antigravity/trajectory-source.mjs";

function encodeVarint(n) {
  const bytes = [];
  let v = BigInt(n);
  do {
    let b = Number(v & 0x7fn);
    v >>= 7n;
    if (v > 0n) b |= 0x80;
    bytes.push(b);
  } while (v > 0n);
  return Buffer.from(bytes);
}

function encodeFieldBytes(fieldNo, payload) {
  const buf = Buffer.isBuffer(payload) ? payload : Buffer.from(payload, "utf8");
  return Buffer.concat([encodeVarint((fieldNo << 3) | 2), encodeVarint(buf.length), buf]);
}

test("nativeHistory treats CLEARED (status=5) compacted steps as terminal instead of returning empty", () => {
  const dir = mkdtempSync(join(tmpdir(), "ag-native-cleared-"));
  const dbPath = join(dir, "cascade.db");
  const cascadeId = "11111111-2222-4333-8444-555555555555";
  try {
    const db = new DatabaseSync(dbPath);
    db.exec(`
      CREATE TABLE trajectory_meta (cascade_id TEXT);
      CREATE TABLE steps (idx INTEGER PRIMARY KEY, step_type INTEGER, status INTEGER, metadata BLOB, step_payload BLOB);
    `);
    db.prepare("INSERT INTO trajectory_meta VALUES (?)").run(cascadeId);
    const userPayload = (text) => encodeFieldBytes(19, encodeFieldBytes(2, text));
    const replyPayload = (text) => encodeFieldBytes(20, encodeFieldBytes(8, text));
    const emptyMeta = Buffer.alloc(0);
    // Compacted historical step at idx=0 has status=5 (CORTEX_STEP_STATUS_CLEARED)
    db.prepare("INSERT INTO steps VALUES (?,?,?,?,?)").run(0, 14, 5, emptyMeta, userPayload("older prompt"));
    db.prepare("INSERT INTO steps VALUES (?,?,?,?,?)").run(1, 15, 5, emptyMeta, replyPayload("older reply"));
    db.prepare("INSERT INTO steps VALUES (?,?,?,?,?)").run(2, 14, 3, emptyMeta, userPayload("latest prompt"));
    db.prepare("INSERT INTO steps VALUES (?,?,?,?,?)").run(3, 15, 3, emptyMeta, replyPayload("latest reply"));
    db.close();

    const res = nativeHistory(dbPath, cascadeId, { limit: 10, userBody: x => x.content || "" });
    assert.equal(res.messages.length, 4);
    assert.equal(res.messages[0].id, "ag-0");
    assert.equal(res.messages[3].id, "ag-3");
    assert.equal(res.messages[3].text, "latest reply");
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("collapseRolledBackMessages prunes superseded dead-branch turns after append-only rollback", () => {
  const raw = [
    { id: "ag-26394", role: "assistant", text: "kept reply" },
    { id: "ag-26395", role: "user", text: "rolled back prompt" },
    { id: "ag-26396", role: "assistant", text: "rolled back reply" },
    { id: "ag-26395", role: "user", text: "new prompt after rollback" },
    { id: "ag-26412", role: "user", text: "follow up" },
  ];
  const offsets = [100, 200, 300, 400, 500];
  const { messages, offsets: nextOffsets } = collapseRolledBackMessages(raw, offsets);
  assert.deepEqual(messages.map(m => [m.id, m.text]), [
    ["ag-26394", "kept reply"],
    ["ag-26395", "new prompt after rollback"],
    ["ag-26412", "follow up"],
  ]);
  assert.deepEqual(nextOffsets, [100, 400, 500]);
});

test("replyRepairs truncates rolled-back steps, excludes exported rows from live tail, and allows newer branch overwrites", async t => {
  const dir = await mkdtemp(join(tmpdir(), "ag-repairs-rollback-"));
  const sid = "bc75b3c5-96de-42fa-b731-e603f7f1154a";
  const repairs = antigravityReplyRepairs(dir);
  t.after(async () => {
    repairs.close();
    await rm(dir, { recursive: true, force: true });
  });

  repairs.remember(sid, [
    { id: "ag-6784", text: "kept reply", createdAt: "2026-12-17T18:44:09.000Z", meta: { phase: "final_answer" } },
    { id: "ag-6786", text: "dead branch apology", createdAt: "2026-12-17T18:45:05.959Z", meta: { phase: "final_answer" } },
  ]);
  repairs.confirmExport(sid, { id: "ag-6786", text: "dead branch apology", meta: { phase: "final_answer" } });

  // Live tail (beforeStep = MAX_SAFE_INTEGER) must never resurrect an already-exported row above tailStep.
  assert.deepEqual(repairs.latest(sid, 6785), []);

  // A newer branch reply at the same step index must overwrite the older exported row and become unexported again.
  repairs.remember(sid, [
    { id: "ag-6786", text: "fresh branch reply", createdAt: "2026-12-17T18:46:10.000Z", meta: { phase: "final_answer" } },
  ]);
  assert.deepEqual(repairs.latest(sid, 6785).map(m => [m.id, m.text]), [["ag-6786", "fresh branch reply"]]);

  // truncateFrom deletes all rows >= minStepIndex while preserving earlier steps.
  repairs.truncateFrom(sid, 6785);
  assert.equal(repairs.read(sid, "ag-6786"), undefined);
  assert.equal(repairs.read(sid, "ag-6784"), "kept reply");
  assert.deepEqual(repairs.latest(sid, 6785), []);
});

test("rollbackTurn + editAndResend immediately drops stale reply-repairs and expires pre-rollback SSE cursors", async t => {
  const dir = await mkdtemp(join(tmpdir(), "ag-adapter-rollback-"));
  let adapter;
  let server;
  t.after(async () => {
    adapter?.close();
    if (server) {
      await new Promise(resolve => { server.closeAllConnections?.(); server.close(resolve); });
    }
    await rm(dir, { recursive: true, force: true });
  });
  const sid = "bc75b3c5-96de-42fa-b731-e603f7f1154a";
  const brain = join(dir, "brain");
  const config = { stateDir: dir, antigravityBrain: brain, antigravityUsageSnapshot: null };
  const source = antigravityTrajectorySource(config);
  const transcriptFile = source.transcript(sid);
  await mkdir(dirname(transcriptFile), { recursive: true });

  const jsonl = rows => rows.map(r => JSON.stringify(r)).join("\n") + "\n";
  await writeFile(transcriptFile, jsonl([
    { step_index: 0, type: "USER_INPUT", source: "USER_EXPLICIT", status: "DONE", content: "first prompt", created_at: "2026-12-17T18:40:00Z" },
    { step_index: 1, type: "PLANNER_RESPONSE", source: "MODEL", status: "DONE", content: "first reply", created_at: "2026-12-17T18:40:10Z" },
    { step_index: 2, type: "USER_INPUT", source: "USER_EXPLICIT", status: "DONE", content: "old prompt before edit", created_at: "2026-12-17T18:45:05Z" },
    { step_index: 3, type: "PLANNER_RESPONSE", source: "MODEL", status: "DONE", content: "old dead apology", created_at: "2026-12-17T18:45:06Z" },
  ]));

  const nativeSteps = [
    { type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId: "exec-1", createdAt: "2026-12-17T18:40:00Z" }, userInput: { items: [{ text: "first prompt" }] } },
    { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId: "exec-1", createdAt: "2026-12-17T18:40:10Z" }, plannerResponse: { response: "first reply" } },
    { type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId: "exec-2", createdAt: "2026-12-17T18:45:05Z" }, userInput: { items: [{ text: "old prompt before edit" }] } },
    { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId: "exec-2", createdAt: "2026-12-17T18:45:06Z" }, plannerResponse: { response: "old dead apology" } },
  ];
  let runStatus = "CASCADE_RUN_STATUS_IDLE";

  server = createServer(async (req, res) => {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const body = chunks.length ? JSON.parse(Buffer.concat(chunks).toString("utf8")) : {};
    res.setHeader("content-type", "application/json");
    if (req.url.endsWith("/GetAllCascadeTrajectories")) {
      res.end(JSON.stringify({ trajectorySummaries: { [sid]: { stepCount: nativeSteps.length, status: runStatus } } }));
      return;
    }
    if (req.url.endsWith("/GetCascadeTrajectorySteps")) {
      const start = body.stepOffset ?? 0;
      const end = body.limit === undefined ? undefined : start + body.limit;
      res.end(JSON.stringify({ cascadeId: sid, steps: nativeSteps.slice(start, end) }));
      return;
    }
    if (req.url.endsWith("/GetRevertPreview")) {
      res.end(JSON.stringify({ codeEditPreviews: [] }));
      return;
    }
    if (req.url.endsWith("/RevertToCascadeStep")) {
      nativeSteps.length = body.stepIndex + 1;
      res.end(JSON.stringify({}));
      return;
    }
    res.statusCode = 404;
    res.end("{}");
  });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const port = server.address().port;
  const connectionFile = join(dir, "hub.json");
  await writeFile(connectionFile, JSON.stringify({ httpPort: port, csrfToken: "test-csrf", lsVersion: "2.34.0" }));

  // Seed reply-repairs with the pre-rollback reply (as native-execution does on turn completion).
  const seeded = antigravityReplyRepairs(dir);
  seeded.remember(sid, [
    { id: "ag-3", text: "old dead apology", createdAt: "2026-12-17T18:45:06.000Z", meta: { phase: "final_answer" } },
  ]);
  seeded.close();

  adapter = antigravityAdapter(
    { ...config, antigravityAgentApi: { connectionFile, sessions: [sid] } },
    undefined,
    undefined,
    undefined,
    source,
  );

  const before = await adapter.page(sid, null, 20);
  assert.deepEqual(before.messages.map(m => [m.id, m.text]), [
    ["ag-0", "first prompt"],
    ["ag-1", "first reply"],
    ["ag-2", "old prompt before edit"],
    ["ag-3", "old dead apology"],
  ]);
  const preRollbackCursor = before.latestEventId;

  const facts = await adapter.turnActionFacts(sid, { turnId: "ag-2" });
  assert.equal(facts.canRollback, true);
  const rolled = await adapter.rollbackTurn(sid, facts.head, { turnId: "ag-2" });
  assert.equal(rolled.removedStepCount, 2);
  assert.equal(Object.hasOwn(rolled, "rollbackStepIndex"), false);

  // Immediately simulate editAndResend appending the new user turn at step 2 + a tool-calling planner step at step 3 (no text yet).
  runStatus = "CASCADE_RUN_STATUS_RUNNING";
  nativeSteps.push(
    { type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId: "exec-3", createdAt: "2026-12-17T18:45:45Z" }, userInput: { items: [{ text: "edited prompt" }] } },
    { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", metadata: { executionId: "exec-3", createdAt: "2026-12-17T18:45:46Z" }, plannerResponse: { toolCalls: [{ id: "tc-1", name: "run_command" }] } },
  );
  await appendFile(transcriptFile, jsonl([
    { step_index: 2, type: "USER_INPUT", source: "USER_EXPLICIT", status: "DONE", content: "edited prompt", created_at: "2026-12-17T18:45:45Z" },
    { step_index: 3, type: "PLANNER_RESPONSE", source: "MODEL", status: "DONE", tool_calls: [{ id: "tc-1", name: "run_command" }], created_at: "2026-12-17T18:45:46Z" },
  ]));
  const st = await stat(transcriptFile);
  await utimes(transcriptFile, st.atime, new Date(Date.now() + 2000));

  const duringNewRun = await adapter.page(sid, null, 20);
  assert.deepEqual(duringNewRun.messages.map(m => [m.id, m.text]), [
    ["ag-0", "first prompt"],
    ["ag-1", "first reply"],
    ["ag-2", "edited prompt"],
  ]);

  // Pre-rollback SSE cursor must expire so already-open streams immediately reset and drop dead ag-3.
  await assert.rejects(() => adapter.changes(sid, preRollbackCursor), { code: "CURSOR_EXPIRED" });
  await assert.rejects(() => adapter.validateCursor(sid, preRollbackCursor), { code: "CURSOR_EXPIRED" });

  // Post-rollback cursor must continue streaming without looping.
  const nextBatch = await adapter.changes(sid, duringNewRun.latestEventId);
  assert.equal(Array.isArray(nextBatch.events), true);
});

test("dead-branch lines walked backwards during page() never overwrite a brand-new reply at the same step index", async t => {
  const dir = await mkdtemp(join(tmpdir(), "ag-confirm-export-guard-"));
  let repairs;
  let adapter;
  t.after(async () => {
    repairs?.close();
    adapter?.close();
    await rm(dir, { recursive: true, force: true });
  });
  const sid = "22222222-3333-4444-8555-666666666666";
  const brain = join(dir, "brain");
  const config = { stateDir: dir, antigravityBrain: brain, antigravityUsageSnapshot: null };
  const source = antigravityTrajectorySource(config);
  const transcriptFile = source.transcript(sid);
  await mkdir(dirname(transcriptFile), { recursive: true });

  const jsonl = rows => rows.map(r => JSON.stringify(r)).join("\n") + "\n";
  // Simulate a desktop-IDE rollback + resend (without gateway rollbackTurn) where dead ag-3 precedes new ag-2.
  await writeFile(transcriptFile, jsonl([
    { step_index: 1, type: "PLANNER_RESPONSE", source: "MODEL", status: "DONE", content: "earlier reply", created_at: "2026-12-17T18:44:00Z" },
    { step_index: 2, type: "USER_INPUT", source: "USER_EXPLICIT", status: "DONE", content: "dead prompt", created_at: "2026-12-17T18:45:05Z" },
    { step_index: 3, type: "PLANNER_RESPONSE", source: "MODEL", status: "DONE", content: "dead apology", created_at: "2026-12-17T18:45:06Z" },
    { step_index: 2, type: "USER_INPUT", source: "USER_EXPLICIT", status: "DONE", content: "new prompt", created_at: "2026-12-17T18:45:45Z" },
  ]));

  const connectionFile = join(dir, "hub.json");
  await writeFile(connectionFile, JSON.stringify({ httpPort: 1, csrfToken: "unused", lsVersion: "2.34.0" }));

  repairs = antigravityReplyRepairs(dir);
  // Case A: stale unexported dead reply from before the IDE rollback must be filtered by tail timestamp.
  repairs.remember(sid, [
    { id: "ag-3", text: "stale unexported dead apology", createdAt: "2026-12-17T18:45:06.000Z", meta: { phase: "final_answer" } },
  ]);

  adapter = antigravityAdapter(
    { ...config, antigravityAgentApi: { connectionFile, sessions: [sid] } },
    undefined,
    undefined,
    undefined,
    source,
  );

  const beforeNewReply = await adapter.page(sid, null, 20);
  assert.deepEqual(beforeNewReply.messages.map(m => [m.id, m.text]), [
    ["ag-1", "earlier reply"],
    ["ag-2", "new prompt"],
  ]);

  // Case B: new branch produces a fresh unexported reply at step 3 before transcript.jsonl exports it.
  // Walking dead ag-3 backwards during page() must NOT call confirmExport and overwrite the new reply.
  repairs.remember(sid, [
    { id: "ag-3", text: "fresh new branch reply", createdAt: "2026-12-17T18:46:00.000Z", meta: { phase: "final_answer" } },
  ]);
  const st = await stat(transcriptFile);
  await utimes(transcriptFile, st.atime, new Date(st.mtimeMs + 2000));

  const withNewReply = await adapter.page(sid, null, 20);
  assert.deepEqual(withNewReply.messages.map(m => [m.id, m.text]), [
    ["ag-1", "earlier reply"],
    ["ag-2", "new prompt"],
    ["ag-3", "fresh new branch reply"],
  ]);
  assert.equal(repairs.read(sid, "ag-3"), "fresh new branch reply");
});
