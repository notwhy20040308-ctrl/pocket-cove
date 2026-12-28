import { DatabaseSync } from "node:sqlite";
import { HttpError, updateGatewayConfig } from "../../shared/common.mjs";
import { validOperationId } from "../../storage/operations.mjs";

export function codexStop(file, sessions = [], configFile) {
  if (!sessions?.length && !configFile) return;
  if (!Array.isArray(sessions) || !sessions.every(validOperationId)) {
    throw new Error("Register exact Codex sessions for Stop delivery");
  }
  const enrolled = new Set(sessions);
  const has = (id) => enrolled.has(id) || (Boolean(configFile) && validOperationId(id));
  const db = new DatabaseSync(file);
  db.exec(`PRAGMA journal_mode=WAL; PRAGMA synchronous=FULL;
    CREATE TABLE IF NOT EXISTS offer (operation TEXT PRIMARY KEY, session TEXT NOT NULL,
      turn TEXT NOT NULL, reference TEXT NOT NULL, text TEXT, claimed INTEGER, created INTEGER NOT NULL);
    CREATE INDEX IF NOT EXISTS offer_target ON offer(session,turn,created) WHERE claimed IS NULL`);
  const insert = db.prepare("INSERT INTO offer(operation,session,turn,reference,text,created) VALUES(?,?,?,?,?,?)");
  const peek = db.prepare("SELECT turn, claimed FROM offer WHERE operation=?");
  const expire = db.prepare("DELETE FROM offer WHERE created<?");
  const take = db.prepare(`UPDATE offer SET claimed=? WHERE rowid=(SELECT rowid FROM offer
    WHERE session=? AND turn=? AND claimed IS NULL AND created>=? ORDER BY created,rowid LIMIT 1)
    RETURNING reference,text,operation`);
  const scrub = db.prepare("UPDATE offer SET text=NULL WHERE operation=?");
  const ttl = 24 * 60 * 60 * 1000;
  return {
    has,
    registered: (id) => enrolled.has(id),
    offer(id, turn, text, operation, reference) {
      if (!has(id) || !validOperationId(turn) || !/^P-[0-9A-Z]+$/.test(reference)) {
        throw Object.assign(new HttpError(409, "STEER_UNAVAILABLE", "需要登记原桌面会话"), { deliveryRejected: true });
      }
      if (!enrolled.has(id)) {
        updateGatewayConfig(configFile, (value) => {
          const existing = value.codexStopSessions ?? [];
          if (existing.includes(id)) return false;
          value.codexStopSessions = [...existing, id];
          return true;
        });
        enrolled.add(id);
      }
      const at = Date.now();
      expire.run(at - ttl);
      insert.run(operation, id, turn, reference, text, at);
      return { deferred: true };
    },
    claim(id, turn) {
      if (!enrolled.has(id) || !validOperationId(turn)) return;
      const at = Date.now();
      db.exec("BEGIN IMMEDIATE");
      try {
        const found = take.get(at, id, turn, at - ttl);
        if (found) scrub.run(found.operation);
        db.exec("COMMIT");
        if (found) return `【AgentPocket ${found.reference}】\n${found.text}`;
      } catch (error) {
        db.exec("ROLLBACK");
        throw error;
      }
    },
    resolve: (operation) => peek.get(operation),
    close: () => db.close(),
  };
}
