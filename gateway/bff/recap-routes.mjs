import { usageRecapRoutes } from "../recap/routes.mjs";

export function mobileRecapRoutes(config, { registry, ...options }) {
  const workerEntry = new URL("./recap-worker.mjs", import.meta.url);
  const sourceConfig = {
    stateDir: config.stateDir,
    usageTimeZone: config.usageTimeZone,
    recapDirectory: config.recapDirectory,
    codexHome: config.codexHome,
    antigravityBrain: config.antigravityBrain,
    antigravityUsageSnapshot: config.antigravityUsageSnapshot,
    antigravityTelemetryCache: config.antigravityTelemetryCache,
  };
  const platforms = registry.catalog().filter(({ usage }) => usage?.recapInputBasis !== undefined)
    .map(({ id, label }) => ({ id, label }));
  return usageRecapRoutes(config, { ...options, workerEntry, sourceConfig, platforms });
}
