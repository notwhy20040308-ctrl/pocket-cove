import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdir, mkdtemp, rename, rm, stat, utimes, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { createNativeConnection } from "../gateway/adapters/antigravity/native-connection.mjs";
import { createNativeTurnActions } from "../gateway/adapters/antigravity/native-turn-actions.mjs";

async function setup(t) {
  const base = process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-evidence");
  await mkdir(base, { recursive: true });
  const dir = await mkdtemp(join(base, "discovery-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));
  let time = 0;
  async function server(handler, port = 0) {
    const s = createServer(handler).listen(port, "127.0.0.1");
    await once(s, "listening");
    t.after(() => { s.closeAllConnections(); s.close(); });
    return s.address().port;
  }
  async function register(n, port, pid = process.pid) {
    await writeFile(join(dir, "hub_" + n + ".json"), JSON.stringify({ pid, httpPort: port, lsVersion: "qa", csrfToken: "fixture" }));
  }
  return { dir, server, register, api: createNativeConnection({ daemonDirectory: dir }, () => "", () => time),
    tick(ms) { time += ms; } };
}

test("single-flight probes registered Hubs concurrently and caches live, dead PID, wrong HTTP service and TCP failures", { timeout: 5000 }, async t => {
  const f = await setup(t);
  const gate = Promise.withResolvers();
  let active = 0, wrong = 0, dead = 0;
  const kill = process.kill.bind(process);
  t.mock.method(process, "kill", (pid, signal) => {
    if (pid === 2000000111) { dead++; throw new Error("dead"); }
    return kill(pid, signal);
  });
  async function working(req,res) {
    active++;
    if (active >= 2) gate.resolve();
    await gate.promise;
    res.end(JSON.stringify({ workspaceInfos: [] }));
  }
  await f.register(1, await f.server(working));
  await f.register(2, await f.server(working));
  const other = await f.server((_req,res) => { wrong++; res.end('{"other":true}'); });
  await f.register(3, other);
  await f.register(4, other, 2000000111);
  const reserved = createServer().listen(0,"127.0.0.1");
  await once(reserved,"listening");
  const port = reserved.address().port;
  await new Promise(resolve => reserved.close(resolve));
  await f.register(5, port);
  const shared = f.api.endpoints();
  assert.equal(f.api.endpoints(), shared);
  assert.equal((await shared).length, 2);
  assert.deepEqual([active,wrong,dead], [2,2,1]);
  await f.server(working, port);
  assert.equal((await f.api.endpoints()).length, 2);
  assert.deepEqual([active,wrong,dead], [2,2,1]);
  f.tick(2600);
  assert.equal((await f.api.endpoints()).length, 2);
  assert.deepEqual([active,wrong,dead], [4,2,1]);
  // The same daemon file now identifies a different port, inside the negative TTL.
  await f.register(3, await f.server(working));
  f.tick(2600);
  assert.equal((await f.api.endpoints()).length, 3);
  assert.equal(dead, 1);
  f.tick(21000);
  assert.equal((await f.api.endpoints()).length, 4);
  assert.equal(dead, 2);
});

test("a failed request on the cached owner re-discovers its replacement immediately", async t => {
  const f = await setup(t);
  const first = await f.server((req,res) => {
    if (req.url.endsWith("/Broken")) return res.writeHead(503).end();
    res.end('{"workspaceInfos":[]}');
  });
  await f.register(1,first);
  const [old] = await f.api.endpoints();
  const next = await f.server((_req,res) => res.end('{"workspaceInfos":[]}'));
  await f.register(1,next);
  await assert.rejects(f.api.nativeRequest(old, "Broken", {}, 500));
  assert.equal((await f.api.endpoints())[0].httpPort,next);
});

test("a cached Antigravity endpoint stops reporting a Hub once its registered process exits", async t => {
  const f = await setup(t);
  const child = spawn(process.execPath, ["-e", "process.stdin.resume()"], { windowsHide: true });
  t.after(() => child.stdin.end());
  const exited = once(child, "exit");
  await once(child, "spawn");
  let requests = 0;
  const port = await f.server((_req, res) => { requests++; res.end('{"workspaceInfos":[]}'); });
  await f.register(1, port, child.pid);
  assert.equal((await f.api.endpoint("synthetic-session")).httpPort, port);
  child.stdin.end();
  assert.deepEqual(await exited, [0, null]);
  await assert.rejects(f.api.endpoint("synthetic-session"), { code: "ANTIGRAVITY_BRIDGE_OFFLINE" });
  assert.equal(requests, 1);
});

test("replacing a single Antigravity registration takes effect when the writer preserves size and mtime", async t => {
  const f = await setup(t);
  const file = join(f.dir, "hub.json");
  const replacement = join(f.dir, "hub.new");
  const at = new Date("2026-01-01T00:00:00Z");
  const listener = (_req, res) => res.end("{}");
  async function register(target, httpPort) {
    await writeFile(target, JSON.stringify({
      pid: process.pid, httpPort, lsVersion: "future-fixture", csrfToken: "fixture",
    }).padEnd(256));
    await utimes(target, at, at);
  }
  const old = await f.server(listener), next = await f.server(listener);
  await register(file, old);
  const api = createNativeConnection({ connectionFile: file }, () => "", () => 0);
  assert.equal((await api.endpoint("synthetic-session")).httpPort, old);
  await register(replacement, next);
  const oldStat = await stat(file);
  await rename(replacement, file);
  const newStat = await stat(file);
  assert.deepEqual([newStat.size, newStat.mtimeMs], [oldStat.size, oldStat.mtimeMs]);
  assert.equal((await api.endpoint("synthetic-session")).httpPort, next);
});

test("parallel Antigravity session routing coalesces owner probes and the next lookup sees an owner switch", async t => {
  const f = await setup(t);
  const id = "synthetic-session";
  let leader = 0;
  const requests = [0, 0];
  async function register(i) {
    const port = await f.server((req, res) => {
      if (req.url.endsWith("/GetWorkspaceInfos")) return res.end('{"workspaceInfos":[]}');
      requests[i]++;
      res.end(JSON.stringify({ trajectorySummaries: { [id]: { stepCount: 5, status: i === leader
        ? "CASCADE_RUN_STATUS_RUNNING" : "CASCADE_RUN_STATUS_IDLE" } } }));
    });
    await f.register(i + 1, port);
    return port;
  }
  const first = await register(0), second = await register(1);
  const routed = await Promise.all(Array.from({ length: 8 }, () => f.api.endpoint(id)));
  const coalesced = [...requests];
  assert.deepEqual(routed.map(connection => connection.httpPort), Array(8).fill(first));
  leader = 1;
  assert.equal((await f.api.endpoint(id)).httpPort, second);
  t.diagnostic(JSON.stringify({ parallelRequests: coalesced, afterSwitch: requests }));
  assert.deepEqual(coalesced, [1, 1]);
  assert.deepEqual(requests, [2, 2]);
});

test("Antigravity discovery aborts a stalled response body and keeps the replacement usable", { timeout: 4000 }, async t => {
  const f = await setup(t);
  const disconnected = Promise.withResolvers();
  const stalled = await f.server((_req, res) => {
    res.on("close", disconnected.resolve);
    res.write('{"workspace');
  });
  const live = await f.server((_req, res) => res.end('{"workspaceInfos":[]}'));
  await f.register(1, stalled);
  await f.register(2, live);
  const started = performance.now();
  const endpoints = await f.api.endpoints();
  await disconnected.promise;
  t.diagnostic("Discovery with a stalled Hub took " + Math.round(performance.now() - started) + " ms");
  assert.deepEqual(endpoints.map(connection => connection.httpPort), [live]);
});

test("turn action reads use a short-lived summary and refresh once on an owner miss", async () => {
  const ages = [];
  const resident = { connection: {}, summaries: { qa: { status:"CASCADE_RUN_STATUS_RUNNING", stepCount:1 } } };
  let miss = false;
  const actions = createNativeTurnActions({ daemonDirectory:"qa" }, { has: () => true,
    summarySnapshot: async age => { ages.push(age); return !miss || age === 0 ? [resident] : []; },
    owner: views => views[0] }, {});
  assert.match((await actions.turnActionFacts("qa")).rollbackReason, /结束/);
  assert.deepEqual(ages,[undefined]);
  miss = true;
  await actions.turnActionFacts("qa");
  assert.deepEqual(ages,[undefined,undefined,0]);
});

test("AP-465: transient probe timeout on a verified live Hub avoids 20s blackout and recovers quickly after eviction", { timeout: 10000 }, async t => {
  const f = await setup(t);
  let stall = false;
  let calls = 0;
  const openRes = new Set();
  const port = await f.server((_req, res) => {
    calls++;
    if (stall) {
      openRes.add(res);
      res.on("close", () => openRes.delete(res));
      return;
    }
    res.end(JSON.stringify({ workspaceInfos: [] }));
  });
  t.after(() => { for (const res of openRes) res.destroy(); });
  await f.register(1, port);

  // Initial discovery verifies the live Hub.
  assert.deepEqual((await f.api.endpoints()).map(c => c.httpPort), [port]);
  assert.equal(calls, 1);

  // Under transient load (1st and 2nd consecutive timeouts), the verified live PID stays usable (no 20s blackout).
  stall = true;
  f.tick(2600);
  assert.deepEqual((await f.api.endpoints()).map(c => c.httpPort), [port]);
  f.tick(1600);
  assert.deepEqual((await f.api.endpoints()).map(c => c.httpPort), [port]);

  // On 3rd consecutive timeout the wedged Hub is evicted, but with short 1.5s negative TTL (not 20s).
  f.tick(1600);
  assert.deepEqual(await f.api.endpoints(), []);

  // Once the Hub recovers, it is rediscovered after 1.5s rather than waiting 20s.
  stall = false;
  f.tick(1600);
  assert.deepEqual((await f.api.endpoints()).map(c => c.httpPort), [port]);
});

test("AP-465 R1 P1: invalidated or exited Hub during an in-flight probe timeout is never resurrected", { timeout: 10000 }, async t => {
  // Case 1: nativeRequest 502 invalidates cached record while re-probe is hanging and then times out.
  const f1 = await setup(t);
  let stallProbe = false;
  const probeEntered = Promise.withResolvers();
  const openRes = new Set();
  const port1 = await f1.server((req, res) => {
    if (req.url.endsWith("/Broken")) return res.writeHead(502).end();
    if (stallProbe) {
      openRes.add(res);
      res.on("close", () => openRes.delete(res));
      probeEntered.resolve();
      return;
    }
    res.end(JSON.stringify({ workspaceInfos: [] }));
  });
  t.after(() => { for (const res of openRes) res.destroy(); });
  await f1.register(1, port1);
  const [oldConn] = await f1.api.endpoints();
  assert.equal(oldConn.httpPort, port1);

  stallProbe = true;
  f1.tick(2600);
  const inFlightScan = f1.api.endpoints();
  await probeEntered.promise;
  await assert.rejects(f1.api.nativeRequest(oldConn, "Broken", {}, 500));
  assert.deepEqual(await inFlightScan, []);
  f1.tick(600);
  assert.deepEqual(await f1.api.endpoints(), []);

  // Case 2: registered PID exits while re-probe is hanging and then times out.
  const f2 = await setup(t);
  let stall2 = false;
  let pidAlive = true;
  const probe2Entered = Promise.withResolvers();
  const openRes2 = new Set();
  const kill = process.kill.bind(process);
  t.mock.method(process, "kill", (pid, signal) => {
    if (pid === 2000000222) {
      if (!pidAlive) throw new Error("dead");
      return true;
    }
    return kill(pid, signal);
  });
  const port2 = await f2.server((_req, res) => {
    if (stall2) {
      openRes2.add(res);
      res.on("close", () => openRes2.delete(res));
      probe2Entered.resolve();
      return;
    }
    res.end(JSON.stringify({ workspaceInfos: [] }));
  });
  t.after(() => { for (const res of openRes2) res.destroy(); });
  await f2.register(1, port2, 2000000222);
  assert.deepEqual((await f2.api.endpoints()).map(c => c.httpPort), [port2]);

  stall2 = true;
  f2.tick(2600);
  const scanDuringExit = f2.api.endpoints();
  await probe2Entered.promise;
  pidAlive = false;
  assert.deepEqual(await scanDuringExit, []);
  f2.tick(600);
  assert.deepEqual(await f2.api.endpoints(), []);
});
