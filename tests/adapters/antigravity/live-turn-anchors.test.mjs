import assert from "node:assert/strict";
import { test } from "node:test";
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";
import { createNativeExecution } from "../../../gateway/adapters/antigravity/native-execution.mjs";
import { createNativeTurnActions } from "../../../gateway/adapters/antigravity/native-turn-actions.mjs";
import { incompleteTurnInput } from "../../../gateway/contracts/turn-actions.mjs";
import { agId, fixture, fixtureDirectory, local, path, response, subscribe } from "../../e2e/gateway/fixture.mjs";

const session = "cascade-fixture";
const first = "execution-first", second = "execution-second";
function step(type, run, text) {
  return { type: "CORTEX_STEP_TYPE_" + type, status: "CORTEX_STEP_STATUS_DONE",
    metadata: { executionId: run, createdAt: "2026-12-04T02:00:00Z" },
    ...(type === "USER_INPUT" && { userInput: { items: [{ text: text ?? "input" }] } }),
    ...(type === "PLANNER_RESPONSE" && { plannerResponse: { response: text ?? "reply" } }) };
}
function reply(run) {
  return { ...step("PLANNER_RESPONSE", run), status: "CORTEX_STEP_STATUS_GENERATING" };
}
function setup(steps, { cacheInventory = false } = {}) {
  const channel = { httpPort: 43210, csrfToken: "fixture" };
  const calls = [], saved = [];
  const state = { steps, status: "RUNNING" };
  const summaries = () => ({ [session]: { stepCount: state.steps.length, status: "CASCADE_RUN_STATUS_" + state.status } });
  const inventory = [];
  let sampled;
  const bridge = {
    endpoint: () => channel, has: id => id === session,
    summarySnapshot: async (maxAge = 800) => {
      const at = Date.now();
      if (!cacheInventory || !sampled || at - sampled.at >= maxAge) {
        inventory.push(at);
        sampled = { at, views: [{ connection: channel, summaries: summaries() }] };
      }
      return sampled.views;
    },
    trajectories: summaries, owner: (views, id) => views.find(view => Object.hasOwn(view.summaries, id)),
    invalidateSummary() { sampled = undefined; },
    async nativeRequest(connection, method, body) {
      assert.equal(connection, channel);
      assert.equal(body.cascadeId, session);
      calls.push({ method, ...body });
      if (method === "GetCascadeTrajectorySteps") {
        const rows = state.steps.slice(body.stepOffset, body.limit === undefined ? undefined : body.stepOffset + body.limit);
        return { steps: state.readPage ? state.readPage(rows, body) : rows };
      }
      if (method === "GetRevertPreview") {
        state.onPreview?.();
        return { codeEditPreviews: [{ fileUri: "file:///work/demo.kt", actionType: "CODE_REVERT_ACTION_TYPE_MODIFY" }] };
      }
      assert.equal(method, "RevertToCascadeStep");
      state.steps.length = body.stepIndex + 1;
      return {};
    },
  };
  const engine = createNativeExecution(bridge, () => undefined, (_, rows) => saved.push(...rows));
  const actions = createNativeTurnActions({ connectionFile: "fixture" }, bridge, engine);
  async function observe() {
    const status = await engine.recentState(session, { includeTurn: true, fresh: true });
    const snapshot = engine.watch(session).snapshot();
    assert.equal(status.currentTurnId, snapshot.activeTurnId);
    return snapshot;
  }
  return { actions, calls, engine, inventory, observe, saved, state };
}

test("stream polls read fresh reply text without fetching the entire native inventory each time", async t => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-12-07T12:00:00Z") });
  const draft = reply(first);
  const f = setup([step("USER_INPUT", first), draft], { cacheInventory: true });
  assert.equal((await f.observe()).messages.at(-1).text, "reply");
  assert.equal(f.inventory.length, 1, "a fresh status and its execution share one inventory");
  for (let i = 0; i < 3; i++) {
    t.mock.timers.tick(200);
    draft.plannerResponse.response = "partial " + i;
    await f.engine.pollExecution(session);
    assert.equal(f.engine.watch(session).snapshot().messages.at(-1).text, "partial " + i);
  }
  assert.equal(f.inventory.length, 1);
  t.mock.timers.tick(200);
  await f.engine.pollExecution(session);
  assert.equal(f.inventory.length, 2);
  f.state.status = "IDLE";
  assert.equal((await f.engine.recentState(session, { fresh: true })).status, "idle");
  assert.equal(f.inventory.length, 3, "explicit fresh status still bypasses the shared inventory cache");
});

test("live and terminal planner frames use the scoped native user step even outside the SSE tail", async () => {
  const steps = Array.from({ length: 160 }, () => step("GENERIC", second));
  steps[1] = step("USER_INPUT", second);
  steps.push(reply(second));
  const f = setup(steps);
  const live = await f.observe();
  assert.equal(live.activeTurnId, second);
  assert.deepEqual(live.messages.map(m => [m.id, m.turnId, m.status]), [["ag-160", "ag-1", "streaming"]]);
  assert.ok(f.calls.some(call => call.stepOffset === 0));

  steps.at(-1).status = "CORTEX_STEP_STATUS_DONE";
  steps.push(...Array.from({ length: 9 }, () => step("GENERIC", second)));
  f.state.status = "IDLE";
  let terminal;
  for (let i = 0; i < 25 && !terminal?.terminalTurnId; i++) {
    terminal = await f.engine.pollExecution(session);
    if (!terminal.terminalTurnId) await sleep(25);
  }
  assert.equal(terminal.terminalTurnId, second);
  assert.deepEqual(terminal.terminalMessages.map(m => [m.id, m.turnId]), [["ag-160", "ag-1"]]);
  assert.equal(f.saved.find(m => m.id === "ag-160").turnId, "ag-1");
});

test("a late reply, a system execution and unverified native origins never borrow a user anchor", async () => {
  for (const boundary of [
    step("USER_INPUT", second), step("USER_INPUT", undefined), step("SYSTEM_MESSAGE", first),
    { ...step("USER_INPUT", first), metadata: { executionId: first, source: "CORTEX_STEP_SOURCE_SYSTEM" } },
    { ...step("USER_INPUT", first), metadata: { executionId: first,
      sourceTrajectoryStepInfo: { cascadeId: "another-cascade", stepIndex: 1 } } },
    { ...step("USER_INPUT", first), metadata: { executionId: first,
      sourceTrajectoryStepInfo: { cascadeId: session, stepIndex: 99 } } },
  ]) {
    const f = setup([step("USER_INPUT", first), boundary, reply(first)]);
    const message = (await f.observe()).messages.at(-1);
    assert.equal(message.id, "ag-2");
    assert.equal(message.turnId, undefined);
  }
  const foreign = reply(first);
  foreign.metadata.sourceTrajectoryStepInfo = { cascadeId: "other", stepIndex: 1 };
  assert.deepEqual((await setup([step("USER_INPUT", first), foreign]).observe()).messages, []);
  const f = setup([step("USER_INPUT", first), reply(first), step("USER_INPUT", first), reply(first)]);
  assert.deepEqual((await f.observe()).messages.map(m => m.turnId), ["ag-0", "ag-2"]);
});

test("incomplete or replaced lookbehind pages leave the streaming reply visible without a turn anchor", async () => {
  for (const replacement of [false, true]) {
    const f = setup([step("USER_INPUT", first), ...Array.from({ length: 30 }, () => step("GENERIC", first)), reply(first)]);
    f.state.readPage = (rows, {stepOffset}) => {
      if (stepOffset !== 0) return rows;
      if (!replacement) return rows.slice(0, -1);
      rows[rows.length - 1] = step("GENERIC", second);
      return rows;
    };
    const live = await f.observe();
    assert.equal(live.activeTurnId, first);
    assert.deepEqual(live.messages.map(m => [m.id, m.turnId]), [["ag-31", undefined]]);
  }
});

test("rollback resolves only an exact user selector, protects the first prompt after setup and rechecks file consent", async () => {
  const f = setup(Array.from({ length: 1400 }, () => step("GENERIC", first)));
  f.state.status = "IDLE";
  f.state.steps[3] = step("USER_INPUT", first);
  f.state.steps[91] = step("USER_INPUT", second);
  f.state.steps[92] = reply(second);
  f.state.steps[91].userInput.media = [{ mimeType: "image/png" }];
  f.state.steps[1399] = step("USER_INPUT", "another-execution");
  const { actions } = f;
  for (const selection of [{ turnId: second }, { turnId: "ag-092" }, { turnId: "ag-92" },
    { messageId: "invalid" }, { turnId: "ag-91", messageId: "ag-3" }, { turnId: "ag-1400" }]) {
    const facts = await actions.turnActionFacts(session, selection);
    assert.equal(facts.target, null);
    assert.deepEqual(facts.candidates, []);
    assert.equal(facts.canRollback, false);
  }
  assert.match((await actions.turnActionFacts(session, { turnId: "ag-3" })).rollbackReason, /首条/);
  assert.ok(!f.calls.some(call => call.method === "GetRevertPreview"));
  const selection = { turnId: "ag-91" };
  const facts = await actions.turnActionFacts(session, selection);
  assert.equal(facts.target.turnId, "ag-91");
  assert.equal(facts.latest.turnId, "ag-1399");
  assert.deepEqual(facts.candidates, [facts.target]);
  assert.equal(facts.candidates[0][incompleteTurnInput], true);
  f.state.status = "RUNNING";
  const active = await actions.turnActionFacts(session, selection);
  assert.equal(active.candidates[0].turnId, "ag-91");
  assert.equal(active.canRollback, false);
  f.state.status = "IDLE";
  assert.equal(facts.rollbackTargetStepIndex, 90);
  assert.equal(facts.rollbackPreview.fileChanges[0].path, "work/demo.kt");
  assert.equal((await actions.turnActionFacts(session, { messageId: "ag-91" })).head, facts.head);
  await assert.rejects(actions.rollbackTurn(session, facts.head, selection), { code: "FILE_REVERT_CONFIRM_REQUIRED" });
  await actions.rollbackTurn(session, facts.head, { ...selection, confirmFileRevert: true });
  assert.deepEqual(f.calls.filter(call => call.method === "RevertToCascadeStep"),
    [{ method: "RevertToCascadeStep", cascadeId: session, stepIndex: 90 }]);
});

test("rewriting the selected native input at the same index during preview aborts the write", async () => {
  const f = setup([step("USER_INPUT", first), step("USER_INPUT", second), reply(second)]);
  f.state.status = "IDLE";
  const selection = { turnId: "ag-1", confirmFileRevert: true };
  const facts = await f.actions.turnActionFacts(session, selection);
  f.state.onPreview = () => { f.state.steps[1] = step("USER_INPUT", first, "replacement"); };
  await assert.rejects(f.actions.rollbackTurn(session, facts.head, selection), { code: "TURN_CHANGED" });
  assert.ok(!f.calls.some(call => call.method === "RevertToCascadeStep"));
});

test("mobile SSE emits the native user anchor while status keeps the execution ID", { timeout: 10000 }, async t => {
  const connectionFile = join(await fixtureDirectory("ag-live-anchor-"), "hub.json");
  const steps = [step("USER_INPUT", first), ...Array.from({ length: 18 }, () => step("GENERIC", first)), reply(first)];
  const bridge = await local(async (req, res) => {
    if (req.url.endsWith("/GetAllCascadeTrajectories")) return response(res, 200, { trajectorySummaries: {
      [agId]: { stepCount: steps.length, status: "CASCADE_RUN_STATUS_RUNNING" } } });
    if (req.url.endsWith("/GetCascadeTrajectorySteps")) {
      const parts = [];
      for await (const part of req) parts.push(part);
      const { cascadeId, stepOffset, limit } = JSON.parse(Buffer.concat(parts));
      assert.equal(cascadeId, agId);
      return response(res, 200, { steps: steps.slice(stepOffset, limit ? stepOffset + limit : undefined) });
    }
    response(res, 404, {});
  });
  t.after(bridge.close);
  await writeFile(connectionFile, JSON.stringify({ httpPort: Number(new URL(bridge.url).port), lsVersion: "fixture", csrfToken: "fixture" }));
  const f = await fixture(t, { antigravityAgentApi: { connectionFile, sessions: [agId] } });
  const key = "antigravity:" + agId;
  const page = await f.fetcher(path(key)).then(r => r.json());
  assert.equal(page.session.currentTurnId, first);
  const stream = await subscribe(f.fetcher, path(key, "stream"), page.latestEventId);
  t.after(stream.close);
  const { data } = await stream.next("message");
  assert.deepEqual([data.id, data.turnId], ["ag-19", "ag-0"]);
});
