import { sha } from "../../shared/common.mjs";

export const roundParserVersion = 1;

export function createRoundTables(db) {
  db.exec("PRAGMA journal_mode=WAL; PRAGMA busy_timeout=1000");
  db.exec([
    "CREATE TABLE IF NOT EXISTS rounds_source(session_id TEXT PRIMARY KEY, checkpoint TEXT, published TEXT)",
    "CREATE TABLE IF NOT EXISTS rounds_facts(session_id TEXT, event_id TEXT, seq INTEGER, turn_id TEXT, epoch_id TEXT, payload TEXT, PRIMARY KEY(session_id,event_id))",
    "CREATE INDEX IF NOT EXISTS rounds_facts_seq ON rounds_facts(session_id,seq)",
    "CREATE INDEX IF NOT EXISTS rounds_facts_turn ON rounds_facts(session_id,turn_id,seq)",
    "CREATE TABLE IF NOT EXISTS rounds_rows(session_id TEXT, ordinal INTEGER, payload TEXT, PRIMARY KEY(session_id,ordinal))",
  ].join(";"));
}

export function roundSource(db, id) {
  const row = db.prepare("SELECT checkpoint,published FROM rounds_source WHERE session_id=?").get(id);
  return { checkpoint: row?.checkpoint && JSON.parse(row.checkpoint), published: row?.published && JSON.parse(row.published) };
}

export async function rolloutAnchor(fd, offset) {
  const first = Buffer.alloc(Math.min(offset, 4096));
  const last = Buffer.alloc(Math.min(Math.max(0, offset - first.length), 4096));
  await fd.read(first, 0, first.length, 0);
  await fd.read(last, 0, last.length, offset - last.length);
  return sha(Buffer.concat([first, last]));
}

export async function sourceChanged(fd, snapshot, identity, stat) {
  if (!snapshot) return;
  if (snapshot.identity !== identity) return "file_replaced";
  if (stat.size < snapshot.size) return "file_truncated";
  if (stat.size === snapshot.size && stat.mtimeMs !== snapshot.mtimeMs) return "file_rewritten";
  if (stat.size > snapshot.size && await rolloutAnchor(fd, snapshot.offset) !== snapshot.anchor) return "prefix_changed";
}
