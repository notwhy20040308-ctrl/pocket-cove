import { discoverModules } from "../shared/discover-modules.mjs";

const entries = discoverModules(new URL("./", import.meta.url), "extension.mjs");
const extensions = await Promise.all(entries.map(async url => (await import(url)).extension));


export function createBffExtensions(config) {
  return extensions.map(extension => extension.create(config));
}
