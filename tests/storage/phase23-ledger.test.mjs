import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, resolve, sep } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { codexWorkFact } from "../../gateway/adapters/codex/adapter.mjs";
import { codexSessionCommands } from "../../gateway/adapters/codex/session-commands.mjs";
import { createSession } from "../../gateway/application/session-creation.mjs";
import { FirstMessage } from "../../gateway/contracts/session-commands.mjs";
import { HttpError } from "../../gateway/shared/common.mjs";
import { operations } from "../../gateway/storage/operations.mjs";
import { sessionMutations } from "../../gateway/storage/session-mutations.mjs";

async function storePath(t, name) {
  const parent = resolve(process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-test"));
  await mkdir(parent, { recursive: true });
  const directory = await mkdtemp(join(parent, "phase23-ledger-"));
  t.after(async () => {
    assert(directory.startsWith(parent + sep + "phase23-ledger-"));
    await rm(directory, { recursive: true, force: true });
  });
  return join(directory, name);
}

test("native admission releases the local successor while both native receipts remain observable", async () => {
  const store = operations(":memory:");
  const key = "test:session";
  try {
    const head = await store.send(key, "ahead", "one", () => {}, () => ({
      admissionId: "queue-a", ticket: "queue-a", startUnconfirmed: true,
    }), { mode: "queue", canReconcile: true, expectedText: "one" });
    assert.equal(head.admissionId, "queue-a");
    assert.equal(head.queueDisposition, "native_queued");
    assert(head.nextObservationAt);

    await store.send(key, "behind", "two", () => {
      assert.equal(store.queueHead(key, "behind"), undefined);
    }, () => ({ admissionId: "queue-b" }), { mode: "queue", canReconcile: true, expectedText: "two" });
    assert.deepEqual(store.takeDue(4).map(row => row.operationId), ["ahead", "behind"]);

    const fact = { sessionId: key, operationId: "ahead", admissionId: "queue-a", inputId: "input-a", turnId: "turn-a" };
    store.observe("ahead", { ...fact, state: "applied" });
    assert.deepEqual(store.observationContext("ahead"), { admissionId: "queue-a", inputId: "input-a", turnId: "turn-a", nativeTarget: undefined });
    assert.equal(store.get("ahead").ticket, "queue-a");
    store.observe("ahead", { ...fact, turnId: "turn-b", state: "completed" });
    assert.equal(store.get("ahead").receiptState, "applied");
    store.observe("ahead", { ...fact, state: "completed", turnOutcome: "completed" });
    assert.equal(store.get("ahead").receiptState, "completed");
    assert.equal(store.get("ahead").nextObservationAt, undefined);
  } finally {
    await store.close();
  }
});

test("an ambiguous queue head can be skipped without replay and its late receipt still advances", async () => {
  const key = "test:session";
  let now = Date.now();
  let calls = 0;
  const clocked = operations(":memory:", () => now);
  try {
    const opts = { mode: "queue", canReconcile: true, expectedText: "one" };
    const first = () => clocked.send(key, "a", "one", () => {}, () => {
      calls++;
      return { ticket: "queue-a", startUnconfirmed: true };
    }, opts);
    await first();
    const next = () => clocked.send(key, "b", "two", () => {
      const ahead = clocked.queueHead(key, "b");
      if (ahead) throw Object.assign(new HttpError(409, "WAITING_FOR_QUEUE_HEAD", "fixture"), { waitingAhead: ahead });
    }, () => ({ admissionId: "queue-b" }), { mode: "queue", canReconcile: true });
    assert.equal((await next()).waitReason, "WAITING_FOR_QUEUE_HEAD");
    assert.equal(clocked.settleUnconfirmed(key, "a", 0, "skipped"), true);
    assert.equal(clocked.get("a").queueDisposition, "skipped");
    assert.equal((await next()).receiptState, "queued");
    assert.throws(first, { code: "DELIVERY_UNCERTAIN" });
    assert.equal(calls, 1);

    const fact = { sessionId: key, operationId: "a", admissionId: "queue-a", state: "queued" };
    now += 61_000;
    assert(clocked.takeDue(4).some(row => row.operationId === "a"));
    clocked.observe("a", fact);
    assert.equal(clocked.get("a").receiptState, "queued");
    clocked.observe("a", { ...fact, inputId: "input-a", turnId: "turn-a", state: "completed" });
    assert.equal(clocked.get("a").receiptState, "completed");
    assert.equal(clocked.get("b").admissionId, "queue-b");
    assert.equal(calls, 1);
  } finally {
    await clocked.close();
  }
});

test("preparation pins the native target before attachment I/O and resumes on the same operation", async (t) => {
  const file = await storePath(t, "operations.sqlite");
  const key = "test:main";
  let now = Date.now();
  let submissions = 0;
  const opts = { mode: "queue", canReconcile: true, attachmentIds: ["attachment"] };
  let store = operations(file, () => now);
  try {
    const waiting = await store.send(key, "upload", "message", async (_profile, { pinNativeTarget }) => {
      await pinNativeTarget("conversation-a");
      throw Object.assign(new HttpError(503, "WAITING_FOR_LUMI_UPLOAD", "fixture"), { retryPreparation: true });
    }, () => assert.fail("send called during attachment retry"), opts);
    assert.equal(waiting.receiptState, "accepted");
    assert.equal(waiting.waitReason, "WAITING_FOR_LUMI_UPLOAD");
    assert.equal(waiting.nextObservationAt, undefined);
  } finally {
    await store.close();
  }
  now += 1001;
  store = operations(file, () => now);
  try {
    await assert.rejects(store.send(key, "upload", "message", (_profile, { nativeTarget }) => {
      assert.equal(nativeTarget, "conversation-a");
      return { nativeTarget };
    }, () => {
      submissions++;
      throw Object.assign(new HttpError(409, "NATIVE_TARGET_CHANGED", "fixture"), { deliveryRejected: true });
    }, opts), { code: "NATIVE_TARGET_CHANGED" });
    const receipt = store.get("upload");
    assert.equal(receipt.receiptState, "rejected");
    assert.equal(store.observationContext("upload").nativeTarget, "conversation-a");
    assert.equal(submissions, 1);
    assert.throws(() => store.send(key, "upload", "message", () => assert.fail(), () => assert.fail(), opts),
      { code: "NATIVE_TARGET_CHANGED" });
  } finally {
    await store.close();
  }
});

test("the create result and first input ID survive interruption before sending", async (t) => {
  const file = await storePath(t, "lifecycle.sqlite");
  const input = { agent: "test", operationId: "create-parent", initialMessage: "start something" };
  let creates = 0;
  let sends = 0;
  const commands = {
    capabilities: { canCreate: true, firstMessage: FirstMessage.AFTER_CREATE },
    session: {
      async create({ onCreated }) {
        creates++;
        onCreated("native", { title: "New conversation" });
        throw new Error("interrupted after native creation");
      },
    },
  };
  const setup = {
    registry: new Map([["test", commands]]),
    aliases: { set: () => {} },
    projectSession: session => session,
    sendFirst: async (key, body) => {
      assert.equal(key, "test:native");
      assert.equal(body.text, input.initialMessage);
      sends++;
      return { operationId: body.clientOpId, receiptState: "queued" };
    },
  };
  let ledger = sessionMutations(file);
  try {
    await assert.rejects(ledger.run("create", input, provision => createSession(setup, input, provision)), /interrupted/);
  } finally {
    await ledger.close();
  }

  const rollbackReader = new DatabaseSync(file, { readOnly: true });
  const row = rollbackReader.prepare("SELECT result FROM session_mutations WHERE id=?").get(input.operationId);
  rollbackReader.close();
  const checkpoint = JSON.parse(row.result).value;
  assert.match(checkpoint.initialOperationId, /^create-[\da-f]{64}$/);
  assert.equal(checkpoint.session.id, "test:native");

  ledger = sessionMutations(file);
  try {
    assert.equal(ledger.receipt(input.operationId).result.initialOperationId, checkpoint.initialOperationId);
    const execute = provision => createSession(setup, input, provision);
    const [a, b] = await Promise.all([ledger.run("create", input, execute), ledger.run("create", input, execute)]);
    assert.equal(a.replayed, true);
    assert.equal(a.initialOperationId, checkpoint.initialOperationId);
    assert.equal(b.operation.operationId, checkpoint.initialOperationId);
    assert.equal(creates, 1);
    assert.equal(sends, 1);
  } finally {
    await ledger.close();
  }
});

test("Codex records the native create result even if the following naming RPC fails", async () => {
  const calls = [];
  let initialSends = 0;
  const nativeId = "0bc9bfc3-ac8f-4cae-89ff-164de97ce4cd";
  const ledger = sessionMutations(":memory:");
  const adapter = codexSessionCommands({
    ensureRpc: () => ({
      withWriter: task => task({
        call(method) {
          calls.push(method);
          if (method === "thread/start") return { thread: { id: nativeId, cwd: "test-workspace" } };
          throw new Error("name RPC failed after commit");
        },
      }, () => {}),
    }),
    nativeId: /^[a-f0-9-]{36}$/,
    bridge: { has: () => false },
    config: { codexManagedInstance: true },
  });
  const setup = {
    registry: new Map([["codex", { capabilities: { canCreate: true, firstMessage: FirstMessage.AFTER_CREATE }, session: adapter }]]),
    aliases: { set: () => {} },
    projectSession: session => session,
    sendFirst: async (_key, body) => {
      initialSends++;
      return { operationId: body.clientOpId, receiptState: "queued" };
    },
  };
  const input = { agent: "codex", operationId: "create-not-named", initialMessage: "first" };
  const execute = provision => createSession(setup, input, provision);
  try {
    await assert.rejects(ledger.run("create", input, execute), { code: "CODEX_CREATE_FAILED" });
    const recorded = ledger.receipt(input.operationId).result;
    assert.equal(recorded.session.id, "codex:" + nativeId);
    assert.equal(recorded.session.workspace, "test-workspace");
    assert.equal(initialSends, 0);
    const resumed = await ledger.run("create", input, execute);
    assert.equal(resumed.initialOperationId, recorded.initialOperationId);
    assert.equal(resumed.operation.operationId, recorded.initialOperationId);
    assert.equal(initialSends, 1);
    assert.deepEqual(calls, ["thread/start", "thread/name/set"]);
  } finally {
    await ledger.close();
  }
});

async function assertCodexReceiptReplay(t, mode) {
  const file = await storePath(t, "operations.sqlite");
  const rollout = file + ".jsonl";
  const thread = "0bc9bfc3-ac8f-4cae-89ff-164de97ce4cd";
  const sessionId = "codex:" + thread;
  const operationId = "original-operation";
  const source = "Identical prompt";
  const turnId = "native-turn";
  const admissionId = "native-queue-admission";
  const adapter = codexSessionCommands({
    bridge: { has: () => false },
    config: {},
    get: async () => ({ file: rollout }),
    codexWorkFact,
    ensureRpc: () => ({
      withWriter: work => work({
        async call(method, params) {
          if (method === "thread/resume") return {};
          if (method === "thread/queue/add") {
            assert.equal(params.clientUserMessageId, operationId);
            return { queuedSubmission: { id: admissionId } };
          }
          assert.equal(method, "thread/queue/start");
          return { turn: { id: turnId } };
        },
      }, () => {}),
    }),
  });
  const event = (type, turn_id, result) => ({ type: "event_msg", payload: { type, turn_id, last_agent_message: result } });
  const label = mode === "queue" ? "AgentPocket 协作" : "AgentPocket";
  const input = (id, reference, turn_id) => ({
    type: "response_item",
    payload: { type: "message", role: "user", id, internal_chat_message_metadata_passthrough: { turn_id },
      content: [{ type: "input_text", text: "【" + label + " " + reference + "】\n" + source }] },
  });
  const append = (...records) => appendFile(rollout, records.map(value => JSON.stringify(value)).join("\n") + "\n");
  let store = operations(file);
  const observe = async (reference) =>
    store.observe(operationId, await adapter.observe(thread, operationId, reference, undefined, false, undefined,
      store.observationContext(operationId)));
  try {
    const queued = await store.send(sessionId, operationId, source, () => {}, () =>
      adapter.send(thread, source, operationId, store.get(operationId).reference, [], mode === "queue", mode, { kind: "background" }),
    { mode, ...(mode ? { expectedText: source } : {}), canReconcile: true });
    assert.equal(queued.receiptState, "queued");
    assert.equal(queued.admissionId, admissionId);
    assert.equal(queued.turnId, turnId);
    const { reference } = queued;
    await append(event("task_started", "wrong-turn"), input("wrong-input", reference, "wrong-turn"),
      event("task_complete", "wrong-turn", "wrong result"), event("task_started", turnId),
      input("unrelated-input", "P-999", turnId));
    await observe(reference);
    assert.equal(store.get(operationId).receiptState, "queued");

    await append(input("native-input", reference, turnId), event("task_complete", "another-turn", "wrong result"));
    await observe(reference);
    assert.equal(store.get(operationId).receiptState, "applied");
    assert.equal(store.get(operationId).inputId, "native-input");

    await store.close();
    store = operations(file);
    await append({ type: "response_item", payload: { type: "reasoning", text: "x".repeat(1024 * 1024) } },
      event("task_complete", turnId, "correct result"));
    await observe(reference);
    const final = store.get(operationId);
    assert.equal(final.state, "completed");
    assert.equal(final.turnOutcome, "completed");
    assert.equal(final.result, "correct result");
    assert.equal(final.inputId, "native-input");
    assert.equal(final.admissionId, admissionId);
  } finally {
    await store.close();
  }
}

test("Codex background queue binds the original input and terminal turn across restart", t => assertCodexReceiptReplay(t, "queue"));
test("Codex background first input binds by its exact legacy payload across restart", t => assertCodexReceiptReplay(t));

test("a persisted managed creation rejects a same-ID purpose change", async () => {
  const ledger = sessionMutations(":memory:");
  let calls = 0;
  const setup = {
    registry: new Map([["test", {
      capabilities: { canCreate: true, firstMessage: FirstMessage.AFTER_CREATE },
      session: {
        async create({ purpose }) {
          assert.equal(purpose, "managed");
          calls++;
          return { id: "native", session: { id: "test:native" } };
        },
      },
    }]]),
    aliases: { set: () => {} },
    projectSession: value => value,
  };
  const request = { agent: "test", operationId: "managed-create", purpose: "managed" };
  const run = input => ledger.run("create", input, provision => createSession(setup, input, provision));
  try {
    assert.equal((await run(request)).session.id, "test:native");
    assert.equal((await run(request)).replayed, true);
    assert.throws(() => run({ agent: request.agent, operationId: request.operationId }), { code: "OP_CONFLICT" });
    await assert.rejects(run({ ...request, operationId: "undefined-purpose", purpose: "other" }),
      { code: "INVALID_SESSION_PURPOSE" });
    assert.equal(calls, 1);
  } finally {
    await ledger.close();
  }
});
