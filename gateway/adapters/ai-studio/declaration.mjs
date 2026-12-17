import { parameterScopes } from "../../contracts/platform-port.mjs";

export const identity = {
  id: "aistudio", label: "AI Studio", iconKey: "aistudio", accentColor: "#EEA556",
  mobile: { browserControls: true, dottedIds: true },
  order: 3,
  parameters: parameterScopes("read_only", "unsupported", "session", "maxOutputLength"),
  setupAliases: ["ai-studio"],
  setupDetails: [
    { match: /已连接登记的\s*AI\s*Studio\s*标签页/i, zh: "已连接浏览器标签页", en: "Browser tab connected" },
    { match: /等待浏览器\s*AI\s*Studio\s*标签页接入/i, zh: "等待浏览器标签页", en: "Waiting for browser tab" },
  ],
  backendSessionTitle: /ai\s*studio/i,
};
