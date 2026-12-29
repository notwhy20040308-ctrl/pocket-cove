import { test } from "node:test";
import assert from "node:assert/strict";
import { classifySessionOperator, buildSmartTargets } from "../gateway/groups/session-classification.mjs";

test("worker detection and pinned self classification use distinct allowlists", () => {
  const options = { knownPrefixes: ["XY", "AB"], selfPrefixes: ["AB"] };
  assert.equal(classifySessionOperator({ title: "XY-123456", status: "running" }, options).operatorKind, "ai_worker");
  assert.equal(classifySessionOperator({ title: "HTTP-404", status: "running" }, options).operatorKind, "human");
  const target = title => buildSmartTargets([{ id: "one", title, pinned: true }], options)[0].name;
  assert.equal(target("[XY-001] note"), target("note"));
  assert.notEqual(target("[XY-001] note"), target("ISS-123456"));
  assert.equal(target("[AB-900000] note"), target("ISS-123456"));
  assert.equal(target("[TEAM] note"), "TEAM");
});
