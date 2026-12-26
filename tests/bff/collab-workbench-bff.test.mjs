import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { matchWorkbenchRoute, permitted, workbenchCollabPostActions } from "../../gateway/contracts/mobile-routes.mjs";
import { createLocalWorkspaceProvider, validateWorkbenchCapabilities } from "../../gateway/contracts/workbench-port.mjs";
import { workbenchTarget } from "../../gateway/bff/apm/workbench-proxy.mjs";
import { createApmWorkbenchProvider } from "../../gateway/bff/apm/workbench-provider.mjs";

function makeReq(method, urlPath, body) {
  const payload = body !== undefined ? Buffer.from(JSON.stringify(body), "utf8") : undefined;
  return {
    method,
    url: urlPath,
    headers: {},
    async *iterator() {
      if (payload) yield payload;
    },
  };
}

function makeRes() {
  let status = 0;
  let headers = {};
  let raw = "";
  return {
    destroyed: false,
    writableEnded: false,
    setHeader(k, v) { headers[k.toLowerCase()] = v; },
    writeHead(s, h = {}) { status = s; headers = { ...headers, ...Object.fromEntries(Object.entries(h).map(([k, v]) => [k.toLowerCase(), v])) }; return this; },
    end(buf = "") { raw += Buffer.isBuffer(buf) ? buf.toString("utf8") : String(buf); this.writableEnded = true; },
    get status() { return status; },
    get headers() { return headers; },
    json() { return JSON.parse(raw); },
  };
}

test("ISS-525 B0: validateWorkbenchCapabilities keeps collab optional and defaults legacy providers to false", () => {
  const legacy = validateWorkbenchCapabilities({
    projects: true, issues: true, ideas: true, batches: false, missions: false,
  }, "legacy-provider");
  assert.equal(legacy.collab, false);

  const modern = validateWorkbenchCapabilities({
    projects: true, issues: true, ideas: true, batches: true, missions: true, collab: true,
  }, "apm");
  assert.equal(modern.collab, true);

  assert.throws(() => validateWorkbenchCapabilities({
    projects: true, issues: true, ideas: true, batches: true, missions: true, collab: "yes",
  }, "bad"), TypeError);
});

test("ISS-525 B0: mobile-routes and workbenchTarget explicitly whitelist all 20 collab verbs and reject 4-segment or unknown routes", () => {
  assert.deepEqual(matchWorkbenchRoute("GET", "/api/workbench/collab?project=Backlund"), {
    area: "collab", kind: "collection", proxy: true,
  });
  assert.deepEqual(matchWorkbenchRoute("POST", "/api/workbench/collab"), {
    area: "collab", kind: "collection", proxy: true,
  });
  assert.deepEqual(matchWorkbenchRoute("GET", "/api/workbench/collab/TOP-001"), {
    area: "collab", item: "TOP-001", kind: "item", proxy: true,
  });
  assert.deepEqual(matchWorkbenchRoute("GET", "/api/workbench/collab/TOP-001/delta?after_seq=3"), {
    area: "collab", item: "TOP-001", action: "delta", kind: "action", proxy: true,
  });
  assert.equal(permitted("GET", "/api/workbench/collab?project=Backlund"), true);
  assert.equal(permitted("GET", "/api/workbench/collab/TOP-001"), true);
  assert.equal(permitted("GET", "/api/workbench/collab/TOP-001/delta?after_seq=3"), true);

  for (const verb of workbenchCollabPostActions) {
    const route = `/api/workbench/collab/TOP-001/${verb}`;
    assert.deepEqual(matchWorkbenchRoute("POST", route), {
      area: "collab", item: "TOP-001", action: verb, kind: "action", proxy: true,
    });
    assert.equal(permitted("POST", route), true);
    const u = new URL("http://127.0.0.1" + route);
    assert.equal(workbenchTarget("POST", u), `/api/collab/topics/TOP-001/${verb}`);
  }

  // Rejections: 4-segment paths, query strings on POST, unknown verb, PATCH
  assert.equal(matchWorkbenchRoute("GET", "/api/workbench/collab/TOP-001/handoffs/HO-001"), undefined);
  assert.equal(matchWorkbenchRoute("POST", "/api/workbench/collab/TOP-001/decisions?x=1"), undefined);
  assert.equal(matchWorkbenchRoute("POST", "/api/workbench/collab/TOP-001/delete"), undefined);
  assert.equal(matchWorkbenchRoute("PATCH", "/api/workbench/collab/TOP-001"), undefined);
  assert.equal(permitted("POST", "/api/workbench/collab/TOP-001/unknown"), false);
});

test("ISS-525 M2: APM workbench provider enriches live sessions & SHA-256 artifact honesty, forwards director auth headers, and local provider degrades cleanly", async t => {
  const dir = await mkdtemp(join(tmpdir(), "collab-bff-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const wsDir = join(dir, "workspace");
  await mkdir(wsDir, { recursive: true });

  const intactFile = join(wsDir, "clip-v1.txt");
  const changedFile = join(wsDir, "clip-v2.txt");
  await writeFile(intactFile, "exact-delivered-bytes");
  await writeFile(changedFile, "mutated-bytes-after-delivery");
  const intactSha = createHash("sha256").update("exact-delivered-bytes").digest("hex");
  const oldSha = createHash("sha256").update("original-bytes-before-edit").digest("hex");

  const captured = [];
  const apmServer = createServer(async (req, res) => {
    let body = "";
    for await (const chunk of req) body += chunk;
    captured.push({ method: req.method, url: req.url, headers: req.headers, body: body ? JSON.parse(body) : null });
    res.setHeader("content-type", "application/json");
    if (req.method === "GET" && req.url.startsWith("/api/collab/topics/TOP-001")) {
      res.end(JSON.stringify({
        ok: true,
        topic: {
          id: "TOP-001",
          project: "Backlund",
          title: "双王表演",
          linked_kind: "idea",
          linked_id: "IDEA-075",
          visibility_scope: "project",
          lifecycle: "active",
          has_conflict: false,
          open_handoff_count: 1,
          waiting_director: false,
          latest_seq: 4,
          members: [
            { gateway_id: "gw-home", session_id: "antigravity:gem-1", role_tier: "deputy", role_label: "Gemini 副统筹", last_read_seq: 4, acked_decisions: {} },
            { gateway_id: "gw-home", session_id: "codex:offline-1", role_tier: "coordinator", role_label: "Codex 主统筹", last_read_seq: 2, acked_decisions: {} },
          ],
          handoffs: [
            {
              handoff_id: "HO-001",
              title: "黑白王同框动效",
              version: 2,
              state: "delivered",
              assignee_gateway_id: "gw-home",
              assignee_session_id: "antigravity:gem-1",
              assignee_role: "Gemini 副统筹",
              artifacts: [
                { path: intactFile, label: "短片 v1", kind: "video", sha256: intactSha },
                { path: changedFile, label: "短片 v2", kind: "video", sha256: oldSha },
              ],
            },
          ],
          entries: [
            {
              id: "ENT-4",
              seq: 4,
              entry_type: "handoff_deliver",
              summary: "交件",
              artifacts: [{ path: join(dir, "outside-root.txt"), label: "越界路径", kind: "file", sha256: intactSha }],
            },
          ],
          allowed_actions: ["handoff_accept", "handoff_reject"],
        },
      }));
      return;
    }
    if (req.method === "POST" && req.url === "/api/collab/topics/TOP-001/accept") {
      res.end(JSON.stringify({ ok: true, replayed: false, handoff: { handoff_id: "HO-001", state: "accepted" } }));
      return;
    }
    res.writeHead(404).end(JSON.stringify({ ok: false, error: "not_found" }));
  });
  await new Promise(resolve => apmServer.listen(0, "127.0.0.1", resolve));
  t.after(() => new Promise(resolve => apmServer.close(resolve)));

  const connFile = join(dir, "connection.json");
  await writeFile(connFile, JSON.stringify({
    url: `http://127.0.0.1:${apmServer.address().port}`,
    token: "apm-test-token",
  }));

  const coordination = {
    async list() {
      return [
        { id: "antigravity:gem-1", agent: "antigravity", status: "running", writable: true, displayTitle: "贝克兰德 · 双王造型" },
      ];
    },
  };
  const provider = createApmWorkbenchProvider({
    config: { apmConnectionFile: connFile, defaultWorkspaces: [wsDir] },
    coordination,
  });
  t.after(() => provider.close());
  assert.equal(provider.capabilities().collab, true);

  // 1. GET topic detail -> enriched with live session + SHA-256 verification honesty
  const getRes = makeRes();
  const handledGet = await provider.handleRoute(
    makeReq("GET", "/api/workbench/collab/TOP-001"),
    getRes,
    new URL("http://127.0.0.1/api/workbench/collab/TOP-001"),
    { gatewayId: "gw-home", coordination },
  );
  assert.equal(handledGet, true);
  assert.equal(getRes.status, 200);
  const detail = getRes.json().topic;
  assert.equal(detail.members[0].live_status, "running");
  assert.equal(detail.members[0].live_writable, true);
  assert.equal(detail.members[0].title, "贝克兰德 · 双王造型");
  assert.equal(detail.members[1].live_status, "offline");
  assert.equal(detail.members[1].live_writable, false);
  assert.equal(detail.handoffs[0].live_assignee.status, "running");
  assert.equal(detail.handoffs[0].artifacts[0].sha256_status, "verified");
  assert.equal(detail.handoffs[0].artifacts[1].sha256_status, "changed_on_disk");
  assert.equal(detail.entries[0].artifacts[0].sha256_status, "unavailable");

  // 2. POST typed verb -> forwards authenticated mobile director headers
  const postRes = makeRes();
  await provider.handleRoute(
    makeReq("POST", "/api/workbench/collab/TOP-001/accept", { operation_id: "op-accept-1", handoff_id: "HO-001", expected_delivery_version: 1 }),
    postRes,
    new URL("http://127.0.0.1/api/workbench/collab/TOP-001/accept"),
    { gatewayId: "gw-home", coordination },
  );
  assert.equal(postRes.status, 200);
  const postCall = captured.find(c => c.method === "POST" && c.url === "/api/collab/topics/TOP-001/accept");
  assert.ok(postCall);
  assert.equal(postCall.headers["x-pocket-mobile"], "1");
  assert.equal(postCall.headers["x-workbench-client"], "mobile");
  assert.equal(postCall.headers["x-pocket-gateway-id"], "gw-home");

  // 3. Local workspace provider without APM reports collab=false and returns 501 honestly
  const local = createLocalWorkspaceProvider({ config: { defaultWorkspaces: [wsDir] } });
  t.after(() => local.close());
  assert.equal(local.capabilities().collab, false);
  const localRes = makeRes();
  const localHandled = await local.handleRoute(
    makeReq("GET", "/api/workbench/collab"),
    localRes,
    new URL("http://127.0.0.1/api/workbench/collab"),
  );
  assert.equal(localHandled, true);
  assert.equal(localRes.status, 501);
  assert.equal(localRes.json().code, "WORKBENCH_CAPABILITY_UNSUPPORTED");
});
