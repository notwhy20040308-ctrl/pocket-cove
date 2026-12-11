import { createPlatformRegistry } from "../core/platform-registry.mjs";
import { platformEntries } from "../contracts/platform-identities.mjs";

const plugins = await Promise.all(platformEntries.map(async ({ directory }) => {
  const { platform } = await import(new URL("plugin.mjs", directory));
  return platform;
}));

export const platformDeclarations = plugins.map(({ declaration }) => declaration);
export const platformDirectory = createPlatformRegistry(platformDeclarations);

export function platformConfig(raw, bridge, configFile) {
  return Object.assign({}, ...plugins.map(plugin => plugin.readConfig(raw, bridge, configFile)));
}

export function createPlatforms(config, context) {
  const modules = plugins.map(plugin => plugin.create(config, context)).filter(Boolean);
  return createPlatformRegistry(platformDeclarations, modules);
}
