import { test } from "node:test";
import assert from "node:assert/strict";
import { deviceTarget, targetKey } from "../../gateway/contracts/device-target.mjs";

test("a destination stays tied to the original gateway across paired routes", () => {
  const work = deviceTarget("WORK", "codex:same");
  const home = deviceTarget("home", "codex:same");
  assert.equal(targetKey(work), targetKey(deviceTarget("work", "codex:same")));
  assert.notEqual(targetKey(home), targetKey(work));
  assert.throws(() => deviceTarget("", work.sessionId));
  assert.throws(() => deviceTarget("work", "same"));
});
