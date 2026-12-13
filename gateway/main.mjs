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
// Do not put discovery on the startup or request critical path.
if (host.port === 8899) void import("./tools/device-handoff/discover.mjs")
  .then(({ discoveredPeers }) => discoveredPeers())
  .then(peers => {
    if (peers.length) console.log("Pocket Cove · Tailscale · discovered gateways: " + peers.length);
  })
  .catch(() => {});
import("./tools/device-handoff/terminal-link.mjs")
  .then(({terminalLink}) => terminalLink(host).resume())
  .catch(() => console.warn("Terminal invitation pending"));
import("./tools/device-handoff/resume.mjs")
  .then(({ resumeHandoffs }) => resumeHandoffs(host))
  .catch(error => console.warn("Device handoff recovery unavailable:", error.code || error.name));
