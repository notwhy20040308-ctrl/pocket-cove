import { createHash, timingSafeEqual } from "node:crypto";
import { readFileSync, renameSync, writeFileSync } from "node:fs";

export class HttpError extends Error {
  constructor(status, code, message) {
    super(message);
    Object.assign(this, { status, code });
  }
}

export function updateGatewayConfig(file, mutate) {
  const value = JSON.parse(readFileSync(file, "utf8").replace(/^\uFEFF/, ""));
  if (!mutate(value)) return;
  const temp = file + "." + process.pid + ".tmp";
  writeFileSync(temp, JSON.stringify(value, null, 2) + "\n", "utf8");
  renameSync(temp, file);
}

export const now = () => new Date().toISOString();
export const sha = (value) => createHash("sha256").update(value).digest("hex");
export const sameSecret = (input, expected) =>
  typeof input === "string" && timingSafeEqual(Buffer.from(sha(input), "hex"), Buffer.from(sha(expected), "hex"));

export function clip(value, limit) {
  if (value.length <= limit) return value;
  const head = value.slice(0, limit);
  return /[\uD800-\uDBFF]$/.test(head) ? head.slice(0, -1) : head;
}

export function boundedWireObject(value, maxBytes) {
  if (!value || typeof value !== "object" || Array.isArray(value)) return;
  try {
    const encoded = JSON.stringify(value);
    if (encoded?.startsWith("{") && Buffer.byteLength(encoded) <= maxBytes) return JSON.parse(encoded);
  } catch {
    return undefined;
  }
}

export function message(id, role, text, createdAt, status = "final", meta) {
  const metadata = boundedWireObject(meta, 256);
  return {
    id, role, text: clip(text, 12000), createdAt, status,
    ...(text.length > 12000 ? { truncated: true } : {}),
    ...(metadata ? { meta: metadata } : {})
  };
}

export function iso(value, fallback = "1970-01-01T00:00:00.000Z") {
  const n = typeof value === "number" ? (value < 1e12 ? value * 1000 : value) : Date.parse(value);
  return Number.isFinite(n) && Math.abs(n) <= 8.64e15 ? new Date(n).toISOString() : fallback;
}

export function localBase(value) {
  const url = new URL(value);
  if (url.protocol !== "http:" || !["127.0.0.1", "[::1]", "localhost"].includes(url.hostname)
    || url.username || url.password || url.pathname !== "/" || url.search || url.hash) {
    throw new Error("Upstream must be an HTTP loopback origin");
  }
  return url.origin;
}

export async function jsonUpstream(base, path, { data, headers, timeout = 3500, signal } = {}) {
  try {
    const response = await fetch(base + path, {
      method: data === undefined ? "GET" : "POST",
      headers: data === undefined ? headers : { "content-type": "application/json", ...headers },
      body: data === undefined ? undefined : JSON.stringify(data),
      signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(timeout)]) : AbortSignal.timeout(timeout),
      redirect: "error",
    });
    if (!response.ok) {
      await response.body?.cancel();
      if (response.status >= 400 && response.status < 500) {
        throw new HttpError(response.status, "UPSTREAM_REJECTED", "上游拒绝了这次操作");
      }
      throw new HttpError(502, "UPSTREAM_FAILED", "上游服务暂时返回错误");
    }
    return await response.json();
  } catch (error) {
    if (error instanceof HttpError) throw error;
    if (error.name === "TimeoutError") throw new HttpError(504, "UPSTREAM_TIMEOUT", "等待本机服务超时");
    throw new HttpError(502, "UPSTREAM_UNAVAILABLE", "本机服务暂时不可用");
  }
}

// Bind continuation positions to their source so a cursor from another chat is rejected.
export function cursor(scope, position) {
  return sha(scope).slice(0, 16) + "." + position;
}
export function position(scope, value) {
  if (value === undefined || value === null || value === "") return undefined;
  const parts = String(value).split(".");
  const n = Number(parts[1]);
  if (parts.length !== 2 || parts[0] !== sha(scope).slice(0, 16) || !/^\d+$/.test(parts[1]) || !Number.isSafeInteger(n)) {
    throw new HttpError(400, "INVALID_CURSOR", "此游标不匹配当前会话，请重新读取");
  }
  return n;
}

export function summarize(agent, nativeId, title, updatedAt, opts = {}) {
  return {
    id: agent + ":" + nativeId, agent, nativeId, title: clip(title, 180),
    status: opts.status ?? "idle", writable: opts.writable ?? false,
    preview: clip(opts.preview ?? "", 120), updatedAt, unreadHint: false
  };
}

/**
 * Coalesce concurrent identical async operations while keeping each observer's
 * AbortSignal isolated. Cancelling one observer rejects only that caller; the
 * upstream signal aborts only when every active observer has cancelled.
 */
export function createInFlightCoalescer() {
  const pending = new Map();
  return async function coalesce(key, signal, work) {
    signal?.throwIfAborted();
    let entry = pending.get(key);
    if (!entry) {
      const controller = new AbortController();
      entry = { controller, observers: 0, settled: false };
      const owned = entry;
      pending.set(key, owned);
      owned.promise = Promise.resolve()
        .then(() => {
          controller.signal.throwIfAborted();
          return work(controller.signal);
        })
        .finally(() => {
          owned.settled = true;
          if (pending.get(key) === owned) pending.delete(key);
        });
      void owned.promise.catch(() => {});
    }
    entry.observers++;
    try {
      if (!signal) return await entry.promise;
      return await new Promise((resolve, reject) => {
        const onAbort = () => reject(signal.reason);
        signal.addEventListener("abort", onAbort, { once: true });
        entry.promise.then(
          (value) => {
            signal.removeEventListener("abort", onAbort);
            resolve(value);
          },
          (error) => {
            signal.removeEventListener("abort", onAbort);
            reject(error);
          }
        );
      });
    } finally {
      entry.observers--;
      if (entry.observers === 0 && !entry.settled) {
        if (pending.get(key) === entry) pending.delete(key);
        entry.controller.abort();
      }
    }
  };
}

export function gzipAccepted(header) {
  let wildcard = false;
  for (const value of (header ?? "").toLowerCase().split(",")) {
    const [name, ...parameters] = value.trim().split(";");
    const raw = parameters.map((part) => part.trim()).find((part) => part.startsWith("q="));
    const quality = raw === undefined ? 1 : Number(raw.slice(2));
    const allowed = quality > 0 && quality <= 1;
    if (name.trim() === "gzip") return allowed;
    if (name.trim() === "*") wildcard = allowed;
  }
  return wildcard;
}

export function matchesEtag(header, tag) {
  return typeof header === "string" && header.split(",").some((value) => {
    const validator = value.trim().replace(/^W\//, "");
    return validator === "*" || validator === tag;
  });
}

export function etagForValidator(validator, useGzip) {
  if (!useGzip) return validator;
  return '"' + sha(Buffer.concat([Buffer.from("gzip\0"), Buffer.from(validator)])).slice(0, 32) + '"';
}
