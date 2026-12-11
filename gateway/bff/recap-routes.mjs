import { usageWorkerConfig } from "../adapters/usage-worker-platforms.mjs";
import { usageRecapRoutes } from "../recap/routes.mjs";

export function mobileRecapRoutes(config, { registry, ...options }, usageIndex) {
  const workerEntry = new URL("./recap-worker.mjs", import.meta.url);
  const sourceConfig = usageWorkerConfig(config,
    ["stateDir", "usageTimeZone", "usageIndexMode", "recapDirectory"], "recapFields");
  const platforms = registry.catalog().filter(({ usage }) => usage?.recapInputBasis !== undefined)
    .map(({ id, label }) => ({ id, label }));
  const captureRecap = config.usageIndexMode === "legacy" ? undefined : usageIndex?.captureRecap;
  return usageRecapRoutes(config, { ...options, workerEntry, sourceConfig, platforms, captureRecap });
}
