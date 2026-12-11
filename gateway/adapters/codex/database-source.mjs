import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { safePath } from "../shared/desktop.mjs";
import { codexRolloutReader } from "./rollout-source.mjs";
import { pinnedThreadSection } from "./thread-pins.mjs";

export function codexDatabaseSource(config) {
  let db, columns;
  const readers = new Map();
  function read() {
    if (!db) {
      db = new DatabaseSync(join(config.codexHome, "state_5.sqlite"), { readOnly: true });
      db.exec("PRAGMA busy_timeout=75; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-2000");
    }
    return db;
  }

  return {
    read,
    pinnedIds() {
      return read().prepare("SELECT id FROM threads WHERE thread_section_id=? AND archived=0")
        .all(pinnedThreadSection).map(({ id }) => id);
    },
    threadColumns() {
      return columns ??= new Set(read().prepare("PRAGMA table_info(threads)").all().map(column => column.name));
    },
    async rollout(file, archived) {
      if (!file) return undefined;
      const resolve = root => safePath(file, join(config.codexHome, root));
      if (archived !== undefined) return resolve(archived ? "archived_sessions" : "sessions");
      return resolve("sessions").catch(() => resolve("archived_sessions"));
    },
    rolloutReader(file) {
      const reader = readers.get(file) ?? codexRolloutReader(file);
      readers.delete(file);
      readers.set(file, reader);
      if (readers.size > 16) readers.delete(readers.keys().next().value);
      return reader;
    },
    close() { db?.close(); db = columns = undefined; readers.clear(); },
  };
}
