import { createProjectContext } from "./project-context.mjs";
import { timed } from "../../runtime/request-timing.mjs";
import { readApmConnection } from "./project-source.mjs";
import { ledgerProjects } from "./ledger-projects.mjs";
import { jsonUpstream } from "../../shared/common.mjs";
import { splitSessionKey } from "../../contracts/session-key.mjs";
import { readRoleDirectory } from "../../contracts/coordinator-roles.mjs";
import { createWorktreeIndex } from "./project-worktrees.mjs";
import { workbenchProxy } from "./workbench-proxy.mjs";
import { createCollabEnricher } from "./collab-bff.mjs";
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
    collab: true,
  });
  const ownedContext = !existingContext;
  const projectContext = existingContext ?? createProjectContext(config, overrides);
  const enrichCollab = createCollabEnricher({ config, coordination, projectContext });
  const proxy = workbenchProxy(config, {
    forceUpstreamIncludeNative: "0",
    enrichCollab,
    readNative(searchParams, routeContext) {
      if (!wantsNativeMissions(searchParams) || proxyOptions?.mergeMissions) return;
      const activeCoordination = routeContext?.coordination ?? coordination;
      if (!activeCoordination?.projectDirectory) return;
      return timed("nativeDirectory", () => readNativeMissions({
        coordination: activeCoordination,
        config,
        searchParams,
      }));
    },
    mergeMissions(apmSnapshot, searchParams, _routeContext, nativeSnapshot) {
      if (!nativeSnapshot) return apmSnapshot;
      return mergeMissionsSnapshots(apmSnapshot, nativeSnapshot, {
        state: searchParams?.get("state") || null,
        includeEnded: wantsEndedMissions(searchParams),
        projectRefs: config.apmProjectRefs ?? config.apmIdeaProjectRefs,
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
    invalidateReads() {
      proxy.invalidate();
      projectContext.projectState?.invalidate?.();
    },
    async readCoordinators(gatewayId) {
      try {
        const { origin, headers } = await readApmConnection(config.apmConnectionFile);
        const scope = gatewayId ? "?gateway_id=" + encodeURIComponent(gatewayId) : "";
        const result = await jsonUpstream(origin, "/api/projects/coordinators" + scope, { headers, timeout: 2500 });
        if (result?.ok === true && Array.isArray(result.items)) {
          const projects = ledgerProjects(config.apmProjectRefs ?? config.apmIdeaProjectRefs);
          const items = result.items.flatMap(row => {
            if (typeof row?.project !== "string" || !row.project.trim() || !splitSessionKey(row.session_id)) return [];
            const aliases = Array.isArray(row.aliases) ? row.aliases.filter(a => typeof a === "string" && a.trim()) : [];
            const refs = [row.project, ...aliases].flatMap(ref => projects.groupFor(ref)?.refs ?? [ref]);
            return [{
              project: row.project, sessionId: row.session_id, label: typeof row.label === "string" ? row.label : "",
              aliases: [...new Set(refs)].filter(ref => ref !== row.project),
              ...readRoleDirectory(row, gatewayId),
            }];
          });
          return { available: true, items };
        }
      } catch {
        return { available: false, items: [] };
      }
      return { available: false, items: [] };
    },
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
