import { DatabaseSync } from "node:sqlite";
import { randomBytes, randomUUID } from "node:crypto";
import { join } from "node:path";

// This table owns only the mapping from peer operations to gateway IDs.
// Delivery, retries, file contents and history remain in their existing stores.
export function collaborationStore(stateDir) {
  let db;
  function sql(text) {
    if (!db) {
      db=new DatabaseSync(join(stateDir,"collaboration.sqlite"));
      db.exec(`
        CREATE TABLE IF NOT EXISTS grants(source TEXT PRIMARY KEY, token TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS transfers(
          source TEXT, session TEXT, kind TEXT, external TEXT, id TEXT UNIQUE, attachment TEXT, cursor TEXT,
          PRIMARY KEY(source,session,kind,external));
      `);
    }
    return db.prepare(text);
  }
  function token(source) {
    return sql("SELECT token FROM grants WHERE source=?").get(source)?.token;
  }
  return {
    grant(source) {
      sql("INSERT OR IGNORE INTO grants VALUES(?,?)").run(source,randomBytes(32).toString("hex"));
      return token(source);
    },
    token,
    revoke(source) { sql("DELETE FROM grants WHERE source=?").run(source); },
    transfer(source,session,kind,external,create) {
      const params=[source,session,kind,external];
      if (create) sql("INSERT OR IGNORE INTO transfers(source,session,kind,external,id) VALUES(?,?,?,?,?)")
        .run(...params,randomUUID());
      return sql("SELECT id,cursor FROM transfers WHERE source=? AND session=? AND kind=? AND external=?").get(...params);
    },
    attach(id,file) { sql("UPDATE transfers SET attachment=? WHERE id=?").run(file,id); },
    owns(source,session,file) {
      return !!sql("SELECT 1 FROM transfers WHERE source=? AND session=? AND kind='upload' AND attachment=?").get(source,session,file);
    },
    cursor(id,value) { sql("UPDATE transfers SET cursor=? WHERE id=?").run(value ? JSON.stringify(value) : null,id); },
    close() { db?.close(); },
  };
}
