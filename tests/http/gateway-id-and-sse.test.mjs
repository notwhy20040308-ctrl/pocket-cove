import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { createPrivateIngress } from "../../gateway/http/tailscale-ingress.mjs";

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

test("independent processes reuse the state directory ID and repair a damaged ID once", async () => {
  const dir = await mkdtemp(join(tmpdir(), "gateway-id-"));
  const start = () => {
    const module = new URL("../../gateway/storage/gateway-identity.mjs", import.meta.url);
    const script = `import { loadGatewayId } from ${JSON.stringify(module.href)};
      console.log(await loadGatewayId(process.argv[1]));`;
    return execFileSync(process.execPath, ["--input-type=module", "-e", script, dir],
      { encoding: "utf8", windowsHide: true }).trim();
  };
  try {
    const path = join(dir, "gateway-id");
    const first = start();
    assert.match(first, uuid);
    assert.equal(start(), first);
    await writeFile(path, "partial\ninvalid");
    const repaired = start();
    assert.match(repaired, uuid);
    assert.notEqual(repaired, first);
    assert.equal((await readFile(path, "utf8")).trim(), repaired);
    assert.equal(start(), repaired);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test("health, directory, history and SSE expose the same persistent gateway ID", async () => {
  const root = await mkdtemp(join(tmpdir(), "gateway-id-http-"));
  const appKey = "local-id-test";
  // The private ingress requests identity. Compare the same representation on LAN.
  const headers = { "X-Pocket-App-Key": appKey, "accept-encoding": "identity" };
  const session = "/api/agents/sessions/" + encodeURIComponent("antigravity:test-session");
  const stateDir = join(root, "gateway");
  const brain = join(root, "brain");
  const logs = join(brain, "test-session", ".system_generated", "logs");
  let gateway, ingress;
  const connection = new AbortController();
  try {
    await mkdir(logs, { recursive: true });
    await writeFile(join(logs, "transcript.jsonl"), JSON.stringify({
      source: "USER_EXPLICIT", type: "USER_INPUT", status: "DONE", created_at: new Date().toISOString(),
      step_index: 1, content: "hello",
    }) + "\n");
    gateway = await createGateway({
      appKey, stateDir, antigravityBrain: brain, antigravityUsageSnapshot: null,
      codexHome: root, lumiDatabase: join(root, "unused.sqlite"), lumiBaseUrl: "http://127.0.0.1:1",
      fridgeBaseUrl: "http://127.0.0.1:1",
    });
    await new Promise(resolve => gateway.server.listen(0, "127.0.0.1", resolve));
    const origin = "http://127.0.0.1:" + gateway.server.address().port;
    const id = (await readFile(join(stateDir, "gateway-id"), "utf8")).trim();
    assert.match(id, uuid);
    const get = async (path, expected = 200, options = {}) => {
      const res = await fetch(origin + path, { headers, ...options });
      assert.equal(res.status, expected, path);
      assert.equal(res.headers.get("X-Pocket-Gateway-Id"), id, path);
      return res;
    };
    assert.equal((await (await get("/api/health")).json()).gatewayId, id);
    await (await get("/api/health", 401, { headers: {} })).text();
    const list = await get("/api/agents/sessions?agent=antigravity");
    const directory = await list.json();
    assert.equal(directory.gatewayId, id);
    assert.ok(directory.sessions.some(row => row.id === "antigravity:test-session"));
    await get("/api/agents/sessions?agent=antigravity", 304, {
      headers: { ...headers, "If-None-Match": list.headers.get("etag") },
    });
    const phone = "100.64.0.2";
    ingress = createPrivateIngress([phone], gateway.server.address().port);
    await new Promise(resolve => ingress.listen(0, "127.0.0.1", resolve));
    const privateOrigin = "http://127.0.0.1:" + ingress.address().port;
    const phoneHeaders = { ...headers, "x-forwarded-for": phone, "tailscale-user-login": "fixture" };
    const health = await fetch(privateOrigin + "/api/health", { headers: phoneHeaders });
    assert.equal(health.status, 200);
    assert.equal(health.headers.get("x-pocket-gateway-id"), id);
    assert.equal((await health.json()).gatewayId, id);
    const cached = await fetch(privateOrigin + "/api/agents/sessions?agent=antigravity", {
      headers: { ...phoneHeaders, "If-None-Match": list.headers.get("etag") },
    });
    assert.equal(cached.status, 304);
    assert.equal(cached.headers.get("x-pocket-gateway-id"), id);
    assert.equal(await cached.text(), "");
    assert.equal((await (await get(session + "/messages")).json()).messages[0].text, "hello");
    const res = await get(session + "/stream", 200, {
      signal: AbortSignal.any([connection.signal, AbortSignal.timeout(5000)]),
    });
    assert.match(res.headers.get("content-type"), /text\/event-stream/);
    let frames = "";
    for await (const chunk of res.body.pipeThrough(new TextDecoderStream())) {
      frames += chunk;
      const status = /event: status\ndata: (.+)\n\n/.exec(frames);
      if (status) {
        assert.equal(JSON.parse(status[1]).gatewayId, id);
        return;
      }
    }
    assert.fail("stream ended before the first status");
  } finally {
    connection.abort();
    if (ingress) await new Promise(resolve => ingress.close(resolve));
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  }
});
