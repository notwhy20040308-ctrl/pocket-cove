import { DatabaseSync } from "node:sqlite";
import { finite, count, tokens } from "../../application/telemetry-metrics.mjs";

const outputDeltas = new Set(["item/agentMessage/delta", "item/reasoning/textDelta", "item/reasoning/summaryTextDelta"]);

// Start and first delta must be seen on the same uninterrupted subscription.
export function liveTelemetry(file, rpc, now = () => performance.now()) {
  const active = new Map();
  const db = new DatabaseSync(file);
  db.exec("PRAGMA journal_mode=WAL; PRAGMA busy_timeout=1000; CREATE TABLE IF NOT EXISTS timing(thread TEXT, turn TEXT, facts TEXT, PRIMARY KEY(thread,turn))");
  const lookup = db.prepare("SELECT facts FROM timing WHERE thread=? AND turn=?");
  const insert = db.prepare("INSERT OR IGNORE INTO timing VALUES(?,?,?)");
  const dataVersion = db.prepare("PRAGMA data_version");
  let revision = 0;
  const unsubscribe = rpc.subscribe((method, params) => {
    if (method === "disconnect") { active.clear(); revision++; return; }
    const thread = params.threadId;
    const turn = params.turnId ?? params.turn?.id;
    if (typeof thread !== "string" || typeof turn !== "string") return;
    let current = active.get(thread);
    if (method === "turn/started") {
      if (current?.turn !== turn) active.set(thread, { turn, start: now() });
      return;
    }
    if (current?.turn !== turn) return;
    if (outputDeltas.has(method) && typeof params.delta === "string" && params.delta.length) {
      if (current.ttftMs === undefined) {
        current.ttftMs = Math.round(now() - current.start);
        revision++;
      }
    } else if (method === "thread/tokenUsage/updated") {
      const usage = params.tokenUsage?.last;
      if (!usage) return;
      current.usage = { ...tokens(usage.inputTokens, usage.cachedInputTokens, "includes_cache_read"),
        outputTokens: count(usage.outputTokens), thinkingTokens: count(usage.reasoningOutputTokens) };
      revision++;
    } else if (method === "turn/completed") {
      active.delete(thread);
      const facts = { durationMs: finite(params.turn.durationMs) ?? Math.round(now() - current.start),
        ttftMs: current.ttftMs, usage: current.usage,
        status: ({ completed: "done", failed: "error", interrupted: "interrupted" })[params.turn.status] };
      if (facts.status) {
        try { insert.run(thread, turn, JSON.stringify(facts)); }
        catch (error) { process.emitWarning("Codex timing cache: " + error.message); }
      }
      revision++;
    }
  });
  return {
    get revision() { return revision + ":" + dataVersion.get().data_version; },
    read(thread, turn) {
      if (!turn) return;
      const current = active.get(thread);
      if (current?.turn === turn) return { ttftMs: current.ttftMs, usage: current.usage, status: "running" };
      const row = lookup.get(thread, turn);
      return row && JSON.parse(row.facts);
    },
    close() { unsubscribe(); active.clear(); db.close(); },
  };
}
