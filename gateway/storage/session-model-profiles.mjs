import { randomUUID } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import { modelSettingsChanged } from "../contracts/model-settings.mjs";

export function sessionModelProfiles(file) {
  const db = new DatabaseSync(file);
  db.exec("PRAGMA journal_mode=WAL; PRAGMA busy_timeout=100");
  db.exec("CREATE TABLE IF NOT EXISTS session_model_profiles (session_id TEXT PRIMARY KEY, profile TEXT, revision TEXT NOT NULL)");
  const read = db.prepare("SELECT profile,revision FROM session_model_profiles WHERE session_id=?");
  const insert = db.prepare("INSERT OR IGNORE INTO session_model_profiles (session_id, profile, revision) VALUES (?,?,?)");
  const update = db.prepare("UPDATE session_model_profiles SET profile=?,revision=? WHERE session_id=? AND revision=?");
  return {
    read(id) { return read.get(id) ?? { profile: null, revision: "0" }; },
    save(id, profile, expected) {
      const revision = randomUUID();
      const written = expected === "0" ? insert.run(id, profile, revision) : update.run(profile, revision, id, expected);
      if (written.changes !== 1) throw modelSettingsChanged();
      return { profile, revision };
    },
    close() { db.close(); },
  };
}
