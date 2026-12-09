import {execFile} from "node:child_process";
import {fileURLToPath} from "node:url";
import {resolve} from "node:path";
import {promisify} from "node:util";

const helper = fileURLToPath(new URL("./windows_desktop_entry.py", import.meta.url));
const run = promisify(execFile);

// Paths come from the gateway process. The setup page selects only the action.
export async function desktopEntry(action, configPath, {platform = process.platform, execute = run} = {}) {
  if (!["ensure", "open"].includes(action)) throw new TypeError("Unknown desktop action");
  if (platform !== "win32") return {ok:false, code:"WINDOWS_REQUIRED"};
  if (!configPath) return {ok:false, code:"CONFIG_REQUIRED"};
  for (const [exe, prefix] of [["py.exe", ["-3"]], ["python.exe", []]]) {
    try {
      const {stdout} = await execute(exe, [...prefix, "-B", "-X", "utf8", helper, action,
        "--config", configPath, "--node", process.execPath], {windowsHide:true, timeout:45000, maxBuffer:65536});
      const result = JSON.parse(stdout);
      if (typeof result.ok !== "boolean" || typeof result.code !== "string") throw Error("Invalid result");
      return {ok:result.ok, code:result.code};
    } catch (error) {
      if (error.code === "ENOENT" || error.code === 9009 || (exe === "py.exe" && error.code === 103)) continue;
      return {ok:false, code:"DESKTOP_SETUP_FAILED"};
    }
  }
  return {ok:false, code:"PYTHON_REQUIRED"};
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [, , action = "ensure", path] = process.argv;
  const configPath = path ?? await import("../../config.mjs").then(async ({ readConfig }) => (await readConfig()).configFile);
  const result = await desktopEntry(action, configPath);
  if (!result.ok) {
    console.error("Codex:", result.code, "— retry in /setup.");
    process.exitCode = 1;
  }
}
