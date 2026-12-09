import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { agId, fixture, local, path, response } from "./fixture.mjs";

test("Antigravity history cursor reads stored messages while the owner is unavailable", async t => {
  const hits = [];
  let stalled = false;
  const owner = await local((req, res) => {
    const method = req.url.split("/").at(-1);
    hits.push(method);
    if (stalled) return;
    response(res, 200, { trajectorySummaries: { [agId]: { status: "CASCADE_RUN_STATUS_IDLE", stepCount: 13 } } });
  });
  t.after(owner.close);
  const apm = await local((req, res) => {
    hits.push(req.url);
    response(res, 200, { schemaVersion: 1, available: true, projects: [], tasks: [], bindings: [] });
  });
  t.after(apm.close);
  const f = await fixture(t);
  const connectionFile = join(f.root, "history-owner.json");
  const apmConnectionFile = join(f.root, "apm-connection.json");
  await writeFile(connectionFile, JSON.stringify({
    pid: process.pid, httpPort: Number(new URL(owner.url).port), csrfToken: "fixture", lsVersion: "2.50.1",
  }));
  await writeFile(apmConnectionFile, JSON.stringify({ url: apm.url, token: "synthetic-token" }));
  const start = () => f.start({ apmConnectionFile, antigravityAgentApi: { connectionFile, sessions: [agId] } });
  const messages = path("antigravity:" + agId);
  async function read(route) {
    const result = await f.fetcher(route);
    assert.equal(result.status, 200);
    return result.json();
  }
  await f.close();
  await start();
  const head = await read(messages + "?limit=1");
  assert.deepEqual(head.messages.map(m => m.text), ["Antigravity answer"]);
  assert.equal(head.session.writable, true);
  assert.ok(head.nextBefore);
  assert.ok(hits.includes("GetAllCascadeTrajectories"));
  assert.ok(hits.includes("/api/integration/project-state"));
  await read(path("antigravity:" + agId, "slash-commands"));

  const cursor = messages + "?limit=1&before=" + encodeURIComponent(head.nextBefore);
  const samples = [];
  const before = hits.length;
  for (let trial = 0; trial < 5; trial++) {
    await f.close();
    await start();
    stalled = trial === 0;
    const calls = hits.length;
    const started = performance.now();
    const older = await read(cursor);
    samples.push({ ms: Math.round(performance.now() - started), requests: hits.length - calls });
    assert.deepEqual(older.messages.map(m => m.text), ["Antigravity question"]);
    assert.equal(older.nextBefore, null);
    assert.equal(older.session.writable, false);
  }
  await delay(30);
  t.diagnostic(JSON.stringify(samples));
  assert.deepEqual(hits.slice(before), []);
});
