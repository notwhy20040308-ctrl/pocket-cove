import { field } from "./sqlite-fallback.mjs";
import { DatabaseSync } from "node:sqlite";
import { fileURLToPath } from "node:url";
import { dirnameLabel } from "../history/turn-changes.mjs";
import { cleanTitle } from "../history/session-titles.mjs";
import { readAntigravityFamilies } from "./session-family.mjs";

const listWindow = 2500;

export function antigravityTitles(file) {
  let db;
  let statement, families;
  let pinVersion, pins;
  let nextOpen = 0;
  let generation, versionQuery;
  function currentVersion() {
    versionQuery ??= db.prepare("PRAGMA data_version");
    const version = versionQuery.get().data_version;
    if (generation?.version !== version) generation = { version, rows: new Map() };
    return generation;
  }
  function close() {
    db?.close();
    db = undefined;
    pinVersion = pins = undefined;
    generation = versionQuery = undefined;
    statement = undefined;
    families = undefined;
  }
  return {
    row(id) {
      if (!statement && Date.now() < nextOpen) return;
      try {
        if (!statement) {
          db = new DatabaseSync(file, { readOnly: true });
          db.exec("PRAGMA busy_timeout=25");
          const columns = new Set(db.prepare("PRAGMA table_info(conversation_summaries)").all().map(row => row.name));
          const available = ["title", "workspace_uris", "status", "step_count", "not_fully_idle"].filter(key => columns.has(key));
          statement = db.prepare("SELECT conversation_id" + available.map(key => "," + key).join("") +
            " FROM conversation_summaries WHERE conversation_id=?");
        }
        const { rows } = currentVersion();
        let row = rows.get(id);
        if (!rows.has(id)) row = statement.get(id);
        rows.delete(id);
        rows.set(id, row);
        if (rows.size > 1024) rows.delete(rows.keys().next().value);
        return row;
      } catch {
        close();
        nextOpen = Date.now() + listWindow;
      }
    },
    read(id) { return cleanTitle(this.row(id)?.title); },
    pinnedIds() {
      if (!db) this.read("");
      if (!db) return [];
      try {
        const version = db.prepare("PRAGMA data_version").get().data_version;
        if (version === pinVersion) return pins;
        const selected = [];
        for (const row of db.prepare("SELECT conversation_id,raw_summary FROM conversation_summaries WHERE raw_summary IS NOT NULL").iterate()) {
          // CascadeTrajectorySummary.annotations (15), ConversationAnnotations.pinned (12), archived (4).
          try {
            const annotation = field(row.raw_summary, 15);
            if (field(annotation, 12) === 1n && field(annotation, 4) !== 1n) selected.push(row.conversation_id);
          } catch { /* Skip an unreadable summary independently. */ }
        }
        pins = selected;
        pinVersion = version;
        return pins;
      } catch { return []; }
    },
    workspace(id) {
      try {
        const raw = this.row(id)?.workspace_uris;
        const entries = typeof raw === "string" && raw.startsWith("[") ? JSON.parse(raw) : raw ? [raw] : [];
        const uri = entries.find(value => typeof value === "string" && value.startsWith("file:"));
        return uri ? fileURLToPath(uri) : undefined;
      } catch { return undefined; }
    },
    activity(id) {
      const row = this.row(id);
      if (row && Object.hasOwn(row, "status")) {
        const { status, step_count, not_fully_idle } = row;
        return { status, step_count, not_fully_idle };
      }
    },
    families() {
      if (!db) this.read("");
      if (!db) return families?.value ?? new Map();
      try {
        const { version } = currentVersion();
        if (families?.version !== version) families = { version, value: readAntigravityFamilies(db) };
      } catch { /* Retain the last successful snapshot through a transient lock. */ }
      return families?.value ?? new Map();
    },
    telemetryFamilies() {
      const map = this.families();
      try {
        const columns = db?.prepare("PRAGMA table_info(conversation_summaries)").all() ?? [];
        if (columns.some(({ name }) => name === "parent_conversation_id") || map.size) return map;
      } catch { /* Usage Monitor can still supply links. */ }
    },
    environment(id) {
      const path = dirnameLabel(this.workspace(id));
      return path ? { workspace: path } : undefined;
    },
    close,
  };
}
