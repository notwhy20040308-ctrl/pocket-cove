import assert from "node:assert/strict";
import { once } from "node:events";
import { createHash } from "node:crypto";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { openLocalLedger } from "../../gateway/bff/apm/local-ledger.mjs";
import { ledgerServer } from "./server.mjs";
import { profileFor, provision } from "./up.mjs";

test("authenticated container HTTP speaks project-state and forwards the ledger contract", async t => {
  const dir = await mkdtemp(join(tmpdir(), "workbench-container-http-"));
  const ledger = openLocalLedger(join(dir, "test.sqlite"));
  const token = createHash("sha256").update("http fixture").digest("hex");
  const calls = [];
  const server = ledgerServer({ ...ledger, handle(method, path, input) {
    calls.push([method, path, input]);
    return { status: 201, body: { ok: true, issue: { title: input.title } } };
  } }, token).listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(async () => {
    server.closeAllConnections();
    await new Promise(resolve => server.close(resolve));
    ledger.close();
    await rm(dir, { recursive:true, force:true });
  });
  const root = "http://127.0.0.1:" + server.address().port;
  const headers = {authorization: "Bearer " + token};
  assert.equal((await fetch(root + "/api/issues", { method:"POST", body:"{}" })).status, 401);
  assert.equal((await (await fetch(root + "/health", {headers})).json()).service, "pocket-cove-workbench");
  const state = await (await fetch(root + "/api/integration/project-state", {headers})).json();
  assert.equal(state.schemaVersion, 1);
  assert.equal(state.available, true);
  assert.ok(Array.isArray(state.projects));
  assert.equal((await fetch(root + "/api/issues", { method:"POST", headers, body:"{" })).status,400);
  assert.equal((await fetch(root + "/api/issues", { method:"POST", headers, body:"x".repeat(131073) })).status,413);
  const res = await fetch(root + "/api/issues?project=one", { method:"POST", headers, body:'{"title":"keep me"}' });
  assert.equal(res.status,201);
  assert.equal((await res.json()).issue.title, "keep me");
  assert.deepEqual(calls, [["POST", "/api/issues?project=one", {title:"keep me"}]]);
});

test("Docker opt-in isolates profiles, preserves tokens and writes the connection only after a healthy read", async t => {
  const dir = await mkdtemp(join(tmpdir(), "workbench-compose-config-"));
  t.after(() => rm(dir, { recursive:true, force:true }));
  const config = join(dir, "gateway.json"), config2 = join(dir, "other.json");
  const raw = {appKey:"synthetic", port:8900, custom:true};
  for (const file of [config,config2]) await writeFile(file,JSON.stringify(raw));
  const read = async file => JSON.parse(await readFile(file, "utf8"));
  const ops = {
    engine() {},
    compose: (_profile, _token, args) => args[0] === "port" ? "127.0.0.1:39518" : undefined,
    ready: async () => {},
  };
  await assert.rejects(provision(config,false,{...ops, ready:async () => { throw Error("offline"); }}),/offline/);
  assert.deepEqual(await read(config),raw);
  const one = await provision(config,false,ops);
  const token = await readFile(one.secret,"utf8");
  assert.deepEqual(await read(one.connection),{url:"http://127.0.0.1:39518",token});
  assert.equal((await read(config)).custom,true);
  await provision(config,false,ops);
  assert.equal(await readFile(one.secret,"utf8"),token);
  const two = await provision(config2,false,ops);
  assert.notEqual(two.project,one.project);
  assert.notEqual(await readFile(two.secret,"utf8"),token);
  await provision(config,true,{...ops, engine:() => { throw Error("engine stopped"); }});
  assert.equal((await read(config)).apmConnectionFile,null);
  assert.equal(await readFile(one.secret, "utf8"),token);
  await writeFile(config, JSON.stringify({...raw,apmConnectionFile:"internal.json"}));
  await assert.rejects(provision(config,false,ops),/another APM/);
  assert.equal((await read(config)).apmConnectionFile,"internal.json");
  assert.equal(profileFor(config2).project,two.project);
});
