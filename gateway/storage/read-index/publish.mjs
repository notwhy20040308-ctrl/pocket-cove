import { isDeepStrictEqual } from "node:util";

export const interrupted = Symbol("interrupted");

export function transaction(db, fn) {
  db.exec("BEGIN IMMEDIATE");
  try {
    const result = fn();
    db.exec(result === interrupted ? "ROLLBACK" : "COMMIT");
    return result;
  } catch (error) {
    db.exec("ROLLBACK");
    throw error;
  }
}

export const messageFields = [
  "seq", "msg_id", "turn_id", "role", "kind", "created_at_ms", "title_label", "preview_text",
  "byte_offset", "byte_len", "turn_start_offset", "turn_end_offset", "turn_partial", "step_index", "visible",
];
const watermarkFields = [
  "platform", "source_path", "file_identity", "file_size", "next_offset", "tail_anchor",
  "source_stamp", "wal_generation", "parser_version", "state", "updated_at_ms",
];

function upsert(db, table, fields, key, returning = "", placeholders = {}) {
  const columns = ["session_key", ...fields];
  const updates = fields.filter(field => !key.includes(field)).map(field => field + "=excluded." + field);
  return db.prepare("INSERT INTO " + table + " (" + columns.join(",") + ") VALUES (" +
    columns.map(col => placeholders[col] ?? "?").join(",") + ") ON CONFLICT (" + key.join(",") + ") DO UPDATE SET " +
    updates.join(",") + returning);
}

export function watermarkReader(db) {
  const query = db.prepare("SELECT * FROM session_watermarks WHERE session_key=?");
  return sessionKey => {
    const row = query.get(sessionKey);
    return row && { ...row, tail_anchor: Buffer.from(row.tail_anchor) };
  };
}

export function createPublisher(db) {
  const getWatermark = watermarkReader(db);
  const wipeFts = db.prepare("DELETE FROM message_fts WHERE rowid IN (SELECT rowid FROM message_index WHERE session_key=?)");
  const wipeRows = db.prepare("DELETE FROM message_index WHERE session_key=?");
  const hideFts = db.prepare("DELETE FROM message_fts WHERE rowid IN (SELECT rowid FROM message_index WHERE session_key=? AND turn_id=?)");
  const hideRows = db.prepare("UPDATE message_index SET visible=0 WHERE session_key=? AND turn_id=?");
  const updateRange = db.prepare("UPDATE message_index SET turn_start_offset=?, turn_end_offset=?, turn_partial=? WHERE session_key=? AND turn_id=?");
  const deleteFts = db.prepare("DELETE FROM message_fts WHERE rowid=?");
  const insertFts = db.prepare("INSERT INTO message_fts(rowid, session_key, msg_id, body) VALUES (?,?,?,?)");
  const saveRow = upsert(db, "message_index", messageFields, ["session_key", "seq"], " RETURNING rowid, msg_id");
  const saveWatermark = upsert(db, "session_watermarks", watermarkFields, ["session_key"], "", {
    tail_anchor: "COALESCE(?, X'')",
  });

  function applyEdit(sessionKey, { hideTurn, turnRange, fields, body }) {
    if (hideTurn !== undefined) {
      hideFts.run(sessionKey, hideTurn);
      hideRows.run(sessionKey, hideTurn);
    } else if (turnRange) {
      const { turn_id, start, end, partial = false } = turnRange;
      updateRange.run(start, end, Number(partial), sessionKey, turn_id);
    } else {
      const { rowid, msg_id } = saveRow.get(sessionKey, ...fields);
      deleteFts.run(rowid);
      if (body) insertFts.run(rowid, sessionKey, msg_id, body);
    }
  }

  return ({ sessionKey, expected, rebuild, watermark }, pending, priority) => transaction(db, () => {
    if (expected) expected.tail_anchor = Buffer.from(expected.tail_anchor);
    if (!isDeepStrictEqual(getWatermark(sessionKey), expected)) return false;
    if (rebuild) {
      wipeFts.run(sessionKey);
      wipeRows.run(sessionKey);
    }
    for (const { edit } of pending) {
      if (priority && Atomics.load(priority, 0)) return interrupted;
      applyEdit(sessionKey, JSON.parse(edit));
    }
    const ready = { ...watermark, state: "ready", updated_at_ms: Date.now() };
    if (ready.tail_anchor instanceof Uint8Array && ready.tail_anchor.byteLength === 0) {
      // Node 22 node:sqlite binds empty structured-cloned Uint8Array(0) as SQL NULL (nullptr data ptr).
      ready.tail_anchor = null;
    } else if (ready.tail_anchor == null) {
      throw new TypeError("watermark.tail_anchor must be a Buffer or Uint8Array");
    }
    saveWatermark.run(sessionKey, ...watermarkFields.map(field => ready[field] ?? null));
    return true;
  });
}
