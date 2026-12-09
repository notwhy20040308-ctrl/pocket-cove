import { createHash } from "node:crypto";
import { existsSync } from "node:fs";
import { stat } from "node:fs/promises";
import { DatabaseSync } from "node:sqlite";

export const digest = value => createHash("sha256").update(JSON.stringify(value)).digest("base64url");

export async function fileStamp(file) {
  try {
    const info = await stat(file, { bigint: true });
    return [info.dev, info.ino, info.size, info.mtimeNs, info.ctimeNs].join(":");
  } catch (error) { if (error.code !== "ENOENT") throw error; return "-"; }
}

export async function ledgerStamp(file) {
  return (await Promise.all([fileStamp(file),fileStamp(file+"-wal")])).join("|");
}

// Source tables have no updated sequence. Read appended rowids, then verify one old row range
// to discover rows updated or deleted in place. The source's own primary key handles REPLACE.
export function readRowInventory(db, table, projection, keyOf, previous, project = row => row, auditSize = 64) {
  const high = db.prepare("SELECT max(rowid) hi FROM " + table).get().hi ?? 0;
  const sql = "SELECT rowid AS ordinal," + projection + " FROM " + table;
  const reset = !previous;
  const rows = reset ? new Map() : new Map(previous.rows);
  const put = row => rows.set(keyOf(row),project(row));
  if (reset) {
    for (const row of db.prepare(sql).iterate()) put(row);
    return { rows, high, audit: 0 };
  }
  if (high < previous.high) {
    for (const [key,row] of rows) if (row.ordinal > high) rows.delete(key);
  }
  for (const row of db.prepare(sql + " WHERE rowid>? ORDER BY rowid").iterate(previous.high)) put(row);
  const old = db.prepare(sql + " WHERE rowid>? AND rowid<=? ORDER BY rowid LIMIT ?").all(previous.audit, previous.high, auditSize);
  const end = old.length < auditSize ? previous.high : old.at(-1).ordinal;
  const live = new Set(old.map(keyOf));
  for (const [key, row] of rows) {
    if (row.ordinal > previous.audit && row.ordinal <= end && !live.has(key)) rows.delete(key);
  }
  for (const row of old) put(row);
  return { rows, high, audit: end >= previous.high ? 0 : end };
}

// Compare the last partial block at its previous length, so a plain append emits only new receipts.
function blocks(events, length) {
  const result = [];
  for (let i = 0; i < length; i += 128) {
    const block = events.slice(i, Math.min(i + 128, length));
    result.push([digest(block.map(event => event.key)), digest(block)]);
  }
  return result;
}

export function readLedger(file) {
  if (!existsSync(file)) return;
  const db = new DatabaseSync(file, { readOnly: true });
  try {
    db.exec("PRAGMA query_only=ON; PRAGMA busy_timeout=75; PRAGMA temp_store=MEMORY; BEGIN");
    return db;
  } catch (error) { db.close(); throw error; }
}

// The cheap stamp detects appends, file replacements and changed upstream watermarks.
// Re-reading one old scope per completed sweep also discovers edits with identical stamps.
// Only a digest and stamp per session survive a restart. Receipt bodies stay in the index.
export function sessionPages(platform, basis, catalog, load, finish, prefix = "") {
  let inventory, pending, auditId;
  return {
    platform,
    close() { inventory = pending = undefined; },
    async scan({ cursor, limit = 32, timeZone = "Asia/Shanghai", previousPublicReceipts, previousKeys } = {}) {
      const first = cursor?.revision !== 1 || cursor.timeZone !== timeZone;
      const state = first ? { revision: 1, timeZone, scopes: {}, audit: 0 } : structuredClone(cursor);
      if (!inventory || !state.after) {
        inventory = await catalog(state, previousKeys);
        const ids = [...new Set([...inventory.keys(), ...Object.keys(state.scopes)])].sort();
        auditId = ids[state.audit % (ids.length || 1)];
        pending = ids.filter(id => id === auditId || inventory.get(id)?.refresh || !Object.hasOwn(state.scopes, id) ||
          state.scopes[id].stamp !== inventory.get(id)?.stamp);
      }
      const start = state.after ? pending.findIndex(id => id > state.after) : 0;
      const size = Math.max(1, Math.min(16, limit));
      const page = start < 0 ? [] : pending.slice(start, start + size);
      const changes = [];
      for (const id of page) {
        const item = inventory.get(id);
        const previous = Object.hasOwn(state.scopes, id) ? state.scopes[id] : undefined;
        const source = { platform, sourceKey: platform + ":" + prefix + id, basis, timeZone, coverage: "partial" };
        if (!item) {
          changes.push({ source, replace: true, events: [], ...(previous?.retainOnEviction ? {retainBilled:true} : {}) });
          delete state.scopes[id];
          continue;
        }
        const snapshot = await load(id, item, previous, id === auditId);
        if (snapshot.defer) {
          Object.assign(state.scopes[id], { stamp: item.stamp, ...snapshot.defer });
          continue;
        }
        if (snapshot.unchanged) {
          state.scopes[id].stamp = item.stamp;
          continue;
        }
        const events = snapshot.events.sort((a,b) => a.atMs - b.atMs || (a.key < b.key ? -1 : a.key > b.key ? 1 : 0));
        const chunkHashes = blocks(events, events.length);
        const metadata = digest([snapshot.coverage, snapshot.summaries, snapshot.rollbackMarker, snapshot.flags]);
        const hash = digest([metadata, chunkHashes]);
        if (hash !== previous?.hash) {
          const priorPrefix = previous?.blocks && previous.count <= events.length ?
            (previous.count === events.length ? chunkHashes : blocks(events,previous.count)) : undefined;
          const sameKeys = priorPrefix && previous.blocks.length === priorPrefix.length &&
            previous.blocks.every(([keys], i) => keys === priorPrefix[i][0]);
          const delta = [];
          if (sameKeys) {
            for (const [i, [, content]] of priorPrefix.entries()) {
              if (content !== previous.blocks[i][1]) delta.push(...events.slice(i*128,Math.min((i+1)*128,previous.count)));
            }
            for (let i = previous.count; i < events.length; i++) delta.push(events[i]);
          }
          changes.push({ source: { ...source, coverage: snapshot.coverage ?? "partial" },
            summaries: snapshot.summaries, events: sameKeys ? delta : events, replace: !sameKeys,
            ...(snapshot.retainBilled || previous && snapshot.rollbackMarker && snapshot.rollbackMarker !== previous.rollbackMarker ? { retainBilled: true } : {}) });
        }
        state.scopes[id] = { stamp: item.stamp, hash, complete: snapshot.coverage === "complete",
          count: events.length, blocks: chunkHashes,
          rollbackMarker: snapshot.rollbackMarker,
          ...snapshot.flags, ...snapshot.checkpoint };
      }
      const done = start < 0 || start + size >= pending.length;
      state.after = done ? null : page.at(-1);
      if (done) state.audit = (state.audit + 1) % (inventory.size || 1);
      const extra = done && finish ? await finish(state, inventory, previousPublicReceipts) : {};
      if (done) inventory = undefined;
      return { cursor: state, done, changes, ...(first ? { reset: true } : {}),
        ready: { heatmap: false, recap: false, context: false }, ...extra };
    },
  };
}
