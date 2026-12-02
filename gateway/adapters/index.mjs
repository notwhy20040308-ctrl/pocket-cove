import { createPlatformRegistry } from "../core/platform-registry.mjs";
import { codexPlatform, createCodexPlatform } from "./codex/index.mjs";
import { antigravityPlatform, createAntigravityPlatform } from "./antigravity/index.mjs";
import { codexConfig } from "./codex/config.mjs";
import { antigravityConfig } from "./antigravity/config.mjs";

export const platformDeclarations = [codexPlatform, antigravityPlatform];
export const platformDirectory = createPlatformRegistry(platformDeclarations);

export function platformConfig(raw, bridge, configFile) {
  return { ...codexConfig(raw, bridge, configFile), ...antigravityConfig(raw, bridge) };
}

export function createPlatforms(config, context) {
  const modules = [createCodexPlatform, createAntigravityPlatform]
    .map((create) => create(config, context)).filter(Boolean);
  return createPlatformRegistry(platformDeclarations, modules);
}
