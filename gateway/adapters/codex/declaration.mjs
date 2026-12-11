import { parameterScopes } from "../../contracts/platform-port.mjs";

export const identity = {
  id: "codex", label: "Codex", iconKey: "codex", accentColor: "#70A6FF", mobile: { archive: true, modelWrite: true, slashExecute: true, permissionSettings: true, media: true, browser: true },
  order: 0,
  parameters: parameterScopes("create_only", "create_only", "unsupported"),
  bareSessionReference: String.raw`[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}(?![\w-])`,
};
