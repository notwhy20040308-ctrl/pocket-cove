// Physical transport for the local mobile gateway.
const KiB = 1024;
const MiB = 1024 * KiB;
export const transportVersion = "m-v1";
export const capabilityTarget = "/m/v1/json/_transport/capabilities";
export const wireHeaders = Object.freeze({
  version: "x-pocket-transport-version", device: "x-pocket-device-id",
  ingress: "x-pocket-edge", ingressToken: "x-pocket-ingress-token",
  hop: "x-pocket-hop", code: "x-pocket-error-code",
});
export const limits = Object.freeze({
  targetBytes: 3000, concurrent: 32, streams: 8, perDownloadProfile: 2,
});
const webp = Object.freeze(["image/webp"]);
export const downloadProfiles = Object.freeze({
  thumb: Object.freeze({ maxBytes: 64 * KiB, mime: webp, range: false, hashTag: true }),
  inline: Object.freeze({ maxBytes: 4 * MiB, mime: webp, range: true, hashTag: true }),
  attachment: Object.freeze({ maxBytes: 20 * MiB, mime: null, range: true, hashTag: false }),
  package: Object.freeze({ maxBytes: 200 * MiB, mime: Object.freeze(["application/vnd.android.package-archive", "application/octet-stream"]), range: true, hashTag: true }),
  artifact: Object.freeze({ maxBytes: 32 * MiB, mime: Object.freeze(["image/jpeg","image/png","video/mp4"]), range: true, hashTag: true }),
});
const methods = { json: ["GET", "POST", "PATCH", "DELETE"], stream: ["GET"], download: ["GET"] };
const errors = {
  MOBILE_ROUTE_NOT_FOUND: [404,"route"], APP_KEY_REQUIRED: [401,"auth"],
  TRANSPORT_CLASS_MISMATCH: [400,"route"], RELAY_BODY: [400,"request"],
  BODY_TOO_LARGE: [413,"request"], INGRESS_AUTH_REQUIRED: [403,"auth"], RELAY_BUSY: [429,"admission"],
};
export function wireError(code, hop, message, delivery = "unknown") {
  if (!Object.hasOwn(errors, code) || hop !== "gateway" || !["not_forwarded","unknown"].includes(delivery)) throw new TypeError("Invalid transport error");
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
// A scheduler counts the reservation before consuming a body, releasing it once on every exit path.
export function canAdmit(route, active) {
  const total = active.length;
  if (total >= limits.concurrent) return false;
  const thumbCount = active.filter(r => r.profile === "thumb").length;
  if (route.profile !== "thumb" && total >= limits.concurrent - (limits.perDownloadProfile - thumbCount)) return false;
  if (route.kind === "stream") return active.filter(r => r.kind === "stream").length < limits.streams;
  return !route.profile || active.filter(r => r.profile === route.profile).length < limits.perDownloadProfile;
}
