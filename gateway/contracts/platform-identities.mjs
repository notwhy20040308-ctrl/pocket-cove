import { discoverModules } from "../shared/discover-modules.mjs";

const entries = discoverModules(new URL("../adapters/", import.meta.url), "declaration.mjs");
export const platformEntries = (await Promise.all(entries.map(async url => {
  const { identity } = await import(url);
  return { identity, directory: new URL("./", url) };
}))).sort((a, b) => a.identity.order - b.identity.order);

export const platformIdentities = platformEntries.map(({ identity }) => identity);
const identitiesById = new Map(platformIdentities.map(identity => [identity.id, identity]));
export const mobilePlatform = id => identitiesById.get(id)?.mobile;
