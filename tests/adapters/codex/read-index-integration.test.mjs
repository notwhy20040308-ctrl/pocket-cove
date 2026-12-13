import assert from "node:assert/strict";
import { once } from "node:events";
import { appendFile, mkdir, mkdtemp, open, rm, stat, truncate, utimes, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import test from "node:test";
import { codexAdapter } from "../../../gateway/adapters/codex/adapter.mjs";
import { codexDatabaseSource } from "../../../gateway/adapters/codex/database-source.mjs";
import { createCodexPlatform } from "../../../gateway/adapters/codex/index.mjs";
import { searchSessionMessages } from "../../../gateway/application/session-search.mjs";
import { sessionRoutes } from "../../../gateway/http/session-routes.mjs";
import { sha } from "../../../gateway/shared/common.mjs";
import { openReadIndex } from "../../../gateway/storage/read-index/index.mjs";
import { createIoMeter } from "../../helpers/io-meter.mjs";

const KiB = 1024;
const MiB = 1024 * KiB;
const id = "codex-index-test";
const key = "codex:" + id;
const timestamp = "2026-12-11T00:00:00.000Z";
const row = (type, payload) => JSON.stringify({ type, timestamp, payload }) + "\n";
const event = (type, turn_id, fields) => row("event_msg", { type, turn_id, ...fields });
const item = (type, fields) => row("response_item", { type, ...fields });
const message = (role, id, text) => item("message", { id, role, content: [
  { type: role === "user" ? "input_text" : "output_text", text },
] });
const call = (call_id, name = "exec_command", args = { cmd: "git status --short" }) =>
  item("function_call", { call_id, name, arguments: JSON.stringify(args) });
const result = (call_id, output = "Process exited with code 0\nOutput:\nclean") =>
  item("function_call_output", { call_id, output });
const smallTurn = (turnId, anchor, text) => event("task_started", turnId)
  + message("user", turnId + "-input", "Please check")
  + call(turnId + "-call") + result(turnId + "-call")
  + message("assistant", anchor, text) + event("task_complete", turnId);

function padding(size) {
  const blank = row("event_msg", { type: "token_count", unused: "" });
  const block = row("event_msg", { type: "token_count", unused: "p".repeat(4 * KiB - Buffer.byteLength(blank)) });
  const blocks = Math.floor((size - Buffer.byteLength(blank)) / (4 * KiB));
  return block.repeat(blocks) +
    row("event_msg", { type: "token_count", unused: "p".repeat(size - blocks * 4 * KiB - Buffer.byteLength(blank)) });
}

async function makeHome(home, contents, filename = "rollout.jsonl", threadId = id, archived = 0) {
  const sessions = join(home, archived ? "archived_sessions" : "sessions");
  const file = join(sessions, filename);
  await mkdir(sessions, { recursive: true });
  await writeFile(file, contents);
  const native = new DatabaseSync(join(home, "state_5.sqlite"));
  try {
    native.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,rollout_path TEXT,updated_at INT,preview TEXT,archived INT,cwd TEXT)");
    native.prepare("INSERT INTO threads VALUES(?, '', ?, 1, '', ?, ?)").run(threadId, file, archived, home);
  } finally {
    native.close();
  }
  return file;
}

async function fixture(t, contents, { mode = "index", filename, threadId = id, archived, files, desktop } = {}) {
  const home = await mkdtemp(join(tmpdir(), "codex-read-index-"));
  const file = await makeHome(home, contents, filename, threadId, archived);
  const config = { codexHome: home, stateDir: home,
    ...(desktop && { codexNativeDesktop: { sessions: [threadId],
      controlFile: join(home, "control.json"), tokenFile: join(home, "token") } }) };
  const source = codexDatabaseSource(config);
  const db = openReadIndex({ path: join(home, "read-index.sqlite"), mode });
  const meter = createIoMeter();
  let beforeOpen;
  source.rolloutReader = path => meter.wrapReader({
    stat: options => stat(path, options),
    async open() {
      if (beforeOpen) {
        const action = beforeOpen;
        beforeOpen = undefined;
        await action();
      }
      return open(path, "r");
    },
  });
  const adapters = [];
  function createAdapter(readIndex = db) {
    const adapter = codexAdapter(config, files, undefined, source, undefined, { readIndex });
    adapters.push(adapter);
    return adapter;
  }
  t.after(async () => {
    for (const adapter of adapters) await adapter.close();
    source.close();
    await db?.close();
    await rm(home, { recursive: true, force: true });
  });
  function peer(adapter) {
    return { searchMessages: (query, opts) => adapter.searchMessages(threadId, query, opts) };
  }
  const adapter = createAdapter();
  return { home, file, db, meter, adapter, createAdapter,
    onNextOpen: action => { beforeOpen = action; },
    search: (query, opts) => searchSessionMessages(peer(adapter), query, opts),
    tools: anchor => adapter.tools(threadId, anchor) };
}

async function serveSession(t, adapter) {
  const shutdown = new AbortController();
  const routes = sessionRoutes({
    config: { appKey: "fixture" }, gatewayId: "fixture", shutdown: shutdown.signal,
    sessionCommands: { lookup: () => false },
    coordination: { peer(sessionKey) {
      assert.equal(sessionKey, key);
      return {
        searchMessages: (query, options) => adapter.searchMessages(id, query, options),
        tools: anchor => adapter.tools(id, anchor),
      };
    } },
  });
  const server = createServer((req, res) => {
    routes.handle(req, res, new URL(req.url, "http://localhost"))
      .catch(error => res.writeHead(error.status ?? 500).end(error.message));
  }).listen(0, "127.0.0.1");
  t.after(() => {
    shutdown.abort();
    return new Promise(resolve => server.close(resolve));
  });
  await once(server, "listening");
  const base = `http://127.0.0.1:${server.address().port}/api/agents/sessions/${encodeURIComponent(key)}`;
  return async path => {
    const response = await fetch(base + path);
    assert.equal(response.status, 200);
    return response.json();
  };
}

test("warm Codex search reads zero rollout bytes for English, trigram CJK and two-character CJK", async t => {
  const first = smallTurn("first", "first-reply", "先做全量读，然后运行 assembleRelease。");
  const unrelated = Array.from({ length: 1500 }, (_, i) =>
    message("assistant", "unrelated-" + i, "An unrelated output from the build " + i)).join("");
  const filler = padding(24 * MiB - Buffer.byteLength(unrelated)) + unrelated;
  const user = message("user", undefined, "全量读取决于 assembleRelease");
  const f = await fixture(t, first + filler + user);
  const get = await serveSession(t, f.adapter);
  const userAnchor = "codex-" + Buffer.byteLength(first + filler);
  await get("/messages/search?q=assembleRelease");
  assert.ok(f.meter.totalBytesRead >= 24 * MiB);
  assert.ok(f.meter.maxSingleReadBytes <= 256 * KiB);
  const elapsed = [];
  for (let repeat = 0; repeat < 5; repeat++) {
    for (const query of ["assembleRelease", "全量读", "全量"]) {
      f.meter.reset();
      const start = performance.now();
      const actual = await get("/messages/search?limit=1&q=" + encodeURIComponent(query));
      elapsed.push(performance.now() - start);
      assert.deepEqual(actual, {
        ok: true, sessionId: key, query,
        totalMatched: 2, truncated: true, matches: [{
          messageId: userAnchor, role: "user", createdAt: timestamp, snippet: "全量读取决于 assembleRelease",
          matchStart: query === "assembleRelease" ? 7 : 0, matchLength: query.length,
        }],
      });
      assert.equal(f.meter.totalBytesRead, 0);
    }
  }
  t.diagnostic(`15 warm searches, ${Math.min(...elapsed).toFixed(2)}–${Math.max(...elapsed).toFixed(2)} ms, 0 rollout bytes each`);
  assert.ok(Math.max(...elapsed) < 50, "every warm search must finish in under 50 ms");
  assert.deepEqual(await f.search("assembleRelease", { limit: 1, stopAtFirstMatch: true }), {
    ...(await f.search("assembleRelease", { limit: 1 })), totalMatched: 1, truncated: false,
  });
});

test("indexed tools read exactly the selected turn, and a 4 KiB delta grows then closes an open turn", async t => {
  const selected = smallTurn("selected", "selected-reply", "Selected turn");
  const filler = padding(24 * MiB);
  const prefix = event("task_started", "live") + message("user", "live-user", "Live turn") + call("live-call");
  const f = await fixture(t, selected + filler + prefix);
  const get = await serveSession(t, f.adapter);
  await f.search("Live turn");
  f.meter.reset();
  const recorded = await get("/turns/selected-reply/tools");
  assert.equal(recorded.availability, "recorded");
  assert.equal(recorded.complete, true);
  assert.deepEqual(recorded.tools.map(tool => [tool.id, tool.name, tool.status]), [["selected-call", "exec_command", "returned"]]);
  assert.equal(f.meter.totalBytesRead, Buffer.byteLength(selected));
  t.diagnostic(`tool drawer read ${f.meter.totalBytesRead} B in the selected turn`);
  const live = await f.tools("live-user");
  assert.equal(live.availability, "partial");
  assert.equal(live.complete, false);

  const finish = result("live-call") + message("assistant", "new-reply", "Immediately searchable")
    + event("task_complete", "live");
  const delta = padding(4 * KiB - Buffer.byteLength(finish)) + finish;
  await appendFile(f.file, delta);
  f.meter.reset();
  assert.deepEqual((await f.search("Immediately searchable")).matches.map(hit => hit.messageId), ["new-reply"]);
  assert.ok(f.meter.totalBytesRead >= 4 * KiB && f.meter.totalBytesRead <= 16 * KiB);
  t.diagnostic(`4 KiB append ingested in ${f.meter.totalBytesRead} B`);
  f.meter.reset();
  const complete = await f.tools("live-user");
  assert.equal(complete.availability, "recorded");
  assert.equal(complete.complete, true);
  assert.deepEqual(complete.tools.map(tool => [tool.id, tool.status]), [["live-call", "returned"]]);
  assert.equal(f.meter.totalBytesRead, Buffer.byteLength(prefix + delta));
});

test("rollback removes multiple turns incrementally, including an unfinished notice receipt", async t => {
  const keep = smallTurn("keep", "keep-reply", "Roll back check kept");
  const drop = smallTurn("drop", "drop-reply", "Roll back check dropped");
  const openTurn = event("task_started", "open") + message("user", "open-user", "Roll back check pending") +
    call("notice", "send_message_to_user_async", { message: "Also visible in search" });
  const f = await fixture(t, keep + padding(24 * MiB) + drop + openTurn);
  assert.equal((await f.search("Also visible")).totalMatched, 0);
  await appendFile(f.file, result("notice", '{"accepted":true}'));
  assert.deepEqual((await f.search("Also visible")).matches.map(hit => hit.messageId), ["codex-notice-notice"]);
  assert.equal((await f.tools("codex-notice-notice")).availability, "partial");
  const rollback = event("thread_rolled_back", undefined, { num_turns: 2, id: "rewind" });
  await appendFile(f.file, rollback);
  f.meter.reset();
  assert.deepEqual((await f.search("Roll back check")).matches.map(hit => hit.messageId), ["keep-reply"]);
  assert.equal((await f.search("Also visible")).totalMatched, 0);
  assert.ok(f.meter.totalBytesRead < KiB);
  await appendFile(f.file, rollback);
  assert.deepEqual((await f.search("Roll back check")).matches.map(hit => hit.messageId), ["keep-reply"]);
});

test("restarting the adapter resumes an open turn from the stored coordinates", async t => {
  const prefix = event("task_started", "live") + message("user", "live-user", "Open turn")
    + call("persisted-call");
  const f = await fixture(t, padding(24 * MiB) + prefix);
  await f.search("Open turn");
  const restarted = f.createAdapter();
  const delta = result("persisted-call") + message("assistant", "after-restart", "Appended after restart")
    + event("task_complete", "live");
  await appendFile(f.file, delta);
  f.meter.reset();
  assert.equal((await restarted.searchMessages(id, "Appended after restart")).matches[0]?.messageId, "after-restart");
  assert.ok(f.meter.totalBytesRead <= Buffer.byteLength(delta) + 64);
  f.meter.reset();
  const tools = await restarted.tools(id, "live-user");
  assert.equal(tools.complete, true);
  assert.deepEqual(tools.tools.map(tool => [tool.id, tool.status]), [["persisted-call", "returned"]]);
  assert.equal(f.meter.totalBytesRead, Buffer.byteLength(prefix + delta));
});

test("truncation and same-size in-place rewrites replace the affected index without stale hits", async t => {
  const keep = smallTurn("keep", "keep-reply", "Persistent result");
  const drop = smallTurn("drop", "drop-reply", "Removed old result");
  const f = await fixture(t, keep + padding(24 * MiB) + drop);
  assert.equal((await f.search("Removed old")).totalMatched, 1);
  await truncate(f.file, Buffer.byteLength(keep));
  f.meter.reset();
  assert.equal((await f.search("Removed old")).totalMatched, 0);
  assert.equal(f.meter.totalBytesRead, Buffer.byteLength(keep));
  const before = await stat(f.file);
  const rewrite = keep.replace("Persistent", "Corrected!");
  await writeFile(f.file, rewrite, { flag: "r+" });
  await utimes(f.file, before.atime, new Date(before.mtimeMs + 60_000));
  const after = await stat(f.file);
  assert.equal(after.ino, before.ino);
  assert.equal(after.size, before.size);
  assert.equal((await f.search("Corrected!")).matches[0]?.messageId, "keep-reply");
  assert.equal((await f.search("Persistent")).totalMatched, 0);
});

test("a rewrite between range lookup and read marks the locator stale and returns only the native turn", async t => {
  const old = smallTurn("old", "same-anchor", "Before rewrite");
  const fresh = smallTurn("fresh", "same-anchor", "After rewrite");
  const filler = padding(24 * MiB);
  const f = await fixture(t, old + filler);
  await f.search("Before rewrite");
  const indexed = f.createAdapter({ ...f.db, locateTurnRange(sessionKey, anchor) {
    const range = f.db.locateTurnRange(sessionKey, anchor);
    f.onNextOpen(() => writeFile(f.file, filler + fresh));
    return range;
  } });
  const actual = await indexed.tools(id, "same-anchor");
  assert.equal(actual.complete, true);
  assert.deepEqual(actual.tools.map(tool => tool.id), ["fresh-call"]);
  assert.equal(f.db.getWatermark(key)?.state, "stale");
  assert.equal((await f.search("Before rewrite")).totalMatched, 0);
  assert.equal((await f.search("After rewrite")).matches[0]?.messageId, "same-anchor");
});

test("shadow warms the real index and still serves legacy results, while legacy never enters the index", async t => {
  const contents = smallTurn("first", "first-reply", "Original text") + padding(24 * MiB)
    + event("thread_rolled_back", undefined, { num_turns: 1 });
  const f = await fixture(t, contents, { mode: "shadow" });
  assert.equal((await f.search("Original text")).matches[0]?.messageId, "first-reply");
  const deadline = performance.now() + 5000;
  while (!f.db.getWatermark(key) && performance.now() < deadline) await delay(10);
  assert.equal(f.db.getWatermark(key)?.state, "ready");
  assert.deepEqual(f.db.searchSession(key, "Original text"), []);
  assert.equal((await f.tools("first-reply")).tools[0]?.id, "first-call");
  let indexReads = 0;
  const forbidden = new Proxy({ mode: "legacy" }, { get(target, name) {
    if (name === "mode") return target.mode;
    indexReads++;
    throw new Error("legacy called read index");
  } });
  const legacy = f.createAdapter(forbidden);
  f.meter.reset();
  assert.equal((await legacy.searchMessages(id, "Original text")).matches[0]?.messageId, "first-reply");
  assert.equal((await legacy.tools(id, "first-reply")).tools[0]?.id, "first-call");
  assert.ok(f.meter.totalBytesRead >= 24 * MiB);
  assert.equal(indexReads, 0);
});

test("desktop snapshot matches take precedence and deduplicate persisted messages", async t => {
  const f = await fixture(t, smallTurn("first", "saved", "Common persisted"), { desktop: true });
  f.adapter.desktop.previousReply = async () => ({ threadId: id, items: [
    { itemId: "live", turnId: "first", text: "Common live", at: "2026-12-11T00:00:02.000Z" },
    { itemId: "saved", turnId: "first", text: "Common retained", at: "2026-12-11T00:00:01.000Z" },
  ] });
  const hits = (await f.search("Common")).matches;
  assert.deepEqual(hits.map(hit => [hit.messageId, hit.snippet]), [["live", "Common live"], ["saved", "Common retained"]]);
});

test("indexed search keeps raw and display snippets and desktop attachment names", async t => {
  const contents = message("user", "attached", "【AgentPocket P-ABC】\nwith attachment")
    + message("assistant", "reply", "<USER_REQUEST>Normalized\n display</USER_REQUEST><ADDITIONAL_METADATA>internal marker</ADDITIONAL_METADATA>");
  const f = await fixture(t, contents, { files: {
    desktop: (_scope, _text, reference) => reference === "P-ABC"
      ? { text: "with attachment", attachments: [{ name: "indexed-image.png" }] } : undefined,
  } });
  assert.equal((await f.search("Normalized display")).matches[0]?.snippet, "Normalized display");
  assert.equal((await f.search("internal marker")).totalMatched, 0);
  assert.match((await f.search("internal marker", { sanitize: false })).matches[0]?.snippet, /internal marker/);
  assert.equal((await f.search("indexed-image")).matches[0]?.messageId, "attached");
});

test("continued and archived rollouts keep searching their original history", async t => {
  const uuid = "01940000-0000-7000-8000-000000000001";
  const childId = "01940000-0000-7000-8000-000000000002";
  const date = new Date(Number.parseInt(uuid.replaceAll("-", "").slice(0, 12), 16)).toISOString().slice(0, 10);
  const withOrdinal = (ordinal, json) => JSON.stringify({ ordinal, ...JSON.parse(json) }) + "\n";
  const parent = withOrdinal(0, row("session_meta", { id: uuid, history_mode: "paginated" }))
    + withOrdinal(1, message("assistant", "parent", "parent-only keyword"));
  const child = withOrdinal(2, row("session_meta", { id: uuid, history_mode: "paginated",
    history_base: { thread_id: uuid, end_ordinal_exclusive: 2, end_byte_offset: Buffer.byteLength(parent) } }))
    + withOrdinal(3, message("assistant", "child", "child-only keyword"));
  const f = await fixture(t, child, { threadId: uuid, filename: "rollout-" + date + "T00-00-00-" + uuid + "_" + childId + ".jsonl" });
  const folder = join(f.home, "sessions", ...date.split("-"));
  await mkdir(folder, { recursive: true });
  await writeFile(join(folder, "rollout-" + date + "T00-00-00-" + uuid + ".jsonl"), parent);
  assert.equal((await f.search("parent-only")).matches[0]?.messageId, "parent");
  assert.equal((await f.search("child-only")).matches[0]?.messageId, "child");
  assert.equal(f.db.getWatermark("codex:" + uuid), undefined);
  const archived = await fixture(t, message("assistant", "archive", "archive-only keyword"), { archived: 1 });
  assert.equal((await archived.search("archive-only")).matches[0]?.messageId, "archive");
  assert.equal(archived.db.getWatermark(key), undefined);
});

test("managed and desktop platform searches use separate index keys for the same native ID", async t => {
  const root = await mkdtemp(join(tmpdir(), "codex-read-managed-"));
  const desktop = join(root, "desktop");
  const managed = join(root, "managed");
  await makeHome(desktop, message("user", "input", "shared keyword desktop"));
  await makeHome(managed, message("user", "input", "shared keyword managed"));
  const db = openReadIndex({ path: join(root, "read-index.sqlite") });
  const platform = createCodexPlatform({ codexHome: desktop, codexManagedHome: managed,
    stateDir: join(root, "gateway"), codexExe: process.execPath }, { readIndex: db });
  t.after(async () => {
    await platform.close();
    await db.close();
    await rm(root, { recursive: true, force: true });
  });
  const managedKey = "managed-" + sha(process.platform === "win32" ? managed.toLowerCase() : managed).slice(0, 12) + "-" + id;
  for (const [native, expected] of [[id, "desktop"], [managedKey, "managed"]]) {
    const actual = await platform.session.searchMessages(native, "shared keyword");
    assert.equal(actual.matches[0]?.snippet, "shared keyword " + expected);
    assert.equal(db.getWatermark("codex:" + native)?.state, "ready");
  }
});
