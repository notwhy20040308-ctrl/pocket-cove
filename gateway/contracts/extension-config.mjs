import { discoverModules } from "../shared/discover-modules.mjs";

const entries = discoverModules(new URL("../bff/", import.meta.url), "config.mjs");
const readers = await Promise.all(entries.map(async url => (await import(url)).readConfig));

export function extensionConfig(raw) {
  return Object.assign({}, ...readers.map(read => read(raw)));
}
