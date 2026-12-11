export function retryAfter(value) {
  if (typeof value !== "string") return;
  if (/^\d{1,16}$/.test(value)) return value;
  if (value.length === 29 && new Date(value).toUTCString() === value) return value;
}

const hops = new Set(["relay_edge", "tailscale_edge", "relay_connector", "gateway", "gateway_bff", "apm", "workbench_provider"]);
export function errorHeaders(headers) {
  const hop = headers?.["x-pocket-hop"];
  const code = headers?.["x-pocket-error-code"];
  return { ...(hops.has(hop) ? { "x-pocket-hop": hop } : {}),
    ...(typeof code === "string" && /^[A-Za-z][A-Za-z0-9_-]{0,95}$/.test(code) ? { "x-pocket-error-code": code } : {}) };
}

export function errorEnvelope(status, code, message, { hop = "relay_edge", phase = "request",
  upstreamStatus = null } = {}) {
  return { ok: false, hop, code, error: code, phase, upstreamStatus, retryable: status === 429 || status >= 500, message };
}

export function json(res, status, code, message, options) {
  const error = errorEnvelope(status, code, message, options);
  res.writeHead(status, { "content-type": "application/json; charset=utf-8", "cache-control": "no-store",
    "x-pocket-hop": error.hop, "x-pocket-error-code": error.code });
  res.end(JSON.stringify(error));
}
