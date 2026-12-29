import { normalizeWaitTimer, normalizeWaitTimers } from "../../contracts/wait-timers.mjs";
import { toolText } from "../history/turn-changes.mjs";
import { searchLabel } from "../history/command-summary.mjs";

const schedules = new Set(["schedule", "schedule_task"]);

export function scheduleTimer(method, args, id, startedAt) {
  if (!schedules.has(method)) return;
  const cronExpression = toolText(args.CronExpression);
  const durationMs = Number(toolText(args.DurationSeconds) ?? args.DurationSeconds) * 1000;
  const condition = toolText(args.TimerCondition);
  const prompt = toolText(args.Prompt);
  // Reuse the activity allowlist before shortening so paths and credentials cannot leak.
  const label = searchLabel(prompt?.replace(/[，。！？、:,!?…]/gu, " ")) ? prompt : "定时唤醒";
  const timer = normalizeWaitTimer({ id, startedAt, source: "antigravity.schedule", label,
    ...(cronExpression ? { kind: "cron", cronExpression, cancellable: false }
      : { kind: "timer", condition, durationMs, cancellable: condition !== "never" }) });
  return timer?.cronExpression || timer?.dueAt ? timer : undefined;
}

export function activeScheduleTimers(candidates, tasks, foreground) {
  const remaining = new Set(candidates);
  const active = [];
  for (const task of tasks) {
    if (!schedules.has(task.toolName) || task.state !== "running") continue;
    // A known receipt wins over a reused transcript step. Fall back only when
    // neither side supplies a conflicting identifier.
    const eligible = candidates.filter(row => remaining.has(row) && !row.taskId && (!task.callId || !row.nativeId));
    const match = candidates.find(row => row.taskId && row.taskId === task.id)
      ?? candidates.find(row => !row.taskId && (row.timer.id === task.id || row.nativeId && row.nativeId === task.callId))
      ?? eligible.find(row => row.stepIndex !== undefined && row.stepIndex === task.stepIndex)
      ?? eligible.findLast(row => (task.stepIndex == null || row.stepIndex == null) && row.timer.startedAt <= task.startedAt);
    if (!match || !remaining.delete(match)) continue;
    active.push(match.timer);
  }
  if (foreground) for (const row of remaining) {
    if (row.open && !row.taskId) active.push(row.timer);
  }
  return normalizeWaitTimers(active);
}
