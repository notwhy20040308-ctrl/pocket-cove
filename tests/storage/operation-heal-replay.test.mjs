import assert from "node:assert/strict";
import { test } from "node:test";
import { DatabaseSync } from "node:sqlite";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { operations } from "../../gateway/storage/operations.mjs";

test("replaying a just-expired queue receipt cannot dispatch its input again", async t => {
  let now = Date.now(), dispatches = 0;
  const store = operations(":memory:", () => now);
  t.after(() => store.close());
  const send = () => store.send("test:queue", "old-input", "send once", () => {}, () => {
    dispatches++;
    return {};
  }, { mode: "queue", canReconcile: true });
  const first = await send();
  now += 25 * 3600_000;
  store.takeDue(4);
  await assert.rejects(async () => send(), error =>
    error.receipt?.reference === first.reference && error.receipt.receiptState === "rejected");
  assert.equal(dispatches, 1);
});

test("a native history echo settles an interrupted dispatch even when the response was never stored", async t => {
  const dir = await mkdtemp(join(tmpdir(), "operation-echo-"));
  const file = join(dir, "operations.sqlite");
  let store = operations(file);
  t.after(async () => { await store.close(); await rm(dir, { recursive: true, force: true }); });
  const session = "test:echo";
  const prior = await store.send(session, "interrupted-input", "one", () => {}, () => ({}), { mode: "queue" });
  await store.close();
  const db = new DatabaseSync(file);
  db.prepare("UPDATE operations SET phase='dispatching', outcome='accepted', receipt=NULL, next_check=NULL, late_check=NULL WHERE operation_id=?").run(prior.operationId);
  db.close();
  store = operations(file);
  assert.equal(store.get(prior.operationId).receiptState, "uncertain");
  store.confirmHistory(session, [{ role: "user", reference: prior.reference }]);
  assert.equal(store.get(prior.operationId).receiptState, "completed");
  assert.equal(store.get(prior.operationId).reference, prior.reference);
});
