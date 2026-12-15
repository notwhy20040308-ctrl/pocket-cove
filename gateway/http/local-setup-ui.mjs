import { hostname } from "node:os";
import { defaultSetupProvider } from "../tools/setup/setup-provider.mjs";
import {
  applySetupSecurityHeaders,
  assertLocalAndHost,
  isSetupRoutePath,
  isValidLocalHostHeader,
  isValidLocalOriginHeader,
  maskSecret,
  resolveSetupToken,
} from "./setup/security.mjs";
import { createSetupPageHandler } from "./setup/page-html.mjs";
import { createSetupApiHandler } from "./setup/api-routes.mjs";

export {
  applySetupSecurityHeaders,
  isSetupRoutePath,
  isValidLocalHostHeader,
  isValidLocalOriginHeader,
  maskSecret,
  resolveSetupToken,
};

export function localSetupUiRoutes({
  config,
  registry,
  extensions = [],
  gatewayId = "",
  gatewayVersion = "0.0.0",
  setupToken,
  close,
  setupProvider = defaultSetupProvider,
  hostLabel = hostname(),
  ifaces,
} = {}) {
  const token = resolveSetupToken(setupToken ?? config?.setupToken);
  const handleSetupPage = createSetupPageHandler();
  const handleSetupApi = createSetupApiHandler({
    config,
    registry,
    extensions,
    gatewayId,
    gatewayVersion,
    token,
    close,
    setupProvider,
    hostLabel,
    ifaces,
  });

  return async function handleLocalSetupUi(req, res, url) {
    const path = url.pathname;
    if (!isSetupRoutePath(path)) return false;

    applySetupSecurityHeaders(res);
    const actualPort = assertLocalAndHost(req, config);

    if (path.startsWith("/__agent_pocket/setup/")) {
      return handleSetupApi(req, res, url, actualPort);
    }
    return handleSetupPage(req, res, path);
  };
}
