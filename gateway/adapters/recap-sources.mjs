import { platformUsage } from "./usage-worker-platforms.mjs";

export async function createRecapSources(config, descriptors) {
  const usage = new Map();
  for (const { id } of descriptors) {
    const hooks = platformUsage.get(id);
    if (hooks) usage.set(id, await hooks.createRecapUsage(config));
  }
  const catalog = descriptors.map(({ id, label }) => ({ id, label, usage: usage.get(id) }));
  return {
    catalog: () => catalog,
    async close() { await Promise.allSettled([...usage.values()].map(source => source.close?.())); },
  };
}
