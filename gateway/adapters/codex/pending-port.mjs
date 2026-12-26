import { fingerprint } from "../../contracts/pending-interactions.mjs";

export function codexPendingPort({ desktop, primary, worker, instance, asyncPrimary, asyncWorker }) {
  if (!desktop && !primary && !worker && !asyncPrimary) return;
  const availableDesktop = async (options) => (await desktop?.lifecycleCapabilities(false, options))?.canAnswerPending === true;
  function source(binding) {
    if (binding.lane === "desktop") return desktop?.pending;
    const managed = instance && binding.sessionId?.startsWith("codex:" + instance + "-");
    if (binding.lane === "async_rollout") return managed ? asyncWorker : asyncPrimary;
    return managed ? worker : primary;
  }
  return {
    scope: asyncPrimary ? "native_callbacks_and_recent_threads" : "native_callbacks",
    async capabilities(options) {
      const owner = await desktop?.lifecycleCapabilities(false, options);
      const enabled = Boolean(primary || worker || owner?.canAnswerPending);
      return { schemaVersion: 1, approval: { observe: enabled, answer: enabled },
        question: { observe: Boolean(asyncPrimary || enabled), answer: enabled || Boolean(asyncPrimary && owner?.initialized) } };
    },
    async observePending(known) {
      const ports = [primary, worker, asyncPrimary, asyncWorker].filter(Boolean);
      if (await availableDesktop()) ports.push(desktop.pending);
      const results = await Promise.all(ports.map(async port => {
        const bindings = known.filter(b => source(b) === port);
        if (port !== desktop?.pending) return port.observePending(bindings);
        // Keep the authenticated bridge envelope small even after a long disconnect.
        const rows = new Map();
        for (let i = 0; i < Math.max(1, bindings.length); i += 16) {
          for (const row of (await port.observePending(bindings.slice(i,i+16))).rows) rows.set(row.key,row);
        }
        return { rows: [...rows.values()], availability: "available" };
      }).map(promise => promise.catch(() => ({rows: [], availability: "unavailable"}))));
      const available = results.map(r => r.availability);
      return { rows: results.flatMap(r => r.rows), availability: available.includes("available") ? "available" :
        available.includes("stale") ? "stale" : "unavailable" };
    },
    readPending: async (binding, options) => source(binding)?.readPending(binding, options),
    expectedHash: (current, answer) => source(current.binding)?.expectedHash?.(current, answer) ?? fingerprint(answer),
    async answerPending(current, answer, operationId) {
      if (current.binding.lane === "async_rollout") return source(current.binding).answerPending(current, answer, operationId);
      const result = await source(current.binding)?.answer(current.binding, current.nativeRevision, answer, operationId);
      if (!result?.acceptedHash) throw Object.assign(new Error("原生待办已变化"), { code: "PENDING_NATIVE_CHANGED" });
      return result.acceptedHash;
    },
  };
}
