import { gzip } from "node:zlib";
import { createHash } from "node:crypto";
import { timed } from "../runtime/request-timing.mjs";
import { etagForValidator, gzipAccepted, matchesEtag, sha } from "../shared/common.mjs";

export { etagForValidator, gzipAccepted, matchesEtag };

export function sendNotModified(res, etag, { varies = false, alwaysVary = false } = {}) {
  if (res.destroyed || res.writableEnded) return;
  const headers = {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "private, no-cache",
    "x-content-type-options": "nosniff",
    ...(varies || alwaysVary ? { vary: "Accept-Encoding" } : {}),
    etag,
  };
  res.writeHead(304, headers).end();
}

export function json(res, status, data, { validator, conditional = true, alwaysVary = false } = {}) {
  if (res.destroyed) return;
  let errorHeaders;
  if (status >= 400 && data?.ok === false) {
    const code = data.code ?? data.error ?? "REQUEST_FAILED";
    const hop = data.hop ?? "gateway";
    data = {
      ...data, code, error: code, hop,
      phase: data.phase ?? "request", upstreamStatus: data.upstreamStatus ?? null,
      retryable: data.retryable ?? (status === 429 || status >= 500),
    };
    errorHeaders = { "x-pocket-hop": hop, "x-pocket-error-code": code };
  }
  return jsonBytes(res, status, timed("serialize", () => Buffer.from(JSON.stringify(data))), {
    validator, conditional, alwaysVary, errorHeaders,
  });
}

export function jsonBytes(res, status, body, { validator, conditional = true, alwaysVary = false, errorHeaders } = {}) {
  if (res.destroyed || res.writableEnded) return;
  const req = res.req;
  const varies = body.length >= 1024;
  const useGzip = varies && gzipAccepted(req?.headers["accept-encoding"]);
  const headers = {
    "content-type": "application/json; charset=utf-8",
    "cache-control": validator ? "private, no-cache" : "no-store",
    "x-content-type-options": "nosniff",
    ...(varies || alwaysVary ? { vary: "Accept-Encoding" } : {}),
    ...errorHeaders,
  };
  if (validator && status === 200) {
    const tag = useGzip
      ? createHash("sha256").update("gzip\0").update(typeof validator === "string" ? validator : body).digest("hex").slice(0,32)
      : typeof validator === "string" ? undefined : sha(body).slice(0, 32);
    headers.etag = tag ? '"' + tag + '"' : validator;
    if (conditional && req?.method === "GET" && matchesEtag(req.headers["if-none-match"], headers.etag)) {
      res.writeHead(304, headers).end();
      return;
    }
  }
  const finish = (bytes, encoding) => {
    if (res.destroyed || res.writableEnded) return;
    res.writeHead(status, { ...headers, "content-length": bytes.length,
      ...(encoding ? { "content-encoding": encoding } : {}) }).end(bytes);
  };
  if (!useGzip) return finish(body);
  gzip(body, { level: 4 }, (error, bytes) => {
    if (error) {
      if (!res.destroyed) res.destroy();
      return;
    }
    finish(bytes, "gzip");
  });
}

export function observedAt(rows) {
  return rows.reduce((latest, { updatedAt }) =>
    typeof updatedAt === "string" && updatedAt > latest ? updatedAt : latest, "1970-01-01T00:00:00.000Z");
}
