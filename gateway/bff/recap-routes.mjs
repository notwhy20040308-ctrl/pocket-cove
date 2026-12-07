import { usageRecapRoutes } from "../recap/routes.mjs";

export function mobileRecapRoutes(config, { registry, ...options }, usageIndex) {
  const workerEntry = new URL("./recap-worker.mjs", import.meta.url);
  const sourceConfig = {
    stateDir: config.stateDir,
    usageTimeZone: config.usageTimeZone,
    usageIndexMode: config.usageIndexMode,
    recapDirectory: config.recapDirectory,
    codexHome: config.codexHome,
    antigravityBrain: config.antigravityBrain,
    antigravityUsageSnapshot: config.antigravityUsageSnapshot,
    antigravityTelemetryCache: config.antigravityTelemetryCache,
  };
  const platforms = registry.catalog().filter(({ usage }) => usage?.recapInputBasis !== undefined)
    .map(({ id, label }) => ({ id, label }));
  const captureRecap = config.usageIndexMode === "legacy" ? undefined : usageIndex?.captureRecap;
  return usageRecapRoutes(config, { ...options, workerEntry, sourceConfig, platforms, captureRecap, authenticatedByGateway: true });
}
