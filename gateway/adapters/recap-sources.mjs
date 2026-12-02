import { mkdir } from "node:fs/promises";
import { join } from "node:path";
import { createAntigravityUsage } from "./antigravity/usage.mjs";
import { createCodexUsage } from "./codex/usage.mjs";

export async function createRecapSources(config, descriptors) {
  // Recap scans have their own cursor so an archive backfill cannot contend with live telemetry.
  const stateDir = join(config.stateDir, "recap-index");
  if (config.codexHome) await mkdir(stateDir, { recursive: true });
  const usage = new Map([
    ["codex", createCodexUsage({ ...config, stateDir })],
    ["antigravity", createAntigravityUsage(config)],
  ]);
  const catalog = descriptors.map(({ id, label }) => ({ id, label, usage: usage.get(id) }));
  return {
    catalog: () => catalog,
    async close() { await Promise.allSettled([...usage.values()].map((source) => source.close?.())); },
  };
}
