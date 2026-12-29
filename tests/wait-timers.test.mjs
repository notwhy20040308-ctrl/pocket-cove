import test from "node:test";
import assert from "node:assert/strict";
import { appendFile } from "node:fs/promises";
import { fixture, lines, call, result, cd } from "./helpers/run-progress-fixture.mjs";
import { foldTurn, codexTrace, antigravityTrace } from "../gateway/adapters/history/run-trace.mjs";
import { buildProgress, progressFrame } from "../gateway/application/run-progress.mjs";
import { activeScheduleTimers } from "../gateway/adapters/antigravity/wait-timers.mjs";

const at = "2026-12-29T02:10:00.000Z";
const session = { id: "test", agent: "codex", status: "running" };

test("Codex session page refresh follows rollout changes across turns", async t => {
  const { fetcher, roll } = await fixture(t);
  const page = async () => (await (await fetcher("/api/agents/sessions/codex%3Ap/messages")).json()).progress;
  await appendFile(roll, lines([call("pause", "sleep", { duration_ms: 480000 }, 41)]));
  assert.equal((await page()).waitTimers[0].id, "pause");
  await appendFile(roll, lines([result("pause", "done", 42)]));
  assert.equal((await page()).waitTimers, undefined);
  await appendFile(roll, lines([call("again", "wait_threads", { timeout_ms: 60000 }, 43)]));
  assert.equal((await page()).waitTimers[0].id, "again");
  await appendFile(roll, lines([cd("turn_aborted", "now-turn", 44), cd("task_started", "next", 45)]));
  assert.equal((await page()).waitTimers, undefined);
});

function rollout(name, args) {
  const turn = foldTurn({ boundary: "start", at });
  turn.apply(codexTrace({ type: "response_item", timestamp: at, payload: {
    type: "function_call", name, call_id: "call", arguments: JSON.stringify(args),
  } }));
  return turn;
}

test("Codex sleep projects duration and clears on output or turn end", () => {
  for (const args of [{ duration_ms: 480000 }, { seconds: 480 }, { duration_seconds: 480 }]) {
    const turn = rollout("sleep", args);
    const progress = buildProgress(session, turn.snapshot());
    assert.equal(progress.waitReason, "timer");
    assert.equal(buildProgress(session, { ...turn.snapshot(), pendingApproval: { title: "确认" } }).waitReason, "approval");
    assert.equal(progress.activities[0].title, "休眠等待 8m");
    assert.deepEqual(progress.waitTimers, [{ id: "call", kind: "sleep", source: "codex.sleep",
      startedAt: at, durationMs: 480000, dueAt: "2026-12-29T02:18:00.000Z", label: "休眠等待 8m",
      cancellable: true, condition: "input", state: "active" }]);
    for (const type of ["function_call_output", "custom_tool_call_output", "turn_aborted", "task_complete"]) {
      const active = rollout("sleep", args);
      active.apply(codexTrace({ timestamp: at, type: type.endsWith("output") ? "response_item" : "event_msg",
        payload: { type, call_id: "call", output: "interrupted" } }));
      assert.equal(buildProgress(session, active.snapshot()).waitTimers, undefined);
    }
  }
});

test("Codex ignores short polls and preserves wait reasons", () => {
  for (const name of ["wait_agent", "wait_agents", "wait_threads", "wait"]) {
    const command = name === "wait";
    const progress = ms => buildProgress(session, rollout(name, command ? { yield_time_ms: ms } : { timeout_ms: ms }).snapshot());
    assert.equal(progress(4999).waitTimers, undefined);
    assert.equal(progress(5000).waitReason, command ? "tool" : "subagent");
    assert.equal(progress(5000).waitTimers[0].kind, command ? "wait_command" : "wait_agent");
    assert.equal(progress(5000).waitTimers[0].dueAt, "2026-12-29T02:10:05.000Z");
  }
});

function schedule(args, name = "schedule") {
  const turn = foldTurn({ boundary: "start", at });
  turn.apply(antigravityTrace({ type: "PLANNER_RESPONSE", source: "MODEL", step_index: 8, created_at: at,
    tool_calls: [{ id: "alarm", name, args }] }, 1));
  return turn;
}

test("schedule unwraps scalar JSON, uses safe generic label, reconciles idle tasks and clears after cancellation", () => {
  const turn = schedule({ DurationSeconds: "540", TimerCondition: '"never"', Prompt: '"OTP 123456"' });
  const timers = (tasks, running) => activeScheduleTimers(turn.scheduleCandidates(), tasks, running);
  const [timer] = timers([], true);
  assert.equal(timer.durationMs, 540000);
  assert.equal(timer.dueAt, "2026-12-29T02:19:00.000Z");
  assert.equal(timer.label, "定时唤醒");
  assert.equal(buildProgress(session, turn.snapshot()).waitDetail, "定时唤醒");
  assert.ok(!JSON.stringify(buildProgress(session, turn.snapshot())).includes("123456"));
  assert.equal(timer.condition, "never");
  assert.equal(timer.cancellable, false);
  assert.equal(turn.snapshot().activities[0].title, "定时等待");
  const other = { toolName: "schedule", stepIndex: 9, callId: "different", state: "running" };
  assert.deepEqual(timers([other], false), []);
  assert.deepEqual(timers([{ ...other, stepIndex: 90, callId: "alarm" }], false), [timer]);
  turn.apply({ foregroundEnded: true });
  assert.deepEqual(timers([], true), []);
  assert.equal(turn.snapshot().waitTimers, undefined);
  turn.apply(antigravityTrace({ type: "GENERIC", step_index: 9, status: "RUNNING", created_at: at,
    content: "Tool is running as a background task with task id: conv/task-9" }, 2));
  const task = { toolName: "schedule", stepIndex: 9, id: "conv/task-9", state: "running" };
  assert.deepEqual(timers([task], true), [timer]);
  assert.deepEqual(timers([], true), []);
  turn.apply({ boundary: "end" });
  assert.deepEqual(timers([task], false), [timer]);
  assert.deepEqual(timers([{ ...task, id: "conv/task-10" }], false), []);
  assert.deepEqual(timers([{ ...task, toolName: "run_command" }], false), []);
  assert.deepEqual(timers([], false), []);
});

test("cron has no invented due time and never reflects arbitrary prompts", () => {
  const turn = schedule({ CronExpression: '"*/5 * * * *"', Prompt: "OTP 654321 token=hidden" }, "schedule_task");
  const [cron] = turn.snapshot().waitTimers;
  assert.equal(cron.kind, "cron");
  assert.equal(cron.cronExpression, "*/5 * * * *");
  assert.equal(cron.cancellable, false);
  assert.equal(cron.dueAt, undefined);
  assert.equal(cron.label, "周期定时任务");
  const progress = buildProgress(session, turn.snapshot());
  assert.equal(progress.waitReason, "timer");
  assert.equal(progress.waitDetail, "周期定时任务");
  assert.ok(!JSON.stringify(progress).includes("654321"));
});

test("progress keeps the earliest four active timers and trims secondary timers within 8 KiB", () => {
  const waitTimers = Array.from({ length: 8 }, (_, i) => ({
    id: String(i), kind: "timer", source: "test", startedAt: at, durationMs: (8 - i) * 1000,
    label: "唤醒" + i, state: i === 7 ? "completed" : "active",
  }));
  const progress = buildProgress({ ...session, status: "idle" }, { backgroundTaskCount: 6, waitTimers });
  assert.deepEqual(progress.waitTimers.map(timer => timer.id), ["6", "5", "4", "3"]);
  assert.equal(progress.waitDetail, "唤醒6");
  assert.equal(progress.backgroundTaskCount, 6);
  const frame = progressFrame({ ...progress, headline: "x".repeat(7700) });
  assert.ok(Buffer.byteLength(JSON.stringify(frame)) <= 8128);
  assert.equal(frame.waitTimers[0].id, "6");
  assert.ok(frame.waitTimers.length < 4);
  assert.equal(buildProgress(session, {}).waitReason, "thinking");
  assert.ok(!Object.hasOwn(progressFrame({ waitTimers: [] }), "waitTimers"));
});
