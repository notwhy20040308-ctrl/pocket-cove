import { spawn } from "node:child_process";
import { existsSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { isDeepStrictEqual } from "node:util";
import { HttpError } from "../../shared/common.mjs";
import { activeStudioConfig, configureStudio, studioCommands } from "../../tools/setup/ai-studio.mjs";
import { identity } from "./declaration.mjs";

const LAUNCH_SCRIPT = fileURLToPath(new URL("../../tools/ai-studio/launch-ai-studio-chrome.py", import.meta.url));

function launchStudioBrowser(configPath) {
  if (process.platform !== "win32") {
    throw new HttpError(400, "BRIDGE_LAUNCH_UNSUPPORTED", "当前操作系统不支持一键启动专用浏览器");
  }
  if (!configPath || !existsSync(configPath)) {
    throw new HttpError(409, "CONFIG_PATH_UNAVAILABLE", "当前网关未绑定可用的配置文件");
  }
  if (!existsSync(LAUNCH_SCRIPT)) {
    throw new HttpError(404, "BRIDGE_LAUNCHER_MISSING", "未找到 AI Studio 浏览器启动脚本");
  }
  const py = process.env.AGENT_POCKET_PYTHON || "python";
  return new Promise((resolvePromise, reject) => {
    let settled = false;
    const child = spawn(
      py,
      ["-B", "-X", "utf8", LAUNCH_SCRIPT, "--from-gateway-config", resolve(configPath)],
      {
        detached: true,
        windowsHide: true,
        stdio: "ignore",
      }
    );
    child.once("error", (err) => {
      if (settled) return;
      settled = true;
      reject(new HttpError(500, "BRIDGE_LAUNCH_FAILED", `无法启动浏览器：${err?.message || "spawn error"}`));
    });
    child.once("spawn", () => {
      if (settled) return;
      settled = true;
      child.unref();
      resolvePromise({ launched: true, pid: child.pid ?? null });
    });
  });
}

export const browserBridge = Object.freeze({
  id: identity.id,
  label: identity.label,
  canLaunch: process.platform === "win32",
  configure: configureStudio,
  commands: studioCommands,
  launch: launchStudioBrowser,
  settings(raw) {
    const studio = activeStudioConfig(raw);
    return { configured: Boolean(studio), dynamic: studio?.allowDynamicSessions === true };
  },
  needsRestart(saved, live) {
    return !isDeepStrictEqual(activeStudioConfig(saved), activeStudioConfig(live));
  },
  pairing: {
    option: "aiStudioEnabled",
    enableFlag: "--enable-ai-studio",
    disableFlag: "--disable-ai-studio",
    result(raw, configPath) {
      return {
        aiStudioConfigured: Boolean(activeStudioConfig(raw)),
        aiStudioCommands: studioCommands(configPath),
      };
    },
    print(result, enabled) {
      if (!result.aiStudioConfigured && enabled === undefined) return;
      console.log(`AI Studio:   ${result.aiStudioConfigured ? "configured" : "disabled"} (restart a running gateway after changing this setting)`);
      if (result.aiStudioConfigured) {
        console.log("Extension files: " + result.aiStudioCommands.extensionDirectory);
        console.log("Build extension: " + result.aiStudioCommands.build);
        if (result.aiStudioCommands.launch) console.log("Launch browser:  " + result.aiStudioCommands.launch);
      }
    },
  },
});
