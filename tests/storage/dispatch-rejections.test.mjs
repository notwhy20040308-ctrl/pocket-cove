import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { HttpError } from "../../gateway/shared/common.mjs";
import { operations } from "../../gateway/storage/operations.mjs";

test("an ambiguous 422 after upstream records the input leaves its receipt eligible for reconciliation", async t => {
  const operationId = "ambiguous-422-reconcile";
  const sessionId = "codex:fixture-422";
  const text = "already admitted";
  let sends = 0;
  let admittedReference;
  const directory = await mkdtemp(join(tmpdir(), "pocket-dispatch-"));
  const file = join(directory, "operations.sqlite");
  let store = operations(file);
  t.after(async () => {
    await store.close();
    await rm(directory, { recursive: true, force: true });
  });
  const send = () => store.send(
    sessionId,
    operationId,
    text,
    () => ({}),
    () => {
      sends++;
      admittedReference = "native-admitted";
      throw new HttpError(422, "UPSTREAM_REJECTED", "upstream returned ambiguous 422 after recording input");
    },
    { mode: "queue", canReconcile: true, expectedText: text },
  );
  await assert.rejects(send, { status: 422, code: "UPSTREAM_REJECTED" });
  assert.equal(store.get(operationId).receiptState, "uncertain");
  assert.throws(send, { status: 422, code: "UPSTREAM_REJECTED" });
  assert.equal(sends, 1);

  await store.close();
  store = operations(file);
  assert.equal(store.get(operationId).receiptState, "uncertain");
  const due = store.takeDue(4).find(receipt => receipt.operationId === operationId);
  assert.ok(due);
  store.observe(operationId, {
    sessionId,
    operationId,
    state: "completed",
    nativeRef: admittedReference,
    observedText: text,
  });
  assert.equal(store.get(operationId).receiptState, "completed");
});

test("preparation 422 keeps its error and never enters reconciliation", async t => {
  const store = operations(":memory:");
  t.after(() => store.close());
  await assert.rejects(() => store.send("codex:fixture", "preparation-422", "text", () => {
    throw new HttpError(422, "FIXTURE_VALIDATION", "invalid input");
  }, () => assert.fail("preparation failure dispatched"), { mode: "steer", canReconcile: true }),
  { status: 422, code: "FIXTURE_VALIDATION" });
  assert.equal(store.get("preparation-422").receiptState, "rejected");
  assert.deepEqual(store.takeDue(4), []);
});
