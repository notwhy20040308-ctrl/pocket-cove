import { execFile, spawn } from "node:child_process";
import { appendFileSync, closeSync, existsSync, mkdirSync, openSync, readFileSync } from "node:fs";
import { request as httpRequest } from "node:http";
import { dirname, join, resolve } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";

const __SETUP_DIR = dirname(fileURLToPath(import.meta.url));
const DEFAULT_GATEWAY_MAIN = resolve(__SETUP_DIR, "..", "..", "main.mjs");

export function parseRunnerArgs(argv = []) {
  const opts = {
    configPath: "",
    timeoutMs: 15_000,
  };
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === "--config") {
      if (!argv[i + 1]) throw new RangeError("Missing value for --config");
      opts.configPath = argv[++i];
    } else if (arg === "--timeout") {
      const n = Number(argv[++i]);
      if (!Number.isFinite(n) || n < 200) throw new RangeError(`Invalid --timeout value: ${argv[i]}`);
      opts.timeoutMs = Math.round(n);
    } else {
      throw new RangeError(`Unknown option: ${arg}`);
    }
  }
  return opts;
}

export function probeLoopbackJson({ port, path = "/api/health?readonly=1", headers = {}, timeoutMs = 1500 }) {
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
        path,
        method: "GET",
        headers: { Connection: "close", ...headers },
      },
      (res) => {
        const chunks = [];
        res.on("data", (chunk) => chunks.push(chunk));
        res.on("end", () => {
          let body = null;
          try {
            body = JSON.parse(Buffer.concat(chunks).toString("utf8"));
          } catch {
            body = null;
          }
          finish({ status: res.statusCode ?? 0, body });
        });
      },
    );
    req.setTimeout(timeoutMs, () => {
      req.destroy();
      finish(null);
    });
    req.on("error", () => finish(null));
    req.end();
  });
}

function readJsonSafe(filePath) {
  try {
    const raw = readFileSync(filePath, "utf8").replace(/^\uFEFF/, "");
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

function resolveGatewayEntry(configPath, rawConfig, fallbackEntry = DEFAULT_GATEWAY_MAIN) {
  const configured = typeof rawConfig?.gatewayEntry === "string" ? rawConfig.gatewayEntry.trim() : "";
  if (configured) {
    const candidate = resolve(dirname(configPath), configured);
    if (existsSync(candidate)) return candidate;
  }
  return fallbackEntry;
}

function resolveLogPath(configPath, rawConfig) {
  const baseDir = dirname(configPath);
  const runtimeDir = typeof rawConfig?.runtimeDirectory === "string" && rawConfig.runtimeDirectory.trim()
    ? resolve(baseDir, rawConfig.runtimeDirectory.trim())
    : baseDir;
  mkdirSync(runtimeDir, { recursive: true });
  return join(runtimeDir, rawConfig?.runtimeDirectory ? "gateway.log" : "setup-launch.log");
}

async function ensureConfiguredApm(rawConfig, {
  platform = process.platform,
  probe = probeLoopbackJson,
  execFileImpl = execFile,
} = {}) {
  const connFile = typeof rawConfig?.apmConnectionFile === "string" ? rawConfig.apmConnectionFile.trim() : "";
  if (!connFile || !existsSync(connFile)) return { checked: false, status: "unconfigured" };
  const conn = readJsonSafe(connFile);
  const rawUrl = typeof conn?.url === "string" ? conn.url.trim() : (typeof conn?.baseUrl === "string" ? conn.baseUrl.trim() : "");
  let port = Number(conn?.port || 0);
  if (rawUrl) {
    try {
      const parsed = new URL(rawUrl);
      if (!["127.0.0.1", "localhost"].includes(parsed.hostname)) return { checked: false, status: "non_loopback" };
      port = Number(parsed.port || (parsed.protocol === "https:" ? 443 : 80));
    } catch {
      return { checked: false, status: "invalid_url" };
    }
  }
  if (!Number.isInteger(port) || port < 1 || port > 65535) return { checked: false, status: "invalid_port" };

  const res = await probe({ port, path: "/health", timeoutMs: 1200 });
  if (res && res.status >= 200 && res.status < 300) {
    return { checked: true, status: "already_running", port };
  }

  if (platform === "win32") {
    const taskName = `\\APMService${port}`;
    await new Promise((done) => {
      execFileImpl("schtasks.exe", ["/run", "/tn", taskName], { windowsHide: true, timeout: 4000 }, () => done());
    });
    return { checked: true, status: "triggered_task", taskName, port };
  }
  return { checked: true, status: "offline", port };
}

export async function runAutostart({
  configPath,
  timeoutMs = 15_000,
  nodeExe = process.execPath,
  fallbackEntry = DEFAULT_GATEWAY_MAIN,
  platform = process.platform,
  probe = probeLoopbackJson,
  spawnImpl = spawn,
  execFileImpl = execFile,
} = {}) {
  if (!configPath || !existsSync(configPath)) {
    return { ok: false, action: "missing_config", configPath };
  }
  const absConfig = resolve(configPath);
  const rawConfig = readJsonSafe(absConfig);
  if (!rawConfig) {
    return { ok: false, action: "invalid_config", configPath: absConfig };
  }

  const companion = await ensureConfiguredApm(rawConfig, { platform, probe, execFileImpl }).catch(() => ({
    checked: false,
    status: "error",
  }));

  const pendingRelease = join(dirname(absConfig), "release-pending.json");
  if (existsSync(pendingRelease) || rawConfig.holdSessionWrites === true) {
    return { ok: true, action: "skipped_release_pending", configPath: absConfig, companion };
  }

  const port = Number.isInteger(Number(rawConfig.port)) && Number(rawConfig.port) > 0 ? Number(rawConfig.port) : 8899;
  const appKey = typeof rawConfig.appKey === "string" ? rawConfig.appKey : "";
  const headers = appKey ? { "X-Pocket-App-Key": appKey } : {};

  const existing = await probe({ port, path: "/api/health?readonly=1", headers, timeoutMs: 1500 });
  if (existing?.status === 200 && existing.body?.ok === true) {
    return {
      ok: true,
      action: "already_running",
      port,
      version: existing.body?.version ?? null,
      configPath: absConfig,
      companion,
    };
  }

  const entry = resolveGatewayEntry(absConfig, rawConfig, fallbackEntry);
  if (!existsSync(entry)) {
    return { ok: false, action: "missing_entry", entry, configPath: absConfig, companion };
  }

  const logPath = resolveLogPath(absConfig, rawConfig);
  const fd = openSync(logPath, "a");
  try {
    appendFileSync(fd, `[${new Date().toISOString()}] autostart launching ${entry} on port ${port}\n`);
    const child = spawnImpl(nodeExe, [entry], {
      cwd: dirname(dirname(entry)),
      env: {
        ...process.env,
        AGENT_POCKET_CONFIG: absConfig,
        AGENT_POCKET_PORT: String(port),
      },
      detached: true,
      windowsHide: true,
      stdio: ["ignore", fd, fd],
    });
    child.unref?.();
  } finally {
    closeSync(fd);
  }

  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    await delay(300);
    const live = await probe({ port, path: "/api/health?readonly=1", headers, timeoutMs: 1200 });
    if (live?.status === 200 && live.body?.ok === true) {
      return {
        ok: true,
        action: "started",
        port,
        version: live.body?.version ?? null,
        entry,
        configPath: absConfig,
        companion,
      };
    }
  }

  return { ok: false, action: "timeout", port, entry, logPath, configPath: absConfig, companion };
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  try {
    const opts = parseRunnerArgs(process.argv.slice(2));
    const configPath = opts.configPath || process.env.AGENT_POCKET_CONFIG || "";
    const result = await runAutostart({ configPath, timeoutMs: opts.timeoutMs });
    if (!result.ok) process.exitCode = 1;
  } catch (error) {
    console.error(error?.message || String(error));
    process.exitCode = 1;
  }
}
