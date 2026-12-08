import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { createOverloadGuard } from "../../gateway/http/overload-guard.mjs";
import { createGateway } from "../../gateway/create-gateway.mjs";

test("overload guard healthy state reports real telemetry and never sheds", async () => {
  const guard = createOverloadGuard({ sampleIntervalMs: 40 });
  try {
    const initial = guard.snapshot();
    assert.equal(typeof initial.eventLoopLagP99Ms, "number");
    assert.ok(initial.eventLoopLagP99Ms >= 0);
    assert.equal(typeof initial.eventLoopLagMeanMs, "number");
    assert.ok(initial.eventLoopLagMeanMs >= 0);
    assert.equal(typeof initial.rssMiB, "number");
    assert.ok(initial.rssMiB > 0);
    assert.equal(typeof initial.heapUsedMiB, "number");
    assert.ok(initial.heapUsedMiB > 0);
    assert.equal(initial.overloaded, false);
    assert.equal(initial.reason, null);
    assert.equal(initial.shedCount, 0);

    await delay(70);
    const sampled = guard.sample();
    assert.ok(sampled.eventLoopLagP99Ms >= 0);
    assert.ok(sampled.rssMiB > 0);
    assert.equal(sampled.overloaded, false);
    assert.equal(guard.shouldShed("/api/sessions"), false);
    assert.equal(guard.shouldShed("/api/usage-recap"), false);
    assert.deepEqual(guard.checkRequest({ url: "/api/sessions" }, "/api/sessions"), { shed: false });
  } finally {
    guard.stop();
    // Idempotent second stop should not throw.
    guard.stop();
  }
});

test("overload guard requires sustained lag breach, sheds heavy routes with 503, and always exempts critical paths", () => {
  let lag = { p99Ms: 12, meanMs: 4, maxMs: 18 };
  let mem = { rssMiB: 220, heapUsedMiB: 90 };
  const guard = createOverloadGuard({
    sampleIntervalMs: 0,
    maxEventLoopLagP99Ms: 2500,
    maxRssMiB: 1536,
    sustainedSamples: 2,
    retryAfterSec: 2,
    sampleLoop: () => lag,
    sampleMemory: () => mem,
  });

  try {
    // Single transient spike must NOT trigger false 503s.
    lag = { p99Ms: 3100, meanMs: 1400, maxMs: 3500 };
    const spike1 = guard.sample();
    assert.equal(spike1.overloaded, false);
    assert.equal(guard.shouldShed("/api/sessions"), false);

    // Second consecutive sample above threshold activates emergency shedding.
    const spike2 = guard.sample();
    assert.equal(spike2.overloaded, true);
    assert.equal(spike2.reason, "event_loop_lag");
    assert.equal(guard.shouldShed("/api/sessions"), true);
    assert.equal(guard.shouldShed("/api/agents/sessions"), true);
    assert.equal(guard.shouldShed("/api/usage-recap"), true);
    assert.equal(guard.shouldShed("/api/timeline?view=usage-recap"), true);

    const d1 = guard.checkRequest({ url: "/api/sessions" }, "/api/sessions");
    assert.deepEqual(d1, { shed: true, status: 503, retryAfterSec: 2, reason: "event_loop_lag" });
    const d2 = guard.checkRequest({ url: "/api/usage-recap" }, "/api/usage-recap");
    assert.deepEqual(d2, { shed: true, status: 503, retryAfterSec: 2, reason: "event_loop_lag" });
    assert.equal(guard.snapshot().shedCount, 2);

    // Exempt paths must NEVER be shed even under severe overload.
    const exemptPaths = [
      "/api/health",
      "/api/health?readonly=1",
      "/api/runtime/v1/health",
      "/api/stream",
      "/api/agents/sessions/codex%3Aabc/stream",
      "/api/pending-interactions/stream",
      "/api/app/v3/catalog",
      "/api/app/update/latest",
      "/api/app/updates/current",
      "/api/app/updates/211/apk",
      "/__agent_pocket/stop",
      "/__agent_pocket/artifacts",
    ];
    for (const path of exemptPaths) {
      assert.equal(guard.shouldShed(path), false, `expected exempt path not shed: ${path}`);
      assert.deepEqual(guard.checkRequest({ url: path }, path), { shed: false }, `expected exempt checkRequest: ${path}`);
    }
    assert.equal(guard.snapshot().shedCount, 2);

    // Recovery below threshold clears overload state immediately.
    lag = { p99Ms: 35, meanMs: 10, maxMs: 50 };
    const recovered = guard.sample();
    assert.equal(recovered.overloaded, false);
    assert.equal(recovered.reason, null);
    assert.equal(guard.shouldShed("/api/sessions"), false);
  } finally {
    guard.stop();
  }
});

test("overload guard triggers on sustained RSS breach and reports high_rss reason", () => {
  let mem = { rssMiB: 1620, heapUsedMiB: 1200 };
  const guard = createOverloadGuard({
    sampleIntervalMs: 0,
    maxEventLoopLagP99Ms: 2500,
    maxRssMiB: 1536,
    sustainedSamples: 2,
    sampleLoop: () => ({ p99Ms: 15, meanMs: 5, maxMs: 22 }),
    sampleMemory: () => mem,
  });

  try {
    guard.sample();
    assert.equal(guard.snapshot().overloaded, false);
    const snap = guard.sample();
    assert.equal(snap.overloaded, true);
    assert.equal(snap.reason, "high_rss");
    assert.equal(snap.rssMiB, 1620);

    const decision = guard.checkRequest({ url: "/api/usage-recap" }, "/api/usage-recap");
    assert.deepEqual(decision, { shed: true, status: 503, retryAfterSec: 2, reason: "high_rss" });
    assert.equal(guard.shouldShed("/api/health"), false);
    assert.equal(guard.shouldShed("/api/stream"), false);
    assert.equal(guard.shouldShed("/api/app/v3/catalog"), false);

    mem = { rssMiB: 512, heapUsedMiB: 200 };
    const healed = guard.sample();
    assert.equal(healed.overloaded, false);
    assert.equal(healed.reason, null);
  } finally {
    guard.stop();
  }
});

test("gateway wires overload guard into /api/health telemetry, 503 shedding, and clean shutdown", async () => {
  const root = await mkdtemp(join(tmpdir(), "ap-overload-http-"));
  const appKey = "overload-test-key";
  const headers = { "X-Pocket-App-Key": appKey };
  const v3Dir = join(root, "v3-catalog");
  await mkdir(join(v3Dir, "themes", "test-mat"), { recursive: true });
  await writeFile(
    join(v3Dir, "themes", "test-mat", "theme.json"),
    JSON.stringify({ id: "test-mat", displayName: "Test", version: "1.0.0" }),
  );
  await writeFile(
    join(v3Dir, "themes", "test-mat", "backdrop.frag"),
    "#version 300 es\nprecision mediump float;\nout vec4 fragColor;\nvoid main(){ fragColor = vec4(1.0); }\n",
  );

  let forcedRssMiB = 180;
  let gateway;
  try {
    gateway = await createGateway({
      appKey,
      stateDir: join(root, "state"),
      v3CatalogDirectory: v3Dir,
      codexHome: root,
      antigravityBrain: root,
      antigravityUsageSnapshot: null,
      lumiDatabase: join(root, "unused.sqlite"),
      lumiBaseUrl: "http://127.0.0.1:1",
      fridgeBaseUrl: "http://127.0.0.1:1",
      overloadGuard: {
        sampleIntervalMs: 25,
        maxRssMiB: 1536,
        sustainedSamples: 2,
        retryAfterSec: 2,
        sampleLoop: () => ({ p99Ms: 8, meanMs: 3, maxMs: 12 }),
        sampleMemory: () => ({ rssMiB: forcedRssMiB, heapUsedMiB: 96 }),
      },
    });
    await new Promise((resolve) => gateway.server.listen(0, "127.0.0.1", resolve));
    const origin = `http://127.0.0.1:${gateway.server.address().port}`;

    // 1. Healthy /api/health includes runtime telemetry and preserves existing fields.
    const healthyRes = await fetch(`${origin}/api/health?readonly=1`, { headers });
    assert.equal(healthyRes.status, 200);
    const healthyBody = await healthyRes.json();
    assert.equal(healthyBody.ok, true);
    assert.equal(healthyBody.app, "agent-pocket-gateway");
    assert.match(healthyBody.version, /^0\.1\.0-coordination\.\d+$/);
    assert.equal(typeof healthyBody.gatewayId, "string");
    assert.equal(typeof healthyBody.sessionWritesHeld, "boolean");
    assert.equal(typeof healthyBody.adapters, "object");
    assert.equal(healthyBody.runtime.overload.overloaded, false);
    assert.ok(healthyBody.runtime.eventLoopLagP99Ms >= 0);
    assert.ok(healthyBody.runtime.rssMiB > 0);

    // 2. Push RSS above threshold and wait for 2 sustained ticks.
    forcedRssMiB = 1800;
    await delay(90);

    // Heavy route sheds with 503 + Retry-After.
    const shedRes = await fetch(`${origin}/api/agents/sessions`, { headers });
    assert.equal(shedRes.status, 503);
    assert.equal(shedRes.headers.get("retry-after"), "2");
    const shedBody = await shedRes.json();
    assert.equal(shedBody.ok, false);
    assert.equal(shedBody.error, "GATEWAY_OVERLOADED");
    assert.equal(shedBody.reason, "high_rss");
    assert.equal(shedBody.retryAfterSec, 2);

    // Exempt routes (/api/health and /api/app/v3/catalog) stay 200 under overload.
    const healthUnderLoad = await fetch(`${origin}/api/health?readonly=1`, { headers });
    assert.equal(healthUnderLoad.status, 200);
    const healthUnderLoadBody = await healthUnderLoad.json();
    assert.equal(healthUnderLoadBody.runtime.overload.overloaded, true);
    assert.equal(healthUnderLoadBody.runtime.overload.reason, "high_rss");
    assert.ok(healthUnderLoadBody.runtime.overload.shedCount >= 1);

    const catalogUnderLoad = await fetch(`${origin}/api/app/v3/catalog`, { headers });
    assert.equal(catalogUnderLoad.status, 200);
    const catalogBody = await catalogUnderLoad.json();
    assert.equal(catalogBody.ok, true);
    assert.equal(catalogBody.themes[0].id, "test-mat");
  } finally {
    await gateway?.close();
    await rm(root, { recursive: true, force: true });
  }
});
