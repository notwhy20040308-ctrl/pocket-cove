import { readApmConnection } from "./project-source.mjs";
import { projectPrefixes } from "../../contracts/session-topology.mjs";

export function issuePrefixes(config) {
  const local = () => ({ knownPrefixes: projectPrefixes(config.knownPrefixes), selfPrefixes: projectPrefixes(config.selfPrefixes) });
  let cached = local(), expires = 0, pending;
  async function refresh() {
    const { origin, headers } = await readApmConnection(config.apmConnectionFile);
    const response = await fetch(origin + "/api/projects/prefixes", { headers, redirect: "error", signal: AbortSignal.timeout(800) });
    if (!response.ok) return local();
    const body = await response.json();
    const result = local();
    for (const row of body.prefixes ?? body.items ?? []) {
      if (!projectPrefixes([row.prefix]).size) continue;
      result.knownPrefixes.add(row.prefix);
      if (/^(agent-?pocket|pocket-cove)$/i.test(row.project_key ?? row.project)) result.selfPrefixes.add(row.prefix);
    }
    return result;
  }
  function read() {
    if (config.apmConnectionFile && Date.now() >= expires && !pending) {
      pending = refresh().catch(local).then(result => {
        cached = result;
        expires = Date.now() + 30_000;
        pending = undefined;
        return result;
      });
    }
    return cached;
  }
  read.ready = () => { read(); return pending ?? cached; };
  return read;
}
