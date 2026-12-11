import { existsSync } from "node:fs";
import { platformEntries } from "../contracts/platform-identities.mjs";

const entries = await Promise.all(platformEntries.map(async ({ identity, directory }) => {
  const url = new URL("usage-worker.mjs", directory);
  return [identity.id, existsSync(url) ? (await import(url)).usage : undefined];
}));
export const platformUsage = new Map(entries.filter(([, usage]) => usage));

export function usageWorkerConfig(config, fields, fieldList) {
  const keys = new Set([...fields, ...[...platformUsage.values()].flatMap(usage => usage[fieldList])]);
  return Object.fromEntries([...keys].map(key => [key, config[key]]));
}
