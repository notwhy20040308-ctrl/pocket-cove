import assert from "node:assert/strict";
import { appendFile, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { antigravitySessionGoalHistoryLog } from "../../../gateway/adapters/history/run-trace.mjs";
import { performanceReports } from "../../../gateway/storage/performance-reports.mjs";

function line(obj) {
  return JSON.stringify(obj) + "\n";
}

test("antigravitySessionGoalHistoryLog skips truncated companion lookups when no active goal exists, and resolves them inside an active goal", async t => {
  const dir = await mkdtemp(join(tmpdir(), "goal-lazy-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const file = join(dir, "transcript.jsonl");
  const scope = "antigravity:test-lazy-goal";
  const reader = antigravitySessionGoalHistoryLog();

  // Case 1: 12 truncated non-/goal USER_INPUT + PLANNER_RESPONSE pairs, NO /goal anywhere.
  let content = "";
  for (let i = 0; i < 12; i++) {
    content += line({
      step_index: i * 2,
      type: "USER_INPUT",
      source: "USER_EXPLICIT",
      status: "DONE",
      created_at: `2026-12-08T01:00:${String(i).padStart(2, "0")}.000Z`,
      content: "这是一条普通长消息，绝对不是斜杠目标指令 " + "a".repeat(200) + "<truncated 500 bytes>",
      truncated_fields: ["content"],
    });
    content += line({
      step_index: i * 2 + 1,
      type: "PLANNER_RESPONSE",
      source: "MODEL",
      status: "DONE",
      created_at: `2026-12-08T01:01:${String(i).padStart(2, "0")}.000Z`,
      content: "这是一条很长的回复 " + "b".repeat(200) + "<truncated 500 bytes>",
      truncated_fields: ["content"],
    });
  }
  await writeFile(file, content, "utf8");

  let calls = [];
  const res1 = await reader(file, scope, {
    resolveFull: async (row) => {
      calls.push(row.step_index);
      return { content: row.content };
    },
  });
  assert.equal(res1.goal, undefined);
  assert.deepEqual(res1.pastGoals, []);
  assert.equal(calls.length, 0, `Expected 0 companion lookups without /goal, got ${calls.length}`);

  // Case 2: Append an active /goal, a truncated PLANNER_RESPONSE whose full text completes it,
  // a follow-up user turn that releases it, and 5 more truncated PLANNER_RESPONSE rows after release.
  const companions = new Map();
  let appended = "";
  appended += line({
    step_index: 30,
    type: "USER_INPUT",
    source: "USER_EXPLICIT",
    status: "DONE",
    created_at: "2026-12-08T02:00:00.000Z",
    content: "/goal 修复网关长冻结问题<truncated 100 bytes>",
    truncated_fields: ["content"],
  });
  companions.set(30, "/goal 修复网关长冻结问题并验证零卡顿");
  appended += line({
    step_index: 31,
    type: "PLANNER_RESPONSE",
    source: "MODEL",
    status: "DONE",
    created_at: "2026-12-08T02:05:00.000Z",
    content: "全部修复并实测完成...<truncated 200 bytes>",
    truncated_fields: ["content"],
  });
  companions.set(31, "全部修复并实测完成。\n<!-- GOAL_COMPLETE -->");
  appended += line({
    step_index: 32,
    type: "USER_INPUT",
    source: "USER_EXPLICIT",
    status: "DONE",
    created_at: "2026-12-08T02:06:00.000Z",
    content: "太好了，谢谢你！这是一段很长的普通感谢消息 " + "c".repeat(120) + "<truncated 300 bytes>",
    truncated_fields: ["content"],
  });
  for (let j = 0; j < 5; j++) {
    appended += line({
      step_index: 33 + j,
      type: "PLANNER_RESPONSE",
      source: "MODEL",
      status: "DONE",
      created_at: `2026-12-08T02:07:0${j}.000Z`,
      content: "后续普通长回复 " + "d".repeat(200) + "<truncated 400 bytes>",
      truncated_fields: ["content"],
    });
  }
  await appendFile(file, appended, "utf8");

  calls = [];
  const res2 = await reader(file, scope, {
    resolveFull: async (row) => {
      calls.push(row.step_index);
      return { content: companions.get(row.step_index) ?? row.content };
    },
  });
  assert.equal(res2.goal, undefined, "Completed goal should be released after next user turn");
  assert.equal(res2.pastGoals.length, 1);
  assert.equal(res2.pastGoals[0].title, "修复网关长冻结问题并验证零卡顿");
  assert.equal(res2.pastGoals[0].status, "completed");
  assert.deepEqual(calls.sort((a, b) => a - b), [30, 31], "Should ONLY resolve the truncated /goal and the in-goal response, skipping all post-release responses");
});

test("performanceReports opens diagnostics SQLite in WAL + synchronous=NORMAL mode", async t => {
  const dir = await mkdtemp(join(tmpdir(), "perf-wal-"));
  const store = performanceReports(dir, { enableCompression: true });
  t.after(async () => {
    store.close();
    await rm(dir, { recursive: true, force: true });
  });
  const payload = Buffer.from(JSON.stringify({
    schemaVersion: 1,
    reportId: "11111111-1111-4111-8111-111111111111",
    kind: "summary",
    recordedAtUtc: "2026-12-08T10:00:00.000Z",
    build: { versionCode: 400, versionName: "1.0.381" },
    installId: "test-install",
    device: { model: "Test", manufacturer: "Test", sdkInt: 35 },
    collectorVersion: 1,
    scenes: [],
    actions: [],
    spans: [],
    slowFrames: [],
    frameSummary: { byScene: [] },
    completeness: {},
  }));
  const [status, body] = store.accept(payload);
  assert.equal(status, 200);
  assert.equal(body.status, "stored");

  const db = new DatabaseSync(join(dir, "diagnostics", "performance.sqlite"), { readOnly: true });
  try {
    assert.equal(db.prepare("PRAGMA journal_mode").get().journal_mode.toLowerCase(), "wal");
    assert.equal(db.prepare("PRAGMA auto_vacuum").get().auto_vacuum, 1);
  } finally {
    db.close();
  }
});
