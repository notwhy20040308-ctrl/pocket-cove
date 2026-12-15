import { timed } from "../runtime/request-timing.mjs";
import { HttpError, sameSecret } from "../shared/common.mjs";
import { validRuntimeOperationId } from "../contracts/operation-key.mjs";
import { bearerToken } from "../contracts/runtime-token.mjs";
import { unsupportedPending } from "../contracts/pending-interactions.mjs";
import { platformDescriptor } from "../contracts/platform-descriptor.mjs";

import { turnActionCapabilities } from "../contracts/turn-actions.mjs";
import { isRuntimeSessionPath, matchOperationPath, matchSessionTurnToolsPath } from "../contracts/mobile-routes.mjs";

const runtimePrefix = "/api/runtime/v1";
const accountPath = /^\/accounts\/[^/]+$/;

export function resolveRuntimeRoute(url) {
  if (!isRuntimePath(url.pathname)) return false;
  const suffix = url.pathname.slice(runtimePrefix.length);
  if (suffix === "/health" || suffix === "/metrics" || matchOperationPath("/api" + suffix, { allowByRef: true })) url.pathname = "/api" + suffix;
  else if (suffix === "/platforms" || suffix === "/workspaces" || isRuntimeSessionPath(suffix) || matchSessionTurnToolsPath("/api/agents" + suffix) || accountPath.test(suffix)) {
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
  return Promise.all(registry.catalog().map(async ({ id, label, iconKey, accentColor, telemetry, capabilities }) => {
    const active = registry.get(id);
    const check = async () => {
      if (!active) return { ready:false,detail:"当前未启用" };
      try { return await timed("probe."+id, () => active.session.health(options)); }
      catch { return { ready: false, detail: "本机适配器暂不可用" }; }
    };
    const descriptor = platformDescriptor({ label, capabilities }, active?.account?.ref);
    const nativePin = mobilePins !== undefined && Boolean(active?.session.ownsNativePin?.());
    const [health, platformStatus, nativePinWrite, pending] = await Promise.all([
      check(),
      active?.platformStatus && timed("status."+id, () => active.platformStatus(options)),
      nativePin && (active.session.canWriteNativePin?.() ?? true),
      active?.pendingInteractions?.capabilities && timed("pending."+id, () => active.pendingInteractions.capabilities(options)),
    ]);
    const { canCreate, canSteer, canInterrupt, canArchive, supportsModelSwitch, attachmentMode, modelSettingsScope, firstMessage } = { ...capabilities, ...health.capabilities };
    return {
      id,
      label,
      displayName: descriptor.platformMeta.displayName,
      ready: Boolean(health?.ready),
      detail: typeof health?.detail === "string" ? health.detail : "",
      ...health,
      ...platformStatus,
      ...descriptor,
      iconKey: iconKey ?? "agent",
      accentColor: accentColor ?? null,
      quotaModel: descriptor.accountQuota.quotaModel,
      capabilities: {
      ...(mobilePins !== undefined && { sessionPin: {
        mobileWrite: Boolean(active && mobilePins), nativeRead: nativePin, nativeWrite: nativePinWrite, nativeTimestamp: false,
      } }),
      canCreate: Boolean(active && canCreate), canSteer: Boolean(active && canSteer),
      canInterrupt: Boolean(active && canInterrupt), canArchive: Boolean(active && canArchive),
      supportsTelemetry: Boolean(active && telemetry?.supported), supportsModelSwitch: Boolean(active && supportsModelSwitch),
      supportsTurnUsage: Boolean(active && telemetry?.supportsTurnUsage),
      parameterCapabilities: capabilities.parameterCapabilities,
      turnActions: turnActionCapabilities(capabilities.turnActions, Object.fromEntries(
        Object.keys(capabilities.turnActions ?? {}).map(key => [key, active && health.ready ? "打开会话核对当前轮次" : "平台当前未连接"]))),
      slashCatalogSchema: 1,
      pendingInteractions: pending ?? active?.capabilities.pendingInteractions ?? unsupportedPending,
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
