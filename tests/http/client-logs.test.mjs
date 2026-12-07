import assert from "node:assert/strict";
import { mkdtemp, readFile, readdir, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import test from "node:test";
import { clientLogStore } from "../../gateway/storage/client-logs.mjs";
import { clientLogsPath, maxRequest, permitted, requestLimit } from "../../gateway/contracts/mobile-routes.mjs";
import { fixture } from "../e2e/gateway/fixture.mjs";

async function directory(t) {
  const dir = await mkdtemp(join(tmpdir(), "pocket-client-logs-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  return dir;
}

test("same-second snapshots retain the ten newest bodies per device across restart", async t => {
  const dir = await directory(t);
  const clock = () => new Date("2026-12-05T07:15:29Z");
  const save = clientLogStore(dir, clock);
  const other = await save({ deviceId: "Pad.2", content: "other" });
  const snapshots = await Promise.all(Array.from({ length: 14 }, (_, i) =>
    save({ deviceId: "Pad", content: "帧 " + i + "\r\n" })));
  const last = await clientLogStore(dir, clock)({ deviceId: "Pad", content: "最新\r\n" });
  assert.equal(last.mode, "snapshot");
  assert.equal(last.receivedAt, clock().toISOString());
  assert.equal(last.bytes, Buffer.byteLength("最新\r\n"));
  assert.equal(basename(snapshots[0].savedPath), "Pad-snapshot-20261205-071529.log");
  const retained = (await readdir(dir)).filter(n => n.startsWith("Pad-snapshot-"));
  assert.deepEqual(new Set(retained), new Set([...snapshots.slice(5), last].map(r => basename(r.savedPath))));
  assert.equal(await readFile(other.savedPath, "utf8"), "other");
  assert.deepEqual(await readFile(join(dir, "Pad-latest.log")), await readFile(last.savedPath));
});

test("stream appends exact UTF-8 bytes and rotates a whole batch before exceeding 2 MiB", async t => {
  const dir = await directory(t);
  const save = clientLogStore(dir, () => new Date("2026-12-05T07:15:29Z"));
  const stream = content => save({ mode: "stream", appVersion: "1.0", versionCode: 310, deviceModel: "QA Pad", content });
  const a = await stream("首行");
  const head = await readFile(a.savedPath, "utf8");
  assert.match(head, /^\[2026-12-05T07:15:29.000Z\].*"versionCode":310.*\n首行\n$/);
  assert.equal(a.bytes, Buffer.byteLength(head));
  await Promise.all([stream("second"), stream("third")]);
  assert.match(await readFile(a.savedPath, "utf8"), /首行\n.*\nsecond\n.*\nthird\n$/);
  const chunk = "a".repeat(730000);
  await stream(chunk); await stream(chunk);
  const old = await readFile(a.savedPath);
  const big = await stream(chunk);
  const prev = join(dir, "unknown-live.prev.log");
  assert.deepEqual(await readFile(prev), old);
  assert.equal((await readFile(big.savedPath)).length, big.bytes);
  await stream(chunk);
  const next = await readFile(big.savedPath);
  await stream(chunk);
  assert.deepEqual(await readFile(prev), next);
});

test("authenticated HTTP upload, traversal-safe names, body limits and exact mobile method/path", async t => {
  const dir = await directory(t);
  const f = await fixture(t, { clientLogsDirectory: dir });
  const upload = (obj, path = clientLogsPath) => f.fetcher(path, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(obj) });
  const noKey = await fetch(f.url() + clientLogsPath, { method: "POST", body: '{"content":"x"}' });
  assert.equal(noKey.status, 401);
  assert.deepEqual(await readdir(dir), []);
  for (const id of ["../../escape", "C:\\bad\\id", "NUL.txt", "a".repeat(65)]) {
    const response = await upload({ deviceId: id, content: "frame\r\n掉帧\n" });
    assert.equal(response.status, 200);
    const saved = await response.json();
    assert.equal(saved.ok, true);
    assert.ok(!saved.savedPath.includes("\\"));
    assert.equal(dirname(resolve(saved.savedPath)), resolve(dir));
    assert.match(basename(saved.savedPath), /^[a-zA-Z0-9._-]{1,64}-snapshot-/);
    assert.equal(await readFile(saved.savedPath, "utf8"), "frame\r\n掉帧\n");
  }
  for (const invalid of [{}, { content: "" }, { content: "x", mode: "live" }, { content: 3 }, { content: "x", reason: "bad" }])
    assert.equal((await upload(invalid)).status, 400);
  const limit = 1048576;
  const content = "x".repeat(limit - Buffer.byteLength(JSON.stringify({ content: "" })));
  assert.equal((await upload({ content })).status, 200);
  assert.equal((await upload({ content: content + "x" })).status, 413);
  assert.equal((await upload({ content }, "/m/v1/json/diagnostics/client-logs")).status, 200);
  assert.equal(permitted("POST", clientLogsPath), true);
  assert.equal(requestLimit("POST", clientLogsPath), maxRequest);
  for (const method of ["GET", "PATCH", "DELETE"]) assert.equal(permitted(method, clientLogsPath), false);
  for (const suffix of ["/", "/x", "?a=b"]) assert.equal(permitted("POST", clientLogsPath + suffix), false);
});
