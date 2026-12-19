import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { once } from "node:events";
import { mkdtemp, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { codexDesktop } from "../../../gateway/adapters/codex/desktop.mjs";
import { desktopControl } from "../../../gateway/adapters/codex/native-control.mjs";
import { codexTurnFacts } from "../../../gateway/adapters/codex/turn-actions.mjs";
import { nativeResult, projectRequest } from "../../../gateway/adapters/codex/pending-mapping.mjs";
import { pendingOwner } from "../../../gateway/adapters/codex/pending-owner.mjs";
import { validateAnswer } from "../../../gateway/contracts/pending-interactions.mjs";

const THREAD_ID = "11111111-1111-4111-8111-111111111111";

async function startMockDesktop(t, state) {
  const dir = await mkdtemp(join(tmpdir(), "codex-landmine-"));
  const controlFile = join(dir, "control.json");
  const tokenFile = join(dir, "token.txt");
  const token = randomBytes(32).toString("hex");
  await writeFile(tokenFile, token, "utf8");

  const calls = [];
  const server = createServer(async (req, res) => {
    const url = new URL(req.url, "http://127.0.0.1");
    let body = "";
    for await (const chunk of req) body += chunk;
    const parsed = body ? JSON.parse(body) : undefined;
    calls.push({ path: url.pathname, search: url.search, body: parsed });

    res.setHeader("content-type", "application/json");
    if (url.pathname === "/status") {
      res.end(JSON.stringify(state.status));
      return;
    }
    if (url.pathname === "/live-reply") {
      res.end(JSON.stringify({
        threadId: url.searchParams.get("threadId"),
        turnId: url.searchParams.get("turnId"),
        items: [{ id: "item-live", type: "agentMessage", text: "live chunk" }],
      }));
      return;
    }
    if (url.pathname === "/control") {
      const { method, params } = parsed;
      if (method === "thread/permissions/read") {
        res.end(JSON.stringify({ result: { revision: "r1", permission: { approvalPolicy: "on-request", sandbox: "workspace-write" } } }));
        return;
      }
      if (method === "thread/permissions/compare-update") {
        res.end(JSON.stringify({ result: { revision: "r2", permission: { approvalPolicy: params.approvalPolicy, sandbox: params.sandbox } } }));
        return;
      }
      if (method === "thread/goal/clear-status") {
        if (state.goalProbe) await state.goalProbe;
        res.end(JSON.stringify({ result: { canClear: state.canClear ?? true } }));
        return;
      }
      if (method === "thread/goal/clear-checked") {
        res.end(JSON.stringify({ result: { cleared: true, goal: null } }));
        return;
      }
      res.end(JSON.stringify({ result: {} }));
      return;
    }
    res.statusCode = 404;
    res.end(JSON.stringify({ error: "not_found" }));
  });

  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const { port } = server.address();

  const writeControl = (extra = {}) => writeFile(controlFile, JSON.stringify({
    port, pid: process.pid, nativePid: process.pid, ...extra,
  }), "utf8");
  await writeControl({ liveReplyVersion: state.liveReplyVersion });

  t.after(async () => {
    server.closeAllConnections?.();
    await new Promise(resolve => server.close(resolve));
  });

  const registration = { controlFile, tokenFile, sessions: [THREAD_ID] };
  const desktop = codexDesktop({ codexNativeDesktop: registration }, async () => ({ archived: false }));
  const native = desktopControl(registration);
  return { desktop, native, calls, writeControl };
}

test("P0-4: Codex desktop bridge accepts v1 and v2+ integers while rejecting 0, null, undefined, and non-integers", async (t) => {
  const state = {
    liveReplyVersion: 2,
    status: {
      initialized: true,
      canRevertHistory: true,
      turnRevertVersion: 2,
      permissionSettingsVersion: 2,
      goalClearVersion: 2,
    },
  };
  const { desktop, native, calls, writeControl } = await startMockDesktop(t, state);

  // v2 accepted across all 4 capability version gates (and unlocks interrupted-turn revert)
  const capsV2 = await desktop.lifecycleCapabilities(true);
  assert.equal(capsV2.canRevertHistory, true);
  assert.equal(capsV2.canRevertInterrupted, true);
  const permReadV2 = await desktop.permissions.read(THREAD_ID);
  assert.equal(permReadV2.revision, "r1");
  const permWriteV2 = await desktop.permissions.write(THREAD_ID, {
    expectedRevision: "r1", sandbox: "workspace-write", approvalPolicy: "never",
  });
  assert.equal(permWriteV2.revision, "r2");
  if (typeof desktop.canClearGoal === "function") {
    assert.equal(await desktop.canClearGoal(THREAD_ID), true);
    const clearedV2 = await desktop.clearGoal(THREAD_ID);
    assert.equal(clearedV2.cleared, true);
  }
  if (typeof native.liveReply === "function") {
    const liveV2 = await native.liveReply(THREAD_ID, "turn-1");
    assert.equal(liveV2?.length, 1);
    assert.equal(liveV2[0].text, "live chunk");
  }

  // v1 remains accepted
  state.status = {
    initialized: true,
    canRevertHistory: true,
    turnRevertVersion: 1,
    permissionSettingsVersion: 1,
    goalClearVersion: 1,
  };
  await writeControl({ liveReplyVersion: 1 });
  const capsV1 = await desktop.lifecycleCapabilities(true);
  assert.equal(capsV1.canRevertHistory, true);
  assert.equal(capsV1.canRevertInterrupted, false);
  assert.equal((await desktop.permissions.read(THREAD_ID)).revision, "r1");
  if (typeof desktop.canClearGoal === "function") {
    assert.equal(await desktop.canClearGoal(THREAD_ID), true);
  }
  if (typeof native.liveReply === "function") {
    assert.equal((await native.liveReply(THREAD_ID, "turn-1"))?.length, 1);
  }

  // Invalid versions (0, -1, null, undefined, non-integer, string) must all be rejected
  for (const bad of [0, -1, null, undefined, 1.5, "1", "2"]) {
    state.status = {
      initialized: true,
      canRevertHistory: true,
      turnRevertVersion: bad,
      permissionSettingsVersion: bad,
      goalClearVersion: bad,
    };
    await writeControl({ liveReplyVersion: bad });
    assert.equal((await desktop.lifecycleCapabilities(true)).canRevertHistory, false, `turnRevertVersion=${String(bad)}`);
    assert.deepEqual(await desktop.permissions.read(THREAD_ID), { reason: "PERMISSIONS_OWNER_UPGRADE_REQUIRED" }, `permissionSettingsVersion=${String(bad)}`);
    if (typeof desktop.canClearGoal === "function") {
      assert.equal(await desktop.canClearGoal(THREAD_ID), false, `goalClearVersion=${String(bad)}`);
      await assert.rejects(() => desktop.clearGoal(THREAD_ID), { code: "CODEX_GOAL_UNAVAILABLE" });
    }
    if (typeof native.liveReply === "function") {
      const beforeCalls = calls.length;
      assert.equal(await native.liveReply(THREAD_ID, "turn-1"), undefined, `liveReplyVersion=${String(bad)}`);
      assert.equal(calls.length, beforeCalls, "liveReply must not hit /live-reply when version is invalid");
    }
  }
});

test("P0-5b: command() defaults omitted availableDecisions and matches execpolicy_amendment structurally with extra upstream fields", () => {
  const method = "item/commandExecution/requestApproval";
  const base = { threadId: "t", turnId: "u", itemId: "i", command: "npm test", cwd: "D:/repo" };

  // Omitted availableDecisions defaults to allow_once + deny
  const defaulted = projectRequest(method, base);
  assert.ok(defaulted);
  assert.deepEqual(defaulted.approval.decisions.map(d => d.id), ["allow_once", "deny"]);
  validateAnswer(defaulted, { kind: "approval", decision: "allow_once" });
  assert.deepEqual(nativeResult(defaulted, { kind: "approval", decision: "allow_once" }), { decision: "accept" });
  assert.deepEqual(nativeResult(defaulted, { kind: "approval", decision: "deny" }), { decision: "decline" });
  // Non-array availableDecisions is still rejected
  assert.equal(projectRequest(method, { ...base, availableDecisions: "accept" }), undefined);

  // Extra upstream fields on acceptWithExecpolicyAmendment preserve allow_always while echoing offered decision
  const prefix = ["npm", "test"];
  const offeredRule = {
    acceptWithExecpolicyAmendment: {
      execpolicy_amendment: prefix,
      description: "Allow running npm test",
      scope: "workspace",
    },
    label: "Always allow npm test",
  };
  const enriched = projectRequest(method, {
    ...base,
    proposedExecpolicyAmendment: prefix,
    availableDecisions: ["accept", "decline", "acceptForSession", offeredRule],
  });
  assert.ok(enriched);
  assert.deepEqual(enriched.approval.decisions.map(d => d.id), ["allow_once", "deny", "allow_session", "allow_always"]);
  validateAnswer(enriched, { kind: "approval", decision: "allow_always" });
  assert.deepEqual(nativeResult(enriched, { kind: "approval", decision: "allow_always" }), { decision: offeredRule });

  // Forged / mismatched / malformed / duplicate amendment rules must still NOT offer allow_always
  for (const badParams of [
    { ...base, proposedExecpolicyAmendment: ["npm", "run"], availableDecisions: ["accept", "decline", offeredRule] },
    { ...base, proposedExecpolicyAmendment: ["npm", "test"], availableDecisions: ["accept", "decline", { acceptWithExecpolicyAmendment: { execpolicy_amendment: ["npm", ""] } }] },
    { ...base, proposedExecpolicyAmendment: ["npm", "test"], availableDecisions: ["accept", "decline", { acceptWithExecpolicyAmendment: { execpolicy_amendment: "npm test" } }] },
    { ...base, proposedExecpolicyAmendment: ["npm", "test"], availableDecisions: ["accept", "decline", offeredRule, offeredRule] },
  ]) {
    const view = projectRequest(method, badParams);
    assert.ok(view);
    assert.throws(() => validateAnswer(view, { kind: "approval", decision: "allow_always" }));
  }
});

test("P0-5b: files() keeps paths and allow_once/allow_session for unknown kind.type and missing/binary diff while keeping grantRoot and missing changes locked down", () => {
  const method = "item/fileChange/requestApproval";
  const base = { threadId: "t", turnId: "u", itemId: "i", reason: "Rename & update binary asset" };

  // Unknown kind.type ("rename") + missing/non-string diff (binary)
  const mixedChanges = [
    { path: "src/old.mjs", kind: { type: "rename", move_path: "src/new.mjs" }, diff: "" },
    { path: "assets/logo.png", kind: { type: "binary" }, diff: null },
    { path: "scripts/run.sh" },
  ];
  const view = projectRequest(method, base, mixedChanges);
  assert.ok(view);
  assert.equal(view.approval.preview, "complete");
  assert.match(view.approval.subject, /src\/old\.mjs → src\/new\.mjs/);
  assert.match(view.approval.subject, /assets\/logo\.png/);
  assert.match(view.approval.subject, /scripts\/run\.sh/);
  assert.deepEqual(view.approval.decisions.map(d => d.id), ["allow_once", "deny", "allow_session"]);
  assert.equal(view.approval.changes[1].diff, "");
  assert.equal(view.approval.changes[2].kind.type, "unknown");
  validateAnswer(view, { kind: "approval", decision: "allow_once" });
  validateAnswer(view, { kind: "approval", decision: "allow_session" });

  // grantRoot still restricts decisions to deny only
  const granted = projectRequest(method, { ...base, grantRoot: "D:/" }, mixedChanges);
  assert.deepEqual(granted.approval.decisions.map(d => d.id), ["deny"]);

  // Missing changes or invalid path still restricts to deny only
  assert.deepEqual(projectRequest(method, base, undefined).approval.decisions.map(d => d.id), ["deny"]);
  assert.deepEqual(projectRequest(method, base, [{ path: "   ", kind: { type: "update" }, diff: "+a" }]).approval.decisions.map(d => d.id), ["deny"]);
});

test("P0-5b: questions() renders when isBlocking is omitted while still skipping explicit isBlocking=false", () => {
  const method = "item/tool/requestUserInput";
  const q = { id: "env", question: "Pick target?", options: [{ label: "dev", description: "Dev" }], isOther: false };

  // Omitted isBlocking -> defaults to blocking and renders
  const writes = [];
  const owner = pendingOwner({ lane: "desktop", sessionKey: id => "codex:" + id, write: p => writes.push(p) });
  owner.packet({ id: 99, method, params: { threadId: "t", turnId: "u", itemId: "i", questions: [q] } });
  const rows = owner.observePending().rows;
  assert.equal(rows.length, 1);
  const optId = rows[0].item.question.items[0].options[0].id;
  const answer = { kind: "question", items: [{ id: "env", optionIds: [optId] }] };
  validateAnswer(rows[0].item, answer);
  owner.answer(rows[0].binding, rows[0].nativeRevision, answer, "op-default-blocking");
  assert.deepEqual(writes, [{ id: 99, result: { answers: { env: { answers: ["dev"] } } } }]);

  // Explicit isBlocking: false -> still skipped
  assert.equal(projectRequest(method, { threadId: "t", turnId: "u", itemId: "i", isBlocking: false, questions: [q] }), undefined);
});

test("message browsing shares a pending goal read for one session and desktop binding", async t => {
  const release = Promise.withResolvers();
  const state = { status: { initialized: true, goalClearVersion: 1 }, goalProbe: release.promise };
  const first = await startMockDesktop(t, state);
  const second = await startMockDesktop(t, { status: state.status, canClear: false });
  const browse = () => first.desktop.canClearGoal(THREAD_ID, { browsing: true });
  const readA = browse();
  const readB = browse();
  release.resolve();
  assert.deepEqual(await Promise.all([readA, readB]), [true, true]);
  const goalReads = () => first.calls.filter(call => call.body?.method === "thread/goal/clear-status").length;
  assert.equal(goalReads(), 1);
  await first.desktop.canClearGoal(THREAD_ID);
  assert.equal(goalReads(), 2);
  await first.writeControl({ port: (await second.native.binding()).port });
  assert.equal(await browse(), false);
  assert.equal(second.calls.filter(call => call.body?.method === "thread/goal/clear-status").length, 1);
});

test("ISS-467: codexTurnFacts enables rollback on interrupted/failed turns for v2 bridges and degrades safely on v1", async () => {
  const makeCall = (headStatus) => async (method) => {
    if (method === "thread/read") {
      return { thread: { id: THREAD_ID, historyMode: "paginated", status: { type: "idle" }, cwd: "D:/workspace", model: "gpt-6.2-sol" } };
    }
    if (method === "thread/turns/list") {
      return { data: [{ id: "turn-head", status: headStatus, items: [{ type: "userMessage", id: "msg-1", content: [{ type: "text", text: "draw pelican" }] }] }] };
    }
    if (method === "thread/queue/list") return { data: [] };
    throw new Error("unexpected rpc: " + method);
  };

  for (const status of ["interrupted", "failed"]) {
    const v2 = await codexTurnFacts(makeCall(status), THREAD_ID, { turnId: "turn-head", messageId: "msg-1" }, { allowInterruptedRollback: true });
    assert.equal(v2.canRollback, true, `v2 ${status} should allow rollback`);
    assert.equal(v2.rollbackReason, null);
    assert.equal(v2.interruptedEditReason, undefined);

    const v1 = await codexTurnFacts(makeCall(status), THREAD_ID, { turnId: "turn-head", messageId: "msg-1" }, { allowInterruptedRollback: false });
    assert.equal(v1.canRollback, false, `v1 ${status} must degrade safely`);
    assert.match(v1.rollbackReason, /重启 Codex 桌面桥/);
    assert.equal(v1.interruptedEditReason, null);
  }
});
