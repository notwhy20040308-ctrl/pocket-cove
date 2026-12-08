import test from "node:test";
import assert from "node:assert/strict";
import { setTimeout as sleep } from "node:timers/promises";
import { createNativeExecution } from "../../../gateway/adapters/antigravity/native-execution.mjs";

test("expired closing grace settles to idle instead of deadlocking in unknown/TURN_SYNCING forever", async () => {
  const id = "7f40ead3-3a19-4240-84d4-8bc0931f01ce";
  const exec1 = "81fd1f0d-4c2c-4dd1-87b0-3f63148d7171";
  const exec2 = "92ae2e1e-5d3d-4ee2-98c1-4a74259e8282";
  let hubStatus = "CASCADE_RUN_STATUS_RUNNING";
  let stepCount = 2;
  let steps = [
    {
      type: "CORTEX_STEP_TYPE_USER_INPUT",
      status: "CORTEX_STEP_STATUS_DONE",
      metadata: { executionId: exec1, createdAt: "2026-12-08T06:51:00.000Z" },
      userInput: { items: [{ text: "hello" }] },
    },
    {
      type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE",
      status: "CORTEX_STEP_STATUS_GENERATING",
      metadata: { executionId: exec1, createdAt: "2026-12-08T06:51:05.000Z" },
      plannerResponse: { response: "working..." },
    },
  ];

  const conn = { httpPort: 41234 };
  const views = () => [{ connection: conn, summaries: { [id]: { status: hubStatus, stepCount } } }];
  const engine = createNativeExecution(
    {
      endpoint: async () => conn,
      has: target => target === id,
      invalidateSummary: () => {},
      lastViewCount: () => 1,
      owner: (list, target) => list.find(v => v.summaries?.[target]),
      summarySnapshot: async () => views(),
      trajectories: async () => ({ [id]: { status: hubStatus, stepCount } }),
      nativeRequest: async (_conn, method) => {
        if (method === "GetCascadeTrajectorySteps") return { cascadeId: id, steps };
        return {};
      },
    },
    () => undefined,
    () => {},
  );

  // 1. Observe live running turn exec1
  const runningState = await engine.recentState(id, { includeTurn: true, fresh: true });
  assert.equal(runningState.status, "running");
  assert.equal(runningState.currentTurnId, exec1);

  // 2. Hub transitions to IDLE, but trailing trajectory step belongs to another execution
  hubStatus = "CASCADE_RUN_STATUS_IDLE";
  stepCount = 3;
  steps = [
    ...steps,
    {
      type: "CORTEX_STEP_TYPE_SYSTEM_MESSAGE",
      status: "CORTEX_STEP_STATUS_DONE",
      metadata: { executionId: exec2, createdAt: "2026-12-08T06:52:00.000Z" },
    },
  ];

  const realNow = Date.now;
  let offset = 0;
  Date.now = () => realNow() + offset;
  try {
    offset = 300;
    await engine.pollExecution(id, false);
    await sleep(30);
    const firstClose = await engine.pollExecution(id, false);
    assert.equal(firstClose.status, "running");

    offset = 6500;
    await engine.pollExecution(id, false);
    await sleep(30);
    const settled = await engine.pollExecution(id, false);
    assert.equal(settled.status, "idle", "must settle to idle after closing deadline instead of deadlocking in unknown");
    assert.equal(settled.idleConfirmed, true);
    assert.equal(settled.turnId ?? null, null);

    const described = await engine.recentState(id, { includeTurn: true, fresh: true, preserveReplyOrder: true });
    assert.equal(described.status, "idle");
    assert.equal(described.idleConfirmed, true);
    assert.equal(described.currentTurnId ?? null, null);
  } finally {
    Date.now = realNow;
  }
});
