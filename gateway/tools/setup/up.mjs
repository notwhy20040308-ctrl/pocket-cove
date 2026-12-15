import { spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
import { readFile } from "node:fs/promises";
import { request as httpRequest } from "node:http";
import { createServer as createTcpServer } from "node:net";
import { networkInterfaces } from "node:os";
import { dirname, join, resolve } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { readConfig } from "../../config.mjs";
import { assertSupportedNodeVersion } from "../../shared/node-version.mjs";
import { initGatewayConfig } from "./init-pairing.mjs";
import { inspectFirewallStatus } from "./setup-provider.mjs";
import { desktopEntry } from "./desktop-entry.mjs";
import { renderQrUnicode } from "./qr-terminal.mjs";

const setupDir = dirname(fileURLToPath(import.meta.url));
const defaultGatewayMain = resolve(setupDir, "..", "..", "main.mjs");
const SAFE_SETUP_URL_RE = /^http:\/\/127\.0\.0\.1:\d{1,5}\/setup(?:#token=[A-Za-z0-9_-]{16,128})?$/;

export function parseUpArgs(argv = []) {
  const opts = {
    bindMode: "auto",
    rotateKey: false,
    publicUrl: "",
    showQr: true,
    timeoutMs: 15_000,
    help: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--config") {
      if (!argv[i + 1]) throw new RangeError("Missing value for --config");
      opts.configPath = argv[++i];
    } else if (arg === "--port") {
      const value = Number(argv[++i]);
      if (!Number.isInteger(value) || value < 1 || value > 65535) {
        throw new RangeError(`Invalid --port value: ${argv[i]}`);
      }
      opts.port = value;
    } else if (arg === "--public-url") {
      if (!argv[i + 1]) throw new RangeError("Missing value for --public-url");
      opts.publicUrl = argv[++i];
    } else if (arg === "--timeout") {
      const value = Number(argv[++i]);
      if (!Number.isFinite(value) || value < 200) {
        throw new RangeError(`Invalid --timeout value: ${argv[i]}`);
      }
      opts.timeoutMs = Math.round(value);
    } else if (arg === "--bind") {
      const value = argv[++i];
      if (!["auto", "lan", "loopback"].includes(value)) {
        throw new RangeError(`Invalid --bind value: ${value}`);
      }
      opts.bindMode = value;
    } else if (arg === "--loopback") {
      opts.bindMode = "loopback";
    } else if (arg === "--lan") {
      opts.bindMode = "lan";
    } else if (arg === "--rotate-key") {
      opts.rotateKey = true;
    } else if (arg === "--no-qr") {
      opts.showQr = false;
    } else if (arg === "--open") {
      opts.open = true;
    } else if (arg === "--desktop-shortcut") {
      opts.desktopShortcut = true;
    } else if (arg === "--restart") {
      opts.restart = true;
    } else if (arg === "--help" || arg === "-h") {
      opts.help = true;
    } else {
      throw new RangeError(`Unknown option: ${arg}`);
    }
  }
  return opts;
}

/**
 * Probes loopback `/api/health` directly via node:http (bypassing HTTP_PROXY/HTTPS_PROXY)
 * to verify both readiness and AgentPocket Gateway service identity.
 */
export function probeGatewayHealth({ port, appKey, timeoutMs = 1500 }) {
  return new Promise((resolveProbe) => {
    let settled = false;
    const finish = (value) => {
      if (settled) return;
      settled = true;
      resolveProbe(value);
    };
    const req = httpRequest(
      {
        hostname: "127.0.0.1",
        port,
        path: "/api/health?readonly=1",
        method: "GET",
        headers: {
          ...(appKey ? { "X-Pocket-App-Key": appKey } : {}),
          Connection: "close",
        },
        timeout: timeoutMs,
      },
      (res) => {
        const chunks = [];
        let length = 0;
        res.on("error", () => finish({ state: "unreachable" }));
        res.on("data", (chunk) => {
          length += chunk.length;
          if (length <= 128 * 1024) chunks.push(chunk);
          else {
            finish({ state: "wrong_service", status: res.statusCode });
            res.destroy();
          }
        });
        res.on("end", () => {
          const status = res.statusCode ?? 0;
          if (status === 401 || status === 403) {
            const body = Buffer.concat(chunks).toString("utf8");
            let code;
            try { code = JSON.parse(body)?.error; } catch { /* non-gateway response */ }
            finish({ state: !appKey && code === "AUTH_REQUIRED" ? "auth_required" : "auth_mismatch", status });
            return;
          }
          if (status !== 200) {
            finish({ state: "wrong_service", status });
            return;
          }
          try {
            const body = JSON.parse(Buffer.concat(chunks).toString("utf8"));
            if (body?.ok === true && body?.app === "agent-pocket-gateway") {
              finish({ state: "ready", status, health: body });
            } else {
              finish({ state: "wrong_service", status, body });
            }
          } catch {
            finish({ state: "wrong_service", status });
          }
        });
      },
    );
    req.on("timeout", () => {
      req.destroy();
      finish({ state: "unreachable" });
    });
    req.on("error", () => {
      finish({ state: "unreachable" });
    });
    req.end();
  });
}

export function buildSetupUiUrl(port, setupToken = "") {
  const base = `http://127.0.0.1:${port}/setup`;
  const clean = typeof setupToken === "string" ? setupToken.trim() : "";
  return clean && /^[A-Za-z0-9_-]{16,128}$/.test(clean) ? `${base}#token=${clean}` : base;
}

export function openBrowserUrl(url, { platform = process.platform, spawnImpl = spawn } = {}) {
  if (typeof url !== "string" || !SAFE_SETUP_URL_RE.test(url)) return false;
  try {
    let child;
    if (platform === "win32") {
      child = spawnImpl("cmd.exe", ["/d", "/c", "start", "", url], {
        detached: true,
        stdio: "ignore",
        windowsHide: true,
      });
    } else if (platform === "darwin") {
      child = spawnImpl("open", [url], { detached: true, stdio: "ignore" });
    } else {
      child = spawnImpl("xdg-open", [url], { detached: true, stdio: "ignore" });
    }
    child?.unref?.();
    return true;
  } catch {
    return false;
  }
}

export async function readRunningControlMarker(configPath) {
  if (!configPath) return null;
  const candidates = [];
  const addCandidate = (filePath) => {
    if (filePath && !candidates.includes(filePath)) candidates.push(filePath);
  };
  try {
    const cfg = await readConfig(configPath);
    if (cfg?.stateDir) addCandidate(join(cfg.stateDir, "control.json"));
  } catch { /* fall back to raw config / conventional runtime directories */ }
  try {
    const raw = JSON.parse((await readFile(configPath, "utf8")).replace(/^\uFEFF/, ""));
    if (typeof raw?.runtimeDirectory === "string" && raw.runtimeDirectory.trim()) {
      addCandidate(join(resolve(dirname(configPath), raw.runtimeDirectory.trim()), "control.json"));
    }
  } catch { /* ignore unreadable config */ }
  addCandidate(join(dirname(configPath), "gateway-runtime", "control.json"));
  addCandidate(join(dirname(configPath), "state", "control.json"));

  for (const filePath of candidates) {
    try {
      const parsed = JSON.parse((await readFile(filePath, "utf8")).replace(/^\uFEFF/, ""));
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) continue;
      return {
        path: filePath,
        token: typeof parsed.token === "string" ? parsed.token.trim() : "",
        setupToken: typeof parsed.setupToken === "string" ? parsed.setupToken.trim() : "",
        pid: Number.isInteger(parsed.pid) ? parsed.pid : Number(parsed.pid) || 0,
        port: Number.isInteger(parsed.port) ? parsed.port : Number(parsed.port) || 0,
      };
    } catch { /* try next candidate */ }
  }
  return null;
}

function sendLoopbackStopRequest({ port, controlToken, timeoutMs = 1500 }) {
  return new Promise((resolveStop) => {
    let settled = false;
    const finish = (ok) => {
      if (settled) return;
      settled = true;
      resolveStop(ok);
    };
    const req = httpRequest(
      {
        hostname: "127.0.0.1",
        port,
        path: "/__agent_pocket/stop",
        method: "POST",
        headers: {
          "X-Pocket-Control": controlToken,
          Connection: "close",
          "Content-Length": 0,
        },
        timeout: timeoutMs,
      },
      (res) => {
        res.resume();
        res.on("end", () => finish(res.statusCode === 200));
      },
    );
    req.on("timeout", () => {
      req.destroy();
      finish(false);
    });
    req.on("error", () => finish(false));
    req.end();
  });
}

export async function stopRunningGateway({
  port,
  controlToken = "",
  appKey = "",
  timeoutMs = 4000,
  pollIntervalMs = 150,
  probeHealth = probeGatewayHealth,
  sendStop = sendLoopbackStopRequest,
} = {}) {
  const hasToken = typeof controlToken === "string" && controlToken.trim().length > 0;
  if (!hasToken) {
    return { stopped: false, usedKill: false, reason: "no_control_marker" };
  }

  if (!await sendStop({ port, controlToken: controlToken.trim(), timeoutMs: 1500 })) {
    return { stopped: false, usedKill: false, reason: "stop_rejected" };
  }

  const startedAt = Date.now();
  const deadline = startedAt + Math.max(500, timeoutMs);

  while (Date.now() < deadline) {
    const probe = await probeHealth({ port, appKey, timeoutMs: 800 });
    if (probe.state === "unreachable") {
      return { stopped: true, usedKill: false };
    }
    await delay(pollIntervalMs, undefined, { ref: false });
  }

  const finalProbe = await probeHealth({ port, appKey, timeoutMs: 800 });
  return { stopped: finalProbe.state === "unreachable", usedKill: false };
}

function withGatewayIdInPairingUri(pairingUri, gatewayId) {
  const cleanGid = String(gatewayId ?? "").trim();
  if (!pairingUri || !cleanGid) return pairingUri;
  try {
    const parsed = new URL(pairingUri);
    if (!parsed.searchParams.get("gid")) {
      parsed.searchParams.set("gid", cleanGid);
      return parsed.toString();
    }
  } catch { /* keep original URI */ }
  return pairingUri;
}

export function formatPairingOutput(setup, health, { showQr = true, alreadyRunning = false, isTTY = Boolean(process.stdout.isTTY), setupUrl = "" } = {}) {
  const effectivePairingUri = withGatewayIdInPairingUri(setup.pairingUri, health?.gatewayId);
  const lines = [];
  lines.push("");
  lines.push(alreadyRunning
    ? "=== Pocket Cove Local Gateway (Already Running) ==="
    : "=== Pocket Cove Local Gateway Ready ===");
  lines.push(`Config:      ${setup.configPath} (${setup.created ? "created" : "reused"})`);
  lines.push(`Bind:        ${setup.host}:${setup.port}`);
  if (setup.host === "0.0.0.0") {
    lines.push("Note:        Listening on local network (0.0.0.0) for phone pairing. Use --bind loopback for localhost-only mode.");
  }
  if (health?.version) lines.push(`Version:     ${health.version}`);
  lines.push(`Local AI:    Codex=${setup.agents.codex ? "detected" : "not found"}, Antigravity=${setup.agents.antigravity ? "detected" : "not found"}`);
  if (setup.lanUrls.length > 0) lines.push(`LAN URL(s):  ${setup.lanUrls.join(", ")}`);
  if (setup.tailscaleUrls.length > 0) {
    lines.push(`Tailscale:   ${setup.tailscaleUrls.join(", ")} (ready — Wi-Fi + 5G dual-route enabled)`);
  } else if (setup.tailscale?.status === "installed_offline") {
    lines.push("Tailscale:   installed but offline — open Tailscale and sign in for 5G / multi-PC access.");
  } else if (setup.tailscale) {
    lines.push(`Tailscale:   not installed (recommended for 5G & multi-PC access)`);
    lines.push(`             Install: ${setup.tailscale.installCommand}  or  ${setup.tailscale.downloadUrl}`);
  }
  lines.push(`Loopback:    ${setup.loopbackUrl}`);
  lines.push(`Local Config UI: ${setupUrl || buildSetupUiUrl(setup.port)}`);
  if (setup.firewallCommand) {
    lines.push(`Firewall:    ${setup.firewallCommand}`);
  }

  const loopbackOnly = ["127.0.0.1", "localhost", "[::1]"].includes(new URL(setup.primaryLanUrl).hostname);
  if (!loopbackOnly || setup.publicUrl) {
    lines.push("");
    lines.push("Scan QR with your phone's system camera (opens Pocket Cove directly), or copy the pairing URI below and paste it in Pocket Cove → Settings → Connection.");
    if (showQr) {
      lines.push("");
      lines.push(renderQrUnicode(effectivePairingUri));
    }
    if (isTTY || !showQr) {
      lines.push("");
      lines.push("Pairing URI:");
      lines.push(`  ${effectivePairingUri}`);
    }
  } else {
    lines.push("");
    lines.push("Listening on loopback only. Connect to a LAN or pass --public-url to generate a phone pairing QR code.");
  }
  lines.push("");
  return lines.join("\n");
}

function forwardSignals(child, targetProcess = process) {
  let cleaned = false;
  const forward = (signal) => {
    if (child.exitCode === null && child.signalCode === null) {
      try { child.kill(signal); } catch { /* ignore */ }
    }
  };
  const onSigInt = () => forward("SIGINT");
  const onSigTerm = () => forward("SIGTERM");
  targetProcess.on("SIGINT", onSigInt);
  targetProcess.on("SIGTERM", onSigTerm);
  return () => {
    if (cleaned) return;
    cleaned = true;
    targetProcess.off("SIGINT", onSigInt);
    targetProcess.off("SIGTERM", onSigTerm);
  };
}

function isTcpPortFree(port, host = "127.0.0.1") {
  return new Promise((resolveFree) => {
    const srv = createTcpServer();
    srv.unref?.();
    srv.once("error", () => resolveFree(false));
    srv.once("listening", () => {
      srv.close(() => resolveFree(true));
    });
    try {
      srv.listen(port, host);
    } catch {
      resolveFree(false);
    }
  });
}

function bindAddresses(host) {
  if (host !== "0.0.0.0" && host !== "::") return [host];
  // Windows can bind a wildcard socket while a listener already owns an individual address.
  const ips = Object.values(networkInterfaces()).flat().filter(iface => iface?.family === "IPv4");
  return [...new Set(["127.0.0.1", ...ips.map(iface => iface.address), host])];
}

async function portAvailable(port, addresses, checkPort) {
  for (const address of addresses) {
    if (!await checkPort(port, address)) return false;
  }
  return true;
}

export async function findAvailablePort(startPort = 8899, { host = "127.0.0.1", maxOffset = 32, checkPort = isTcpPortFree } = {}) {
  const base = Number.isInteger(startPort) && startPort > 0 && startPort <= 65535 ? startPort : 8899;
  const addresses = bindAddresses(host);
  for (let offset = 1; offset <= maxOffset; offset++) {
    const candidate = base + offset;
    if (candidate > 65535) break;
    if (await portAvailable(candidate, addresses, checkPort)) return candidate;
  }
  const ephemeral = await new Promise((resolvePort, rejectPort) => {
    const srv = createTcpServer();
    srv.once("error", rejectPort);
    srv.once("listening", () => {
      const addr = srv.address();
      const port = typeof addr === "object" && addr ? addr.port : 0;
      srv.close(() => resolvePort(port));
    });
    srv.listen(0, host);
  });
  return ephemeral && await portAvailable(ephemeral, addresses, checkPort) ? ephemeral : 0;
}

export async function runUp(opts = {}, deps = {}) {
  const initConfig = deps.initGatewayConfig ?? initGatewayConfig;
  const probeHealth = deps.probeGatewayHealth ?? probeGatewayHealth;
  const spawnChild = deps.spawn ?? spawn;
  const write = deps.write ?? ((text) => process.stdout.write(text));
  const openBrowser = deps.openBrowser ?? openBrowserUrl;
  const findFreePort = deps.findAvailablePort ?? findAvailablePort;
  const checkPort = deps.checkPort ?? isTcpPortFree;
  const readMarker = deps.readRunningControlMarker ?? readRunningControlMarker;
  const stopGateway = deps.stopRunningGateway ?? stopRunningGateway;
  const gatewayMain = deps.gatewayMain ?? defaultGatewayMain;
  const pollIntervalMs = deps.pollIntervalMs ?? 200;
  const targetProcess = deps.process ?? process;
  async function ensureDesktopShortcut(configPath) {
    if (!opts.desktopShortcut || (deps.platform ?? process.platform) !== "win32") return;
    const result = await (deps.desktopEntry ?? desktopEntry)("ensure", configPath);
    if (!result.ok) write(`Codex shortcut: ${result.code}. Retry in /setup → More. 可在配置页「更多」重试。\n`);
  }

  const configOptions = {
    configPath: opts.configPath,
    port: opts.port ?? (process.env.AGENT_POCKET_PORT ? Number(process.env.AGENT_POCKET_PORT) : undefined),
    bindMode: opts.bindMode ?? "auto",
    publicUrl: opts.publicUrl ?? "",
    rotateKey: opts.rotateKey === true,
    ifaces: opts.ifaces,
    hostLabel: opts.hostLabel,
    home: opts.home,
  };
  let setup = await initConfig({ ...configOptions, preview: true, rotateKey: false });
  const bindHost = process.env.AGENT_POCKET_HOST ?? setup.host;
  const addresses = bindAddresses(bindHost);
  const isFree = await portAvailable(setup.port, addresses, checkPort);
  const marker = setup.created ? null : await readMarker(setup.configPath);
  // A stale marker can refer to a recycled port. Check the unauthenticated protocol
  // response before sending pairing credentials to a candidate gateway.
  let liveMarker = null;
  if (marker?.token && marker.port > 0 && marker.port <= 65535 && !(isFree && marker.port === setup.port)) {
    const identity = await probeHealth({ port: marker.port, appKey: "", timeoutMs: 1200 });
    if (identity.state === "auth_required") {
      const owner = await probeHealth({ port: marker.port, appKey: setup.appKey, timeoutMs: 3000 });
      if (owner.state === "ready") liveMarker = owner;
      if (owner.state === "unreachable") throw new Error(`Gateway health timed out on port ${marker.port}. 请稍后重试。`);
    }
  }

  let restarted = false;
  let existing = marker?.port === setup.port && liveMarker ? liveMarker : { state: isFree ? "unreachable" : "occupied" };
  if (existing.state === "ready" && opts.restart === true) {
    write(
      `\nRestarting Pocket Cove Gateway on port ${setup.port}...\n` +
      `检测到旧实例运行中，正在重启 Pocket Cove 网关（端口 ${setup.port}）...\n`
    );
    const stopResult = await stopGateway({
      port: setup.port,
      controlToken: marker?.token ?? "",
      appKey: setup.appKey,
      timeoutMs: opts.restartTimeoutMs ?? 4000,
      pollIntervalMs: Math.min(pollIntervalMs, 150),
      probeHealth,
    });
    if (stopResult?.stopped) {
      restarted = true;
      existing = { state: "unreachable" };
    } else {
      write(
        `Warning: Could not stop the existing gateway on port ${setup.port} (missing or mismatched control.json); keeping the running instance.\n` +
        `提示：未能停止端口 ${setup.port} 上的旧实例（缺少或无法匹配 control.json），将继续沿用当前运行中的网关。\n`
      );
    }
  }

  const warnFirewall = async (port) => {
    if ((deps.platform ?? process.platform) !== "win32" || port < 1024 || ["127.0.0.1", "::1", "localhost"].includes(bindHost)) return;
    try {
      const report = await (deps.inspectFirewall ?? inspectFirewallStatus)({ port });
      if (report.customBlockNotice) {
        write(`Windows Firewall may block phone connections to port ${port}. See /setup for details.\nWindows 防火墙规则可能拦截手机连接端口 ${port}，可在 /setup 查看。\n`);
      }
    } catch { /* The pairing page can retry this advisory check. */ }
  };
  if (existing.state === "ready") {
    if (opts.rotateKey) throw new Error("Restart the running gateway with --restart to rotate its key.");
    void warnFirewall(setup.port);
    const existingToken = marker.setupToken;
    await ensureDesktopShortcut(setup.configPath);
    const setupUrl = buildSetupUiUrl(setup.port, existingToken);
    if (existing.health?.gatewayId) {
      setup = {
        ...setup,
        gatewayId: setup.gatewayId || existing.health.gatewayId,
        pairingUri: withGatewayIdInPairingUri(setup.pairingUri, existing.health.gatewayId),
      };
    }
    write(formatPairingOutput(setup, existing.health, { showQr: opts.showQr !== false, alreadyRunning: true, isTTY: deps.isTTY, setupUrl }));
    if (opts.open === true) openBrowser(setupUrl);
    return { started: false, alreadyRunning: true, ...(opts.restart ? { restarted: false } : {}), setup, health: existing.health, setupToken: existingToken, setupUrl };
  }

  const hasConflict = restarted ? !await portAvailable(setup.port, addresses, checkPort) : !isFree;
  let selectedPort = setup.port;
  if (hasConflict) {
    if (configOptions.port !== undefined || opts.autoResolvePort === false) {
      throw new Error(`Port ${setup.port} is in use. 端口 ${setup.port} 正在使用，请稍后重试或用 --port 指定其他端口。`);
    }
    selectedPort = await findFreePort(setup.port, { host: bindHost, checkPort });
    if (!selectedPort || selectedPort === setup.port) {
      throw new Error(`No available port. 请用 --port 指定空闲端口。`);
    }
  }

  if (liveMarker && marker.port !== setup.port) {
    if (!opts.restart) throw new Error(`Gateway is already running on port ${marker.port}. 如需换端口，请加 --restart。`);
    const stopped = await stopGateway({ port: marker.port, controlToken: marker.token, appKey: setup.appKey, probeHealth });
    if (!stopped.stopped) throw new Error(`Could not stop gateway on port ${marker.port}. 请关闭旧网关再试。`);
    restarted = true;
  }
  setup = await initConfig({ ...configOptions, port: selectedPort });
  await ensureDesktopShortcut(setup.configPath);
  if (hasConflict) {
    write(`Notice: automatically switched to free port ${selectedPort}.\n提示：原端口已被占用，已切换至空闲端口 ${selectedPort}。\n`);
  }
  void warnFirewall(setup.port);
  const setupToken = deps.setupToken ?? randomBytes(32).toString("hex");
  const child = spawnChild(process.execPath, [gatewayMain], {
    stdio: deps.stdio ?? "inherit",
    env: {
      ...process.env,
      ...(deps.env ?? {}),
      AGENT_POCKET_PORT: String(selectedPort),
      AGENT_POCKET_CONFIG: setup.configPath,
      AGENT_POCKET_SETUP_TOKEN: setupToken,
    },
  });

  const detachSignals = forwardSignals(child, targetProcess);
  let childExited = false;
  let exitInfo = null;
  const exitPromise = new Promise((resolveExit, rejectExit) => {
    child.once("error", (error) => {
      childExited = true;
      detachSignals();
      rejectExit(error);
    });
    child.once("exit", (code, signal) => {
      childExited = true;
      exitInfo = { code, signal };
      detachSignals();
      resolveExit(exitInfo);
    });
  });

  const stopChild = async () => {
    if (!childExited && child.exitCode === null && child.signalCode === null) {
      try { child.kill("SIGTERM"); } catch { /* ignore */ }
      await Promise.race([exitPromise.catch(() => {}), delay(2000, null, { ref: false })]);
      if (!childExited && child.exitCode === null && child.signalCode === null) {
        try { child.kill("SIGKILL"); } catch { /* ignore */ }
      }
    }
    detachSignals();
  };

  const deadline = Date.now() + (opts.timeoutMs ?? 15_000);
  let health;
  try {
    while (true) {
      if (childExited) {
        throw new Error(`Gateway exited before becoming ready (code=${exitInfo?.code ?? "null"}, signal=${exitInfo?.signal ?? "null"}).`);
      }
      const probe = await probeHealth({ port: setup.port, appKey: setup.appKey, timeoutMs: 1200 });
      if (probe.state === "ready") {
        health = probe.health;
        break;
      }
      if (probe.state === "wrong_service") {
        throw new Error(`Loopback health check on port ${setup.port} returned an unexpected service identity (HTTP ${probe.status}).`);
      }
      if (probe.state === "auth_mismatch") {
        throw new Error(`Loopback health check on port ${setup.port} rejected the configured appKey (HTTP ${probe.status}).`);
      }
      if (Date.now() >= deadline) {
        throw new Error(`Timed out waiting for AgentPocket Gateway on 127.0.0.1:${setup.port}/api/health.`);
      }
      await delay(pollIntervalMs, undefined, { ref: false });
    }
  } catch (error) {
    await stopChild();
    throw error;
  }

  if (health?.gatewayId) {
    setup = {
      ...setup,
      gatewayId: setup.gatewayId || health.gatewayId,
      pairingUri: withGatewayIdInPairingUri(setup.pairingUri, health.gatewayId),
    };
  }
  const setupUrl = buildSetupUiUrl(setup.port, setupToken);
  write(formatPairingOutput(setup, health, { showQr: opts.showQr !== false, alreadyRunning: false, isTTY: deps.isTTY, setupUrl }));
  if (opts.open === true) openBrowser(setupUrl);
  return {
    started: true,
    alreadyRunning: false,
    ...(restarted ? { restarted: true } : {}),
    setup,
    health,
    setupToken,
    setupUrl,
    child,
    exitPromise,
    stop: stopChild,
  };
}

async function main() {
  assertSupportedNodeVersion();
  const opts = parseUpArgs(process.argv.slice(2));
  if (opts.help) {
    console.log(
      "Usage: npm run up -- [--config <path>] [--port 8899] [--bind auto|lan|loopback | --lan | --loopback] [--public-url https://...] [--rotate-key] [--no-qr] [--open] [--desktop-shortcut] [--restart] [--timeout 15000]"
    );
    return;
  }
  const session = await runUp(opts);
  if (session.started) {
    const result = await session.exitPromise;
    if (result?.code && result.code !== 0) process.exitCode = result.code;
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch((error) => {
    console.error("Pocket Cove up failed:", error.message);
    process.exitCode = 1;
  });
}
