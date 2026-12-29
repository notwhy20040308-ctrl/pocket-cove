import { normalizeWaitTimer } from "../../contracts/wait-timers.mjs";

export function sleepMs(args) {
  return Number(args.duration_ms ?? (args.duration_seconds ?? args.seconds) * 1000);
}

export function codexWaitTimer(method, args, id, startedAt, label) {
  let kind, condition, durationMs;
  if (method === "sleep") {
    kind = "sleep";
    condition = "input";
    durationMs = sleepMs(args);
  } else if (["wait_agent", "wait_agents", "wait_threads"].includes(method)) {
    kind = "wait_agent";
    condition = "subagent";
    durationMs = Number(args.timeout_ms);
  } else if (method === "wait") {
    kind = "wait_command";
    condition = "command";
    durationMs = Number(args.yield_time_ms);
  } else return;
  if (kind !== "sleep" && durationMs < 5000) return;
  const timer = normalizeWaitTimer({ id, startedAt, kind, condition, durationMs, cancellable: true,
    source: "codex." + (kind === "wait_command" ? "wait" : kind), label: kind === "sleep" ? label : undefined });
  return timer?.dueAt ? timer : undefined;
}
