import { request } from "node:http";
import { createGunzip } from "node:zlib";
import {
  capabilityTarget,
  checkBodyProgress,
  extendCapability,
  limits,
  requestHeaders,
  responsePlan,
  transportVersion,
  wireError,
  wireHeaders,
} from "../contracts/transport-contract.mjs";

const probeLimit = 8192;
const authFields = [
  "authorization",
  "x-pocket-app-key",
  "x-forwarded-for",
  "tailscale-user-login",
  wireHeaders.device,
  wireHeaders.timestamp,
  wireHeaders.signature,
  wireHeaders.nonce,
];
const representationFields = [
  "accept",
  "accept-encoding",
  "content-type",
  "if-none-match",
  "range",
  "if-range",
  "last-event-id",
  "prefer",
];
export function singleRequestHeaders(req, route) {
  const fields = {};
  for (let i = 0; i < req.rawHeaders.length; i += 2) {
    const name = req.rawHeaders[i].toLowerCase();
    if (!authFields.includes(name) && !representationFields.includes(name)) continue;
    const value = req.rawHeaders[i + 1];
    if (Object.hasOwn(fields, name) || value.length > 2048 || /[^\x20-\x7e]/.test(value))
      throw new Error("RELAY_BODY");
    fields[name] = value;
  }
  return {
    ...requestHeaders(req.method, route, fields),
    ...Object.fromEntries(authFields.filter((k) => fields[k] !== undefined).map((k) => [k, fields[k]])),
  };
}
export async function readPayload(req, route) {
  const sizeLimit = route.method === "GET" ? 0 : limits.requestBytes;
  if (Number(req.headers["content-length"] ?? 0) > sizeLimit)
    throw new Error(sizeLimit ? "RELAY_LIMIT" : "RELAY_BODY");
  const parts = [];
  let size = 0;
  for await (const part of req.iterator({ destroyOnReturn: false })) {
    size += part.length;
    if (size > sizeLimit) throw new Error(sizeLimit ? "RELAY_LIMIT" : "RELAY_BODY");
    parts.push(part);
  }
  return Buffer.concat(parts, size);
}
export function writeError(res, error) {
  if (res.destroyed) return;
  if (res.headersSent) {
    res.destroy();
    return;
  }
  res
    .writeHead(error.status, {
      ...error.headers,
      "content-type": "application/json",
      "cache-control": "no-store",
    })
    .end(JSON.stringify(error.body));
}
export function transportFailure(failure, hop, delivery = "unknown") {
  const code = failure?.message ?? "";
  const known = [
    "RELAY_LIMIT",
    "RELAY_BODY",
    "RELAY_RESPONSE_TOO_LARGE",
    "RELAY_TRANSPORT_MISMATCH",
    "LOCAL_GATEWAY_TIMEOUT",
    "RELAY_TUNNEL_TIMEOUT",
    "INGRESS_AUTH_REQUIRED",
    "RELAY_BUSY",
    "RELAY_SIGNATURE",
    "NONCE_STORE_UNAVAILABLE",
  ];
  return wireError(
    known.includes(code) ? code : "LOCAL_GATEWAY_UNAVAILABLE",
    hop,
    known.includes(code) ? code : "Local gateway unavailable",
    delivery,
  );
}
export function ingressHeaders(config, entry, device) {
  const token = config.mobileIngressTokens?.[entry];
  if (typeof token !== "string" || !/^[\w-]{32,128}$/.test(token) || token === config.appKey)
    throw new Error("INGRESS_AUTH_REQUIRED");
  return { [wireHeaders.ingress]: entry, [wireHeaders.ingressToken]: token, [wireHeaders.device]: device };
}
export function localResponse(port, route, fields, credentials, data, signal) {
  const headers = { ...requestHeaders(route.method, route, fields), ...credentials };
  if (route.target === capabilityTarget) headers["accept-encoding"] = "identity";
  if (route.method !== "GET") headers["content-length"] = data.length;
  return new Promise((resolve, reject) => {
    // Keep the signed path bytes verbatim (URL construction also strips a trailing ?).
    const req = request(
      { hostname: "127.0.0.1", port, path: route.target, method: route.method, headers, signal },
      resolve,
    );
    const timer = setTimeout(
      () => req.destroy(new Error("LOCAL_GATEWAY_TIMEOUT")),
      limits.gatewayHeadersMs,
    );
    req.once("response", () => clearTimeout(timer));
    req.once("error", (error) => {
      clearTimeout(timer);
      reject(error);
    });
    req.end(data);
  });
}
export function probeReply(route, hop, status, headers, data) {
  const entry = hop === "tailscale_edge" ? "tailscale" : "relay";
  let body;
  try {
    body = JSON.parse(data.toString("utf8"));
  } catch {}
  const scope = { entry, origin: "http://127.0.0.1", gatewayId: headers[wireHeaders.gateway] };
  let extended;
  try {
    extended = extendCapability(scope, hop, { status, headers, body });
  } catch {}
  if (!extended) throw new Error("RELAY_TRANSPORT_MISMATCH");
  const bytes = Buffer.from(JSON.stringify(extended));
  return {
    bytes,
    headers: {
      [wireHeaders.gateway]: scope.gatewayId,
      [wireHeaders.version]: transportVersion,
      "cache-control": "no-store",
      "content-type": "application/json",
      "content-length": String(bytes.length),
    },
  };
}
export function httpSink(res) {
  return {
    status(code, headers, mode) {
      res.writeHead(code, headers);
      if (mode === "stream" || mode === "download") res.flushHeaders();
    },
    write(bytes) {
      return new Promise((resolve, reject) =>
        res.write(bytes, (error) => (error ? reject(error) : resolve())),
      );
    },
    end() {
      res.end();
    },
  };
}
// Count decoded gzip in zlib's small output chunks, keeping original bytes and validators on the wire.
export async function relayResponse(response, route, fields, hop, sink) {
  const status = response.statusCode;
  let plan;
  try {
    plan = responsePlan(route, status, response.headers, fields);
  } catch (error) {
    throw new Error(
      error.message === "RELAY_RESPONSE_TOO_LARGE" ? error.message : "RELAY_TRANSPORT_MISMATCH",
    );
  }
  const probe = route.target === capabilityTarget && status === 200;
  if (probe && (plan.headers["content-encoding"] ?? "identity") !== "identity")
    throw new Error("RELAY_TRANSPORT_MISMATCH");
  let wire = 0,
    decoded = 0,
    started = false;
  const pieces = [];
  const unzip = plan.headers["content-encoding"] === "gzip" ? createGunzip() : null;
  let gzipFailure;
  if (unzip) {
    unzip.on("data", (bytes) => {
      decoded += bytes.length;
      if (decoded > plan.maxDecodedBytes) unzip.destroy(new Error("RELAY_RESPONSE_TOO_LARGE"));
    });
    unzip.on("error", (error) => {
      gzipFailure = error;
    });
  }
  async function inflate(part) {
    if (!unzip) return;
    if (gzipFailure) throw gzipFailure;
    await new Promise((resolve, reject) => {
      const done = (error) => {
        unzip.off("error", done);
        error ? reject(error) : resolve();
      };
      unzip.once("error", done);
      if (part) unzip.write(part, done);
      else unzip.end(done);
    }).catch((error) => {
      throw new Error(
        error.message === "RELAY_RESPONSE_TOO_LARGE" ? error.message : "RELAY_TRANSPORT_MISMATCH",
      );
    });
    if (gzipFailure) throw gzipFailure;
  }
  async function start() {
    if (!started) {
      await sink.status(status, plan.headers, plan.mode);
      started = true;
    }
  }
  try {
    if (plan.mode === "stream") await start();
    for await (const part of response) {
      const bound = plan.mode === "download" ? limits.downloadChunkBytes : limits.ordinaryChunkBytes;
      for (let i = 0; i < part.length; i += bound) {
        const bytes = part.subarray(i, i + bound);
        wire += bytes.length;
        if (unzip) await inflate(bytes);
        else decoded = wire;
        checkBodyProgress(plan, wire, decoded);
        if (probe) {
          if (wire > probeLimit) throw new Error("RELAY_RESPONSE_TOO_LARGE");
          pieces.push(bytes);
        } else {
          await start();
          await sink.write(bytes, plan.mode);
        }
      }
    }
    await inflate(null);
    checkBodyProgress(plan, wire, decoded, true);
    if (probe) {
      const reply = probeReply(route, hop, status, response.headers, Buffer.concat(pieces));
      await sink.status(status, reply.headers, "json");
      await sink.write(reply.bytes, "json");
    } else await start();
    await sink.end();
  } finally {
    unzip?.destroy();
    response.destroy();
  }
}
