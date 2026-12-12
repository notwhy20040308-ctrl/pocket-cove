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

const host = await startGatewayHost(createGateway, import.meta.url, "combined");
import("./tools/device-handoff/resume.mjs")
  .then(({ resumeHandoffs }) => resumeHandoffs(host))
  .catch(error => console.warn("Device handoff recovery unavailable:", error.code || error.name));
