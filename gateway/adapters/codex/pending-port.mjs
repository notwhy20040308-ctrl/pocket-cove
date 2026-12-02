import { fingerprint } from "../../contracts/pending-interactions.mjs";

export function codexPendingPort({ desktop, primary, worker, instance }) {
  if (!desktop && !primary && !worker) return;
  const availableDesktop = async (options) => (await desktop?.lifecycleCapabilities(false, options))?.canAnswerPending === true;
  const managedFor = b => instance && b.sessionId?.startsWith("codex:" + instance + "-") ? worker : primary;
  const source = binding => binding.lane === "desktop" ? desktop?.pending : managedFor(binding);
  return {
    scope: "native_callbacks",
    async capabilities(options) {
      const enabled = Boolean(primary || worker || await availableDesktop(options));
      return { schemaVersion: 1, approval: { observe: enabled, answer: enabled }, question: { observe: enabled, answer: enabled } };
    },
    async observePending(known) {
      const ports = [primary, worker].filter(Boolean);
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
      return { rows: results.flatMap(r => r.rows), availability: results.some(r => r.availability === "available") ? "available" : "unavailable" };
    },
    readPending: async binding => source(binding)?.readPending(binding),
    expectedHash: (_, answer) => fingerprint(answer),
    async answerPending(current, answer, operationId) {
      const result = await source(current.binding)?.answer(current.binding, current.nativeRevision, answer, operationId);
      if (!result?.acceptedHash) throw Object.assign(new Error("原生待办已变化"), { code: "PENDING_NATIVE_CHANGED" });
      return result.acceptedHash;
    },
  };
}
