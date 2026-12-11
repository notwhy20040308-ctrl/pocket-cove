import { createAntigravityUsage } from "./usage.mjs";
import { createIndexUsageSource } from "./index-usage-source.mjs";

export const usage = {
  indexFields: ["antigravityBrain","antigravitySummaries","antigravityUsageSnapshot","antigravityTelemetryCache"],
  recapFields: ["antigravityBrain","antigravityUsageSnapshot","antigravityTelemetryCache"],
  createIndexUsageSource,
  createRecapUsage: createAntigravityUsage,
};
