import { DatabaseSync } from "node:sqlite";
import { join } from "node:path";

// The rollout timestamps the usage receipt. The transport log timestamps the
// send and names the output item. Read only these facts from the native log.
export function requestTiming(config) {
  let logs, starts, output, version, cache, known, save, list, retryAt = 0;
  const pending = new Map();
  let revision = 0;
  function openLogs() {
    if (logs || Date.now() < retryAt) return;
    try {
      logs = new DatabaseSync(join(config.codexHome, "logs_2.sqlite"), { readOnly: true });
      const window = " FROM logs WHERE thread_id=? AND (ts,ts_nanos)>(?,?) AND (ts,ts_nanos)<=(?,?) AND instr(feedback_log_body,?)>0 ";
      starts = logs.prepare(`SELECT ts,ts_nanos,process_uuid,
        instr(feedback_log_body,':stream_request:model_client.stream_responses_websocket{')>0
        AND instr(feedback_log_body,'websocket.warmup=false')>0 AS supported
        ${window} AND target='feedback_tags' AND instr(feedback_log_body,' endpoint="/responses"')>0
        AND instr(feedback_log_body,'websocket.warmup=true')=0 ORDER BY ts,ts_nanos LIMIT 2`);
      output = logs.prepare(`SELECT ts,ts_nanos ${window} AND target='codex_core::stream_events_utils'
        AND process_uuid=? AND instr(feedback_log_body,'Output item item_type=')>0
        AND instr(feedback_log_body,?)>0 ORDER BY ts,ts_nanos LIMIT 1`);
      version = logs.prepare("PRAGMA data_version");
    } catch {
      logs?.close(); logs = undefined; retryAt = Date.now() + 2000;
    }
  }
  function openCache() {
    if (known) return;
    cache ??= new DatabaseSync(join(config.stateDir, "codex-request-timing.sqlite"));
    cache.exec(`PRAGMA busy_timeout=200; PRAGMA journal_mode=WAL;
      CREATE TABLE IF NOT EXISTS timings(thread TEXT, response TEXT, turn TEXT, item TEXT,
        receipt_ms INTEGER, duration_ms INTEGER, PRIMARY KEY(thread,response))`);
    known = cache.prepare("SELECT duration_ms FROM timings WHERE thread=? AND response=? AND turn=? AND item=? AND receipt_ms=?");
    save = cache.prepare("INSERT OR REPLACE INTO timings VALUES(?,?,?,?,?,?)");
    list = cache.prepare("SELECT response,turn,item,receipt_ms,duration_ms FROM timings WHERE thread=?");
  }
  function milliseconds(row) { return row.ts * 1000 + row.ts_nanos / 1e6; }
  function measure(thread, step, window) {
    if (!window || !step.turn || !step.stepId) return;
    const end = Date.parse(step.createdAt), after = Date.parse(window.after);
    if (!Number.isFinite(after) || !Number.isFinite(end) || end <= after) return;
    const identity = [thread, step.stepId, step.turn, window.item, end];
    try {
      openCache();
      const existing = known.get(...identity);
      if (existing) return existing.duration_ms;
      openLogs();
      if (!logs) return;
      const bindings = [thread, Math.floor(after / 1000), (after % 1000) * 1e6,
        Math.floor(end / 1000), (end % 1000) * 1e6, ":try_run_sampling_request{turn_id=" + step.turn + " "];
      const candidates = starts.all(...bindings);
      if (candidates.length !== 1 || !candidates[0].supported) return;
      const start = milliseconds(candidates[0]);
      const item = output.get(...bindings, candidates[0].process_uuid, 'item_id="' + window.item + '"');
      if (!item || milliseconds(item) < start) return;
      const duration = Math.round(end - start);
      save.run(...identity, duration);
      return duration;
    } catch { return undefined; }
  }
  return {
    read(thread, step, window, trackMissing = false) {
      const ms = measure(thread, step, window);
      if (ms === undefined && trackMissing && window) {
        const group = pending.get(thread) ?? { rows: new Map(), next: 0 };
        group.rows.set(step.stepId, { step, window });
        if (group.rows.size > 200) group.rows.delete(group.rows.keys().next().value);
        pending.delete(thread);
        pending.set(thread, group);
        if (pending.size > 24) pending.delete(pending.keys().next().value);
      }
      return ms;
    },
    refresh(threads) {
      // Only a newly provable measurement invalidates the phone's projections.
      // Other Codex chats write the shared log continuously.
      for (const thread of threads) {
        const group = pending.get(thread);
        if (!group || Date.now() < group.next) continue;
        group.next = Date.now() + 2000;
        openLogs();
        try {
          if (!logs) continue;
          const stamp = version.get().data_version;
          if (stamp === group.version) continue;
          group.version = stamp;
          for (const [id, { step, window }] of group.rows) {
            if (measure(thread, step, window) !== undefined) {
              group.rows.delete(id);
              revision++;
            }
          }
          if (!group.rows.size) pending.delete(thread);
        } catch { /* Next read can retry a busy native database. */ }
      }
      return revision;
    },
    forThread(thread) {
      try {
        openCache();
        return new Map(list.all(thread).map(row => [row.response, row]));
      } catch { return new Map(); }
    },
    close() { logs?.close(); cache?.close(); },
  };
}
