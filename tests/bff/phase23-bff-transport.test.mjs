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
    const headers = { "x-pocket-app-key": appKey, "accept-encoding": "identity" };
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
    const { generatedAt, ...snapshot } = payload;
    assert.ok(Number.isFinite(Date.parse(generatedAt)));
    const assertSnapshot = async (res, entry) => {
      assert.equal(res.status, 200, entry);
      const { generatedAt: observedAt, ...current } = await res.json();
      assert.ok(Number.isFinite(Date.parse(observedAt)), entry);
      assert.deepEqual(current, snapshot, entry);
      const validator = res.headers.get("etag");
      assert.match(validator, /^"[a-f0-9]{32}"$/, entry);
      if (observedAt === generatedAt) assert.equal(validator, etag, entry);
      else assert.notEqual(validator, etag, entry);
      return validator;
    };
    const assertConditional = async (request, validator, entry) => {
      const res = await request({ "if-none-match": validator });
      if (res.status === 304) {
        assert.equal(res.headers.get("etag"), validator, entry);
        assert.equal((await res.arrayBuffer()).byteLength, 0, entry);
      } else {
        assert.notEqual(await assertSnapshot(res, entry), validator, entry);
      }
    };
    await assertConditional(fields => fetch(url, { headers: { ...headers, ...fields } }), etag, "app key");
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
      ["bearer", (fields) => fetch(url, { headers: {
        authorization: "Bearer " + appKey, "accept-encoding": "identity", ...fields,
      } })],
    ]) {
      const validator = await assertSnapshot(await request({}), entry);
      await assertConditional(request, validator, entry);
    }
    const badDate = await fetch(origin + "/api/timeline?view=usage-recap&key=invalid", { headers });
    assert.equal(badDate.status, 400);
    assert.equal((await badDate.json()).error, "INVALID_RECAP_KEY");
  } finally {
    await gateway?.close();
    await rm(dir, { recursive: true, force: true });
  }
});
