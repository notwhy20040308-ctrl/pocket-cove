import { open } from "node:fs/promises";
import { DatabaseSync } from "node:sqlite";
import { parentPort, workerData } from "node:worker_threads";
import { sha } from "../../shared/common.mjs";
import { readCompactionProjection } from "./compaction-projection.mjs";
import { rolloutIdentity } from "./rollout-source.mjs";
import { largeRecordHeader, finishLargeRecord, parseRecord } from "./telemetry-records.mjs";
import { buildRoundRows, initialRoundState, readRoundRecord } from "./turn-usage-records.mjs";
import { createRoundTables, rolloutAnchor, roundParserVersion, roundSource, sourceChanged } from "./turn-usage-store.mjs";

const db = new DatabaseSync(workerData.cacheFile);
db.exec("PRAGMA temp_store=MEMORY; PRAGMA cache_size=-2000");
createRoundTables(db);
const put = db.prepare("INSERT INTO rounds_facts VALUES(?,?,?,?,?,?) ON CONFLICT DO UPDATE SET turn_id=excluded.turn_id,epoch_id=excluded.epoch_id,payload=excluded.payload");
const find = db.prepare("SELECT payload FROM rounds_facts WHERE session_id=? AND event_id=?");
const anchor = db.prepare("SELECT epoch_id AS epochId FROM rounds_facts WHERE session_id=? AND turn_id=? ORDER BY seq DESC LIMIT 1");
const facts = db.prepare("SELECT payload FROM rounds_facts WHERE session_id=? ORDER BY seq,event_id");
const clearFacts = db.prepare("DELETE FROM rounds_facts WHERE session_id=?");
const clearRows = db.prepare("DELETE FROM rounds_rows WHERE session_id=?");
const putRow = db.prepare("INSERT INTO rounds_rows VALUES(?,?,?)");
const save = db.prepare("INSERT OR REPLACE INTO rounds_source VALUES(?,?,?)");
const recentTurns = db.prepare("SELECT turn_id FROM rounds_facts WHERE session_id=? AND turn_id IS NOT NULL GROUP BY turn_id ORDER BY min(seq) DESC LIMIT ?");
const removeTurn = db.prepare("DELETE FROM rounds_facts WHERE session_id=? AND turn_id=?");
const sliceSize = 128 * 1024;
const passBudget = 8 * 1024 * 1024;

function factStore(id) {
  return {
    get: eventId => {
      const row = find.get(id, eventId);
      return row && JSON.parse(row.payload);
    },
    anchor: turnId => anchor.get(id, turnId),
    put(entry) {
      const old = this.get(entry.eventId);
      if (old) {
        // A repeated ID updates its observation without moving its original attribution.
        entry = { ...entry, sequence: old.sequence, turnId: old.turnId ?? entry.turnId,
          epochId: old.turnId ? old.epochId : entry.epochId, at: old.at,
          ...(old.final?.tokens.basis === "measured" && entry.final?.chars.value === old.final.chars.value ? { final: old.final } : {}) };
      }
      put.run(id, entry.eventId, entry.sequence, entry.turnId, entry.epochId, JSON.stringify(entry));
    },
    rollback: count => {
      for (const row of recentTurns.all(id, count)) removeTurn.run(id, row.turn_id);
    },
  };
}

async function readPass(fd, start, size) {
  const records = [];
  const buffer = Buffer.alloc(sliceSize);
  let lineStart = start;
  let offset = start;
  let fragments = [];
  let length = 0;
  let header;
  function retain(data) {
    if (length === 0) header = largeRecordHeader(data.toString("utf8", 0, 512));
    length += data.length;
    if (length <= sliceSize) fragments.push(Buffer.from(data));
    else fragments = [];
  }
  const deadline = performance.now() + 1000;
  while (offset < size && (offset === start || lineStart === start || offset - start < passBudget && performance.now() < deadline)) {
    const { bytesRead } = await fd.read(buffer, 0, Math.min(size - offset, buffer.length), offset);
    if (!bytesRead) break;
    let left = 0;
    for (let right; (right = buffer.subarray(0, bytesRead).indexOf(10, left)) !== -1; left = right + 1) {
      retain(buffer.subarray(left, right));
      const end = offset + right;
      let record;
      if (length <= sliceSize) record = parseRecord(Buffer.concat(fragments).toString("utf8"));
      else if (header) {
        if (header.type === "compacted" || header.kind === "message" || header.kind === "agent_message") {
          record = await readCompactionProjection(fd, lineStart, end);
        }
        if (!record) {
          const tail = Buffer.alloc(Math.min(32768, length));
          if (header.type === "compacted") await fd.read(tail, 0, tail.length, end - tail.length);
          record = finishLargeRecord(header, tail.toString("utf8"));
          if (header.type === "response_item") record.payload.truncated = true;
        }
      }
      if (record) records.push([record, lineStart + 1]);
      lineStart = end + 1;
      fragments = [];
      length = 0;
    }
    retain(buffer.subarray(left, bytesRead));
    offset += bytesRead;
  }
  return { records, offset: lineStart, caughtUp: offset === size };
}

async function advance({ id, file, identity }) {
  const fd = await open(file, "r");
  try {
    const stat = await fd.stat();
    if (rolloutIdentity(stat) !== identity) return { complete: true };
    const { checkpoint, published } = roundSource(db, id);
    const previousSource = checkpoint ?? published;
    const invalidation = await sourceChanged(fd, previousSource, identity, stat);
    const reset = !checkpoint || invalidation || checkpoint.version !== roundParserVersion;
    if (!reset && checkpoint.caughtUp && checkpoint.size === stat.size) return { complete: true };
    const state = reset ? initialRoundState() : checkpoint.state;
    const start = reset ? 0 : checkpoint.offset;
    const pass = await readPass(fd, start, stat.size);
    const latest = await fd.stat();
    if (latest.size < stat.size || latest.size === stat.size && latest.mtimeMs !== stat.mtimeMs) {
      return { complete: false };
    }
    const coverage = {
      version: roundParserVersion, identity, offset: pass.offset, size: stat.size, mtimeMs: stat.mtimeMs,
      anchor: await rolloutAnchor(fd, pass.offset), caughtUp: pass.caughtUp,
    };
    const reason = invalidation || (reset && checkpoint ? "parser_changed" : checkpoint?.reason);
    const prior = invalidation ? undefined : published;
    db.exec("BEGIN IMMEDIATE");
    try {
      if (reset) clearFacts.run(id);
      if (invalidation) clearRows.run(id);
      const store = factStore(id);
      for (const [record, sequence] of pass.records) readRoundRecord(record, state, store, sequence, id);
      let visible = prior;
      if (pass.caughtUp && pass.offset === stat.size && (!prior || pass.offset >= prior.offset)) {
        const events = Array.from(facts.iterate(id), row => JSON.parse(row.payload));
        const rows = buildRoundRows(events);
        const unattributed = events.filter(entry => !entry.turnId);
        clearRows.run(id);
        for (const [ordinal, row] of rows.entries()) putRow.run(id, ordinal, JSON.stringify(row));
        visible = { ...coverage, revision: sha(JSON.stringify([id, identity, stat.size, stat.mtimeMs, roundParserVersion])).slice(0, 24),
          epochs: state.epochs, partial: unattributed.length > 0,
          unattributedOutputTokens: unattributed.reduce((sum, entry) => sum + (entry.kind === "receipt" ? entry.value ?? 0 : 0), 0),
          lastActiveAt: rows[0]?.lastActiveAt ?? null };
      }
      save.run(id, JSON.stringify({ ...coverage, state, reason }), visible ? JSON.stringify(visible) : null);
      db.exec("COMMIT");
    } catch (error) {
      db.exec("ROLLBACK");
      throw error;
    }
    return { complete: pass.caughtUp };
  } finally { await fd.close(); }
}

parentPort.on("message", async job => {
  try { parentPort.postMessage(await advance(job)); }
  catch (error) { parentPort.postMessage({ complete: true, failed: error.code ?? error.name }); }
});
