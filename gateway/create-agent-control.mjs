import { createPlatforms, platformDeclarations, platformDirectory } from "./adapters/index.mjs";
import { createHttpGateway } from "./http/server.mjs";

const nativeMappingTable = platformDeclarations.find(platform => platform.nativeMappingTable)?.nativeMappingTable;

export function createAgentControl(config, extensions = {}) {
  return createHttpGateway(config, {
    ...extensions, assemble: createPlatforms, directory: platformDirectory, nativeMappingTable,
  });
}
