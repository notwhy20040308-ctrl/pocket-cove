import { message } from "../../shared/common.mjs";
import { existsSync } from "node:fs";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";

// Compact transcripts can remain truncated across disconnects and gateway restarts.
export function antigravityReplyRepairs(stateDir) {
  const file = stateDir && join(stateDir, "antigravity-reply-repairs.sqlite");
  let db, select, selectSession, selectLatest, selectLatestUnexported, upsert, exported, prune, deleteFrom;
  let closed = false;
  let reported = false;
  const fallback = new Map();
  const key = (sessionId, messageId) => sessionId + ':' + messageId;
  function ready(create = false) {
    if (closed || !file) return false;
    if (db) return true;
    if (!create && !existsSync(file)) return false;
    const opened = new DatabaseSync(file);
    try {
      opened.exec("CREATE TABLE IF NOT EXISTS replies (session_id TEXT, message_id TEXT, text TEXT NOT NULL, step_index INTEGER NOT NULL, created_at TEXT NOT NULL, exported_at INTEGER, PRIMARY KEY (session_id, message_id)) WITHOUT ROWID");
      if (!opened.prepare("PRAGMA table_info(replies)").all().some(row => row.name === "phase")) {
        opened.exec("ALTER TABLE replies ADD COLUMN phase TEXT");
      }
      select = opened.prepare("SELECT text FROM replies WHERE session_id = ? AND message_id = ?");
      selectSession = opened.prepare("SELECT 1 FROM replies WHERE session_id = ? LIMIT 1");
      selectLatest = opened.prepare("SELECT message_id, text, created_at, phase FROM replies WHERE session_id = ? AND step_index > ? AND step_index < ? ORDER BY step_index DESC LIMIT 51");
      selectLatestUnexported = opened.prepare("SELECT message_id, text, created_at, phase FROM replies WHERE session_id = ? AND step_index > ? AND step_index < ? AND exported_at IS NULL ORDER BY step_index DESC LIMIT 51");
      upsert = opened.prepare("INSERT INTO replies (session_id, message_id, text, step_index, created_at, phase) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (session_id, message_id) DO UPDATE SET text = excluded.text, created_at = excluded.created_at, phase = excluded.phase, exported_at = CASE WHEN excluded.created_at > replies.created_at THEN NULL ELSE replies.exported_at END WHERE replies.exported_at IS NULL OR excluded.created_at > replies.created_at");
      exported = opened.prepare("UPDATE replies SET text = ?, phase = ?, exported_at = COALESCE(exported_at, ?) WHERE session_id = ? AND message_id = ?");
      prune = opened.prepare("DELETE FROM replies WHERE session_id = ? AND exported_at < ?");
      deleteFrom = opened.prepare("DELETE FROM replies WHERE session_id = ? AND step_index >= ?");
      db = opened;
      return true;
    } catch (error) {
      opened.close();
      throw error;
    }
  }
  function report(error) {
    if (reported) return;
    reported = true;
    console.warn("[antigravity] reply repairs unavailable", error.code ?? error.name);
  }
  return {
    remember(sessionId, replies) {
      if (!replies.length) return;
      try {
        if (!ready(true)) return;
        db.exec("BEGIN");
        try {
          for (const { id, text, createdAt, meta } of replies) upsert.run(sessionId, id, text, Number(id.slice(3)), createdAt, meta?.phase ?? null);
          // Keep exported rows across readers still paging with an older byte cursor.
          prune.run(sessionId, Date.now() - 24 * 60 * 60 * 1000);
          db.exec("COMMIT");
        } catch (error) {
          db.exec("ROLLBACK");
          throw error;
        }
        for (const { id } of replies) fallback.delete(key(sessionId, id));
      } catch (error) {
        report(error);
        for (const reply of replies) fallback.set(key(sessionId, reply.id), reply);
        while (fallback.size > 128) fallback.delete(fallback.keys().next().value);
      }
    },
    has(sessionId) {
      if ([...fallback.keys()].some(entry => entry.startsWith(sessionId + ":"))) return true;
      try {
        return Boolean(ready() && selectSession.get(sessionId));
      } catch (error) { report(error); return false; }
    },
    read(sessionId, messageId) {
      const saved = fallback.get(key(sessionId, messageId));
      if (saved !== undefined) return saved.text;
      try {
        if (ready()) return select.get(sessionId, messageId)?.text;
      } catch (error) { report(error); }
    },
    unexported(sessionId, messageId) {
      const saved = fallback.get(key(sessionId, messageId));
      if (saved || !ready()) return saved;
      const row = db.prepare("SELECT text,created_at,phase FROM replies WHERE session_id=? AND message_id=? AND exported_at IS NULL")
        .get(sessionId, messageId);
      return row && message(messageId, "assistant", row.text, row.created_at, "final", row.phase ? { phase: row.phase } : undefined);
    },
    latest(sessionId, afterStep, beforeStep = Number.MAX_SAFE_INTEGER) {
      const replies = new Map();
      const stmt = beforeStep === Number.MAX_SAFE_INTEGER ? selectLatestUnexported : selectLatest;
      try {
        if (ready()) for (const row of stmt.all(sessionId, afterStep, beforeStep)) {
          replies.set(row.message_id, message(row.message_id, "assistant", row.text, row.created_at, "final", row.phase ? { phase: row.phase } : undefined));
        }
      } catch (error) { report(error); }
      for (const [ref, reply] of fallback) {
        const step = Number(reply.id.slice(3));
        if (ref.startsWith(sessionId + ":") && step > afterStep && step < beforeStep) replies.set(reply.id, reply);
      }
      return [...replies.values()].sort((a, b) => Number(a.id.slice(3)) - Number(b.id.slice(3))).slice(-51);
    },
    truncateFrom(sessionId, minStepIndex) {
      if (!Number.isSafeInteger(minStepIndex) || minStepIndex < 0) return;
      for (const [ref, reply] of [...fallback]) {
        if (ref.startsWith(sessionId + ":") && Number(reply.id.slice(3)) >= minStepIndex) fallback.delete(ref);
      }
      try {
        if (ready()) deleteFrom.run(sessionId, minStepIndex);
      } catch (error) { report(error); }
    },
    confirmExport(sessionId, { id, text, meta }) {
      fallback.delete(key(sessionId, id));
      try {
        if (ready() && select.get(sessionId, id)) exported.run(text, meta?.phase ?? null, Date.now(), sessionId, id);
      } catch (error) { report(error); }
    },
    close() {
      closed = true;
      db?.close();
    },
  };
}
