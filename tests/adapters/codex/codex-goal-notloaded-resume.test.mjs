import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { randomBytes, randomUUID } from "node:crypto";
import { once } from "node:events";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import test from "node:test";
import { codexDesktop } from "../../../gateway/adapters/codex/desktop.mjs";
import { clearDesktopGoal, discoverGoalCommand } from "../../../gateway/adapters/codex/goal-command.mjs";
import { desktopControl } from "../../../gateway/adapters/codex/native-control.mjs";

const bridgeScript = fileURLToPath(new URL("../../../gateway/tools/codex-desktop-control/stdio-bridge.mjs", import.meta.url));

async function until(read, accepts) {
  const deadline = Date.now() + 6000;
  while (Date.now() < deadline) {
    const value = await read().catch(() => undefined);
    if (accepts(value)) return value;
    await delay(40);
  }
  assert.fail("Timed out waiting for synthetic Codex bridge");
}

function writeStoredGoal(home, threadId, objective, status = "active") {
  const db = new DatabaseSync(join(home, "goals_1.sqlite"));
  try {
    db.exec("CREATE TABLE IF NOT EXISTS thread_goals(thread_id TEXT PRIMARY KEY, objective TEXT, status TEXT, updated_at_ms INTEGER)");
    if (objective === null) {
      db.prepare("DELETE FROM thread_goals WHERE thread_id=?").run(threadId);
    } else {
      db.prepare("INSERT OR REPLACE INTO thread_goals VALUES(?, ?, ?, ?)").run(threadId, objective, status, Date.now());
    }
  } finally {
    db.close();
  }
}

test("ISS-401 notLoaded Codex thread discovers executable /goal, resumes on demand, guards existing goals, and keeps canClearGoal working", { timeout: 15000 }, async (t) => {
  const root = await mkdtemp(join(tmpdir(), "iss401-notloaded-goal-"));
  const home = join(root, "home");
  await mkdir(home, { recursive: true });
  t.after(() => rm(root, { recursive: true, force: true }));

  const threadId = randomUUID();
  const token = randomBytes(32).toString("hex");
  const controlFile = join(root, "bridge-ready.json");
  const tokenFile = join(root, "bridge.auth");
  const stateFile = join(root, "child-state.json");
  const logFile = join(root, "rpc-log.jsonl");
  await writeFile(tokenFile, token);

  const setState = (state) => writeFile(stateFile, JSON.stringify(state));
  const readLog = async () => (await readFile(logFile, "utf8").catch(() => ""))
    .split("\n").filter(Boolean).map(line => JSON.parse(line));
  const clearLog = () => writeFile(logFile, "");

  await setState({
    status: "notLoaded",
    resumeTo: "idle",
    resumeFail: false,
    rejectUnloadedGoalGet: false,
    goal: null,
  });

  const childFile = join(root, "synthetic-codex.cjs");
  await writeFile(childFile, `
    const fs = require("node:fs");
    const stateFile = process.env.QA_STATE;
    const logFile = process.env.QA_LOG;
    const threadId = process.env.QA_THREAD;
    const readState = () => JSON.parse(fs.readFileSync(stateFile, "utf8"));
    const writeState = (s) => fs.writeFileSync(stateFile, JSON.stringify(s));
    const log = (entry) => fs.appendFileSync(logFile, JSON.stringify(entry) + "\\n");
    const send = (obj) => console.log(JSON.stringify(obj));

    require("node:readline").createInterface({ input: process.stdin }).on("line", (line) => {
      const { id, method, params } = JSON.parse(line);
      if (!id) return;
      if (method === "initialize") return send({ id, result: { platformFamily: "qa" } });
      if (!params?.threadId && ["thread/goal/clear", "thread/revert", "thread/queue/list"].includes(method)) {
        return send({ id, error: { code: -32600, message: "Invalid request: missing field 'threadId'" } });
      }
      log({ method, params });
      const st = readState();
      if (method === "thread/read") {
        if (params?.threadId !== threadId) return send({ id, error: { code: -32600, message: "unknown thread" } });
        return send({ id, result: { thread: { id: threadId, cwd: process.cwd(), status: { type: st.status } } } });
      }
      if (method === "thread/resume") {
        if (st.resumeFail) return send({ id, error: { code: -32600, message: "resume failed" } });
        st.status = st.resumeTo || "idle";
        writeState(st);
        return send({ id, result: { thread: { id: threadId, cwd: process.cwd(), status: { type: st.status } } } });
      }
      if (method === "thread/goal/get") {
        if (st.status === "notLoaded" && st.rejectUnloadedGoalGet) {
          return send({ id, error: { code: -32600, message: "resume the thread before reading goal" } });
        }
        return send({ id, result: { goal: st.goal } });
      }
      if (method === "thread/goal/set") {
        if (st.status !== "idle") return send({ id, error: { code: -32600, message: "thread busy" } });
        st.goal = { threadId, objective: params.objective, status: params.status || "active" };
        writeState(st);
        return send({ id, result: { goal: st.goal } });
      }
      if (method === "thread/goal/clear") {
        if (st.status === "notLoaded") return send({ id, error: { code: -32600, message: "resume required" } });
        if (!st.goal) return send({ id, result: { cleared: false } });
        st.goal = null;
        writeState(st);
        return send({ id, result: { cleared: true } });
      }
      if (method === "skills/list") {
        return send({ id, result: { data: [] } });
      }
      return send({ id, error: { code: -32601, message: "Method not found" } });
    });
  `);

  const bridge = spawn(process.execPath, [bridgeScript, childFile], {
    windowsHide: true,
    stdio: ["pipe", "ignore", "inherit"],
    env: {
      ...process.env,
      CODEX_HOME: home,
      POCKET_PROBE_ROOT: root,
      POCKET_PROBE_MODE: "isolated",
      POCKET_PROBE_TOKEN: token,
      POCKET_PROBE_CODEX: process.execPath,
      QA_STATE: stateFile,
      QA_LOG: logFile,
      QA_THREAD: threadId,
    },
  });
  const exit = once(bridge, "exit");
  t.after(async () => {
    bridge.stdin.end();
    await exit;
  });

  bridge.stdin.write(JSON.stringify({ id: 1, method: "initialize" }) + "\n");
  const native = desktopControl({ controlFile, tokenFile });
  const status = await until(() => native.status(), (s) => s?.initialized && s.goalCommandVersion === 1 && s.goalClearVersion === 1);
  assert.equal(status.canResumeThread, true);

  let sessionMeta = { id: threadId, archived: false, writable: true };
  const desktop = codexDesktop(
    { codexHome: home, codexNativeDesktop: { controlFile, tokenFile, sessions: [threadId] } },
    async () => sessionMeta
  );
  t.after(() => desktop.close());

  // 1. Discovery on notLoaded writable thread exposes /goal as rpc_action WITHOUT calling thread/resume.
  await clearLog();
  const discovered = await desktop.discoverSlashCommands(threadId);
  const goalEntry = discovered.find(row => row.id === "session.goal");
  assert.equal(goalEntry?.executionKind, "rpc_action");
  assert.equal(typeof goalEntry?.execute, "function");
  assert.equal((await readLog()).some(item => item.method === "thread/resume"), false);
  assert.equal(await desktop.canClearGoal(threadId), false);
  assert.equal((await readLog()).some(item => item.method === "thread/resume"), false);

  // 2. Executing /goal on notLoaded thread resumes on demand and sets goal cleanly.
  await clearLog();
  let anchor;
  const accepted = await goalEntry.execute("  Ship ISS-401 cleanly  ", (value) => { anchor = value; });
  assert.equal(accepted.receiptState, "accepted");
  assert.equal(anchor.nativeId, threadId);
  assert.deepEqual(
    (await readLog()).map(item => item.method),
    ["thread/read", "thread/resume", "thread/goal/get", "thread/goal/set"]
  );
  const savedAfterCreate = JSON.parse(await readFile(stateFile, "utf8"));
  assert.equal(savedAfterCreate.goal?.objective, "Ship ISS-401 cleanly");
  assert.equal(savedAfterCreate.goal?.status, "active");

  // 3. After desktop restart (thread back to notLoaded with existing paused goal), executing /goal MUST NOT overwrite!
  await setState({
    status: "notLoaded",
    resumeTo: "idle",
    resumeFail: false,
    rejectUnloadedGoalGet: true,
    goal: { threadId, objective: "Existing active goal", status: "paused" },
  });
  writeStoredGoal(home, threadId, "Existing active goal", "paused");
  await clearLog();

  // Read-only canClearGoal works on notLoaded even when native thread/goal/get rejects unloaded threads (SQLite fallback) and NEVER calls thread/resume.
  assert.equal(await desktop.canClearGoal(threadId), true);
  assert.equal((await readLog()).some(item => item.method === "thread/resume"), false);

  const afterRestart = await desktop.discoverSlashCommands(threadId);
  const goalAfterRestart = afterRestart.find(row => row.id === "session.goal");
  assert.equal(goalAfterRestart?.executionKind, "rpc_action");
  assert.equal((await readLog()).some(item => item.method === "thread/resume"), false);

  await clearLog();
  await assert.rejects(
    goalAfterRestart.execute("Accidental overwrite", () => {}),
    { status: 409, code: "CODEX_GOAL_EXISTS" }
  );
  const overwriteMethods = (await readLog()).map(item => item.method);
  assert.deepEqual(overwriteMethods, ["thread/read", "thread/resume", "thread/goal/get"]);
  assert.equal(overwriteMethods.includes("thread/goal/set"), false);
  assert.equal(JSON.parse(await readFile(stateFile, "utf8")).goal?.objective, "Existing active goal");

  // 4. Clearing goal on notLoaded thread performs on-demand thread/resume and clears with readback.
  await setState({
    status: "notLoaded",
    resumeTo: "idle",
    resumeFail: false,
    rejectUnloadedGoalGet: true,
    goal: { threadId, objective: "Existing active goal", status: "paused" },
  });
  await clearLog();
  const cleared = await desktop.clearGoal(threadId);
  assert.deepEqual(cleared, { cleared: true, goal: null });
  assert.deepEqual(
    (await readLog()).map(item => item.method),
    ["thread/read", "thread/resume", "thread/goal/get", "thread/goal/clear", "thread/goal/get"]
  );
  writeStoredGoal(home, threadId, null);
  await setState({
    status: "notLoaded",
    resumeTo: "idle",
    resumeFail: false,
    rejectUnloadedGoalGet: true,
    goal: null,
  });
  assert.equal(await desktop.canClearGoal(threadId), false);

  // 5. Resuming into active (busy) state rejects with CODEX_GOAL_BUSY and never writes goal.
  await setState({
    status: "notLoaded",
    resumeTo: "active",
    resumeFail: false,
    rejectUnloadedGoalGet: false,
    goal: null,
  });
  await clearLog();
  await assert.rejects(
    goalAfterRestart.execute("Goal while running", () => {}),
    { status: 409, code: "CODEX_GOAL_BUSY" }
  );
  assert.equal((await readLog()).some(item => item.method === "thread/goal/set"), false);

  // 6. Resume failure rejects cleanly with CODEX_GOAL_UNAVAILABLE.
  await setState({
    status: "notLoaded",
    resumeTo: "idle",
    resumeFail: true,
    rejectUnloadedGoalGet: false,
    goal: { threadId, objective: "Locked", status: "active" },
  });
  await assert.rejects(
    goalAfterRestart.execute("Cannot resume", () => {}),
    { status: 409, code: "CODEX_GOAL_UNAVAILABLE" }
  );
  await assert.rejects(
    desktop.clearGoal(threadId),
    { status: 409, code: "CODEX_GOAL_UNAVAILABLE" }
  );

  // 7. Archived / read-only session is rejected honestly.
  sessionMeta = { id: threadId, archived: true, writable: false };
  await setState({ status: "notLoaded", resumeTo: "idle", resumeFail: false, rejectUnloadedGoalGet: false, goal: null });
  const archivedMenu = await desktop.discoverSlashCommands(threadId);
  assert.equal(archivedMenu.find(row => row.id === "session.goal")?.executionKind, "discovery_only");
  await assert.rejects(
    goalAfterRestart.execute("Blocked archived", () => {}),
    { status: 409, code: "SESSION_READ_ONLY" }
  );
});

test("ISS-401 goal-command preserves honest read-only reasons and supports gateway fallback resume for legacy desktop bridges", async () => {
  const id = randomUUID();
  const owner = { port: 55327, pid: 100, nativePid: 101 };
  const calls = [];
  let threadState = "notLoaded";
  let existingGoal = null;

  const legacyNative = {
    async status() {
      return { initialized: true, goalCommandVersion: 1, canResumeThread: true, commandPackRevision: "builtin" };
    },
    async call(method, params) {
      calls.push({ method, params });
      if (method === "thread/read") {
        return { thread: { id, status: { type: threadState } } };
      }
      if (method === "thread/resume") {
        threadState = "idle";
        return { thread: { id, status: { type: "idle" } } };
      }
      if (method === "thread/goal/create") {
        if (threadState === "notLoaded") {
          const err = new Error("Codex rejected thread/goal/create");
          err.code = "CODEX_GOAL_UNAVAILABLE";
          throw err;
        }
        if (existingGoal) {
          const err = new Error("Codex rejected thread/goal/create");
          err.code = "CODEX_GOAL_EXISTS";
          throw err;
        }
        existingGoal = { threadId: id, objective: params.objective, status: "active" };
        return { goal: existingGoal };
      }
      if (method === "thread/goal/clear-checked") {
        if (threadState === "notLoaded") {
          const err = new Error("Codex rejected thread/goal/clear-checked");
          err.code = "CODEX_GOAL_UNAVAILABLE";
          throw err;
        }
        existingGoal = null;
        return { cleared: true, goal: null };
      }
      throw new Error("Unexpected method: " + method);
    },
  };

  // Read-only / archived / non-resumable bridge stay discovery_only with explicit reasons.
  const archived = await discoverGoalCommand({
    native: legacyNative, owner, ownerRevision: "rev1",
    status: { goalCommandVersion: 1, canResumeThread: true },
    thread: { id, status: { type: "notLoaded" } },
    lookup: async () => ({ id, archived: true }),
  });
  assert.equal(archived.executionKind, "discovery_only");
  assert.equal(archived.execute, undefined);
  assert.match(archived.description, /归档/);

  const readOnly = await discoverGoalCommand({
    native: legacyNative, owner, ownerRevision: "rev1",
    status: { goalCommandVersion: 1, canResumeThread: true },
    thread: { id, status: { type: "notLoaded" } },
    lookup: async () => ({ id, archived: false, writable: false }),
  });
  assert.equal(readOnly.executionKind, "discovery_only");
  assert.equal(readOnly.execute, undefined);
  assert.match(readOnly.description, /只读/);

  const noResume = await discoverGoalCommand({
    native: legacyNative, owner, ownerRevision: "rev1",
    status: { goalCommandVersion: 1, canResumeThread: false },
    thread: { id, status: { type: "notLoaded" } },
    lookup: async () => ({ id, archived: false, writable: true }),
  });
  assert.equal(noResume.executionKind, "discovery_only");
  assert.equal(noResume.execute, undefined);
  assert.match(noResume.description, /唤醒/);
  assert.equal(calls.length, 0);

  // Writable notLoaded thread discovers rpc_action and resumes on demand against a legacy bridge.
  let currentMeta = { id, archived: false, writable: true };
  const entry = await discoverGoalCommand({
    native: legacyNative, owner, ownerRevision: "rev1",
    status: { goalCommandVersion: 1, canResumeThread: true, commandPackRevision: "builtin" },
    thread: { id, status: { type: "notLoaded" } },
    lookup: async () => currentMeta,
  });
  assert.equal(entry.executionKind, "rpc_action");
  assert.equal(calls.length, 0);

  const receipt = await entry.execute("Legacy bridge wake goal", () => {});
  assert.equal(receipt.receiptState, "accepted");
  assert.deepEqual(
    calls.map(c => c.method),
    ["thread/goal/create", "thread/read", "thread/resume", "thread/goal/create"]
  );

  // Existing goal on notLoaded legacy bridge still refuses overwrite with CODEX_GOAL_EXISTS.
  calls.length = 0;
  threadState = "notLoaded";
  await assert.rejects(
    entry.execute("Should not overwrite", () => {}),
    { status: 409, code: "CODEX_GOAL_EXISTS" }
  );
  assert.equal(existingGoal.objective, "Legacy bridge wake goal");

  // clearDesktopGoal also resumes on demand against a legacy bridge.
  calls.length = 0;
  threadState = "notLoaded";
  const cleared = await clearDesktopGoal(legacyNative, owner, id);
  assert.deepEqual(cleared, { cleared: true, goal: null });
  assert.deepEqual(
    calls.map(c => c.method),
    ["thread/goal/clear-checked", "thread/read", "thread/resume", "thread/goal/clear-checked"]
  );

  // Becoming read-only after discovery still rejects execution honestly.
  currentMeta = { id, archived: false, writable: false };
  await assert.rejects(
    entry.execute("Now read-only", () => {}),
    { status: 409, code: "SESSION_READ_ONLY" }
  );
});
