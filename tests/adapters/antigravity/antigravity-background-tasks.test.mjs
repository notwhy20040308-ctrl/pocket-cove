import assert from "node:assert/strict";
import { appendFile, mkdtemp, mkdir, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { antigravityAdapter } from "../../../gateway/adapters/antigravity/adapter.mjs";
import { readAgyBackgroundTasks } from "../../../gateway/adapters/antigravity/sqlite-fallback.mjs";
import { buildProgress } from "../../../gateway/application/run-progress.mjs";

function varint(value) {
  let n = BigInt(value);
  const out = [];
  while (n >= 0x80n) {
    out.push(Number((n & 0x7fn) | 0x80n));
    n >>= 7n;
  }
  out.push(Number(n));
  return Buffer.from(out);
}

function bytesField(fieldNo, payload) {
  const buf = Buffer.isBuffer(payload) ? payload : Buffer.from(payload, "utf8");
  return Buffer.concat([varint((fieldNo << 3) | 2), varint(buf.length), buf]);
}

function varintField(fieldNo, value) {
  return Buffer.concat([varint((fieldNo << 3) | 0), varint(value)]);
}

function timestampProto(epochSeconds, nanos = 0) {
  return Buffer.concat([
    varintField(1, epochSeconds),
    ...(nanos ? [varintField(2, nanos)] : []),
  ]);
}

function taskDetailsProto({ id, logUri, description, title, backgroundedSec }) {
  return Buffer.concat([
    ...(id ? [bytesField(1, id)] : []),
    ...(logUri ? [bytesField(2, logUri)] : []),
    ...(description ? [bytesField(4, description)] : []),
    ...(title ? [bytesField(7, title)] : []),
    ...(backgroundedSec ? [bytesField(8, timestampProto(backgroundedSec))] : []),
  ]);
}

function metadataProto({ createdSec, toolName, callId = "call-1" }) {
  const toolCall = toolName
    ? Buffer.concat([bytesField(1, callId), bytesField(2, toolName)])
    : undefined;
  return Buffer.concat([
    ...(createdSec ? [bytesField(1, timestampProto(createdSec))] : []),
    ...(toolCall ? [bytesField(4, toolCall)] : []),
  ]);
}

test("readAgyBackgroundTasks reads active running tasks only and never leaks logUri", async () => {
  const dir = await mkdtemp(join(tmpdir(), "agy-bg-tasks-"));
  const dbPath = join(dir, "session.db");
  try {
    const db = new DatabaseSync(dbPath);
    db.exec(`
      CREATE TABLE steps (
        idx INTEGER PRIMARY KEY,
        step_type INTEGER NOT NULL,
        status INTEGER NOT NULL,
        metadata BLOB,
        task_details BLOB
      );
    `);
    const insert = db.prepare("INSERT INTO steps (idx, step_type, status, metadata, task_details) VALUES (?, ?, ?, ?, ?)");
    // Foreground running step (no task_details) -> must NOT appear as background task.
    insert.run(10, 21, 2, metadataProto({ createdSec: 1796900000, toolName: "run_command" }), null);
    // Completed background task (status = 3) -> must NOT appear.
    insert.run(
      11,
      21,
      3,
      metadataProto({ createdSec: 1796900010, toolName: "run_command" }),
      taskDetailsProto({
        id: "conv-1/task-11",
        logUri: "file:///C:/Users/Secret/task-11.log",
        description: "node --test finished.mjs",
        title: "Finished task",
        backgroundedSec: 1796900015,
      })
    );
    // Active running background task #1.
    insert.run(
      21,
      21,
      2,
      metadataProto({ createdSec: 1796900100, toolName: "run_command" }),
      taskDetailsProto({
        id: "conv-1/task-21",
        logUri: "file:///C:/Users/Secret/task-21.log",
        description: "node --test tests/http/file-diff.test.mjs",
        title: "Verify gateway file diff tests",
        backgroundedSec: 1796900105,
      })
    );
    // Active running background task #2.
    insert.run(
      25,
      21,
      2,
      metadataProto({ createdSec: 1796900200, toolName: "run_command" }),
      taskDetailsProto({
        id: "conv-1/task-25",
        logUri: "file:///C:/Users/Secret/task-25.log",
        description: "python build_android.py --check",
        title: "Android structure check",
        backgroundedSec: 1796900205,
      })
    );
    db.close();

    const tasks = readAgyBackgroundTasks(dbPath, 16);
    assert.equal(tasks.length, 2);
    assert.equal(tasks[0].shortId, "task-25");
    assert.equal(tasks[0].title, "Android structure check");
    assert.equal(tasks[0].toolName, "run_command");
    assert.equal(tasks[0].description, "python build_android.py --check");
    assert.equal(tasks[0].state, "running");
    assert.equal(tasks[1].shortId, "task-21");
    assert.equal(tasks[1].title, "Verify gateway file diff tests");

    const serialized = JSON.stringify(tasks);
    assert.ok(!serialized.includes("file:///"), "must never leak host logUri");
    assert.ok(!serialized.includes("Secret"), "must never leak host user path");
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test("readAgyBackgroundTasks degrades safely when legacy DB lacks task_details column", async () => {
  const dir = await mkdtemp(join(tmpdir(), "agy-bg-legacy-"));
  const dbPath = join(dir, "legacy.db");
  try {
    const db = new DatabaseSync(dbPath);
    db.exec("CREATE TABLE steps (idx INTEGER PRIMARY KEY, step_type INTEGER, status INTEGER, metadata BLOB);");
    db.close();
    assert.deepEqual(readAgyBackgroundTasks(dbPath), []);
    assert.deepEqual(readAgyBackgroundTasks(join(dir, "missing.db")), []);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test("antigravityAdapter projects running background tasks while foreground stays idle and writable", async () => {
  const dir = await mkdtemp(join(tmpdir(), "agy-bg-adapter-"));
  const convId = "11111111-2222-3333-4444-555555555555";
  const brainDir = join(dir, "brain");
  const convDir = join(dir, "conversations");
  const logDir = join(brainDir, convId, ".system_generated", "logs");
  await mkdir(logDir, { recursive: true });
  await mkdir(convDir, { recursive: true });

  const transcriptFile = join(logDir, "transcript.jsonl");
  await writeFile(
    transcriptFile,
    [
      JSON.stringify({
        step_index: 1,
        type: "USER_INPUT",
        source: "USER_EXPLICIT",
        status: "DONE",
        content: "hello",
        created_at: "2026-12-11T00:00:00.000Z",
      }),
      JSON.stringify({
        step_index: 2,
        type: "PLANNER_RESPONSE",
        source: "MODEL",
        status: "DONE",
        tool_calls: [{ id: "alarm", name: "schedule", args: { DurationSeconds: "540", TimerCondition: '"never"' } }],
        created_at: "2026-12-11T00:00:01.000Z",
      }),
      JSON.stringify({
        step_index: 103,
        type: "PLANNER_RESPONSE",
        source: "MODEL",
        status: "DONE",
        content: "done foreground reply",
        created_at: "2026-12-11T00:00:05.000Z",
      }),
    ].join("\n") + "\n",
    "utf8"
  );

  const dbPath = join(convDir, `${convId}.db`);
  const db = new DatabaseSync(dbPath);
  db.exec(`
    CREATE TABLE trajectory_meta (cascade_id TEXT);
    CREATE TABLE steps (idx INTEGER PRIMARY KEY, step_type INTEGER NOT NULL, status INTEGER NOT NULL, metadata BLOB, task_details BLOB);
  `);
  db.prepare("INSERT INTO trajectory_meta (cascade_id) VALUES (?)").run(convId);
  const insert = db.prepare("INSERT INTO steps (idx, step_type, status, metadata, task_details) VALUES (?, ?, ?, ?, ?)");
  insert.run(
    101,
    21,
    2,
    metadataProto({ createdSec: 1796901000, toolName: "schedule", callId: "alarm" }),
    taskDetailsProto({
      id: `${convId}/task-101`,
      logUri: "file:///C:/Private/task-101.log",
      description: "Scheduled wake",
      title: "Wake",
      backgroundedSec: 1796901002,
    })
  );
  insert.run(
    102,
    21,
    2,
    metadataProto({ createdSec: 1796901010, toolName: "run_command" }),
    taskDetailsProto({
      id: `${convId}/task-102`,
      logUri: "file:///C:/Private/task-102.log",
      description: "node --test b.test.mjs",
      title: "Run suite B",
      backgroundedSec: 1796901012,
    })
  );
  db.close();

  try {
    const adapter = antigravityAdapter({
      stateDir: join(dir, "state"),
      antigravityBrain: brainDir,
      antigravityConversations: convDir,
      antigravitySummaries: join(dir, "missing-summaries.db"),
      antigravityUsageSnapshot: null,
    });

    const page = await adapter.page(convId, null, 10);
    assert.equal(page.status, "idle");
    assert.equal(page.session.status, "idle");
    assert.equal(page.session.extensions?.backgroundActive, true);
    assert.equal(page.session.extensions?.backgroundTaskCount, 2);
    assert.equal(page.session.runHeadline, "后台 2 个任务进行中");

    const rawProgress = await adapter.progress(convId, page.session);
    assert.ok(rawProgress, "idle session with running background tasks must produce progress");
    assert.equal(rawProgress.backgroundTaskCount, 2);
    assert.equal(rawProgress.headline, "后台 2 个任务进行中");
    assert.equal(rawProgress.activities.length, 2);
    assert.equal(rawProgress.activities[0].toolKind, "background");

    const frame = buildProgress(page.session, rawProgress, undefined, {});
    assert.ok(frame);
    assert.equal(frame.status, "idle");
    assert.equal(frame.waitReason, "timer");
    assert.equal(frame.waitTimers[0].dueAt, "2026-12-11T00:09:01.000Z");
    const foreground = await adapter.progress(convId, { ...page.session, status: "running" });
    assert.deepEqual(foreground.waitTimers, frame.waitTimers);
    assert.equal(frame.backgroundTaskCount, 2);
    assert.equal(frame.headline, "后台 2 个任务进行中");
    assert.equal(frame.activities.length, 2);
    assert.equal(frame.activities[0].id, "ag-bg:task-102");
    assert.equal(frame.activities[0].toolKind, "background");
    assert.equal(frame.extensions?.backgroundActive, true);
    assert.equal(frame.extensions?.backgroundTaskCount, 2);
    assert.ok(!JSON.stringify(frame).includes("file:///"), "progress frame must not leak logUri");

    // Append a second foreground turn that finishes idle while turn-1's schedule alarm is still running in SQLite.
    await appendFile(
      transcriptFile,
      [
        JSON.stringify({
          step_index: 104,
          type: "USER_INPUT",
          source: "USER_EXPLICIT",
          status: "DONE",
          content: "follow-up question",
          created_at: "2026-12-11T00:01:00.000Z",
        }),
        JSON.stringify({
          step_index: 105,
          type: "PLANNER_RESPONSE",
          source: "MODEL",
          status: "DONE",
          content: "follow-up reply",
          created_at: "2026-12-11T00:01:02.000Z",
        }),
      ].join("\n") + "\n",
      "utf8"
    );

    // Warm adapter (incremental cross-turn) preserves turn-1's active schedule timer.
    const crossTurnPage = await adapter.page(convId, null, 10);
    const crossTurnRaw = await adapter.progress(convId, crossTurnPage.session);
    const crossTurnFrame = buildProgress(crossTurnPage.session, crossTurnRaw, undefined, {});
    assert.equal(crossTurnFrame.status, "idle");
    assert.equal(crossTurnFrame.backgroundTaskCount, 2);
    assert.equal(crossTurnFrame.waitReason, "timer");
    assert.equal(crossTurnFrame.waitTimers?.length, 1);
    assert.equal(crossTurnFrame.waitTimers[0].dueAt, "2026-12-11T00:09:01.000Z");

    // Cold adapter (simulating gateway restart after turn 2) also recovers turn-1's active schedule timer.
    const coldAdapter = antigravityAdapter({
      stateDir: join(dir, "state-cold"),
      antigravityBrain: brainDir,
      antigravityConversations: convDir,
      antigravitySummaries: join(dir, "missing-summaries.db"),
      antigravityUsageSnapshot: null,
    });
    const coldPage = await coldAdapter.page(convId, null, 10);
    const coldRaw = await coldAdapter.progress(convId, coldPage.session);
    const coldFrame = buildProgress(coldPage.session, coldRaw, undefined, {});
    assert.equal(coldFrame.status, "idle");
    assert.equal(coldFrame.backgroundTaskCount, 2);
    assert.equal(coldFrame.waitReason, "timer");
    assert.equal(coldFrame.waitTimers?.length, 1);
    assert.equal(coldFrame.waitTimers[0].dueAt, "2026-12-11T00:09:01.000Z");

    // Cancel ONLY the schedule task (step 101) while run_command (step 102) keeps running -> timer clears cleanly.
    const dbCancelTimer = new DatabaseSync(dbPath);
    dbCancelTimer.exec("UPDATE steps SET status = 3 WHERE idx = 101;");
    dbCancelTimer.close();
    const afterCancelPage = await adapter.page(convId, null, 10);
    const afterCancelRaw = await adapter.progress(convId, afterCancelPage.session);
    const afterCancelFrame = buildProgress(afterCancelPage.session, afterCancelRaw, undefined, {});
    assert.equal(afterCancelFrame.backgroundTaskCount, 1);
    assert.equal(afterCancelFrame.waitTimers, undefined);
    assert.equal(afterCancelFrame.waitReason, undefined);

    // Mark remaining background task DONE in SQLite and verify cache invalidates & clears cleanly.
    const dbUpdate = new DatabaseSync(dbPath);
    dbUpdate.exec("UPDATE steps SET status = 3 WHERE idx = 102;");
    dbUpdate.close();

    const clearedPage = await adapter.page(convId, null, 10);
    assert.equal(clearedPage.session.extensions?.backgroundActive, undefined);
    assert.equal(clearedPage.session.extensions?.backgroundTaskCount, undefined);
    const clearedProgress = await adapter.progress(convId, clearedPage.session);
    assert.equal(clearedProgress, undefined);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});
