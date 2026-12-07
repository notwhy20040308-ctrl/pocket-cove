import { readFile, stat } from "node:fs/promises";
import { join, normalize, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { safePath } from "../shared/desktop.mjs";
import { codexRolloutReader } from "./rollout-source.mjs";

export function codexDatabaseSource(config) {
  let db, columns, desktopPins;
  const stateFile = join(config.codexHome, ".codex-global-state.json");
  const homePath = path => process.platform === "win32" ? normalize(path).toLowerCase() : normalize(path);
  const home = homePath(resolve(config.codexHome));

  async function legacyPins(hasNativeColumn) {
    try {
      const info = await stat(stateFile);
      const stamp = info.mtimeMs + ":" + info.size + ":" + hasNativeColumn;
      if (desktopPins?.stamp === stamp) return desktopPins.ids;
      const state = JSON.parse(await readFile(stateFile, "utf8"));
      const migrated = new Set();
      for (const [key, hosts] of Object.entries(state)) {
        if (!hasNativeColumn || !key.startsWith("electron-owner-value:app-server-migrated-pinned-thread-ids-by-host:")) continue;
        for (const [host, ids] of Object.entries(hosts ?? {})) {
          if (host.startsWith("local:") && homePath(host.slice(6)) === home && Array.isArray(ids)) {
            for (const id of ids) migrated.add(id);
          }
        }
      }
      const legacy = state["pinned-thread-ids"];
      const ids = Array.isArray(legacy) ? legacy.filter(id => typeof id === "string" && !migrated.has(id)) : [];
      desktopPins = { stamp, ids };
      return ids;
    } catch { return []; }
  }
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
    async pinnedIds() {
      const hasNativeColumn = this.threadColumns().has("is_pinned");
      const ids = new Set(await legacyPins(hasNativeColumn));
      if (hasNativeColumn) {
        for (const { id } of read().prepare("SELECT id FROM threads WHERE is_pinned=1 AND archived=0").iterate()) ids.add(id);
      }
      return ids;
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
