import assert from "node:assert/strict";
import { test } from "node:test";
import { projectSendModes } from "../../gateway/application/send-modes.mjs";

test("send modes reflect the foreground turn and the native queue capability", () => {
  const caps = ["send", "steer"];
  for (const acceptsRunningQueue of [false, true, undefined]) {
    for (const status of ["idle", "waiting", "unknown", "queued", "running", "streaming", "in_progress"]) {
      const active = ["running", "streaming", "in_progress"].includes(status);
      const modes = projectSendModes(true, caps, status, active ? "turn" : null,
        { acceptsRunningQueue, backgroundActive: true, immediateIdle: true });
      assert.deepEqual(modes.wait, { supported: true, available: true, wireMode: "queue", acceptsRunningQueue,
        ...(active && acceptsRunningQueue !== undefined
          ? { queueBehavior: acceptsRunningQueue ? "direct_native" : "wait_turn_end" } : {}) });
      const newTurn = status === "idle" || status === "waiting";
      assert.deepEqual(modes.immediate, { supported: true, available: active || newTurn, wireMode: "steer",
        ...(active ? { expectedTurnId: "turn" } : newTurn ? { target: "new_turn" } : { reasonCode: "TURN_SYNCING" }) });
    }
  }
  assert.equal(projectSendModes(false, [], "idle").immediate.reasonCode, "READ_ONLY");
  assert.equal(projectSendModes(true, ["send"], "idle").immediate.reasonCode, "UNSUPPORTED");
});

test("waiting and unconfirmed idle require an explicit start route and no foreground turn", () => {
  const queueOnly = ["send"];
  const queueStart = { idleQueueStart: true };
  const offer = { wireMode: "steer", supported: true, available: true, target: "new_turn" };
  for (const status of ["waiting", "idle"]) {
    assert.deepEqual(projectSendModes(true, queueOnly, status, null, queueStart).immediate, offer);
    assert.equal(projectSendModes(true, ["send", "steer"], status, null).immediate.available, false);
    assert.equal(projectSendModes(true, queueOnly, status, "foreground", queueStart).immediate.available, false);
    assert.equal(projectSendModes(true, ["steer"], status, null, queueStart).immediate.available, false);
    assert.equal(projectSendModes(false, queueOnly, status, null, queueStart).immediate.reasonCode, "READ_ONLY");
  }
  for (const status of ["unknown", "queued", "running"]) {
    assert.equal(projectSendModes(true, queueOnly, status, null, queueStart).immediate.available, false);
  }
});
