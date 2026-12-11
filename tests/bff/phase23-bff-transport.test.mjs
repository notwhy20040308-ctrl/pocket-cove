import assert from "node:assert/strict";
import { mkdtemp, rm, writeFile, readdir } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createProjectContext } from "../../gateway/bff/apm/project-context.mjs";
import { apmServiceProjectSource } from "../../gateway/bff/apm/project-source.mjs";
import { projectRoutes } from "../../gateway/bff/apm/project-routes.mjs";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { createPrivateIngress } from "../../gateway/http/tailscale-ingress.mjs";
import { mobileRoutesRevision, permitted } from "../../gateway/contracts/mobile-routes.mjs";

async function listen(t, server) {
  t.after(() => {
    server.closeAllConnections();
    return new Promise((resolve) => server.close(resolve));
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  return "http://127.0.0.1:" + server.address().port;
}

async function scratch(t) {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-phase23-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  return dir;
}

function extensions(...routes) {
  return createServer(async (req, res) => {
    const url = new URL(req.url, "http://127.0.0.1");
    try {
      for (const { handle } of routes) if (await handle(req, res, url)) return;
      res.writeHead(404).end();
    } catch (error) {
      res.writeHead(error.status ?? 500, { "content-type": "application/json" });
      res.end(JSON.stringify({ error: error.code }));
    }
  });
}

test("Mobile v2 allows the three mission operations and rejects retired swarm routes", async (t) => {
  const dir = await scratch(t);
  const calls = [];
  const apm = await listen(t, createServer((req, res) => {
    calls.push({ path: req.url, method: req.method, mobile: req.headers["x-pocket-mobile"] });
    req.resume();
    res.writeHead(200, { "content-type": "application/json" });
    res.end(JSON.stringify({ ok: true, missions: [], alerts: [], summary: {}, next_cursor: 0 }));
  }));
  const config = { apmConnectionFile: join(dir, "apm.json") };
  await writeFile(config.apmConnectionFile, JSON.stringify({ url: apm, token: "isolated-apm-token" }));
  const gateway = extensions(projectRoutes(config));
  const origin = await listen(t, gateway);
  const phone = "100.64.0.2";
  const privateOrigin = await listen(t, createPrivateIngress([phone], gateway.address().port));
  const headers = { "x-forwarded-for": phone, "tailscale-user-login": "isolated", "x-pocket-app-key": "isolated" };
  assert.equal(mobileRoutesRevision, "mobile-v2.6");
  for (const [method, path] of [
    ["GET", "/api/workbench/swarm"], ["POST", "/api/workbench/swarm/abort"],
    ["POST", "/api/workbench/missions/m-1/dispatch"], ["POST", "/api/workbench/missions/m-1/send"],
  ]) {
    assert.equal(permitted(method, path), false);
    assert.equal((await fetch(origin + path, { method })).status, 404);
    const privateResponse = await fetch(privateOrigin + path, { method, headers });
    assert.equal(privateResponse.status, 404);
  assert.equal(privateResponse.headers.get("x-pocket-mobile-routes-revision"), "mobile-v2.6");
  }
  assert.deepEqual(calls, []);
  const list = "/api/workbench/missions?project=p-1&include_native=false";
  assert.equal(permitted("GET", list), true);
  const timeout = t.mock.method(AbortSignal, "timeout");
  assert.equal((await fetch(privateOrigin + list, { headers })).status, 200);
  assert.ok(timeout.mock.calls.some(call => call.arguments[0] === 10000));
  for (const action of ["settle", "halt"]) {
    const path = "/api/workbench/missions/m-1/" + action;
    assert.equal(permitted("POST", path), true);
    assert.equal((await fetch(privateOrigin + path, { method: "POST", headers, body: "{}" })).status, 200);
  }
  const halt = await fetch(privateOrigin + "/api/workbench/missions/m-1/halt", {
    method: "POST", headers, body: '{"force":true}',
  });
  assert.equal(halt.status, 403);
  assert.deepEqual(await halt.json(), { error: "FORCE_HALT_FORBIDDEN" });
  assert.deepEqual(calls, [
    { path: "/api/swarm/missions?project=p-1&include_native=false&include_native_subagents=false", method: "GET", mobile: undefined },
    { path: "/api/swarm/missions/m-1/settle", method: "POST", mobile: "1" },
    { path: "/api/swarm/missions/m-1/halt", method: "POST", mobile: "1" },
  ]);
});

test("Cold project reads share the completed APM snapshot without opening old ledgers", async (t) => {
  const dir = await scratch(t);
  const connected = Promise.withResolvers();
  const release = Promise.withResolvers();
  const apm = await listen(t, createServer(async (req, res) => {
    connected.resolve(req.url);
    await release.promise;
    res.writeHead(200, { "content-type": "application/json" });
    res.end(JSON.stringify({
      schemaVersion: 2, available: true, optionalFutureField: { ignored: true },
      projects: [null, { id: "project", name: "Project", workspace: "D:/workspace/project" }],
      tasks: [{ id: "TASK-1", projectId: "project", title: "Task", stage: "in_progress", generation: 2 }],
      bindings: [{ sessionId: "test:work", taskId: "TASK-1" }],
    }));
  }));
  const file = join(dir, "apm.json");
  await writeFile(file, JSON.stringify({ url: apm, token: "isolated-apm-token" }));
  const context = createProjectContext({ apmConnectionFile: file, stateDir: dir });
  t.after(() => { release.resolve(); context.close(); });
  const first = context.snapshot();
  assert.equal(await connected.promise, "/api/integration/project-state");
  const second = context.snapshot();
  release.resolve();
  const [a, b] = await Promise.all([first, second]);
  assert.equal(a.available, true);
  assert.equal(a.projectRevision, b.projectRevision);
  assert.equal(context.metadata(a)({ id: "test:work" }).fields.apm.taskId, "TASK-1");
  await context.validateWork({ taskId: "TASK-1", projectId: "project", generation: 2 }, "test:work");
  assert.deepEqual(await readdir(dir), ["apm.json"]);
  const legacy = createProjectContext({ stateDir: dir, apmLedgerFile: join(dir, "legacy.sqlite") });
  t.after(() => legacy.close());
  assert.equal((await legacy.snapshot()).available, false);
  assert.deepEqual(await legacy.workspaces(), []);
});

test("Project reads survive transient failures for 15s from the last success while write checks stay live", async t => {
  const dir = await scratch(t);
  let now = 0;
  let status = 503;
  let calls = 0;
  const state = { schemaVersion: 1, available: true, projects: [{ id: "project" }], tasks: [], bindings: [] };
  const origin = await listen(t, createServer((_req, res) => {
    calls++;
    res.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(state));
  }));
  const file = join(dir, "apm.json");
  await writeFile(file, JSON.stringify({ url: origin, token: "test" }));
  const source = apmServiceProjectSource(file, { clock: () => now });
  t.after(() => source.close());
  const timeout = t.mock.method(AbortSignal, "timeout");
  assert.equal((await source.snapshot()).available, false);
  assert.equal(timeout.mock.calls[0].arguments[0], 2500);
  status = 200;
  assert.deepEqual(await source.snapshot({ fresh: true }), state);
  now = 14999;
  status = 503;
  const [browse, validate] = await Promise.all([source.snapshot(), source.snapshot({ fresh: true })]);
  assert.equal(calls, 3);
  assert.deepEqual(browse, { ...state, stale: true });
  assert.equal(validate.available, false);
  assert.deepEqual(source.cached(), { ...state, stale: true });
  now = 15000;
  assert.deepEqual(await source.snapshot(), { ...state, stale: true, available: false });
  assert.equal(source.cached().available, false);
  status = 200;
  assert.deepEqual(await source.snapshot({ fresh: true }), state);
  status = 403;
  assert.equal((await source.snapshot({ fresh: true })).available, false);
  assert.equal(source.cached().available, false);
});

test("Project source uses its timeout override and honours a custom stale deadline", async t => {
  const dir = await scratch(t);
  let now = 0;
  let stall = false;
  const origin = await listen(t, createServer((_req, res) => {
    if (!stall) res.end(JSON.stringify({ schemaVersion: 1, available: true, projects: [], tasks: [], bindings: [] }));
  }));
  const file = join(dir, "apm.json");
  await writeFile(file, JSON.stringify({ url: origin, token: "test" }));
  const source = apmServiceProjectSource(file, { clock: () => now, ttlMs: 10, staleGraceMs: 50, timeoutMs: 200 });
  t.after(() => source.close());
  const timeout = t.mock.method(AbortSignal, "timeout");
  assert.equal((await source.snapshot()).available, true);
  stall = true;
  now = 49;
  assert.equal((await source.snapshot()).available, true);
  assert.deepEqual(timeout.mock.calls.map(call => call.arguments[0]), [200, 200]);
  now = 50;
  assert.equal((await source.snapshot()).available, false);
});



test("the assembled gateway serves recap through its worker and preserves the validator", async t => {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-recap-"));
  const appKey = "isolated-app-key";
  const gateway = await createGateway({ stateDir: dir, recapDirectory: dir, appKey,
    codexHome: dir, antigravityBrain: dir, antigravityUsageSnapshot: null, usageIndexMode: "legacy" });
  t.after(async () => { await gateway.close(); await rm(dir, { recursive: true, force: true }); });
  const origin = await new Promise(resolve => {
    gateway.server.listen(0, "127.0.0.1", () => resolve("http://127.0.0.1:" + gateway.server.address().port));
  });
  const target = "/api/timeline?view=usage-recap&key=2026-11-25";
  const headers = { "x-pocket-app-key": appKey };
  const response = await fetch(origin + target, { headers });
  assert.equal(response.status, 200);
  assert.equal((await response.json()).ok, true);
  const etag = response.headers.get("etag");
  assert.match(etag, /^"[a-f0-9]{32}"$/);
  const conditional = await fetch(origin + target, { headers: { ...headers, "if-none-match": etag } });
  assert.equal(conditional.status, 304);
  const mobile = await fetch(origin + "/m/v1/json" + target.slice(4), { headers });
  assert.equal(mobile.status, 200);
  assert.equal((await mobile.json()).ok, true);
});
