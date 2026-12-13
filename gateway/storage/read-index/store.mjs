import { mkdirSync, readFileSync } from "node:fs";
import { dirname } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { isDeepStrictEqual } from "node:util";
import { backgroundCheckpoint } from "../wal-checkpoint.mjs";
import { createPublisher, messageFields, transaction, watermarkReader } from "./publish.mjs";
import { backgroundPublisher } from "./background-publisher.mjs";

const bodyBytes = 16 * 1024;
const schema = new URL("./schema.sql", import.meta.url);

function cleanText(text, maxBytes) {
  if (typeof text !== "string") return null;
  const clean = text.replace(/data:[^,\s"'<>]*,[^\s"'<>]*/gi, " ")
    .replace(/[a-z0-9+/_-]{256,}={0,2}/gi, " ").replaceAll("\0", " ");
  if (Buffer.byteLength(clean) <= maxBytes) return clean;
  const prefix = Buffer.from(clean.slice(0, maxBytes));
  let end = maxBytes;
  while ((prefix[end] & 0xc0) === 0x80) end--;
  return prefix.toString("utf8", 0, end);
}

function stageEdit(edit) {
  if ("hideTurn" in edit) return { hideTurn: edit.hideTurn };
  if ("turnRange" in edit) return { turnRange: edit.turnRange };
  const row = {
    ...edit,
    kind: edit.kind ?? "message",
    visible: Number(edit.visible ?? true),
    turn_partial: Number(edit.turn_partial ?? false),
    title_label: cleanText(edit.title_label, 256),
    preview_text: cleanText(edit.preview_text, 1024),
  };
  row.body = row.visible ? cleanText([row.title_label, edit.body].filter(Boolean).join("\n"), bodyBytes) : null;
  return { fields: messageFields.map(field => row[field] ?? null), body: row.body };
}

function createReader(db) {
  const visible = "m.session_key=? AND m.visible=1 AND w.state='ready'";
  const messages = "message_index m JOIN session_watermarks w USING (session_key)";
  const coordinates = "m.*, w.file_identity, w.source_path, w.file_size, w.source_stamp";
  const locator = db.prepare("SELECT " + coordinates + " FROM " + messages +
    " WHERE " + visible + " AND m.msg_id=? ORDER BY m.seq DESC LIMIT 1");
  const lastRow = db.prepare("SELECT " + coordinates + " FROM " + messages +
    " WHERE m.session_key=? AND m.visible=1 ORDER BY m.seq DESC LIMIT 1");
  const queryPrefix = "SELECT " + coordinates + ", message_fts.body FROM ";
  const match = db.prepare(queryPrefix + "message_fts JOIN message_index m ON m.rowid=message_fts.rowid" +
    " JOIN session_watermarks w ON w.session_key=m.session_key WHERE " + visible +
    " AND message_fts MATCH ? ORDER BY m.seq DESC LIMIT ?");
  const like = db.prepare(queryPrefix + messages + " JOIN message_fts ON message_fts.rowid=m.rowid" +
    " WHERE " + visible + " AND message_fts.body LIKE ? ESCAPE '\\' ORDER BY m.seq DESC LIMIT ?");

  function locateMessage(sessionKey, msgId) {
    const row = locator.get(sessionKey, msgId);
    return row && { ...row };
  }
  return {
    getWatermark: watermarkReader(db),
    searchSession(sessionKey, query, { limit = 30 } = {}) {
      query = typeof query === "string" ? query.trim() : "";
      if (!query || query.includes("\0") || !Number.isSafeInteger(limit) || limit < 1) return [];
      const rows = Array.from(query).length < 3
        ? like.all(sessionKey, "%" + query.replace(/[\\%_]/g, "\\$&") + "%", limit)
        : match.all(sessionKey, '"' + query.replaceAll('"', '""') + '"', limit);
      return rows.map(row => ({ ...row }));
    },
    locateMessage,
    getLastMessage(sessionKey) {
      const row = lastRow.get(sessionKey);
      return row && { ...row };
    },
    locateTurnRange(sessionKey, msgId) {
      const row = locateMessage(sessionKey, msgId);
      if (row?.turn_start_offset == null || row.turn_end_offset == null) return;
      return { start: row.turn_start_offset, end: row.turn_end_offset, partial: Boolean(row.turn_partial) };
    },
  };
}

// A :memory: database cannot be shared with a worker.
function memoryPublisher(db) {
  const publish = createPublisher(db);
  let active;
  return {
    async publish(job, produce) {
      const rows = [];
      active = job;
      try {
        const watermark = await produce(edit => { rows.push({ edit }); });
        return active === job && publish({ ...job, watermark }, rows);
      } finally { active = undefined; }
    },
    invalidate(key, fn) {
      if (active?.sessionKey === key) active = undefined;
      return fn();
    },
    close() {},
  };
}

function createWriter(db, { getWatermark }, scheduleCheckpoint, path) {
  const setState = db.prepare("UPDATE session_watermarks SET state=?, updated_at_ms=? WHERE session_key=?");
  const publisher = path && path !== ":memory:"
    ? backgroundPublisher(path)
    : memoryPublisher(db);
  let writes = Promise.resolve();
  let closed = false;

  function write(sessionKey, produce, options, rebuild) {
    if (closed) return Promise.reject(new Error("Read index closed"));
    const run = writes.then(async () => {
      const before = getWatermark(sessionKey);
      if (Object.hasOwn(options, "expected") && !isDeepStrictEqual(before, options.expected)) return false;
      if (!rebuild && before && before.state !== "ready") return false;
      if (rebuild && before) setState.run("rebuilding", Date.now(), sessionKey);
      const expected = getWatermark(sessionKey);
      try {
        return await publisher.publish({ sessionKey, expected, rebuild }, stage =>
          produce(edit => stage(JSON.stringify(stageEdit(edit)))));
      } finally {
        scheduleCheckpoint();
        if (expected?.state === "rebuilding" && isDeepStrictEqual(getWatermark(sessionKey), expected)) {
          setState.run("stale", Date.now(), sessionKey);
        }
      }
    });
    writes = run.catch(() => {});
    return run;
  }
  return {
    applyAppend: (sessionKey, produce, options = {}) => write(sessionKey, produce, options, false),
    rebuildSession: (sessionKey, produce, options = {}) => write(sessionKey, produce, options, true),
    markStale(sessionKey) {
      const result = publisher.invalidate(sessionKey, () => setState.run("stale", Date.now(), sessionKey));
      if (result.changes) scheduleCheckpoint();
      return result;
    },
    drain() {
      closed = true;
      return writes.then(publisher.close);
    },
  };
}

export function openReadIndex({ path, mode = "index" }) {
  if (mode === "legacy") return;
  if (mode !== "index" && mode !== "shadow") throw new Error("Invalid readIndexMode");
  mkdirSync(dirname(path), { recursive: true });
  const db = new DatabaseSync(path);
  try {
    db.exec("PRAGMA busy_timeout=1000; PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL");
    transaction(db, () => db.exec(readFileSync(schema, "utf8")));
    const reader = createReader(db);
    const checkpoint = backgroundCheckpoint(db, path, "read-index");
    const { drain, ...writer } = createWriter(db, reader, checkpoint.schedule, path);
    let closing;
    return {
      mode, reader, writer, ...reader, ...writer,
      close: () => closing ??= drain().finally(checkpoint.close),
    };
  } catch (error) {
    db.close();
    throw error;
  }
}
