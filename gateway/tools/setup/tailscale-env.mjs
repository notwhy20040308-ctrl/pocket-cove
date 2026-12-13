import { existsSync } from "node:fs";
import { networkInterfaces } from "node:os";
import { posix, win32 } from "node:path";

function isTailscaleIpv4(ip) {
  const parts = String(ip ?? "").trim().split(".").map(Number);
  return parts.length === 4
    && parts.every((n) => Number.isInteger(n) && n >= 0 && n <= 255)
    && parts[0] === 100
    && parts[1] >= 64
    && parts[1] <= 127;
}

export function extractTailscaleIps(ifaces = networkInterfaces()) {
  const ips = [];
  for (const entries of Object.values(ifaces ?? {})) {
    if (!Array.isArray(entries)) continue;
    for (const entry of entries) {
      if (!entry || entry.internal) continue;
      const family = typeof entry.family === "number" ? (entry.family === 4 ? "IPv4" : "IPv6") : entry.family;
      if (family !== "IPv4" || !entry.address) continue;
      const ip = entry.address.trim();
      if (isTailscaleIpv4(ip) && !ips.includes(ip)) {
        ips.push(ip);
      }
    }
  }
  return ips;
}

export function tailscaleCommand(platform = process.platform, env = process.env) {
  const filename = platform === "win32" ? win32 : posix;
  return candidateTailscaleBinaries(platform, env).find(file =>
    ["tailscale.exe", "tailscale"].includes(filename.basename(file)) && filename.isAbsolute(file) && existsSync(file));
}

function candidateTailscaleBinaries(platform, env) {
  const paths = [];
  const pathMod = platform === "win32" ? win32 : posix;
  const joinPath = pathMod.join;
  const pathDelimiter = pathMod.delimiter;
  if (platform === "win32") {
    const pf = env?.ProgramFiles || "C:\\Program Files";
    const pf86 = env?.["ProgramFiles(x86)"] || "C:\\Program Files (x86)";
    const localAppData = env?.LOCALAPPDATA || "";
    paths.push(
      joinPath(pf, "Tailscale", "tailscale.exe"),
      joinPath(pf, "Tailscale", "tailscale-ipn.exe"),
      joinPath(pf, "Tailscale IPN", "tailscale-ipn.exe"),
      joinPath(pf86, "Tailscale", "tailscale.exe"),
    );
    if (localAppData) {
      paths.push(joinPath(localAppData, "Tailscale", "tailscale.exe"));
    }
    for (const dir of String(env?.PATH ?? env?.Path ?? "").split(pathDelimiter)) {
      if (dir.trim()) paths.push(joinPath(dir.trim(), "tailscale.exe"));
    }
  } else if (platform === "darwin") {
    paths.push(
      "/Applications/Tailscale.app",
      "/usr/local/bin/tailscale",
      "/opt/homebrew/bin/tailscale",
    );
    for (const dir of String(env?.PATH ?? "").split(pathDelimiter)) {
      if (dir.trim()) paths.push(joinPath(dir.trim(), "tailscale"));
    }
  } else {
    paths.push(
      "/usr/bin/tailscale",
      "/usr/local/bin/tailscale",
      "/usr/sbin/tailscale",
    );
    for (const dir of String(env?.PATH ?? "").split(pathDelimiter)) {
      if (dir.trim()) paths.push(joinPath(dir.trim(), "tailscale"));
    }
  }
  return paths;
}

/**
 * Pure, fast (<1ms) Tailscale environment detector for local setup & pairing recommendations.
 * Never spawns external processes or blocks startup.
 */
export function detectTailscaleEnvironment({
  ifaces = networkInterfaces(),
  platform = process.platform,
  env = process.env,
  existsSyncImpl = existsSync,
} = {}) {
  const ips = extractTailscaleIps(ifaces);
  const connected = ips.length > 0;
  let installed = connected;
  if (!installed) {
    for (const candidate of candidateTailscaleBinaries(platform, env)) {
      try {
        if (existsSyncImpl(candidate)) {
          installed = true;
          break;
        }
      } catch {
        /* ignore unreadable path */
      }
    }
  }
  const status = connected ? "connected" : installed ? "installed_offline" : "not_installed";
  const installCommand = platform === "win32"
    ? "winget install -e --id Tailscale.Tailscale"
    : platform === "darwin"
      ? "brew install --cask tailscale"
      : "curl -fsSL https://tailscale.com/install.sh | sh";

  return {
    status,
    installed,
    connected,
    ips,
    primaryIp: ips[0] ?? "",
    downloadUrl: "https://tailscale.com/download",
    installCommand,
    recommended: true,
  };
}
