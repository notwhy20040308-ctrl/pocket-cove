import test from "node:test";
import assert from "node:assert/strict";
import { detectTailscaleEnvironment } from "../gateway/tools/setup/tailscale-env.mjs";
import { buildSetupPairing } from "../gateway/tools/setup/setup-provider.mjs";
import { formatPairingOutput } from "../gateway/tools/setup/up.mjs";

test("detectTailscaleEnvironment distinguishes connected, installed_offline, and not_installed cleanly", () => {
  const connected = detectTailscaleEnvironment({
    ifaces: {
      Tailscale: [{ address: "100.77.88.99", family: "IPv4", internal: false }],
      WiFi: [{ address: "192.168.1.50", family: "IPv4", internal: false }],
    },
    platform: "win32",
    existsSyncImpl: () => false,
  });
  assert.equal(connected.status, "connected");
  assert.equal(connected.connected, true);
  assert.equal(connected.installed, true);
  assert.equal(connected.primaryIp, "100.77.88.99");

  const offline = detectTailscaleEnvironment({
    ifaces: { WiFi: [{ address: "192.168.1.50", family: "IPv4", internal: false }] },
    platform: "win32",
    env: { ProgramFiles: "C:\\Program Files", PATH: "" },
    existsSyncImpl: (p) => String(p).endsWith("Tailscale\\tailscale.exe"),
  });
  assert.equal(offline.status, "installed_offline");
  assert.equal(offline.installed, true);
  assert.equal(offline.connected, false);

  const missing = detectTailscaleEnvironment({
    ifaces: { WiFi: [{ address: "192.168.1.50", family: "IPv4", internal: false }] },
    platform: "win32",
    env: { ProgramFiles: "C:\\Program Files", PATH: "" },
    existsSyncImpl: () => false,
  });
  assert.equal(missing.status, "not_installed");
  assert.equal(missing.installed, false);
  assert.equal(missing.downloadUrl, "https://tailscale.com/download");
  assert.match(missing.installCommand, /winget install.*Tailscale\.Tailscale/);
});

test("buildSetupPairing embeds Tailscale ts= alongside LAN and formatPairingOutput prints install guide when missing", () => {
  const pairing = buildSetupPairing({
    address: "192.168.1.50",
    port: 8899,
    appKey: "0123456789abcdef0123456789abcdef",
    tailscaleUrl: "http://100.77.88.99:8899",
    hostLabel: "OfficePC",
  });
  const uri = new URL(pairing.pairUri);
  assert.equal(uri.searchParams.get("lan"), "http://192.168.1.50:8899");
  assert.equal(uri.searchParams.get("ts"), "http://100.77.88.99:8899");
  assert.equal(uri.searchParams.get("mode"), "lan");

  const out = formatPairingOutput(
    {
      configPath: "/tmp/gateway.json",
      created: true,
      host: "0.0.0.0",
      port: 8899,
      agents: { codex: true, antigravity: false },
      lanUrls: ["http://192.168.1.50:8899"],
      tailscaleUrls: [],
      tailscale: {
        status: "not_installed",
        installCommand: "winget install -e --id Tailscale.Tailscale",
        downloadUrl: "https://tailscale.com/download",
      },
      loopbackUrl: "http://127.0.0.1:8899",
      primaryLanUrl: "http://192.168.1.50:8899",
      publicUrl: "",
      pairingUri: pairing.pairUri,
      firewallCommand: null,
    },
    null,
    { showQr: false, isTTY: true },
  );
  assert.match(out, /Tailscale:\s+not installed/);
  assert.match(out, /winget install -e --id Tailscale\.Tailscale/);
});
