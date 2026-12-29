// Platform-agnostic compaction read model for runProgress.compaction (ISS-553 B0).
// Honest capability degradation (P-261): never fabricate afterTokens, percentages,
// or fake 0..100% progress; omit unmeasured numeric metrics instead of filling 0.
import { dateStamp, words } from "../shared/text-and-date.mjs";

export const COMPACTION_STATES = new Set(["active", "completed", "failed"]);
export const COMPACTION_TRIGGERS = new Set(["manual", "auto", "unknown"]);
export const COMPACTION_RECENT_WINDOW_MS = 15_000;
export const COMPACTION_MAX_BYTES = 384;

function nonNegativeInt(value) {
  if (value === null || value === undefined || value === "") return undefined;
  const num = Number(value);
  if (!Number.isSafeInteger(num) || num < 0) return undefined;
  return num;
}

function positiveInt(value) {
  const num = nonNegativeInt(value);
  return num !== undefined && num > 0 ? num : undefined;
}

function percentValue(value) {
  if (value === null || value === undefined || value === "") return undefined;
  const num = Number(value);
  if (!Number.isFinite(num) || num < 0 || num > 100) return undefined;
  return Math.round(num * 10) / 10;
}

export function computeCompactionPercent(tokens, windowTokens) {
  const tok = nonNegativeInt(tokens);
  const win = positiveInt(windowTokens);
  if (tok === undefined || win === undefined) return undefined;
  return Math.min(100, Math.round((tok / win) * 1000) / 10);
}

export function normalizeCompaction(raw) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return undefined;
  const state = COMPACTION_STATES.has(raw.state) ? raw.state : undefined;
  if (!state) return undefined;

  const trigger = COMPACTION_TRIGGERS.has(raw.trigger) ? raw.trigger : "unknown";
  const eventId = words(raw.eventId, 72);
  const source = words(raw.source, 48);
  const startedAt = dateStamp(raw.startedAt);
  const completedAt = state === "active" ? undefined : dateStamp(raw.completedAt);
  const durationMs = state === "active" ? undefined : nonNegativeInt(raw.durationMs);
  const beforeTokens = positiveInt(raw.beforeTokens);
  const afterTokens = state === "active" ? undefined : nonNegativeInt(raw.afterTokens);
  const windowTokens = positiveInt(raw.windowTokens);
  const beforePercent = percentValue(raw.beforePercent) ?? computeCompactionPercent(beforeTokens, windowTokens);
  const afterPercent = state === "active"
    ? undefined
    : (percentValue(raw.afterPercent) ?? computeCompactionPercent(afterTokens, windowTokens));
  const compactionCount = positiveInt(raw.compactionCount);

  const normalized = {
    state,
    trigger,
    ...(eventId ? { eventId } : {}),
    ...(source ? { source } : {}),
    ...(startedAt ? { startedAt } : {}),
    ...(completedAt ? { completedAt } : {}),
    ...(durationMs !== undefined ? { durationMs } : {}),
    ...(beforeTokens !== undefined ? { beforeTokens } : {}),
    ...(afterTokens !== undefined ? { afterTokens } : {}),
    ...(windowTokens !== undefined ? { windowTokens } : {}),
    ...(beforePercent !== undefined ? { beforePercent } : {}),
    ...(afterPercent !== undefined ? { afterPercent } : {}),
    ...(compactionCount !== undefined ? { compactionCount } : {}),
  };
  return fitCompactionBudget(normalized, COMPACTION_MAX_BYTES);
}

const OPTIONAL_TRIM_ORDER = [
  "source",
  "durationMs",
  "windowTokens",
  "compactionCount",
  "beforeTokens",
  "afterTokens",
];

export function trimCompactionOptionalFields(compaction) {
  if (!compaction || typeof compaction !== "object") return undefined;
  const copy = { ...compaction };
  let removed = false;
  for (const key of OPTIONAL_TRIM_ORDER) {
    if (Object.hasOwn(copy, key)) {
      delete copy[key];
      removed = true;
    }
  }
  return removed ? copy : undefined;
}

export function fitCompactionBudget(compaction, maxBytes = COMPACTION_MAX_BYTES) {
  if (!compaction || typeof compaction !== "object") return undefined;
  const copy = { ...compaction };
  for (const key of OPTIONAL_TRIM_ORDER) {
    if (Buffer.byteLength(JSON.stringify(copy)) <= maxBytes) return copy;
    delete copy[key];
  }
  return Buffer.byteLength(JSON.stringify(copy)) <= maxBytes ? copy : undefined;
}

function codexTurnPlaceholderPrefix(eventId) {
  if (typeof eventId !== "string" || !eventId.startsWith("cx-cp-") || !eventId.endsWith("-thread")) return undefined;
  const prefix = eventId.slice(0, -"thread".length);
  return prefix.length > "cx-cp-".length ? prefix : undefined;
}

function sameCompactionEventId(left, right) {
  if (!left || !right) return false;
  if (left === right) return true;
  const leftPrefix = codexTurnPlaceholderPrefix(left);
  if (leftPrefix && right.startsWith(leftPrefix)) return true;
  const rightPrefix = codexTurnPlaceholderPrefix(right);
  return Boolean(rightPrefix && left.startsWith(rightPrefix));
}

export function mergeCompaction(...sources) {
  let event;
  for (const raw of sources) {
    const next = normalizeCompaction(raw);
    if (!next) continue;
    if (!event) event = next;
    else if (sameCompactionEventId(event.eventId, next.eventId)) {
      const terminal = event.state === "active" && next.state !== "active";
      const merged = terminal ? { ...event, ...next } : { ...next, ...event };
      if (codexTurnPlaceholderPrefix(merged.eventId)) {
        const concrete = codexTurnPlaceholderPrefix(event.eventId) ? next.eventId : event.eventId;
        if (concrete && !codexTurnPlaceholderPrefix(concrete)) merged.eventId = concrete;
      }
      if (merged.trigger === "unknown") merged.trigger = terminal ? event.trigger : next.trigger;
      event = merged;
    }
  }
  return normalizeCompaction(event);
}

export function isCompactionWithinWindow(compaction, nowMs = Date.now(), windowMs = COMPACTION_RECENT_WINDOW_MS) {
  if (!compaction || typeof compaction !== "object") return false;
  if (compaction.state === "active") return true;
  const stamp = compaction.completedAt ?? compaction.startedAt;
  const atMs = stamp ? Date.parse(stamp) : Number.NaN;
  if (!Number.isFinite(atMs)) return false;
  const age = nowMs - atMs;
  return age >= -5_000 && age < windowMs;
}

export function compactionHeadline(compaction) {
  if (!compaction || compaction.state !== "active") return undefined;
  return compaction.trigger === "auto" ? "正在自动压缩上下文" : "正在压缩上下文";
}
