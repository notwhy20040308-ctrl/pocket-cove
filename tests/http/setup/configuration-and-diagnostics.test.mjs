import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { readdir, readFile } from "node:fs/promises";
import test from "node:test";
import { INITIAL_APP_KEY, rawLoopbackRequest, startIsolatedGateway } from "./setup-fixture.mjs";

test("Setup API: state & qr return valid vector SVG QR and exact agentpocket://pair URI", async (t) => {
  const { port, setupToken, configPath } = await startIsolatedGateway(t);

  const stateRes = await rawLoopbackRequest({
    port,
    path: "/__agent_pocket/setup/state",
    headers: { "X-Pocket-Setup-Token": setupToken },
  });
  assert.equal(stateRes.status, 200);
  assert.equal(stateRes.headers["cache-control"], "no-store");
  assert.equal(stateRes.headers["x-frame-options"], "DENY");
  assert.equal(stateRes.headers["access-control-allow-origin"], undefined);

  const state = stateRes.json;
  assert.equal(state.ok, true);
  assert.equal(state.port, port);
  assert.equal(state.configPath, configPath);
  assert.equal(state.configWritable, true);
  assert.equal(state.restartRequired, false);
  assert.equal(state.firewall.supported, true);
  assert.equal(state.firewall.port, port);
  assert.equal(state.firewall.ruleName, `Pocket Cove Gateway ${port}`);
  assert.equal(state.firewall.portAllowed, false);
  assert.ok(Array.isArray(state.addresses) && state.addresses.length >= 3);
  assert.ok(state.addresses.some((a) => a.ip === "10.0.0.42" && a.kind === "lan"));
  assert.ok(state.addresses.some((a) => a.ip === "100.88.12.34" && a.kind === "tailscale"));
  assert.ok(state.addresses.some((a) => a.ip === "127.0.0.1" && a.kind === "loopback"));
  assert.match(state.pairing.svg, /^<svg[^>]*>.*<path d="M.*<\/svg>$/);
  assert.match(state.pairing.pairUri, /^agentpocket:\/\/pair\?v=1&/);
  const parsedPair = new URL(state.pairing.pairUri);
  assert.equal(parsedPair.searchParams.get("key"), INITIAL_APP_KEY);
  assert.equal(parsedPair.searchParams.get("mode"), "lan");

  const qrRes = await rawLoopbackRequest({
    port,
    path: "/__agent_pocket/setup/qr?address=100.88.12.34",
    headers: { "X-Pocket-Setup-Token": setupToken },
  });
  assert.equal(qrRes.status, 200);
  assert.equal(qrRes.json.address, "100.88.12.34");
  assert.match(qrRes.json.svg, /^<svg[^>]*>.*<\/svg>$/);
  const tsUri = new URL(qrRes.json.pairUri);
  assert.equal(tsUri.searchParams.get("lan"), `http://100.88.12.34:${port}`);
  assert.equal(tsUri.searchParams.get("key"), INITIAL_APP_KEY);

  const badQr = await rawLoopbackRequest({
    port,
    path: "/__agent_pocket/setup/qr?address=" + encodeURIComponent("http://evil.com/x"),
    headers: { "X-Pocket-Setup-Token": setupToken },
  });
  assert.equal(badQr.status, 400);
  assert.equal(badQr.json?.code, "INVALID_ADDRESS");
});

test("Setup API: POST /config atomically saves validated fields, preserves unknown keys, writes .bak, and rejects invalid inputs with 422", async (t) => {
  const { dir, configPath, port, setupToken } = await startIsolatedGateway(t);
  const beforeRaw = await readFile(configPath, "utf8");

  for (const invalidBody of [
    { host: "10.0.0.99", port: 8899 },
    { host: "evil.example", port: 8899 },
    { host: "127.0.0.1", port: 80 },
    { host: "127.0.0.1", port: 70000 },
    { host: "127.0.0.1", port: 8899.5 },
    { host: "127.0.0.1", port: "8899" },
    { documentRoots: [""] },
    { documentRoots: "not-an-array" },
    { codexExe: "bad\nline" },
  ]) {
    const bad = await rawLoopbackRequest({
      port,
      method: "POST",
      path: "/__agent_pocket/setup/config",
      headers: {
        "X-Pocket-Setup-Token": setupToken,
        "Content-Type": "application/json",
        Origin: `http://127.0.0.1:${port}`,
        "Sec-Fetch-Site": "same-origin",
      },
      body: invalidBody,
    });
    assert.equal(bad.status, 422, `expected 422 for ${JSON.stringify(invalidBody)}`);
    assert.equal(bad.json?.code, "INVALID_CONFIG");
  }
  assert.equal(await readFile(configPath, "utf8"), beforeRaw, "invalid saves must leave gateway.json untouched");
  assert.deepEqual((await readdir(dir)).filter((n) => n.includes(".tmp.")), []);

  const saveRes = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/config",
    headers: {
      "X-Pocket-Setup-Token": setupToken,
      "Content-Type": "application/json",
      Origin: `http://127.0.0.1:${port}`,
      "Sec-Fetch-Site": "same-origin",
    },
    body: {
      host: "0.0.0.0",
      port: 9123,
      codexExe: "codex",
      documentRoots: ["D:/workspace/demo"],
      apmConnectionFile: "",
    },
  });
  assert.equal(saveRes.status, 200);
  assert.equal(saveRes.json.ok, true);
  assert.equal(saveRes.json.saved, true);
  assert.equal(saveRes.json.restartRequired, true);
  assert.ok(saveRes.json.restartReasons.includes("host"));
  assert.ok(saveRes.json.restartReasons.includes("port"));

  const afterParsed = JSON.parse(await readFile(configPath, "utf8"));
  assert.equal(afterParsed.host, "0.0.0.0");
  assert.equal(afterParsed.port, 9123);
  assert.equal(afterParsed.codexExe, "codex");
  assert.deepEqual(afterParsed.documentRoots, ["D:/workspace/demo"]);
  assert.equal(afterParsed.apmConnectionFile, null);
  assert.equal(afterParsed.appKey, INITIAL_APP_KEY);
  assert.deepEqual(afterParsed.customAdvancedFlag, { preserved: true, count: 42 });
  assert.deepEqual(afterParsed.allowedOrigins, ["https://keep-untouched.example"]);

  assert.equal(existsSync(`${configPath}.bak`), true);
  assert.equal(await readFile(`${configPath}.bak`, "utf8"), beforeRaw);
  assert.deepEqual((await readdir(dir)).filter((n) => n.includes(".tmp.")), []);
});

test("Setup API: POST /config returns 409 CONFIG_PATH_UNAVAILABLE when running without a writable config file", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t, { withConfigFile: false });
  const res = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/config",
    headers: { "X-Pocket-Setup-Token": setupToken, "Content-Type": "application/json" },
    body: { host: "127.0.0.1", port: 8899 },
  });
  assert.equal(res.status, 409);
  assert.equal(res.json?.code, "CONFIG_PATH_UNAVAILABLE");
});

test("Setup API: POST /rotate-key persists atomically, applies live immediately, invalidates old appKey, and returns fresh QR", async (t) => {
  const { configPath, port, setupToken } = await startIsolatedGateway(t);

  const beforeHealth = await rawLoopbackRequest({
    port,
    path: "/api/health?readonly=1",
    headers: { "X-Pocket-App-Key": INITIAL_APP_KEY },
  });
  assert.equal(beforeHealth.status, 200);

  const rotRes = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/rotate-key",
    headers: {
      "X-Pocket-Setup-Token": setupToken,
      "Content-Type": "application/json",
      Origin: `http://127.0.0.1:${port}`,
    },
    body: { address: "10.0.0.42" },
  });
  assert.equal(rotRes.status, 200);
  assert.equal(rotRes.json.ok, true);
  assert.equal(rotRes.json.rotated, true);
  assert.equal(rotRes.json.persisted, true);
  assert.equal(rotRes.json.appliedLive, true);
  assert.equal(rotRes.json.restartRequired, false);
  const newKey = rotRes.json.appKey;
  assert.ok(typeof newKey === "string" && newKey.length >= 32);
  assert.notEqual(newKey, INITIAL_APP_KEY);
  assert.match(rotRes.json.svg, /^<svg[^>]*>.*<\/svg>$/);
  assert.equal(new URL(rotRes.json.pairUri).searchParams.get("key"), newKey);
  assert.equal(new URL(rotRes.json.pairUri).searchParams.get("lan"), `http://10.0.0.42:${port}`);

  const disk = JSON.parse(await readFile(configPath, "utf8"));
  assert.equal(disk.appKey, newKey);
  assert.deepEqual(disk.customAdvancedFlag, { preserved: true, count: 42 });
  assert.equal(existsSync(`${configPath}.bak`), true);

  // Old key must fail immediately; new key must succeed immediately!
  const oldHealth = await rawLoopbackRequest({
    port,
    path: "/api/health?readonly=1",
    headers: { "X-Pocket-App-Key": INITIAL_APP_KEY },
  });
  assert.equal(oldHealth.status, 401);

  const newHealth = await rawLoopbackRequest({
    port,
    path: "/api/health?readonly=1",
    headers: { "X-Pocket-App-Key": newKey },
  });
  assert.equal(newHealth.status, 200);
  assert.equal(newHealth.json?.ok, true);
});

test("Setup API: POST /sentinel returns structured diagnostic checks without leaking secrets", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t);
  const res = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/sentinel",
    headers: {
      "X-Pocket-Setup-Token": setupToken,
      "Content-Type": "application/json",
      Origin: `http://127.0.0.1:${port}`,
    },
    body: {},
  });
  assert.equal(res.status, 200);
  assert.equal(res.json.ok, true);
  assert.ok(typeof res.json.checkedAt === "string");
  assert.ok(Array.isArray(res.json.checks) && res.json.checks.length >= 2);
  assert.equal(res.json.checks[0].id, "gateway");
  assert.equal(res.json.checks[0].status, "pass");
  assert.ok(!res.text.includes(INITIAL_APP_KEY));
  assert.ok(!res.text.includes(setupToken));
});
