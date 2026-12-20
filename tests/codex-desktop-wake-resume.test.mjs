import { tmpdir } from "node:os";
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
import { once } from "node:events";
import { mkdir, mkdtemp, readFile, unlink, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { codexDesktop } from "../gateway/adapters/codex/desktop.mjs";
import { desktopControl } from "../gateway/adapters/codex/native-control.mjs";
import { codexSessionCommands } from "../gateway/adapters/codex/session-commands.mjs";

const evidence = process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-evidence");
const bridgeScript = fileURLToPath(new URL("../gateway/tools/codex-desktop-control/stdio-bridge.mjs", import.meta.url));
const threadA = "11111111-1111-4111-8111-111111111111";
const threadOther = "22222222-2222-4222-8222-222222222222";

async function waitForStatus(client, predicate, tries = 60, intervalMs = 25) {
  let latest;
  for (let i = 0; i < tries; i++) {
    latest = await client.status().catch(() => undefined);
    if (latest && predicate(latest)) return latest;
    await delay(intervalMs);
  }
  return latest;
}

test("ISS-055 uninitialized short-lived stdio-bridge never overwrites or deletes the live bridge marker, and the live bridge self-heals", { timeout: 15000 }, async (t) => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "iss055-bridge-marker-"));
  const token = randomBytes(32).toString("hex");
  const tokenFile = join(root, "bridge.auth");
  const controlFile = join(root, "bridge-ready.json");
  await Promise.all([
    writeFile(tokenFile, token),
    writeFile(join(root, "sessions.json"), JSON.stringify([threadA])),
  ]);

  const mockNative = join(root, "mock-native.mjs");
  await writeFile(mockNative, [
    'import { createInterface } from "node:readline";',
    'if (process.argv.includes("--short-lived")) { process.exit(0); }',
    'createInterface({ input: process.stdin }).on("line", line => {',
    '  const { id, method, params } = JSON.parse(line); if (!id) return;',
    '  const result = method === "initialize" ? { userAgent: "iss055-fixture" } : { method, params };',
    '  process.stdout.write(JSON.stringify({ id, result }) + "\\n");',
    '});',
  ].join("\n"));

  const env = {
    ...process.env,
    CODEX_HOME: join(root, "home"),
    POCKET_PROBE_ROOT: root,
    POCKET_PROBE_MODE: "desktop",
    POCKET_PROBE_CODEX: process.execPath,
    POCKET_PROBE_READY_GUARD_MS: "80",
  };

  const mainBridge = spawn(process.execPath, [bridgeScript, mockNative], {
    windowsHide: true,
    stdio: ["pipe", "pipe", "pipe"],
    env,
  });
  t.after(() => {
    try { mainBridge.stdin.end(); } catch {}
    try { mainBridge.kill(); } catch {}
  });

  // Before initialize, bridge-ready.json must not exist yet.
  await delay(120);
  await assert.rejects(readFile(controlFile, "utf8"), { code: "ENOENT" });

  // After initialize response, bridge-ready.json is atomically published.
  const initOut = once(mainBridge.stdout, "data");
  mainBridge.stdin.write(JSON.stringify({ id: 1, method: "initialize" }) + "\n");
  await initOut;

  const client = desktopControl({ controlFile, tokenFile });
  const ready = await waitForStatus(client, s => s.initialized === true);
  assert.equal(ready?.initialized, true);
  assert.equal(ready?.canResumeThread, true);
  const originalMarker = await readFile(controlFile, "utf8");
  const parsedOriginal = JSON.parse(originalMarker);
  assert.equal(parsedOriginal.pid, mainBridge.pid);

  // Spawn a short-lived CLI child through stdio-bridge that never completes initialize.
  const helperBridge = spawn(process.execPath, [bridgeScript, mockNative, "--short-lived"], {
    windowsHide: true,
    stdio: ["pipe", "pipe", "pipe"],
    env,
  });
  await once(helperBridge, "exit");
  await delay(80);

  // The live bridge-ready.json must remain intact and identical.
  assert.equal(await readFile(controlFile, "utf8"), originalMarker);
  assert.equal((await client.status()).initialized, true);

  // External deletion of bridge-ready.json is self-healed by the surviving main bridge.
  await unlink(controlFile);
  let healed;
  for (let i = 0; i < 40; i++) {
    healed = await readFile(controlFile, "utf8").catch(() => undefined);
    if (healed === originalMarker) break;
    await delay(25);
  }
  assert.equal(healed, originalMarker);

  // Stale marker pointing to a dead pid is also self-healed by the surviving main bridge.
  await writeFile(controlFile, JSON.stringify({ port: 1, pid: 999999, nativePid: 999998 }));
  let replaced;
  for (let i = 0; i < 40; i++) {
    replaced = await readFile(controlFile, "utf8").catch(() => undefined);
    if (replaced === originalMarker) break;
    await delay(25);
  }
  assert.equal(replaced, originalMarker);
});

test("ISS-055 stdio-bridge permits safe thread/resume for approved threads and rejects unauthorized or unsafe parameters", { timeout: 12000 }, async (t) => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "iss055-bridge-resume-"));
  const token = randomBytes(32).toString("hex");
  const tokenFile = join(root, "bridge.auth");
  const controlFile = join(root, "bridge-ready.json");
  await Promise.all([
    writeFile(tokenFile, token),
    writeFile(join(root, "sessions.json"), JSON.stringify([threadA])),
  ]);

  const mockNative = join(root, "mock-native.mjs");
  await writeFile(mockNative, [
    'import { createInterface } from "node:readline";',
    'const resumed = new Set();',
    'createInterface({ input: process.stdin }).on("line", line => {',
    '  const { id, method, params } = JSON.parse(line); if (!id) return;',
    '  if (method === "initialize") {',
    '    process.stdout.write(JSON.stringify({ id, result: { userAgent: "iss055-resume" } }) + "\\n");',
    `    const base = { threadId: "${threadOther}", turnId: "${threadA}" };`,
    '    const note = (method, data) => process.stdout.write(JSON.stringify({ method, params: { ...base, ...data } }) + "\\n");',
    '    note("item/started", { item: { type: "agentMessage", id: "live-body", text: "" } });',
    '    note("item/reasoning/textDelta", { itemId: "live-body", delta: "fixture reasoning" });',
    '    note("item/agentMessage/delta", { itemId: "live-body", delta: "prefix before mobile opened" });',
    '    return;',
    '  }',
    '  if (method === "thread/read" && params.threadId !== "33333333-3333-4333-8333-333333333333") {',
    '    process.stdout.write(JSON.stringify({ id, result: { resumed: resumed.has(params.threadId), thread: { id: params.threadId, status: { type: "idle" } } } }) + "\\n"); return;',
    '  }',
    '  if (method === "thread/resume") {',
    '    resumed.add(params.threadId);',
    '    process.stdout.write(JSON.stringify({ id, result: { thread: { id: params.threadId, status: { type: "idle" } }, params } }) + "\\n");',
    '    return;',
    '  }',
    '  if (method === "thread/compact/start" && params.threadId === "' + threadA + '") {',
    '    process.stdout.write(JSON.stringify({ id, error: { code: -32000, message: "compact rejected" } }) + "\\n"); return;',
    '  }',
    '  process.stdout.write(JSON.stringify({ id, result: { method, params } }) + "\\n");',
    '});',
  ].join("\n"));

  const bridge = spawn(process.execPath, [bridgeScript, mockNative], {
    windowsHide: true,
    stdio: ["pipe", "pipe", "pipe"],
    env: {
      ...process.env,
      CODEX_HOME: join(root, "home"),
      POCKET_PROBE_ROOT: root,
      POCKET_PROBE_MODE: "desktop",
      POCKET_PROBE_CODEX: process.execPath,
    },
  });
  t.after(() => {
    try { bridge.stdin.end(); } catch {}
    try { bridge.kill(); } catch {}
  });

  const initOut = once(bridge.stdout, "data");
  bridge.stdin.write(JSON.stringify({ id: 1, method: "initialize" }) + "\n");
  await initOut;

  const client = desktopControl({ controlFile, tokenFile });
  const status = await waitForStatus(client, s => s.initialized === true);
  assert.equal(status?.canResumeThread, true);

  // The live reader must not discover a thread by opening or resuming it.
  assert.deepEqual(await client.liveReply(threadA, threadOther), []);
  await assert.rejects(client.liveReply(threadOther, threadA), /HTTP 403/);
  assert.equal((await fetch("http://127.0.0.1:" + (await client.binding()).port +
    "/live-reply?threadId=" + threadA + "&turnId=" + threadOther)).status, 401);

  // Valid thread/resume with excludeTurns: true and without excludeTurns.
  const resumed = await client.call("thread/resume", { threadId: threadA, excludeTurns: true });
  assert.equal(resumed.thread.id, threadA);
  assert.equal(resumed.thread.status.type, "idle");
  assert.deepEqual(resumed.params, { threadId: threadA, excludeTurns: true });

  const resumedMinimal = await client.call("thread/resume", { threadId: threadA });
  assert.equal(resumedMinimal.thread.id, threadA);

  const desktop = codexDesktop({ codexNativeDesktop: { controlFile, tokenFile,
    sessions: Array.from({ length: 65 }, (_, index) => "configured-" + index) } }, async () => ({}));
  assert.equal(desktop.has(threadOther), false);
  assert.equal(await desktop.activeTurn(threadOther), null);
  assert.deepEqual((await client.liveReply(threadOther, threadA)).map(row => [row.itemId, row.text]),
    [["live-body", "prefix before mobile opened"]]);
  assert.equal(desktop.has(threadOther), true);
  assert.ok(await desktop.checkQueue(threadOther));
  assert.equal(status.canCompact, true);
  const compact = (await desktop.discoverSlashCommands(threadOther)).find(c => c.id === "session.compact");
  let anchor;
  const receipt = await compact.execute("", value => { anchor = value; });
  assert.equal(receipt.receiptState, "accepted");
  assert.equal(anchor.nativeId, threadOther);
  const refused = (await desktop.discoverSlashCommands(threadA)).find(c => c.id === "session.compact");
  await assert.rejects(refused.execute("", () => {}), { status: 422, code: "CODEX_COMPACT_REJECTED" });
  assert.deepEqual((await client.call("thread/compact/start", { threadId: threadOther })).params, { threadId: threadOther });
  await assert.rejects(client.call("thread/compact/start", { threadId: threadOther, text: "extra" }), /HTTP 422/);
  await assert.rejects(client.call("thread/compact/start", { threadId: "33333333-3333-4333-8333-333333333333" }), /HTTP 403/);
  assert.equal((await client.call("thread/read", { threadId: threadOther })).resumed, false);
  assert.equal((await client.call("thread/resume", { threadId: threadOther })).thread.id, threadOther);
  await assert.rejects(client.call("thread/resume", { threadId: "33333333-3333-4333-8333-333333333333" }), /HTTP 403/);

  // Unsafe extra params or malformed values -> HTTP 422.
  await assert.rejects(client.call("thread/resume", { threadId: threadA, excludeTurns: true, sandbox: "danger-full-access" }), /HTTP 422/);
  await assert.rejects(client.call("thread/resume", { threadId: threadA, cwd: root }), /HTTP 422/);
  await assert.rejects(client.call("thread/resume", { threadId: threadA, excludeTurns: "true" }), /HTTP 422/);
});

test("ISS-055 notLoaded thread auto-resumes on enqueue, startIdle, and retryQueuedStart while read-only checks never resume", async (t) => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "iss055-desktop-wake-"));
  const controlFile = join(root, "bridge-ready.json");
  const tokenFile = join(root, "bridge.auth");
  const token = randomBytes(32).toString("hex");

  let threadStatus = "notLoaded";
  let canResume = true;
  let unloadBeforeStart = false;
  const calls = [];
  let seq = 0;

  const server = createServer(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return res.writeHead(401).end();
    if (req.url === "/status") {
      return res.end(JSON.stringify({
        initialized: true,
        canCheckModelWrite: true,
        ...(canResume ? { canResumeThread: true } : {}),
      }));
    }
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const { method, params } = JSON.parse(Buffer.concat(chunks));
    calls.push({ method, params });

    if (method === "thread/read") {
      return res.end(JSON.stringify({
        result: {
          thread: {
            id: threadA,
            model: "gpt-5",
            modelProvider: "openai",
            reasoningEffort: "medium",
            status: { type: threadStatus },
          },
        },
      }));
    }
    if (method === "thread/resume") {
      assert.deepEqual(params, { threadId: threadA, excludeTurns: true });
      threadStatus = "idle";
      return res.end(JSON.stringify({
        result: { thread: { id: threadA, status: { type: "idle" } } },
      }));
    }
    if (method === "thread/queue/add") {
      if (unloadBeforeStart) {
        threadStatus = "notLoaded";
        unloadBeforeStart = false;
      }
      return res.end(JSON.stringify({
        result: { queuedSubmission: { id: "ticket-" + ++seq } },
      }));
    }
    if (method === "thread/queue/start") {
      if (threadStatus === "notLoaded") {
        return res.end(JSON.stringify({
          error: { code: -32600, message: "resume the thread before starting a queued message" },
        }));
      }
      threadStatus = "active";
      return res.end(JSON.stringify({
        result: { turn: { id: "turn-" + seq } },
      }));
    }
    res.writeHead(422).end();
  }).listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => { server.closeAllConnections(); server.close(); });

  await writeFile(controlFile, JSON.stringify({ port: server.address().port, pid: process.pid, nativePid: process.pid }));
  await writeFile(tokenFile, token);

  const lookup = async () => ({ id: threadA, archived: false });
  const desktop = codexDesktop({ codexNativeDesktop: { controlFile, tokenFile, sessions: [threadA] } }, lookup);
  t.after(() => desktop.close());

  const commands = codexSessionCommands({
    config: {},
    ensureRpc: () => assert.fail("must not spawn standalone app-server"),
    nativeId: /^[a-f0-9-]{36}$/,
    get: lookup,
    bridge: { has: () => false },
    desktop,
    runCli: () => assert.fail("should route to native desktop when canResumeThread is true"),
    queueReady: async () => true,
  });

  // 1. Read-only checks (activeTurn, read) must NEVER call thread/resume on notLoaded.
  assert.equal(await desktop.activeTurn(threadA), null);
  await assert.rejects(desktop.read(threadA), { code: "MODEL_SETTINGS_UNAVAILABLE" });
  assert.equal(calls.some(c => c.method === "thread/resume"), false);

  // 2. checkQueue / prepareSend allows native routing on notLoaded without eagerly calling thread/resume.
  const route = await commands.prepareSend(threadA);
  assert.equal(route.kind, "native");
  assert.equal(calls.some(c => c.method === "thread/resume"), false);

  // 3. enqueue auto-resumes notLoaded before thread/queue/add + thread/queue/start.
  const enqueued = await desktop.enqueue(threadA, "Wake after restart", "op-enqueue-1", route.selection, []);
  assert.equal(enqueued.admissionId, "ticket-1");
  assert.equal(enqueued.turnId, "turn-1");
  assert.equal(threadStatus, "active");
  assert.deepEqual(
    calls.filter(c => ["thread/resume", "thread/queue/add", "thread/queue/start"].includes(c.method)).map(c => c.method),
    ["thread/resume", "thread/queue/add", "thread/queue/start"]
  );

  // 4. startIdle auto-resumes notLoaded and wakes the session.
  calls.length = 0;
  threadStatus = "notLoaded";
  const preparedIdle = await desktop.prepareIdle(threadA);
  assert.ok(preparedIdle);
  assert.equal(calls.some(c => c.method === "thread/resume"), false);
  const startedIdle = await desktop.startIdle(threadA, "Immediate wake", "op-idle-1", "P-10", preparedIdle, []);
  assert.equal(startedIdle.applied, true);
  assert.equal(startedIdle.admissionId, "ticket-2");
  assert.equal(startedIdle.turnId, "turn-2");
  assert.deepEqual(
    calls.filter(c => ["thread/resume", "thread/queue/add", "thread/queue/start"].includes(c.method)).map(c => c.method),
    ["thread/resume", "thread/queue/add", "thread/queue/start"]
  );

  // 5. retryQueuedStart auto-resumes notLoaded before calling thread/queue/start.
  calls.length = 0;
  threadStatus = "notLoaded";
  await desktop.retryQueuedStart(threadA, "ticket-queued-99", () => true);
  assert.equal(threadStatus, "active");
  assert.deepEqual(
    calls.filter(c => ["thread/resume", "thread/queue/start"].includes(c.method)).map(c => c.method),
    ["thread/resume", "thread/queue/start"]
  );

  // 6. If thread unloads between queue/add and queue/start (-32600), startQueuedSubmission resumes and retries once.
  calls.length = 0;
  threadStatus = "idle";
  unloadBeforeStart = true;
  const retried = await desktop.enqueue(threadA, "Race unload", "op-race-1", route.selection, []);
  assert.equal(retried.turnId, "turn-3");
  assert.deepEqual(
    calls.filter(c => ["thread/resume", "thread/queue/add", "thread/queue/start"].includes(c.method)).map(c => c.method),
    ["thread/queue/add", "thread/queue/start", "thread/resume", "thread/queue/start"]
  );

  // 7. Old bridge without canResumeThread gracefully falls back to native-queue-only on notLoaded.
  canResume = false;
  threadStatus = "notLoaded";
  await assert.rejects(desktop.activeTurn(threadA), { code: "CODEX_OWNER_UNAVAILABLE" });
  const fallbackRoute = await commands.prepareSend(threadA);
  assert.equal(fallbackRoute.kind, "native-queue-only");
  assert.equal(await desktop.prepareIdle(threadA), undefined);
});

test("ISS-055 native-control falls back to live verified bridge when bridge-ready.json points to a dead pid", async (t) => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "iss055-dead-marker-fallback-"));
  const controlFile = join(root, "bridge-ready.json");
  const tokenFile = join(root, "bridge.auth");
  const token = randomBytes(32).toString("hex");
  await writeFile(tokenFile, token);

  const server = createServer((req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return res.writeHead(401).end();
    if (req.url === "/status") return res.end(JSON.stringify({ initialized: true, canResumeThread: true }));
    res.end(JSON.stringify({ result: { ok: true } }));
  }).listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => { server.closeAllConnections(); server.close(); });

  await writeFile(controlFile, JSON.stringify({ port: server.address().port, pid: process.pid, nativePid: process.pid }));
  const native = desktopControl({ controlFile, tokenFile });
  assert.equal((await native.status()).initialized, true);

  // Simulate a crashed process leaving a dead pid in bridge-ready.json.
  await writeFile(controlFile, JSON.stringify({ port: 1, pid: 999999, nativePid: 999998 }));
  const status = await native.status();
  assert.equal(status.initialized, true);
  assert.equal(status.canResumeThread, true);
});

test("ISS-065 startIdle preserves a ticket across pending, competing and matching user items", async (t) => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "iss055-start-idle-race-"));
  const controlFile = join(root, "bridge-ready.json");
  const tokenFile = join(root, "bridge.auth");
  const token = randomBytes(32).toString("hex");
  await writeFile(tokenFile, token);

  let polls = 0;
  let items = [];
  const deletedTickets = [];
  const server = createServer(async (req, res) => {
    if (req.headers["x-pocket-probe"] !== token) return res.writeHead(401).end();
    if (req.url === "/status") return res.end(JSON.stringify({ initialized: true, canResumeThread: true }));
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const { method, params } = JSON.parse(Buffer.concat(chunks));
    if (method === "thread/read") {
      return res.end(JSON.stringify({ result: { thread: { id: threadA, status: { type: "idle" } } } }));
    }
    if (method === "thread/queue/add") {
      return res.end(JSON.stringify({ result: { queuedSubmission: { id: "keep-ticket-1" } } }));
    }
    if (method === "thread/queue/start") {
      return res.end(JSON.stringify({ error: { code: "BUSY_TRANSIENT" } }));
    }
    if (method === "thread/turns/list") {
      polls += 1;
      return res.end(JSON.stringify({ result: { data: [{ id: "prior-turn", status: "inProgress", items }] } }));
    }
    if (method === "thread/queue/delete") {
      deletedTickets.push(params.queuedSubmissionId);
      return res.end(JSON.stringify({ result: { deleted: true } }));
    }
    res.writeHead(422).end();
  }).listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => { server.closeAllConnections(); server.close(); });

  await writeFile(controlFile, JSON.stringify({ port: server.address().port, pid: process.pid, nativePid: process.pid }));
  const desktop = codexDesktop({ codexNativeDesktop: { controlFile, tokenFile, sessions: [threadA] } }, async () => ({ id: threadA, archived: false }));
  t.after(() => desktop.close());

  const result = await desktop.startIdle(threadA, "Do not delete me", "op-keep-1", "P-11", undefined, []);
  assert.equal(result.admissionId, "keep-ticket-1");
  assert.deepEqual(result, { admissionId: "keep-ticket-1", queueDisposition: "accepted", nativeAccepted: true, idleAdmissionConfirmed: true, startUnconfirmed: true });
  assert.equal(polls, 1);
  items = [{ type: "userMessage", content: [{ type: "text", text: "Another request" }] }];
  assert.equal((await desktop.startIdle(threadA, "Mine", "op-2", "P-12")).idleStartUnconfirmed, true);
  items[0].content[0].text = "【AgentPocket P-13】\nMine";
  assert.deepEqual(await desktop.startIdle(threadA, "Mine", "op-3", "P-13"),
    { applied: true, admissionId: "keep-ticket-1", turnId: "prior-turn" });
  assert.deepEqual(deletedTickets, []);
});

test("ISS-470 secondary initialized stdio-bridge never hijacks a healthy primary marker and takes over only after primary exits", { timeout: 15000 }, async (t) => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "iss470-anti-hijack-"));
  const token = randomBytes(32).toString("hex");
  const tokenFile = join(root, "bridge.auth");
  const controlFile = join(root, "bridge-ready.json");
  await Promise.all([
    writeFile(tokenFile, token),
    writeFile(join(root, "sessions.json"), JSON.stringify([threadA, threadOther])),
  ]);

  const mockNative = join(root, "mock-native.mjs");
  await writeFile(mockNative, [
    'import { createInterface } from "node:readline";',
    'createInterface({ input: process.stdin }).on("line", line => {',
    '  const { id, method, params } = JSON.parse(line); if (!id) return;',
    '  const result = method === "initialize" ? { userAgent: "iss470-fixture" } : { method, params };',
    '  process.stdout.write(JSON.stringify({ id, result }) + "\\n");',
    '});',
  ].join("\n"));

  const env = {
    ...process.env,
    CODEX_HOME: join(root, "home"),
    POCKET_PROBE_ROOT: root,
    POCKET_PROBE_MODE: "desktop",
    POCKET_PROBE_CODEX: process.execPath,
    POCKET_PROBE_READY_GUARD_MS: "80",
  };

  const spawnBridge = () => {
    const proc = spawn(process.execPath, [bridgeScript, mockNative], {
      windowsHide: true,
      stdio: ["pipe", "pipe", "pipe"],
      env,
    });
    t.after(() => {
      try { proc.stdin.end(); } catch {}
      try { proc.kill(); } catch {}
    });
    return proc;
  };

  const primary = spawnBridge();
  const primaryOut = once(primary.stdout, "data");
  primary.stdin.write(JSON.stringify({ id: 1, method: "initialize" }) + "\n");
  await primaryOut;

  const client = desktopControl({ controlFile, tokenFile });
  const ready = await waitForStatus(client, s => s.initialized === true);
  assert.equal(ready?.initialized, true);
  const primaryMarker = JSON.parse(await readFile(controlFile, "utf8"));
  assert.equal(primaryMarker.pid, primary.pid);

  // Simulate a Windows toast notification launching a second ChatGPT.exe + stdio-bridge.
  const secondary = spawnBridge();
  const secondaryOut = once(secondary.stdout, "data");
  secondary.stdin.write(JSON.stringify({ id: 1, method: "initialize" }) + "\n");
  await secondaryOut;

  const peerFile = join(root, `bridge-peer-${secondary.pid}.json`);
  let peerInfo;
  for (let i = 0; i < 40; i++) {
    peerInfo = await readFile(peerFile, "utf8").then(JSON.parse).catch(() => undefined);
    if (peerInfo?.pid === secondary.pid) break;
    await delay(25);
  }
  assert.equal(peerInfo?.pid, secondary.pid, "secondary bridge should publish its own peer marker");

  // Wait across multiple heal ticks: bridge-ready.json must remain bound to the healthy primary bridge.
  await delay(220);
  const currentMarker = JSON.parse(await readFile(controlFile, "utf8"));
  assert.equal(currentMarker.pid, primary.pid, "secondary bridge must not hijack healthy primary bridge-ready.json");
  assert.equal(currentMarker.port, primaryMarker.port);

  // When primary exits cleanly, secondary bridge automatically promotes itself into bridge-ready.json.
  const primaryExited = once(primary, "exit");
  primary.stdin.end();
  await primaryExited;

  let promoted;
  for (let i = 0; i < 50; i++) {
    promoted = await readFile(controlFile, "utf8").then(JSON.parse).catch(() => undefined);
    if (promoted?.pid === secondary.pid) break;
    await delay(30);
  }
  assert.equal(promoted?.pid, secondary.pid, "surviving secondary bridge should promote after primary exits");
  assert.equal((await client.status()).initialized, true);
});

test("ISS-470 desktop routes observeTurn, prepareSteer, steer, and interrupt to the live peer owning an active thread", { timeout: 15000 }, async (t) => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "iss470-peer-routing-"));
  const token = randomBytes(32).toString("hex");
  const tokenFile = join(root, "bridge.auth");
  const controlFile = join(root, "bridge-ready.json");
  await writeFile(tokenFile, token);

  const turnPrimary = "33333333-3333-4333-8333-333333333331";
  const turnPeer = "44444444-4444-4444-8444-444444444442";
  const peerCalls = [];
  const primaryCalls = [];

  async function mockBridge(ownedId, ownedTurn, log) {
    const server = createServer(async (req, res) => {
      if (req.headers["x-pocket-probe"] !== token) return res.writeHead(401).end();
      if (req.url === "/status") {
        return res.end(JSON.stringify({ initialized: true, canResumeThread: true, canInterrupt: true }));
      }
      const chunks = [];
      for await (const chunk of req) chunks.push(chunk);
      const { method, params } = JSON.parse(Buffer.concat(chunks));
      log.push({ method, threadId: params?.threadId });
      if (method === "thread/read") {
        const active = params.threadId === ownedId;
        return res.end(JSON.stringify({
          result: { thread: { id: params.threadId, status: { type: active ? "active" : "notLoaded" } } },
        }));
      }
      if (method === "thread/turns/list") {
        return res.end(JSON.stringify({
          result: { data: [{ id: ownedTurn, status: "inProgress" }] },
        }));
      }
      if (method === "turn/steer") {
        return res.end(JSON.stringify({ result: { turnId: params.expectedTurnId } }));
      }
      if (method === "turn/interrupt") {
        return res.end(JSON.stringify({ result: {} }));
      }
      res.writeHead(422).end();
    }).listen(0, "127.0.0.1");
    await once(server, "listening");
    t.after(() => { server.closeAllConnections(); server.close(); });
    return server.address().port;
  }

  // Spawn an idle helper child solely to give the peer a distinct alive PID.
  const peerHolder = spawn(process.execPath, ["-e", "process.stdin.resume()"], { windowsHide: true });
  t.after(() => { try { peerHolder.stdin.end(); } catch {} try { peerHolder.kill(); } catch {} });
  await once(peerHolder, "spawn");

  const primaryPort = await mockBridge(threadA, turnPrimary, primaryCalls);
  const peerPort = await mockBridge(threadOther, turnPeer, peerCalls);
  await writeFile(controlFile, JSON.stringify({ port: primaryPort, pid: process.pid, nativePid: process.pid, liveReplyVersion: 1 }));
  await writeFile(join(root, `bridge-peer-${peerHolder.pid}.json`),
    JSON.stringify({ port: peerPort, pid: peerHolder.pid, nativePid: peerHolder.pid, liveReplyVersion: 1 }));

  const desktop = codexDesktop(
    { codexNativeDesktop: { controlFile, tokenFile, sessions: [threadA, threadOther] } },
    async id => ({ id, archived: false }),
  );
  t.after(() => desktop.close());

  // Primary-owned thread resolves directly on primary with zero peer RPCs.
  const obsPrimary = await desktop.observeTurn(threadA);
  assert.equal(obsPrimary.status, "active");
  assert.equal(obsPrimary.turn, turnPrimary);
  assert.equal(peerCalls.length, 0, "primary-owned active thread must not probe peer bridges");

  // Peer-owned thread (notLoaded on primary) automatically routes observeTurn, prepareSteer, steer, and interrupt to peer.
  const obsPeer = await desktop.observeTurn(threadOther);
  assert.equal(obsPeer.status, "active");
  assert.equal(obsPeer.turn, turnPeer);

  const steerOwner = await desktop.prepareSteer(threadOther);
  assert.equal(steerOwner.port, peerPort);
  const steered = await desktop.steer(threadOther, turnPeer, "Follow-up on peer", "op-peer-steer", "P-52X", steerOwner, []);
  assert.deepEqual(steered, { applied: true, turnId: turnPeer });
  assert.ok(peerCalls.some(c => c.method === "turn/steer" && c.threadId === threadOther));

  await desktop.interrupt(threadOther, turnPeer);
  assert.ok(peerCalls.some(c => c.method === "turn/interrupt" && c.threadId === threadOther));
});

test("ISS-472 stdio-bridge clears partialReplies on turn/steer retain, superseding item, userMessage, and turn completion", { timeout: 15000 }, async (t) => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "iss472-partial-prune-"));
  const token = randomBytes(32).toString("hex");
  const tokenFile = join(root, "bridge.auth");
  const controlFile = join(root, "bridge-ready.json");
  const turnId = "55555555-5555-4555-8555-555555555555";
  await Promise.all([
    writeFile(tokenFile, token),
    writeFile(join(root, "sessions.json"), JSON.stringify([threadA])),
  ]);

  const mockNative = join(root, "mock-native.mjs");
  await writeFile(mockNative, [
    'import { createInterface } from "node:readline";',
    'createInterface({ input: process.stdin }).on("line", line => {',
    '  const packet = JSON.parse(line);',
    '  if (packet.method === "fixture/emit") {',
    '    process.stdout.write(JSON.stringify(packet.params) + "\\n");',
    '    return;',
    '  }',
    '  if (!packet.id) return;',
    '  const result = packet.method === "initialize" ? { userAgent: "iss472-fixture" }',
    '    : packet.method === "thread/read" ? { thread: { id: packet.params.threadId, status: { type: "active" } } }',
    '    : packet.method === "turn/steer" ? { turnId: packet.params.expectedTurnId }',
    '    : {};',
    '  process.stdout.write(JSON.stringify({ id: packet.id, result }) + "\\n");',
    '});',
  ].join("\n"));

  const bridge = spawn(process.execPath, [bridgeScript, mockNative], {
    windowsHide: true,
    stdio: ["pipe", "pipe", "pipe"],
    env: {
      ...process.env,
      CODEX_HOME: join(root, "home"),
      POCKET_PROBE_ROOT: root,
      POCKET_PROBE_MODE: "desktop",
      POCKET_PROBE_CODEX: process.execPath,
      POCKET_PROBE_READY_GUARD_MS: "80",
    },
  });
  t.after(() => { try { bridge.stdin.end(); } catch {} try { bridge.kill(); } catch {} });

  const emitNative = async payload => {
    const out = once(bridge.stdout, "data");
    bridge.stdin.write(JSON.stringify({ method: "fixture/emit", params: payload }) + "\n");
    await out;
  };

  const initOut = once(bridge.stdout, "data");
  bridge.stdin.write(JSON.stringify({ id: 1, method: "initialize" }) + "\n");
  await initOut;

  const client = desktopControl({ controlFile, tokenFile });
  assert.equal((await waitForStatus(client, s => s.initialized === true))?.initialized, true);

  // 1. Stream item-1, then steer -> item-1 saved to previous-reply and cleared from liveReply.
  await emitNative({ method: "item/started", params: { threadId: threadA, turnId, item: { type: "agentMessage", id: "item-1", text: "", phase: "commentary" } } });
  await emitNative({ method: "item/agentMessage/delta", params: { threadId: threadA, turnId, itemId: "item-1", delta: "First draft before steer" } });
  assert.deepEqual((await client.liveReply(threadA, turnId)).map(x => x.itemId), ["item-1"]);

  await client.call("turn/steer", { threadId: threadA, expectedTurnId: turnId, input: [{ type: "text", text: "steer" }] });
  assert.deepEqual(await client.liveReply(threadA, turnId), [], "steered partial must be pruned from liveReply");
  const prev = await client.previousReply(threadA);
  assert.deepEqual(prev.items.map(x => x.itemId), ["item-1"]);

  // 2. A new agentMessage item/started supersedes an earlier unfinished item on the same turn.
  await emitNative({ method: "item/started", params: { threadId: threadA, turnId, item: { type: "agentMessage", id: "item-2", text: "Old draft" } } });
  await emitNative({ method: "item/started", params: { threadId: threadA, turnId, item: { type: "agentMessage", id: "item-3", text: "New draft" } } });
  assert.deepEqual((await client.liveReply(threadA, turnId)).map(x => x.itemId), ["item-3"]);

  // 3. A mid-turn userMessage clears pending agentMessage drafts on the same turn.
  await emitNative({ method: "item/started", params: { threadId: threadA, turnId, item: { type: "userMessage", id: "u-1" } } });
  assert.deepEqual(await client.liveReply(threadA, turnId), []);

  // 4. turn/completed clears any unfinished draft on that turn.
  await emitNative({ method: "item/started", params: { threadId: threadA, turnId, item: { type: "agentMessage", id: "item-4", text: "Closing draft" } } });
  assert.deepEqual((await client.liveReply(threadA, turnId)).map(x => x.itemId), ["item-4"]);
  await emitNative({ method: "turn/completed", params: { threadId: threadA, turnId } });
  assert.deepEqual(await client.liveReply(threadA, turnId), []);
});
