import { existsSync } from "node:fs";
import { fileURLToPath } from "node:url";

let overlayGatewayUrl = "";
let overlayGatewayUrlLower = "";
let baseGatewayUrl = "";

export function initialize(data = {}) {
  overlayGatewayUrl = typeof data.overlayGatewayUrl === "string" ? data.overlayGatewayUrl : "";
  overlayGatewayUrlLower = overlayGatewayUrl.toLowerCase();
  baseGatewayUrl = typeof data.baseGatewayUrl === "string" ? data.baseGatewayUrl : "";
}

export async function resolve(specifier, context, nextResolve) {
  if (
    overlayGatewayUrl &&
    baseGatewayUrl &&
    context.parentURL &&
    context.parentURL.toLowerCase().startsWith(overlayGatewayUrlLower) &&
    (specifier.startsWith("./") || specifier.startsWith("../"))
  ) {
    const candidate = new URL(specifier, context.parentURL);
    if (candidate.protocol === "file:") {
      if (existsSync(fileURLToPath(candidate))) {
        return nextResolve(specifier, context);
      }
      if (candidate.href.toLowerCase().startsWith(overlayGatewayUrlLower)) {
        const suffix = candidate.href.slice(overlayGatewayUrl.length);
        const fallback = new URL(suffix, baseGatewayUrl);
        if (existsSync(fileURLToPath(fallback))) {
          return nextResolve(fallback.href, context);
        }
      }
    }
  }
  return nextResolve(specifier, context);
}
