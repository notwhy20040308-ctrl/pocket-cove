import { randomBytes } from "node:crypto";
import { existsSync } from "node:fs";
import { mkdir, readFile, rename, rm, writeFile } from "node:fs/promises";
import { homedir, hostname, networkInterfaces, platform } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { isUsableAppKey } from "../../contracts/app-key.mjs";
import { assertSupportedNodeVersion } from "../../shared/node-version.mjs";
import { browserBridge } from "./browser-bridge.mjs";
import { renderQrUnicode } from "./qr-terminal.mjs";
import { detectTailscaleEnvironment } from "./tailscale-env.mjs";

export { isUsableAppKey };

const pairingExtension = browserBridge?.pairing;

const VIRTUAL_ADAPTER_RE = /(?:vethernet|wsl|hyper-v|docker|virtualbox|vmware|vbox|loopback|teredo|isatap)/i;
const GATEWAY_UUID_RE = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

async function readGatewayIdFromStateDir(stateDir) {
  if (!stateDir) return "";
  try {
    const raw = (await readFile(join(stateDir, "gateway-id"), "utf8")).trim().toLowerCase();
    return GATEWAY_UUID_RE.test(raw) ? raw : "";
  } catch {
    return "";
  }
}

function isPrivateLanIpv4(ip) {
  const parts = String(ip).split(".").map(Number);
  if (parts.length !== 4 || parts.some(n => !Number.isInteger(n) || n < 0 || n > 255)) return false;
  const [a, b] = parts;
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168);
}

function isTailscaleIpv4(ip) {
  const parts = String(ip).split(".").map(Number);
  if (parts.length !== 4 || parts.some(n => !Number.isInteger(n) || n < 0 || n > 255)) return false;
  const [a, b] = parts;
  return a === 100 && b >= 64 && b <= 127;
}

/**
 * Classifies host network interfaces into Tailscale IPv4 and private LAN IPv4 addresses,
 * deprioritizing virtual hypervisor/WSL adapters so phone pairing picks a reachable address first.
 */
export function classifyNetworkInterfaces(ifaces = networkInterfaces()) {
  const tailscale = [];
  const lanPhysical = [];
  const lanVirtual = [];

  for (const [name, entries] of Object.entries(ifaces ?? {})) {
    if (!Array.isArray(entries)) continue;
    const isVirtual = VIRTUAL_ADAPTER_RE.test(name);
    for (const entry of entries) {
      if (!entry || entry.internal) continue;
      const family = typeof entry.family === "number" ? (entry.family === 4 ? "IPv4" : "IPv6") : entry.family;
      if (family !== "IPv4" || !entry.address) continue;
      const ip = entry.address.trim();
      if (isTailscaleIpv4(ip)) {
        if (!tailscale.includes(ip)) tailscale.push(ip);
      } else if (isPrivateLanIpv4(ip)) {
        const target = isVirtual ? lanVirtual : lanPhysical;
        if (!target.includes(ip)) target.push(ip);
      }
    }
  }

  const lan = [...lanPhysical, ...lanVirtual];
  return {
    tailscale,
    lan,
    // Tailscale first so Wi-Fi + 5G + cross-network pairing works out of the box, then physical LAN.
    preferredIp: tailscale[0] ?? lanPhysical[0] ?? lanVirtual[0] ?? "127.0.0.1",
  };
}

export function generateAppKey() {
  return randomBytes(32).toString("base64url");
}

export function detectLocalAgents(home = homedir()) {
  const codexDir = join(home, ".codex");
  const agyDir = join(home, ".gemini", "antigravity");
  return {
    codex: existsSync(codexDir),
    antigravity: existsSync(agyDir),
  };
}

function isPrivateLanUrl(rawUrl) {
  if (!rawUrl || typeof rawUrl !== "string") return false;
  try {
    let host = new URL(rawUrl).hostname.trim().toLowerCase();
    if (host.startsWith("[") && host.endsWith("]")) host = host.slice(1, -1);
    const zoneIdx = host.indexOf("%");
    if (zoneIdx >= 0) host = host.slice(0, zoneIdx);
    if (host.endsWith(".")) host = host.slice(0, -1);
    if (!host || host === "localhost" || host === "::1") return false;
    if (host.endsWith(".ts.net") || host.startsWith("fd7a:115c:a1e0:")) return false;
    if (host.endsWith(".local")) return true;
    const v4 = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(host);
    if (v4) {
      const [a, b, c, d] = v4.slice(1).map(Number);
      if (a > 255 || b > 255 || c > 255 || d > 255) return false;
      if (a === 127) return false;
      if (a === 100 && b >= 64 && b <= 127) return false;
      return a === 10 || (a === 192 && b === 168) || (a === 172 && b >= 16 && b <= 31) || (a === 169 && b === 254);
    }
    if (host.includes(":")) {
      return /^f[cd][0-9a-f]{2}:/.test(host) || /^fe[89ab][0-9a-f]:/.test(host);
    }
    return false;
  } catch {
    return false;
  }
}

/**
 * Builds the standard `agentpocket://pair?v=1&...` URI consumed by Android deep-link & Quick Pair UI.
 */
export function buildPairingUri({
  lanUrl = "",
  tailscaleUrl = "",
  publicUrl = "",
  appKey = "",
  mode = "",
  hostLabel = "",
  gatewayId = "",
}) {
  const params = new URLSearchParams();
  params.set("v", "1");
  const cleanLan = lanUrl.trim().replace(/\/+$/, "");
  const cleanTs = tailscaleUrl.trim().replace(/\/+$/, "");
  const cleanPub = publicUrl.trim().replace(/\/+$/, "");
  if (cleanLan) params.set("lan", cleanLan);
  if (cleanTs) params.set("ts", cleanTs);
  if (cleanPub) params.set("pub", cleanPub);
  if (appKey.trim()) params.set("key", appKey.trim());
  const lanIsPrivate = isPrivateLanUrl(cleanLan);
  const tsIsRealRemote = Boolean(cleanTs && cleanTs !== cleanLan && !isPrivateLanUrl(cleanTs));
  const pubIsRealRemote = Boolean(cleanPub && !isPrivateLanUrl(cleanPub));
  const hasDualLanAndRemote = Boolean(
    (lanIsPrivate && (tsIsRealRemote || pubIsRealRemote))
    || (cleanLan && pubIsRealRemote)
  );
  const effectiveMode = mode || (
    hasDualLanAndRemote ? "auto"
      : (cleanLan || cleanTs) ? "lan"
        : cleanPub ? "public"
          : "auto"
  );
  params.set("mode", effectiveMode);
  const cleanHost = hostLabel.trim().slice(0, 48);
  if (cleanHost) params.set("host", cleanHost);
  const cleanGid = String(gatewayId ?? "").trim().slice(0, 64);
  if (cleanGid) params.set("gid", cleanGid);
  return `agentpocket://pair?${params.toString()}`;
}

export function defaultConfigPath(home = homedir(), env = process.env) {
  return env.AGENT_POCKET_CONFIG ? resolve(env.AGENT_POCKET_CONFIG) : join(home, ".agent-pocket", "gateway.json");
}

export async function initGatewayConfig({
  configPath = defaultConfigPath(),
  port,
  bindMode = "auto", // "auto" | "lan" | "loopback"
  publicUrl = "",
  rotateKey = false,
  printOnly = false,
  preview = false,
  ifaces = networkInterfaces(),
  hostLabel = hostname(),
  home = homedir(),
  gatewayId = "",
  ...extensionOptions
} = {}) {
  const targetPath = resolve(configPath);
  const net = classifyNetworkInterfaces(ifaces);
  let existing = null;
  if (existsSync(targetPath)) {
    const raw = (await readFile(targetPath, "utf8")).replace(/^\uFEFF/, "");
    existing = JSON.parse(raw);
  }

  const effectivePort = Number.isInteger(port) ? port : Number(existing?.port ?? 8899);
  if (!Number.isInteger(effectivePort) || effectivePort < 1 || effectivePort > 65535) {
    throw new RangeError(`Invalid port: ${effectivePort}`);
  }

  const hasLanOrTailscale = net.lan.length > 0 || net.tailscale.length > 0;
  let host;
  if (bindMode === "loopback") {
    host = "127.0.0.1";
  } else if (bindMode === "lan") {
    host = "0.0.0.0";
  } else if (existing?.host) {
    host = existing.host;
  } else {
    host = hasLanOrTailscale ? "0.0.0.0" : "127.0.0.1";
  }

  const appKey = !rotateKey && isUsableAppKey(existing?.appKey)
    ? existing.appKey.trim()
    : generateAppKey();

  const agyDaemonDir = join(home, ".gemini", "antigravity", "daemon");
  const agyExecutable = join(home, ".gemini", "bin", platform() === "win32" ? "agy.exe" : "agy");
  const autoAntigravityAgentApi = existing?.antigravityAgentApi !== undefined
    ? existing.antigravityAgentApi
    : existsSync(agyDaemonDir)
      ? {
          daemonDirectory: agyDaemonDir,
          ...(existsSync(agyExecutable) ? { executable: agyExecutable } : {}),
          pendingInteractions: { enabled: true, readOnly: false },
        }
      : undefined;

  const nextConfig = {
    host,
    port: effectivePort,
    appKey,
    runtimeDirectory: existing?.runtimeDirectory ?? "gateway-runtime",
    attachmentsDirectory: existing?.attachmentsDirectory ?? "attachments",
    recapDirectory: existing?.recapDirectory ?? "recaps",
    defaultWorkspaces: Array.isArray(existing?.defaultWorkspaces) ? existing.defaultWorkspaces : [],
    projectPeers: existing?.projectPeers && typeof existing.projectPeers === "object" ? existing.projectPeers : {},
    customAliases: existing?.customAliases && typeof existing.customAliases === "object" ? existing.customAliases : {},
    codexCommandTransport: existing?.codexCommandTransport ?? "cli",
    codexAccount: existing?.codexAccount ?? false,
    apmConnectionFile: existing?.apmConnectionFile !== undefined ? existing.apmConnectionFile : null,
    ...(autoAntigravityAgentApi !== undefined ? { antigravityAgentApi: autoAntigravityAgentApi } : {}),
    ...(existing ?? {}),
    ...(existing?.antigravityAgentApi === undefined && autoAntigravityAgentApi !== undefined
      ? { antigravityAgentApi: autoAntigravityAgentApi }
      : {}),
    host,
    port: effectivePort,
    appKey,
  };

  const enabled = pairingExtension && extensionOptions[pairingExtension.option];
  if (enabled !== undefined) browserBridge.configure(nextConfig, enabled);

  let created = !existing;
  let wroteFile = false;
  if (!printOnly && !preview) {
    await mkdir(dirname(targetPath), { recursive: true });
    const tempPath = `${targetPath}.${process.pid}.${randomBytes(4).toString("hex")}.tmp`;
    try {
      await writeFile(tempPath, JSON.stringify(nextConfig, null, 2) + "\n", { encoding: "utf8", mode: 0o600 });
      // Validate candidate against the exact runtime gateway config loader before atomically replacing existing config.
      const { readConfig } = await import("../../config.mjs");
      await readConfig(tempPath);
      await rename(tempPath, targetPath);
      wroteFile = true;
    } catch (error) {
      await rm(tempPath, { force: true }).catch(() => {});
      throw error;
    }
  } else if (printOnly && !existing) {
    throw new Error(`Config file does not exist for --print-only: ${targetPath}`);
  }

  const loopbackUrl = `http://127.0.0.1:${effectivePort}`;
  const tailscaleUrls = net.tailscale.map(ip => `http://${ip}:${effectivePort}`);
  const lanUrls = net.lan.map(ip => `http://${ip}:${effectivePort}`);
  const tailscaleEnv = detectTailscaleEnvironment({ ifaces });
  // Prefer Tailscale first for seamless Wi-Fi + 5G pairing, while listening on 0.0.0.0 (LAN + Tailscale).
  const routeCandidates = [...tailscaleUrls, ...lanUrls];
  const runtimeHost = process.env.AGENT_POCKET_HOST ?? host;
  const primaryLanUrl = nextConfig.lanHost ? `http://${nextConfig.lanHost}:${effectivePort}`
    : runtimeHost === "0.0.0.0" || runtimeHost === "::" ? (routeCandidates[0] ?? loopbackUrl)
    : `http://${runtimeHost.includes(":") ? "[" + runtimeHost + "]" : runtimeHost}:${effectivePort}`;
  const qrLanUrl = nextConfig.lanHost ? `http://${nextConfig.lanHost}:${effectivePort}`
    : (runtimeHost === "0.0.0.0" || runtimeHost === "::")
      ? (lanUrls[0] ?? tailscaleUrls[0] ?? loopbackUrl)
      : primaryLanUrl;
  const qrTailscaleUrl = (runtimeHost === "0.0.0.0" || runtimeHost === "::") ? (tailscaleUrls[0] ?? "") : "";

  const stateDir = resolve(dirname(targetPath), nextConfig.runtimeDirectory ?? "gateway-runtime");
  const resolvedGatewayId = String(gatewayId ?? "").trim().toLowerCase()
    || await readGatewayIdFromStateDir(stateDir);

  const pairingUri = buildPairingUri({
    lanUrl: qrLanUrl,
    tailscaleUrl: qrTailscaleUrl,
    publicUrl,
    appKey,
    hostLabel,
    gatewayId: resolvedGatewayId,
  });

  return {
    configPath: targetPath,
    created,
    wroteFile,
    host,
    port: effectivePort,
    appKey,
    gatewayId: resolvedGatewayId,
    loopbackUrl,
    lanUrls,
    tailscaleUrls,
    tailscale: tailscaleEnv,
    primaryLanUrl,
    publicUrl: publicUrl.trim(),
    pairingUri,
    ...pairingExtension?.result(nextConfig, targetPath),
    agents: detectLocalAgents(home),
    firewallCommand: host !== "127.0.0.1" && platform() === "win32"
      ? `netsh advfirewall firewall add rule name="Pocket Cove Gateway ${effectivePort}" dir=in action=allow protocol=TCP localport=${effectivePort}`
      : null,
  };
}

export function parseCliArgs(argv) {
  const opts = { bindMode: "auto", rotateKey: false, printOnly: false, json: false, publicUrl: "" };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--config" && argv[i + 1]) opts.configPath = argv[++i];
    else if (arg === "--port" && argv[i + 1]) opts.port = Number(argv[++i]);
    else if (arg === "--public-url" && argv[i + 1]) opts.publicUrl = argv[++i];
    else if (arg === "--bind" && argv[i + 1]) {
      const mode = argv[++i];
      if (!["auto", "lan", "loopback"].includes(mode)) throw new RangeError(`Invalid --bind value: ${mode}`);
      opts.bindMode = mode;
    }
    else if (arg === "--loopback") opts.bindMode = "loopback";
    else if (arg === "--lan") opts.bindMode = "lan";
    else if (pairingExtension && [pairingExtension.enableFlag, pairingExtension.disableFlag].includes(arg)) {
      const enabled = arg === pairingExtension.enableFlag;
      const option = pairingExtension.option;
      if (opts[option] !== undefined && opts[option] !== enabled) throw new Error("Choose one " + browserBridge.label + " mode");
      opts[option] = enabled;
    }
    else if (arg === "--rotate-key") opts.rotateKey = true;
    else if (arg === "--print-only") opts.printOnly = true;
    else if (arg === "--qr-only") { opts.printOnly = true; opts.qrOnly = true; }
    else if (arg === "--json") opts.json = true;
    else if (arg === "--help" || arg === "-h") opts.help = true;
  }
  if (pairingExtension && opts[pairingExtension.option] !== undefined && opts.printOnly) {
    throw new Error(browserBridge.label + " configuration requires write mode");
  }
  return opts;
}

async function main() {
  assertSupportedNodeVersion();
  const opts = parseCliArgs(process.argv.slice(2));
  if (opts.help) {
    console.log(
      "Usage: node gateway/tools/setup/init-pairing.mjs [--config <path>] [--port 8899] [--bind auto|lan|loopback | --lan | --loopback] [--public-url https://...] [--rotate-key]" +
      (pairingExtension ? ` [${pairingExtension.enableFlag} | ${pairingExtension.disableFlag}]` : "") +
      " [--print-only | --qr-only] [--json]"
    );
    return;
  }
  const result = await initGatewayConfig(opts);
  if (opts.json) {
    console.log(JSON.stringify(result, null, 2));
    return;
  }

  const loopback = ["127.0.0.1", "localhost", "[::1]"].includes(new URL(result.primaryLanUrl).hostname);
  if (opts.qrOnly) {
    if (loopback && !result.publicUrl) {
      throw new Error("Connect this PC and the phone to the same LAN before pairing.");
    }
    console.log(renderQrUnicode(result.pairingUri));
    return;
  }
  console.log("\n=== Pocket Cove (掌湾) Local Gateway Setup (Zero Cloud Relay) ===");
  console.log(`Config:      ${result.configPath} (${result.created ? "created" : result.wroteFile ? "updated" : "read-only"})`);
  console.log(`Bind:        ${result.host}:${result.port}`);
  if (result.host === "0.0.0.0") {
    console.log("Note:        Listening on local network (0.0.0.0) for phone pairing. Use --bind loopback for localhost-only mode.");
  }
  console.log(`Local AI:    Codex=${result.agents.codex ? "detected" : "not found"}, Antigravity=${result.agents.antigravity ? "detected" : "not found"}`);
  pairingExtension?.print(result, opts[pairingExtension.option]);
  if (result.lanUrls.length > 0) console.log(`LAN URL(s):  ${result.lanUrls.join(", ")}`);
  if (result.tailscaleUrls.length > 0) {
    console.log(`Tailscale:   ${result.tailscaleUrls.join(", ")} (ready — Wi-Fi + 5G dual-route enabled)`);
  } else if (result.tailscale?.status === "installed_offline") {
    console.log("Tailscale:   installed but offline — open Tailscale and sign in for effortless 5G / company-PC access.");
  } else if (result.tailscale) {
    console.log(`Tailscale:   not installed (recommended for 5G & multi-PC access)`);
    console.log(`             Install: ${result.tailscale.installCommand}  or  ${result.tailscale.downloadUrl}`);
  }
  console.log(`USB Loopback:${result.loopbackUrl}  (adb reverse tcp:${result.port} tcp:${result.port})`);
  if (result.firewallCommand) {
    console.log(`\nWindows Firewall (run once as Admin if LAN phone cannot reach port ${result.port}):`);
    console.log(`  ${result.firewallCommand}`);
  }
  if (!loopback || result.publicUrl) {
    console.log("\nScan QR with your phone's system camera (opens Pocket Cove directly), or copy the pairing URI below and paste it in Pocket Cove → Settings → Connection.\n");
    console.log(renderQrUnicode(result.pairingUri));
    if (process.stdout.isTTY) console.log(`\nPairing URI (Pocket Cove → Settings → Connection):\n  ${result.pairingUri}`);
  } else {
    console.log("\nThis profile currently listens on loopback. Configure a reachable LAN address for phone pairing.");
  }
  console.log("\nStart Gateway:");
  if (platform() === "win32") {
    console.log(`  set "AGENT_POCKET_CONFIG=${result.configPath}"\n  START.cmd`);
  } else {
    console.log(`  AGENT_POCKET_CONFIG="${result.configPath}" node gateway/main.mjs`);
  }
  console.log("");
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch(err => {
    console.error("Pocket Cove (掌湾) init failed:", err.message);
    process.exitCode = 1;
  });
}
