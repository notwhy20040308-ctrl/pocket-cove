import { DatabaseSync } from "node:sqlite";
import { closeSync,openSync } from "node:fs";
import { randomUUID } from "node:crypto";

// Rows represent independently observed sources. Redacted UTF-8 bytes are shared by content ID.
export function reviewObservations(file, {
  clock = Date.now, maxBytes = 16 * 1024 * 1024, maxEvents = 256, ttl = 7 * 86400_000,
} = {}) {
  let db;
  function open() {
    if (db) return db;
    if (file !== ":memory:") closeSync(openSync(file,"a",0o600));
    db = new DatabaseSync(file);
    db.exec(`PRAGMA foreign_keys=ON; PRAGMA secure_delete=ON; PRAGMA busy_timeout=1000;
      CREATE TABLE IF NOT EXISTS bodies (digest TEXT PRIMARY KEY, text TEXT NOT NULL, bytes INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS events (seq INTEGER PRIMARY KEY, id TEXT UNIQUE NOT NULL, file TEXT NOT NULL,
        origin TEXT NOT NULL, source TEXT NOT NULL, digest TEXT REFERENCES bodies(digest), metadata TEXT NOT NULL,
        version TEXT NOT NULL, time INTEGER NOT NULL, changed INTEGER, order_time INTEGER NOT NULL);
      CREATE INDEX IF NOT EXISTS events_file ON events(file,seq);
      CREATE INDEX IF NOT EXISTS events_origin ON events(origin,seq);`);
    return db;
  }
  function prune() {
    db.prepare("DELETE FROM events WHERE time < ?").run(clock() - ttl);
    db.prepare("DELETE FROM events WHERE seq IN (SELECT seq FROM events ORDER BY seq DESC LIMIT -1 OFFSET ?)").run(maxEvents);
    const orphan = db.prepare("DELETE FROM bodies WHERE NOT EXISTS (SELECT 1 FROM events WHERE events.digest=bodies.digest)");
    orphan.run();
    const used = db.prepare("SELECT coalesce(sum(bytes),0) AS bytes FROM bodies");
    while (used.get().bytes > maxBytes) {
      db.exec("DELETE FROM events WHERE seq=(SELECT min(seq) FROM events)");
      orphan.run();
    }
  }
  function record({fileId, originId, locator, digest, text, meta, version, sourceTime}) {
    open();
    const last = db.prepare("SELECT * FROM events WHERE origin=? AND time>=? ORDER BY seq DESC LIMIT 1").get(originId,clock()-ttl);
    if (last?.version === version) return last;
    db.exec("BEGIN IMMEDIATE");
    try {
      prune();
      let row = db.prepare("SELECT * FROM events WHERE origin=? ORDER BY seq DESC LIMIT 1").get(originId);
      if (!row || row.version !== version) {
        if (Buffer.byteLength(text) > maxBytes) throw new RangeError("Review body exceeds quota");
        db.prepare("INSERT OR IGNORE INTO bodies VALUES(?,?,?)").run(digest, text, Buffer.byteLength(text));
        const id = randomUUID();
        db.prepare("INSERT INTO events(id,file,origin,source,digest,metadata,version,time,changed,order_time) VALUES(?,?,?,?,?,?,?,?,?,?)")
          .run(id, fileId, originId, JSON.stringify(locator), digest, JSON.stringify(meta), version, clock(), sourceTime ?? null,sourceTime ?? clock());
        prune();
        row = db.prepare("SELECT * FROM events WHERE id=?").get(id);
      }
      db.exec("COMMIT");
      return row;
    } catch (error) { db.exec("ROLLBACK"); throw error; }
  }
  function parseContentSha(metadataJson) {
    try { return JSON.parse(metadataJson)?.contentSha256; }
    catch { return undefined; }
  }
  return {
    record,
    event(id, fileId) { return open().prepare("SELECT * FROM events WHERE id=? AND file=? AND time>=?").get(id, fileId, clock()-ttl); },
    page(fileId, before, limit) {
      const conn = open();
      const last = before === undefined ? {order_time:Number.MAX_SAFE_INTEGER,seq:Number.MAX_SAFE_INTEGER}
        : conn.prepare("SELECT order_time,seq FROM events WHERE seq=? AND file=?").get(before,fileId);
      return last ? conn.prepare("SELECT * FROM events WHERE file=? AND (order_time,seq)<(?,?) AND time>=? ORDER BY order_time DESC,seq DESC LIMIT ?")
        .all(fileId,last.order_time,last.seq,clock()-ttl,limit) : [];
    },
    text(digest) { return open().prepare("SELECT text FROM bodies WHERE digest=?").get(digest)?.text; },
    readBodyForFile(fileId, contentId) {
      const row = open().prepare(
        "SELECT e.id, e.digest, e.metadata, b.text, b.bytes FROM events e " +
        "JOIN bodies b ON b.digest = e.digest " +
        "WHERE e.file = ? AND e.digest = ? AND e.time >= ? " +
        "ORDER BY e.order_time DESC, e.seq DESC LIMIT 1"
      ).get(fileId, contentId, clock() - ttl);
      if (!row) return undefined;
      return {
        eventId: row.id,
        contentId: row.digest,
        contentSha256: parseContentSha(row.metadata),
        text: row.text,
        bytes: row.bytes,
      };
    },
    eventsForContent(fileId, contentId, limit = 8) {
      return open().prepare(
        "SELECT * FROM events WHERE file = ? AND digest = ? AND time >= ? " +
        "ORDER BY order_time DESC, seq DESC LIMIT ?"
      ).all(fileId, contentId, clock() - ttl, limit);
    },
    previousObservation(fileId, currentEventId) {
      const conn = open();
      const cutoff = clock() - ttl;
      const current = conn.prepare(
        "SELECT seq, digest, order_time FROM events WHERE id = ? AND file = ? AND time >= ?"
      ).get(currentEventId, fileId, cutoff);
      if (!current) return undefined;
      const prev = conn.prepare(
        "SELECT id, digest, metadata, time, changed FROM events " +
        "WHERE file = ? AND digest != ? AND (order_time, seq) < (?, ?) AND time >= ? " +
        "ORDER BY order_time DESC, seq DESC LIMIT 1"
      ).get(fileId, current.digest, current.order_time, current.seq, cutoff);
      if (!prev) return undefined;
      return {
        eventId: prev.id,
        contentId: prev.digest,
        contentSha256: parseContentSha(prev.metadata),
        at: prev.changed ?? prev.time,
      };
    },
    previousCandidates(fileId, currentEventId, limit = 8) {
      const conn = open();
      const cutoff = clock() - ttl;
      const current = conn.prepare(
        "SELECT seq, digest, order_time FROM events WHERE id = ? AND file = ? AND time >= ?"
      ).get(currentEventId, fileId, cutoff);
      if (!current) return [];
      return conn.prepare(
        "SELECT * FROM events WHERE file = ? AND digest != ? AND (order_time, seq) < (?, ?) AND time >= ? " +
        "ORDER BY order_time DESC, seq DESC LIMIT ?"
      ).all(fileId, current.digest, current.order_time, current.seq, cutoff, limit);
    },
    close() { db?.close(); db = undefined; },
  };
}
