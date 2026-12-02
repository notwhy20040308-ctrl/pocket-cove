import { Readable } from "node:stream";
import { HttpError } from "../shared/common.mjs";
import { maxRequest } from "../contracts/mobile-routes.mjs";

const tooLarge = () => new HttpError(413, "BODY_TOO_LARGE", "请求正文过大");

export async function bodyBytes(req, maxBytes) {
  let size = 0;
  const chunks = [];
  for await (const chunk of req.iterator({ destroyOnReturn: false })) {
    size += chunk.length;
    if (size > maxBytes) throw tooLarge();
    chunks.push(chunk);
  }
  return Buffer.concat(chunks, size);
}

// Proxy handlers forward raw bytes. Node bounds fixed-length messages at the HTTP
// parser. For chunked writes, verify the bytes before opening an upstream request.
export async function boundedProxyRequest(req, limit) {
  if (Number(req.headers["content-length"]) > limit) throw tooLarge();
  if (!req.headers["transfer-encoding"]) return req;
  const bytes = await bodyBytes(req, limit);
  return Object.assign(Readable.from([bytes]), { method: req.method, headers: req.headers, url: req.url });
}

export async function body(req, maxBytes = maxRequest, empty) {
  const bytes = await bodyBytes(req, maxBytes);
  if (!bytes.length && empty !== undefined) return empty;
  try { return JSON.parse(bytes.toString("utf8")); }
  catch { throw new HttpError(400, "INVALID_JSON", "请提交 JSON 消息"); }
}

export function number(query, name, initial, max) {
  const raw = query.get(name);
  if (raw === null) return initial;
  const n = Number(raw);
  if (!/^\d+$/.test(raw) || !Number.isSafeInteger(n) || n < 1) throw new HttpError(400, "INVALID_LIMIT", "分页数量应为正整数");
  return Math.min(n, max);
}

export function offsetParam(query, name = "offset", initial = 0, max = 10000) {
  const raw = query.get(name);
  if (raw === null) return initial;
  const n = Number(raw);
  if (!/^\d+$/.test(raw) || !Number.isSafeInteger(n) || n < 0 || n > max) {
    throw new HttpError(400, "INVALID_OFFSET", "分页偏移应为 0 到 " + max + " 的整数");
  }
  return n;
}

export function searchQuery(query, { required = false, maxLength = 200 } = {}) {
  const raw = query.get("q");
  if (raw === null) {
    if (required) throw new HttpError(400, "INVALID_SEARCH_QUERY", "请提供 1 到 " + maxLength + " 字符的搜索词");
    return "";
  }
  const trimmed = raw.trim();
  if (raw.length > maxLength * 4 || trimmed.length > maxLength || (required && !trimmed.length)) {
    throw new HttpError(400, "INVALID_SEARCH_QUERY", "请提供 1 到 " + maxLength + " 字符的搜索词");
  }
  return trimmed;
}

export const isLoopback = (req) => ["127.0.0.1", "::1", "::ffff:127.0.0.1"].includes(req.socket.remoteAddress);
