import { join } from "node:path";
import { sessionProjectOverrides } from "./storage/session-project-overrides.mjs";
import { createAgentControl } from "./create-agent-control.mjs";
import { architectureRoutes } from "./bff/architecture-routes.mjs";
import { createProjectContext } from "./bff/apm/project-context.mjs";
import { projectRoutes } from "./bff/apm/project-routes.mjs";
import { workbenchHub } from "./bff/apm/hub.mjs";
import { mobileRecapRoutes } from "./bff/recap-routes.mjs";
import { mobileRoutes } from "./bff/routes.mjs";
import { mobileUsageIndex } from "./bff/usage-index.mjs";

export async function createGateway(config) {
  const hub = workbenchHub(config);
  const usageIndex = mobileUsageIndex(config);
  try {
    const control = await createAgentControl(config, {
      usageIndex,
      createProjectContext: () => createProjectContext(config,
        sessionProjectOverrides(join(config.stateDir, "session-projects.sqlite"), config.projectPeers), hub.projectState),
      createExtensions: context => [
        architectureRoutes(), projectRoutes(config, context, hub), mobileRecapRoutes(config, context, usageIndex), mobileRoutes(config, context),
      ],
    });
    return { ...control, projectState: control.projectContext.projectState };
  } catch (error) {
    await usageIndex?.close();
    throw error;
  }
}
