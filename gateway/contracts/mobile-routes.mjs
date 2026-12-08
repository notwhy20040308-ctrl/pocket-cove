import {hubEnablePath, hubStatusPath} from "./workbench-hub.mjs";

export const mobileRoutesRevision = "mobile-v2.4";
export const themeFilePath = /^\/api\/app\/themes\/([a-f0-9]{64})\.json(?:\?channel=dev)?$/;
export const performanceReportsPath = "/api/app/performance/reports";
export const performanceReportLimit = 96 * 1024;
export const clientLogsPath = "/api/diagnostics/client-logs";
export const clientLogsMaxBytes = 1024 * 1024;
export const pairPath = "/api/relay/pair";
export const maxRequest = 128 * 1024;
export const modelSettingsMaxRequest = 4096;
export const apkPath = /^\/api\/app\/updates\/[1-9]\d{0,9}\/apk(?:\?channel=dev)?$/;
export const deltaPath = /^\/api\/app\/updates\/[1-9]\d{0,9}\/delta\/[a-f0-9]{64}(?:\?channel=dev)?$/;
// Stable keeps its original URLs. Dev uses the same authenticated resources with a signed selector.
export function releaseChannel(params) {
  const values = params.getAll("channel");
  if (!values.length) return "stable";
  return values.length === 1 && values[0] === "dev" ? "dev" : undefined;
}

export const attachmentUploadPath = "/api/attachments/relay";
export const attachmentDownload = (target) => /^\/api\/attachments\/att-\d{8}-[a-f0-9-]{36}(?:\?thumb=1)?$/.test(target);
const mediaRoute = /^\/api\/agents\/sessions\/((?:codex|antigravity)(?::|%3[Aa])[a-zA-Z0-9_-]{1,128})\/media\/([A-Za-z0-9_-]{22})\/(thumb|full)$/;
export function mediaDownload(target) {
  const match = mediaRoute.exec(target);
  if (match) return { key: decodeURIComponent(match[1]), id: match[2], variant: match[3] };
}
export const binaryDownload = (target) => apkPath.test(target) || deltaPath.test(target) || attachmentDownload(target) || Boolean(mediaDownload(target));
export const apkHeaders = ["content-type","content-length","content-range","accept-ranges","etag","content-disposition"];
export const gatewayIdHeader = "x-pocket-gateway-id";
export const responseHeaders = Object.freeze([
  ...apkHeaders, "cache-control", "x-pocket-hop", "x-pocket-error-code", gatewayIdHeader,
]);

export const healthPath = "/api/health";
export const directoryPath = "/api/workbench/directory";
export const sessionsPath = "/api/agents/sessions";
export const workspacesPath = "/api/agents/workspaces";
export const timelinePath = "/api/timeline";
export const missionsPath = "/api/workbench/missions";
export const projectsPath = "/api/workbench/projects";
export const pendingPath = "/api/pending-interactions";
export const answerLimit = 16 * 1024;
const pendingId = "pi_[A-Za-z0-9_-]{1,128}";
const interactionRoute = new RegExp("^" + pendingPath + "/(" + pendingId + ")(/answer)?$");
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
  if (match && method === (match[2] ? "POST" : "GET")) return { action: match[2] ? "answer" : "detail", id: match[1] };
}

const sessionRoute = new RegExp("^" + sessionsPath + "/([^/]+)(?:/(messages/search|slash-commands/execute|[a-z-]+))?$", "i");
const signedSessionKey = /^([a-z0-9-]+)(?::|%3a)([a-z0-9_.-]{1,128})$/i;
const plainId = /^[a-z0-9_-]{1,128}$/i;
const desktop = { archive: true, modelWrite: true, slashExecute: true };
const platformRoutes = new Map([
  ["codex", { ...desktop, permissionSettings: true }],
  ["antigravity", { ...desktop, permissionSettings: true, platformPermissions: true }],
  ["aistudio", { studioControls: true, dottedIds: true }],
]);
const platformPermissionsPath = /^\/api\/agents\/([a-z0-9-]+)\/permissions$/i;

// Methods, platform capabilities and byte limits for each mobile session action.
// A missing capability means any registered platform may receive the request.
const smallCommandLimit = modelSettingsMaxRequest;
const sessionActions = new Map(Object.entries({
  messages: { GET: true, POST: true },
  "messages/search": { GET: true },
  "slash-commands": { GET: true },
  "slash-commands/execute": { POST: "slashExecute", limit: smallCommandLimit },
  pin: { GET: true, PATCH: true, limit: smallCommandLimit },
  project: { PATCH: true, limit: smallCommandLimit },
  operations: { GET: true },
  stream: { GET: true },
  status: { GET: true },
  context: { GET: true },
  telemetry: { GET: true },
  steer: { POST: true },
  stop: { POST: true, limit: smallCommandLimit },
  interrupt: { POST: true, limit: smallCommandLimit },
  archive: { POST: "archive", limit: smallCommandLimit },
  unarchive: { POST: "archive", limit: smallCommandLimit },
  "model-settings": { GET: true, PATCH: "modelWrite", limit: modelSettingsMaxRequest },
  permissions: { GET: "permissionSettings", PATCH: "permissionSettings", limit: smallCommandLimit },
  "studio-config": { GET: "studioControls", PATCH: "studioControls" },
  "turn-actions": { GET: true, POST: true },
  "turn-action": { POST: "studioControls" },
}));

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
  const policy = platformRoutes.get(key[1].toLowerCase());
  if (policy) return { policy, platform: key[1], id: key[2], action: route.action };
}

export const streamPath = { test: path => path === pendingPath + "/stream" || sessionEndpoint(path)?.action === "stream" };
const operationPath = /^\/api\/operations\/([^/]+)$/;
function operationRead(path) {
  const segment = operationPath.exec(path)?.[1];
  if (!segment) return false;
  let value;
  try { value = decodeURIComponent(segment); }
  catch { return false; }
  // Match the legacy and RuntimeBus operation keys without rewriting the signed target.
  return /^[A-Za-z0-9_-]{1,128}$/.test(value) || /^[A-Za-z0-9._:-]{8,128}$/.test(value);
}
const rootReads = new Set([
  healthPath, sessionsPath, workspacesPath, timelinePath,
]);
export const isWorkbenchPath = target => target.startsWith("/api/workbench/");
const workbenchCollections = /^\/api\/workbench\/(?:issues|ideas|batches)$/;
const workbenchPatch = /^\/api\/workbench\/(?:issues|ideas)\/[A-Za-z0-9_-]{1,128}$/;
const workbenchAction = /^\/api\/workbench\/(?:ideas\/[A-Za-z0-9_-]{1,128}\/promote|batches\/[A-Za-z0-9_-]{1,128}\/(?:issues|l1|freeze|verify|release)|missions\/[A-Za-z0-9_-]{1,128}\/(?:settle|halt))$/;
export function requestLimit(method, target) {
  const path = target.split("?", 1)[0];
  if (method === "POST" && target === performanceReportsPath) return performanceReportLimit;
  if (["answer", "dismiss"].includes(pendingRoute(method, target)?.action)) return answerLimit;
  const action = matchSessionPath(path)?.action;
  if ((method === "PATCH" || method === "POST") && action) return sessionActions.get(action)?.limit ?? maxRequest;
  return method === "PATCH" && !isWorkbenchPath(path) ? modelSettingsMaxRequest : maxRequest;
}

// Pairing terminates at the relay connector. Forwarded routes continue to the gateway.
export function gatewayPermitted(method, target) {
  return target !== pairPath && permitted(method, target);
}

export function permitted(method, target) {
  if (!["GET", "POST", "PATCH"].includes(method)) return false;
  if (typeof target !== "string" || target.length > 3000 || !/^\/api\/[!#$&'()*+,./0-9:;=?@A-Z_%~-]+$/i.test(target)
    || target.includes("#")) return false;
  const path = target.split("?", 1)[0];
  if (target === performanceReportsPath || target === clientLogsPath) return method === "POST";
  if (path.startsWith(pendingPath)) return Boolean(pendingRoute(method, target));
  if (isWorkbenchPath(path)) {
    if (path === hubEnablePath || path === hubStatusPath) return path === target &&
      ((method === "POST" && path === hubEnablePath) || (method === "GET" && path === hubStatusPath));
    if (method === "GET") return workbenchCollections.test(path) ||
      path === directoryPath || path === projectsPath || path === missionsPath || path === "/api/workbench/architecture";
    if (path !== target) return false;
    return method === "POST" ? workbenchCollections.test(path) || workbenchAction.test(path)
      : method === "PATCH" && workbenchPatch.test(path);
  }
  const platformPerms = platformPermissionsPath.exec(path);
  if (platformPerms) {
    const policy = platformRoutes.get(platformPerms[1].toLowerCase());
    if (!policy?.platformPermissions) return false;
    if (method !== "GET" && method !== "PATCH") return false;
    return target === path && path === "/api/agents/" + platformPerms[1].toLowerCase() + "/permissions";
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
    if (capability === "studioControls") return target === path && canonicalPrefix && path.endsWith("/" + action);
    if ((action === "stop" || action === "interrupt") && !canonicalPrefix) return false;
    return method === "GET" || capability === "archive" || path.endsWith("/" + action);
  }
  if (method === "POST") {
    return target === pairPath || target === attachmentUploadPath ||
      target === sessionsPath;
  }
  if (method !== "GET") return false;
  return /^\/api\/app\/(?:updates\/current|ui-config|v3\/catalog)(?:\?channel=dev)?$/.test(target) || themeFilePath.test(target) || binaryDownload(target) ||
    rootReads.has(path) || operationRead(path);
}
