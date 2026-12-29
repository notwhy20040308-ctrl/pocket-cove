import { normalizeWaitTimer, normalizeWaitTimers } from "../../contracts/wait-timers.mjs";
import { toolText } from "../history/turn-changes.mjs";

const schedules = new Set(["schedule", "schedule_task"]);

export function scheduleTimer(method, args, id, startedAt) {
  if (!schedules.has(method)) return;
  const cronExpression = toolText(args.CronExpression);
  const durationMs = Number(toolText(args.DurationSeconds) ?? args.DurationSeconds) * 1000;
  const condition = toolText(args.TimerCondition);
  // Never mirror free-form Prompt text into timer labels or waitDetail (prevents OTP/PIN/secret leaks).
  const label = cronExpression ? "周期定时任务" : "定时唤醒";
  const timer = normalizeWaitTimer({ id, startedAt, source: "antigravity.schedule", label,
    ...(cronExpression ? { kind: "cron", cronExpression, cancellable: false }
      : { kind: "timer", condition, durationMs, cancellable: condition !== "never" }) });
  return timer?.cronExpression || timer?.dueAt ? timer : undefined;
}

export function mergeScheduleCandidates(prior = [], next = [], limit = 64) {
  const byKey = new Map();
  for (const row of [...prior, ...next]) {
    if (!row?.timer) continue;
    const closed = { ...row, open: false };
    const key = closed.taskId ? "task:" + closed.taskId
      : closed.nativeId ? "call:" + closed.nativeId
      : "id:" + closed.timer.id;
    byKey.delete(key);
    byKey.set(key, closed);
  }
  const merged = [...byKey.values()];
  return merged.length > limit ? merged.slice(-limit) : merged;
}

function matchRunningScheduleTask(candidates, remaining, task) {
  const eligible = candidates.filter(row => remaining.has(row) && !row.taskId && (!task.callId || !row.nativeId));
  return candidates.find(row => remaining.has(row) && row.taskId && row.taskId === task.id)
    ?? candidates.find(row => remaining.has(row) && !row.taskId && (row.timer.id === task.id || row.nativeId && row.nativeId === task.callId))
    ?? eligible.find(row => row.stepIndex !== undefined && row.stepIndex === task.stepIndex)
    ?? eligible.findLast(row => (task.stepIndex == null || row.stepIndex == null) && row.timer.startedAt <= task.startedAt);
}

export function unmatchedScheduleTasks(candidates, tasks) {
  const remaining = new Set(candidates);
  const unmatched = [];
  for (const task of tasks) {
    if (!schedules.has(task.toolName) || task.state !== "running") continue;
    const match = matchRunningScheduleTask(candidates, remaining, task);
    if (!match || !remaining.delete(match)) unmatched.push(task);
  }
  return unmatched;
}

export function activeScheduleTimers(candidates, tasks, foreground) {
  const remaining = new Set(candidates);
  const active = [];
  for (const task of tasks) {
    if (!schedules.has(task.toolName) || task.state !== "running") continue;
    // A known receipt wins over a reused transcript step. Fall back only when
    // neither side supplies a conflicting identifier.
    const match = matchRunningScheduleTask(candidates, remaining, task);
    if (!match || !remaining.delete(match)) continue;
    active.push(match.timer);
  }
  if (foreground) for (const row of remaining) {
    if (row.open && !row.taskId) active.push(row.timer);
  }
  return normalizeWaitTimers(active);
}
