import { join } from "node:path";
import { sessionProjectOverrides } from "./storage/session-project-overrides.mjs";
import { createAgentControl } from "./create-agent-control.mjs";
import { architectureRoutes } from "./bff/architecture-routes.mjs";
import { createProjectContext } from "./bff/apm/project-context.mjs";
import { projectRoutes } from "./bff/apm/project-routes.mjs";
import { hasApmConnection } from "./bff/apm/project-source.mjs";
import { mobileRecapRoutes } from "./bff/recap-routes.mjs";
import { mobileRoutes } from "./bff/routes.mjs";

export async function createGateway(config) {
  const apmEnabled = hasApmConnection(config);
  const control = await createAgentControl(config, {
    createProjectContext: () => createProjectContext(config,
      sessionProjectOverrides(join(config.stateDir, "session-projects.sqlite"), config.projectPeers)),
    createExtensions: context => [
      architectureRoutes(),
      ...(apmEnabled ? [projectRoutes(config, context)] : []),
      mobileRecapRoutes(config, context),
      mobileRoutes(config, context),
    ],
  });
  return { ...control, projectState: control.projectContext.projectState };
}
