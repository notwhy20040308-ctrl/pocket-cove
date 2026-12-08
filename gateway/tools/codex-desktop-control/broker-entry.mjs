import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { pathToFileURL } from "node:url";

const profile = process.env.POCKET_PROBE_GATEWAY_CONFIG;
let broker = process.env.POCKET_PROBE_MODULE;
if (profile) {
  const { gatewayEntry } = JSON.parse(readFileSync(profile, "utf8").replace(/^\uFEFF/, ""));
  if (gatewayEntry) {
    const gateway = resolve(dirname(profile), gatewayEntry);
    broker = resolve(dirname(gateway), "tools", "codex-desktop-control", "stdio-bridge.mjs");
  }
}

process.argv[1] = broker;
await import(pathToFileURL(broker).href);
