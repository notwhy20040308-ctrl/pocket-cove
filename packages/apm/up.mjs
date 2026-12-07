import { spawn } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import {
  closeSync,
  existsSync,
  mkdirSync,
  openSync,
  readFileSync,
  renameSync,
  unlinkSync,
  writeFileSync,
} from "node:fs";
import { createServer } from "node:net";
import { homedir } from "node:os";
import { dirname, join, relative, resolve } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";

const PACKAGE_ROOT = dirname(fileURLToPath(import.meta.url));

export function profileFor(file, customLedger = null) {
  const config = resolve(file);
  const identity = process.platform === "win32" ? config.toLowerCase() : config;
  const project = "pocket-cove-apm-" + createHash("sha256").update(identity).digest("hex").slice(0, 16);
  const dir = join(dirname(config), "local", project);
  const ledger = customLedger ? resolve(customLedger) : join(dir, "ledger");
  return {
    config,
    dir,
    project,
    ledger,
    connection: join(ledger, "connection.json"),
    pidFile: join(dir, "service.pid.json"),
    logFile: join(dir, "service.log"),
  };
}

function readConfig(path) {
  try {
    return JSON.parse(readFileSync(path, "utf8").replace(/^\uFEFF/, ""));
  } catch {
    throw Error("Cannot read the gateway configuration. Run START.cmd first, or pass --config <gateway.json>.");
  }
}

function assertProfile(profile, raw) {
  if (typeof raw.appKey !== "string" || !raw.appKey.trim()) {
    throw Error("Run START.cmd (or npm run init) to pair this gateway first.");
  }
  if (raw.apmConnectionFile && resolve(dirname(profile.config), raw.apmConnectionFile) !== profile.connection) {
    throw Error("This gateway already uses another APM connection. Switch back to local mode first.");
  }
}

function atomicJson(path, data) {
  mkdirSync(dirname(path), { recursive: true, mode: 0o700 });
  const temporary = path + "." + randomBytes(8).toString("hex") + ".tmp";
  writeFileSync(temporary, JSON.stringify(data, null, 2) + "\n", { mode: 0o600, flag: "wx" });
  try {
    renameSync(temporary, path);
  } finally {
    try {
      unlinkSync(temporary);
    } catch (error) {
      if (error.code !== "ENOENT") throw error;
    }
  }
}

async function freeLoopbackPort() {
  return await new Promise((resolvePort, rejectPort) => {
    const server = createServer();
    server.once("error", rejectPort);
    server.listen(0, "127.0.0.1", () => {
      const address = server.address();
      server.close((closeErr) => {
        if (closeErr) rejectPort(closeErr);
        else resolvePort(address.port);
      });
    });
  });
}

async function checkHealth(url, timeoutMs = 1500) {
  const response = await fetch(url.replace(/\/$/, "") + "/health", {
    redirect: "error",
    signal: AbortSignal.timeout(timeoutMs),
  });
  if (!response.ok) return false;
  const body = await response.json();
  return body?.service === "AIProjectManager" && body?.status === "ready";
}

async function waitReady(url, child, deadlineMs = 15000) {
  const until = Date.now() + deadlineMs;
  while (Date.now() < until) {
    if (child && child.exitCode !== null) {
      throw Error(`APM service exited early with code ${child.exitCode}.`);
    }
    try {
      if (await checkHealth(url)) return;
    } catch {
      // Service may still be booting.
    }
    await delay(250);
  }
  throw Error("Timed out waiting for standalone APM service /health check.");
}

function defaultSpawnService(profile, port, opts = {}) {
  const pythonExe = opts.python || process.env.PYTHON || "python";
  mkdirSync(profile.dir, { recursive: true, mode: 0o700 });
  const logFd = openSync(profile.logFile, "a", 0o600);
  try {
    const child = spawn(
      pythonExe,
      ["-B", "-X", "utf8", "-m", "apm.service", "--root", profile.ledger, "--port", String(port)],
      {
        cwd: PACKAGE_ROOT,
        detached: true,
        windowsHide: true,
        stdio: ["ignore", logFd, logFd],
        env: {
          ...process.env,
          PYTHONUTF8: "1",
          APM_RUNTIME_BUS_CONFIG: profile.config,
        },
      },
    );
    child.unref();
    return child;
  } finally {
    closeSync(logFd);
  }
}

function stopTrackedPid(pidFile) {
  if (!existsSync(pidFile)) return;
  try {
    const info = JSON.parse(readFileSync(pidFile, "utf8"));
    if (Number.isInteger(info?.pid) && info.pid > 0) {
      try {
        process.kill(info.pid);
      } catch (err) {
        if (err.code !== "ESRCH") throw err;
      }
    }
  } catch {
    // Ignore stale/corrupt PID metadata when disabling.
  } finally {
    try {
      unlinkSync(pidFile);
    } catch {
      // Ignore missing PID file.
    }
  }
}

export async function provision(file, options = {}, operations = {}) {
  const stop = typeof options === "boolean" ? options : Boolean(options?.stop);
  const customLedger = typeof options === "object" ? options?.ledger : null;
  const requestedPort = typeof options === "object" ? options?.port : null;
  const python = typeof options === "object" ? options?.python : null;

  const profile = profileFor(file, customLedger);
  assertProfile(profile, readConfig(profile.config));

  if (stop) {
    (operations.stopProcess ?? stopTrackedPid)(profile.pidFile);
    const current = readConfig(profile.config);
    assertProfile(profile, current);
    if ((current.apmConnectionFile ?? null) !== null) {
      current.apmConnectionFile = null;
      atomicJson(profile.config, current);
    }
    return profile;
  }

  mkdirSync(profile.dir, { recursive: true, mode: 0o700 });
  mkdirSync(profile.ledger, { recursive: true, mode: 0o700 });

  const isHealthy = operations.health ?? checkHealth;
  let reusableUrl = null;
  let token = randomBytes(32).toString("hex");
  if (existsSync(profile.connection)) {
    try {
      const existing = JSON.parse(readFileSync(profile.connection, "utf8").replace(/^\uFEFF/, ""));
      if (typeof existing?.token === "string" && existing.token.trim()) token = existing.token.trim();
      if (typeof existing?.url === "string" && (await isHealthy(existing.url))) {
        reusableUrl = existing.url;
      }
    } catch {
      // Fall through to fresh launch.
    }
  }

  if (!reusableUrl) {
    const port = requestedPort ?? (await (operations.pickPort ?? freeLoopbackPort)());
    const url = `http://127.0.0.1:${port}`;
    atomicJson(profile.connection, { url, token, root: profile.ledger });
    const child = (operations.spawnService ?? defaultSpawnService)(profile, port, { python });
    await (operations.ready ?? waitReady)(url, child);
    if (child?.pid) {
      atomicJson(profile.pidFile, { pid: child.pid, port, url, ledger: profile.ledger });
    }
  }

  const current = readConfig(profile.config);
  assertProfile(profile, current);
  const relPath = relative(dirname(profile.config), profile.connection);
  if (current.apmConnectionFile !== relPath) {
    current.apmConnectionFile = relPath;
    atomicJson(profile.config, current);
  }
  return profile;
}

export function argumentsFor(argv) {
  let file = process.env.AGENT_POCKET_CONFIG || join(homedir(), ".agent-pocket", "gateway.json");
  let stop = false;
  let port = null;
  let ledger = null;
  let python = null;
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--local") stop = true;
    else if (arg === "--config" && argv[i + 1]) file = argv[++i];
    else if (arg === "--port" && argv[i + 1]) {
      const parsed = Number(argv[++i]);
      if (!Number.isInteger(parsed) || parsed < 1 || parsed > 65535) throw Error("Invalid --port value");
      port = parsed;
    } else if (arg === "--ledger" && argv[i + 1]) ledger = argv[++i];
    else if (arg === "--python" && argv[i + 1]) python = argv[++i];
    else {
      throw Error(
        "Usage: node packages/apm/up.mjs [--config <gateway.json>] [--ledger <dir>] [--port <n>] [--python <exe>] [--local]",
      );
    }
  }
  return { file, stop, port, ledger, python };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    const opts = argumentsFor(process.argv.slice(2));
    const profile = await provision(opts.file, opts);
    console.log("APM profile:", profile.project);
    console.log(
      opts.stop
        ? "Switched back to Pocket Cove built-in workbench ledger. Restart the gateway to apply."
        : `Standalone APM connected (${profile.connection}). Restart the gateway to apply.`,
    );
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
