import { createProjectContext } from "./project-context.mjs";
import { createWorktreeIndex } from "./project-worktrees.mjs";
import { workbenchProxy } from "./workbench-proxy.mjs";
import { mergeMissionsSnapshots, readNativeMissions } from "../native-missions.mjs";
import { json } from "../../http/json-response.mjs";
import {
  createLocalWorkspaceProvider,
  hasConfiguredApmConnection,
  validateWorkbenchProvider,
} from "../../contracts/workbench-port.mjs";

function wantsNativeMissions(searchParams) {
  const raw = searchParams?.get("include_native");
  if (raw === null || raw === undefined || raw === "") return true;
  const low = String(raw).trim().toLowerCase();
  return low !== "false" && low !== "0";
}

function wantsEndedMissions(searchParams) {
  const raw = searchParams?.get("include_ended");
  if (raw === null || raw === undefined || raw === "") return true;
  const low = String(raw).trim().toLowerCase();
  return low !== "false" && low !== "0";
}

export function createApmWorkbenchProvider({
  config = {},
  overrides,
  coordination,
  projectContext: existingContext,
  proxyOptions,
} = {}) {
  const id = "apm";
  const caps = Object.freeze({
    projects: true,
    issues: true,
    ideas: true,
    batches: true,
    missions: true,
  });
  const ownedContext = !existingContext;
  const projectContext = existingContext ?? createProjectContext(config, overrides);
  const proxy = workbenchProxy(config, {
    forceUpstreamIncludeNative: "0",
    async mergeMissions(apmSnapshot, searchParams, routeContext) {
      if (!wantsNativeMissions(searchParams)) return apmSnapshot;
      const activeCoordination = routeContext?.coordination ?? coordination;
      if (!activeCoordination?.projectDirectory) return apmSnapshot;
      const nativeSnapshot = await readNativeMissions({
        coordination: activeCoordination,
        config,
        searchParams,
      });
      return mergeMissionsSnapshots(apmSnapshot, nativeSnapshot, {
        state: searchParams?.get("state") || null,
        includeEnded: wantsEndedMissions(searchParams),
      });
    },
    ...proxyOptions,
  });

  return validateWorkbenchProvider({
    id,
    capabilities() {
      return { ...caps };
    },
    projectContext,
    handleRoute(req, res, url, routeContext) {
      return proxy(req, res, url, routeContext);
    },
    close() {
      if (ownedContext) projectContext.close();
    },
  });
}

export function createWorkbenchProvider({
  config = {},
  overrides,
  coordination,
  projectContext,
  readNativeMissions: readNative = readNativeMissions,
  proxyOptions,
} = {}) {
  if (hasConfiguredApmConnection(config)) {
    return createApmWorkbenchProvider({ config, overrides, coordination, projectContext, proxyOptions });
  }
  return createLocalWorkspaceProvider({
    config,
    coordination,
    overrides,
    createPathIndex: createWorktreeIndex,
    readNativeMissions: readNative,
    respond: json,
  });
}
