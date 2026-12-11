import { DatabaseSync } from "node:sqlite";
import { validRuntimeOperationId } from "../contracts/operation-key.mjs";
import { HttpError } from "../shared/common.mjs";

export function sessionPins(file) {
  const db = new DatabaseSync(file);
  db.exec(`PRAGMA busy_timeout=2000;
    PRAGMA journal_mode=WAL;
    CREATE TABLE IF NOT EXISTS pins (session TEXT PRIMARY KEY, pinned INTEGER NOT NULL, at TEXT);
    CREATE TABLE IF NOT EXISTS receipts (operation TEXT PRIMARY KEY, session TEXT NOT NULL, pinned INTEGER NOT NULL, at TEXT);
    CREATE TABLE IF NOT EXISTS native_pin_receipts (operation TEXT PRIMARY KEY);`);
  const receipt = db.prepare(`SELECT session,pinned,at,
    EXISTS(SELECT 1 FROM native_pin_receipts WHERE operation=receipts.operation) AS native
    FROM receipts WHERE operation=?`);
  const select = db.prepare("SELECT pinned,at FROM pins WHERE session=?");
  const write = db.prepare("INSERT OR REPLACE INTO pins VALUES (?,?,?)");
  const record = db.prepare("INSERT INTO receipts VALUES (?,?,?,?)");
  const markNative = db.prepare("INSERT INTO native_pin_receipts VALUES (?)");
  const projection = row => ({ pinned: Boolean(row.pinned), pinnedAt: row.at, pinSource: row.native ? "native" : "mobile" });
  function replay(session, { pinned, operationId }) {
    if (typeof pinned !== "boolean" || !validRuntimeOperationId(operationId)) {
      throw new HttpError(400, "INVALID_PIN", "请提交置顶状态和操作编号");
    }
    const prior = receipt.get(operationId);
    if (!prior) return;
    if (prior.session !== session || Boolean(prior.pinned) !== pinned) {
      throw new HttpError(409, "OP_CONFLICT", "此操作编号已用于其他置顶决定");
    }
    return { sessionId: session, operationId, ...projection(prior), replayed: true };
  }
  return {
    replay,
    snapshot() {
      return new Map(db.prepare("SELECT * FROM pins").all().map(row => [row.session, projection(row)]));
    },
    commit(session, input, source = "mobile") {
      db.exec("BEGIN IMMEDIATE");
      try {
        let result = replay(session, input);
        if (!result) {
          const { pinned, operationId } = input;
          const native = source === "native";
          const at = pinned && !native ? select.get(session)?.at ?? new Date().toISOString() : null;
          if (native) markNative.run(operationId);
          else write.run(session, Number(pinned), at);
          record.run(operationId, session, Number(pinned), at);
          result = { sessionId: session, operationId, ...projection({ pinned, at, native }), replayed: false };
        }
        db.exec("COMMIT");
        return result;
      } catch (error) { db.exec("ROLLBACK"); throw error; }
    },
    close() { db.close(); },
  };
}
