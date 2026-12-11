import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdtemp, rm } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { HttpError } from "../../gateway/shared/common.mjs";
import { operations } from "../../gateway/storage/operations.mjs";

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
