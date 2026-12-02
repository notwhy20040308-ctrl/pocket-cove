import { randomBytes } from "node:crypto";
import { HttpError, sameSecret } from "../../shared/common.mjs";
import { isLoopback } from "../request.mjs";

export const SETUP_CSP = [
  "default-src 'none'",
  "script-src 'unsafe-inline'",
  "style-src 'unsafe-inline'",
  "img-src 'self' data:",
  "connect-src 'self'",
  "base-uri 'none'",
  "form-action 'self'",
  "frame-ancestors 'none'",
].join("; ");

const LOCAL_HOST_RE = /^(127\.0\.0\.1|localhost|\[::1\])(?::(\d{1,5}))?$/i;
const LOCAL_ORIGIN_RE = /^http:\/\/(127\.0\.0\.1|localhost|\[::1\])(?::(\d{1,5}))?$/i;

export function isSetupRoutePath(pathname) {
  return (
    pathname === "/setup" ||
    pathname.startsWith("/setup/") ||
    pathname.startsWith("/__agent_pocket/setup/")
  );
}

export function applySetupSecurityHeaders(res) {
  if (typeof res.setHeader === "function") {
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("X-Frame-Options", "DENY");
    res.setHeader("Referrer-Policy", "no-referrer");
    res.setHeader("Content-Security-Policy", SETUP_CSP);
  }
  if (typeof res.removeHeader === "function") {
    res.removeHeader("Access-Control-Allow-Origin");
  }
}

export function resolveSetupToken(configured) {
  if (typeof configured === "string" && configured.trim().length >= 32) {
    return configured.trim();
  }
  return randomBytes(32).toString("hex");
}

export function resolveExpectedPort(req, config) {
  const localPort = req.socket?.localPort;
  if (Number.isInteger(localPort) && localPort > 0) return localPort;
  if (Number.isInteger(config?.port) && config.port > 0) return config.port;
  return null;
}

function isValidPortString(raw) {
  if (!raw || (raw.length > 1 && raw.startsWith("0"))) return false;
  const n = Number(raw);
  return Number.isInteger(n) && n >= 1 && n <= 65535;
}

export function isValidLocalHostHeader(hostHeader, actualPort) {
  if (typeof hostHeader !== "string" || !hostHeader || /\s/.test(hostHeader)) return false;
  const match = LOCAL_HOST_RE.exec(hostHeader);
  if (!match) return false;
  const portRaw = match[2];
  if (portRaw !== undefined) {
    if (!isValidPortString(portRaw)) return false;
    if (actualPort && Number(portRaw) !== actualPort) return false;
  }
  return true;
}

export function isValidLocalOriginHeader(originHeader, actualPort) {
  if (typeof originHeader !== "string" || !originHeader) return false;
  const match = LOCAL_ORIGIN_RE.exec(originHeader);
  if (!match) return false;
  const portRaw = match[2];
  if (portRaw !== undefined) {
    if (!isValidPortString(portRaw)) return false;
    if (actualPort && Number(portRaw) !== actualPort) return false;
  } else if (actualPort && actualPort !== 80) {
    return false;
  }
  return true;
}

export function maskSecret(value) {
  if (typeof value !== "string" || !value) return "";
  if (value.length <= 8) return "••••••••";
  return `${value.slice(0, 4)}••••${value.slice(-4)}`;
}

export function assertLoopbackAccess(req) {
  if (!isLoopback(req)) {
    throw new HttpError(403, "LOCAL_SETUP_REQUIRED", "仅允许通过本机回环地址访问配置页面");
  }
}

export function assertLocalAndHost(req, config) {
  assertLoopbackAccess(req);
  const actualPort = resolveExpectedPort(req, config);
  if (!isValidLocalHostHeader(req.headers?.host, actualPort)) {
    throw new HttpError(403, "INVALID_LOCAL_HOST", "无效的本机 Host 请求头");
  }
  return actualPort;
}

export function assertSetupAuth(req, { setupToken, controlToken }) {
  const providedSetup = req.headers?.["x-pocket-setup-token"];
  const providedControl = req.headers?.["x-pocket-control"];
  const setupOk = sameSecret(providedSetup, setupToken);
  const controlOk = Boolean(controlToken) && sameSecret(providedControl, controlToken);
  if (!setupOk && !controlOk) {
    throw new HttpError(401, "LOCAL_SETUP_AUTH_REQUIRED", "需要有效的本机配置令牌");
  }
}

export function assertLocalOrigin(req, actualPort) {
  const fetchSite = req.headers?.["sec-fetch-site"];
  if (typeof fetchSite === "string" && fetchSite) {
    const lowered = fetchSite.toLowerCase();
    if (lowered !== "same-origin" && lowered !== "none") {
      throw new HttpError(403, "INVALID_LOCAL_ORIGIN", "禁止跨站来源提交本机配置请求");
    }
  }
  const origin = req.headers?.origin;
  if (origin !== undefined && !isValidLocalOriginHeader(origin, actualPort)) {
    throw new HttpError(403, "INVALID_LOCAL_ORIGIN", "禁止来自非本机 Origin 的写操作");
  }
}
