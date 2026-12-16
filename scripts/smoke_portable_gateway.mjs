#!/usr/bin/env node
/**
 * End-to-end Portable Gateway ZIP pack + live boot smoke test (Node.js 22+, zero npm deps).
 *
 * Used by both GitHub Actions CI (ubuntu-latest & windows-latest) and local pre-release checks:
 *   1. Packs a lite portable ZIP via scripts/package_gateway_release.py (--skip-standalone).
 *   2. Extracts pocket-cove-gateway-<version>.zip into a clean temp dir OUTSIDE the repo.
 *   3. Verifies gateway/release-version.json, START.cmd, and docs/guides/remote-access-tailscale.md.
 *   4. Runs `node --check` on extracted gateway/main.mjs and gateway/tools/setup/lite-update.mjs.
 *   5. Boots the extracted gateway/main.mjs with an isolated temp gateway.json on an ephemeral port,
 *      verifies GET /api/health?readonly=1 (HTTP 200, ok: true) and GET /setup (HTTP 200 containing
 *      pairSuccessBanner & advancedOpsDetails), then cleanly shuts down and removes temp files.
 */

import assert from "node:assert/strict";
import { spawn, spawnSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const SCRIPT_DIR = dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = resolve(SCRIPT_DIR, "..");

function parseArgs(argv) {
  let version = "v0.0.0-ci";
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === "--version" && argv[i + 1]) {
      version = argv[++i];
    }
  }
  return { version };
}

function resolvePython() {
  const candidates = process.platform === "win32"
    ? [["python", []], ["py", ["-3"]], ["python3", []]]
    : [["python3", []], ["python", []]];
  for (const [cmd, prefix] of candidates) {
    const res = spawnSync(cmd, [...prefix, "--version"], {
      encoding: "utf8",
      stdio: ["ignore", "pipe", "pipe"],
    });
    if (res.status === 0 && /Python 3\./i.test(`${res.stdout || ""}${res.stderr || ""}`)) {
      return { cmd, prefix };
    }
  }
  throw new Error("Python 3 executable not found on PATH (tried python3/python)");
}

function runChecked(cmd, args, opts = {}) {
  const res = spawnSync(cmd, args, {
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"],
    ...opts,
  });
  if (res.status !== 0) {
    const out = `${res.stdout || ""}\n${res.stderr || ""}`.trim();
    throw new Error(`Command failed (${cmd} ${args.join(" ")}, exit ${res.status}):\n${out}`);
  }
  return res;
}

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms));
}

async function waitForControlMarker(controlPath, child, getLogs, timeoutMs = 15_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (child.exitCode !== null) {
      throw new Error(`Extracted gateway exited prematurely (code=${child.exitCode}):\n${getLogs()}`);
    }
    if (existsSync(controlPath)) {
      try {
        const marker = JSON.parse(readFileSync(controlPath, "utf8"));
        if (Number.isInteger(marker.port) && marker.port > 0 && typeof marker.token === "string" && marker.token) {
          return marker;
        }
      } catch {
        // Atomic rename race; retry briefly.
      }
    }
    await sleep(50);
  }
  throw new Error(`Timed out waiting for portable gateway control marker (${controlPath}):\n${getLogs()}`);
}

async function stopGatewayCleanly(port, controlToken, child) {
  if (child.exitCode !== null) return;
  const exited = new Promise((resolveExit) => {
    child.once("exit", () => resolveExit(true));
  });
  if (port && controlToken) {
    try {
      const stopRes = await fetch(`http://127.0.0.1:${port}/__agent_pocket/stop`, {
        method: "POST",
        headers: { "X-Pocket-Control": controlToken },
      });
      if (stopRes.ok) {
        const done = await Promise.race([exited, sleep(5000).then(() => false)]);
        if (done) return;
      }
    } catch {
      // Fall through to signal termination.
    }
  }
  try {
    child.kill("SIGTERM");
  } catch {
    // Ignore if already exited.
  }
  const doneAfterTerm = await Promise.race([exited, sleep(3000).then(() => false)]);
  if (!doneAfterTerm && child.exitCode === null) {
    try {
      child.kill("SIGKILL");
    } catch {
      // Ignore if already exited.
    }
    await Promise.race([exited, sleep(2000)]);
  }
}

async function main() {
  const startedAt = Date.now();
  const { version } = parseArgs(process.argv.slice(2));
  const expectedReleaseVersion = version.toLowerCase().startsWith("v") ? version.slice(1) : version;
  const py = resolvePython();

  // Create clean temp workspace strictly OUTSIDE the repository
  const tmpRoot = mkdtempSync(join(tmpdir(), "pocket-cove-portable-smoke-"));
  const distDir = join(tmpRoot, "dist");
  const extractDir = join(tmpRoot, "extracted");
  const stateRoot = join(tmpRoot, "state");
  const codexHome = join(stateRoot, "codex-home");
  const agyBrain = join(stateRoot, "agy-brain");

  let child = null;
  let runningPort = 0;
  let controlToken = "";

  try {
    mkdirSync(distDir, { recursive: true });
    mkdirSync(extractDir, { recursive: true });
    mkdirSync(codexHome, { recursive: true });
    mkdirSync(agyBrain, { recursive: true });

    // 1. Pack lite portable gateway ZIP
    const packScript = join(REPO_ROOT, "scripts", "package_gateway_release.py");
    runChecked(py.cmd, [
      ...py.prefix,
      "-B",
      "-X",
      "utf8",
      packScript,
      "--repo",
      REPO_ROOT,
      "--version",
      version,
      "--out-dir",
      distDir,
      "--skip-standalone",
    ]);

    const zipName = `pocket-cove-gateway-${version}.zip`;
    const zipPath = join(distDir, zipName);
    assert.ok(existsSync(zipPath) && statSync(zipPath).size > 0, `Expected non-empty ZIP at ${zipPath}`);

    // 2. Extract into clean temp directory outside repo
    runChecked(py.cmd, [
      ...py.prefix,
      "-B",
      "-X",
      "utf8",
      "-c",
      "import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])",
      zipPath,
      extractDir,
    ]);

    // 3. Assert extracted metadata and required files
    const releaseVersionPath = join(extractDir, "gateway", "release-version.json");
    assert.ok(existsSync(releaseVersionPath), "Missing gateway/release-version.json in portable ZIP");
    const releaseMeta = JSON.parse(readFileSync(releaseVersionPath, "utf8"));
    assert.equal(
      releaseMeta.releaseVersion,
      expectedReleaseVersion,
      `Expected releaseVersion=${expectedReleaseVersion}, got ${JSON.stringify(releaseMeta)}`,
    );

    const startCmdPath = join(extractDir, "START.cmd");
    const tailscaleGuidePath = join(extractDir, "docs", "guides", "remote-access-tailscale.md");
    const mainEntryPath = join(extractDir, "gateway", "main.mjs");
    const liteUpdatePath = join(extractDir, "gateway", "tools", "setup", "lite-update.mjs");

    assert.ok(existsSync(startCmdPath) && statSync(startCmdPath).isFile(), "Missing START.cmd in portable ZIP");
    assert.ok(
      existsSync(tailscaleGuidePath) && statSync(tailscaleGuidePath).isFile(),
      "Missing docs/guides/remote-access-tailscale.md in portable ZIP",
    );

    // 4. Syntax-check critical Node.js entrypoints inside extracted bundle
    runChecked(process.execPath, ["--check", mainEntryPath], { cwd: extractDir });
    runChecked(process.execPath, ["--check", liteUpdatePath], { cwd: extractDir });

    // 5. Boot real extracted gateway/main.mjs with isolated config on an ephemeral port
    const appKey = randomBytes(32).toString("hex");
    const configPath = join(stateRoot, "gateway.json");
    const configObj = {
      host: "127.0.0.1",
      port: 0,
      appKey,
      runtimeDirectory: "gateway-runtime",
      antigravityBrain: agyBrain,
      antigravityUsageSnapshot: null,
      apiPriceSync: false,
      codexStopDiscover: true,
    };
    writeFileSync(configPath, JSON.stringify(configObj, null, 2) + "\n", "utf8");

    const logs = [];
    child = spawn(process.execPath, [mainEntryPath], {
      cwd: extractDir,
      env: {
        ...process.env,
        AGENT_POCKET_CONFIG: configPath,
        CODEX_HOME: codexHome,
      },
      stdio: ["ignore", "pipe", "pipe"],
    });
    child.stdout?.on("data", (chunk) => logs.push(chunk.toString("utf8")));
    child.stderr?.on("data", (chunk) => logs.push(chunk.toString("utf8")));
    const getLogs = () => logs.join("").trim() || "(no output)";

    const controlPath = join(stateRoot, "gateway-runtime", "control.json");
    const marker = await waitForControlMarker(controlPath, child, getLogs);
    runningPort = marker.port;
    controlToken = marker.token;

    // 6. Verify live GET /api/health?readonly=1 and GET /setup
    const healthRes = await fetch(`http://127.0.0.1:${runningPort}/api/health?readonly=1`, {
      headers: { "X-Pocket-App-Key": appKey },
    });
    assert.equal(healthRes.status, 200, `Expected /api/health?readonly=1 HTTP 200, got ${healthRes.status}\n${getLogs()}`);
    const healthJson = await healthRes.json();
    assert.equal(healthJson.ok, true, `Expected /api/health?readonly=1 ok=true, got ${JSON.stringify(healthJson)}`);

    const setupRes = await fetch(`http://127.0.0.1:${runningPort}/setup`);
    assert.equal(setupRes.status, 200, `Expected /setup HTTP 200, got ${setupRes.status}\n${getLogs()}`);
    const setupHtml = await setupRes.text();
    assert.ok(setupHtml.includes("pairSuccessBanner"), "/setup HTML missing pairSuccessBanner");
    assert.ok(setupHtml.includes("advancedOpsDetails"), "/setup HTML missing advancedOpsDetails");

    // 7. Graceful shutdown
    await stopGatewayCleanly(runningPort, controlToken, child);
    child = null;

    const elapsedMs = Date.now() - startedAt;
    console.log(
      `PASS smoke_portable_gateway (version=${version}, releaseVersion=${releaseMeta.releaseVersion}, port=${runningPort}, health=200 ok=true, setup=200 [pairSuccessBanner, advancedOpsDetails], ${elapsedMs}ms)`,
    );
  } finally {
    if (child) {
      await stopGatewayCleanly(runningPort, controlToken, child);
    }
    try {
      rmSync(tmpRoot, { recursive: true, force: true, maxRetries: 10, retryDelay: 100 });
    } catch {
      // Best-effort temp cleanup.
    }
  }
}

main().catch((error) => {
  console.error("FAIL smoke_portable_gateway:", error?.stack || error?.message || error);
  process.exit(1);
});
