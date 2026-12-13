import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { appendFile, mkdtemp, open, rename, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { readConfig } from "../../gateway/config.mjs";
import { readTurnTools } from "../../gateway/adapters/history/tool-trace.mjs";
import { createSessionIngestor, openReadIndex, rangeFetchRecord } from "../../gateway/storage/read-index/index.mjs";

async function fixture(t) {
  const dir = await mkdtemp(join(tmpdir(), "read-index-"));
  const path = join(dir, "read-index.sqlite");
  const handles = [];
  t.after(async () => {
    await Promise.all(handles.map(store => store.close()));
    await rm(dir, { recursive: true, force: true });
  });
  return {
    path,
    file: join(dir, "transcript.jsonl"),
    openIndex(mode) {
      const store = openReadIndex({ path, mode });
      handles.push(store);
      return store;
    },
  };
}

function counted(file) {
  const reads = { bytes: 0, peak: 0 };
  return {
    reads,
    source: {
      stat: options => stat(file, options),
      async open() {
        const fd = await open(file, "r");
        return {
          stat: options => fd.stat(options),
          close: () => fd.close(),
          async read(buffer, offset, length, position) {
            const read = await fd.read(buffer, offset, length, position);
            reads.bytes += read.bytesRead;
            reads.peak = Math.max(reads.peak, length);
            return read;
          },
        };
      },
    },
  };
}

const line = record => JSON.stringify(record) + "\n";
const ids = rows => rows.map(row => row.msg_id);

function ingestWith(store, file, source, options) {
  const { ingest } = createSessionIngestor({ store, ...options });
  return (session_key = "codex:test", project = (record, locator) => record.hide
    ? { hideTurn: record.hide }
    : { seq: locator.byte_offset, msg_id: record.id, turn_id: record.turn, body: record.body }) =>
    ingest({ session_key, platform: "codex", source_path: file, source, project });
}

test("config defaults to index and legacy mode never creates the database", async t => {
  const { path, file } = await fixture(t);
  for (const mode of [undefined, "index", "shadow", "legacy"]) {
    await writeFile(file, JSON.stringify({ appKey: "readIndex_Test-Key.39126", readIndexMode: mode }));
    assert.equal((await readConfig(file)).readIndexMode, mode ?? "index");
  }
  await writeFile(file, JSON.stringify({ appKey: "readIndex_Test-Key.39126", readIndexMode: "unknown" }));
  await assert.rejects(readConfig(file), /readIndexMode/);
  assert.equal(openReadIndex({ path, mode: "legacy" }), undefined);
  await assert.rejects(stat(path), { code: "ENOENT" });
});

test("persistent WAL index searches literal English, CJK and escaped LIKE queries", async t => {
  const { path, file, openIndex } = await fixture(t);
  await writeFile(file, [
    { id: "first", body: '全量读 assembleRelease "[x]" data:image/png;base64,' + "ABCD".repeat(200) },
    { id: "second", body: "UTF-8 " + "好".repeat(7000) + " beyond-cap" },
    { id: "third", body: String.raw`literal %_ \Z ` + "9Aa_".repeat(250) },
    { id: "fourth", body: "literal abQ" },
  ].map(line).join(""));
  const store = openIndex("shadow");
  try { await ingestWith(store, file)(); } finally { await store.close(); }
  const raw = new DatabaseSync(path, { readOnly: true });
  try {
    assert.equal(raw.prepare("PRAGMA journal_mode").get().journal_mode, "wal");
    const bodies = raw.prepare("SELECT body FROM message_fts").all().map(row => row.body);
    assert.ok(bodies.every(body => Buffer.byteLength(body) <= 16 * 1024));
    assert.doesNotMatch(bodies.join(), /data:image|ABCDABCD|9Aa_9Aa_|beyond-cap|\uFFFD/u);
  } finally { raw.close(); }
  const reopened = openIndex();
  const { searchSession } = reopened.reader;
  for (const query of ["全量读", "量读", "量", "assembleRelease", "se", '"[x]"', "[x]"]) {
    assert.deepEqual(ids(searchSession("codex:test", query)), ["first"], query);
  }
  for (const query of ["%_", "\\Z"]) assert.deepEqual(ids(searchSession("codex:test", query)), ["third"]);
  assert.deepEqual(searchSession("codex:test", '" OR * (x)-'), []);
  assert.equal(reopened.getWatermark("codex:test").state, "ready");
});

test("unchanged files read zero bytes and appends commit only complete lines", async t => {
  const { file, openIndex } = await fixture(t);
  const first = line({ id: "a", body: "original " + "字".repeat(110) });
  const next = line({ id: "b", body: "second" });
  await writeFile(file, first + next.slice(0, -2));
  const { source, reads } = counted(file);
  const store = openIndex();
  const ingest = ingestWith(store, file, source, { chunkBytes: 17 });
  await ingest();
  assert.equal(store.getWatermark("codex:test").next_offset, Buffer.byteLength(first));
  assert.equal(store.locateMessage("codex:test", "b"), undefined);
  reads.bytes = 0;
  assert.equal((await ingest()).bytesRead, 0);
  assert.equal(reads.bytes, 0);
  await appendFile(file, next.slice(-2));
  await ingest();
  assert.equal(reads.bytes, 64 + Buffer.byteLength(next));
  assert.equal(store.locateMessage("codex:test", "b").byte_offset, Buffer.byteLength(first));
});

test("append rollback removes locators and search hits without rescanning older rows", async t => {
  const { file, openIndex } = await fixture(t);
  await writeFile(file, line({ id: "a", turn: "old", body: "target" }) +
    line({ id: "b", turn: "keep", body: "target" }));
  const store = openIndex();
  const ingest = ingestWith(store, file);
  await ingest();
  await appendFile(file, line({ hide: "old" }));
  assert.equal((await ingest()).status, "appended");
  assert.deepEqual(ids(store.searchSession("codex:test", "target")), ["b"]);
  assert.equal(store.locateMessage("codex:test", "a"), undefined);
});

test("a 16 MiB append keeps physical reads bounded and indexes the row after an oversized record", async t => {
  const { file, openIndex } = await fixture(t);
  const { source, reads } = counted(file);
  const store = openIndex();
  const ingest = ingestWith(store, file, source);
  await writeFile(file, line({ id: "a", body: "original " + "字".repeat(80) }));
  await ingest();
  const previous = store.getWatermark("codex:test");
  reads.bytes = reads.peak = 0;
  const delta = line({ id: "oversized", body: "x".repeat(16 * 1024 * 1024) }) +
    line({ id: "b", body: "after the oversized row" });
  await appendFile(file, delta);
  assert.equal((await ingest()).status, "appended");
  assert.equal(reads.bytes, Buffer.byteLength(delta) + 64);
  assert.ok(reads.peak <= 256 * 1024);
  assert.equal(store.locateMessage("codex:test", "oversized"), undefined);
  assert.equal(store.getWatermark("codex:test").next_offset, previous.next_offset + Buffer.byteLength(delta));
  assert.deepEqual(ids(store.searchSession("codex:test", "after the")), ["b"]);
});

test("rebuilds replace only the affected session and hide stale rows during projection", async t => {
  const { file, openIndex } = await fixture(t);
  const old = line({ id: "a", body: "before" });
  const replaced = line({ id: "b", body: "after!" });
  await writeFile(file, old);
  const store = openIndex();
  const ingest = ingestWith(store, file);
  await ingest();
  await ingest("other");
  const observer = openIndex();
  await writeFile(file, replaced);
  const run = await ingest("codex:test", (record, locator) => {
    assert.equal(observer.getWatermark("codex:test").state, "rebuilding");
    assert.equal(observer.locateMessage("codex:test", "a"), undefined);
    assert.ok(observer.locateMessage("other", "a"));
    return { seq: locator.byte_offset, msg_id: record.id, body: record.body };
  });
  assert.equal(run.status, "rebuilt");
  assert.deepEqual(ids(store.searchSession("codex:test", "after")), ["b"]);
  await writeFile(file, "");
  assert.equal((await ingest()).status, "rebuilt");
  assert.equal(store.locateMessage("codex:test", "b"), undefined);
  assert.ok(store.locateMessage("other", "a"));
});

test("a grown source with a mismatched tail rebuilds and a failed write cannot publish partial rows", async t => {
  const { file, openIndex } = await fixture(t);
  const store = openIndex();
  const ingest = ingestWith(store, file);
  await writeFile(file, line({ id: "a", body: "A".repeat(100) }));
  await ingest();
  await writeFile(file, line({ id: "b", body: "B".repeat(100) }) + line({ id: "c", body: "new content" }));
  await assert.rejects(ingest("codex:test", (record, { byte_offset }) => ({
    seq: byte_offset, msg_id: record.id, kind: record.id === "c" ? "invalid" : "message",
  })), /CHECK constraint/);
  assert.equal(store.getWatermark("codex:test").state, "stale");
  assert.equal(store.locateMessage("codex:test", "a"), undefined);
  assert.equal(store.locateMessage("codex:test", "b"), undefined);
  assert.equal((await ingest()).status, "rebuilt");
  assert.equal(store.locateMessage("codex:test", "a"), undefined);
  assert.ok(store.locateMessage("codex:test", "b"));
  assert.ok(store.locateMessage("codex:test", "c"));
});

test("record fetch validates JSONL coordinates, native anchor and current file identity", async t => {
  const { file, openIndex } = await fixture(t);
  const first = line({ id: "a", body: "你好" });
  await writeFile(file, first + line({ id: "b", body: "next" }));
  const store = openIndex();
  await ingestWith(store, file)();
  const locator = store.locateMessage("codex:test", "a");
  const read = await rangeFetchRecord(file, locator, { verify: record => record.id === "a" });
  assert.equal(read.ok, true);
  assert.equal(read.line, first.trimEnd());
  assert.deepEqual(read.record, { id: "a", body: "你好" });
  assert.ok(read.bytesRead <= Buffer.byteLength(first) + 1);
  assert.equal((await rangeFetchRecord(file, locator, { verify: () => false })).stale, true);
  assert.equal((await rangeFetchRecord(file, locator, { maxBytes: 4 })).stale, true);
  assert.equal((await rangeFetchRecord(file, { ...locator, byte_offset: 1 })).stale, true);
  await writeFile(file, line({ id: "z", body: "你好" }) + line({ id: "b", body: "next" }));
  assert.equal((await rangeFetchRecord(file, locator)).stale, true);
  await rename(file, file + ".old");
  await writeFile(file, first);
  assert.equal((await rangeFetchRecord(file, locator)).stale, true);
  assert.equal((await ingestWith(store, file)()).status, "rebuilt");
});

test("explicit Codex tool ranges skip locator scans and verify the matched native row", async t => {
  const { file } = await fixture(t);
  const data = [
    { type: "event_msg", payload: { type: "task_started", turn_id: "turn" } },
    { type: "response_item", payload: { type: "function_call", call_id: "call", name: "shell_command", arguments: "{}" } },
    { type: "response_item", payload: { type: "message", role: "assistant", id: "anchor" } },
    { type: "event_msg", payload: { type: "task_complete" } },
  ].map(line).join("");
  const prefix = line({ skip: " ".repeat(8 * 1024 * 1024) });
  await writeFile(file, prefix + data);
  const { source, reads } = counted(file);
  const range = { start: prefix.length, end: prefix.length + data.length, partial: true };
  const result = await readTurnTools(source, "codex", "anchor", {
    range, verifyAnchor: async record => record.payload.id === "anchor",
  });
  assert.equal(result.availability, "partial");
  assert.deepEqual(result.tools.map(tool => tool.id), ["call"]);
  assert.equal(reads.bytes, data.length);
  assert.equal((await readTurnTools(source, "codex", "anchor", { range, verifyAnchor: () => false })).availability, "unavailable");
  assert.equal((await readTurnTools(source, "codex", "anchor", { range: { ...range, end: range.end + 1 } })).availability, "unavailable");
});

test("Antigravity reads a closed indexed turn without scanning the adjacent turns", async t => {
  const { file, openIndex } = await fixture(t);
  const prior = line({ step_index: 1, type: "USER_INPUT", source: "USER_EXPLICIT", content: "prior" });
  const current = [
    { step_index: 2, type: "USER_INPUT", source: "USER_EXPLICIT", content: "current" },
    {
      step_index: 3, type: "PLANNER_RESPONSE", source: "MODEL", status: "DONE",
      tool_calls: [{ id: "only-call", name: "run_command", args: { CommandLine: "git status" } }],
    },
  ].map(line).join("");
  const next = line({ step_index: 4, type: "USER_INPUT", source: "USER_EXPLICIT", content: "next" });
  await writeFile(file, prior + current + next);
  const store = openIndex();
  const { ingest } = createSessionIngestor({ store });
  await ingest({
    session_key: "antigravity:test", platform: "antigravity", source_path: file,
    project(record, { byte_offset }) {
      if (record.step_index === 3) return { seq: byte_offset, msg_id: "ag-3", turn_id: "current", step_index: 3 };
      if (record.step_index === 4) return { turnRange: { turn_id: "current", start: prior.length, end: byte_offset } };
    },
  });
  const range = store.locateTurnRange("antigravity:test", "ag-3");
  const { source, reads } = counted(file);
  const result = await readTurnTools(source, "antigravity", "ag-3", {
    range, verifyAnchor: row => row.step_index === 3,
  });
  assert.equal(result.availability, "recorded");
  assert.equal(result.tools.length, 1);
  assert.equal(reads.bytes, Buffer.byteLength(current));
});
