import test from "node:test";
import assert from "node:assert/strict";
import { tmpdir } from "node:os";
import { mkdtemp, rm } from "node:fs/promises";
import { join } from "node:path";
import { createGateway } from "../../gateway/create-gateway.mjs";

test("The assembled mobile gateway serves recap through its Worker and preserves the validator", async t => {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-recap-"));
  const open = server => new Promise(resolve => {
    server.listen(0, "127.0.0.1", () => resolve("http://127.0.0.1:" + server.address().port));
  });
  const appKey = "isolated-app-key";
  let gateway;
  try {
    gateway = await createGateway({
      stateDir: dir, recapDirectory: dir, appKey, antigravityUsageSnapshot: null,
      codexHome: dir, antigravityBrain: dir,
    });
    const origin = await open(gateway.server);
    const headers = { "x-pocket-app-key": "isolated-app-key" };
    const url = origin + "/api/timeline?view=usage-recap&key=2026-11-25";
    const denied = await fetch(url);
    assert.equal(denied.status, 401);
    await denied.arrayBuffer();
    const response = await fetch(url, { headers });
    assert.equal(response.status, 200);
    const payload = await response.json();
    assert.equal(payload.ok, true);
    assert.equal(payload.summary.totalRequests, 0);
    const etag = response.headers.get("etag");
    assert.match(etag, /^"[a-f0-9]{32}"$/);
    const cached = await fetch(url, { headers: { ...headers, "if-none-match": etag } });
    await cached.arrayBuffer();
    assert.equal(cached.status, 304);
    const mobileTarget = "/m/v1/json/timeline?view=usage-recap&key=2026-11-25";
    const mobile = origin + mobileTarget;
    const uncredentialed = await fetch(mobile);
    assert.equal(uncredentialed.status, 401);
    await uncredentialed.arrayBuffer();
    const forged = await fetch(mobile, { headers: {
      ...headers, "x-pocket-edge": "relay", "x-pocket-device-id": "fake-device",
    } });
    assert.equal(forged.status, 403);
    await forged.arrayBuffer();
    for (const [entry, request] of [
      ["mobile LAN", (fields) => fetch(mobile, { headers: { ...headers, ...fields } })],
      ["bearer", (fields) => fetch(url, { headers: { authorization: "Bearer " + appKey, ...fields } })],
    ]) {
      const first = await request({});
      assert.equal(first.status, 200, entry);
      assert.deepEqual(await first.json(), payload);
      const replay = await request({ "if-none-match": etag });
      assert.equal(replay.status, 304, entry);
    }
    const badDate = await fetch(origin + "/api/timeline?view=usage-recap&key=invalid", { headers });
    assert.equal(badDate.status, 400);
    assert.equal((await badDate.json()).error, "INVALID_RECAP_KEY");
  } finally {
    await gateway?.close();
    await rm(dir, { recursive: true, force: true });
  }
});
