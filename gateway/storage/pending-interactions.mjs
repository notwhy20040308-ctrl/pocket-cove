import { randomUUID } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import { fingerprint, summaryOf } from "../contracts/pending-interactions.mjs";
import { pendingPath } from "../contracts/mobile-routes.mjs";
import { HttpError, now } from "../shared/common.mjs";

export const defaultReconcileTimeoutMs = 45_000;
const unconfirmedReceiptBody = Object.freeze({
  ok: false,
  error: "INTERACTION_UNCONFIRMED",
  code: "INTERACTION_UNCONFIRMED",
  message: "原平台未确认上次操作，请重试或忽略",
});

export function pendingStore(file, { reconcileTimeoutMs = defaultReconcileTimeoutMs } = {}) {
  const reconcileTtlMs = Number.isFinite(reconcileTimeoutMs) && reconcileTimeoutMs >= 0
    ? reconcileTimeoutMs : defaultReconcileTimeoutMs;
  const db = new DatabaseSync(file);
  db.exec(`
    PRAGMA journal_mode=WAL;
    PRAGMA busy_timeout=5000;
    CREATE TABLE IF NOT EXISTS feed(id TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS retention(floor INTEGER NOT NULL);
    INSERT INTO retention SELECT 0 WHERE NOT EXISTS(SELECT 1 FROM retention);
    CREATE TABLE IF NOT EXISTS tombstones(id TEXT PRIMARY KEY, identity TEXT UNIQUE NOT NULL);
    CREATE TABLE IF NOT EXISTS interactions(
      id TEXT PRIMARY KEY, identity TEXT UNIQUE NOT NULL, binding TEXT NOT NULL,
      state TEXT NOT NULL, document TEXT NOT NULL);
    CREATE INDEX IF NOT EXISTS interactions_state ON interactions(state);
    CREATE TABLE IF NOT EXISTS events(seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL,
      type TEXT NOT NULL, summary TEXT NOT NULL);
    CREATE INDEX IF NOT EXISTS events_item ON events(id,seq);
    CREATE TABLE IF NOT EXISTS operations(op TEXT PRIMARY KEY, id TEXT NOT NULL, signature TEXT NOT NULL,
      stage TEXT NOT NULL, expectedHash TEXT, acceptedHash TEXT, status INTEGER, receipt TEXT,
      createdAt TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
      reconciledAt TEXT);
    CREATE UNIQUE INDEX IF NOT EXISTS active_dispatch ON operations(id) WHERE stage <> 'finished';
  `);
  if (!db.prepare("PRAGMA table_info(operations)").all().some(col => col.name === "reconciledAt")) {
    db.exec("ALTER TABLE operations ADD COLUMN reconciledAt TEXT");
  }
  db.prepare("UPDATE operations SET stage='reconciling', reconciledAt=COALESCE(reconciledAt, ?) WHERE stage='dispatching'").run(now());
  if (!db.prepare("SELECT 1 FROM feed").get()) db.prepare("INSERT INTO feed VALUES(?)").run(randomUUID());
  const feedId = db.prepare("SELECT id FROM feed").get().id;
  const seq = () => db.prepare("SELECT COALESCE((SELECT seq FROM sqlite_sequence WHERE name='events'),0) n").get().n;
  const floor = () => db.prepare("SELECT floor FROM retention").get().floor;
  const gone = id => Boolean(db.prepare("SELECT 1 FROM tombstones WHERE id=?").get(id));
  const open = () => db.prepare("SELECT * FROM interactions WHERE state='pending'").all();
  const byKey = key => db.prepare("SELECT * FROM interactions WHERE identity=?").get(key);
  const get = id => db.prepare("SELECT * FROM interactions WHERE id=?").get(id);
  const op = id => db.prepare("SELECT * FROM operations WHERE op=?").get(id);
  const active = id => db.prepare("SELECT * FROM operations WHERE id=? AND stage<>'finished'").get(id);
  const reconciling = () => db.prepare(
    "SELECT i.* FROM interactions i JOIN operations o ON o.id=i.id WHERE i.state='pending' AND o.stage='reconciling'"
  ).all();
  const listeners = new Set();
  function transaction(fn) {
    db.exec("BEGIN IMMEDIATE");
    const before = seq();
    let result;
    try {
      result = fn();
      db.exec("COMMIT");
    } catch (error) { db.exec("ROLLBACK"); throw error; }
    if (seq() !== before) for (const notify of listeners) notify();
    return result;
  }

  function save(row, binding, identity, data) {
    if (!row && db.prepare("SELECT 1 FROM tombstones WHERE identity=?").get(identity)) return;
    const prev = row && JSON.parse(row.document);
    if (prev && prev.state !== "pending") return prev;
    const stamp = now();
    const base = prev ?? { schemaVersion: 1, interactionId: "pi_" + randomUUID(), createdAt: stamp,
      createdAtSource: "first_observed", expiresAt: null, resolvedAt: null, terminalReason: null, revision: 0 };
    let next = { ...base, ...data };
    if (prev && fingerprint(prev) === fingerprint(next)) return prev;
    next = { ...next, updatedAt: stamp, revision: base.revision + 1 };
    if (next.state !== "pending") next = { ...summaryOf(next), resolvedAt: stamp, canAnswer: false };
    const id = next.interactionId;
    db.prepare(`INSERT INTO interactions VALUES(?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET
      state=excluded.state, document=excluded.document`).run(id, identity, JSON.stringify(binding), next.state, JSON.stringify(next));
    const type = next.state === "pending" ? "upsert" : ["expired","superseded","skipped"].includes(next.state) ? "cleared" : "resolved";
    db.prepare("INSERT INTO events(id,type,summary) VALUES(?,?,?)").run(id, type, JSON.stringify(summaryOf(next)));
    return next;
  }
  function list({ sessionId, status, limit, cursor }) {
    const scope = fingerprint([feedId, sessionId, status, limit]).slice(0, 20);
    let pendingRevision = seq(), after = "";
    if (cursor) {
      const parts = cursor.split(".");
      if (parts.length !== 3 || parts[0] !== scope || !/^\d+$/.test(parts[1]) || Number(parts[1]) > pendingRevision ||
          !/^pi_[a-z0-9-]+$/i.test(parts[2])) throw new HttpError(400, "INVALID_CURSOR", "请重新读取待办首页");
      pendingRevision = Number(parts[1]); after = parts[2];
      if (pendingRevision < floor() || db.prepare("SELECT 1 FROM events WHERE seq>? AND type='cleared' AND json_extract(summary,'$.state')='deleted' LIMIT 1").get(pendingRevision))
        throw new HttpError(409, "SNAPSHOT_EXPIRED", "请重新读取待办首页");
    }
    const rows = db.prepare(`WITH latest AS (SELECT id,MAX(seq) n FROM events WHERE seq<=? AND id>? GROUP BY id)
      SELECT summary FROM latest JOIN events ON seq=n WHERE (? IS NULL OR json_extract(summary,'$.sessionId')=?)
      AND json_extract(summary,'$.state')<>'deleted'
      AND (?='all' OR json_extract(summary,'$.state')=?) ORDER BY latest.id LIMIT ?`)
      .all(pendingRevision, after, sessionId, sessionId, status, status, limit + 1);
    const items = [];
    let bytes = 0;
    for (const { summary } of rows) {
      bytes += Buffer.byteLength(summary) + 1;
      if (items.length >= limit || bytes > 30 * 1024) break;
      items.push(JSON.parse(summary));
    }
    return { schemaVersion: 1, feedId, pendingRevision, items,
      nextCursor: items.length < rows.length ? [scope, pendingRevision, items.at(-1).interactionId].join(".") : null };
  }
  function eventsAfter(n) {
    return db.prepare("SELECT * FROM events WHERE seq>? ORDER BY seq LIMIT 64").all(n);
  }
  function erase(row) {
    const { schemaVersion, interactionId, sessionId, platform, kind, revision } = JSON.parse(row.document);
    const cleared = { schemaVersion, interactionId, sessionId, platform, kind, revision: revision + 1,
      state: "deleted", resolvedAt: now(), canAnswer: false };
    // Older paged snapshots must restart once their event history is removed.
    db.prepare("UPDATE retention SET floor=MAX(floor,(SELECT MAX(seq) FROM events WHERE id=?))").run(row.id);
    db.prepare("DELETE FROM events WHERE id=?").run(row.id);
    db.prepare("DELETE FROM interactions WHERE id=?").run(row.id);
    db.prepare("INSERT INTO tombstones VALUES(?,?)").run(row.id, row.identity);
    db.prepare("INSERT INTO events(id,type,summary) VALUES(?,'cleared',?)").run(row.id, JSON.stringify(cleared));
    return cleared;
  }
  function reserve(operationId, id, signature) {
    db.prepare("INSERT INTO operations(op,id,signature,stage,createdAt) VALUES(?,?,?,'dispatching',?)").run(operationId, id, signature, now());
  }
  function expect(operationId, hash) {
    db.prepare("UPDATE operations SET expectedHash=? WHERE op=?").run(hash, operationId);
  }
  function acknowledge(operationId, hash) {
    db.prepare("UPDATE operations SET acceptedHash=? WHERE op=?").run(hash, operationId);
  }
  function reconcile(operationId) {
    db.prepare("UPDATE operations SET stage='reconciling', reconciledAt=COALESCE(reconciledAt, ?) WHERE op=? AND stage<>'finished'").run(now(), operationId);
  }
  function reconcileExpired(operation, stamp = Date.now(), timeoutMs = reconcileTtlMs) {
    if (!operation || operation.stage !== "reconciling") return false;
    const since = Date.parse(operation.reconciledAt ?? operation.createdAt);
    return Number.isFinite(since) && stamp - since >= timeoutMs;
  }
  function expireReconciling(id, { stamp = Date.now(), timeoutMs = reconcileTtlMs, allowAccepted = false } = {}) {
    const operation = active(id);
    if (!reconcileExpired(operation, stamp, timeoutMs)) return false;
    if (!allowAccepted && operation.acceptedHash != null) return false;
    finish(operation.op, 503, unconfirmedReceiptBody);
    return true;
  }
  function reject(operationId, id, signature, status, body) {
    return transaction(() => {
      db.prepare("INSERT INTO operations(op,id,signature,stage) VALUES(?,?,?,'finished')").run(operationId, id, signature);
      return finish(operationId, status, body);
    });
  }
  function finish(operationId, status, body) {
    const receipt = { operationId, ...body };
    db.prepare("UPDATE operations SET stage='finished',status=?,receipt=? WHERE op=?").run(status, JSON.stringify(receipt), operationId);
    return { status, body: receipt };
  }
  function receipt(row) {
    if (!row) throw new HttpError(404, "OPERATION_NOT_FOUND", "找不到这次应答回执");
    if (row.stage === "finished") return { status: row.status, body: JSON.parse(row.receipt) };
    return { status: 202, body: { operationId: row.op, state: "reconciling", queryPath: pendingPath + "/operations/" + row.op } };
  }
  function prune(stamp = Date.now()) {
    const cutoff = new Date(stamp - 7 * 86400_000).toISOString();
    transaction(() => {
      const abandoned = db.prepare(
        "SELECT op FROM operations WHERE stage='reconciling' AND COALESCE(reconciledAt, createdAt)<?"
      ).all(cutoff);
      for (const { op: opId } of abandoned) finish(opId, 503, unconfirmedReceiptBody);
      const expired = db.prepare("SELECT id,identity FROM interactions WHERE state<>'pending' AND json_extract(document,'$.resolvedAt')<?").all(cutoff);
      db.prepare("DELETE FROM operations WHERE stage='finished' AND createdAt<?").run(cutoff);
      const deleted = db.prepare("DELETE FROM events WHERE json_extract(summary,'$.state')='deleted' AND json_extract(summary,'$.resolvedAt')<?").run(cutoff);
      if (!expired.length && !deleted.changes) return;
      const high = seq();
      for (const { id, identity } of expired) {
        db.prepare("INSERT INTO tombstones VALUES(?,?)").run(id, identity);
        db.prepare("DELETE FROM events WHERE id=?").run(id);
        // Receipts have an independent retry window starting at submission.
        db.prepare("DELETE FROM interactions WHERE id=?").run(id);
      }
      db.prepare("UPDATE retention SET floor=?").run(high);
    });
    for (const notify of listeners) notify();
  }
  function pendingSessions() {
    return new Map(db.prepare("SELECT json_extract(document,'$.sessionId') id, json_extract(document,'$.title') title FROM interactions WHERE state='pending'").all().map(row => [row.id, row.title]));
  }
  return { pendingSessions, open, byKey, get, gone, op, active, reconciling, transaction, save, seq, floor, prune, list, feedId, eventsAfter, listeners,
    erase, reserve, expect, acknowledge, reconcile, expireReconciling, finish, reject, receipt, close: () => db.close() };
}
