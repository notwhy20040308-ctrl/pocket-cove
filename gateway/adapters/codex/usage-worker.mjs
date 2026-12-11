import { createCodexUsage } from "./usage.mjs";
import { createIndexUsageSource } from "./index-usage-source.mjs";
import { join } from "node:path";
import { mkdir } from "node:fs/promises";

export const usage = {
  indexFields: ["codexHome","codexManagedHome","indexSourceStateDir"],
  recapFields: ["codexHome"],
  createIndexUsageSource,
  async createRecapUsage(config) {
    const stateDir = join(config.stateDir, "recap-index");
    if (config.codexHome) await mkdir(stateDir, { recursive: true });
    return createCodexUsage({ ...config, stateDir });
  },
};
