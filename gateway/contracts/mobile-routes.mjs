import { hubEnablePath, hubStatusPath } from "./workbench-hub.mjs";
import { discoverModules } from "../shared/discover-modules.mjs";
import { browserRoute } from "./browser-viewport.mjs";
import { mobilePlatform } from "./platform-identities.mjs";
import { roleCollection } from "./coordinator-roles.mjs";

export const mobileRoutesRevision = "mobile-v2.6";
export const themeFilePath = /^\/api\/app\/themes\/([a-f0-9]{64})\.json(?:\?channel=dev)?$/;
export const performanceReportsPath = "/api/app/performance/reports";
export const performanceReportLimit = 96 * 1024;
export const clientLogsPath = "/api/diagnostics/client-logs";
export const clientLogsMaxBytes = 1024 * 1024;
export const pairPath = "/api/relay/pair";
export const maxRequest = 128 * 1024;
export const modelSettingsMaxRequest = 4096;
export const appUpdatesCurrentPath = "/api/app/updates/current";
export const appUiConfigPath = "/api/app/ui-config";
export const appV3CatalogPath = "/api/app/v3/catalog";
const appReleaseReads = new Set([appUpdatesCurrentPath, appUiConfigPath, appV3CatalogPath]);
function isAppReleaseRead(target, path) {
  return appReleaseReads.has(path) && (target === path || target === path + "?channel=dev");
}
const appUpdateArtifactRoute = /^\/api\/app\/updates\/([1-9]\d{0,9})\/(?:apk|delta\/([a-f0-9]{64}))$/;
export function matchAppUpdateArtifact(path) {
  const match = appUpdateArtifactRoute.exec(path);
  return match ? { versionCode: match[1], deltaSha256: match[2] } : undefined;
}
export const apkPath = /^\/api\/app\/updates\/[1-9]\d{0,9}\/apk(?:\?channel=dev)?$/;
export const deltaPath = /^\/api\/app\/updates\/[1-9]\d{0,9}\/delta\/[a-f0-9]{64}(?:\?channel=dev)?$/;
export function acceptsLegacyReleaseChannel(params) {
  const values = params.getAll("channel");
  return values.length === 0 || (values.length === 1 && values[0] === "dev");
}

export const attachmentUploadPath = "/api/attachments/relay";
export const collaborationPath = "/api/device/collaboration";
export const delegationsPath = "/api/device/delegations";
export const deviceFilesPath = "/api/device/files";
const deviceFilesActions = new Set(["roots", "list", "preview"]);
const deviceFileRootId = /^[a-z0-9_-]{1,64}$/i;
export function deviceFilesRoute(method, target) {
  if (method !== "GET" || typeof target !== "string") return;
  if (target.length > 3000 || target.includes("#") || !/^\/api\/[!#$&'()*+,./0-9:;=?@A-Z_%~-]+$/i.test(target)) return;
  const [path, query] = target.split(/\?(.*)/s);
  if (!path.startsWith(deviceFilesPath + "/")) return;
  const action = path.slice(deviceFilesPath.length + 1);
  if (!deviceFilesActions.has(action)) return;
  if (action === "roots") return query === undefined ? { action } : undefined;
  if (query === undefined) return;
  const params = new URLSearchParams(query);
  for (const key of params.keys()) {
    if ((key !== "root" && key !== "path") || params.getAll(key).length !== 1) return;
  }
  const root = params.get("root");
  if (!root || !deviceFileRootId.test(root)) return;
  const relPath = params.get("path") ?? "";
  if (action === "preview" && !relPath) return;
  if (relPath.length > 1024) return;
  return { action, root, path: relPath };
}
export function delegationOperation(method, target) {
  if (method === "GET" && target.startsWith(delegationsPath + "?")) return { action: "list" };
  if (method !== "POST") return;
  if (target === delegationsPath) return { action: "submit" };
  const cancel = /^\/api\/device\/delegations\/([A-Za-z0-9_-]{1,128})\/cancel$/.exec(target);
  if (cancel) return { action: "cancel", id: cancel[1] };
}
export const handoffPath = "/api/device/handoff";
export const attachmentDownload = (target) => /^\/api\/attachments\/att-\d{8}-[a-f0-9-]{36}(?:\?thumb=1)?$/.test(target);
const mediaRoute = /^\/api\/agents\/sessions\/(([a-z][a-z0-9_-]{0,31})(?::|%3[Aa])[a-zA-Z0-9_-]{1,128})\/media\/([A-Za-z0-9_-]{22})\/(thumb|full|poster|clip|lossless|audio)$/;
export const mediaDownloadProfiles = Object.freeze({
  thumb: "thumb",
  poster: "thumb",
  full: "inline",
  clip: "artifact",
  lossless: "artifact",
  audio: "attachment",
});
export function mediaDownload(target) {
  const match = mediaRoute.exec(target);
  if (match && mobilePlatform(match[2])?.media) {
    return { key: decodeURIComponent(match[1]), id: match[3], variant: match[4] };
  }
}
export const boardsPath = "/api/workbench/boards";
const boardIdPattern = /^brd_[a-f0-9]{16}$/;
const boardMediaRoute = /^\/api\/workbench\/boards\/(brd_[a-f0-9]{16})\/media\/([A-Za-z0-9_-]{22})\/(thumb|full|poster|clip|lossless|audio)$/;
export function boardMediaDownload(target) {
  const match = boardMediaRoute.exec(target);
  if (match) {
    return { boardId: match[1], id: match[2], variant: match[3] };
  }
}
export function matchBoardRoute(method, target) {
  if (typeof target !== "string" || target.length > 3000 || target.includes("#")) return;
  const [path, query] = target.split(/\?(.*)/s);
  if (path === boardsPath) {
    if (query !== undefined) return;
    if (method === "GET") return { action: "list" };
    if (method === "POST") return { action: "bind" };
    return;
  }
  if (!path.startsWith(boardsPath + "/")) return;
  const mediaHit = boardMediaRoute.exec(path);
  if (mediaHit) {
    if (method === "GET" && query === undefined) {
      return { action: "media-download", boardId: mediaHit[1], mediaId: mediaHit[2], variant: mediaHit[3] };
    }
    return;
  }
  const rest = path.slice(boardsPath.length + 1).split("/");
  const [boardId, sub, ...extra] = rest;
  if (!boardIdPattern.test(boardId ?? "") || extra.length) return;
  if (sub === undefined) {
    if (method === "PATCH" && query === undefined) return { action: "patch", boardId };
    if (method === "DELETE") {
      if (query !== undefined) {
        const params = new URLSearchParams(query);
        for (const key of params.keys()) {
          if (key !== "expectedGatewayId" || params.getAll(key).length !== 1) return;
        }
      }
      return { action: "delete", boardId };
    }
    return;
  }
  if (method !== "GET") return;
  if (sub === "document") {
    if (query !== undefined) {
      const params = new URLSearchParams(query);
      for (const key of params.keys()) {
        if (key !== "subPath" || params.getAll(key).length !== 1) return;
      }
    }
    return { action: "document", boardId };
  }
  if (sub === "media") {
    if (query === undefined) return;
    const params = new URLSearchParams(query);
    if (!params.get("target")) return;
    for (const key of params.keys()) {
      if ((key !== "target" && key !== "subPath") || params.getAll(key).length !== 1) return;
    }
    return { action: "media-resolve", boardId };
  }
}
export function downloadProfile(target) {
  if (apkPath.test(target) || deltaPath.test(target)) return "package";
  if (attachmentDownload(target)) return "attachment";
  if (browserRoute(target)?.resource === "frame") return "artifact";
  const variant = mediaDownload(target)?.variant ?? boardMediaDownload(target)?.variant;
  return variant ? mediaDownloadProfiles[variant] ?? null : null;
}
export const binaryDownload = (target) => downloadProfile(target) !== null;
export const apkHeaders = ["content-type","content-length","content-range","accept-ranges","etag","content-disposition"];
export const gatewayIdHeader = "x-pocket-gateway-id";
export const responseHeaders = Object.freeze([
  ...apkHeaders, "cache-control", "x-pocket-hop", "x-pocket-error-code", gatewayIdHeader,
]);

export const healthPath = "/api/health";
export const platformsPath = "/api/agents/platforms";
export const directoryPath = "/api/workbench/directory";
export const topologyPath = "/api/agents/topology";
export const sessionsPath = "/api/agents/sessions";
export const groupsPath = "/api/agents/session-groups";
const groupCommands = new Set(["batch-assign", "ai-plan", "ai-apply", "undo"]);
const groupMethods = new Map([["GET", "list"], ["POST", "create"], ["PATCH", "edit"], ["DELETE", "delete"]]);
export function groupAction(method, target) {
  if (target === groupsPath) return groupMethods.get(method);
  if (!target.startsWith(groupsPath + "/")) return;
  const suffix = target.slice(groupsPath.length + 1);
  if (method === "POST" && /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}\/archive-completed$/.test(suffix)) return "archive-completed";
  if (method === "GET" && suffix === "ai-plan") return "latest-plan";
  if (method === "GET" && (suffix === "stream" || suffix === "candidates")) return suffix;
  if (method === "POST" && groupCommands.has(suffix)) return suffix;
}
export const workspacesPath = "/api/agents/workspaces";
export const timelinePath = "/api/timeline";
export const missionsPath = "/api/workbench/missions";
export const projectsPath = "/api/workbench/projects";
export const architecturePath = "/api/workbench/architecture";
export const pendingPath = "/api/pending-interactions";
export const answerLimit = 16 * 1024;
const pendingId = "pi_[A-Za-z0-9_-]{1,128}";
const interactionRoute = new RegExp("^" + pendingPath + "/(" + pendingId + ")(?:/(answer|dismiss))?$");
const receiptRoute = new RegExp("^" + pendingPath + "/operations/([A-Za-z0-9_-]{8,128})$");

export function pendingRoute(method, target) {
  const [path, query] = target.split(/\?(.*)/s);
  if (path === pendingPath && method === "GET") {
    const params = new URLSearchParams(query);
    if ([...params.keys()].every(k => ["sessionId", "status", "limit", "cursor"].includes(k) && params.getAll(k).length === 1))
      return { action: "list" };
  }
  if (query !== undefined) return;
  if (method === "GET" && path === pendingPath + "/stream") return { action: "stream" };
  const op = receiptRoute.exec(path);
  if (method === "GET" && op) return { action: "receipt", id: op[1] };
  const match = interactionRoute.exec(path);
  if (match && method === (match[2] ? "POST" : "GET")) return { action: match[2] ?? "detail", id: match[1] };
}

const signedSessionKey = /^([a-z][a-z0-9_-]{0,31})(?::|%3a)([a-z0-9_.-]{1,128})$/i;
const plainId = /^[a-z0-9_-]{1,128}$/i;
const platformPermissionsPath = /^\/api\/agents\/([a-z][a-z0-9_-]{0,31})\/permissions$/;
export function matchPlatformPermissionsPath(path) {
  return platformPermissionsPath.exec(path)?.[1];
}
const platformLaunchBridgePath = /^\/api\/agents\/platforms\/([a-z][a-z0-9_-]{0,31})\/launch-bridge$/;
export function matchPlatformLaunchBridgePath(path) {
  return platformLaunchBridgePath.exec(path)?.[1];
}
const sessionTurnToolsRoute = new RegExp("^" + sessionsPath + "/([^/]+)/turns/([^/]+)/tools$");
export function matchSessionTurnToolsPath(path) {
  const match = sessionTurnToolsRoute.exec(path);
  return match ? { key: match[1], messageId: match[2] } : undefined;
}

// Methods, platform capabilities and byte limits for each mobile session action.
// A missing capability means any registered platform may receive the request.
const smallCommandLimit = modelSettingsMaxRequest;
const sessionActions = new Map(Object.entries({
  messages: { GET: true, POST: true, runtime: true },
  "messages/search": { GET: true, runtime: true },
  "slash-commands": { GET: true, runtime: true },
  "slash-commands/execute": { POST: "slashExecute", limit: smallCommandLimit, runtime: true, holdInHandler: true },
  "goal/clear": { POST: true, limit: smallCommandLimit },
  pin: { GET: true, PATCH: true, limit: smallCommandLimit },
  project: { PATCH: true, limit: smallCommandLimit },
  operations: { GET: true, runtime: true },
  stream: { GET: true, runtime: true },
  status: { GET: true, runtime: true },
  context: { GET: true, runtime: true },
  telemetry: { GET: true, runtime: true },
  steer: { POST: true, runtime: true },
  stop: { POST: true, limit: smallCommandLimit, runtime: true },
  interrupt: { POST: true, limit: smallCommandLimit, runtime: true },
  archive: { POST: "archive", limit: smallCommandLimit, runtime: true },
  unarchive: { POST: "archive", limit: smallCommandLimit, runtime: true },
  "model-settings": { GET: true, PATCH: "modelWrite", limit: modelSettingsMaxRequest, runtime: true },
  permissions: { GET: "permissionSettings", PATCH: "permissionSettings", limit: smallCommandLimit },
  "studio-config": { GET: "browserControls", PATCH: "browserControls" },
  "turn-actions": { GET: true, POST: true, runtime: true },
  "turn-action": { POST: "browserControls" },
}));

const escapeRegex = (value) => value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
const nestedSessionActions = [...sessionActions.keys()]
  .filter(action => action.includes("/"))
  .sort((a, b) => b.length - a.length)
  .map(escapeRegex);
const sessionRoute = new RegExp(
  "^" + sessionsPath + "/([^/]+)(?:/(" + [...nestedSessionActions, "[a-z-]+"].join("|") + "))?$",
  "i",
);
const runtimeSessionActions = [
  ...[...sessionActions.entries()].filter(([, rule]) => rule.runtime).map(([action]) => action),
  "model",
].sort((a, b) => b.length - a.length).map(escapeRegex);
const runtimeSessionRoute = new RegExp("^/sessions(?:/[^/]+(?:/(?:" + runtimeSessionActions.join("|") + "))?)?$");
export function isRuntimeSessionPath(suffix) {
  return runtimeSessionRoute.test(suffix);
}
export function isSessionWriteHeld(method, action) {
  if (method !== "POST" && method !== "PATCH") return false;
  const rule = sessionActions.get(action);
  return Boolean(rule?.[method] && !rule.holdInHandler);
}

// Keep the original encoded key for dispatch and the raw target for relay signatures.
export function matchSessionPath(path) {
  const match = sessionRoute.exec(path);
  if (!match) return;
  const action = match[2]?.toLowerCase();
  if (action && action !== "artifacts" && !sessionActions.has(action)) return;
  return { key: match[1], action };
}

function sessionEndpoint(path) {
  const route = matchSessionPath(path);
  const key = route && signedSessionKey.exec(route.key);
  if (!key || !route.action) return;
  const policy = mobilePlatform(key[1].toLowerCase());
  if (policy) return { policy, platform: key[1], id: key[2], action: route.action };
}

export const streamPath = { test: path => path === pendingPath + "/stream" || path === groupsPath + "/stream" || sessionEndpoint(path)?.action === "stream" };
const operationPath = /^\/api\/operations\/(by-ref\/)?([^/]+)$/;
export function matchOperationPath(path, { allowByRef = false } = {}) {
  const match = operationPath.exec(path);
  if (!match) return;
  if (match[1] && !allowByRef) return;
  return { byRef: Boolean(match[1]), segment: match[2] };
}
function operationRead(path) {
  const segment = matchOperationPath(path)?.segment;
  if (!segment) return false;
  let value;
  try { value = decodeURIComponent(segment); }
  catch { return false; }
  // Match the legacy and RuntimeBus operation keys without rewriting the signed target.
  return /^[A-Za-z0-9_-]{1,128}$/.test(value) || /^[A-Za-z0-9._:-]{8,128}$/.test(value);
}
const extensionEntries = discoverModules(new URL("../bff/", import.meta.url), "mobile-routes.mjs");
const extensionRoutes = await Promise.all(extensionEntries.map(async url => (await import(url)).mobileRoutes));

export function extensionRouteLogLabel(target) {
  return extensionRoutes.map(routes => routes.logLabel?.(target)).find(Boolean);
}

const rootReads = new Set([
  healthPath, platformsPath, sessionsPath, topologyPath, workspacesPath, timelinePath,
]);
export const workbenchRoot = "/api/workbench";
export const isWorkbenchPath = target => target.startsWith(workbenchRoot + "/");
export const workbenchCollectionNames = Object.freeze(["issues", "ideas", "batches"]);
const workbenchCollectionSet = new Set(workbenchCollectionNames);
const workbenchBatchActions = new Set(["issues", "l1", "freeze", "verify", "release"]);
const workbenchMissionActions = new Set(["settle", "halt"]);
export const workbenchCollabPostActions = new Set([
  "link", "members", "decisions", "withdraw", "resolve",
  "proposals", "notes", "blockers", "reviews",
  "handoffs", "claim", "deliver", "accept", "reject",
  "cursor", "ack",
]);
const workbenchId = /^[A-Za-z0-9_-]{1,128}$/;
const workbenchDirectReads = new Set([directoryPath, projectsPath, architecturePath]);

export function matchWorkbenchRoute(method, target) {
  if (typeof target !== "string") return;
  const [path, query] = target.split(/\?(.*)/s);
  if (!isWorkbenchPath(path)) return;
  if (method === "GET" && workbenchDirectReads.has(path)) {
    return { area: path.slice(workbenchRoot.length + 1), kind: "direct", proxy: false };
  }
  if (matchBoardRoute(method, target)) {
    return { area: "boards", kind: "direct", proxy: false };
  }
  if (method !== "GET" && query !== undefined) return;
  const [area, item, action, ...extra] = path.slice(workbenchRoot.length + 1).split("/");
  if (extra.length) return;
  if (area === roleCollection && method === "POST" && item === undefined) {
    return { area, kind: "collection", proxy: true };
  }
  if (area === "missions") {
    if (method === "GET" && item === undefined) return { area, kind: "collection", proxy: true };
    if (method === "POST" && workbenchId.test(item ?? "") && workbenchMissionActions.has(action)) {
      return { area, item, action, kind: "action", proxy: true };
    }
    return;
  }
  if (area === "collab") {
    if (item === undefined && (method === "GET" || method === "POST")) {
      return { area, kind: "collection", proxy: true };
    }
    if (!workbenchId.test(item ?? "")) return;
    if (method === "GET" && action === undefined) {
      return { area, item, kind: "item", proxy: true };
    }
    if (method === "GET" && action === "delta") {
      return { area, item, action, kind: "action", proxy: true };
    }
    if (method === "POST" && workbenchCollabPostActions.has(action)) {
      return { area, item, action, kind: "action", proxy: true };
    }
    return;
  }
  if (!workbenchCollectionSet.has(area)) return;
  if (item === undefined && (method === "GET" || method === "POST")) {
    return { area, kind: "collection", proxy: true };
  }
  if (!workbenchId.test(item ?? "")) return;
  if (method === "PATCH" && action === undefined && area !== "batches") {
    return { area, item, kind: "item", proxy: true };
  }
  if (method === "POST" && (
    (area === "ideas" && action === "promote") ||
    (area === "batches" && workbenchBatchActions.has(action))
  )) {
    return { area, item, action, kind: "action", proxy: true };
  }
}

export function requestLimit(method, target) {
  const path = target.split("?", 1)[0];
  if (method === "POST" && target === performanceReportsPath) return performanceReportLimit;
  if ((method === "POST" || method === "PATCH") && matchBoardRoute(method, target)) return modelSettingsMaxRequest;
  if (["answer", "dismiss"].includes(pendingRoute(method, target)?.action)) return answerLimit;
  const action = matchSessionPath(path)?.action;
  if ((method === "PATCH" || method === "POST") && action) return sessionActions.get(action)?.limit ?? maxRequest;
  return method === "PATCH" && !isWorkbenchPath(path) ? modelSettingsMaxRequest : maxRequest;
}

export function classifyMobileTransfer(target) {
  const path = target.split("?", 1)[0];
  if (streamPath.test(path)) return { kind: "stream", profile: null };
  const profile = downloadProfile(target);
  return profile ? { kind: "download", profile } : { kind: "json", profile: null };
}

// Pairing terminates at the relay connector. Forwarded routes continue to the gateway.
export function gatewayPermitted(method, target) {
  if (typeof target === "string" && delegationOperation(method, target)) return true;
  if (method === "POST" && target === collaborationPath) return true;
  if (typeof target === "string" && deviceFilesRoute(method, target)) return true;
  return target !== pairPath && permitted(method, target);
}

// Canonical /m/v1/<kind>/... registration derived directly from gatewayPermitted and classifyMobileTransfer.
export function resolveMobileOperation(method, resource, query = "", trailingQuery = false) {
  const path = "/api/" + resource;
  const target = path + (query || trailingQuery ? "?" + query : "");
  if (!gatewayPermitted(method, target)) return;
  const { kind, profile } = classifyMobileTransfer(target);
  return profile ? { kind, profile, target } : { kind, target };
}

const samePath = paths => "^(?:" + paths.map(escapeRegex).join("|") + ")(?:\\?.*)?$";
const directWirePaths = [
  { pattern: samePath([healthPath, "/api/metrics", clientLogsPath, "/api/attachments", ...extensionRoutes.flatMap(routes => routes.directPaths ?? [])]), kind: "api" },
  { pattern: "^/api/(?:relay|runtime)/", kind: "api" },
  { pattern: "^" + sessionsPath + "/[^/?]+(?:/(?:outline|artifacts|turns/[^/?]+/edit))?(?:\\?.*)?$", kind: "api" },
  { pattern: "^/api/attachments/(?!relay(?:\\?|$)|att-\\d{8}-[a-f0-9-]{36}(?:\\?|$))", kind: "api" },
];
const readWirePaths = [
  { pattern: "/stream(?:\\?.*)?$", kind: "stream" },
  { pattern: "^/api/attachments/att-\\d{8}-[a-f0-9-]{36}(?:\\?.*)?$", kind: "download/attachment" },
  ...[apkPath, deltaPath].map(path => ({ pattern: path.source, kind: "download/package" })),
  { pattern: "^" + sessionsPath + "/[^/?]+/browser/frame$", kind: "download/artifact" },
  ...Object.entries(mediaDownloadProfiles).map(([variant, profile]) => ({
    pattern: mediaRoute.source.replace("(thumb|full|poster|clip|lossless|audio)", variant),
    kind: "download/" + profile,
  })),
  ...Object.entries(mediaDownloadProfiles).map(([variant, profile]) => ({
    pattern: boardMediaRoute.source.replace("(thumb|full|poster|clip|lossless|audio)", variant),
    kind: "download/" + profile,
  })),
];
export const mobileWireRoutes = Object.freeze([
  ...directWirePaths,
  ...readWirePaths.map(route => ({ ...route, method: "GET" })),
]);

export function permitted(method, target) {
  if (typeof target === "string" && groupAction(method, target)) return true;
  if (method === "DELETE") {
    return typeof target === "string" && target.length <= 3000 &&
      /^\/api\/[!#$&'()*+,./0-9:;=?@A-Z_%~-]+$/i.test(target) && !target.includes("#") &&
      Boolean(matchBoardRoute(method, target));
  }
  if (!["GET", "POST", "PATCH"].includes(method)) return false;
  if (typeof target !== "string" || target.length > 3000 || !/^\/api\/[!#$&'()*+,./0-9:;=?@A-Z_%~-]+$/i.test(target)
    || target.includes("#")) return false;
  const path = target.split("?", 1)[0];
  if (extensionRoutes.some(routes => routes.permits(method, target, path))) return true;
  if (target === performanceReportsPath || target === clientLogsPath) return method === "POST";
  if (browserRoute(target)) return method === "GET";
  if (path.startsWith(pendingPath)) return Boolean(pendingRoute(method, target));
  if (isWorkbenchPath(path)) {
    if (path === hubEnablePath || path === hubStatusPath) return path === target &&
      ((method === "POST" && path === hubEnablePath) || (method === "GET" && path === hubStatusPath));
    return Boolean(matchWorkbenchRoute(method, target));
  }
  const platformPermsId = matchPlatformPermissionsPath(path);
  if (platformPermsId) {
    const policy = mobilePlatform(platformPermsId);
    if (!policy?.platformPermissions) return false;
    return (method === "GET" || method === "PATCH") && target === path;
  }
  const launchBridgeId = matchPlatformLaunchBridgePath(path);
  if (launchBridgeId) {
    const policy = mobilePlatform(launchBridgeId);
    return method === "POST" && target === path && Boolean(policy?.browserControls);
  }
  const session = sessionEndpoint(path);
  if (session) {
    const { policy, platform, id, action } = session;
    const rule = sessionActions.get(action);
    const capability = rule?.[method];
    if (!capability || (capability !== true && policy[capability] !== true)) return false;
    if (method !== "GET" && target !== path) return false;

    // Preserve the signed v2 spellings, including case-insensitive archive and observed reads.
    if (action === "model-settings") {
      if (method === "GET") return target === path || target.slice(path.length).toLowerCase() === "?observed=1";
      return plainId.test(id);
    }
    if (action === "permissions" && target !== path) return false;
    if (!policy.dottedIds && !plainId.test(id)) return false;
    const canonicalPrefix = path.startsWith(sessionsPath + "/" + platform.toLowerCase());
    if (capability === "browserControls") return target === path && canonicalPrefix && path.endsWith("/" + action);
    if ((action === "stop" || action === "interrupt") && !canonicalPrefix) return false;
    return method === "GET" || capability === "archive" || path.endsWith("/" + action);
  }
  if (method === "POST") {
    return target === pairPath || target === attachmentUploadPath ||
      target === sessionsPath;
  }
  if (method !== "GET") return false;
  return isAppReleaseRead(target, path) || themeFilePath.test(target) || binaryDownload(target) ||
    rootReads.has(path) || operationRead(path);
}
