import { existsSync, readdirSync } from "node:fs";

export function discoverModules(directory, entry) {
  return readdirSync(directory, { withFileTypes: true })
    .filter(item => item.isDirectory())
    .map(item => new URL(encodeURIComponent(item.name) + "/" + entry, directory))
    .filter(url => existsSync(url))
    .sort((a, b) => a.href.localeCompare(b.href));
}
