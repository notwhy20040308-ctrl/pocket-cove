import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer } from "node:http";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { setTimeout as sleep } from "node:timers/promises";
import { codexAccount } from "../../gateway/adapters/codex/account.mjs";
import { catalogueRoutes } from "../../gateway/http/catalogue-routes.mjs";

async function overview(t, accountReaders) {
  const routes = catalogueRoutes({ accountReaders });
  const server = createServer((req, res) => {
    routes(req, res, new URL(req.url, "http://localhost")).catch(() => res.writeHead(500).end());
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => { server.closeAllConnections(); return new Promise(resolve => server.close(resolve)); });
  const url = "http://127.0.0.1:" + server.address().port + "/api/timeline?view=account&accountRef=all";
  return async () => {
    const response = await fetch(url, { signal: AbortSignal.timeout(6000) });
    assert.equal(response.status, 200);
    return (await response.json()).accounts;
  };
}

test("the account timeline keeps healthy platforms when a reader hangs or throws", async t => {
  const ready = { accountRef: "ready:local", status: "available", quotaPools: [{ id: "fixture" }] };
  let recover = false;
  const get = await overview(t, {
    "waiting:local": () => recover ? { status: "available" } : new Promise(() => {}),
    "broken:local": () => { throw Error("private provider error"); },
    "ready:local": () => ready,
  });
  const accounts = await get();
  assert.deepEqual(accounts["ready:local"], ready);
  for (const ref of ["waiting:local", "broken:local"]) {
    assert.equal(accounts[ref].accountRef, ref);
    assert.equal(accounts[ref].status, "unavailable");
    assert.ok(Number.isFinite(Date.parse(accounts[ref].observedAt)));
  }
  assert.ok(!JSON.stringify(accounts).includes("private provider error"));
  recover = true;
  assert.equal((await get())["waiting:local"].status, "available");
});

test("the overview serves verified Codex quota from disk while one slow refresh replaces it", async t => {
  const stateDir = await mkdtemp(join(tmpdir(), "p3al-quota-"));
  t.after(() => rm(stateDir, { recursive: true, force: true }));
  const account = { type: "chatgpt", email: "fixture@example.invalid" };
  const limits = usedPercent => ({ rateLimits: { primary: { windowDurationMins: 300, usedPercent } } });
  const saved = await codexAccount({ async call(method) {
    return method === "account/read" ? { account } : limits(12);
  } }, { stateDir, key: "fixture" }).read();

  const slow = Promise.withResolvers();
  t.after(() => slow.resolve(limits(43)));
  let quotaReads = 0;
  const reader = codexAccount({ async call(method) {
    if (method === "account/read") return { account };
    quotaReads++;
    return slow.promise;
  } }, { stateDir, key: "fixture" });
  const get = await overview(t, { "codex:local": reader.read });

  for (const accounts of await Promise.all([get(), get()])) {
    assert.deepEqual(accounts["codex:local"], { ...saved, status: "stale" });
  }
  assert.equal(quotaReads, 1);

  slow.resolve(limits(43));
  const deadline = Date.now() + 2000;
  let current;
  do {
    await sleep(20);
    current = (await get())["codex:local"];
  } while (current.status === "stale" && Date.now() < deadline);
  assert.equal(current.status, "available");
  assert.equal(current.quotaPools[0].windows[0].usedPercent, 43);
  assert.equal(quotaReads, 1);
});
