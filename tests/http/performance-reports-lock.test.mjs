import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdir, mkdtemp, readFile, rm } from "node:fs/promises";
import { createServer } from "node:http";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { performanceReportClient } from "../../gateway/bff/performance-report-client.mjs";
import { mobileRoutes } from "../../gateway/bff/routes.mjs";
import { performanceReportsPath } from "../../gateway/contracts/mobile-routes.mjs";

const body = await readFile(new URL("../fixtures/performance-report-v1.json", import.meta.url));

async function temporaryState() {
  const root = join(import.meta.dirname, "../../.tmp");
  await mkdir(root, { recursive: true });
  return mkdtemp(join(root, "performance-reports-"));
}

test("another request can release the SQLite writer while a report waits to commit", async t => {
  const stateDir = await temporaryState();
  const routes = mobileRoutes({ stateDir }, {});
  const received = Promise.withResolvers();
  let locked = false;
  const server = createServer(async (req, res) => {
    if (req.url === "/ping") return res.writeHead(204).end();
    if (locked) req.once("end", () => setImmediate(received.resolve));
    try {
      await routes.handle(req, res, new URL(req.url, "http://localhost"));
    } catch (error) {
      res.writeHead(error.status ?? 500).end(error.message);
    }
  });
  t.after(async () => {
    await Promise.all([routes.close(), new Promise(resolve => server.close(resolve))]);
    await rm(stateDir, { recursive: true, force: true });
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const base = "http://127.0.0.1:" + server.address().port;
  const upload = () => fetch(base + performanceReportsPath, { method: "POST", body });

  const initial = await upload();
  assert.equal((await initial.json()).status, "stored");
  const writer = new DatabaseSync(join(stateDir, "diagnostics", "performance.sqlite"));
  let retry;
  try {
    writer.exec("BEGIN IMMEDIATE");
    locked = true;
    retry = upload();
    await received.promise;
    assert.equal((await fetch(base + "/ping")).status, 204);
    writer.exec("ROLLBACK");
  } finally {
    writer.close();
  }
  const response = await retry;
  const text = await response.text();
  assert.equal(response.status, 200, text);
  assert.equal(JSON.parse(text).status, "alreadyStored");
});

test("closing drains accepted reports in order even after an invalid upload", async t => {
  const stateDir = await temporaryState();
  const client = performanceReportClient(stateDir);
  t.after(async () => {
    await client.close();
    await rm(stateDir, { recursive: true, force: true });
  });
  const outcomes = Promise.all([
    assert.rejects(client.accept(Buffer.from("{}")), { status: 400, code: "INVALID_PERFORMANCE_REPORT" }),
    client.accept(body),
    client.accept(body),
  ]);
  const closed = client.close();
  await assert.rejects(client.accept(body), { status: 503 });
  const [, first, second] = await outcomes;
  assert.equal(first[1].status, "stored");
  assert.equal(second[1].status, "alreadyStored");
  await closed;
  const db = new DatabaseSync(join(stateDir, "diagnostics", "performance.sqlite"), { readOnly: true });
  try {
    assert.equal(db.prepare("SELECT report_id FROM reports").get().report_id, JSON.parse(body).reportId);
  } finally {
    db.close();
  }
});
