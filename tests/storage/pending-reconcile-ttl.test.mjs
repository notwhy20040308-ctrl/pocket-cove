import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import test from "node:test";
import { pendingService } from "../../gateway/application/pending-interactions.mjs";
import { pendingStore } from "../../gateway/storage/pending-interactions.mjs";

function makeNativeItem(key, idSuffix = "1") {
  const binding = { owner: "o1", session: "s1", cascadeId: "s1", trajectoryId: "t1", stepIndex: Number(idSuffix), branch: "askQuestion" };
  return {
    key,
    binding,
    closed: false,
    item: {
      sessionId: "antigravity:s1",
      platform: "antigravity",
      turnId: "turn-" + idSuffix,
      kind: "question",
      summary: "Pick one " + idSuffix,
      question: {
        items: [{
          id: "q1",
          prompt: "Pick one",
          mode: "single",
          options: [{ id: "a", label: "A" }],
          required: false,
          skippable: true,
          sensitive: false,
          textPolicy: "supplement",
        }],
      },
      availability: "available",
      canAnswer: true,
    },
  };
}

function makeRegistry(port) {
  const mod = { id: "antigravity", pendingInteractions: port };
  return { values: () => [mod] };
}

test("P0-2: stuck reconciling operation releases after reconcileTimeoutMs, restoring item to pending for retry and dismiss", async t => {
  const dir = await mkdtemp(join(tmpdir(), "pending-reconcile-ttl-"));
  const file = join(dir, "pending.sqlite");
  let failRpc = true;
  let answerCalls = 0;
  let nativeClosed = false;
  const native1 = makeNativeItem("key-retry", "1");
  const native2 = makeNativeItem("key-dismiss", "2");
  const rows = () => [
    nativeClosed ? { key: native1.key, binding: native1.binding, closed: true, desktop: false, resultHash: "hash-ok" } : native1,
    native2,
  ];

  const port = {
    observePending: async () => ({ rows: rows(), availability: "available" }),
    readPending: async binding => rows().find(r => r.binding.stepIndex === binding.stepIndex),
    expectedHash: () => "hash-ok",
    answerPending: async () => {
      answerCalls++;
      if (failRpc) throw new Error("socket hang up");
      nativeClosed = true;
      return "hash-ok";
    },
  };

  const store = pendingStore(file, { reconcileTimeoutMs: 60 });
  const service = pendingService({ store, registry: makeRegistry(port), holdWrites: false, pollMs: 25, reconcileTimeoutMs: 60 });
  t.after(async () => {
    await service.close();
    await rm(dir, { recursive: true, force: true });
  });
  await service.initialRead;

  const list = store.list({ sessionId: null, status: "pending", limit: 10 });
  const item1 = list.items.find(i => i.summary === "Pick one 1");
  const item2 = list.items.find(i => i.summary === "Pick one 2");
  assert.ok(item1 && item2);

  const answerPayload = { kind: "question", items: [{ id: "q1", optionIds: ["a"] }] };

  // 1. Trigger RPC error -> enters reconciling (202) and blocks concurrent retry with 409 INTERACTION_IN_FLIGHT.
  const firstAttempt = await service.answer(item1.interactionId, {
    operationId: "op-stuck-1",
    expectedRevision: item1.revision,
    answer: answerPayload,
  });
  assert.equal(firstAttempt.status, 202);
  assert.equal(store.active(item1.interactionId)?.stage, "reconciling");

  const blockedDetail = service.detail(item1.interactionId);
  assert.equal(blockedDetail.availability, "stale");
  assert.equal(blockedDetail.canAnswer, false);

  const inFlight = await service.answer(item1.interactionId, {
    operationId: "op-blocked-early",
    expectedRevision: blockedDetail.revision,
    answer: answerPayload,
  });
  assert.equal(inFlight.status, 409);
  assert.equal(inFlight.body.error, "INTERACTION_IN_FLIGHT");

  // Also put item2 into reconciling so we can verify dismiss recovery after timeout.
  const stuck2 = await service.answer(item2.interactionId, {
    operationId: "op-stuck-2",
    expectedRevision: item2.revision,
    answer: answerPayload,
  });
  assert.equal(stuck2.status, 202);
  const dismissBlocked = service.dismiss(item2.interactionId, {
    operationId: "op-dismiss-early",
    expectedRevision: service.detail(item2.interactionId).revision,
    mode: "skip",
  });
  assert.equal(dismissBlocked.status, 409);
  assert.equal(dismissBlocked.body.error, "INTERACTION_IN_FLIGHT");

  // 2. Wait past reconcileTimeoutMs + poll tick -> stuck operations finalize as 503 INTERACTION_UNCONFIRMED.
  await delay(140);

  const receipt1 = store.receipt(store.op("op-stuck-1"));
  assert.equal(receipt1.status, 503);
  assert.equal(receipt1.body.code, "INTERACTION_UNCONFIRMED");
  assert.equal(receipt1.body.error, "INTERACTION_UNCONFIRMED");
  assert.equal(receipt1.body.message, "原平台未确认上次操作，请重试或忽略");
  assert.equal(store.active(item1.interactionId), undefined);

  // Item 1 was restored to pending with canAnswer: true and a fresh revision.
  const restored1 = service.detail(item1.interactionId);
  assert.equal(restored1.state, "pending");
  assert.equal(restored1.availability, "available");
  assert.equal(restored1.canAnswer, true);
  assert.ok(restored1.revision > blockedDetail.revision);

  // 3. Retry on item 1 succeeds now that RPC works again!
  failRpc = false;
  const retry = await service.answer(item1.interactionId, {
    operationId: "op-retry-1",
    expectedRevision: restored1.revision,
    answer: answerPayload,
  });
  assert.equal(retry.status, 200);
  assert.equal(retry.body.interaction.state, "answered");
  assert.equal(answerCalls, 3);

  // 4. Dismiss on item 2 succeeds now that its stuck reconciling op timed out!
  const restored2 = service.detail(item2.interactionId);
  assert.equal(store.active(item2.interactionId), undefined);
  const dismissed = service.dismiss(item2.interactionId, {
    operationId: "op-dismiss-after-ttl",
    expectedRevision: restored2.revision,
    mode: "skip",
  });
  assert.equal(dismissed.status, 200);
  assert.equal(dismissed.body.interaction.state, "skipped");
});

test("P0-2: crash-reopened reconciling op expires on open native item, reconciles if closed, and clears in prune()", async t => {
  const dir = await mkdtemp(join(tmpdir(), "pending-reconcile-crash-"));
  const file = join(dir, "pending.sqlite");

  const nativeA = makeNativeItem("key-crash-open", "10");
  const nativeB = makeNativeItem("key-crash-closed", "11");

  let store = pendingStore(file, { reconcileTimeoutMs: 50 });
  const cardA = store.transaction(() => store.save(null, nativeA.binding, nativeA.key, { ...nativeA.item, state: "pending" }));
  const cardB = store.transaction(() => store.save(null, nativeB.binding, nativeB.key, { ...nativeB.item, state: "pending" }));
  store.reserve("op-crash-a", cardA.interactionId, "sig-a");
  store.reserve("op-crash-b", cardB.interactionId, "sig-b");
  store.expect("op-crash-b", "mobile-hash");
  store.close();

  // Reopen simulates gateway restart: dispatching -> reconciling.
  store = pendingStore(file, { reconcileTimeoutMs: 50 });
  assert.equal(store.active(cardA.interactionId)?.stage, "reconciling");
  assert.equal(store.active(cardB.interactionId)?.stage, "reconciling");

  // Wait past timeout, then observe: cardB is closed on native while cardA is still open.
  await delay(80);
  const port = {
    observePending: async () => ({
      rows: [
        nativeA,
        { key: nativeB.key, binding: nativeB.binding, closed: true, desktop: true, resultHash: "desktop-hash" },
      ],
      availability: "available",
    }),
    readPending: async () => undefined,
  };
  const service = pendingService({ store, registry: makeRegistry(port), holdWrites: false, pollMs: 5000, reconcileTimeoutMs: 50 });
  t.after(async () => {
    await service.close();
    await rm(dir, { recursive: true, force: true });
  });
  await service.initialRead;

  // cardB closed on native -> reconciled as dismissed_on_desktop (NOT falsely 503'd).
  assert.equal(service.detail(cardB.interactionId).state, "dismissed_on_desktop");
  assert.equal(store.receipt(store.op("op-crash-b")).status, 409);

  // cardA still open past timeout -> finalized 503 INTERACTION_UNCONFIRMED and restored to pending.
  assert.equal(store.receipt(store.op("op-crash-a")).status, 503);
  assert.equal(store.receipt(store.op("op-crash-a")).body.code, "INTERACTION_UNCONFIRMED");
  assert.equal(service.detail(cardA.interactionId).canAnswer, true);

  // prune() finalizes abandoned reconciling ops past the retention cutoff and removes them.
  store.reserve("op-prune-stuck", cardA.interactionId, "sig-prune");
  store.reconcile("op-prune-stuck");
  assert.equal(store.active(cardA.interactionId)?.op, "op-prune-stuck");
  store.prune(Date.now() + 8 * 86400_000);
  assert.equal(store.active(cardA.interactionId), undefined);
  assert.equal(store.op("op-prune-stuck"), undefined);
});

test("P-6J3: post-accept confirm wait resolves delayed closure inside one POST without stale revision churn", async t => {
  const dir = await mkdtemp(join(tmpdir(), "pending-confirm-wait-"));
  const file = join(dir, "pending.sqlite");
  let nativeClosed = false;
  const readOptions = [];
  const native = makeNativeItem("key-confirm-wait", "20");
  const currentRow = () => nativeClosed
    ? { key: native.key, binding: native.binding, closed: true, desktop: false, resultHash: "hash-delayed" }
    : native;
  const port = {
    observePending: async () => ({ rows: [currentRow()], availability: "available" }),
    readPending: async (_binding, opts) => {
      readOptions.push(opts);
      return currentRow();
    },
    expectedHash: () => "hash-delayed",
    answerPending: async () => {
      setTimeout(() => { nativeClosed = true; }, 110).unref();
      return "hash-delayed";
    },
  };
  const store = pendingStore(file);
  const service = pendingService({
    store, registry: makeRegistry(port), holdWrites: false,
    pollMs: 60_000, confirmWaitMs: 800, reconcilePollMs: 60,
  });
  t.after(async () => {
    await service.close();
    await rm(dir, { recursive: true, force: true });
  });
  await service.initialRead;

  const [item] = store.list({ sessionId: null, status: "pending", limit: 10 }).items;
  assert.equal(item.revision, 1);

  const res = await service.answer(item.interactionId, {
    operationId: "op-delayed-ok",
    expectedRevision: item.revision,
    answer: { kind: "question", items: [{ id: "q1", optionIds: ["a"] }] },
  });
  assert.equal(res.status, 200);
  assert.equal(res.body.interaction.state, "answered");
  assert.equal(res.body.interaction.revision, 2);
  assert.equal(store.active(item.interactionId), undefined);
  assert.ok(readOptions.some(o => o?.checkClosedOnly === true));
});

test("P-6J3: fast targeted reconcile loop resolves reconciling op quickly even when pollMs is long", async t => {
  const dir = await mkdtemp(join(tmpdir(), "pending-fast-reconcile-"));
  const file = join(dir, "pending.sqlite");
  let nativeClosed = false;
  const native = makeNativeItem("key-fast-reconcile", "21");
  const currentRow = () => nativeClosed
    ? { key: native.key, binding: native.binding, closed: true, desktop: false, resultHash: "hash-fast" }
    : native;
  const port = {
    observePending: async () => ({ rows: [currentRow()], availability: "available" }),
    readPending: async () => currentRow(),
    expectedHash: () => "hash-fast",
    answerPending: async () => "hash-fast",
  };
  const store = pendingStore(file);
  const service = pendingService({
    store, registry: makeRegistry(port), holdWrites: false,
    pollMs: 60_000, confirmWaitMs: 50, reconcilePollMs: 50,
  });
  t.after(async () => {
    await service.close();
    await rm(dir, { recursive: true, force: true });
  });
  await service.initialRead;

  const [item] = store.list({ sessionId: null, status: "pending", limit: 10 }).items;
  const accepted = await service.answer(item.interactionId, {
    operationId: "op-fast-reconcile",
    expectedRevision: item.revision,
    answer: { kind: "question", items: [{ id: "q1", optionIds: ["a"] }] },
  });
  assert.equal(accepted.status, 202);
  assert.equal(store.active(item.interactionId)?.stage, "reconciling");

  // Close on native shortly after -> targeted loop must settle well before 60_000ms pollMs.
  nativeClosed = true;
  const deadline = Date.now() + 800;
  while (store.active(item.interactionId) && Date.now() < deadline) {
    await delay(25);
  }
  assert.equal(store.active(item.interactionId), undefined);
  const receipt = store.receipt(store.op("op-fast-reconcile"));
  assert.equal(receipt.status, 200);
  assert.equal(receipt.body.interaction.state, "answered");
});
