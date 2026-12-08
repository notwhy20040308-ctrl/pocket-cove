import { strict as assert } from "node:assert";
import { once } from "node:events";
import { mkdtemp, mkdir, rm, unlink, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { readConfig } from "../gateway/config.mjs";
import { permitted } from "../gateway/contracts/mobile-routes.mjs";
import { workbenchProxy } from "../gateway/bff/apm/workbench-proxy.mjs";

const appKey = "isolated-workbench-app-key";
const runtimeToken = "isolated-workbench-runtime-token";
const apmToken = "isolated-workbench-apm-token";
const root = "/api/workbench";
const routes = [
  ["GET", "/issues?project=demo-project"], ["POST", "/issues"], ["PATCH", "/issues/ISS-001"],
  ["GET", "/ideas"], ["POST", "/ideas"], ["PATCH", "/ideas/IDEA-001"], ["POST", "/ideas/IDEA-001/promote"],
  ["GET", "/batches"], ["POST", "/batches"],
  ...["issues", "l1", "freeze", "verify", "release"].map(action => ["POST", "/batches/BATCH-001/" + action]),
];
const blocked = [
  ["DELETE", "/issues/ISS-001"], ["GET", "/ideas/IDEA-001"], ["POST", "/issues/ISS-001/promote"],
  ["PATCH", "/batches/BATCH-001"], ["POST", "/batches/BATCH-001/reopen"],
  ["POST", "/batches/BATCH-001/release?unexpected=1"], ["GET", "/swarm/abort"],
  ["GET", "/swarm"], ["POST", "/swarm"], ["POST", "/swarm/abort"], ["GET", "/swarm/leases"], ["GET", "/../health"],
  ["POST", "/missions/M-1/dispatch"], ["POST", "/missions/M-1/send"], ["POST", "/missions/a:b/halt"],
  ["GET", "/missions/M-1"], ["POST", "/missions/M-1/halt?force=true"], ["POST", "/missions/" + "a".repeat(129) + "/settle"],
];

async function listen(server) {
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  return "http://127.0.0.1:" + server.address().port;
}

test("optional APM stays disabled cleanly when apmConnectionFile is omitted or null", async t => {
  const dir = await mkdtemp(join(tmpdir(), "apm-disabled-"));
  let gateway;
  t.after(async () => {
    gateway?.server?.closeAllConnections?.();
    await gateway?.close();
    await rm(dir, { recursive: true, force: true });
  });
  const configFile = join(dir, "gateway.json");
  await writeFile(configFile, JSON.stringify({ appKey, apmConnectionFile: null, stateDir: join(dir, "state") }));
  const parsed = await readConfig(configFile);
  assert.equal(parsed.apmConnectionFile, undefined);

  gateway = await createGateway({
    ...parsed,
    stateDir: join(dir, "state"),
    codexHome: dir,
    antigravityBrain: dir,
    antigravityUsageSnapshot: null,
  });
  const base = await listen(gateway.server);
  const call = (path, method = "GET", body) => fetch(base + path, {
    method,
    headers: { "X-Pocket-App-Key": appKey, ...(body ? { "Content-Type": "application/json" } : {}) },
    body,
  });

  const healthRes = await call("/api/health");
  assert.equal(healthRes.status, 200);
  const health = await healthRes.json();
  assert.deepEqual(health.capabilities, { apm: false });

  const projectsRes = await call("/api/workbench/projects");
  assert.equal(projectsRes.status, 200);
  const projects = await projectsRes.json();
  assert.equal(projects.ok, true);
  assert.equal(projects.enabled, false);
  assert.equal(projects.apmAvailable, false);
  assert.deepEqual(projects.projects, []);

  for (const path of ["/api/workbench/issues", "/api/workbench/ideas", "/api/workbench/batches", "/api/workbench/missions"]) {
    const res = await call(path);
    assert.equal(res.status, 503, path);
    const body = await res.json();
    assert.equal(body.ok, false);
    assert.equal(body.code, "APM_DISABLED");
    assert.equal(body.error, "APM_DISABLED");
    assert.equal(body.enabled, false);
  }

  const patchProject = await call("/api/agents/sessions/codex%3Asample/project", "PATCH", JSON.stringify({
    operationId: "op-1", action: "clear",
  }));
  assert.equal(patchProject.status, 503);
  assert.equal((await patchProject.json()).code, "APM_DISABLED");

  assert.equal((await call("/api/workbench/swarm")).status, 404);
  assert.equal((await call("/api/workbench/missions/M-1/dispatch", "POST", "{}")).status, 404);
});

test("idea lists and receipts project registered references without crossing project boundaries", async t => {
  const dir = await mkdtemp(join(tmpdir(), "idea-projects-"));
  const ideas = [
    { id: "IDEA-020", project: "sample-app", status: "inbox" },
    { id: "IDEA-024", project: "other", status: "inbox" },
    { id: "IDEA-026", project: "REG-3", status: "planned" },
    { id: "IDEA-028", project: "REG-30", status: "planned" },
  ];
  let failRegistered = false;
  const upstream = createServer(async (req, res) => {
    res.setHeader("content-type", "application/json");
    const params = new URL(req.url, "http://localhost").searchParams;
    if (req.method === "PATCH") {
      let raw = ""; for await (const part of req) raw += part;
      assert.deepEqual(JSON.parse(raw), { notes: "fixture" });
      return res.end(JSON.stringify({ ok: true, idea: ideas[2] }));
    }
    const selected = params.getAll("project").at(-1)?.toLowerCase();
    if (failRegistered && selected === "reg-3") {
      res.statusCode = 503;
      return res.end(JSON.stringify({ error: "ledger_busy" }));
    }
    const items = ideas.filter(row => (!selected || row.project.toLowerCase() === selected) &&
      (!params.has("status") || row.status === params.get("status")));
    res.end(JSON.stringify({ ok: true, items, total: items.length }));
  });
  const origin = await listen(upstream);
  const connection = join(dir, "apm.json");
  await writeFile(connection, JSON.stringify({ url: origin, token: apmToken }));
  const configFile = join(dir, "gateway.json");
  await writeFile(configFile, JSON.stringify({ appKey, apmConnectionFile: connection, apmIdeaProjectRefs: { "sample-app": ["REG-3"] } }));
  const config = await readConfig(configFile);
  assert.throws(() => workbenchProxy({ ...config, apmProjectRefs: { alpha: ["r1"], beta: ["R1"] } }), /multiple projects/);
  const proxy = workbenchProxy(config);
  const server = createServer((req, res) => proxy(req, res, new URL(req.url, "http://localhost")));
  const address = await listen(server) + "/api/workbench/ideas";
  t.after(async () => {
    await Promise.all([
      new Promise(resolve => { server.close(resolve); server.closeAllConnections(); }),
      new Promise(resolve => { upstream.close(resolve); upstream.closeAllConnections(); }),
    ]);
    await rm(dir, { recursive: true, force: true });
  });
  const read = async query => (await fetch(address + query)).json();
  const a = { ...ideas[0], apmProjectRef: "sample-app" };
  const b = { ...ideas[2], project: "sample-app", apmProjectRef: "REG-3" };
  assert.deepEqual((await read("")).items, [a, ideas[1], b, ideas[3]]);
  for (const ref of ["sample-app", "REG-3", "reg-3"]) {
    assert.deepEqual(await read("?project=" + ref), { ok: true, items: [a, b], total: 2 });
    assert.deepEqual((await read("?project=" + ref + "&status=planned")).items, [b]);
  }
  assert.deepEqual((await read("?project=sample-app&project=other")).items, [ideas[1]]);
  assert.deepEqual((await read("?project=REG-30")).items, [ideas[3]]);
  const receipt = await fetch(address + "/IDEA-026", { method: "PATCH", body: JSON.stringify({ notes: "fixture" }) });
  assert.deepEqual((await receipt.json()).idea, b);
  failRegistered = true;
  assert.equal((await fetch(address + "?project=sample-app")).status, 503);
});

test("workbench forwards only the agreed APM routes and fails cleanly when the service goes offline", async t => {
  const evidence = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(evidence, { recursive: true });
  const dir = await mkdtemp(join(evidence, "apm-workbench-"));
  const received = [];
  let badResponse = false;
  let stall = false;
  let missionResponse;
  let rejectedSettle;
  let issueResponse;
  const upstream = createServer(async (req, res) => {
    const parts = [];
    for await (const chunk of req) parts.push(chunk);
    received.push({ method: req.method, path: req.url, authorization: req.headers.authorization,
      incomingAppKey: req.headers["x-pocket-app-key"], body: Buffer.concat(parts).toString("utf8") });
    const path = new URL(req.url, "http://127.0.0.1").pathname;
    if (path.startsWith("/api/swarm/missions")) received.at(-1).mobile = req.headers["x-pocket-mobile"];
    const send = (status, value, headers) => res.writeHead(status, { "Content-Type": "application/json",
      "Set-Cookie": "private=value", ...headers }).end(JSON.stringify(value));
    if (stall) return;
    if (badResponse) return res.writeHead(500, { "Content-Type": "text/plain" }).end("private error detail");
    if (issueResponse && path.startsWith("/api/issues")) return send(...issueResponse);
    if (path === "/api/swarm/missions") {
      if (missionResponse === "truncated") {
        res.writeHead(200, { "Content-Type": "application/json", "Content-Length": "200" });
        res.write('{"missions":[');
        setTimeout(() => res.destroy(), 30);
        return;
      }
      return send(200, missionResponse);
    }
    if (path.endsWith("/settle") && rejectedSettle) return send(...rejectedSettle);
    if (path.endsWith("/settle") || path.endsWith("/halt")) return send(200, { ok: true, status: "partial", partial: true });
    if (path === "/api/ideas/IDEA-001") return send(409, { error: "revision_conflict", revision: 2 });
    send(req.method === "POST" ? 201 : 200, { ok: true, items: [] });
  });
  const origin = await listen(upstream);
  const closeUpstream = () => new Promise(resolve => { upstream.close(resolve); upstream.closeAllConnections(); });
  t.after(closeUpstream);
  const connection = join(dir, "apm.json");
  await writeFile(connection, JSON.stringify({ url: origin, token: apmToken }));
  const configFile = join(dir, "gateway.json");
  await writeFile(configFile, JSON.stringify({ appKey, apmProxyTimeoutMs: 1200 }));
  const config = await readConfig(configFile);
  assert.equal(config.apmProxyTimeoutMs, 1200);
  const gateway = await createGateway({
    appKey, runtimeToken, apmConnectionFile: connection, apmProxyTimeoutMs: config.apmProxyTimeoutMs, stateDir: join(dir, "state"),
    codexHome: dir, antigravityBrain: dir, antigravityUsageSnapshot: null,
  });
  t.after(async () => {
    gateway.server.closeAllConnections();
    await gateway.close();
    await rm(dir, { recursive: true, force: true });
  });
  const base = await listen(gateway.server);
  const health = await (await fetch(base + "/api/health", { headers: { "X-Pocket-App-Key": appKey } })).json();
  assert.deepEqual(health.capabilities, { apm: true });

  const send = (path, method = "GET", body, key = appKey) => fetch(base + root + path, {
    method, headers: { "X-Pocket-App-Key": key, "Content-Type": "application/json" }, body,
  });
  assert.equal((await send("/issues", "GET", undefined, runtimeToken)).status, 401);
  assert.equal(received.length, 0);
  for (const [method, path] of routes) {
    const original = method === "GET" ? undefined : '{ "operation_id" : "fixture:test-request" }\n';
    assert.equal(permitted(method, root + path), true, method + " " + path);
    const result = await send(path, method, original);
    const expected = method === "POST" ? 201 : path.startsWith("/ideas/") ? 409 : 200;
    assert.equal(result.status, expected, method + " " + path);
    assert.equal(result.headers.get("set-cookie"), null);
    if (expected === 409) {
      const conflict = await result.json();
      assert.equal(conflict.code, "revision_conflict");
      assert.equal(conflict.error, conflict.code);
      assert.equal(conflict.revision, 2);
      assert.equal(conflict.hop, "apm");
      assert.equal(conflict.upstreamStatus, 409);
      assert.equal(result.headers.get("x-pocket-hop"), "apm");
    }
    else await result.arrayBuffer();
    assert.deepEqual(received.at(-1), { method, path: "/api" + path,
      body: original ?? "",
      authorization: "Bearer " + apmToken, incomingAppKey: undefined });
  }
  const before = received.length;
  for (const [method, path] of blocked) {
    assert.equal(permitted(method, root + path), false, method + " " + path);
    if (!path.startsWith("/../")) assert.equal((await send(path, method)).status, 404);
  }
  assert.equal(received.length, before);
  missionResponse = { ok: true, missions: [{ mission_id: "M-1", members: [] }],
    summary: { total: 1 }, alerts: [], next_cursor: 47 };
  const query = "?project=demo-project&state=working&include_ended=false&include_native=false&after=40&limit=10";
  const good = await send("/missions" + query + "&ignored=1");
  assert.equal(good.status, 200);
  assert.deepEqual(await good.json(), missionResponse);
  assert.deepEqual(received.slice(before).map(request => request.path), ["/api/swarm/missions" + query + "&include_native_subagents=false"]);
  missionResponse = { ok: true, missions: [], summary: {}, next_cursor: 0 };
  const invalidMission = await send("/missions");
  assert.equal(invalidMission.status, 502);
  assert.equal((await invalidMission.json()).code, "APM_INVALID_RESPONSE");
  missionResponse = "truncated";
  const truncated = await send("/missions");
  assert.equal(truncated.status, 502);
  assert.equal((await truncated.json()).code, "APM_INVALID_RESPONSE");

  const beforeHalt = received.length;
  for (const dangerous of [{ force: true }, { force: "true" }, { force: 1 }, { force: null }]) {
    const denied = await send("/missions/M-1/halt", "POST", JSON.stringify(dangerous));
    assert.equal(denied.status, 403);
    assert.equal((await denied.json()).code, "FORCE_HALT_FORBIDDEN");
  }
  assert.equal((await send("/missions/M-1/halt", "POST", "{")).status, 400);
  assert.equal(received.length, beforeHalt);
  for (const action of ["settle", "halt"]) {
    const route = "/missions/M-1/" + action;
    const value = { operation_id: "fixture-" + action, member_ids: ["codex:fixture"] };
    if (action === "halt") value.force = false;
    assert.equal(permitted("POST", root + route), true);
    const reply = await send(route, "POST", JSON.stringify(value));
    assert.equal(reply.status, 200);
    assert.equal((await reply.json()).partial, true);
    assert.equal(received.at(-1).path, "/api/swarm" + route);
    assert.equal(received.at(-1).mobile, "1");
    assert.deepEqual(JSON.parse(received.at(-1).body), value);
  }
  const settle = "/missions/M-1/settle";
  rejectedSettle = [409, { code: "merge_conflict", phase: "settle_apply", retryable: false,
    revision: 3, operation_id: "fixture-settle", mission_id: "M-1", status: "failed", partial: false,
    settled: [], failed: [{ member_id: "codex:fixture", code: "merge_conflict", message: "需要先解决合并冲突" }],
    skipped: [{ member_id: "codex:dependent", reason: "skipped_dependency" }] }, { "Retry-After": "0" }];
  const settled = await send(settle, "POST", "{}");
  assert.equal(settled.status, 409);
  assert.equal(settled.headers.get("retry-after"), "0");
  assert.deepEqual(await settled.json(), { ...rejectedSettle[1], ok: false, error: "merge_conflict",
    hop: "apm", upstreamStatus: 409, message: "APM 未接受此请求" });

  const retryDate = "Wed, 21 Oct 2026 07:28:00 GMT";
  rejectedSettle = [503, { code: "ledger_busy", detail: { phase: "persist_receipt", retryable: false,
    revision: 4, receipt: { operationId: "fixture-settle", status: "uncertain", revision: 4,
      failed: [{ member_id: "codex:fixture", code: "ledger_busy", message: "private nested detail", stack: "uncensored" }],
      internalPath: "private nested path" }, message: "private top-level detail", traceback: "private traceback" } },
    { "Retry-After": retryDate }];
  const busy = await send(settle, "POST", "{}");
  assert.equal(busy.status, 503);
  assert.equal(busy.headers.get("retry-after"), retryDate);
  assert.deepEqual(await busy.json(), { ok: false, code: "ledger_busy", error: "ledger_busy", hop: "apm",
    phase: "persist_receipt", upstreamStatus: 503, retryable: false, revision: 4, message: "APM 处理请求失败",
    receipt: { operationId: "fixture-settle", status: "uncertain", revision: 4,
      failed: [{ member_id: "codex:fixture", code: "ledger_busy" }] } });
  rejectedSettle[2]["Retry-After"] = "12, 27";
  const invalidRetry = await send(settle, "POST", "{}");
  assert.equal(invalidRetry.headers.get("retry-after"), null);
  await invalidRetry.arrayBuffer();

  const edit = { title: "等待联调", status: "deferred", notes: "第一行\n第二行" };
  const patch = JSON.stringify(edit, null, 2);
  issueResponse = [200, { ok: true, issue: { id: "ISS-102", ...edit } }];
  const edited = await send("/issues/ISS-102", "PATCH", patch);
  assert.equal(edited.status, 200);
  assert.deepEqual(await edited.json(), issueResponse[1]);
  assert.deepEqual(received.at(-1), { method: "PATCH", path: "/api/issues/ISS-102", body: patch,
    authorization: "Bearer " + apmToken, incomingAppKey: undefined });
  issueResponse = [409, { code: "revision_conflict", message: "事项已更新", revision: 5 }];
  const conflict = await send("/issues/ISS-102", "PATCH", patch);
  assert.equal(conflict.status, 409);
  assert.deepEqual(await conflict.json(), { ...issueResponse[1], ok: false, error: "revision_conflict",
    hop: "apm", phase: "apm_fetch", upstreamStatus: 409, retryable: false });

  const issueList = { issues: [""] };
  const overhead = Buffer.byteLength(JSON.stringify(issueList));
  for (const size of [600 * 1024, 2 * 1024 * 1024, 2 * 1024 * 1024 + 1]) {
    issueList.issues[0] = "a".repeat(size - overhead);
    issueResponse = [200, issueList];
    const large = await send("/issues");
    if (size <= 2 * 1024 * 1024) {
      assert.equal(large.status, 200);
      assert.deepEqual(await large.json(), issueList);
    } else {
      assert.equal(large.status, 502);
      assert.equal((await large.json()).code, "APM_INVALID_RESPONSE");
    }
  }
  badResponse = true;
  const invalid = await send("/issues");
  assert.equal(invalid.status, 502);
  assert.equal(invalid.headers.get("x-pocket-hop"), "apm");
  const invalidBody = await invalid.json();
  assert.equal(invalidBody.code, "APM_INVALID_RESPONSE");
  assert.equal(invalidBody.upstreamStatus, 500);
  assert.doesNotMatch(JSON.stringify(invalidBody), /private error detail/);
  stall = true;
  const timeout = t.mock.method(AbortSignal, "timeout");
  const timedOut = await send("/issues");
  assert.equal(timedOut.status, 504);
  assert.equal((await timedOut.json()).code, "APM_TIMEOUT");
  assert.ok(timeout.mock.calls.some(call => call.arguments[0] === 1200));
  await closeUpstream();
  const offline = await send("/issues");
  assert.equal(offline.status, 503);
  assert.deepEqual(await offline.json(), { ok: false, code: "APM_OFFLINE", error: "APM_OFFLINE", hop: "gateway_bff",
    phase: "apm_fetch", upstreamStatus: null, retryable: true, message: "本机 APM 服务暂未连通" });
  await unlink(connection);
  const unconfigured = await send("/issues");
  assert.equal(unconfigured.status, 503);
  assert.equal((await unconfigured.json()).code, "APM_NOT_CONFIGURED");
});

test("project filters return the complete ledger ID set for historical issues and ideas", async t => {
  const refs = ["sample-app", "REG-3", "SampleApp"];
  const rows = {
    issues: [{ id: "ISS-001", project: refs[0] }, { id: "ISS-152", project: refs[1] }, { id: "ISS-193", project: refs[2] }],
    ideas: [{ id: "IDEA-001", project: refs[0] }, { id: "IDEA-026", project: refs[1] }, { id: "IDEA-032", project: refs[2] }],
  };
  const upstream = createServer((req, res) => {
    const url = new URL(req.url, "http://localhost");
    res.setHeader("content-type", "application/json");
    const area = url.pathname.split("/").at(-1);
    const selected = rows[area].filter(row => row.project === url.searchParams.get("project"));
    const items = [...selected, ...selected, { id: "unrelated", project: "REG-30" }];
    res.end(JSON.stringify({ ok: true, items, total: items.length }));
  });
  const origin = await listen(upstream);
  t.after(() => upstream.close());
  const dir = await mkdtemp(join(tmpdir(), "ledger-project-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const connection = join(dir, "apm.json");
  await writeFile(connection, JSON.stringify({ url: origin, token: apmToken }));
  const proxy = workbenchProxy({ apmConnectionFile: connection, apmIdeaProjectRefs: { [refs[0]]: refs.slice(1) } });
  const server = createServer((req, res) => proxy(req, res, new URL(req.url, "http://localhost")));
  const base = await listen(server);
  t.after(() => server.close());
  for (const [area, expected] of Object.entries(rows)) {
    for (const ref of refs) {
      const response = await fetch(base + "/api/workbench/" + area + "?project=" + ref);
      assert.equal(response.status, 200);
      const page = await response.json();
      assert.deepEqual(page.items.map(row => row.id), expected.map(row => row.id));
      assert.equal(page.total, expected.length);
      assert.deepEqual(page.items.map(row => row.apmProjectRef), refs);
      assert.ok(page.items.every(row => row.project === refs[0]));
    }
  }
});
