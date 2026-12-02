import assert from "node:assert/strict";
import { test } from "node:test";
import { projectSendModes } from "../gateway/application/send-modes.mjs";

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
      assert.deepEqual(modes.immediate, { supported: true, available: active || status === "idle", wireMode: "steer",
        ...(active ? { expectedTurnId: "turn" } : status === "idle" ? { target: "new_turn" }
          : { reasonCode: status === "waiting" ? "TURN_IDLE" : "TURN_SYNCING" }) });
    }
  }
  assert.equal(projectSendModes(false, [], "idle").immediate.reasonCode, "READ_ONLY");
  assert.equal(projectSendModes(true, ["send"], "idle").immediate.reasonCode, "UNSUPPORTED");
});
