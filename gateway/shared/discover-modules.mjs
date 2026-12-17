import { existsSync, readdirSync } from "node:fs";
import { register } from "node:module";
import { relative, resolve, sep } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const BASE_GATEWAY_DIR = resolve(fileURLToPath(new URL("../", import.meta.url)));
const BASE_GATEWAY_URL = pathToFileURL(BASE_GATEWAY_DIR.endsWith(sep) ? BASE_GATEWAY_DIR : BASE_GATEWAY_DIR + sep).href;
const registeredOverlays = new Set();

function ensureOverlayLoader(overlayGatewayDir) {
  const normalized = resolve(overlayGatewayDir);
  const key = process.platform === "win32" ? normalized.toLowerCase() : normalized;
  if (registeredOverlays.has(key)) return;
  const overlayGatewayUrl = pathToFileURL(normalized.endsWith(sep) ? normalized : normalized + sep).href;
  register("./overlay-loader.mjs", import.meta.url, {
    data: { overlayGatewayUrl, baseGatewayUrl: BASE_GATEWAY_URL },
  });
  registeredOverlays.add(key);
}

export function discoverModules(directory, entry) {
  const byName = new Map();
  for (const item of readdirSync(directory, { withFileTypes: true })) {
    if (!item.isDirectory()) continue;
    const url = new URL(encodeURIComponent(item.name) + "/" + entry, directory);
    if (existsSync(url)) byName.set(item.name, url);
  }

  const overlayRoot = process.env.AGENT_POCKET_OVERLAY_DIR?.trim();
  if (overlayRoot) {
    const overlayGatewayDir = resolve(overlayRoot, "gateway");
    const targetDir = resolve(fileURLToPath(directory));
    const relDir = relative(BASE_GATEWAY_DIR, targetDir);
    const insideGateway = relDir !== "" && !relDir.startsWith("..") && !relDir.includes(":");
    if (insideGateway && existsSync(overlayGatewayDir)) {
      ensureOverlayLoader(overlayGatewayDir);
      const overlaySubDir = resolve(overlayGatewayDir, relDir);
      if (existsSync(overlaySubDir)) {
        for (const item of readdirSync(overlaySubDir, { withFileTypes: true })) {
          if (!item.isDirectory()) continue;
          const filePath = resolve(overlaySubDir, item.name, entry);
          if (existsSync(filePath)) byName.set(item.name, pathToFileURL(filePath));
        }
      }
    }
  }

  return [...byName.values()].sort((a, b) => a.href.localeCompare(b.href));
}
