import { transaction } from "./transaction.mjs";
import { DatabaseSync } from "node:sqlite";
import { HttpError } from "../shared/common.mjs";
import { splitSessionKey } from "../contracts/session-key.mjs";

export function sessionProjectOverrides(file, peers) {
  const db = new DatabaseSync(file);
  db.exec(`PRAGMA journal_mode=WAL;
    PRAGMA busy_timeout=2000;
    CREATE TABLE IF NOT EXISTS overrides (session TEXT PRIMARY KEY, project TEXT, name TEXT);
    CREATE TABLE IF NOT EXISTS local_projects (
      id TEXT PRIMARY KEY, name TEXT NOT NULL, workspace TEXT NOT NULL UNIQUE,
      coordinator TEXT, archived INTEGER NOT NULL DEFAULT 0);
    CREATE TABLE IF NOT EXISTS operations (revision INTEGER PRIMARY KEY, operation TEXT UNIQUE,
      session TEXT NOT NULL, action TEXT NOT NULL, project TEXT, receipt TEXT);
    CREATE INDEX IF NOT EXISTS operations_session ON operations(session);`);
  const put = db.prepare("INSERT OR REPLACE INTO overrides VALUES (?,?,?)");
  const drop = db.prepare("DELETE FROM overrides WHERE session=?");
  const get = db.prepare("SELECT * FROM operations WHERE operation=?");
  const insert = db.prepare("INSERT INTO operations(operation, session, action, project) VALUES (?,?,?,?)");
  const save = db.prepare("UPDATE operations SET receipt=? WHERE operation=?");
  const all = db.prepare(`SELECT version.revision, o.session, o.project, o.name
    FROM (SELECT COALESCE(MAX(revision),0) AS revision FROM operations) version
    LEFT JOIN overrides o ON 1 ORDER BY o.session`);
  const migrate = db.prepare(`INSERT OR IGNORE INTO overrides SELECT ?,?,?
    WHERE NOT EXISTS (SELECT 1 FROM operations WHERE session=?)`);
  transaction(db, () => {
    for (const [key, project] of Object.entries(peers ?? {})) {
      const parsed = splitSessionKey(key, { ignorePlatformCase: true });
      if (!parsed) continue;
      const session = parsed.platform + ":" + parsed.id;
      migrate.run(session, project.id, project.name, session);
    }
  });

  function replay(session, { operationId, action, projectId }) {
    const row = get.get(operationId);
    if (!row) return;
    if (row.session !== session || row.action !== action || row.project !== (projectId ?? null)) {
      throw new HttpError(409, "OP_CONFLICT", "此操作编号已用于其他归类决定");
    }
    return { ...JSON.parse(row.receipt), replayed: true };
  }

  const projects = db.prepare("SELECT id,name,workspace,coordinator,archived FROM local_projects ORDER BY rowid");
  return {
    replay,
    localProjects: () => projects.all(),
    registerLocal({id,name,workspace,coordinator}) {
      db.prepare(`INSERT INTO local_projects(id,name,workspace,coordinator) VALUES (?,?,?,?)
        ON CONFLICT(id) DO UPDATE SET name=excluded.name,workspace=excluded.workspace,
        coordinator=coalesce(excluded.coordinator,local_projects.coordinator),archived=0`)
        .run(id,name,workspace,coordinator ?? null);
    },
    archiveLocal(id) {
      if (!db.prepare("UPDATE local_projects SET archived=1 WHERE id=?").run(id).changes)
        throw Error("Unknown local project");
    },
    snapshot() {
      const rows = all.all();
      return { revision: rows[0].revision, manual: new Map(rows.filter(row => row.session !== null).map(row =>
        [row.session, { id: row.project, name: row.name }])) };
    },
    commit(session, input, name, receipt) {
      return transaction(db, () => {
        const prior = replay(session, input);
        if (prior) return prior;
        const { operationId, action, projectId = null } = input;
        insert.run(operationId, session, action, projectId);
        if (action === "auto") drop.run(session);
        else put.run(session, projectId, name ?? null);
        const result = { operationId, ...receipt() };
        save.run(JSON.stringify(result), operationId);
        return result;
      });
    },
    close() { db.close(); },
  };
}
