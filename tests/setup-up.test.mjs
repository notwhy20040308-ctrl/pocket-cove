import assert from "node:assert/strict";
import { EventEmitter, once } from "node:events";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { parseUpArgs, probeGatewayHealth, runUp, stopRunningGateway } from "../gateway/tools/setup/up.mjs";

const lanIfaces = {
  Ethernet: [{ address: "192.168.50.10", family: "IPv4", internal: false }],
};

test("parseUpArgs parses valid flags and rejects invalid port/timeout/unknown flags", () => {
  assert.deepEqual(parseUpArgs([]), {
    bindMode: "auto",
    rotateKey: false,
    publicUrl: "",
    showQr: true,
    timeoutMs: 15_000,
    help: false,
  });

  const parsed = parseUpArgs([
    "--config", "/tmp/gw.json",
    "--port", "9090",
    "--lan",
    "--public-url", "https://edge.example.org",
    "--rotate-key",
    "--no-qr",
    "--timeout", "8000",
  ]);
  assert.equal(parsed.configPath, "/tmp/gw.json");
  assert.equal(parsed.port, 9090);
  assert.equal(parsed.bindMode, "lan");
  assert.equal(parsed.publicUrl, "https://edge.example.org");
  assert.equal(parsed.rotateKey, true);
  assert.equal(parsed.showQr, false);
  assert.equal(parsed.timeoutMs, 8000);
  assert.equal(parseUpArgs(["--desktop-shortcut"]).desktopShortcut, true);

  assert.throws(() => parseUpArgs(["--port", "0"]), RangeError);
  assert.throws(() => parseUpArgs(["--port", "70000"]), RangeError);
  assert.throws(() => parseUpArgs(["--timeout", "50"]), RangeError);
  assert.throws(() => parseUpArgs(["--unknown"]), RangeError);
});

test("runUp initializes config once, preserves credentials on re-run, and verifies service identity before printing QR", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-up-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));
  const configPath = join(dir, "gateway.json");

  let expectedKey = "";
  let healthCalls = 0;
  const server = createServer((req, res) => {
    if (req.url === "/api/health?readonly=1") {
      healthCalls++;
      if (req.headers["x-pocket-app-key"] !== expectedKey) {
        res.writeHead(401, { "Content-Type": "application/json" }).end(JSON.stringify({ ok: false, error: "AUTH_REQUIRED" }));
        return;
      }
      res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({
        ok: true,
        app: "agent-pocket-gateway",
        version: "0.1.0-test",
        gatewayId: "gw-test-1",
      }));
      return;
    }
    res.writeHead(404).end();
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(async () => {
    server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
  });
  const port = server.address().port;

  // 1. First run: simulate gateway not running initially -> spawn child -> becomes ready on 2nd poll -> QR printed AFTER health ready.
  const events = [];
  let probeAttempt = 0;
  let spawnedChild;
  const output1 = [];
  const fakeProcess = new EventEmitter();

  const first = await runUp(
    { configPath, port, ifaces: lanIfaces, hostLabel: "TEST-HOST", timeoutMs: 3000, desktopShortcut: true },
    {
      pollIntervalMs: 10,
      checkPort: async () => true,
      platform: "win32",
      inspectFirewall: async () => ({ customBlockNotice: false }),
      desktopEntry: async (action, path) => {
        assert.equal(path, configPath);
        assert.ok(JSON.parse(await readFile(path, "utf8")).appKey);
        events.push("desktop:" + action);
        return {ok:true, code:"SHORTCUT_READY"};
      },
      process: fakeProcess,
      isTTY: true,
      write: (text) => {
        events.push("qr_printed");
        output1.push(text);
      },
      probeGatewayHealth: async ({ port: p, appKey }) => {
        probeAttempt++;
        expectedKey = appKey;
        if (probeAttempt <= 2) {
          events.push("probe_unreachable_" + probeAttempt);
          return { state: "unreachable" };
        }
        const real = await probeGatewayHealth({ port: p, appKey });
        events.push("probe_" + real.state);
        return real;
      },
      spawn: (_exec, _args, spawnOpts) => {
        events.push("spawned:" + spawnOpts.env.AGENT_POCKET_CONFIG);
        const child = new EventEmitter();
        child.exitCode = null;
        child.signalCode = null;
        child.killedSignals = [];
        child.kill = (sig) => {
          child.killedSignals.push(sig);
          child.signalCode = sig;
          child.emit("exit", null, sig);
        };
        spawnedChild = child;
        return child;
      },
    },
  );

  assert.equal(first.started, true);
  assert.equal(first.alreadyRunning, false);
  assert.equal(first.setup.created, true);
  assert.deepEqual(events, [
    "desktop:ensure",
    "spawned:" + configPath,
    "probe_unreachable_1",
    "probe_unreachable_2",
    "probe_ready",
    "qr_printed",
  ]);
  const printed = output1.join("");
  assert.match(printed, /agentpocket:\/\/pair\?v=1&/);
  assert.match(printed, /[█▀▄]/);

  // Verify SIGINT forwarding to child process.
  fakeProcess.emit("SIGINT");
  assert.deepEqual(spawnedChild.killedSignals, ["SIGINT"]);
  await first.exitPromise;

  // 2. Re-run with already-running gateway -> reuses exact appKey and does NOT spawn duplicate child.
  const savedBefore = JSON.parse(await readFile(configPath, "utf8"));
  await mkdir(join(dir, "gateway-runtime"));
  await writeFile(join(dir, "gateway-runtime", "control.json"), JSON.stringify({ port, token: "local-control" }));
  const output2 = [];
  let spawnedSecond = false;
  const second = await runUp(
    { configPath, port, ifaces: lanIfaces, hostLabel: "TEST-HOST" },
    {
      isTTY: true,
      platform: "linux",
      write: (text) => output2.push(text),
      spawn: () => {
        spawnedSecond = true;
        throw new Error("must not spawn when already running");
      },
    },
  );
  assert.equal(spawnedSecond, false);
  assert.equal(second.started, false);
  assert.equal(second.alreadyRunning, true);
  assert.equal(second.setup.created, false);
  assert.equal(second.setup.appKey, savedBefore.appKey);
  assert.match(output2.join(""), /Already Running/);
  assert.ok(healthCalls >= 2);
});

test("runUp refuses to print QR when another service occupies the target port", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-up-wrong-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));
  const configPath = join(dir, "gateway.json");

  let requests = 0;
  const foreignServer = createServer((_req, res) => {
    requests++;
    res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({ ok: true, app: "some-other-service" }));
  });
  foreignServer.listen(0, "127.0.0.1");
  await once(foreignServer, "listening");
  t.after(async () => {
    foreignServer.closeAllConnections();
    await new Promise((resolve) => foreignServer.close(resolve));
  });

  let printed = false;
  await assert.rejects(
    runUp(
      { configPath, port: foreignServer.address().port, ifaces: lanIfaces },
      { write: () => { printed = true; } },
    ),
    /port .* in use/i,
  );
  assert.equal(printed, false);
  assert.equal(requests, 0);
  await assert.rejects(readFile(configPath), { code: "ENOENT" });
  const original = JSON.stringify({ port: 34567, appKey: "K9x2mP8qR4vW7nB1yT5cH3jF6zL0dG2s" });
  await writeFile(configPath, original);
  await assert.rejects(runUp({ configPath, port: foreignServer.address().port, rotateKey: true }), /port .* in use/i);
  assert.equal(await readFile(configPath, "utf8"), original);
  assert.equal(requests, 0);
});

test("a stale control marker cannot stop an unrelated process when the authenticated stop fails", async () => {
  let killed = false;
  const result = await stopRunningGateway({
    port: 39000, pid: 12345, controlToken: "stale-token",
    sendStop: async () => false,
    probeHealth: async () => ({ state: "ready" }),
    killPid: () => { killed = true; },
  });
  assert.equal(result.stopped, false);
  assert.equal(killed, false);
});

test("switching a live paired configuration checks the destination before stopping its owner", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-up-move-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const configPath = join(dir, "gateway.json");
  const original = JSON.stringify({ port: 37500, appKey: "K9x2mP8qR4vW7nB1yT5cH3jF6zL0dG2s" });
  await writeFile(configPath, original);
  let stops = 0;
  const opts = { configPath, port: 37501, restart: true, bindMode: "loopback" };
  const deps = {
    readRunningControlMarker: async () => ({ port: 37500, token: "controlled" }),
    checkPort: async () => false,
    probeGatewayHealth: async ({ appKey }) => appKey ? { state: "ready", health: {} } : { state: "auth_required" },
    stopRunningGateway: async ({ port }) => { assert.equal(port, 37500); stops++; return { stopped: true }; },
    spawn: () => Object.assign(new EventEmitter(), { exitCode: 0, signalCode: null }),
    write: () => {},
  };
  await assert.rejects(runUp(opts, deps), /37501.*in use/);
  assert.equal(stops, 0);
  assert.equal(await readFile(configPath, "utf8"), original);
  const next = await runUp(opts, { ...deps, checkPort: async () => true });
  assert.equal(stops, 1);
  assert.equal(next.setup.port, 37501);
  assert.equal(next.setup.appKey, JSON.parse(original).appKey);
  next.child.emit("exit", 0, null);
});

test("runUp automatically resolves port conflict when --port is not explicitly forced", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-up-auto-port-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));
  const configPath = join(dir, "gateway.json");

  const output = [];
  const probedPorts = [];
  const fakeProcess = new EventEmitter();
  const result = await runUp(
    { configPath, ifaces: lanIfaces, hostLabel: "AUTO-HOST", timeoutMs: 3000 },
    {
      pollIntervalMs: 10,
      process: fakeProcess,
      isTTY: true,
      write: (text) => output.push(text),
      findAvailablePort: async (startPort) => startPort + 1,
      checkPort: async (p) => p !== 8899,
      platform: "win32",
      inspectFirewall: async ({ port }) => {
        assert.equal(port, 8900);
        return { customBlockNotice: true };
      },
      probeGatewayHealth: async ({ port: p }) => {
        probedPorts.push(p);
        if (p === 8899) return { state: "auth_mismatch", status: 401 };
        return { state: "ready", status: 200, health: { ok: true, app: "agent-pocket-gateway", version: "0.1.0-test", gatewayId: "gw-auto" } };
      },
      spawn: () => {
        const child = new EventEmitter();
        child.exitCode = null;
        child.signalCode = null;
        child.kill = (sig) => {
          child.signalCode = sig;
          child.emit("exit", null, sig);
        };
        return child;
      },
    },
  );

  assert.equal(result.started, true);
  assert.equal(result.setup.port, 8900);
  assert.match(result.setupUrl, /^http:\/\/127\.0\.0\.1:8900\/setup#token=/);
  const saved = JSON.parse(await readFile(configPath, "utf8"));
  assert.equal(saved.port, 8900);
  assert.match(output.join(""), /automatically switched to free port 8900/);
  assert.match(output.join(""), /Windows Firewall.*8900/);
  await result.stop();
});

test("runUp --restart stops the running gateway via POST /__agent_pocket/stop and spawns a fresh instance", async (t) => {
  assert.equal(parseUpArgs(["--restart"]).restart, true);

  const dir = await mkdtemp(join(tmpdir(), "agentpocket-up-restart-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));
  const configPath = join(dir, "gateway.json");
  const runtimeDir = join(dir, "gateway-runtime");
  await mkdir(runtimeDir, { recursive: true });

  const controlToken = "d".repeat(32) + "fedcba9876543210";
  const appKey = "K9x2mP8qR4vW7nB1yT5cH3jF6zL0dG2s";
  await writeFile(configPath, JSON.stringify({
    host: "127.0.0.1",
    port: 8899,
    appKey,
    runtimeDirectory: "gateway-runtime",
  }, null, 2) + "\n", "utf8");

  let oldAlive = true;
  let stopRequests = 0;
  let receivedControlHeader = "";
  const srv = createServer((req, res) => {
    if (!oldAlive) {
      req.socket.destroy();
      return;
    }
    if (req.method === "POST" && req.url === "/__agent_pocket/stop") {
      stopRequests += 1;
      receivedControlHeader = String(req.headers["x-pocket-control"] ?? "");
      if (receivedControlHeader !== controlToken) {
        res.writeHead(401, { "Content-Type": "application/json" }).end(JSON.stringify({ ok: false }));
        return;
      }
      res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({ ok: true, stopped: true }));
      oldAlive = false;
      srv.close();
      return;
    }
    if (req.url === "/api/health?readonly=1" && req.headers["x-pocket-app-key"] !== appKey) {
      res.writeHead(401).end(JSON.stringify({ ok: false, error: "AUTH_REQUIRED" }));
      return;
    }
    if (req.url === "/api/health?readonly=1" && req.headers["x-pocket-app-key"] === appKey) {
      res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({
        ok: true,
        app: "agent-pocket-gateway",
        version: "0.1.0-old",
      }));
      return;
    }
    res.writeHead(404).end();
  });
  srv.listen(0, "127.0.0.1");
  await once(srv, "listening");
  t.after(async () => {
    srv.closeAllConnections?.();
    await new Promise((r) => srv.close(r)).catch(() => {});
  });
  const port = srv.address().port;

  await writeFile(join(runtimeDir, "control.json"), JSON.stringify({
    token: controlToken,
    setupToken: "e".repeat(64),
    pid: 999999,
    port,
  }), "utf8");

  let spawned = 0;
  let postSpawnProbes = 0;
  const output = [];
  const fakeProcess = new EventEmitter();

  const session = await runUp(
    { configPath, port, restart: true, open: true, ifaces: lanIfaces, timeoutMs: 4000 },
    {
      pollIntervalMs: 20,
      process: fakeProcess,
      isTTY: true,
      write: (text) => output.push(text),
      openBrowser: () => true,
      probeGatewayHealth: async ({ port: p, appKey: k }) => {
        if (spawned > 0) {
          postSpawnProbes += 1;
          return { state: "ready", status: 200, health: { ok: true, app: "agent-pocket-gateway", version: "0.1.0-new" } };
        }
        return probeGatewayHealth({ port: p, appKey: k, timeoutMs: 600 });
      },
      spawn: () => {
        spawned += 1;
        const child = new EventEmitter();
        child.exitCode = null;
        child.signalCode = null;
        child.kill = () => { child.exitCode = 0; child.emit("exit", 0, null); };
        return child;
      },
    },
  );
  await session.stop();

  assert.equal(stopRequests, 1);
  assert.equal(receivedControlHeader, controlToken);
  assert.equal(spawned, 1);
  assert.ok(postSpawnProbes >= 1);
  assert.equal(session.started, true);
  assert.equal(session.alreadyRunning, false);
  assert.equal(session.restarted, true);
  assert.equal(session.health.version, "0.1.0-new");
  assert.match(output.join(""), /Restarting Pocket Cove Gateway/);
});

test("root package.json registers npm run up cleanly without personal paths or PowerShell", async () => {
  const pkg = JSON.parse(await readFile(join(process.cwd(), "package.json"), "utf8"));
  assert.equal(pkg.scripts.up, "node gateway/tools/setup/up.mjs");
  const upSource = await readFile(join(process.cwd(), "gateway", "tools", "setup", "up.mjs"), "utf8");
  assert.doesNotMatch(upSource, /powershell|pwsh|D:\\|C:\\Users/i);
});
