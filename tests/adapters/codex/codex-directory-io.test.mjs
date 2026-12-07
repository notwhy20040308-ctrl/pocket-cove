import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { codexAdapter } from "../../../gateway/adapters/codex/adapter.mjs";
import { codexDatabaseSource } from "../../../gateway/adapters/codex/database-source.mjs";

test("Codex directory reuses parsed rollout tails across refreshes and notices changed files", async t => {
  const home = await mkdtemp(join(tmpdir(), "codex-directory-io-"));
  const id = "12345678-0000-4000-8000-0123456789ab";
  const file = join(home, "sessions", "child.jsonl");
  await mkdir(join(home, "sessions"));
  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,updated_at INT,preview TEXT,rollout_path TEXT,archived INT,source TEXT)");
  db.prepare("INSERT INTO threads VALUES(?, '', 1, '', ?, 0, 'subagent')").run(id, file);
  t.after(() => db.close());
  const at = new Date().toISOString();
  const reply = (id, text) => JSON.stringify({ timestamp: at, type: "response_item",
    payload: { id, type: "message", role: "assistant", content: [{ type: "output_text", text }] } }) + "\n";
  const user = JSON.stringify({ timestamp: at, type: "response_item",
    payload: { id: "user", type: "message", role: "user", content: [{ type: "input_text", text: "Initial topic" }] } }) + "\n";
  await writeFile(file, user + reply("first", "original"));
  const config = { codexHome: home };
  const data = codexDatabaseSource(config);
  const rollout = data.rolloutReader.bind(data);
  const dbPrepare = data.read().prepare.bind(data.read());
  let queries = 0;
  data.read().prepare = (sql) => {
    if (/FROM threads|FROM thread_spawn_edges/i.test(sql)) queries++;
    return dbPrepare(sql);
  };
  let bytes = 0;
  data.rolloutReader = path => {
    const reader = rollout(path);
    return { ...reader, async open() {
      const handle = await reader.open();
      return { ...handle, async read(...args) {
        const result = await handle.read(...args);
        bytes += result.bytesRead;
        return result;
      } };
    } };
  };
  const adapter = codexAdapter(config, undefined, undefined, data);
  t.after(async () => { adapter.close(); data.close(); await rm(home, { recursive: true, force: true }); });
  const catalogue = async () => (await adapter.list(10, { includeSubagents: true })).find(row => row.id === "codex:" + id);
  assert.equal((await catalogue()).preview, "original");
  assert.equal((await catalogue()).cleanedFirstPrompt, "Initial topic");
  assert.ok(bytes > 0);
  assert.ok(queries > 0);
  bytes = queries = 0;
  for (const row of await Promise.all([catalogue(), catalogue(), catalogue()])) assert.equal(row.preview, "original");
  assert.equal(bytes, 0);
  assert.equal(queries, 0);
  db.prepare("UPDATE threads SET title='Edited title' WHERE id=?").run(id);
  assert.equal((await catalogue()).platformTitle, "Edited title");
  assert.ok(queries > 0);
  await appendFile(file, reply("second", "appended preview"));
  assert.equal((await catalogue()).preview, "appended preview");
  assert.ok(bytes > 0);
});
