import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { test } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { fixture, id, local, path, response } from "./fixture.mjs";

test("Codex continuation reads history from disk after reload without contacting Desktop", async t => {
  const f = await fixture(t);
  const route = path("codex:" + id);
  const read = async query => {
    const res = await f.fetcher(route + query);
    assert.equal(res.status, 200);
    return res.json();
  };
  const head = await read("?limit=1");
  assert.deepEqual(head.messages.map(row => row.id), ["m26"]);
  assert.ok(head.nextBefore);
  await f.close();

  const requests = [];
  const initialPendingPoll = Promise.withResolvers();
  const bridge = await local(async (req, res) => {
    if (req.url === "/status") {
      requests.push(req.url);
      response(res, 200, { initialized: true, canArchive: true });
      initialPendingPoll.resolve();
      return;
    }
    const chunks = [];
    for await (const part of req) chunks.push(part);
    const { method } = JSON.parse(Buffer.concat(chunks));
    requests.push(method);
    if (method === "thread/read") {
      await delay(300);
      return response(res, 200, { result: { thread: { id, status: { type: "idle" } } } });
    }
    return response(res, 422, {});
  });
  t.after(bridge.close);
  const controlFile = join(f.root, "history-bridge.json");
  const tokenFile = join(f.root, "history-bridge.token");
  await writeFile(controlFile, JSON.stringify({ port: Number(new URL(bridge.url).port),
    pid: process.pid, nativePid: process.pid }));
  await writeFile(tokenFile, "b".repeat(64));
  await f.start({ pendingPollMs: 60_000, codexNativeDesktop: { controlFile, tokenFile, sessions: [id] } });
  await initialPendingPoll.promise;
  requests.length = 0;

  const started = performance.now();
  const older = await read("?limit=2&before=" + encodeURIComponent(head.nextBefore));
  assert.deepEqual(older.messages.map(row => [row.id, row.text]), [["m24", "message 24"], ["m25", "message 25"]]);
  assert.ok(older.nextBefore);
  t.diagnostic(JSON.stringify({ olderPageMs: Math.round(performance.now() - started), requests }));
  assert.deepEqual(requests.slice(), []);

  const latest = await read("?limit=1");
  assert.deepEqual(latest.messages.map(row => row.id), ["m26"]);
  assert.ok(requests.includes("thread/read"));
});
