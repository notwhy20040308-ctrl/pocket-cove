// The physical transport shared by all ingress implementations. Business registration lives at the gateway.
import { createHash, createPublicKey, timingSafeEqual, verify } from "node:crypto";
import { isIP } from "node:net";
import { readFileSync } from "node:fs";

const KiB = 1024;
const MiB = 1024 * KiB;
// Only explicit, chunked file delivery opts into the larger budget.
export const fileTransferLimits = Object.freeze({
  maxFileBytes: 64 * MiB, regularBytes: 20 * MiB, chunkBytes: 64 * KiB,
});
export function peerFileLimit(health) {
  const limit = health?.fileTransfer?.maxFileBytes;
  return Number.isSafeInteger(limit) && limit >= fileTransferLimits.regularBytes
    ? Math.min(limit, fileTransferLimits.maxFileBytes) : fileTransferLimits.regularBytes;
}
export const transportVersion = "m-v1";
export const signatureVersion = "AP-SIG-V2";
export const capabilityTarget = "/m/v1/json/_transport/capabilities";
export const wireHeaders = Object.freeze({
  version: "x-pocket-transport-version", gateway: "x-pocket-gateway-id", device: "x-pocket-device-id",
  timestamp: "x-pocket-timestamp", nonce: "x-pocket-nonce", signature: "x-pocket-sig",
  ingress: "x-pocket-edge", ingressToken: "x-pocket-ingress-token", appKey: "x-pocket-app-key",
  hop: "x-pocket-hop", code: "x-pocket-error-code",
});
export const limits = Object.freeze({
  targetBytes: 3000, requestFrameHeadersBytes: 8192, frameBytes: 256 * KiB, requestBytes: 128 * KiB,
  jsonDecodedBytes: 6 * MiB, gzipWireBytes: 6 * MiB + 64 * KiB, ordinaryChunkBytes: 32 * KiB,
  downloadChunkBytes: 128 * KiB, responseQueueBytes: 256 * KiB, socketQueueBytes: MiB,
  concurrent: 32, streams: 8, perDownloadProfile: 2, skewSeconds: 90,
  gatewayHeadersMs: 13000, jsonDeadlineMs: 17000, streamHeadersMs: 20000, streamIdleMs: 45000, downloadIdleMs: 40000,
});
const webp = Object.freeze(["image/webp"]);
export const downloadProfiles = Object.freeze({
  thumb: Object.freeze({ maxBytes: 64 * KiB, mime: webp, range: false, hashTag: true }),
  inline: Object.freeze({ maxBytes: 4 * MiB, mime: webp, range: true, hashTag: true }),
  attachment: Object.freeze({ maxBytes: fileTransferLimits.maxFileBytes, mime: null, range: true, hashTag: false }),
  package: Object.freeze({ maxBytes: 200 * MiB, mime: Object.freeze(["application/vnd.android.package-archive", "application/octet-stream"]), range: true, hashTag: true }),
  artifact: Object.freeze({ maxBytes: 32 * MiB, mime: Object.freeze(["image/jpeg","image/png","video/mp4"]), range: true, hashTag: true }),
});
const methods = { json: ["GET", "POST", "PATCH", "DELETE"], stream: ["GET"], download: ["GET"] };
const errors = {
  RELAY_ROUTE: [404,"route"], PRIVATE_ROUTE: [404,"route"], MOBILE_ROUTE_NOT_FOUND: [404,"route"],
  RELAY_AUTH: [401,"auth"], TAILNET_PHONE_REQUIRED: [403,"auth"], APP_KEY_REQUIRED: [401,"auth"],
  LOCAL_GATEWAY_UNAVAILABLE: [502,"gateway_fetch"], LOCAL_GATEWAY_TIMEOUT: [504,"gateway_fetch"],
  TRANSPORT_CLASS_MISMATCH: [400,"route"], RELAY_BODY: [400,"request"], RELAY_LIMIT: [413,"request"],
  BODY_TOO_LARGE: [413,"request"], RELAY_SIGNATURE: [401,"verify_device"], RELAY_REPLAY: [401,"verify_device"],
  DEVICE_AUTH_REQUIRED: [403,"auth"], INGRESS_AUTH_REQUIRED: [403,"auth"],
  NONCE_STORE_UNAVAILABLE: [503,"verify_device"], RELAY_BUSY: [429,"admission"],
  RELAY_TRANSPORT_MISMATCH: [502,"response"], RELAY_RESPONSE_TOO_LARGE: [502,"response"],
  NODE_OFFLINE: [503,"node_lookup"], RELAY_DISCONNECTED: [503,"ws_closed"], RELAY_TUNNEL_TIMEOUT: [504,"tunnel_timeout"],
};
const hops = ["gateway","gateway_bff","apm","tailscale_edge","relay_connector","relay_edge"];
export function wireError(code, hop, message, delivery = "unknown") {
  if (!Object.hasOwn(errors, code) || !hops.includes(hop) || !["not_forwarded","unknown"].includes(delivery)) throw new TypeError("Invalid transport error");
  const [status, phase] = errors[code];
  return { status, headers: { [wireHeaders.hop]: hop, [wireHeaders.code]: code }, body: {
    ok: false, code, error: code, hop, phase, upstreamStatus: null, retryable: status === 429 || status >= 500, delivery, message,
  } };
}
const malformed = /[\x00-\x1f\x7f-\x9f]/u;
// Check octets before URL parsing, dot removal, query sorting or application/x-www-form-urlencoded decoding.
export function parseTransportTarget(method, target) {
  if (typeof target !== "string" || target.length > limits.targetBytes || !/^[\x21-\x7e]+$/.test(target)) return null;
  const cut = target.indexOf("?");
  const path = cut < 0 ? target : target.slice(0, cut);
  const query = cut < 0 ? "" : target.slice(cut + 1);
  const match = /^\/m\/v1\/(json|stream|download)\/(.+)$/.exec(path);
  if (!match || !methods[match[1]].includes(method)) return null;
  const kind = match[1], segments = match[2].split("/");
  const profile = kind === "download" ? segments.shift() : null;
  if (kind === "download" && !Object.hasOwn(downloadProfiles, profile)) return null;
  const resource = segments.join("/");
  try {
    for (const segment of segments) {
      if (!/^[A-Za-z0-9._~!$&'()*+,;=:@%-]+$/.test(segment) || segment === "." || segment === ".." || /%2e/i.test(segment)) return null;
      const decoded = decodeURIComponent(segment);
      if (/[%/\\?#]/.test(decoded) || malformed.test(decoded)) return null;
    }
    if (!resource || !/^[A-Za-z0-9._~!$&'()*+,;=:@%/?-]*$/.test(query) || malformed.test(decodeURIComponent(query))) return null;
  } catch { return null; }
  if (kind === "json" && resource.split("/")[0] === "_transport" && (method !== "GET" || target !== capabilityTarget)) return null;
  return { method, kind, profile, resource, query, target };
}

// lookup is supplied by the gateway's mobile-only registry. No raw path rewrite or default handler.
export function resolveMobileTarget(method, target, lookup) {
  const route = parseTransportTarget(method,target);
  if (!route) return wireError("MOBILE_ROUTE_NOT_FOUND","gateway","Unknown mobile target","not_forwarded");
  if (target === capabilityTarget) return { route, probe: true };
  const registered = lookup(method,route.resource,route.query);
  if (!registered) return wireError("MOBILE_ROUTE_NOT_FOUND","gateway","Unknown mobile resource","not_forwarded");
  if (registered.kind !== route.kind || (registered.profile ?? null) !== route.profile)
    return wireError("TRANSPORT_CLASS_MISMATCH","gateway","Incorrect transport class or profile","not_forwarded");
  return { route, registered };
}

// Header values are single fields, printable ASCII, with only surrounding SP removed.
// Both signing peers sign missing fields as empty lines in this exact order.
export const signedHeaders = Object.freeze(["if-none-match", "range", "if-range", "last-event-id", "prefer"]);
const requestFields = {
  json: ["accept","accept-encoding","if-none-match","content-type","prefer"],
  stream: ["accept","accept-encoding","last-event-id"],
  download: ["accept","accept-encoding","range","if-range","if-none-match"],
};

function cleanHeaders(input, allowed) {
  const result = {};
  for (const [key,value] of Object.entries(input)) {
    const name = key.toLowerCase();
    if (!allowed.includes(name)) continue;
    if (Object.hasOwn(result,name) || typeof value !== "string" || /[^\x20-\x7e]/.test(value) || value.length > 2048)
      throw new TypeError("Invalid or repeated header: " + name);
    result[name] = value.trim();
  }
  return result;
}

export function requestHeaders(method, route, input = {}) {
  const allowed = requestFields[route.kind].filter(name => (method !== "GET" || name !== "content-type") &&
    (method === "GET" || name !== "if-none-match"));
  const headers = cleanHeaders(input, allowed);
  if (route.kind !== "json") headers["accept-encoding"] = "identity";
  if (method !== "GET") {
    if (headers["content-type"] && !/^application\/json(?:\s*;\s*charset=utf-8)?$/i.test(headers["content-type"]))
      throw new TypeError("Expected application/json");
    headers["content-type"] = "application/json; charset=utf-8";
  }
  return headers;
}
export function signatureInputV2({ device, node, timestamp, nonce, method, target, headers = {}, body }) {
  const route = parseTransportTarget(method,target);
  if (!route || typeof device !== "string" || !/^[0-9a-f]{32}$/.test(device) ||
      typeof node !== "string" || !/^[A-Za-z0-9_-]{43}$/.test(node) ||
      typeof nonce !== "string" || !/^[A-Za-z0-9_-]{16,64}$/.test(nonce) ||
      typeof timestamp !== "string" || !/^\d{10}$/.test(timestamp)) throw new TypeError("Invalid V2 signature fields");
  if (!(body instanceof Uint8Array) || body.byteLength > limits.requestBytes || (method === "GET" && body.byteLength))
    throw new TypeError("Invalid body bytes");
  const fields = requestHeaders(method,route,headers);
  return [signatureVersion,device,node,route.kind,method,target,timestamp,nonce,
    ...signedHeaders.map(name => fields[name] ?? ""),createHash("sha256").update(body).digest("hex")].join("\n");
}

// Called after signature + paired-device authorization. Inclusive acceptance endpoints require the extra second.
export function nonceClaim({ device, node, timestamp, nonce }, nowSeconds) {
  if (!Number.isSafeInteger(nowSeconds) || !/^\d{10}$/.test(timestamp) ||
      Math.abs(Number(timestamp) - nowSeconds) > limits.skewSeconds) throw new RangeError("RELAY_SIGNATURE");
  return { node, device, nonce, expiresExclusive: Number(timestamp) + limits.skewSeconds + 1 };
}

export const ingressChains = Object.freeze({
  lan: Object.freeze(["gateway"]), tailscale: Object.freeze(["gateway","tailscale_edge"]),
  relay: Object.freeze(["gateway","relay_connector","relay_edge"]),
});
export function capabilityCacheKey({ entry, origin, gatewayId }) {
  if (!Object.hasOwn(ingressChains,entry) || typeof gatewayId !== "string" || !/^[\w.-]{1,128}$/.test(gatewayId)) throw new TypeError("Invalid capability scope");
  const url = new URL(origin);
  if (!["http:", "https:"].includes(url.protocol) || url.origin !== origin) throw new TypeError("Expected canonical origin");
  return JSON.stringify([entry,origin,gatewayId]);
}
// The gateway selects entry from its authenticated local context. Each proxy adds only its own hop.
export function gatewayCapability(scope) {
  capabilityCacheKey(scope);
  return { version:transportVersion, gatewayId:scope.gatewayId, entry:scope.entry, hops:["gateway"] };
}
export function extendCapability(scope, hop, response) {
  capabilityCacheKey(scope);
  const chain = ingressChains[scope.entry];
  const index = chain.indexOf(hop);
  if (index < 1 || !matchesProbe(scope, response, chain.slice(0,index))) return null;
  return { ...gatewayCapability(scope), hops:chain.slice(0,index+1),
    ...(Array.isArray(response.body.routes) && { routes: response.body.routes }) };
}

function matchesProbe(scope, { status, headers, body }, chain) {
  return status === 200 && headers?.[wireHeaders.version] === transportVersion &&
    headers[wireHeaders.gateway] === scope.gatewayId && body?.gatewayId === scope.gatewayId &&
    body.version === transportVersion && body.entry === scope.entry && Array.isArray(body.hops) &&
    chain.length === body.hops.length && chain.every((hop,i) => hop === body.hops[i]);
}

// Called only on the authenticated probe response from the selected origin.
export function acceptsCapability(scope, { status, headers, body }) {
  try { capabilityCacheKey(scope); } catch { return false; }
  return matchesProbe(scope,{status,headers,body},ingressChains[scope.entry]);
}

export function trustedIngress({ remoteAddress, expectedToken, suppliedToken, entry, deviceId }) {
  if (typeof remoteAddress !== "string" || !isIP(remoteAddress)) return false;
  const addr = remoteAddress.toLowerCase().replace(/^::ffff:/,"");
  if (!(addr === "::1" || (isIP(addr) === 4 && addr.startsWith("127."))) || !["relay","tailscale"].includes(entry) ||
      typeof expectedToken !== "string" || !/^[\w-]{32,128}$/.test(expectedToken) ||
      typeof suppliedToken !== "string" || !/^[\w-]{32,128}$/.test(suppliedToken) ||
      typeof deviceId !== "string" || !/^[\w.-]{1,128}$/.test(deviceId)) return false;
  const expected = Buffer.from(expectedToken), supplied = Buffer.from(suppliedToken);
  return expected.length === supplied.length && timingSafeEqual(expected,supplied);
}

export function responseFailure(committed, code, hop) {
  if (!["RELAY_TRANSPORT_MISMATCH","RELAY_RESPONSE_TOO_LARGE"].includes(code)) throw new TypeError("Invalid response failure");
  return { cancelUpstream: true, action: committed ? "abort" : "reply", ...(committed ? {} : { error: wireError(code,hop,code) }) };
}

export function fallbackAction(method, { capabilityMissing, authenticatedNotForwarded = false, retryable = false }) {
  if (capabilityMissing && (method === "GET" || authenticatedNotForwarded)) return "legacy";
  if (method === "GET") return retryable ? "retry_read" : "report_error";
  return authenticatedNotForwarded ? "report_error" : "query_receipt";
}

// A scheduler counts the reservation before consuming a body, releasing it once on every exit path.
export function canAdmit(route, active) {
  const total = active.length;
  if (total >= limits.concurrent) return false;
  const thumbCount = active.filter(r => r.profile === "thumb").length;
  if (route.profile !== "thumb" && total >= limits.concurrent - (limits.perDownloadProfile - thumbCount)) return false;
  if (route.kind === "stream") return active.filter(r => r.kind === "stream").length < limits.streams;
  return !route.profile || active.filter(r => r.profile === route.profile).length < limits.perDownloadProfile;
}

// Choose one writable ACK-sized chunk, then rotate. A download waiting on its ACK is not ready.
const downloadOrder = Object.keys(downloadProfiles);
export function nextDownloadProfile(ready, previous) {
  const start = downloadOrder.indexOf(previous) + 1;
  for (let n=0; n<downloadOrder.length; n++) {
    const name = downloadOrder[(start+n) % downloadOrder.length];
    if (ready.has(name)) return name;
  }
  return null;
}

const responseFields = ["content-type","content-length","content-encoding","content-range","content-disposition","accept-ranges",
  "etag","cache-control","vary","retry-after",wireHeaders.gateway,wireHeaders.hop,wireHeaders.code];
const hashTag = /^"[a-f0-9]{64}"$/;
function mismatch() { throw new RangeError("RELAY_TRANSPORT_MISMATCH"); }
function tooLarge() { throw new RangeError("RELAY_RESPONSE_TOO_LARGE"); }
function size(value) {
  if (typeof value !== "string" || !/^\d+$/.test(value) || !Number.isSafeInteger(Number(value))) mismatch();
  return Number(value);
}

// Validates upstream metadata before committing status. Counts and hashes apply to original entity bytes.
export function responsePlan(route, status, input = {}, request = {}) {
  const h = cleanHeaders(input,responseFields);
  const profile = downloadProfiles[route.profile];
  const length = h["content-length"] === undefined ? null : size(h["content-length"]);
  const mime = (h["content-type"] ?? "").split(";")[0].trim().toLowerCase();
  const encoding = (h["content-encoding"] ?? "identity").toLowerCase();
  const isImage = route.profile === "thumb" || route.profile === "inline";
  const hashRequired = profile?.hashTag === true;
  if (!Number.isInteger(status) || status < 200 || status > 599 || (status >= 300 && status < 400 && status !== 304)) mismatch();
  h["x-content-type-options"] = "nosniff";
  if (route.profile === "attachment") h["content-security-policy"] = "default-src 'none'; sandbox";
  if (status < 400 && isImage && !/^private, max-age=(?:[0-9]|[1-9]\d{1,2}), immutable$/.test(h["cache-control"] ?? "")) mismatch();
  if (status < 400 && isImage && Number(h["cache-control"].match(/\d+/)[0]) > 900) mismatch();
  if (status < 400 && hashRequired && !hashTag.test(h.etag ?? "")) mismatch();
  // Only private caching directives from the gateway may cross the pairing boundary.
  if (!/^private(?:,\s*(?:no-cache|no-store|max-age=\d+|immutable))*$/i.test(h["cache-control"] ?? "")) h["cache-control"] = "no-store";
  let mode, maxWireBytes, expectedBytes = length;
  if (route.kind === "download" && status === 416) {
    const range = /^bytes \*\/(\d+)$/.exec(h["content-range"] ?? "");
    if (!range || size(range[1]) > profile.maxBytes) mismatch();
  }
  if (status === 304) {
    if (route.kind === "stream" || route.method !== "GET") mismatch();
    mode = "empty"; expectedBytes = maxWireBytes = 0;
    delete h["content-length"]; delete h["content-encoding"];
  } else if (profile && status === 416 && mime !== "application/json" && (length === null || length === 0)) {
    mode = "empty"; expectedBytes = maxWireBytes = 0;
  } else if (route.kind === "json" || status >= 400) {
    if (status < 400 && ![200,201,202].includes(status)) mismatch();
    if (mime !== "application/json" || !["identity","gzip"].includes(encoding)) mismatch();
    mode = "json"; maxWireBytes = encoding === "gzip" ? limits.gzipWireBytes : limits.jsonDecodedBytes;
  } else if (route.kind === "stream") {
    if (status !== 200 || mime !== "text/event-stream" || encoding !== "identity") mismatch();
    mode = "stream"; maxWireBytes = Infinity;
    h["cache-control"] = "no-store"; h["x-accel-buffering"] = "no";
  } else {
    if (![200,206].includes(status) || encoding !== "identity" || length === null || length < 1) mismatch();
    if (profile.mime ? !profile.mime.includes(mime) : !/^[a-z0-9.+-]+\/[a-z0-9.+-]+$/.test(mime)) mismatch();
    if (length > profile.maxBytes) tooLarge();
    if (status === 206) {
      const range = /^bytes (\d+)-(\d+)\/(\d+)$/.exec(h["content-range"] ?? "");
      if (!profile.range || !range) mismatch();
      const [start,end,total] = range.slice(1).map(size);
      if (end >= total || end - start + 1 !== length || total > profile.maxBytes) mismatch();
      const original = requestHeaders("GET",route,request);
      const requested = /^bytes=(\d*)-(\d*)$/.exec(original.range ?? "");
      if (!requested || (!requested[1] && !requested[2])) mismatch();
      const first = requested[1] ? size(requested[1]) : Math.max(0,total - size(requested[2]));
      const last = requested[1] && requested[2] ? Math.min(size(requested[2]),total - 1) : total - 1;
      if (start !== first || end !== last || (original["if-range"] && original["if-range"] !== h.etag)) mismatch();
    } else if (h["content-range"]) mismatch();
    mode = "download"; maxWireBytes = profile.maxBytes;
  }
  if (expectedBytes !== null && expectedBytes > maxWireBytes) tooLarge();
  return { mode, headers: h, expectedBytes, maxWireBytes, maxDecodedBytes: mode === "json" ? limits.jsonDecodedBytes : maxWireBytes };
}

export function checkBodyProgress(plan, wireBytes, decodedBytes, ended = false) {
  if (![wireBytes,decodedBytes].every(n => Number.isSafeInteger(n) && n >= 0)) mismatch();
  if (wireBytes > plan.maxWireBytes || decodedBytes > plan.maxDecodedBytes) tooLarge();
  if (plan.expectedBytes !== null && (wireBytes > plan.expectedBytes || (ended && wireBytes !== plan.expectedBytes))) mismatch();
}

// All checks are made before enqueue. Download acknowledgement follows the completed downstream write.
export function checkResponseChunk(mode, bytes, queuedBytes, awaitingAck = false) {
  if (!Number.isSafeInteger(bytes) || bytes < 1 || !Number.isSafeInteger(queuedBytes) || queuedBytes < 0) mismatch();
  if (mode === "download") {
    if (awaitingAck || bytes > limits.downloadChunkBytes) mismatch();
  } else if (!["json","stream"].includes(mode) || bytes > limits.ordinaryChunkBytes) mismatch();
  if (queuedBytes + bytes > limits.responseQueueBytes) tooLarge();
}
export function encodedFrameBytes(frame) { return Buffer.byteLength(JSON.stringify(frame), "utf8"); }

// The request frame uses the existing WebSocket JSON envelope. Recheck the physical bound on both hops.
export function requestFrame({ id, method, target, headers: input, body }) {
  const route = parseTransportTarget(method,target);
  if (!route || typeof id !== "string" || !/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(id)) throw new TypeError("Invalid request frame");
  if (!(body instanceof Uint8Array) || body.byteLength > limits.requestBytes || (method === "GET" && body.byteLength))
    throw new RangeError("RELAY_LIMIT");
  const auth = cleanHeaders(input,[wireHeaders.device,wireHeaders.nonce,wireHeaders.signature,wireHeaders.timestamp]);
  const headers = { ...auth, ...requestHeaders(method,route,input) };
  if (encodedFrameBytes(headers) > limits.requestFrameHeadersBytes) throw new RangeError("RELAY_LIMIT");
  const frame = { id, type:"request", method, target, headers, body:Buffer.from(body).toString("base64") };
  if (encodedFrameBytes(frame) > limits.frameBytes) throw new RangeError("RELAY_LIMIT");
  return frame;
}

// The caller supplies a trusted enrollment and its persistent, atomic claim function.
// reserve returns true on insert, false on uniqueness conflict, and throws on storage failure.
export async function authorizeRelayAttempt(attempt, { pairing, nowSeconds, reserve }) {
  const reject = code => wireError(code,"relay_connector",code,"not_forwarded");
  if (!pairing || pairing.device !== attempt.device || pairing.node !== attempt.node) return reject("DEVICE_AUTH_REQUIRED");
  let claim;
  try {
    const keyBytes = Buffer.from(pairing.publicKeySpki,"base64url");
    const key = createPublicKey({ key:keyBytes, format:"der", type:"spki" });
    if (key.asymmetricKeyType !== "ec" || key.asymmetricKeyDetails?.namedCurve !== "prime256v1" ||
        createHash("sha256").update(keyBytes).digest("hex").slice(0,32) !== pairing.device) return reject("DEVICE_AUTH_REQUIRED");
    claim = nonceClaim(attempt,nowSeconds);
    const signature = Buffer.from(attempt.signature,"base64url");
    if (signature.toString("base64url") !== attempt.signature ||
        !verify("sha256",Buffer.from(signatureInputV2(attempt),"utf8"),key,signature)) return reject("RELAY_SIGNATURE");
  } catch { return reject("RELAY_SIGNATURE"); }
  try {
    const inserted = await reserve(claim);
    if (inserted === true) return { device:pairing.device, node:pairing.node };
    if (inserted === false) return reject("RELAY_REPLAY");
  } catch { /* Unknown persistence outcome: do not dispatch. */ }
  return reject("NONCE_STORE_UNAVAILABLE");
}

// Fingerprint the deployed contract (including parser and signature grammar) with stable checkout line endings.
export const transportContractSha256 = createHash("sha256")
  .update(readFileSync(new URL(import.meta.url), "utf8").replaceAll("\r\n", "\n"), "utf8").digest("hex");
