import { createServer } from "node:http";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { openLocalLedger } from "../../gateway/bff/apm/local-ledger.mjs";
import { sameSecret } from "../../gateway/shared/common.mjs";

const maxBodyBytes = 128 * 1024;
const failure = (status, code, message) => ({ status, body: { ok: false, code, message } });

async function readJson(req) {
  const chunks = [];
  let bytes = 0;
  for await (const chunk of req.iterator({ destroyOnReturn: false })) {
    bytes += chunk.length;
    if (bytes > maxBodyBytes) throw failure(413, "BODY_TOO_LARGE", "Request body is too large");
    chunks.push(chunk);
  }
  if (!bytes) return {};
  try { return JSON.parse(Buffer.concat(chunks).toString("utf8")); }
  catch { throw failure(400, "INVALID_JSON", "Invalid JSON"); }
}

export function ledgerServer(ledger, token) {
  if (!/^[a-f0-9]{64}$/.test(token)) throw new Error("Missing workbench credential");
  async function handle(req) {
    if (!sameSecret(req.headers.authorization, "Bearer " + token)) {
      return failure(401, "AUTH_REQUIRED", "Authentication required");
    }
    if (req.method === "GET" && req.url === "/health") {
      ledger.check();
      return { status: 200, body: { ok: true, service: "pocket-cove-workbench" } };
    }
    if (req.method === "GET" && req.url === "/api/integration/project-state") {
      return { status: 200, body: { ...ledger.snapshot(), schemaVersion: 1 } };
    }
    return ledger.handle(req.method, req.url, req.method === "GET" ? undefined : await readJson(req));
  }
  const server = createServer({ requestTimeout: 15000, headersTimeout: 10000 }, async (req, res) => {
    let response;
    try { response = await handle(req); }
    catch (error) {
      response = error?.body?.ok === false ? error
        : error?.status >= 400 && error.status < 500 ? failure(error.status, error.code, error.message)
          : failure(500, "LEDGER_ERROR", "Could not access the workbench ledger");
    }
    res.writeHead(response.status, { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" });
    res.end(JSON.stringify(response.body));
  });
  return server;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const token = readFileSync("/run/secrets/workbench_token", "utf8").trim();
  const ledger = openLocalLedger("/var/lib/pocket-cove/workbench.sqlite");
  const server = ledgerServer(ledger, token);
  for (const signal of ["SIGINT", "SIGTERM"]) process.once(signal, () => server.close(() => ledger.close()));
  server.listen(8766, "0.0.0.0");
}
