import { existsSync, readdirSync, readFileSync, realpathSync, statSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, isAbsolute, join, relative, resolve, sep } from "node:path";

export const WINDOWS_CODEX_CANDIDATES = ["codex.exe", "codex.cmd"];

function pathDirectories(pathEnv = "") {
  return String(pathEnv || "")
    .split(";")
    .map((raw) => raw.trim().replace(/^"(.*)"$/, "$1"))
    .filter(Boolean);
}

export function resolveCodexExecutable(configured, home, {
  platform = process.platform,
  env = process.env,
  userHome = homedir(),
  exists = existsSync,
  readdir = readdirSync,
} = {}) {
  if (typeof configured === "string" && configured.trim()) return configured.trim();
  if (env.CODEX_EXE?.trim()) return env.CODEX_EXE.trim();
  if (platform !== "win32") return "codex";
  const dirs = pathDirectories(env.PATH);
  // Prefer native codex.exe across all PATH entries before falling back to npm codex.cmd shims.
  for (const binary of WINDOWS_CODEX_CANDIDATES) {
    for (const directory of dirs) {
      const candidate = join(directory, binary);
      if (exists(candidate)) return candidate;
    }
  }
  try {
    const extensions = join(userHome, ".vscode", "extensions");
    for (const entry of readdir(extensions).filter((name) => name.startsWith("openai.chatgpt-")).sort().reverse()) {
      const candidate = join(extensions, entry, "bin", "windows-x86_64", "codex.exe");
      if (exists(candidate)) return candidate;
    }
  } catch { /* Optional installation directory. */ }
  const sandbox = join(home, ".sandbox-bin", "codex.exe");
  return exists(sandbox) ? sandbox : "codex.exe";
}

function resolveWindowsCmdShim(shimPath, { nodeExecPath, exists, readFile }) {
  const shimDir = dirname(shimPath);
  let script = "";
  try {
    script = readFile(shimPath, "utf8");
  } catch {
    throw new Error(`Unable to read Codex Windows shim: ${shimPath}. Point codexExe to codex.exe or reinstall @openai/codex.`);
  }
  const patterns = [
    /"%(?:~)?dp0%[\\/]?([^"\r\n]+?\.(?:exe|m?js|cjs))"/gi,
    /%(?:~)?dp0%[\\/]?([^\s"'\r\n]+?\.(?:exe|m?js|cjs))/gi,
  ];
  for (const pattern of patterns) {
    for (const match of script.matchAll(pattern)) {
      const relTarget = match[1].replace(/^[\\/]+/, "").replaceAll("\\", sep);
      const candidate = resolve(shimDir, relTarget);
      if (!exists(candidate)) continue;
      if (/\.exe$/i.test(candidate)) return { command: candidate, argsPrefix: [] };
      return { command: nodeExecPath, argsPrefix: [candidate] };
    }
  }
  for (const fallbackRel of [
    join("node_modules", "@openai", "codex", "bin", "codex.js"),
    join("node_modules", "@openai", "codex", "bin", "codex.mjs"),
  ]) {
    const candidate = resolve(shimDir, fallbackRel);
    if (exists(candidate)) return { command: nodeExecPath, argsPrefix: [candidate] };
  }
  throw new Error(`Unable to resolve runnable Codex binary or Node entry from Windows shim: ${shimPath}. Configure codexExe to codex.exe or reinstall @openai/codex.`);
}

export function resolveCodexLaunchSpec(configuredExe, {
  platform = process.platform,
  nodeExecPath = process.execPath,
  exists = existsSync,
  readFile = readFileSync,
} = {}) {
  const exePath = typeof configuredExe === "string" ? configuredExe.trim() : "";
  if (!exePath) throw new Error("Codex executable path is not configured");
  if (platform !== "win32") return { command: exePath, argsPrefix: [] };
  if (/\.exe$/i.test(exePath)) return { command: exePath, argsPrefix: [] };
  if (/\.(?:cmd|bat)$/i.test(exePath)) {
    return resolveWindowsCmdShim(exePath, { nodeExecPath, exists, readFile });
  }
  if (exists(exePath)) {
    let head = "";
    try {
      head = readFile(exePath, "utf8").slice(0, 64);
    } catch { /* ignore */ }
    if (head.startsWith("#!")) {
      if (exists(exePath + ".exe")) return { command: exePath + ".exe", argsPrefix: [] };
      if (exists(exePath + ".cmd")) return resolveWindowsCmdShim(exePath + ".cmd", { nodeExecPath, exists, readFile });
      throw new Error(`Codex path on Windows points to a POSIX shell shim (${exePath}) that cannot be executed directly. Configure codexExe to codex.exe or codex.cmd.`);
    }
  }
  return { command: exePath, argsPrefix: [] };
}

function within(root, target) {
  const path = relative(root, target);
  return !isAbsolute(path) && path !== ".." && !path.startsWith(".." + sep);
}

function isolatedHome(value, desktopHome) {
  if (value === undefined) return;
  if (typeof value !== "string" || !isAbsolute(value)) throw new Error("codexManagedHome requires an absolute directory");
  const home = realpathSync(value);
  const desktop = existsSync(desktopHome) ? realpathSync(desktopHome) : desktopHome;
  if (!statSync(home).isDirectory() || within(home, desktop) || within(desktop, home)) {
    throw new Error("codexManagedHome must be separate from the Codex Desktop home");
  }
  for (const name of ["state_5.sqlite", "state_5.sqlite-wal", "state_5.sqlite-shm", "sessions", "archived_sessions", "thread-writer-locks"]) {
    const path = join(home, name);
    try {
      if (!within(home, realpathSync(path))) throw new Error("Codex managed " + name + " resolves outside its home");
      const original = join(desktop, name);
      if (existsSync(original)) {
        const actual = statSync(path, { bigint: true }), other = statSync(original, { bigint: true });
        if (actual.dev === other.dev && actual.ino === other.ino) throw new Error("Codex managed " + name + " shares Desktop state");
      }
    } catch (error) { if (error.code !== "ENOENT") throw error; }
  }
  return home;
}

export function codexConfig(raw, bridge, configFile) {
  const codexHome = process.env.CODEX_HOME || join(homedir(), ".codex");
  let nativeDesktop = raw.codexNativeDesktop;
  if (nativeDesktop === undefined && process.platform === "win32" && configFile &&
      !raw.codexManagedHome && !raw.codexBridge && !raw.codexStopDiscover && !raw.codexStopSessions) {
    const root = join(dirname(configFile), "codex-desktop");
    nativeDesktop = { controlFile:join(root, "bridge-ready.json"), tokenFile:join(root, "bridge.auth"), sessions:[], autoDiscover:true };
  }
  return {
    codexHome, codexExe: resolveCodexExecutable(raw.codexExe, codexHome),
    codexManagedHome: isolatedHome(raw.codexManagedHome, codexHome),
    codexCommandTransport: raw.codexCommandTransport === "app-server" ? "app-server" : "cli",
    codexApmCommandTransport: raw.codexApmCommandTransport === "app-server" ? "app-server" : "cli",
    codexNativeDesktop: nativeDesktop,
    codexStopSessions: raw.codexStopSessions, codexStopDiscover: raw.codexStopDiscover === true,
    codexAccount: raw.codexAccount === true, codexBridge: bridge(raw.codexBridge),
  };
}
