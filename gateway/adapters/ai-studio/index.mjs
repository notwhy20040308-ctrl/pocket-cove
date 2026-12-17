import { join } from "node:path";
import { aiStudioLocalRoutes } from "./local-routes.mjs";
import { aiStudioAdapter } from "./adapter.mjs";
import { aiStudioBrowser, studioConfig } from "./browser.mjs";

import { identity } from "./declaration.mjs";
const { id, label, iconKey, accentColor, mobile, parameters } = identity;

export const aiStudioPlatform = {
  id, label, iconKey, accentColor, mobile, sessionIdPattern: /^[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}$/,
  capabilities: {
    turnActions: { retryTurn: "网页桥暂时无法固定完整末轮", editAndResend: "网页编辑只保存单行", rollbackTurn: "网页删除只处理单行", resetSession: "网页桥无法绑定新会话" },
    parameterCapabilities: parameters,
    canSteer: false, canInterrupt: true, supportsModelSwitch: false,
    attachmentMode: "none", supportsWorkChanges: false, forceQueue: true, modelSettingsScope: "session",
    allowRunningWithoutTurnId: true, defaultRunningHeadline: "正在生成网页回复",
    attachmentUnavailableMessage: "AI Studio 当前支持发送文字",
  },
  telemetry: { supported: false, source: "aistudio.browser_dom", inputBasis: "unknown" },
  usage: { heatmapMeta: { source: "aistudio.usage", coverage: "none", inputBasis: "unknown" } },
};

export function createAiStudioPlatform(config) {
  const studio = studioConfig(config.aiStudio);
  if (!studio) return;
  const browser = aiStudioBrowser(studio, join(config.stateDir, "ai-studio-bridge.sqlite"));
  return {
    ...aiStudioPlatform, session: aiStudioAdapter(studio, browser),
    localRoutes: aiStudioLocalRoutes(config, browser),
    close: () => browser.close(),
  };
}
