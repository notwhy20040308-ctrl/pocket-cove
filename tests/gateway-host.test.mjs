import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { rm, mkdir, mkdtemp, readFile, unlink, writeFile, appendFile } from "node:fs/promises";
import { connect, createServer } from "node:net";
import { once } from "node:events";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as sleep } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { readConfig } from "../gateway/config.mjs";

const appKey = "test-app-credential";
const runtimeToken = "test-runtime-credential";
const bearer = { Authorization: "Bearer " + runtimeToken };

async function freePort() {
  const listener = createServer();
  await new Promise(resolve => listener.listen(0, "127.0.0.1", resolve));
  const { port } = listener.address();
  await new Promise(resolve => listener.close(resolve));
  return port;
}

function start(t, entry, config, profile = join(config, "../unused-profile.json")) {
  const child = spawn(process.execPath, [fileURLToPath(new URL("../gateway/" + entry, import.meta.url))], {
    env: { ...process.env, AGENT_POCKET_CONFIG: config, AGENT_POCKET_HOST: "127.0.0.1",
      AGENT_POCKET_PORT: "0", AGENT_POCKET_HANDOFF_PROFILE: profile, CODEX_HOME: join(config, "../isolated-codex") },
    stdio: ["ignore", "pipe", "pipe"], windowsHide: true,
  });
  const listening = Promise.withResolvers();
  child.stdout.setEncoding("utf8");
  let startupLine = "";
  child.stdout.on("data", chunk => {
    startupLine = (startupLine + chunk).slice(-2048);
    if (startupLine.includes(" listening on ")) listening.resolve();
  });
  let stderr = "";
  child.stderr.on("data", data => stderr += data);
  const exited = new Promise(resolve => child.once("close", code => resolve({ code, stderr })));
  t.after(async () => { if (child.exitCode === null && child.signalCode === null) child.kill(); await exited; });
  return { child, exited, listening: listening.promise };
}

async function ready(state, marker, proc, port = undefined) {
  const startupMs = process.platform === "win32" && process.env.CI ? 45_000 : 25_000;
  const result = await Promise.race([proc.listening, proc.exited, sleep(startupMs, "startup timeout", { ref: false })]);
  assert.equal(result, undefined, result?.stderr || "host did not announce readiness");
  const record = JSON.parse(await readFile(join(state, marker), "utf8"));
  assert.equal(record.pid, proc.child.pid);
  if (port !== undefined) assert.equal(record.port, port);
  return record;
}

test("duplicate hosts cannot recover another host's prepared steer; an independent bus recovers after release", async (t) => {
  const parent = process.env.AGENT_POCKET_EVIDENCE || tmpdir();
  await mkdir(parent, { recursive: true });
  const dir = await mkdtemp(join(parent, "gateway-host-"));
  const state = join(dir, "state");
  const busPort = await freePort();
  const configFile = join(dir, "gateway.json");
  const config = { appKey, runtimeToken, port: 0, runtimeDirectory: "state", usageIndexMode: "legacy",
    antigravityBrain: join(dir, "brain"), agentBusUrl: "http://127.0.0.1:" + busPort };
  await writeFile(configFile, JSON.stringify({ ...config, runtimeToken: "malformed,test-runtime-credential" }));
  await assert.rejects(readConfig(configFile), /without commas/);
  await writeFile(configFile, JSON.stringify(config));
  const combined = start(t, "main.mjs", configFile);
  const mobile = await ready(state, "control.json", combined);
  const ledger = join(state, "operations.sqlite");
  const ops = new DatabaseSync(ledger);
  ops.prepare("INSERT INTO operations (key,fingerprint,created,outcome,phase,dispatch_mode,prepared_text) VALUES (?,?,?,?,?,?,?)")
    .run("steer-control", "fixture", Date.now(), "accepted", "prepared", "steer", "still pending");
  const row = () => {
    const db = new DatabaseSync(ledger);
    try { return db.prepare("SELECT phase,outcome,receipt FROM operations WHERE key='steer-control'").get(); }
    finally { db.close(); }
  };
  ops.close();
  for (const entry of ["main.mjs", "agentbus-main.mjs"]) {
    const duplicate = await start(t, entry, configFile).exited;
    assert.equal(duplicate.code, 1);
    assert.match(duplicate.stderr, /state directory is already owned/);
    assert.equal(row().phase, "prepared");
    assert.equal(row().outcome, "accepted");
  }
  // An abrupt owner exit exercises OS release of the SQLite writer lock.
  combined.child.kill();
  await combined.exited;

  // The previous release has no SQLite lease, but owns this still-live marker.
  await writeFile(join(state, "control.json"), JSON.stringify({ pid: process.pid, port: mobile.port }));
  const legacyConflict = await start(t, "agentbus-main.mjs", configFile).exited;
  assert.equal(legacyConflict.code, 1);
  assert.match(legacyConflict.stderr, /still owned by host process/);
  assert.equal(row().phase, "prepared");
  await unlink(join(state, "control.json"));

  const standalone = start(t, "agentbus-main.mjs", configFile);
  const control = await ready(state, "agentbus-control.json", standalone, busPort);
  assert.equal(row().phase, "recorded");
  assert.match(row().receipt, /TURN_CHANGED/);
  const runtime = "http://127.0.0.1:" + busPort;
  const health = "/api/runtime/v1/health";
  const res = await fetch(runtime + health, { headers: bearer });
  assert.equal(res.status, 200);
  assert.equal((await res.json()).hostMode, "agentbus");
  for (const headers of [{ "X-Pocket-App-Key": appKey }, { Authorization: "Bearer " + appKey },
    { Authorization: "Bearer " + runtimeToken + ",app-credential" }]) {
    assert.equal((await fetch(runtime + health, { headers })).status, 401);
  }
  assert.equal((await fetch(runtime + "/api/workbench/missions", { headers: bearer })).status, 404);
  await assert.rejects(fetch("http://127.0.0.1:" + mobile.port + "/api/health", { signal: AbortSignal.timeout(1000) }));
  assert.equal((await fetch(runtime + "/__agent_pocket/stop", { method: "POST", headers: bearer })).status, 401);
  const stop = await fetch(runtime + "/__agent_pocket/stop", {
    method: "POST", headers: { ...bearer, "X-Pocket-Control": control.token },
  });
  assert.equal(stop.status, 200);
  assert.equal((await stop.json()).stopped, true);
  assert.equal((await standalone.exited).code, 0);
  await assert.rejects(readFile(join(state, "agentbus-control.json")), { code: "ENOENT" });
});

test("desktop stop releases a preconnected client and the host process before switch timeout", async t => {
  const dir = await mkdtemp(join(tmpdir(), "pocket-stop-"));
  const state = join(dir, "state");
  const configFile = join(dir, "gateway.json");
  await writeFile(configFile, JSON.stringify({ appKey, runtimeDirectory: state, usageIndexMode: "legacy",
    antigravityBrain: join(dir, "brain") }));
  const host = start(t, "main.mjs", configFile);
  t.after(() => rm(dir, { recursive: true, force: true, maxRetries: 3 }));
  const marker = await ready(state, "control.json", host);
  const socket = connect(marker.port, "127.0.0.1");
  await once(socket, "connect");
  const started = performance.now();
  try {
    const response = await fetch("http://127.0.0.1:" + marker.port + "/__agent_pocket/stop", {
      method: "POST", headers: { "X-Pocket-Control": marker.token },
    });
    assert.equal((await response.json()).stopped, true);
    const result = await Promise.race([host.exited, sleep(6000, null, { ref: false })]);
    t.diagnostic("stop-to-process-exit " + Math.round(performance.now() - started) + " ms");
    assert.ok(result, "listener accepted stop but the owner process still holds its client");
    assert.equal(result.code, 0, result.stderr);
  } finally {
    socket.destroy();
  }
});

test("combined host recovers a disconnected controller at boot and finishes the original job", {timeout:60000}, async t=>{
  const {fixture, agId, at, key, jsonl} = await import("./e2e/gateway/fixture.mjs");
  const { openOutbox } = await import("../gateway/tools/device-handoff/outbox.mjs");
  const work=await fixture(t);
  await work.close();
  await work.start({antigravityBridge:{sessions:new Set([agId]),url:work.bridge}});
  const targetId=(await (await work.fetcher("/api/health?readonly=1")).json()).gatewayId;
  const dir=await mkdtemp(join(tmpdir(),"pocket-recover-"));
  const state=join(dir,"state"), profile=join(dir,"device-handoff.json");
  const configFile=join(dir,"gateway.json"), remote=join(dir,"remote.json");
  await mkdir(state);
  const origin="195ab9e8-55ba-4f3d-9866-472582638bb0";
  await writeFile(join(state,"gateway-id"),origin);
  await writeFile(configFile,JSON.stringify({appKey,runtimeDirectory:state,usageIndexMode:"legacy",
    antigravityBrain:join(dir,"brain")}));
  await writeFile(remote, JSON.stringify({gatewayId:targetId,appKey:key}));
  await writeFile(profile,JSON.stringify({destinations:{},gateways:{
    [origin]:{alias:"home",connectionFile:configFile,urls:[]},
    [targetId]:{alias:"work",connectionFile:remote,urls:[work.url()]},
  }}));
  const spool=join(dir,"device-outbox");
  const writer=openOutbox(spool);
  const job=await writer.submit({id:"resume-after-boot",automatic:true,text:"check",
    target:{gatewayId:targetId,sessionId:"antigravity:"+agId}});
  writer.close();
  const host=start(t,"main.mjs",configFile,profile);
  const box=openOutbox(spool);
  t.after(async()=>{
    const current=box.get(job.id);
    if (current.state!=="completed") box.save(current,{runner:"end-fixture"});
    box.close();
    await rm(dir,{recursive:true,force:true,maxRetries:6});
  });
  await ready(state,"control.json",host);
  const deadline=Date.now()+12500;
  while(!work.taps.antigravity.length && Date.now()<deadline) await sleep(200);
  assert.equal(work.taps.antigravity.length,1);
  await appendFile(work.agLog,jsonl([
    {source:"USER_EXPLICIT",type:"USER_INPUT",status:"DONE",created_at:at(4),step_index:13,execution_id:"fixture-execution-1",content:work.taps.antigravity[0].text},
    {source:"MODEL",type:"PLANNER_RESPONSE",status:"DONE",created_at:at(5),step_index:14,execution_id:"fixture-execution-1",content:"finished"},
  ]));
  while(box.get(job.id).state!=="completed" && Date.now()<deadline-6500) await sleep(250);
  assert.equal(box.get(job.id).answer,"finished");
  assert.equal(work.taps.antigravity.length,1);
});
