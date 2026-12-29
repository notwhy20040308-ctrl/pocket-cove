// Platform-agnostic wait/countdown read model for active run-progress timers.
// Platform adapters (Codex sleep/wait_agent/wait, Antigravity schedule, etc.) normalize
// their native payloads into this contract; gateway run-progress projects bounded active timers.
import { dateStamp, words } from "../shared/text-and-date.mjs";

export const WAIT_TIMER_KINDS = new Set(["sleep", "timer", "wait_agent", "wait_command", "cron"]);
export const WAIT_TIMER_STATES = new Set(["active", "completed", "interrupted"]);
export const WAIT_TIMER_LIMIT = 4;

const MAX_DURATION_MS = 30 * 24 * 60 * 60 * 1000; // 30 days sanity ceiling

function positiveMs(value) {
  const num = Number(value);
  if (!Number.isFinite(num) || num <= 0 || num > MAX_DURATION_MS) return undefined;
  return Math.round(num);
}

export function computeDueAt(startedAt, durationMs) {
  const startIso = dateStamp(startedAt);
  const ms = positiveMs(durationMs);
  if (!startIso || ms === undefined) return undefined;
  const startMs = Date.parse(startIso);
  if (!Number.isFinite(startMs)) return undefined;
  return new Date(startMs + ms).toISOString();
}

export function normalizeWaitTimer(raw) {
  if (!raw || typeof raw !== "object") return undefined;
  const id = words(raw.id, 115);
  const kind = WAIT_TIMER_KINDS.has(raw.kind) ? raw.kind : undefined;
  const source = words(raw.source, 48);
  const startedAt = dateStamp(raw.startedAt);
  if (!id || !kind || !source || !startedAt) return undefined;

  const state = WAIT_TIMER_STATES.has(raw.state) ? raw.state : "active";
  const durationMs = positiveMs(raw.durationMs);
  const explicitDue = dateStamp(raw.dueAt);
  const dueAt = explicitDue ?? (durationMs !== undefined ? computeDueAt(startedAt, durationMs) : undefined);
  const label = words(raw.label, 72) ?? defaultWaitTimerLabel(kind);
  const condition = words(raw.condition, 48);
  const cronExpression = kind === "cron" ? words(raw.cronExpression, 48) : undefined;
  const cancellable = typeof raw.cancellable === "boolean" ? raw.cancellable : undefined;

  return {
    id,
    kind,
    source,
    label,
    startedAt,
    ...(durationMs !== undefined ? { durationMs } : {}),
    ...(dueAt ? { dueAt } : {}),
    ...(cancellable !== undefined ? { cancellable } : {}),
    ...(condition ? { condition } : {}),
    ...(cronExpression ? { cronExpression } : {}),
    state,
  };
}

export function defaultWaitTimerLabel(kind) {
  switch (kind) {
    case "sleep":
      return "休眠等待";
    case "wait_agent":
      return "等待子代理返回";
    case "wait_command":
      return "等待命令完成";
    case "cron":
      return "周期调度";
    default:
      return "定时唤醒";
  }
}

export function normalizeWaitTimers(list, { onlyActive = true, limit = WAIT_TIMER_LIMIT } = {}) {
  if (!Array.isArray(list) || !list.length) return [];
  const cap = Number.isSafeInteger(limit) && limit > 0 ? Math.min(limit, 8) : WAIT_TIMER_LIMIT;
  const byId = new Map();
  for (const item of list) {
    const normalized = normalizeWaitTimer(item);
    if (!normalized) continue;
    if (onlyActive && normalized.state !== "active") continue;
    byId.set(normalized.id, normalized);
  }
  const items = [...byId.values()];
  // Prefer fixed/imminent dueAt timers first, then newest startedAt.
  items.sort((a, b) => {
    const aDue = a.dueAt ? Date.parse(a.dueAt) : Number.POSITIVE_INFINITY;
    const bDue = b.dueAt ? Date.parse(b.dueAt) : Number.POSITIVE_INFINITY;
    if (aDue !== bDue) return aDue - bDue;
    return Date.parse(b.startedAt) - Date.parse(a.startedAt);
  });
  return items.slice(0, cap);
}

export function primaryWaitTimer(timers) {
  if (!Array.isArray(timers) || !timers.length) return undefined;
  return timers.find(item => item?.state === "active" && item.dueAt)
    ?? timers.find(item => item?.state === "active");
}
