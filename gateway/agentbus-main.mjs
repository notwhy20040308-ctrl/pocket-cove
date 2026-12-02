import { assertSupportedNodeVersion } from "./shared/node-version.mjs";

try {
  assertSupportedNodeVersion();
} catch (error) {
  console.error(error.message);
  process.exit(1);
}

const [{ startGatewayHost }, { createAgentControl }] = await Promise.all([
  import("./host.mjs"),
  import("./create-agent-control.mjs"),
]);

await startGatewayHost(createAgentControl, import.meta.url, "agentbus");
