import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdtemp, rm, unlink, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { desktopControl } from "../../../gateway/adapters/codex/native-control.mjs";

async function fixture(t) {
  const root = await mkdtemp(join(tmpdir(), "codex-native-binding-"));
  t.after(() => rm(root, { recursive: true, force: true }));
  const controlFile = join(root, "bridge-ready.json");
  const tokenFile = join(root, "bridge.auth");
  await writeFile(tokenFile, "f".repeat(64));

  const child = spawn(process.execPath, ["-e", ""], { windowsHide: true });
  assert.deepEqual(await once(child, "exit"), [0, null]);
  assert.throws(() => process.kill(child.pid, 0), { code: "ESRCH" });

  async function endpoint(handler = (req, res) =>
    res.end(JSON.stringify(req.url === "/status" ? { initialized: true } : { result: "owner" }))) {
    const hits = [];
    const server = createServer((req, res) => {
      hits.push(req.url);
      handler(req, res);
    }).listen(0, "127.0.0.1");
    t.after(() => {
      server.closeAllConnections();
      return new Promise(resolve => server.close(resolve));
    });
    await once(server, "listening");
    return { port: server.address().port, hits };
  }

  return {
    control: () => desktopControl({ controlFile, tokenFile }),
    register: value => writeFile(controlFile, JSON.stringify(value)),
    remove: () => unlink(controlFile),
    endpoint,
    deadPid: child.pid,
  };
}

test("dead current and former owners cannot send status or RPC traffic to a reused port", async t => {
  const { control, register, remove, endpoint, deadPid } = await fixture(t);
  const current = await endpoint();
  const former = await endpoint();
  const alive = { pid: process.pid, nativePid: process.pid };
  const dead = { port: current.port, ...alive, pid: deadPid };
  // Persist a genuine verified registration, then let its owner exit.
  const child = spawn(process.execPath, ["-e", "process.stdin.resume()"], { windowsHide: true });
  const childExit = once(child, "exit");
  t.after(() => child.stdin.end());
  await once(child, "spawn");
  const remembered = { port: former.port, ...alive, nativePid: child.pid };
  const bridge = control();
  await register(remembered);
  assert.equal((await bridge.status()).initialized, true);
  child.stdin.end();
  assert.deepEqual(await childExit, [0, null]);
  assert.throws(() => process.kill(child.pid, 0), { code: "ESRCH" });

  await register(dead);
  const attempts = await Promise.allSettled([
    bridge.status(), control().status(),
    bridge.call("thread/read", {}, dead), control().call("thread/read", {}),
  ]);
  assert.deepEqual(current.hits, []);
  assert.deepEqual(former.hits, ["/status"]);
  assert.deepEqual(attempts.map(attempt => attempt.status), Array(4).fill("rejected"));
  assert.equal(attempts[2].reason.code, "CODEX_OWNER_CHANGED");
  assert.equal(attempts[2].reason.deliveryRejected, true);

  await remove();
  await assert.rejects(control().status(), { code: "ENOENT" });
  assert.deepEqual(former.hits, ["/status"]);
});

test("live verified fallback and PID-less current registrations still reach the bridge", async t => {
  const { control, register, remove, endpoint, deadPid } = await fixture(t);
  const current = await endpoint();
  const former = await endpoint();
  const bridge = control();
  const owner = { port: former.port, pid: process.pid, nativePid: process.pid };
  await register(owner);
  assert.equal((await bridge.status()).initialized, true);

  await register({ port: current.port, nativePid: deadPid });
  assert.equal(await control().call("thread/read", {}, owner), "owner");
  await remove();
  assert.equal((await bridge.status()).initialized, true);
  assert.deepEqual(current.hits, []);
  assert.deepEqual(former.hits, ["/status", "/control", "/status"]);

  await register({ port: current.port });
  assert.equal((await bridge.status()).initialized, true);
  assert.equal(await bridge.call("thread/read", {}), "owner");
  assert.deepEqual(current.hits, ["/status", "/control"]);
});

test("a new bridge may add a live reply version while commands still require the captured owner", async t => {
  const { control, register, endpoint } = await fixture(t);
  const old = await endpoint();
  const threadId = "fixture-thread", turnId = "fixture-turn";
  const items = [{ itemId: "fixture-reply", text: "fixture answer" }];
  const next = await endpoint((_req, res) => res.end(JSON.stringify({ threadId, turnId, items, nextVersionField: true })));
  const alive = { pid: process.pid, nativePid: process.pid };
  const former = { ...alive, port: old.port, liveReplyVersion: 1 };
  const bridge = control();
  await register(former);
  assert.equal((await bridge.status()).initialized, true);
  await register({ ...alive, port: next.port, liveReplyVersion: 2 });
  await assert.rejects(bridge.call("thread/queue/add", { threadId }, former),
    { code: "CODEX_OWNER_CHANGED", deliveryRejected: true });
  assert.deepEqual(await bridge.liveReply(threadId, turnId), items);
  assert.deepEqual(old.hits, ["/status"]);
  assert.deepEqual(next.hits, ["/live-reply?threadId=fixture-thread&turnId=fixture-turn"]);
});

test("Desktop status aborts a stalled response body and closes the request", { timeout: 5000 }, async t => {
  const { control, register, endpoint } = await fixture(t);
  const disconnected = Promise.withResolvers();
  const hanging = await endpoint((_req, res) => {
    res.once("close", disconnected.resolve);
    res.writeHead(200, { "content-type": "application/json" });
    res.write('{"initialized":');
  });
  await register({ port: hanging.port, pid: process.pid, nativePid: process.pid });
  const started = performance.now();
  await assert.rejects(control().status());
  assert.ok(performance.now() - started < 2000);
  await disconnected.promise;
  assert.deepEqual(hanging.hits, ["/status"]);
});
