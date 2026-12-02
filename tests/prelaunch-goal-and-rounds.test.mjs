import assert from "node:assert/strict";
import { once } from "node:events";
import { appendFile, mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { createAntigravityPlatform } from "../gateway/adapters/antigravity/index.mjs";
import { createGateway } from "../gateway/create-gateway.mjs";
import {
  antigravityGoalEvent,
  antigravitySessionGoalHistoryLog,
  antigravitySessionGoalLog,
  antigravityTrace,
  hasStandaloneGoalCompleteMarker,
  parseAntigravityContextSummaryGoal,
  parseAntigravityGoalCommand,
} from "../gateway/adapters/history/run-trace.mjs";

const when = (sec) => new Date(Date.UTC(2026, 11, 2, 1, 0, sec)).toISOString();
const ag = (step_index, type, sec, rest = {}) => ({
  step_index,
  type,
  status: "DONE",
  created_at: when(sec),
  source: "MODEL",
  ...rest,
});
const lines = (records) => records.map((r) => JSON.stringify(r) + "\n").join("");

async function listen(server) {
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  return "http://127.0.0.1:" + server.address().port;
}

function frameReader(response) {
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  return {
    async next() {
      while (!buffer.includes("\n\n")) {
        const part = await reader.read();
        assert.equal(part.done, false);
        buffer += decoder.decode(part.value, { stream: true });
      }
      const end = buffer.indexOf("\n\n");
      const raw = buffer.slice(0, end);
      buffer = buffer.slice(end + 2);
      return {
        event: /^event: (.+)$/m.exec(raw)?.[1],
        id: /^id: (.+)$/m.exec(raw)?.[1],
        data: JSON.parse(/^data: (.+)$/m.exec(raw)?.[1]),
      };
    },
    cancel: () => reader.cancel(),
  };
}

async function createGoalGatewayFixture(t, initialRecords) {
  const root = await mkdtemp(join(tmpdir(), "pocket-cove-goal-"));
  const brain = join(root, "brain");
  const agLogs = join(brain, "sess-goal", ".system_generated", "logs");
  await mkdir(agLogs, { recursive: true });
  const agLog = join(agLogs, "transcript.jsonl");
  const agFullLog = join(agLogs, "transcript_full.jsonl");
  await writeFile(agLog, lines(initialRecords), "utf8");

  const summaries = new DatabaseSync(join(root, "conversation_summaries.db"));
  summaries.exec("CREATE TABLE conversation_summaries(conversation_id TEXT PRIMARY KEY, title TEXT, workspace_uris TEXT)");
  summaries.prepare("INSERT INTO conversation_summaries VALUES('sess-goal', 'Goal Test', '[]')").run();
  summaries.close();

  const appKey = "synthetic-goal-test-key-123456";
  const openGateway = async () => {
    const gateway = await createGateway({
      stateDir: join(root, "state-" + Math.random().toString(36).slice(2, 8)),
      appKey,
      codexHome: join(root, "codex"),
      codexExe: process.execPath,
      antigravityBrain: brain,
      antigravitySummaries: join(root, "conversation_summaries.db"),
      antigravityUsageSnapshot: null,
      streamWindowMs: 30,
    });
    t.after(async () => {
      gateway.server.closeAllConnections?.();
      gateway.runtimeServer.closeAllConnections?.();
      await gateway.close();
    });
    const base = await listen(gateway.server);
    const get = (path, opts = {}) => fetch(base + path, {
      signal: AbortSignal.timeout(6000),
      ...opts,
      headers: { "X-Pocket-App-Key": appKey, ...(opts.headers ?? {}) },
    });
    return { gateway, base, get };
  };

  t.after(() => rm(root, { recursive: true, force: true }).catch(() => {}));
  return { root, agLog, agFullLog, openGateway };
}

test("P-1PY + P1-1: /goal parser, stable goalId, turn_task separation, strict GOAL_COMPLETE stripping code spans, and CONTEXT_SUMMARY multi-goal rules", () => {
  const g1 = parseAntigravityGoalCommand("[来自手机 AgentPocket · P-1PY]\n/goal按推荐来～", when(1), 42);
  assert.deepEqual(g1, {
    goalId: "ag-goal-42",
    title: "按推荐来～",
    detail: "按推荐来～",
    status: "active",
    mode: "long_goal",
    startedAt: when(1),
    updatedAt: when(1),
  });

  const g2 = parseAntigravityGoalCommand("<USER_REQUEST>\n/goal\n</USER_REQUEST>", when(2), 5);
  assert.equal(g2.goalId, "ag-goal-5");
  assert.equal(g2.title, "长任务目标");
  assert.equal(g2.status, "active");
  assert.equal(g2.mode, "long_goal");

  assert.equal(parseAntigravityGoalCommand("/compact", when(3)), undefined);
  assert.equal(parseAntigravityGoalCommand("/goals list", when(3)), undefined);

  // task_boundary MUST emit mode: "turn_task" (never impersonate long_goal).
  const tbTrace = antigravityTrace(
    ag(10, "PLANNER_RESPONSE", 10, {
      tool_calls: [{ name: "task_boundary", args: { TaskName: "单轮任务", TaskSummary: "检查状态" } }],
    }),
    0,
  );
  assert.equal(tbTrace.calls[0].goal.mode, "turn_task");

  // Code blocks, inline backticks, mid-sentence quotes, RUNNING status, and tool_calls MUST NOT trigger GOAL_COMPLETE.
  assert.equal(hasStandaloneGoalCompleteMarker("全部完成后我会输出 `<!-- GOAL_COMPLETE -->` 标记。"), false);
  assert.equal(hasStandaloneGoalCompleteMarker("```html\n<!-- GOAL_COMPLETE -->\n```\n还在排查中。"), false);
  assert.equal(hasStandaloneGoalCompleteMarker("请勿提前输出 <!-- GOAL_COMPLETE --> 标记，继续测试。"), false);
  assert.equal(hasStandaloneGoalCompleteMarker("全部完成！\n<!--  goal_complete  -->"), true);
  assert.equal(hasStandaloneGoalCompleteMarker("任务已收尾 <!-- GOAL_COMPLETE -->"), true);

  assert.equal(
    antigravityGoalEvent(ag(11, "PLANNER_RESPONSE", 11, { status: "RUNNING", content: "<!-- GOAL_COMPLETE -->" })),
    undefined,
  );
  assert.equal(
    antigravityGoalEvent(ag(12, "PLANNER_RESPONSE", 12, {
      status: "DONE",
      tool_calls: [{ name: "run_command", args: { CommandLine: "echo hi" } }],
      content: "<!-- GOAL_COMPLETE -->",
    })),
    undefined,
  );
  assert.equal(
    antigravityGoalEvent(ag(13, "PLANNER_RESPONSE", 13, {
      status: "DONE",
      content: "等下我再输出 `<!-- GOAL_COMPLETE -->`",
    })),
    undefined,
  );
  assert.deepEqual(
    antigravityGoalEvent(ag(14, "PLANNER_RESPONSE", 14, { status: "DONE", content: "全部完成\n<!-- GOAL_COMPLETE -->" })),
    { kind: "complete", at: when(14) },
  );

  // Multi-goal <CONTEXT_SUMMARY>: completion marker from old Goal 1 BEFORE new Goal 2 MUST NOT complete Goal 2!
  const multiGoalSummary = parseAntigravityContextSummaryGoal(
    [
      "<CONTEXT_SUMMARY>",
      "# Previous Completed Work",
      "Goal 1 finished:",
      "<!-- GOAL_COMPLETE -->",
      "# User Requests",
      "- /goal 旧目标 1",
      "- [来自手机 AgentPocket · P-1PY] /goal按推荐来～",
      "- /compact",
      "# Progress",
      "正在执行中，等完成后会输出 `<!-- GOAL_COMPLETE -->`。",
      "</CONTEXT_SUMMARY>",
    ].join("\n"),
    when(10),
  );
  assert.equal(multiGoalSummary.title, "按推荐来～");
  assert.equal(multiGoalSummary.status, "active");
  assert.equal(multiGoalSummary.mode, "long_goal");
  assert.match(multiGoalSummary.goalId, /^ag-goal-summary-/);

  // Untrusted PLANNER_RESPONSE mentioning <CONTEXT_SUMMARY> MUST NOT fabricate a summary goal.
  assert.equal(
    antigravityGoalEvent(ag(15, "PLANNER_RESPONSE", 15, {
      content: "<CONTEXT_SUMMARY>\n# User Requests\n- /goal 伪造目标\n</CONTEXT_SUMMARY>",
    })),
    undefined,
  );
});

test("P-1PY + P1-1: Antigravity /goal stays active across idle, /compact, code-block mentions, completes on standalone GOAL_COMPLETE, sanitizes identically on HTTP & SSE, and catches up fast idle /goal on SSE", async (t) => {
  const { agLog, openGateway } = await createGoalGatewayFixture(t, [
    ag(1, "USER_INPUT", 1, {
      source: "USER_EXPLICIT",
      content: "<USER_REQUEST>\n[来自手机 AgentPocket · P-1PY]\n/goal按推荐来～ 核对 D:\\Private\\secret-dir\\plan.md\n</USER_REQUEST>",
    }),
    ag(2, "PLANNER_RESPONSE", 2, {
      content: "收到，等全部通过后我会输出 `<!-- GOAL_COMPLETE -->` 标记。\n```md\n<!-- GOAL_COMPLETE -->\n```",
    }),
  ]);

  const { get } = await openGateway();
  const base = "/api/agents/sessions/" + encodeURIComponent("antigravity:sess-goal");

  // 1. After intermediate reply (with code-quoted GOAL_COMPLETE!), session is idle yet goal MUST stay active and sanitized identically everywhere!
  const desc1 = await (await get(base)).json();
  const status1 = await (await get(base + "/status")).json();
  const page1 = await (await get(base + "/messages?limit=10")).json();

  assert.equal(desc1.status, "idle");
  assert.equal(desc1.goal.goalId, "ag-goal-1");
  assert.equal(desc1.goal.status, "active");
  assert.equal(desc1.goal.mode, "long_goal");
  assert.doesNotMatch(desc1.goal.title, /D:\\Private|secret-dir/);
  assert.doesNotMatch(desc1.goal.detail ?? "", /D:\\Private|secret-dir/);

  assert.deepEqual(status1.goal, desc1.goal);
  assert.deepEqual(page1.session.goal, desc1.goal);
  assert.deepEqual(page1.progress.goal, desc1.goal);

  // 2. Append /compact + CONTEXT_SUMMARY + follow-up ordinary message -> still active!
  await appendFile(agLog, lines([
    ag(3, "USER_INPUT", 3, { source: "USER_EXPLICIT", content: "/compact" }),
    ag(4, "SYSTEM_MESSAGE", 4, {
      source: "SYSTEM",
      content: "<CONTEXT_SUMMARY>\n# User Requests\n- /goal按推荐来～\n- /compact\n</CONTEXT_SUMMARY>",
    }),
    ag(5, "USER_INPUT", 5, { source: "USER_EXPLICIT", content: "子代理回来了吗？继续往下推进" }),
    ag(6, "PLANNER_RESPONSE", 6, { content: "正在整合结果，还没完全收尾。" }),
  ]), "utf8");

  const page2 = await (await get(base + "/messages?limit=10")).json();
  assert.equal(page2.session.status, "idle");
  assert.equal(page2.session.goal.status, "active");
  assert.equal(page2.progress.goal.status, "active");

  // 3. Open SSE stream while idle -> frame 0 matches HTTP sanitized goal byte-for-byte; then standalone <!-- GOAL_COMPLETE --> flips to completed!
  const sseRes = await get(base + "/stream");
  const frames = frameReader(sseRes);
  try {
    const first = await frames.next();
    assert.equal(first.event, "progress");
    assert.equal(first.data.status, "idle");
    assert.deepEqual(first.data.goal, desc1.goal);

    await appendFile(agLog, lines([
      ag(7, "PLANNER_RESPONSE", 7, { content: "全部验收通过！\n<!--  goal_complete  -->" }),
    ]), "utf8");

    let completedFrame;
    for (let i = 0; i < 20; i++) {
      const f = await frames.next();
      if (f.event === "progress" && f.data.goal?.status === "completed") {
        completedFrame = f.data;
        break;
      }
    }
    assert.ok(completedFrame, "SSE must emit completed goal progress after standalone <!-- GOAL_COMPLETE -->");
    assert.equal(completedFrame.goal.goalId, "ag-goal-1");
    assert.equal(completedFrame.goal.status, "completed");
    assert.equal(completedFrame.goal.updatedAt, when(7));

    // 4. Fast /goal started + replied while SSE is idle -> SSE MUST catch up and emit the new active goal!
    await appendFile(agLog, lines([
      ag(8, "USER_INPUT", 8, { source: "USER_EXPLICIT", content: "/goal 第二阶段联调验收" }),
      ag(9, "PLANNER_RESPONSE", 9, { content: "开始第二阶段联调。" }),
    ]), "utf8");

    let nextGoalFrame;
    for (let i = 0; i < 20; i++) {
      const f = await frames.next();
      if (f.event === "progress" && f.data.goal?.goalId === "ag-goal-8") {
        nextGoalFrame = f.data;
        break;
      }
    }
    assert.ok(nextGoalFrame, "SSE must catch up fast /goal transition while idle");
    assert.equal(nextGoalFrame.goal.title, "第二阶段联调验收");
    assert.equal(nextGoalFrame.goal.status, "active");
    assert.equal(nextGoalFrame.goal.mode, "long_goal");
  } finally {
    await frames.cancel();
  }
});

test("P-1PY + P1-1: truncated <CONTEXT_SUMMARY> resolves from delayed companion transcript_full.jsonl without stale cache, and completed goals never resurrect", async (t) => {
  // Case A: Truncated <CONTEXT_SUMMARY> where transcript_full.jsonl arrives LATER -> needsCompanion invalidates cache!
  const { agLog, agFullLog, openGateway } = await createGoalGatewayFixture(t, [
    ag(50, "SYSTEM_MESSAGE", 50, {
      source: "SYSTEM",
      content: "<CONTEXT_SUMMARY>\n# Context\n...truncated...",
      truncated_fields: ["content"],
    }),
    ag(51, "USER_INPUT", 51, { source: "USER_EXPLICIT", content: "看看进展" }),
    ag(52, "PLANNER_RESPONSE", 52, { content: "还在跑验证中。" }),
  ]);

  const { get } = await openGateway();
  const base = "/api/agents/sessions/" + encodeURIComponent("antigravity:sess-goal");

  // First read while transcript_full.jsonl does NOT exist yet -> no goal yet, marks needsCompanion = true.
  const beforeCompanion = await (await get(base)).json();
  assert.equal(beforeCompanion.goal, undefined);

  // Now companion transcript_full.jsonl flushes to disk (transcript.jsonl unchanged!) -> MUST NOT reuse stale cache!
  await writeFile(agFullLog, lines([
    ag(50, "SYSTEM_MESSAGE", 50, {
      source: "SYSTEM",
      content: [
        "<CONTEXT_SUMMARY>",
        "# User Requests",
        "1. [来自手机 AgentPocket · P-9Z] /goal按推荐来～",
        "2. /compact",
        "# Summary",
        "Still executing subagents.",
        "</CONTEXT_SUMMARY>",
      ].join("\n"),
    }),
  ]), "utf8");

  const afterCompanion = await (await get(base + "/messages?limit=5")).json();
  assert.equal(afterCompanion.session.goal.title, "按推荐来～");
  assert.equal(afterCompanion.session.goal.status, "active");
  assert.equal(afterCompanion.progress.goal.status, "active");

  // Case B: Full log where /goal ALREADY completed before <CONTEXT_SUMMARY> -> MUST stay completed (never resurrect to active),
  // and once the user sends a subsequent normal message (non-/goal), the completed goal auto-releases and never resurrects!
  const root = await mkdtemp(join(tmpdir(), "pocket-cove-goal-no-resurrect-"));
  t.after(() => rm(root, { recursive: true, force: true }).catch(() => {}));
  const file = join(root, "transcript.jsonl");
  await writeFile(file, lines([
    ag(1, "USER_INPUT", 1, { source: "USER_EXPLICIT", content: "/goal 旧目标" }),
    ag(2, "PLANNER_RESPONSE", 2, { content: "已完成\n<!-- GOAL_COMPLETE -->" }),
    ag(3, "SYSTEM_MESSAGE", 3, {
      source: "SYSTEM",
      content: "<CONTEXT_SUMMARY>\n# User Requests\n- /goal 旧目标\n</CONTEXT_SUMMARY>",
    }),
  ]), "utf8");

  const readGoal = antigravitySessionGoalLog();
  const restored = await readGoal(file, "antigravity:no-resurrect");
  assert.equal(restored.title, "旧目标");
  assert.equal(restored.status, "completed");

  // Appending a subsequent ordinary user message releases the completed goal automatically (both incrementally and on cold read).
  await appendFile(file, lines([
    ag(4, "USER_INPUT", 4, { source: "USER_EXPLICIT", content: "顺便帮我查一下另一个文件" }),
    ag(5, "PLANNER_RESPONSE", 5, { content: "查好了。" }),
    ag(6, "SYSTEM_MESSAGE", 6, {
      source: "SYSTEM",
      content: "<CONTEXT_SUMMARY>\n# User Requests\n- /goal 旧目标\n- 顺便帮我查一下另一个文件\n</CONTEXT_SUMMARY>",
    }),
  ]), "utf8");
  assert.equal(await readGoal(file, "antigravity:no-resurrect"), undefined);
  assert.equal(await antigravitySessionGoalLog()(file, "antigravity:no-resurrect-cold"), undefined);

  // Touch agLog so unused var lint stays clean.
  assert.ok(agLog);
});

test("P-1QB: completed /goal auto-releases on subsequent ordinary user turn across HTTP status/messages while active /goal persists", async (t) => {
  const { agLog, openGateway } = await createGoalGatewayFixture(t, [
    ag(1, "USER_INPUT", 1, { source: "USER_EXPLICIT", content: "/goal 第一阶段收尾" }),
    ag(2, "PLANNER_RESPONSE", 2, { content: "阶段完成\n<!-- GOAL_COMPLETE -->" }),
  ]);

  const { get } = await openGateway();
  const base = "/api/agents/sessions/" + encodeURIComponent("antigravity:sess-goal");

  const completed = await (await get(base + "/messages?limit=10")).json();
  assert.equal(completed.session.goal?.status, "completed");
  assert.equal(completed.progress.goal?.status, "completed");

  // /compact alone does not clear the just-completed goal banner
  await appendFile(agLog, lines([
    ag(3, "USER_INPUT", 3, { source: "USER_EXPLICIT", content: "/compact" }),
  ]), "utf8");
  const afterCompact = await (await get(base + "/status")).json();
  assert.equal(afterCompact.goal?.status, "completed");

  // A new ordinary (non-/goal) user message releases the completed goal from both session and progress
  await appendFile(agLog, lines([
    ag(4, "USER_INPUT", 4, { source: "USER_EXPLICIT", content: "普通提问：今天构建正常吗？" }),
    ag(5, "PLANNER_RESPONSE", 5, { content: "构建正常。" }),
  ]), "utf8");
  const afterNormalTurn = await (await get(base + "/messages?limit=10")).json();
  assert.equal(afterNormalTurn.session.goal, undefined);
  assert.equal(afterNormalTurn.progress?.goal, undefined);
});

test("P-1QC: antigravitySessionGoalHistoryLog & gateway HTTP/SSE expose pastGoals (newest first, deduped, capped at 5) while keeping released goal undefined", async (t) => {
  const root = await mkdtemp(join(tmpdir(), "pocket-cove-past-goals-"));
  t.after(() => rm(root, { recursive: true, force: true }).catch(() => {}));
  const file = join(root, "transcript.jsonl");
  const readHistory = antigravitySessionGoalHistoryLog();

  // 1. Active goal -> goal.status === "active", pastGoals is empty (no duplication).
  await writeFile(file, lines([
    ag(1, "USER_INPUT", 1, { source: "USER_EXPLICIT", content: "/goal 第一个长任务目标" }),
    ag(2, "PLANNER_RESPONSE", 2, { content: "正在推进第一个长任务目标。" }),
  ]), "utf8");
  const h1 = await readHistory(file, "antigravity:p1qc-history");
  assert.equal(h1.goal?.status, "active");
  assert.equal(h1.goal?.title, "第一个长任务目标");
  assert.deepEqual(h1.pastGoals, []);

  // 2. Completed goal before next ordinary turn -> goal.status === "completed", not duplicated in pastGoals yet.
  await appendFile(file, lines([
    ag(3, "PLANNER_RESPONSE", 3, { content: "全部完成\n<!-- GOAL_COMPLETE -->" }),
  ]), "utf8");
  const h2 = await readHistory(file, "antigravity:p1qc-history");
  assert.equal(h2.goal?.status, "completed");
  assert.equal(h2.goal?.completedAt, when(3));
  assert.deepEqual(h2.pastGoals, []);

  // 3. Subsequent ordinary USER_INPUT + later <CONTEXT_SUMMARY> -> goal === undefined AND pastGoals[0] records it!
  await appendFile(file, lines([
    ag(4, "USER_INPUT", 4, { source: "USER_EXPLICIT", content: "顺便聊一下明天计划" }),
    ag(5, "PLANNER_RESPONSE", 5, { content: "好的，聊聊明天计划。" }),
    ag(6, "SYSTEM_MESSAGE", 6, {
      source: "SYSTEM",
      content: "<CONTEXT_SUMMARY>\n# User Requests\n- /goal 第一个长任务目标\n- 顺便聊一下明天计划\n</CONTEXT_SUMMARY>",
    }),
  ]), "utf8");
  const h3 = await readHistory(file, "antigravity:p1qc-history");
  assert.equal(h3.goal, undefined);
  assert.equal(h3.pastGoals.length, 1);
  assert.equal(h3.pastGoals[0].status, "completed");
  assert.equal(h3.pastGoals[0].title, "第一个长任务目标");
  assert.equal(h3.pastGoals[0].startedAt, when(1));
  assert.equal(h3.pastGoals[0].completedAt, when(3));

  // 4. Multiple sequential /goal cycles (6 completed cycles total) -> newest first, capped at 5, zero duplication with active goal.
  const multi = [];
  let step = 10;
  for (let i = 1; i <= 6; i++) {
    multi.push(ag(step++, "USER_INPUT", step, { source: "USER_EXPLICIT", content: `/goal 连续目标 ${i}` }));
    multi.push(ag(step++, "PLANNER_RESPONSE", step, { content: `目标 ${i} 完成\n<!-- GOAL_COMPLETE -->` }));
    multi.push(ag(step++, "USER_INPUT", step, { source: "USER_EXPLICIT", content: `普通消息 ${i}` }));
  }
  multi.push(ag(step++, "USER_INPUT", step, { source: "USER_EXPLICIT", content: "/goal 当前活跃目标 7" }));
  await writeFile(file, lines(multi), "utf8");

  // Use a fresh reader scope to exercise cold bounded tail scan as well as incremental path.
  const coldHistory = await readHistory(file, "antigravity:p1qc-cold-multi");
  assert.equal(coldHistory.goal?.status, "active");
  assert.equal(coldHistory.goal?.title, "当前活跃目标 7");
  assert.equal(coldHistory.pastGoals.length, 5);
  assert.deepEqual(
    coldHistory.pastGoals.map((g) => g.title),
    ["连续目标 6", "连续目标 5", "连续目标 4", "连续目标 3", "连续目标 2"],
  );
  assert.ok(coldHistory.pastGoals.every((g) => g.status === "completed" && Boolean(g.completedAt)));

  // 5. Gateway HTTP & SSE deliver sanitized pastGoals even when idle with released goal (goal === undefined).
  const { openGateway } = await createGoalGatewayFixture(t, [
    ag(1, "USER_INPUT", 1, {
      source: "USER_EXPLICIT",
      content: "/goal 整理 D:\\Private\\secret-dir\\notes.md 的目标复盘",
    }),
    ag(2, "PLANNER_RESPONSE", 2, { content: "整理完毕\n<!-- GOAL_COMPLETE -->" }),
    ag(3, "USER_INPUT", 3, { source: "USER_EXPLICIT", content: "谢谢，现在聊别的" }),
    ag(4, "PLANNER_RESPONSE", 4, { content: "好的，随时开始。" }),
  ]);
  const { get } = await openGateway();
  const base = "/api/agents/sessions/" + encodeURIComponent("antigravity:sess-goal");

  const desc = await (await get(base)).json();
  const status = await (await get(base + "/status")).json();
  const page = await (await get(base + "/messages?limit=10")).json();

  assert.equal(desc.status, "idle");
  assert.equal(desc.goal, undefined);
  assert.equal(desc.pastGoals?.length, 1);
  assert.equal(desc.pastGoals[0].status, "completed");
  assert.equal(desc.pastGoals[0].completedAt, when(2));
  assert.doesNotMatch(desc.pastGoals[0].title, /D:\\Private|secret-dir/);

  assert.equal(status.goal, undefined);
  assert.deepEqual(status.pastGoals, desc.pastGoals);
  assert.equal(page.session.goal, undefined);
  assert.deepEqual(page.session.pastGoals, desc.pastGoals);
  assert.equal(page.progress?.goal, undefined);
  assert.deepEqual(page.progress?.pastGoals, desc.pastGoals);

  const sseRes = await get(base + "/stream");
  const frames = frameReader(sseRes);
  try {
    const first = await frames.next();
    assert.equal(first.event, "progress");
    assert.equal(first.data.status, "idle");
    assert.equal(first.data.goal, undefined);
    assert.deepEqual(first.data.pastGoals, desc.pastGoals);
  } finally {
    await frames.cancel();
  }
});

// --- Task 2 (P-1PZ + P-1Q0 + GPT P1 Turn-Usage) helpers ---
const concat = (...parts) => Buffer.concat(parts);
const runA = "00000000-0000-4000-8000-000000000011";
const runB = "00000000-0000-4000-8000-000000000012";
const runC = "00000000-0000-4000-8000-000000000013";
const baseTimeSec = 1_800_000_000;

function varint(n) {
  const parts = [];
  for (; n >= 128; n = Math.floor(n / 128)) parts.push((n % 128) + 128);
  return Buffer.from([...parts, n]);
}
function pbField(id, value) {
  if (typeof value === "number") return concat(varint(id * 8), varint(value));
  const data = Buffer.from(value);
  return concat(varint(id * 8 + 2), varint(data.length), data);
}
function usagePb({ input, cached, output, final, thinking }) {
  return concat(
    ...(input !== undefined ? [pbField(2, input)] : []),
    pbField(3, output),
    ...(cached !== undefined ? [pbField(5, cached)] : []),
    ...(thinking !== undefined ? [pbField(9, thinking)] : []),
    ...(final !== undefined ? [pbField(10, final)] : []),
  );
}

async function createTurnUsageFixture(t) {
  const root = await mkdtemp(join(tmpdir(), "pocket-cove-rounds-"));
  const platforms = [];
  t.after(async () => {
    for (const p of platforms) p.close();
    await rm(root, { recursive: true, force: true }).catch(() => {});
  });
  const brain = join(root, "brain");
  const conversations = join(root, "conversations");
  const cache = join(root, "trajectory_usage_cache.json");
  await mkdir(brain);
  await mkdir(conversations);

  const summaries = new DatabaseSync(join(root, "conversation_summaries.db"));
  summaries.exec(`CREATE TABLE conversation_summaries(conversation_id,title,parent_conversation_id,nesting_depth,agent_name,status,killed,last_modified_time);
    INSERT INTO conversation_summaries VALUES('root','Root',NULL,0,NULL,'IDLE',0,NULL)`);
  summaries.close();

  const config = {
    antigravityBrain: brain,
    stateDir: root,
    antigravityUsageSnapshot: join(root, "cli-status-snapshot.json"),
    antigravityTelemetryCache: cache,
  };

  const dbOf = (id) => {
    const file = join(conversations, id + ".db");
    const db = new DatabaseSync(file);
    db.exec(`CREATE TABLE trajectory_meta(cascade_id);
      CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type,status,metadata,step_payload);
      CREATE TABLE gen_metadata(idx INTEGER PRIMARY KEY,data)`);
    db.prepare("INSERT INTO trajectory_meta VALUES(?)").run(id);
    const add = db.prepare("INSERT INTO steps VALUES(?,?,?,?,?)");
    const addGen = db.prepare("INSERT INTO gen_metadata VALUES(?,?)");
    const step = (idx, type, { run, gen, origin = id, status = 3, body, usage } = {}) => {
      const originMeta = concat(pbField(2, idx), pbField(4, origin), ...(gen === undefined ? [] : [pbField(3, gen)]));
      const meta = concat(
        pbField(1, pbField(1, baseTimeSec + idx)),
        pbField(20, originMeta),
        ...(run ? [pbField(12, run)] : []),
        ...(usage ? [pbField(9, usage)] : []),
      );
      add.run(idx, type, status, meta, body ?? null);
    };
    const input = (idx, run, text) => step(idx, 14, { run, body: pbField(19, pbField(2, text)) });
    const planner = (idx, run, gen, { tools = false, text = "", status } = {}) => step(idx, 15, {
      run,
      gen,
      status,
      body: pbField(20, concat(pbField(8, text), ...(tools ? [pbField(7, "tool-args")] : []))),
    });
    const generate = (idGen, run, refs, usage) => addGen.run(
      idGen,
      concat(pbField(1, pbField(4, usage)), pbField(2, concat(...refs.map(varint))), pbField(4, run)),
    );
    return { db, step, input, planner, generate };
  };

  const open = () => {
    const platform = createAntigravityPlatform(config, {});
    platforms.push(platform);
    return platform;
  };

  return { dbOf, cache, open };
}

test("P-1PZ + P-1Q0: Antigravity turn-usage measures explicit tool deltas, distinguishes verified zero delta from unconfirmed trailing tools, and exposes currentEpochId across compaction & pagination", async (t) => {
  const { dbOf, open } = await createTurnUsageFixture(t);
  const root = dbOf("root");

  // Round 1 (runA): two consecutive explicit tool rounds -> measured deltas = 2300 + 1200 = 3500.
  root.input(1, runA, "请查一下日志并修复");
  root.planner(2, runA, 101, { tools: true });
  root.generate(101, runA, [2], usagePb({ input: 2000, cached: 8000, output: 200, final: 120, thinking: 80 }));
  root.step(3, 132, { run: runA });
  root.step(4, 132, { run: runA });
  root.planner(5, runA, 102, { tools: true });
  root.generate(102, runA, [5], usagePb({ input: 2500, cached: 10000, output: 300, final: 200, thinking: 100 }));
  root.step(6, 132, { run: runA });
  root.planner(7, runA, 103, { text: "已经查清并修好了" });
  root.generate(103, runA, [7], usagePb({ input: 2000, cached: 12000, output: 400, final: 300, thinking: 100 }));

  // Round 2 (runB): explicit tool step with verified delta === 0 (thinkingTokens === 0) -> measured(0), NOT unknown!
  root.input(8, runB, "验证零增长工具");
  root.planner(9, runB, 104, { tools: true });
  root.generate(104, runB, [9], usagePb({ input: 2000, cached: 13000, output: 100, final: 100, thinking: 0 }));
  root.step(10, 132, { run: runB });
  root.planner(11, runB, 105, { text: "零增量完成" });
  root.generate(105, runB, [11], usagePb({ input: 2100, cached: 13000, output: 50, final: 50, thinking: 0 }));

  // Round 3 (runC): 1 measured tool delta (1500) + 1 trailing unconfirmed tool -> partial; then compaction with 0 new rounds!
  root.input(12, runC, "再跑一轮检查");
  root.planner(13, runC, 106, { tools: true });
  root.generate(106, runC, [13], usagePb({ input: 2000, cached: 14000, output: 100 }));
  root.step(14, 132, { run: runC });
  root.planner(15, runC, 107, { tools: true });
  root.generate(107, runC, [15], usagePb({ input: 1600, cached: 16000, output: 150 }));
  root.step(16, 132, { run: runC });
  // Compaction at step 17 with NO new rounds after it!
  root.step(17, 23, { run: runC, status: 3, usage: usagePb({ input: 0, cached: 0, output: 1200, final: 1200, thinking: 0 }) });
  root.db.close();

  const view = await open().telemetry.read("root");
  const page1 = await view.readTurnUsage({ part: "rounds", limit: 2 });
  assert.equal(page1.schemaVersion, 1);
  assert.equal(page1.status, "ready");
  // Even with 0 new rounds after compaction, currentEpochId MUST anchor to the newest compaction epoch!
  assert.equal(page1.currentEpochId, "ag-compact-17");
  assert.equal(page1.items.length, 2);

  const [round3, round2] = page1.items;
  assert.equal(round3.title, "再跑一轮检查");
  assert.deepEqual(round3.metrics.intermediateTokens, { value: 1500, basis: "partial" });
  assert.deepEqual(round3.metrics.toolTokens, { value: 1500, basis: "partial" });

  assert.equal(round2.title, "验证零增长工具");
  assert.deepEqual(round2.metrics.intermediateTokens, { value: 0, basis: "measured" });
  assert.deepEqual(round2.metrics.toolTokens, { value: 0, basis: "measured" });

  // Paging back to older rounds MUST still carry the same session currentEpochId!
  assert.ok(page1.next);
  const page2 = await view.readTurnUsage({ part: "rounds", limit: 2, before: page1.next });
  assert.equal(page2.currentEpochId, "ag-compact-17");
  const [round1] = page2.items;
  assert.equal(round1.title, "请查一下日志并修复");
  assert.deepEqual(round1.metrics.intermediateTokens, { value: 3500, basis: "measured" });
  assert.deepEqual(round1.metrics.toolTokens, { value: 3500, basis: "measured" });

  const allowedBasis = new Set(["measured", "estimated", "partial", "unknown"]);
  for (const item of [...page1.items, ...page2.items]) {
    for (const metric of Object.values(item.metrics)) {
      assert.ok(allowedBasis.has(metric.basis), `unexpected basis: ${metric.basis}`);
    }
  }
});

test("GPT P1 Turn-Usage: without explicit tool records (monitor-only cachedSteps), promptTokens growth is recorded as intermediateTokens while toolTokens stays unknown", async (t) => {
  const { cache, open } = await createTurnUsageFixture(t);
  await writeFile(cache, JSON.stringify({
    root: {
      steps: [
        { stepIndex: 1, inputTokens: 1000, cacheReadTokens: 9000, outputTokens: 200, hasToolCalls: true },
        { stepIndex: 2, inputTokens: 2500, cacheReadTokens: 10000, outputTokens: 300, hasToolCalls: false },
        { stepIndex: 3, isCompactionStep: true, isComplete: true, responseTokens: 1500 },
        { stepIndex: 4, inputTokens: 4000, cacheReadTokens: 15000, outputTokens: 100, hasToolCalls: false },
      ],
    },
  }), "utf8");

  const view = await open().telemetry.read("root");
  const rounds = await view.readTurnUsage({ part: "rounds" });
  assert.equal(rounds.currentEpochId, "ag-compact-3");
  assert.equal(rounds.items.length, 2);
  const [postCompact, preCompact] = rounds.items;
  // Observed net growth recorded as measured intermediateTokens, but toolTokens stays unknown (no explicit tool records!).
  assert.deepEqual(preCompact.metrics.intermediateTokens, { value: 2300, basis: "measured" });
  assert.deepEqual(preCompact.metrics.toolTokens, { value: null, basis: "unknown" });
  // Post-compaction has no prior generation in the same epoch -> no cross-epoch delta fabricated!
  assert.equal(postCompact.metrics.intermediateTokens, undefined);
  assert.equal(postCompact.metrics.toolTokens, undefined);
});
