import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { initGatewayConfig } from "../../../gateway/tools/setup/init-pairing.mjs";
import { defaultSetupProvider } from "../../../gateway/tools/setup/setup-provider.mjs";
import { formatPairingOutput } from "../../../gateway/tools/setup/up.mjs";
import { INITIAL_APP_KEY, rawLoopbackRequest, startIsolatedGateway } from "./setup-fixture.mjs";

const SYNTHETIC_LAN_IP = "10.0.0.42";
const SYNTHETIC_TS_IP = "100.64.12.34";

test("ISS-426: setup state, qr, and rotate-key all embed stable gid and tailscale route in pairUri", async (t) => {
  const customSetupProvider = {
    ...defaultSetupProvider,
    enumerateAddresses: (opts) => defaultSetupProvider.enumerateAddresses({
      ...opts,
      ifaces: {
        "Wi-Fi": [{ address: SYNTHETIC_LAN_IP, family: "IPv4", internal: false }],
        "Tailscale": [{ address: SYNTHETIC_TS_IP, family: "IPv4", internal: false }],
      },
    }),
  };
  const { port, setupToken } = await startIsolatedGateway(t, { customSetupProvider });
  const setupHeaders = { "X-Pocket-Setup-Token": setupToken };

  const healthRes = await rawLoopbackRequest({
    port,
    path: "/api/health?readonly=1",
    headers: { "X-Pocket-App-Key": INITIAL_APP_KEY },
  });
  assert.equal(healthRes.status, 200);
  const expectedGid = healthRes.json?.gatewayId;
  assert.match(expectedGid, /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/);

  const stateRes = await rawLoopbackRequest({
    port,
    path: "/__agent_pocket/setup/state",
    headers: setupHeaders,
  });
  assert.equal(stateRes.status, 200);
  const stateUri = new URL(stateRes.json.pairing.pairUri);
  assert.equal(stateUri.searchParams.get("gid"), expectedGid);
  assert.equal(stateUri.searchParams.get("ts"), `http://${SYNTHETIC_TS_IP}:${port}`);

  const qrRes = await rawLoopbackRequest({
    port,
    path: `/__agent_pocket/setup/qr?address=${SYNTHETIC_LAN_IP}`,
    headers: setupHeaders,
  });
  assert.equal(qrRes.status, 200);
  const qrUri = new URL(qrRes.json.pairUri);
  assert.equal(qrUri.searchParams.get("gid"), expectedGid);
  assert.equal(qrUri.searchParams.get("lan"), `http://${SYNTHETIC_LAN_IP}:${port}`);
  assert.equal(qrUri.searchParams.get("ts"), `http://${SYNTHETIC_TS_IP}:${port}`);

  const rotateRes = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/rotate-key",
    headers: {
      ...setupHeaders,
      Origin: `http://127.0.0.1:${port}`,
      "Content-Type": "application/json",
    },
    body: { address: SYNTHETIC_LAN_IP },
  });
  assert.equal(rotateRes.status, 200);
  const rotatedUri = new URL(rotateRes.json.pairUri);
  assert.equal(rotatedUri.searchParams.get("gid"), expectedGid);
  assert.equal(rotatedUri.searchParams.get("ts"), `http://${SYNTHETIC_TS_IP}:${port}`);
  assert.equal(rotatedUri.searchParams.get("key"), rotateRes.json.appKey);
  assert.notEqual(rotateRes.json.appKey, INITIAL_APP_KEY);
});

test("ISS-426: initGatewayConfig reads persisted gateway-id and formatPairingOutput backfills health gatewayId", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "pocket-cove-gid-init-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));
  const cfgPath = join(dir, "gateway.json");
  const runtimeDir = join(dir, "gateway-runtime");
  await mkdir(runtimeDir, { recursive: true });
  const persistedGid = "11111111-2222-4333-8444-555555555555";
  await writeFile(join(runtimeDir, "gateway-id"), `${persistedGid}\n`, "utf8");

  const ifaces = {
    Ethernet: [{ address: "10.0.50.10", family: "IPv4", internal: false }],
    Tailscale: [{ address: SYNTHETIC_TS_IP, family: "IPv4", internal: false }],
  };
  const setup = await initGatewayConfig({ configPath: cfgPath, ifaces, hostLabel: "WORK-PC" });
  assert.equal(setup.gatewayId, persistedGid);
  const uri = new URL(setup.pairingUri);
  assert.equal(uri.searchParams.get("gid"), persistedGid);

  // First-run fallback: when setup URI had no gid yet, formatPairingOutput attaches health.gatewayId.
  const firstRunUri = "agentpocket://pair?v=1&lan=http%3A%2F%2F10.0.50.10%3A8899&key=K9x2mP8qR4vW7nB1yT5cH3jF6zL0dG2s&mode=lan";
  const output = formatPairingOutput(
    { ...setup, gatewayId: "", pairingUri: firstRunUri },
    { version: "0.1.0-test", gatewayId: persistedGid },
    { showQr: false, isTTY: true },
  );
  assert.ok(output.includes(`gid=${persistedGid}`), `Expected gid=${persistedGid} in CLI pairing output`);
});
