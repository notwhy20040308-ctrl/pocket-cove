import { parameterScopes } from "../../contracts/platform-port.mjs";

export const identity = {
  id: "antigravity", label: "Antigravity", iconKey: "antigravity", accentColor: "#A58AFA",
  mobile: { archive: true, modelWrite: true, slashExecute: true, permissionSettings: true, media: true, browser: true, platformPermissions: true },
  order: 1,
  parameters: parameterScopes("read_only", "unsupported", "unsupported"),
  bareSessionReference: String.raw`[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}(?![\w-])`,
};
