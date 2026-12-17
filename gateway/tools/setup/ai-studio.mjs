import { randomBytes } from "node:crypto";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { studioConfig } from "../../adapters/ai-studio/browser.mjs";

export const activeStudioConfig = raw => raw?.aiStudio ?? raw?.aiStudioBridge;

export function configureStudio(raw, enabled) {
  const current = activeStudioConfig(raw);
  if (!enabled) {
    if (current != null) {
      // Neither runtime alias may remain active. Keep the user's sessions and key for re-enabling.
      raw.disabledAiStudioConfig = current;
      delete raw.aiStudio;
      delete raw.aiStudioBridge;
    }
    return;
  }
  const saved = current ?? raw.disabledAiStudioConfig;
  const browserKey = typeof saved?.browserKey === "string" && saved.browserKey.length >= 32
    ? saved.browserKey : randomBytes(32).toString("base64url");
  const next = { ...saved, browserKey, allowDynamicSessions: true };
  studioConfig(next);
  raw.aiStudio = next;
  delete raw.aiStudioBridge;
  delete raw.disabledAiStudioConfig;
}

export function studioCommands(configPath) {
  if (!configPath) return null;
  const windows = process.platform === "win32";
  const quote = value => windows ? '"' + value + '"' : "'" + value.replaceAll("'", "'\\''") + "'";
  const tool = path => quote(fileURLToPath(new URL(path, import.meta.url)));
  const args = " --from-gateway-config " + quote(resolve(configPath));
  return {
    extensionDirectory: join(dirname(resolve(configPath)), "extensions", "ai-studio-bridge"),
    build: "python " + tool("../../adapters/ai-studio/extension/build.py") + args,
    launch: windows ? tool("../ai-studio/launch-ai-studio-chrome.cmd") + args : null,
  };
}
