import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setImmediate as nextTurn } from "node:timers/promises";
import test from "node:test";
import { readAgySqlite } from "../gateway/adapters/antigravity/sqlite-fallback.mjs";
import { createCodexUsage } from "../gateway/adapters/codex/usage.mjs";
import { sessionTurnActions } from "../gateway/application/turn-actions.mjs";

test("a long Antigravity scan serves another event and keeps its original WAL snapshot", async t => {
  const root = await mkdtemp(join(tmpdir(), "agy-usage-scan-"));
  const file = join(root, "trajectory.db");
  const writer = new DatabaseSync(file);
  t.after(async () => { writer.close(); await rm(root, { recursive: true, force: true }); });
  writer.exec(`PRAGMA journal_mode=WAL;
    CREATE TABLE trajectory_meta(cascade_id);
    INSERT INTO trajectory_meta VALUES('fixture');
    CREATE TABLE steps(idx INTEGER PRIMARY KEY,step_type,status,metadata);
    CREATE TABLE gen_metadata(idx INTEGER PRIMARY KEY,data);
    WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<16000)
    INSERT INTO steps SELECT i,3,3,NULL FROM n;`);
  const changed = nextTurn().then(() => writer.exec("INSERT INTO steps VALUES(16001,23,3,NULL)"));
  const scan = await readAgySqlite(file, "fixture");
  assert.equal(writer.prepare("SELECT max(idx) AS idx FROM steps").get().idx, 16001);
  assert.equal(scan.compactionCount, 0);
  await changed;
  assert.equal((await readAgySqlite(file, "fixture")).compactionCount, 1);
});

test("Codex heatmap lets foreground work run between receipts and retains every measurement", async () => {
  const records = Array.from({ length: 64 }, (_, stepId) => ({ atMs: 1, step: { stepId, promptTokens: 2 } }));
  const usage = createCodexUsage({}, { readUsage: async () => ({ records, complete: true, failed: 0 }) });
  let first = true, serviced = false, observed = false;
  const localDate = () => {
    if (first) {
      first = false;
      setImmediate(() => { serviced = true; });
      const until = performance.now() + 10;
      while (performance.now() < until) { /* Model an expensive first receipt. */ }
    } else if (serviced) observed = true;
    return "2026-12-05";
  };
  const result = await usage.readHeatmap("2026-12-05", "2026-12-05", { localDate });
  assert.equal(observed, true);
  assert.deepEqual(result.points, [{ date: "2026-12-05", measuredRequests: 64, inputTokens: 128 }]);
});

test("latest turn actions read the native head while the displayed history page is outstanding", async () => {
  let started = false;
  const latest = { id: "ag-3", turnId: "ag-3", role: "user", text: "fixture" };
  const actions = sessionTurnActions({ id: "fixture", peer: {}, platform: {
    capabilities: { turnActions: { retryTurn: true } },
    session: {
      async page() {
        await nextTurn();
        assert.equal(started, true);
        return { session: { writable: true }, messages: [latest] };
      },
      async turnActionFacts() { started = true; return { head: latest.id, latest }; },
    },
  } });
  assert.deepEqual((await actions.read()).input, { messageId: latest.id, text: latest.text });
});
