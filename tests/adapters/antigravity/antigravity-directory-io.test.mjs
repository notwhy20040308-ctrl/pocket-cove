import assert from "node:assert/strict";
import fs from "node:fs/promises";
import { syncBuiltinESMExports } from "node:module";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { antigravityAdapter } from "../../../gateway/adapters/antigravity/adapter.mjs";

test("unchanged Antigravity directory rows reuse transcript and SQLite previews, then refresh on writes", async t => {
  const root = await fs.mkdtemp(join(tmpdir(), "agy-directory-io-"));
  const brain = join(root, "brain"), id = "directory-export", native = "directory-native";
  const logs = join(brain, id, ".system_generated", "logs");
  const log = join(logs, "transcript.jsonl");
  await Promise.all([fs.mkdir(logs, { recursive: true }), fs.mkdir(join(brain, native), { recursive: true }),
    fs.mkdir(join(root, "conversations"))]);
  const created_at = new Date().toISOString();
  const line = (step_index, content) => JSON.stringify({ step_index, content, created_at,
    source: "MODEL", type: "PLANNER_RESPONSE", status: "DONE" }) + "\n";
  await fs.writeFile(log, line(1, "First export"));
  const databaseFile = join(root, "conversations", native + ".db");
  const db = new DatabaseSync(databaseFile);
  db.exec("PRAGMA journal_mode=WAL; CREATE TABLE trajectory_meta(cascade_id); " +
    "CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type,status,metadata,step_payload)");
  db.prepare("INSERT INTO trajectory_meta VALUES (?)").run(native);
  const insert = db.prepare("INSERT INTO steps VALUES (?,15,3,NULL,?)");
  const payload = text => Buffer.concat([Buffer.from([0xa2, 1, text.length + 2, 0x42, text.length]), Buffer.from(text)]);
  insert.run(1, payload("First database"));
  let bytes = 0, sqliteReads = 0;
  const originalOpen = fs.open, originalPrepare = DatabaseSync.prototype.prepare;
  t.mock.method(fs, "open", async (file, ...args) => {
    const handle = await originalOpen(file, ...args);
    if (file === log) {
      const read = handle.read.bind(handle);
      handle.read = async (...values) => {
        const result = await read(...values);
        bytes += result.bytesRead;
        return result;
      };
    }
    return handle;
  });
  syncBuiltinESMExports();
  t.mock.method(DatabaseSync.prototype, "prepare", function(sql) {
    if (/\bFROM (steps|trajectory_meta)\b/i.test(sql)) sqliteReads++;
    return originalPrepare.call(this, sql);
  });
  const adapter = antigravityAdapter({ stateDir: root, antigravityBrain: brain, antigravityUsageSnapshot: null });
  t.after(async () => {
    adapter.close();
    t.mock.restoreAll();
    syncBuiltinESMExports();
    db.close();
    await fs.rm(root, { recursive: true, force: true });
  });
  const list = async () => Object.fromEntries((await adapter.list(8)).map(row => [row.id.split(":")[1], row.preview]));
  const first = { [id]: "First export", [native]: "First database" };
  assert.deepEqual(await list(), first);
  assert.ok(bytes > 0 && sqliteReads > 0);
  bytes = sqliteReads = 0;
  for (const result of await Promise.all([list(), list(), list()])) assert.deepEqual(result, first);
  assert.deepEqual([bytes, sqliteReads], [0, 0]);
  await fs.appendFile(log, line(2, "Updated export"));
  insert.run(2, payload("Updated database"));
  assert.deepEqual(await list(), { [id]: "Updated export", [native]: "Updated database" });
  assert.ok(bytes > 0 && sqliteReads > 0);
});
