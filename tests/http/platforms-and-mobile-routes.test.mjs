import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createPlatforms, platformDeclarations } from "../../gateway/adapters/index.mjs";
import { createPlatformRegistry } from "../../gateway/core/platform-registry.mjs";
import { createHttpGateway } from "../../gateway/http/server.mjs";
import { registeredMobileOperation } from "../../gateway/http/mobile-transport.mjs";
import * as mobileRoutes from "../../gateway/contracts/mobile-routes.mjs";
import { createPrivateIngress } from "../../gateway/http/tailscale-ingress.mjs";

async function listen(server) {
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  return "http://127.0.0.1:" + server.address().port;
}

function syntheticPlatformDeclaration(id, label, overrides = {}) {
  return {
    id,
    label,
    sessionIdPattern: /^[a-z0-9_-]{1,64}$/i,
    capabilities: {
      canCreate: true,
      canSteer: true,
      canInterrupt: true,
      canArchive: false,
      supportsModelSwitch: true,
      attachmentMode: "local_path",
      modelSettingsScope: "session",
      firstMessage: "inline",
      createPolicySupported: true,
      requiresInitialMessage: true,
      archiveMode: "hidden_local",
      quotaModel: "bucketed",
      ...overrides.capabilities,
    },
    telemetry: { supported: false },
    ...overrides.top,
  };
}

function syntheticPlatformModule(declaration, { onHealth, accountRef = null } = {}) {
  const noop = async () => ({});
  return {
    ...declaration,
    ...(accountRef ? { account: { ref: accountRef, read: async () => ({ platform: declaration.id, status: "ok", quotaPools: [] }) } } : {}),
    session: {
      health: async (options) => {
        onHealth?.(options);
        return { ready: true, detail: declaration.label + " synthetic adapter online" };
      },
      list: async () => [],
      describe: noop,
      page: noop,
      changes: noop,
      validateCursor: noop,
      validateSend: noop,
      send: noop,
      stop: noop,
      interrupt: noop,
      create: noop,
    },
    close: async () => {},
  };
}

test("GET /api/agents/platforms dynamically exposes registered platforms across LAN, /m/v1/, Tailscale, AgentBus, and relay allowlist", async () => {
  const evidence = process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-test");
  await mkdir(evidence, { recursive: true });
  const dir = await mkdtemp(join(evidence, "platforms-endpoint-"));
  let gateway;
  let ingress;
  try {

  const healthCalls = [];
  const fifthDecl = syntheticPlatformDeclaration("nebula", "Nebula Studio", {
    top: { iconKey: "agent", accentColor: "#5588AA" },
  });
  const sixthDecl = syntheticPlatformDeclaration("dormant", "Dormant Lab", {
    capabilities: { canCreate: false, firstMessage: undefined, quotaModel: "none" },
  });
  const declarations = [...platformDeclarations, fifthDecl, sixthDecl];
  const directory = createPlatformRegistry(declarations);
  const appKey = "isolated-platforms-app-key";
  const runtimeToken = "isolated-platforms-runtime-token";
  const phone = "100.64.0.9";

  gateway = await createHttpGateway({
    stateDir: dir,
    appKey,
    runtimeToken,
    codexHome: dir,
    antigravityBrain: dir,
    antigravityUsageSnapshot: null,
    lumiDatabase: join(dir, "unused.sqlite"),
    lumiBaseUrl: "http://127.0.0.1:1",
    aiStudio: {
      browserKey: "isolated-browser-key-for-platforms-endpoint-test",
      sessions: [{ url: "https://aistudio.google.com/prompts/platforms-fixture" }],
    },
  }, {
    directory,
    assemble: (cfg, ctx) => {
      const base = createPlatforms(cfg, ctx);
      const fifth = syntheticPlatformModule(fifthDecl, {
        accountRef: "nebula:local",
        onHealth: (options) => healthCalls.push(options),
      });
      return createPlatformRegistry(declarations, [...base.values(), fifth]);
    },
  });
  const lanOrigin = await listen(gateway.server);
  const runtimeOrigin = await listen(gateway.runtimeServer);
  ingress = createPrivateIngress([phone], gateway.server.address().port);
  const tailscaleOrigin = await listen(ingress);

  const lanHeaders = { "x-pocket-app-key": appKey };
  const tailscaleHeaders = {
    "x-pocket-app-key": appKey,
    "x-forwarded-for": phone,
    "tailscale-user-login": "fixture",
  };

  assert.equal(mobileRoutes.permitted("GET", "/api/agents/platforms"), true);
  assert.equal(mobileRoutes.permitted("GET", "/api/agents/platforms?readonly=1"), true);
  assert.deepEqual(registeredMobileOperation("GET", "agents/platforms", ""), {
    kind: "json",
    target: "/api/agents/platforms",
  });
  for (const method of ["POST", "PATCH", "DELETE"]) {
    assert.equal(mobileRoutes.permitted(method, "/api/agents/platforms"), false, method);
    assert.equal(registeredMobileOperation(method, "agents/platforms", ""), undefined, method);
    const mobileRejected = await fetch(lanOrigin + "/m/v1/json/agents/platforms", {
      method,
      headers: { ...lanHeaders, "content-type": "application/json" },
      body: "{}",
    });
    assert.equal(mobileRejected.status, 404, method);
    assert.equal((await mobileRejected.json()).code, "MOBILE_ROUTE_NOT_FOUND");
  }
  const wrongClass = await fetch(lanOrigin + "/m/v1/stream/agents/platforms", { headers: lanHeaders });
  assert.equal(wrongClass.status, 400);
  assert.equal((await wrongClass.json()).code, "TRANSPORT_CLASS_MISMATCH");

  const [lanRes, mobileRes, tailscaleRes, runtimeRes, healthRes] = await Promise.all([
    fetch(lanOrigin + "/api/agents/platforms", { headers: lanHeaders }),
    fetch(lanOrigin + "/m/v1/json/agents/platforms", { headers: lanHeaders }),
    fetch(tailscaleOrigin + "/api/agents/platforms", { headers: tailscaleHeaders }),
    fetch(runtimeOrigin + "/api/runtime/v1/platforms", { headers: { authorization: "Bearer " + runtimeToken } }),
    fetch(lanOrigin + "/api/health", { headers: lanHeaders }),
  ]);

  for (const [name, res] of [["LAN", lanRes], ["m/v1", mobileRes], ["Tailscale", tailscaleRes], ["Runtime", runtimeRes], ["Health", healthRes]]) {
    assert.equal(res.status, 200, name);
  }
  const [lanBody, mobileBody, tailscaleBody, runtimeBody, healthBody] = await Promise.all([
    lanRes.json(), mobileRes.json(), tailscaleRes.json(), runtimeRes.json(), healthRes.json(),
  ]);

  assert.equal(lanBody.ok, true);
  assert.equal(lanBody.schemaVersion, 1);
  assert.equal(runtimeBody.ok, true);
  assert.equal(runtimeBody.schemaVersion, 1);
  assert.deepEqual(mobileBody, lanBody);
  assert.deepEqual(tailscaleBody, lanBody);

  const ids = lanBody.platforms.map(p => p.id);
  assert.equal(ids.length, declarations.length);
  assert.ok(ids.includes("nebula"), "mock 5th platform registered dynamically");
  assert.ok(ids.includes("dormant"), "unenabled 6th declaration included dynamically");

  const nebula = lanBody.platforms.find(p => p.id === "nebula");
  assert.equal(nebula.label, "Nebula Studio");
  assert.equal(nebula.displayName, "Nebula Studio");
  assert.equal(nebula.iconKey, "agent");
  assert.equal(nebula.accentColor, "#5588AA");
  assert.equal(nebula.quotaModel, "bucketed");
  assert.equal(nebula.ready, true);
  assert.equal(nebula.detail, "Nebula Studio synthetic adapter online");
  assert.deepEqual(nebula.platformMeta, {
    displayName: "Nebula Studio",
    createPolicySupported: true,
    requiresInitialMessage: true,
    archiveMode: "hidden_local",
    quotaModel: "bucketed",
  });
  assert.deepEqual(nebula.accountQuota, {
    quotaModel: "bucketed",
    accountRef: "nebula:local",
  });
  assert.equal(nebula.capabilities.canCreate, true);
  assert.equal(nebula.capabilities.canSteer, true);
  assert.equal(nebula.capabilities.canInterrupt, true);
  assert.equal(nebula.capabilities.canArchive, false);
  assert.equal(nebula.capabilities.supportsModelSwitch, true);
  assert.equal(nebula.capabilities.attachmentMode, "local_path");
  assert.equal(nebula.capabilities.modelSettingsScope, "session");
  assert.equal(nebula.capabilities.firstMessage, "inline");
  assert.deepEqual(nebula.capabilities.sessionPin, {
    mobileWrite: true,
    nativeRead: false,
    nativeWrite: false,
    nativeTimestamp: false,
  });

  const { id: _nebulaId, ...nebulaWithoutId } = nebula;
  assert.deepEqual(healthBody.adapters.nebula, nebulaWithoutId);

  const dormant = lanBody.platforms.find(p => p.id === "dormant");
  assert.equal(dormant.displayName, "Dormant Lab");
  assert.equal(dormant.ready, false);
  assert.equal(dormant.capabilities.canCreate, false);
  assert.equal(Object.hasOwn(healthBody.adapters, "dormant"), false);

  healthCalls.length = 0;
  const readOnlyRes = await fetch(lanOrigin + "/m/v1/json/agents/platforms?readonly=1", { headers: lanHeaders });
  assert.equal(readOnlyRes.status, 200);
  assert.equal((await readOnlyRes.json()).schemaVersion, 1);
  assert.deepEqual(healthCalls, [{ readOnly: true }]);
  } finally {
    if (ingress) {
      ingress.closeAllConnections?.();
      await new Promise(resolve => ingress.close(resolve));
    }
    if (gateway) {
      gateway.server.closeAllConnections?.();
      gateway.runtimeServer.closeAllConnections?.();
      await gateway.close();
    }
    await rm(dir, { recursive: true, force: true });
  }
});

test("mobile route allowlist, transfer classification, and /m/v1/ resolver agree across all transfer classes", () => {
  const mediaBase = "/api/agents/sessions/codex%3Afixture/media/" + "a".repeat(22);
  const cases = [
    ["GET", "/api/agents/platforms", "json", null],
    ["GET", "/api/health?readonly=1", "json", null],
    ["GET", "/api/agents/sessions/codex%3Afixture/stream", "stream", null],
    ["GET", "/api/pending-interactions/stream", "stream", null],
    ["GET", "/api/agents/session-groups/stream", "stream", null],
    ["GET", mediaBase + "/thumb", "download", "thumb"],
    ["GET", mediaBase + "/poster", "download", "thumb"],
    ["GET", mediaBase + "/full", "download", "inline"],
    ["GET", mediaBase + "/clip", "download", "artifact"],
    ["GET", mediaBase + "/lossless", "download", "artifact"],
    ["GET", "/api/agents/sessions/codex%3Afixture/browser/frame", "download", "artifact"],
    ["GET", "/api/attachments/att-20261128-00000000-0000-0000-0000-000000000000?thumb=1", "download", "attachment"],
    ["GET", "/api/app/updates/12/apk?channel=dev", "download", "package"],
    ["GET", "/api/app/updates/12/delta/" + "b".repeat(64), "download", "package"],
  ];

  for (const [method, target, kind, profile] of cases) {
    assert.equal(mobileRoutes.permitted(method, target), true, target);
    assert.equal(mobileRoutes.gatewayPermitted(method, target), true, target);
    assert.deepEqual(mobileRoutes.classifyMobileTransfer(target), { kind, profile }, target);
    const [rawPath, rawQuery = ""] = target.split(/\?(.*)/s);
    const op = registeredMobileOperation(method, rawPath.slice("/api/".length), rawQuery);
    assert.deepEqual(op, profile ? { kind, profile, target } : { kind, target }, target);
  }

  const deviceFileCases = [
    "/api/device/files/roots",
    "/api/device/files/list?root=r_0123456789ab",
    "/api/device/files/list?root=r_0123456789ab&path=docs%2Fspecs",
    "/api/device/files/preview?root=r_0123456789ab&path=README.md",
  ];
  for (const target of deviceFileCases) {
    assert.ok(mobileRoutes.deviceFilesRoute("GET", target), target);
    assert.equal(mobileRoutes.gatewayPermitted("GET", target), true, target);
    assert.deepEqual(mobileRoutes.classifyMobileTransfer(target), { kind: "json", profile: null }, target);
    const [rawPath, rawQuery = ""] = target.split(/\?(.*)/s);
    assert.deepEqual(
      registeredMobileOperation("GET", rawPath.slice("/api/".length), rawQuery),
      { kind: "json", target },
      target,
    );
    for (const writeMethod of ["POST", "PATCH", "DELETE"]) {
      assert.equal(mobileRoutes.deviceFilesRoute(writeMethod, target), undefined, `${writeMethod} ${target}`);
      assert.equal(mobileRoutes.gatewayPermitted(writeMethod, target), false, `${writeMethod} ${target}`);
    }
  }
  assert.equal(mobileRoutes.deviceFilesRoute("GET", "/api/device/files/preview?root=r_0123456789ab"), undefined);
  assert.equal(mobileRoutes.deviceFilesRoute("GET", "/api/device/files/roots?extra=1"), undefined);
});
