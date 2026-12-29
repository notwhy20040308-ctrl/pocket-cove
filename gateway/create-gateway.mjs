import { createBffExtensions } from "./bff/extensions.mjs";
import { validateWorkbenchProvider } from "./contracts/workbench-port.mjs";
import { join } from "node:path";
import { sessionGroupsRoutes } from "./bff/session-groups-routes.mjs";
import { sessionProjectOverrides } from "./storage/session-project-overrides.mjs";
import { createAgentControl } from "./create-agent-control.mjs";
import { architectureRoutes } from "./bff/architecture-routes.mjs";
import { createProjectContext } from "./bff/apm/project-context.mjs";
import { projectRoutes } from "./bff/apm/project-routes.mjs";
import { issuePrefixes } from "./bff/apm/issue-prefixes.mjs";
import { workbenchHub } from "./bff/apm/hub.mjs";
import { mobileRecapRoutes } from "./bff/recap-routes.mjs";
import { mobileRoutes } from "./bff/routes.mjs";
import { browserViewportRoutes } from "./bff/browser-viewport-routes.mjs";
import { mobileUsageIndex } from "./bff/usage-index.mjs";

export async function createGateway(config, { workbenchProvider: createProvider } = {}) {
  const prefixes = issuePrefixes(config);
  await prefixes.ready();
  config = { ...config, issuePrefixes: prefixes };
  const hub = createProvider ? undefined : workbenchHub(config);
  const usageIndex = mobileUsageIndex(config);
  let workbenchProvider;
  let overrides;
  function closeProvider() {
    if (!workbenchProvider) return overrides?.close();
    return workbenchProvider.close ? workbenchProvider.close() : workbenchProvider.projectContext.close();
  }
  try {
    const control = await createAgentControl(config, {
      usageIndex,
      createProjectContext: () => {
        overrides = sessionProjectOverrides(join(config.stateDir, "session-projects.sqlite"), config.projectPeers);
        if (createProvider) {
          workbenchProvider = validateWorkbenchProvider(createProvider({ config, overrides }));
          return workbenchProvider.projectContext;
        }
        return createProjectContext(config, overrides, hub.projectState);
      },
      closeProjectContext: createProvider ? closeProvider : undefined,
      createExtensions: context => [
        browserViewportRoutes(config, context), sessionGroupsRoutes(config, context),
        architectureRoutes(), projectRoutes(config, context, hub, workbenchProvider), mobileRecapRoutes(config, context, usageIndex), mobileRoutes(config, context),
        ...createBffExtensions(config),
      ],
    });
    return { ...control, ...(workbenchProvider ? { workbenchProvider } : {}), projectState: control.projectContext.projectState };
  } catch (error) {
    await Promise.allSettled([
      Promise.resolve().then(closeProvider),
      usageIndex?.close(),
    ]);
    throw error;
  }
}
