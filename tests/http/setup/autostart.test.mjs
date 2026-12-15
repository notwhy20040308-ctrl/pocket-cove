import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import { existsSync } from "node:fs";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import {
  LINUX_SYSTEMD_UNIT,
  MACOS_LAUNCH_AGENT_LABEL,
  WINDOWS_TASK_NAME,
  applyAutostart,
  buildLinuxSystemdUnit,
  buildMacLaunchAgentPlist,
  buildWindowsTaskXml,
  buildWindowsVbsLauncher,
  inspectAutostart,
} from "../../../gateway/tools/setup/autostart.mjs";
import { runAutostart } from "../../../gateway/tools/setup/autostart-runner.mjs";
import { attachLanListener } from "../../../gateway/host.mjs";
import { createNativeConnection } from "../../../gateway/adapters/antigravity/native-connection.mjs";
import { rawLoopbackRequest, startIsolatedGateway } from "./setup-fixture.mjs";

async function makeTempConfig(t, overrides = {}) {
  const dir = await mkdtemp(join(tmpdir(), "pocket-cove-autostart-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));
  const stateDir = join(dir, "runtime");
  await mkdir(stateDir, { recursive: true });
  const configPath = join(dir, "gateway.json");
  await writeFile(
    configPath,
    JSON.stringify({ host: "127.0.0.1", port: 18899, appKey: "A".repeat(32), runtimeDirectory: "runtime", ...overrides }, null, 2),
    "utf8",
  );
  return { dir, stateDir, configPath };
}

test("autostart Windows: writes UTF-16LE VBS launcher, creates/queries/deletes schtasks without PowerShell", async (t) => {
  const { stateDir, configPath } = await makeTempConfig(t);
  let taskExists = false;
  let capturedXml = "";
  const calls = [];

  const execFileImpl = (file, args, _opts, cb) => {
    calls.push({ file, args });
    assert.equal(file, "schtasks.exe");
    if (args[0] === "/query") {
      if (!taskExists) {
        const err = new Error("ERROR: The system cannot find the file specified.");
        err.code = 1;
        cb(err, Buffer.from(""), Buffer.from("ERROR: The system cannot find the file specified."));
        return;
      }
      cb(null, Buffer.from(`TaskName: \\${WINDOWS_TASK_NAME}\r\nScheduled Task State: Enabled\r\n`), Buffer.from(""));
      return;
    }
    if (args[0] === "/create") {
      const xmlIdx = args.indexOf("/xml");
      assert.ok(xmlIdx > 0, "schtasks /create must use /xml");
      readFile(args[xmlIdx + 1]).then((buf) => {
        assert.equal(buf[0], 0xff);
        assert.equal(buf[1], 0xfe);
        capturedXml = buf.subarray(2).toString("utf16le");
        taskExists = true;
        cb(null, Buffer.from("SUCCESS"), Buffer.from(""));
      }, (err) => cb(err));
      return;
    }
    if (args[0] === "/delete") {
      taskExists = false;
      cb(null, Buffer.from("SUCCESS"), Buffer.from(""));
      return;
    }
    cb(new Error(`Unexpected schtasks args: ${args.join(" ")}`));
  };

  const initial = await inspectAutostart({ configPath, stateDir, platform: "win32", execFileImpl });
  assert.equal(initial.supported, true);
  assert.equal(initial.enabled, false);
  assert.equal(initial.mechanism, "windows-task-scheduler");

  const enabledRes = await applyAutostart({
    enabled: true,
    configPath,
    stateDir,
    platform: "win32",
    execFileImpl,
    nodeExe: "C:\\Program Files\\nodejs\\node.exe",
    runnerPath: "C:\\PocketCove\\gateway\\tools\\setup\\autostart-runner.mjs",
  });
  assert.equal(enabledRes.applied, true);
  assert.equal(enabledRes.autostart.enabled, true);

  const vbsPath = join(stateDir, "autostart-launch.vbs");
  assert.equal(existsSync(vbsPath), true);
  const vbsBuf = await readFile(vbsPath);
  assert.equal(vbsBuf[0], 0xff);
  assert.equal(vbsBuf[1], 0xfe);
  const vbsText = vbsBuf.subarray(2).toString("utf16le");
  assert.match(vbsText, /WScript\.Shell/);
  assert.match(vbsText, /autostart-runner\.mjs/);
  assert.ok(!/powershell/i.test(vbsText), "must never invoke PowerShell");
  assert.match(capturedXml, /<LogonTrigger>/);
  assert.match(capturedXml, /<Command>wscript\.exe<\/Command>/);
  assert.ok(!/powershell/i.test(capturedXml), "task XML must never invoke PowerShell");

  const disabledRes = await applyAutostart({ enabled: false, configPath, stateDir, platform: "win32", execFileImpl });
  assert.equal(disabledRes.applied, true);
  assert.equal(disabledRes.autostart.enabled, false);
  assert.equal(existsSync(vbsPath), false);
});

test("autostart macOS & Linux: manages LaunchAgent plist and systemd user unit cleanly", async (t) => {
  const { dir, stateDir, configPath } = await makeTempConfig(t);
  const homeDir = join(dir, "home");
  await mkdir(homeDir, { recursive: true });

  // macOS
  const macCalls = [];
  const macExec = (file, args, _opts, cb) => {
    macCalls.push([file, ...args]);
    cb(null, "", "");
  };
  const macOn = await applyAutostart({
    enabled: true,
    configPath,
    stateDir,
    platform: "darwin",
    homeDir,
    execFileImpl: macExec,
  });
  assert.equal(macOn.applied, true);
  assert.equal(macOn.autostart.enabled, true);
  const plistPath = join(homeDir, "Library", "LaunchAgents", `${MACOS_LAUNCH_AGENT_LABEL}.plist`);
  const plistText = await readFile(plistPath, "utf8");
  assert.match(plistText, /<key>RunAtLoad<\/key>\s*<true\/>/);
  assert.match(plistText, /<key>KeepAlive<\/key>\s*<false\/>/);

  const macOff = await applyAutostart({
    enabled: false,
    configPath,
    stateDir,
    platform: "darwin",
    homeDir,
    execFileImpl: macExec,
  });
  assert.equal(macOff.applied, true);
  assert.equal(macOff.autostart.enabled, false);
  assert.equal(existsSync(plistPath), false);

  // Linux
  let unitEnabled = false;
  const linuxExec = (file, args, _opts, cb) => {
    assert.equal(file, "systemctl");
    if (args.includes("enable")) unitEnabled = true;
    if (args.includes("disable")) unitEnabled = false;
    if (args.includes("is-enabled")) {
      if (unitEnabled) cb(null, "enabled\n", "");
      else cb(Object.assign(new Error("disabled"), { code: 1 }), "disabled\n", "");
      return;
    }
    cb(null, "", "");
  };
  const linOn = await applyAutostart({
    enabled: true,
    configPath,
    stateDir,
    platform: "linux",
    homeDir,
    execFileImpl: linuxExec,
  });
  assert.equal(linOn.applied, true);
  assert.equal(linOn.autostart.enabled, true);
  const unitPath = join(homeDir, ".config", "systemd", "user", LINUX_SYSTEMD_UNIT);
  assert.match(await readFile(unitPath, "utf8"), /WantedBy=default\.target/);

  const linOff = await applyAutostart({
    enabled: false,
    configPath,
    stateDir,
    platform: "linux",
    homeDir,
    execFileImpl: linuxExec,
  });
  assert.equal(linOff.applied, true);
  assert.equal(linOff.autostart.enabled, false);
  assert.equal(existsSync(unitPath), false);

  // Pure builder smoke checks
  assert.match(buildWindowsVbsLauncher({ nodeExe: "node.exe", runnerPath: "r.mjs", configPath }), /--config/);
  assert.match(buildWindowsTaskXml({ vbsPath: "a.vbs" }), /<Delay>PT10S<\/Delay>/);
  assert.match(buildMacLaunchAgentPlist({ nodeExe: "/usr/local/bin/node", runnerPath: "/app/r.mjs", configPath }), /com\.pocketcove\.gateway/);
  assert.match(buildLinuxSystemdUnit({ nodeExe: "/usr/bin/node", runnerPath: "/app/r.mjs", configPath }), /Type=oneshot/);
});

test("autostart-runner: skips release-pending/already-running and spawns detached when offline", async (t) => {
  const { dir, configPath } = await makeTempConfig(t);
  const fakeEntry = join(dir, "main.mjs");
  await writeFile(fakeEntry, "// dummy\n", "utf8");

  // 1. release-pending.json guard
  const pending = join(dir, "release-pending.json");
  await writeFile(pending, "{}\n", "utf8");
  const rPending = await runAutostart({
    configPath,
    fallbackEntry: fakeEntry,
    probe: async () => null,
    spawnImpl: () => { throw new Error("must not spawn during pending release"); },
  });
  assert.equal(rPending.ok, true);
  assert.equal(rPending.action, "skipped_release_pending");
  await rm(pending, { force: true });

  // 2. already running guard
  const rRunning = await runAutostart({
    configPath,
    fallbackEntry: fakeEntry,
    probe: async () => ({ status: 200, body: { ok: true, version: "0.1.0-test" } }),
    spawnImpl: () => { throw new Error("must not spawn when healthy"); },
  });
  assert.equal(rRunning.ok, true);
  assert.equal(rRunning.action, "already_running");

  // 3. offline -> spawns detached and waits for health
  let spawned = 0;
  let probes = 0;
  const rStarted = await runAutostart({
    configPath,
    timeoutMs: 3000,
    fallbackEntry: fakeEntry,
    probe: async () => {
      probes += 1;
      return probes >= 2 ? { status: 200, body: { ok: true, version: "0.1.0-test" } } : null;
    },
    spawnImpl: (exe, args, opts) => {
      spawned += 1;
      assert.equal(args[0], fakeEntry);
      assert.equal(opts.detached, true);
      assert.equal(opts.windowsHide, true);
      return { unref() {} };
    },
  });
  assert.equal(rStarted.ok, true);
  assert.equal(rStarted.action, "started");
  assert.equal(spawned, 1);
});

test("setup API & HTML: exposes autostart state, enforces auth/origin/validation, and toggles live", async (t) => {
  let enabledState = false;
  const customProvider = {
    ...(await import("../../../gateway/tools/setup/setup-provider.mjs")).defaultSetupProvider,
    inspectFirewall: async ({ port }) => ({
      supported: true, platform: "win32", port, status: "allowed",
      ruleName: `Pocket Cove Gateway ${port}`, managedRulePresent: true, portAllowed: true, customBlockNotice: false,
    }),
    inspectAutostart: async ({ configPath }) => ({
      supported: Boolean(configPath),
      enabled: enabledState,
      platform: "win32",
      mechanism: "windows-task-scheduler",
      taskName: WINDOWS_TASK_NAME,
    }),
    applyAutostart: async ({ enabled }) => {
      enabledState = enabled;
      return {
        applied: true,
        autostart: {
          supported: true,
          enabled: enabledState,
          platform: "win32",
          mechanism: "windows-task-scheduler",
          taskName: WINDOWS_TASK_NAME,
        },
      };
    },
  };

  const { port, setupToken } = await startIsolatedGateway(t, { customSetupProvider: customProvider });
  const origin = `http://127.0.0.1:${port}`;

  // Page HTML contains autostart tile & localized text
  const page = await rawLoopbackRequest({ port, path: "/setup" });
  assert.equal(page.status, 200);
  assert.match(page.text, /id="autostartTile"/);
  assert.match(page.text, /id="autostartToggleBtn"/);
  assert.match(page.text, /开机自启动/);
  assert.match(page.text, /Start on Login/);

  // State exposes autostart
  const st1 = await rawLoopbackRequest({ port, path: "/__agent_pocket/setup/state", headers: { "X-Pocket-Setup-Token": setupToken } });
  assert.equal(st1.status, 200);
  assert.equal(st1.json.autostart.supported, true);
  assert.equal(st1.json.autostart.enabled, false);

  // Rejects missing auth, bad origin, invalid body
  const unauth = await rawLoopbackRequest({ port, method: "POST", path: "/__agent_pocket/setup/autostart", body: { enabled: true } });
  assert.equal(unauth.status, 401);

  const badOrigin = await rawLoopbackRequest({
    port, method: "POST", path: "/__agent_pocket/setup/autostart",
    headers: { "X-Pocket-Setup-Token": setupToken, Origin: "https://evil.example" },
    body: { enabled: true },
  });
  assert.equal(badOrigin.status, 403);

  const badBody = await rawLoopbackRequest({
    port, method: "POST", path: "/__agent_pocket/setup/autostart",
    headers: { "X-Pocket-Setup-Token": setupToken, Origin: origin },
    body: { enabled: "yes" },
  });
  assert.equal(badBody.status, 422);

  // Toggle ON -> OFF
  const onRes = await rawLoopbackRequest({
    port, method: "POST", path: "/__agent_pocket/setup/autostart",
    headers: { "X-Pocket-Setup-Token": setupToken, Origin: origin },
    body: { enabled: true },
  });
  assert.equal(onRes.status, 200);
  assert.equal(onRes.json.applied, true);
  assert.equal(onRes.json.autostart.enabled, true);

  const offRes = await rawLoopbackRequest({
    port, method: "POST", path: "/__agent_pocket/setup/autostart",
    headers: { "X-Pocket-Setup-Token": setupToken, Origin: origin },
    body: { enabled: false },
  });
  assert.equal(offRes.status, 200);
  assert.equal(offRes.json.applied, true);
  assert.equal(offRes.json.autostart.enabled, false);
});

test("host attachLanListener: survives EADDRNOTAVAIL, retries until available, and cleans up on close", async () => {
  const primary = new EventEmitter();
  primary.listeners = () => [() => {}];

  let attempts = 0;
  let closedCount = 0;
  const logs = [];
  const createListener = () => {
    const fake = new EventEmitter();
    fake.listen = (_port, _host, cb) => {
      attempts += 1;
      if (attempts < 3) {
        const err = new Error("listen EADDRNOTAVAIL");
        err.code = "EADDRNOTAVAIL";
        queueMicrotask(() => fake.emit("error", err));
      } else {
        queueMicrotask(() => cb());
      }
    };
    fake.close = () => { closedCount += 1; };
    fake.closeAllConnections = () => {};
    return fake;
  };

  const handle = await attachLanListener(primary, {
    lanHost: "10.0.0.42",
    port: 18899,
    retryMs: 25,
    createListener,
    log: (m) => logs.push(m),
  });
  assert.equal(handle.bound, false, "initial bind deferred instead of crashing primary server");
  assert.equal(logs.length, 1);

  // Wait for background retry to succeed on attempt 3
  await new Promise((r) => setTimeout(r, 120));
  assert.equal(attempts, 3);
  assert.ok(logs.some((m) => m.includes("attached on 10.0.0.42:18899")));

  primary.emit("close");
  assert.ok(closedCount >= 1);

  // Non-EADDRNOTAVAIL error (e.g. EADDRINUSE) still rejects immediately
  const primary2 = new EventEmitter();
  primary2.listeners = () => [() => {}];
  await assert.rejects(
    () => attachLanListener(primary2, {
      lanHost: "10.0.0.42",
      port: 18899,
      createListener: () => {
        const fake = new EventEmitter();
        fake.listen = () => {
          const err = new Error("listen EADDRINUSE");
          err.code = "EADDRINUSE";
          queueMicrotask(() => fake.emit("error", err));
        };
        fake.close = () => {};
        return fake;
      },
      log: () => {},
    }),
    (err) => err?.code === "EADDRINUSE",
  );
});

test("antigravity native-connection: treats EPERM from process.kill(pid, 0) as alive elevated hub", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "pocket-cove-ag-eperm-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));

  const mockHub = createServer((req, res) => {
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ homeDirPath: dir, workspaceInfos: [] }));
  });
  await new Promise((r) => mockHub.listen(0, "127.0.0.1", r));
  t.after(() => mockHub.close());
  const hubPort = mockHub.address().port;

  const elevatedPid = 999999;
  await writeFile(
    join(dir, `hub_${hubPort}.json`),
    JSON.stringify({ pid: elevatedPid, httpPort: hubPort, csrfToken: "test-csrf", lsVersion: "2.40.0" }),
    "utf8",
  );

  const origKill = process.kill;
  process.kill = (pid, sig) => {
    if (pid === elevatedPid && sig === 0) {
      const err = new Error("operation not permitted");
      err.code = "EPERM";
      throw err;
    }
    return origKill.call(process, pid, sig);
  };
  t.after(() => { process.kill = origKill; });

  const conn = createNativeConnection({ daemonDirectory: dir });
  const eps = await conn.endpoints();
  assert.equal(eps.length, 1);
  assert.equal(eps[0].pid, elevatedPid);
  assert.equal(eps[0].httpPort, hubPort);
});
