import { validatePlatformDeclaration, validatePlatformModule } from "../contracts/platform-port.mjs";
import { splitSessionKey } from "../contracts/session-key.mjs";
import { platformDescriptor } from "../contracts/platform-descriptor.mjs";
import { now } from "../shared/common.mjs";

export function createPlatformRegistry(declarations, modules = []) {
  const catalogue = new Map();
  for (const definition of declarations) {
    validatePlatformDeclaration(definition);
    if (catalogue.has(definition.id)) throw new TypeError("Duplicate platform " + definition.id);
    catalogue.set(definition.id, definition);
  }
  const enabled = new Map();
  for (const module of modules) {
    validatePlatformModule(module);
    if (!catalogue.has(module.id) || enabled.has(module.id)) throw new TypeError("Unexpected platform " + module.id);
    enabled.set(module.id, module);
  }
  const declaration = (id) => enabled.get(id) ?? catalogue.get(id);
  const values = () => [...enabled.values()];
  function parse(key, { includeDisabled = false, ignorePlatformCase = false } = {}) {
    const parsed = splitSessionKey(key, { ignorePlatformCase });
    if (!parsed) return;
    const { platform: name, id } = parsed;
    const platform = includeDisabled ? declaration(name) : enabled.get(name);
    if (platform?.sessionIdPattern.test(id)) return { platform, id };
  }
  function isValidSessionId(key, purpose, { ignorePlatformCase = false } = {}) {
    const match = parse(key, { includeDisabled: true, ignorePlatformCase });
    if (!match) return false;
    if (!purpose) return true;
    const policy = match.platform.sessionScopes?.[purpose];
    return policy instanceof RegExp ? policy.test(match.id) : policy === true;
  }
  return {
    get: (id) => enabled.get(id),
    declaration,
    values,
    catalog: () => [...catalogue.keys()].map(declaration),
    parse,
    isValidSessionId,
    label: (id) => declaration(id)?.label ?? id,
    localRoutes: () => values().flatMap((module) => module.localRoutes ?? []),
    accounts: () => values().flatMap(port => {
      if (!port.account) return [];
      const { accountQuota } = platformDescriptor(port, port.account.ref);
      return [[port.account.ref, async () => {
        const view = await Promise.resolve().then(() => port.account.read()).catch(() => ({
          platform: port.id, status: "unavailable", source: "gateway", observedAt: now(),
        }));
        return { ...view, ...accountQuota, quotaPools: view.quotaPools ?? [] };
      }]];
    }),
    close: () => Promise.all(values().map((module) => module.close())),
  };
}
