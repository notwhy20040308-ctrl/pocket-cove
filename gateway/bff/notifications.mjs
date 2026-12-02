import { randomUUID } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import { HttpError } from "../shared/common.mjs";
import { safeDisplay } from "../application/rich-text.mjs";

const sourcePattern = /^[a-zA-Z0-9._:-]{1,128}$/;
const sessionPattern = /^[a-z][a-z0-9_-]{0,23}:[a-zA-Z0-9_.:-]{1,160}$/;

export function taskNotifications(file) {
  const db = new DatabaseSync(file);
  db.exec(`
    PRAGMA journal_mode=WAL;
    PRAGMA synchronous=FULL;
    PRAGMA busy_timeout=1000;
    CREATE TABLE IF NOT EXISTS notification_feed (id INTEGER PRIMARY KEY CHECK (id=1), identity TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS task_notifications (
      sequence INTEGER PRIMARY KEY AUTOINCREMENT,
      source_id TEXT UNIQUE NOT NULL,
      title TEXT NOT NULL,
      detail TEXT NOT NULL,
      session_id TEXT,
      created_at INTEGER NOT NULL
    );
  `);
  db.prepare("INSERT OR IGNORE INTO notification_feed VALUES(1,?)").run(randomUUID());
  const { identity: feedId } = db.prepare("SELECT identity FROM notification_feed WHERE id=1").get();
  const find = db.prepare("SELECT * FROM task_notifications WHERE source_id=?");
  const insert = db.prepare(`INSERT INTO task_notifications (source_id,title,detail,session_id,created_at)
    VALUES(?,?,?,?,?) RETURNING *`);
  const trim = db.prepare("DELETE FROM task_notifications WHERE sequence <= ?");
  const page = db.prepare("SELECT * FROM task_notifications WHERE sequence>? ORDER BY sequence LIMIT 40");
  const serialize = (r) => ({ cursor: r.sequence, sourceId: r.source_id, title: safeDisplay(r.title), detail: safeDisplay(r.detail),
    ...(r.session_id ? { sessionId: r.session_id } : {}), createdAtMs: r.created_at });
  return {
    publish(input) {
      const { sourceId, sessionId = null } = input ?? {};
      const title = typeof input?.title === "string" ? input.title.trim() : "";
      const detail = typeof input?.detail === "string" ? input.detail.trim() : "";
      if (typeof sourceId !== "string" || !sourcePattern.test(sourceId) || !title || title.length > 90 ||
          detail.length > 240 || (sessionId !== null && (typeof sessionId !== "string" || !sessionPattern.test(sessionId)))) {
        throw new HttpError(422, "INVALID_NOTIFICATION", "请提交原任务编号和简短的完成结果");
      }
      db.exec("BEGIN IMMEDIATE");
      try {
        const previous = find.get(sourceId);
        if (previous && (previous.title !== title || previous.detail !== detail || previous.session_id !== sessionId)) {
          throw new HttpError(409, "NOTIFICATION_CONFLICT", "该任务编号已有一条完成通知");
        }
        const row = previous ?? insert.get(sourceId, title, detail, sessionId, Date.now());
        if (!previous) trim.run(row.sequence - 300);
        db.exec("COMMIT");
        return { replayed: Boolean(previous), notification: serialize(row) };
      } catch (error) {
        db.exec("ROLLBACK");
        throw error;
      }
    },
    list(after) {
      const notifications = page.all(after).map(serialize);
      return { feedId, notifications, nextCursor: notifications.at(-1)?.cursor ?? after };
    },
    close: () => db.close(),
  };
}
