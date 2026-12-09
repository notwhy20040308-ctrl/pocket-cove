import { execFile } from "node:child_process";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const runner = promisify(execFile);
const helper = fileURLToPath(new URL("../../tools/codex-desktop-control/desktop_process.py", import.meta.url));

async function readDesktop() {
  for (const [exe, args] of [["py.exe", ["-3"]], ["python.exe", []]]) {
    try {
      const { stdout } = await runner(exe, [...args, "-B", helper], { windowsHide: true, timeout: 4000, maxBuffer: 1024 });
      return stdout.trim();
    } catch (error) {
      if (error.code !== "ENOENT" && error.code !== 103 && error.code !== 9009) return "unknown";
    }
  }
  return "unknown";
}

export function desktopBridgeHealth(desktop, { platform = process.platform, read = readDesktop } = {}) {
  let observation;
  return async function observe(options) {
    if (!desktop) return { state: "unconfigured" };
    if (await desktop.nativeAvailable(options)) return { state: "attached" };
    if (platform !== "win32") return { state: "unknown" };
    if (!observation || Date.now() >= observation.until) {
      observation = { until: Date.now() + 5000, value: Promise.resolve().then(read).catch(() => "unknown") };
    }
    const state = await observation.value;
    return { state: state === "running" ? "detached" : state === "stopped" ? "stopped" : "unknown" };
  };
}
