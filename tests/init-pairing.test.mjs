import test from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { encodeQrMatrix, renderQrUnicode } from "../gateway/tools/setup/qr-terminal.mjs";
import {
  buildPairingUri,
  classifyNetworkInterfaces,
  initGatewayConfig,
  isUsableAppKey,
} from "../gateway/tools/setup/init-pairing.mjs";

const execFileAsync = promisify(execFile);

test("QR encoder produces valid finder patterns, dark module, and scannable half-block output across versions", () => {
  const shortUri = "agentpocket://pair?v=1&lan=http%3A%2F%2F192.168.99.6%3A8899&key=AbCdEfGhIjKlMnOpQrStUvWxYz0123456789&mode=lan";
  const longUri = buildPairingUri({
    lanUrl: "http://192.168.99.6:8899",
    publicUrl: "https://pocket.example.internal:9443",
    appKey: "0123456789abcdef0123456789abcdef0123456789a",
    hostLabel: "WINDOWS-WORKSTATION-MAIN",
  });

  for (const uri of [shortUri, longUri]) {
    const { version, size, matrix } = encodeQrMatrix(uri);
    assert.ok(version >= 4 && version <= 12, `unexpected QR version ${version}`);
    assert.equal(size, version * 4 + 17);
    assert.equal(matrix.length, size);
    assert.equal(matrix[0].length, size);
    // Top-left, top-right, bottom-left 7x7 finder corners + center 3x3 dark core
    for (const [r0, c0] of [[0, 0], [0, size - 7], [size - 7, 0]]) {
      assert.equal(matrix[r0][c0], 1);
      assert.equal(matrix[r0 + 3][c0 + 3], 1);
      assert.equal(matrix[r0 + 1][c0 + 1], 0);
    }
    // Mandatory dark module at (size - 8, 8)
    assert.equal(matrix[size - 8][8], 1);

    const rendered = renderQrUnicode(uri);
    const lines = rendered.split("\n");
    assert.ok(lines.length >= Math.ceil((size + 4) / 2));
    assert.ok(lines.every(line => /^[█▀▄ ]+$/.test(line)));
  }
});

test("classifyNetworkInterfaces prioritizes Tailscale first, then physical LAN over WSL/Hyper-V virtual adapters", () => {
  const result = classifyNetworkInterfaces({
    "vEthernet (WSL)": [{ address: "172.24.128.1", family: "IPv4", internal: false }],
    "Tailscale": [{ address: "100.88.12.34", family: "IPv4", internal: false }],
    "Wi-Fi": [
      { address: "fe80::1", family: "IPv6", internal: false },
      { address: "192.168.1.42", family: "IPv4", internal: false },
    ],
    "Loopback": [{ address: "127.0.0.1", family: "IPv4", internal: true }],
  });
  assert.deepEqual(result.tailscale, ["100.88.12.34"]);
  assert.deepEqual(result.lan, ["192.168.1.42", "172.24.128.1"]);
  assert.equal(result.preferredIp, "100.88.12.34");
});

test("initGatewayConfig creates valid gateway.json, preserves existing appKey, and supports rotate/print-only", async () => {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-init-"));
  const cfgPath = join(dir, "gateway.json");
  const mockIfaces = {
    "Ethernet": [{ address: "192.168.50.10", family: "IPv4", internal: false }],
    "Tailscale": [{ address: "100.101.2.3", family: "IPv4", internal: false }],
  };
  try {
    // 1. Fresh creation: binds 0.0.0.0 (LAN + Tailscale), prefers Tailscale as primary route, and embeds both lan & ts in QR
    const first = await initGatewayConfig({ configPath: cfgPath, ifaces: mockIfaces, hostLabel: "DEV-PC" });
    assert.equal(first.created, true);
    assert.equal(first.wroteFile, true);
    assert.equal(first.host, "0.0.0.0");
    assert.equal(first.port, 8899);
    assert.ok(isUsableAppKey(first.appKey));
    assert.equal(first.primaryLanUrl, "http://100.101.2.3:8899");
    assert.equal(first.tailscale.status, "connected");
    assert.equal(first.tailscale.primaryIp, "100.101.2.3");
    assert.match(first.pairingUri, /^agentpocket:\/\/pair\?v=1&/);
    const parsedUri = new URL(first.pairingUri);
    assert.equal(parsedUri.searchParams.get("lan"), "http://192.168.50.10:8899");
    assert.equal(parsedUri.searchParams.get("ts"), "http://100.101.2.3:8899");
    assert.equal(parsedUri.searchParams.get("key"), first.appKey);
    // Managed gateways can bind their primary listener to loopback and expose
    // a separate LAN listener. The phone must receive the latter.
    const managedPath = join(dir, "managed.json");
    await writeFile(managedPath, JSON.stringify({
      host: "127.0.0.1", port: 8899, lanHost: "192.168.50.10", appKey: first.appKey,
    }));
    const managed = await initGatewayConfig({ configPath: managedPath, printOnly: true, ifaces: mockIfaces });
    assert.equal(new URL(managed.pairingUri).searchParams.get("lan"), "http://192.168.50.10:8899");
    assert.equal(parsedUri.searchParams.get("mode"), "auto");
    assert.equal(parsedUri.searchParams.get("host"), "DEV-PC");

    // 2. Idempotent re-run preserves existing appKey
    const second = await initGatewayConfig({ configPath: cfgPath, ifaces: mockIfaces, hostLabel: "DEV-PC" });
    assert.equal(second.created, false);
    assert.equal(second.appKey, first.appKey);

    // 3. Explicit key rotation + public URL -> mode=auto
    const rotated = await initGatewayConfig({
      configPath: cfgPath,
      ifaces: mockIfaces,
      rotateKey: true,
      publicUrl: "https://edge.example.org/",
    });
    assert.notEqual(rotated.appKey, first.appKey);
    const rotUrl = new URL(rotated.pairingUri);
    assert.equal(rotUrl.searchParams.get("pub"), "https://edge.example.org");
    assert.equal(rotUrl.searchParams.get("mode"), "auto");

    // 3b. Dual private LAN addresses (ts=private IP, not real Tailscale) MUST stay mode=lan (not auto)
    const fakeTsUri = buildPairingUri({
      lanUrl: "http://192.168.50.10:8899",
      tailscaleUrl: "http://10.1.2.3:8899",
      appKey: first.appKey,
    });
    assert.equal(new URL(fakeTsUri).searchParams.get("mode"), "lan");
    const sameAddrUri = buildPairingUri({
      lanUrl: "http://192.168.50.10:8899",
      tailscaleUrl: "http://192.168.50.10:8899",
      appKey: first.appKey,
    });
    assert.equal(new URL(sameAddrUri).searchParams.get("mode"), "lan");

    // 4. Placeholder appKey gets replaced automatically
    const saved = JSON.parse(await readFile(cfgPath, "utf8"));
    saved.appKey = "replace-with-random-secret-at-least-16-chars";
    await writeFile(cfgPath, JSON.stringify(saved, null, 2));
    const healed = await initGatewayConfig({ configPath: cfgPath, ifaces: mockIfaces });
    assert.notEqual(healed.appKey, "replace-with-random-secret-at-least-16-chars");
    assert.ok(isUsableAppKey(healed.appKey));

    // 5. CLI --json --print-only runs cleanly end-to-end
    const script = join(process.cwd(), "gateway", "tools", "setup", "init-pairing.mjs");
    const { stdout } = await execFileAsync(process.execPath, [script, "--config", cfgPath, "--print-only", "--json"]);
    const cliOut = JSON.parse(stdout);
    assert.equal(cliOut.wroteFile, false);
    assert.equal(cliOut.appKey, healed.appKey);
    assert.ok(cliOut.pairingUri.startsWith("agentpocket://pair?"));
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});
