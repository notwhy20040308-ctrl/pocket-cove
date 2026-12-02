import { HttpError, sameSecret } from "../shared/common.mjs";
import { validRuntimeOperationId } from "../contracts/operation-key.mjs";
import { bearerToken } from "../contracts/runtime-token.mjs";
import { unsupportedPending } from "../contracts/pending-interactions.mjs";

const runtimePrefix = "/api/runtime/v1";
const sessionAction = "(?:messages(?:/search)?|steer|stream|stop|interrupt|status|operations|model-settings|model|telemetry|context|archive|unarchive|slash-commands(?:/execute)?)";
const sessionPath = new RegExp("^/sessions(?:/[^/]+(?:/" + sessionAction + ")?)?$");
const turnToolsPath = /^\/sessions\/[^/]+\/turns\/[^/]+\/tools$/;
const accountPath = /^\/accounts\/[^/]+$/;
const operationsPath = /^\/operations\/(?:by-ref\/)?[^/]+$/;

export function resolveRuntimeRoute(url) {
  if (!isRuntimePath(url.pathname)) return false;
  const suffix = url.pathname.slice(runtimePrefix.length);
  if (suffix === "/health" || suffix === "/metrics" || operationsPath.test(suffix)) url.pathname = "/api" + suffix;
  else if (suffix === "/platforms" || suffix === "/workspaces" || sessionPath.test(suffix) || turnToolsPath.test(suffix) || accountPath.test(suffix)) {
    url.pathname = "/api/agents" + suffix.replace(/\/model$/, "/model-settings");
  } else throw new HttpError(404, "NOT_FOUND", "执行接口不存在");
  return true;
}

export function requestAuth(headers, config, runtime) {
  const bearer = bearerToken(headers.authorization);
  if (runtime) return Boolean(config.runtimeToken && sameSecret(bearer, config.runtimeToken));
  return sameSecret(headers["x-pocket-app-key"], config.appKey) || sameSecret(bearer, config.appKey);
}

export function isRuntimePath(path) {
  return path === runtimePrefix || path.startsWith(runtimePrefix + "/");
}

export async function discoverPlatforms(registry, mobilePins, options) {
  return Promise.all(registry.catalog().map(async ({ id, label, telemetry, capabilities }) => {
    const active = registry.get(id);
    let health = { ready: false, detail: "当前未启用" };
    if (active) {
      try { health = await active.session.health(options); }
      catch { health = { ready: false, detail: "本机适配器暂不可用" }; }
    }
    const { canCreate, canSteer, canInterrupt, canArchive, supportsModelSwitch, attachmentMode, modelSettingsScope, firstMessage } = { ...capabilities, ...health.capabilities };
    return { id, label, ...health, capabilities: {
      ...(mobilePins !== undefined && { sessionPin: {
        mobileWrite: Boolean(active && mobilePins), nativeRead: Boolean(active?.session.pinnedSessions),
        nativeWrite: false, nativeTimestamp: false,
      } }),
      canCreate: Boolean(active && canCreate), canSteer: Boolean(active && canSteer),
      canInterrupt: Boolean(active && canInterrupt), canArchive: Boolean(active && canArchive),
      supportsTelemetry: Boolean(active && telemetry?.supported), supportsModelSwitch: Boolean(active && supportsModelSwitch),
      parameterCapabilities: capabilities.parameterCapabilities,
      slashCatalogSchema: 1,
      pendingInteractions: await active?.pendingInteractions?.capabilities?.(options) ?? active?.capabilities.pendingInteractions ?? unsupportedPending,
      attachmentMode, modelSettingsScope, firstMessage: firstMessage ?? null, firstMessageMode: firstMessage ?? null,
    } };
  }));
}

export function validateRuntimeOperation(input, required = false) {
  const id = input?.operationId ?? input?.clientOpId;
  if (id === undefined && !required) return;
  if (!validRuntimeOperationId(id)) {
    throw new HttpError(400, "INVALID_OPERATION", "请使用 8 至 128 字符的操作编号");
  }
}
