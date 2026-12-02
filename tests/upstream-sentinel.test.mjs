import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync } from "node:fs";
import { mkdir, mkdtemp, readdir, readFile, rm, stat, utimes, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join, relative, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { promisify } from "node:util";
import { createAgentControl } from "../gateway/create-agent-control.mjs";
import { requestLoopbackJson } from "../gateway/tools/sentinel/gateway-probe.mjs";
import { runSentinel } from "../gateway/tools/upstream-sentinel.mjs";

const execFileAsync = promisify(execFile);
const REPO_ROOT = resolve(import.meta.dirname, "..");
const SENTINEL_CLI = resolve(REPO_ROOT, "gateway/tools/upstream-sentinel.mjs");
const START_CMD = resolve(REPO_ROOT, "START.cmd");

async function listen(server) {
  await new Promise((resolveListen, rejectListen) => {
    server.once("error", rejectListen);
    server.listen(0, "127.0.0.1", () => {
      server.removeListener("error", rejectListen);
      resolveListen();
    });
  });
  return server.address().port;
}

async function createIsolatedRoot(t, prefix = "sentinel-test-") {
  const root = await mkdtemp(join(tmpdir(), prefix));
  const closers = [];
  t.after(async () => {
    for (const close of closers.reverse()) {
      try {
        await close();
      } catch {
        // Ensure temp dir cleanup still executes.
      }
    }
    await rm(root, { recursive: true, force: true, maxRetries: 10, retryDelay: 50 });
  });
  return { root, defer: (fn) => closers.push(fn) };
}

async function snapshotDirectory(root) {
  const entries = {};
  async function walk(dir) {
    const items = await readdir(dir, { withFileTypes: true });
    for (const item of items.sort((a, b) => a.name.localeCompare(b.name))) {
      const full = join(dir, item.name);
      const rel = relative(root, full).replaceAll("\\", "/");
      const info = await stat(full);
      if (item.isDirectory()) {
        entries[rel] = { type: "dir" };
        await walk(full);
      } else {
        const bytes = await readFile(full);
        const sha256 = createHash("sha256").update(bytes).digest("hex");
        entries[rel] = {
          type: "file",
          size: info.size,
          mtimeMs: Math.round(info.mtimeMs),
          sha256,
        };
      }
    }
  }
  await walk(root);
  return entries;
}

async function buildFixtureEnvironment(root, defer, {
  healthPayload,
  missingSqliteColumn = false,
  includeCompaction = true,
  corruptRollout = false,
  corruptTranscript = false,
  bridgeOnline = true,
  lsOnline = true,
  lsModels = [
    { modelId: "model-a", label: "Model A" },
    { modelId: "model-b", label: "Model B" },
  ],
  usagePayload,
  healthDelayMs = 0,
  otaVersionCode = 234,
} = {}) {
  const appKey = "SUPER_SECRET_APP_KEY_DO_NOT_LEAK_99999";
  const bridgeToken = "a1b2c3d4".repeat(8);
  const csrfToken = "CSRF_SECRET_TOKEN_DO_NOT_LEAK_777";

  const gwServer = createServer(async (req, res) => {
    if (healthDelayMs > 0) {
      await new Promise((r) => setTimeout(r, healthDelayMs));
    }
    const url = new URL(req.url, "http://127.0.0.1");
    if (url.pathname === "/api/health") {
      if (req.headers["x-pocket-app-key"] !== appKey) {
        res.writeHead(401, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ ok: false, error: "AUTH_REQUIRED" }));
        return;
      }
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify(healthPayload ?? {
        ok: true,
        app: "agent-pocket-gateway",
        version: "0.1.0-coordination.143",
        gatewayId: "gw-test-001",
        hostMode: "combined",
        sessionWritesHeld: false,
        codexNativeControl: bridgeOnline,
        adapters: {
          codex: { ready: true },
          antigravity: { ready: true },
        },
      }));
      return;
    }
    if (url.pathname === "/api/app/updates/current") {
      if (req.headers["x-pocket-app-key"] !== appKey) {
        res.writeHead(401).end();
        return;
      }
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: true, channel: "stable", versionCode: otaVersionCode }));
      return;
    }
    res.writeHead(404).end();
  });
  defer(() => new Promise((r) => { gwServer.closeAllConnections(); gwServer.close(r); }));
  const gwPort = await listen(gwServer);

  let bridgePort = 1;
  if (bridgeOnline) {
    const bridgeServer = createServer((req, res) => {
      if (req.url === "/status" && req.headers["x-pocket-probe"] === bridgeToken) {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({
          initialized: true,
          canCreate: true,
          canArchive: true,
          canInterrupt: true,
          canAnswerPending: true,
          canCompact: true,
          canResumeThread: true,
          permissionSettingsVersion: 1,
          commandPackAbi: 2,
          commandPackRevision: "pack-v2",
          commandCatalog: [{ id: "session.compact" }],
          goalCommandVersion: 1,
        }));
        return;
      }
      res.writeHead(401).end();
    });
    defer(() => new Promise((r) => { bridgeServer.closeAllConnections(); bridgeServer.close(r); }));
    bridgePort = await listen(bridgeServer);
  }

  let lsPort = 1;
  if (lsOnline) {
    const lsServer = createServer((req, res) => {
      if (
        req.method === "POST" &&
        req.url === "/exa.language_server_pb.LanguageServerService/GetCascadeModelConfigData" &&
        req.headers["x-codeium-csrf-token"] === csrfToken
      ) {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({
          clientModelConfigs: lsModels,
        }));
        return;
      }
      res.writeHead(403).end();
    });
    defer(() => new Promise((r) => { lsServer.closeAllConnections(); lsServer.close(r); }));
    lsPort = await listen(lsServer);
  }

  // Codex home fixture
  const codexHome = join(root, "codex-home");
  const sessionsDir = join(codexHome, "sessions");
  await mkdir(sessionsDir, { recursive: true });
  const rolloutPath = join(sessionsDir, "rollout-fixture.jsonl");
  const rolloutLines = [
    JSON.stringify({ type: "session_meta", timestamp: "2026-12-01T10:00:00Z", payload: { cwd: "D:/workspace/demo" } }),
    JSON.stringify({
      type: "response_item",
      timestamp: "2026-12-01T10:00:01Z",
      payload: {
        type: "message",
        role: "user",
        content: [{ type: "input_text", text: "PRIVATE_CHAT_BODY_DO_NOT_LEAK" }],
      },
    }),
    JSON.stringify({
      type: "response_item",
      timestamp: "2026-12-01T10:00:02Z",
      payload: {
        type: "function_call",
        name: "shell",
        arguments: JSON.stringify({ command: "echo SECRET_COMMAND_BODY_DO_NOT_LEAK" }),
      },
    }),
    JSON.stringify({
      type: "token_usage_record",
      timestamp: "2026-12-01T10:00:03Z",
      payload: { response_id: "resp-1", usage: { input_tokens: 100, output_tokens: 40 } },
    }),
  ];
  if (includeCompaction) {
    rolloutLines.push(JSON.stringify({
      type: "compacted",
      timestamp: "2026-12-01T10:01:00Z",
      payload: { compaction_response_id: "cmp-1", message: "PRIVATE_COMPACTION_SUMMARY" },
    }));
  }
  if (corruptRollout) {
    rolloutLines.push("{not-valid-json-complete-line");
  }
  await writeFile(rolloutPath, rolloutLines.join("\n") + "\n{\"type\":\"response_item\",\"incomplete\":");

  const dbPath = join(codexHome, "state_5.sqlite");
  const db = new DatabaseSync(dbPath);
  try {
    if (missingSqliteColumn) {
      db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY, title TEXT, updated_at INTEGER, preview TEXT, archived INTEGER)");
      db.prepare("INSERT INTO threads VALUES(?,?,?,?,?)").run("t-1", "SECRET_TITLE", 1796000000, "SECRET_PREVIEW", 0);
    } else {
      db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY, title TEXT, updated_at INTEGER, updated_at_ms INTEGER, preview TEXT, rollout_path TEXT, archived INTEGER)");
      db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?)").run(
        "t-1",
        "SECRET_TITLE",
        1796000000,
        1796000000000,
        "SECRET_PREVIEW",
        rolloutPath,
        0
      );
    }
  } finally {
    db.close();
  }

  // Codex desktop bridge files
  const bridgeDir = join(root, "codex-bridge");
  await mkdir(bridgeDir, { recursive: true });
  const controlFile = join(bridgeDir, "bridge-ready.json");
  const tokenFile = join(bridgeDir, "bridge.auth");
  await writeFile(tokenFile, bridgeToken + "\n");
  if (bridgeOnline) {
    await writeFile(controlFile, JSON.stringify({ port: bridgePort, pid: process.pid, nativePid: process.pid }));
  }

  // Antigravity fixture
  const agRoot = join(root, "antigravity");
  const agBrain = join(agRoot, "brain");
  const convLogs = join(agBrain, "conv-1", ".system_generated", "logs");
  const daemonDir = join(agRoot, "daemon");
  await mkdir(convLogs, { recursive: true });
  await mkdir(daemonDir, { recursive: true });

  const transcriptLines = [
    JSON.stringify({
      step_index: 0,
      source: "USER_EXPLICIT",
      type: "USER_INPUT",
      status: "DONE",
      content: "PRIVATE_AG_CHAT_DO_NOT_LEAK",
    }),
    JSON.stringify({
      step_index: 1,
      source: "MODEL",
      type: "PLANNER_RESPONSE",
      status: "DONE",
      content: "PRIVATE_AG_REPLY_DO_NOT_LEAK",
    }),
  ];
  if (corruptTranscript) {
    transcriptLines.push("CORRUPT_TRANSCRIPT_ROW");
  }
  await writeFile(join(convLogs, "transcript.jsonl"), transcriptLines.join("\n") + "\n{\"step_index\":2,\"truncated\":");

  const summariesDb = new DatabaseSync(join(agRoot, "conversation_summaries.db"));
  try {
    summariesDb.exec("CREATE TABLE conversation_summaries(conversation_id TEXT PRIMARY KEY, title TEXT, status TEXT, step_count INTEGER)");
    summariesDb.prepare("INSERT INTO conversation_summaries VALUES(?,?,?,?)").run("conv-1", "SECRET_AG_TITLE", "CASCADE_RUN_STATUS_IDLE", 2);
  } finally {
    summariesDb.close();
  }

  const usageSnap = join(agRoot, "cli-status-snapshot.json");
  await writeFile(usageSnap, JSON.stringify(usagePayload ?? {
    updatedAtMs: Date.now(),
    quotas: { meta: { isStale: false }, pools: [{ poolKey: "default", usedPct: 12 }] },
  }));

  if (lsOnline) {
    await writeFile(join(daemonDir, "hub_1234.json"), JSON.stringify({
      httpPort: lsPort,
      csrfToken,
      lsVersion: "2.34.0",
      pid: process.pid,
    }));
  }

  const configPath = join(root, "gateway.json");
  const rawConfig = {
    host: "127.0.0.1",
    port: gwPort,
    appKey,
    codexHome,
    codexNativeDesktop: {
      controlFile,
      tokenFile,
      sessions: ["t-1"],
    },
    antigravityBrain: agBrain,
    antigravityUsageSnapshot: usageSnap,
    antigravityAgentApi: {
      daemonDirectory: daemonDir,
      sessions: ["conv-1"],
    },
  };
  await writeFile(configPath, JSON.stringify(rawConfig, null, 2));

  return { configPath, rawConfig, appKey, bridgeToken, csrfToken, controlFile, tokenFile, codexHome, agRoot, daemonDir };
}

test("sentinel reports PASS (exit 0) for healthy gateway, Codex, and Antigravity fixtures", async (t) => {
  const { root, defer } = await createIsolatedRoot(t);
  const { configPath } = await buildFixtureEnvironment(root, defer);

  const report = await runSentinel({ configPath, timeoutMs: 2500 });
  assert.equal(report.status, "PASS");
  assert.equal(report.exitCode, 0);
  assert.equal(report.allSkipped, false);
  assert.equal(report.gateway.status, "PASS");
  assert.equal(report.gateway.sessionWritesHeld, false);
  assert.equal(report.gateway.checks.otaCurrent.status, "PASS");
  assert.equal(report.gateway.checks.otaCurrent.versionCode, 234);
  assert.equal(report.gateway.checks.handleReader.coverage, "unverified_readonly_probe");

  const codex = report.platforms.find((p) => p.id === "codex");
  const ag = report.platforms.find((p) => p.id === "antigravity");
  assert.equal(codex.status, "PASS");
  assert.equal(codex.checks.rolloutTail.compactionObserved, true);
  assert.equal(codex.checks.rolloutTail.coverage.usagePayloadObserved, true);
  assert.equal(codex.checks.rolloutTail.skippedIncompleteTrailingLine, true);
  assert.equal(codex.checks.desktopBridge.contractFields.commandPackRevision, "pack-v2");
  assert.equal(codex.checks.desktopBridge.contractFields.permissionSettingsVersion, 1);
  assert.deepEqual(codex.interruptTurn, {
    status: "declared_not_executed",
    declaredSupported: true,
    bridgeCanInterrupt: true,
    executed: false,
    note: "read-only probe; not executed",
  });

  assert.equal(ag.status, "PASS");
  assert.equal(ag.checks.transcriptTail.skippedIncompleteTrailingLine, true);
  assert.equal(ag.checks.languageServer.modelConfigCount, 2);
  assert.deepEqual(ag.interruptTurn, {
    status: "declared_not_executed",
    declaredSupported: true,
    executed: false,
    note: "read-only probe; not executed",
  });
});

test("S3: sentinel marks allSkipped=true and returns exitCode=2 when all platforms are SKIPPED", async () => {
  const report = await runSentinel({
    rawConfig: {
      port: 8899,
      appKey: "dummy-app-key-123456",
      antigravityBrain: null,
    },
    codexHome: null,
    fetchImpl: async (url) => {
      if (String(url).includes("/api/health")) {
        return new Response(JSON.stringify({
          ok: true,
          app: "agent-pocket-gateway",
          version: "0.1.0-test",
          gatewayId: "gw-skip",
          sessionWritesHeld: true,
          adapters: {},
        }), { status: 200, headers: { "Content-Type": "application/json" } });
      }
      return new Response("not found", { status: 404 });
    },
  });

  assert.equal(report.allSkipped, true);
  assert.equal(report.status, "DEGRADED");
  assert.equal(report.exitCode, 2);
  assert.equal(report.gateway.sessionWritesHeld, true);
  assert.equal(report.platforms.every((p) => p.status === "SKIPPED"), true);
});

test("P1-4 + S3: healthy Codex rollout without compaction keeps rolloutTail PASS with explicit coverage metadata", async (t) => {
  const { root, defer } = await createIsolatedRoot(t, "sentinel-no-compaction-");
  const { configPath } = await buildFixtureEnvironment(root, defer, {
    includeCompaction: false,
  });

  const report = await runSentinel({ configPath, platform: "codex", timeoutMs: 2500 });
  const codex = report.platforms.find((p) => p.id === "codex");
  assert.equal(codex.status, "PASS");
  assert.equal(codex.checks.rolloutTail.status, "PASS");
  assert.equal(codex.checks.rolloutTail.compactionObserved, false);
  assert.equal(codex.checks.rolloutTail.coverage.compactionObserved, false);
  assert.equal(report.exitCode, 0);
});

test("sentinel reports DEGRADED (exit 2) for offline desktop/LS, all-unready adapters, empty usage/models, and timeouts", async (t) => {
  const { root, defer } = await createIsolatedRoot(t);
  const { configPath } = await buildFixtureEnvironment(root, defer, {
    bridgeOnline: false,
    lsOnline: false,
    healthPayload: {
      ok: true,
      app: "agent-pocket-gateway",
      version: "0.1.0-test",
      gatewayId: "gw-unready",
      sessionWritesHeld: false,
      adapters: {
        codex: { ready: false },
        antigravity: { ready: false },
      },
    },
  });

  const report = await runSentinel({ configPath, timeoutMs: 2000 });
  assert.equal(report.status, "DEGRADED");
  assert.equal(report.exitCode, 2);
  assert.equal(report.gateway.status, "DEGRADED");
  assert.equal(report.gateway.degradedTo, "gateway.no_ready_adapters");

  const codex = report.platforms.find((p) => p.id === "codex");
  const ag = report.platforms.find((p) => p.id === "antigravity");
  assert.equal(codex.status, "DEGRADED");
  assert.ok(codex.missingEvidence.some((m) => m.includes("offline")));
  assert.equal(ag.status, "DEGRADED");
  assert.equal(ag.degradedTo, "antigravity.transcript_only");

  // Empty usage snapshot `{}` and empty `clientModelConfigs: []` MUST NOT pass as PASS
  const { root: rEmpty, defer: dEmpty } = await createIsolatedRoot(t, "sentinel-empty-ag-");
  const { configPath: cEmpty } = await buildFixtureEnvironment(rEmpty, dEmpty, {
    usagePayload: {},
    lsModels: [],
  });
  const repEmpty = await runSentinel({ configPath: cEmpty, platform: "antigravity", timeoutMs: 2000 });
  const agEmpty = repEmpty.platforms.find((p) => p.id === "antigravity");
  assert.equal(agEmpty.status, "DEGRADED");
  assert.equal(agEmpty.checks.usageSnapshot.status, "DEGRADED");
  assert.equal(agEmpty.checks.languageServer.status, "DEGRADED");
  assert.equal(agEmpty.checks.languageServer.errorKind, "empty_model_configs");
});

test("GPT Counterexample 5 (S1): WAL SQLite DB without -shm is skipped safely and creates ZERO -shm sidecar", async (t) => {
  const { root, defer } = await createIsolatedRoot(t, "sentinel-wal-guard-");
  const { configPath, codexHome, agRoot } = await buildFixtureEnvironment(root, defer);

  // Convert both Codex state_5.sqlite and Antigravity conversation_summaries.db into WAL mode,
  // write an uncommitted/uncheckpointed WAL frame, then remove -shm (simulating active WAL without shm).
  for (const dbFile of [join(codexHome, "state_5.sqlite"), join(agRoot, "conversation_summaries.db")]) {
    const db = new DatabaseSync(dbFile);
    try {
      db.exec("PRAGMA journal_mode=WAL");
      db.exec("CREATE TABLE IF NOT EXISTS wal_probe(k TEXT)");
      db.exec("INSERT INTO wal_probe VALUES('frame')");
    } finally {
      db.close();
    }
    // Synthesize a -wal file without -shm (when SQLite cleanly closes, it may remove both; create -wal explicitly and ensure no -shm)
    await writeFile(`${dbFile}-wal`, Buffer.from("WAL-SYNTHETIC-FRAME"));
    await rm(`${dbFile}-shm`, { force: true });
    assert.equal(existsSync(`${dbFile}-wal`), true);
    assert.equal(existsSync(`${dbFile}-shm`), false);
  }

  const before = await snapshotDirectory(root);
  const report = await runSentinel({ configPath, timeoutMs: 2500 });
  const after = await snapshotDirectory(root);

  assert.deepEqual(after, before, "WAL readonly guard MUST leave upstream directory 100% unchanged");
  assert.equal(existsSync(join(codexHome, "state_5.sqlite-shm")), false, "Codex -shm MUST NOT be created");
  assert.equal(existsSync(join(agRoot, "conversation_summaries.db-shm")), false, "Antigravity -shm MUST NOT be created");

  const codex = report.platforms.find((p) => p.id === "codex");
  const ag = report.platforms.find((p) => p.id === "antigravity");
  assert.equal(codex.checks.sqliteSchema.coverage, "unverified_wal_readonly_guard");
  assert.equal(codex.checks.sqliteSchema.reason, "sqlite.wal_without_shm_readonly_guard");
  assert.equal(ag.checks.summariesDb.coverage, "unverified_wal_readonly_guard");
  assert.equal(ag.checks.summariesDb.reason, "sqlite.wal_without_shm_readonly_guard");
});

test("GPT Counterexample 6 (S2): delayed JSON body (240ms vs 100ms timeout) aborts cleanly on timeout", async (t) => {
  const { defer } = await createIsolatedRoot(t, "sentinel-body-timeout-");
  const slowBodyServer = createServer((_req, res) => {
    // Immediately flush HTTP 200 headers, then delay the JSON body by 240ms!
    res.writeHead(200, { "Content-Type": "application/json" });
    res.write("{\"ok\":true,");
    const timer = setTimeout(() => {
      if (!res.destroyed) {
        res.end("\"version\":\"slow\"}");
      }
    }, 240);
    timer.unref();
  });
  defer(() => new Promise((r) => { slowBodyServer.closeAllConnections(); slowBodyServer.close(r); }));
  const port = await listen(slowBodyServer);

  const started = Date.now();
  await assert.rejects(
    requestLoopbackJson(`http://127.0.0.1:${port}/api/health?readonly=1`, { timeoutMs: 100 }),
    (err) => err?.name === "TimeoutError" || err?.code === "ETIMEDOUT"
  );
  const elapsed = Date.now() - started;
  assert.ok(elapsed < 220, `expected abort near 100ms, got ${elapsed}ms`);

  // Also test through runSentinel end-to-end
  const report = await runSentinel({
    rawConfig: { port, appKey: "dummy-key", antigravityBrain: null },
    codexHome: null,
    timeoutMs: 100,
  });
  assert.equal(report.gateway.status, "DEGRADED");
  assert.equal(report.gateway.errorKind, "timeout");
});

test("S1 Real Assembled Gateway: GET /api/health?readonly=1 creates ZERO .verified sidecar file", async (t) => {
  const { root, defer } = await createIsolatedRoot(t, "sentinel-real-gw-readonly-");
  const codexHome = join(root, "codex-home");
  const stateDir = join(root, "state");
  const bridgeDir = join(root, "bridge");
  await Promise.all([
    mkdir(codexHome, { recursive: true }),
    mkdir(stateDir, { recursive: true }),
    mkdir(bridgeDir, { recursive: true }),
  ]);

  const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
  try {
    db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY, title TEXT, updated_at INTEGER, updated_at_ms INTEGER, preview TEXT, rollout_path TEXT, archived INTEGER)");
    db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?)").run("t-1", "Test", 1796000000, 1796000000000, "p", "", 0);
  } finally {
    db.close();
  }

  const bridgeToken = "f0e1d2c3".repeat(8);
  const bridgeServer = createServer((req, res) => {
    if (req.url === "/status" && req.headers["x-pocket-probe"] === bridgeToken) {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ initialized: true, canCreate: true, canInterrupt: true, canAnswerPending: true }));
      return;
    }
    res.writeHead(401).end();
  });
  defer(() => new Promise((r) => { bridgeServer.closeAllConnections(); bridgeServer.close(r); }));
  const bridgePort = await listen(bridgeServer);

  const controlFile = join(bridgeDir, "bridge-ready.json");
  const tokenFile = join(bridgeDir, "bridge.auth");
  await writeFile(tokenFile, bridgeToken + "\n");

  const appKey = "real-assembled-gateway-key-1234";
  const gw = await createAgentControl({
    host: "127.0.0.1",
    port: 0,
    appKey,
    stateDir,
    pendingPollMs: 60_000,
    codexExe: process.execPath,
    codexHome,
    codexNativeDesktop: { controlFile, tokenFile, sessions: ["t-1"] },
    antigravityBrain: stateDir,
    antigravityUsageSnapshot: null,
  });
  defer(() => gw.close());
  const gwPort = await listen(gw.server);

  // Allow startup initial pending poll to settle while bridge controlFile is still absent (cold bridge).
  await new Promise((r) => setTimeout(r, 50));

  // Now register a newly started desktop bridge (owner change / cold bridge coming online).
  await writeFile(controlFile, JSON.stringify({ port: bridgePort, pid: process.pid, nativePid: process.pid }));
  assert.equal(existsSync(controlFile + ".verified"), false);

  // 1. Read-only probe GET /api/health?readonly=1 MUST succeed and create ZERO .verified sidecar!
  const res = await requestLoopbackJson(`http://127.0.0.1:${gwPort}/api/health?readonly=1`, {
    headers: { "X-Pocket-App-Key": appKey },
    timeoutMs: 2500,
  });
  assert.equal(res.status, 200);
  assert.equal(res.json.ok, true);
  assert.equal(res.json.codexNativeControl, true);
  assert.equal(
    existsSync(controlFile + ".verified"),
    false,
    "/api/health?readonly=1 MUST NOT write Codex bridge .verified sidecar"
  );

  // 2. Contrast check: normal GET /api/health (without readonly=1) retains backward-compatible .verified caching.
  const normalRes = await requestLoopbackJson(`http://127.0.0.1:${gwPort}/api/health`, {
    headers: { "X-Pocket-App-Key": appKey },
    timeoutMs: 2500,
  });
  assert.equal(normalRes.status, 200);
  assert.equal(normalRes.json.codexNativeControl, true);
  assert.equal(existsSync(controlFile + ".verified"), true);
});

test("P1-3 + S4: Antigravity finds newest transcript past 128 unsorted dirs, sanitizes keys, and blocks unverified listeners", async (t) => {
  const { root, defer } = await createIsolatedRoot(t, "sentinel-ag-150-");
  const { configPath, agRoot, daemonDir, rawConfig } = await buildFixtureEnvironment(root, defer);

  // Create 150 older directories + 1 newest directory named zzz-newest-151
  const agBrain = join(agRoot, "brain");
  const oldTime = new Date(Date.now() - 3600_000);
  const newestTime = new Date(Date.now() + 10_000);
  for (let i = 0; i < 150; i += 1) {
    const dir = join(agBrain, `000-conv-${String(i).padStart(3, "0")}`, ".system_generated", "logs");
    await mkdir(dir, { recursive: true });
    const f = join(dir, "transcript.jsonl");
    await writeFile(f, JSON.stringify({ step_index: 0, type: "USER_INPUT", status: "DONE" }) + "\n");
    await utimes(f, oldTime, oldTime);
  }
  const newestLogs = join(agBrain, "zzz-conv-newest", ".system_generated", "logs");
  await mkdir(newestLogs, { recursive: true });
  const newestFile = join(newestLogs, "transcript.jsonl");
  // Include dangerous upstream event names like "toString" and "constructor" -> MUST count in unknownCount, NOT become JSON keys!
  await writeFile(
    newestFile,
    [
      JSON.stringify({ step_index: 0, type: "USER_INPUT", status: "DONE" }),
      JSON.stringify({ step_index: 1, type: "toString", status: "DONE" }),
      JSON.stringify({ step_index: 2, type: "constructor", status: "DONE" }),
      JSON.stringify({ step_index: 3, type: "CUSTOM_UPSTREAM_EVENT", status: "DONE" }),
    ].join("\n") + "\n"
  );
  await utimes(newestFile, newestTime, newestTime);

  const report = await runSentinel({ configPath, platform: "antigravity", timeoutMs: 2500 });
  const ag = report.platforms.find((p) => p.id === "antigravity");
  assert.equal(ag.status, "PASS");
  assert.ok(ag.checks.transcriptTail.conversationDirsScanned >= 151);
  assert.equal(ag.checks.transcriptTail.unknownCount, 3);
  assert.equal(Object.hasOwn(ag.checks.transcriptTail.recordTypeCounts, "toString"), false);
  assert.equal(Object.hasOwn(ag.checks.transcriptTail.recordTypeCounts, "constructor"), false);
  assert.equal(Object.hasOwn(ag.checks.transcriptTail.recordTypeCounts, "CUSTOM_UPSTREAM_EVENT"), false);

  // S4: Listener identity mismatch MUST skip credentialed request (zero requests sent with CSRF token!)
  let receivedCredRequests = 0;
  const spyLs = createServer((_req, res) => {
    receivedCredRequests += 1;
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ clientModelConfigs: [{ modelId: "m1" }] }));
  });
  defer(() => new Promise((r) => { spyLs.closeAllConnections(); spyLs.close(r); }));
  const spyPort = await listen(spyLs);

  const daemonMismatch = join(root, "daemon-mismatch");
  await mkdir(daemonMismatch, { recursive: true });
  await writeFile(join(daemonMismatch, "hub_9999.json"), JSON.stringify({
    httpPort: spyPort,
    csrfToken: "DO_NOT_SEND_TO_UNVERIFIED_LISTENER",
    lsVersion: "2.34.0",
    pid: process.pid,
  }));

  const mismatchRep = await runSentinel({
    rawConfig: {
      ...rawConfig,
      antigravityAgentApi: { daemonDirectory: daemonMismatch, sessions: ["conv-1"] },
    },
    platform: "antigravity",
    verifyListenerPidFn: async () => ({ verified: false, reason: "listener_pid_mismatch" }),
  });
  const agMismatch = mismatchRep.platforms.find((p) => p.id === "antigravity");
  assert.equal(receivedCredRequests, 0, "credentialed LS probe MUST NOT be sent when listener PID fails verification");
  assert.equal(agMismatch.checks.languageServer.status, "DEGRADED");
  assert.equal(agMismatch.checks.languageServer.errorKind, "listener_pid_mismatch");
});

test("sentinel reports BROKEN (exit 1) when /api/health lacks sessionWritesHeld, SQLite schema drifts, or JSONL is corrupt", async (t) => {
  const { root: r1, defer: d1 } = await createIsolatedRoot(t, "sentinel-broken-health-");
  const { configPath: c1 } = await buildFixtureEnvironment(r1, d1, {
    healthPayload: {
      ok: true,
      app: "agent-pocket-gateway",
      version: "0.1.0-broken",
      gatewayId: "gw-1",
      writeHold: false,
      adapters: {},
    },
  });
  const rep1 = await runSentinel({ configPath: c1 });
  assert.equal(rep1.status, "BROKEN");
  assert.equal(rep1.exitCode, 1);
  assert.equal(rep1.gateway.status, "BROKEN");
  assert.equal(rep1.gateway.brokenLayer, "gateway.health_contract");
  assert.ok(rep1.gateway.missingFields.includes("sessionWritesHeld"));

  const { root: r2, defer: d2 } = await createIsolatedRoot(t, "sentinel-broken-sqlite-");
  const { configPath: c2 } = await buildFixtureEnvironment(r2, d2, { missingSqliteColumn: true });
  const rep2 = await runSentinel({ configPath: c2, platform: "codex" });
  assert.equal(rep2.status, "BROKEN");
  assert.equal(rep2.exitCode, 1);
  const codex2 = rep2.platforms.find((p) => p.id === "codex");
  assert.equal(codex2.status, "BROKEN");
  assert.equal(codex2.brokenLayer, "codex.sqlite_schema");
  assert.ok(codex2.checks.sqliteSchema.missingColumns.includes("rollout_path"));

  const { root: r3, defer: d3 } = await createIsolatedRoot(t, "sentinel-broken-jsonl-");
  const { configPath: c3 } = await buildFixtureEnvironment(r3, d3, { corruptTranscript: true });
  const rep3 = await runSentinel({ configPath: c3, platform: "antigravity" });
  assert.equal(rep3.status, "BROKEN");
  assert.equal(rep3.exitCode, 1);
  const ag3 = rep3.platforms.find((p) => p.id === "antigravity");
  assert.equal(ag3.status, "BROKEN");
  assert.equal(ag3.brokenLayer, "antigravity.transcript_contract");
});

test("GPT Counterexample 1: sentinel CLI leaves external filesystem 100% unchanged and leaks zero secrets or chat/command text", async (t) => {
  const { root, defer } = await createIsolatedRoot(t, "sentinel-readonly-");
  const { configPath, appKey, bridgeToken, csrfToken, controlFile } = await buildFixtureEnvironment(root, defer);

  const before = await snapshotDirectory(root);

  const { stdout, stderr } = await execFileAsync(
    process.execPath,
    [SENTINEL_CLI, "--json", "--config", configPath, "--timeout-ms", "2500"],
    { cwd: REPO_ROOT, windowsHide: true }
  );
  const filteredStderr = stderr
    .split(/\r?\n/)
    .filter((line) => {
      const trimmed = line.trim();
      return trimmed !== ""
        && !/^\(node:\d+\)\s+ExperimentalWarning:\s+SQLite\b/.test(trimmed)
        && !/^\(Use `node --trace-warnings \.\.\.` to show where the warning was created\)$/.test(trimmed);
    })
    .join("\n");
  assert.equal(filteredStderr, "");

  const after = await snapshotDirectory(root);
  assert.deepEqual(after, before, "sentinel MUST NOT create, touch, or mutate any file");
  assert.equal(existsSync(controlFile + ".verified"), false, "sentinel MUST NOT write Codex .verified cache");

  const parsed = JSON.parse(stdout);
  assert.equal(parsed.status, "PASS");
  assert.equal(parsed.exitCode, 0);

  for (const secret of [
    appKey,
    bridgeToken,
    csrfToken,
    "PRIVATE_CHAT_BODY_DO_NOT_LEAK",
    "SECRET_COMMAND_BODY_DO_NOT_LEAK",
    "PRIVATE_COMPACTION_SUMMARY",
    "PRIVATE_AG_CHAT_DO_NOT_LEAK",
    "PRIVATE_AG_REPLY_DO_NOT_LEAK",
    "SECRET_TITLE",
    "SECRET_PREVIEW",
    "SECRET_AG_TITLE",
  ]) {
    assert.equal(stdout.includes(secret), false, `sentinel --json leaked sensitive value: ${secret}`);
  }

  if (process.platform === "win32") {
    const setupOut = await execFileAsync(
      "cmd.exe",
      ["/d", "/c", START_CMD, "--sentinel", "--json", "--config", configPath],
      { cwd: REPO_ROOT, windowsHide: true }
    );
    const setupParsed = JSON.parse(setupOut.stdout);
    assert.equal(setupParsed.status, "PASS");
    assert.equal(setupParsed.exitCode, 0);
    assert.deepEqual(await snapshotDirectory(root), before);
  }
});

test("GPT Counterexample 2: mid-run test failure still removes large synthetic PNG temp fixture dir cleanly", async (t) => {
  const { root: sandbox } = await createIsolatedRoot(t, "sentinel-counterexample2-");
  const markerFile = join(sandbox, "created-temp-dir.txt");
  const failingTestScript = join(sandbox, "midrun-throw.test.mjs");

  await writeFile(failingTestScript, `
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";

test("simulated mid-run failure after creating synthetic PNG fixtures", async (t) => {
  const base = ${JSON.stringify(sandbox)};
  const root = await mkdtemp(join(base, "media-"));
  const closers = [];
  t.after(async () => {
    for (const close of closers.reverse()) {
      try { await close(); } catch {}
    }
    await rm(root, { recursive: true, force: true, maxRetries: 10, retryDelay: 50 });
  });

  await writeFile(${JSON.stringify(markerFile)}, root, "utf8");
  const assets = join(root, "artifacts");
  await mkdir(assets, { recursive: true });
  const payload = Buffer.alloc(2 * 1024 * 1024, 0x89);
  for (let i = 0; i < 3; i++) {
    await writeFile(join(assets, "img-" + i + ".png"), payload);
  }
  const db = new DatabaseSync(join(root, "state.sqlite"));
  closers.push(() => db.close());
  db.exec("CREATE TABLE kv(k TEXT PRIMARY KEY, v TEXT)");

  const srv = createServer((_req, res) => res.end("ok"));
  await new Promise((r) => srv.listen(0, "127.0.0.1", r));
  closers.push(() => new Promise((r) => { srv.closeAllConnections(); srv.close(r); }));

  throw new Error("INTENTIONAL_MID_RUN_FAILURE");
});
`);

  let failedAsExpected = false;
  try {
    await execFileAsync(process.execPath, [failingTestScript], { windowsHide: true });
  } catch (err) {
    failedAsExpected = err.code !== 0;
  }
  assert.equal(failedAsExpected, true, "simulated mid-run throw test must exit non-zero");

  const createdTempDir = (await readFile(markerFile, "utf8")).trim();
  assert.ok(createdTempDir.startsWith(sandbox));
  assert.equal(
    existsSync(createdTempDir),
    false,
    `exclusive temp fixture dir must be deleted even after mid-run failure: ${createdTempDir}`
  );
});
