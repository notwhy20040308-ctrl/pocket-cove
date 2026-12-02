import { field } from "./sqlite-fallback.mjs";
import { DatabaseSync } from "node:sqlite";
import { fileURLToPath } from "node:url";
import { dirnameLabel } from "../history/turn-changes.mjs";
import { cleanTitle } from "../history/session-titles.mjs";
import { readAntigravityFamilies } from "./session-family.mjs";

const listWindow = 2500;

export function antigravityTitles(file) {
  let db;
  let statement, workspace, families, activity;
  let pinVersion, pins;
  let nextOpen = 0;
  function close() {
    db?.close();
    db = undefined;
    pinVersion = pins = undefined;
    statement = undefined;
    workspace = undefined;
    families = activity = undefined;
  }
  return {
    read(id) {
      if (!statement && Date.now() < nextOpen) return "";
      try {
        if (!statement) {
          db = new DatabaseSync(file, { readOnly: true });
          db.exec("PRAGMA busy_timeout=25");
          statement = db.prepare("SELECT title FROM conversation_summaries WHERE conversation_id=?");
        }
        return cleanTitle(statement.get(id)?.title);
      } catch {
        close();
        nextOpen = Date.now() + listWindow;
        return "";
      }
    },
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
      if (!db) this.read(id);
      try {
        workspace ??= db?.prepare("SELECT workspace_uris FROM conversation_summaries WHERE conversation_id=?");
        const raw = workspace?.get(id)?.workspace_uris;
        const entries = typeof raw === "string" && raw.startsWith("[") ? JSON.parse(raw) : raw ? [raw] : [];
        const uri = entries.find(value => typeof value === "string" && value.startsWith("file:"));
        return uri ? fileURLToPath(uri) : undefined;
      } catch { return undefined; }
    },
    activity(id) {
      if (!db) this.read("");
      try {
        activity ??= db?.prepare("SELECT status,step_count,not_fully_idle FROM conversation_summaries WHERE conversation_id=?");
        return activity?.get(id);
      } catch { return undefined; }
    },
    families() {
      if (!db) this.read("");
      if (families && Date.now() < families.expires) return families.value;
      let value = new Map();
      try { if (db) value = readAntigravityFamilies(db); }
      catch { /* Older summaries and transient database locks are optional metadata. */ }
      families = { value, expires: Date.now() + listWindow };
      return value;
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
