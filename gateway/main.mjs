import { assertSupportedNodeVersion } from "./shared/node-version.mjs";

try {
  assertSupportedNodeVersion();
} catch (error) {
  console.error(error.message);
  process.exit(1);
}

const [{ startGatewayHost }, { createGateway }] = await Promise.all([
  import("./host.mjs"),
  import("./create-gateway.mjs"),
]);

await startGatewayHost(createGateway, import.meta.url, "combined");
