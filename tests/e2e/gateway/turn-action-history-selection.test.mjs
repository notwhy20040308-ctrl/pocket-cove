import assert from "node:assert/strict";
import { test } from "node:test";
import { sessionTurnActions } from "../../../gateway/application/turn-actions.mjs";

const input = (id, turnId, text = id) => ({ id, turnId, text, role: "user" });
const declaration = { retryTurn: true, editAndResend: true, rollbackTurn: true };

function actionsUsing(pages, facts, turnActions = declaration) {
  const reads = [];
  const writes = [];
  const actions = sessionTurnActions({
    id: "fixture", key: "test:fixture",
    platform: { capabilities: { turnActions }, session: {
      async page(_id, cursor) {
        reads.push(cursor);
        const page = pages.get(cursor);
        if (!page) throw Error("history page unavailable");
        return { session: { writable: true }, ...page };
      },
      turnActionFacts: (_id, selection, hint) => facts?.(selection, hint),
      async rollbackTurn(_id, _token, selection) { writes.push(["rollback", selection.messageId]); },
    } },
    peer: { async enqueue(delivery) { writes.push(["sent", delivery.text]); return {}; } },
  });
  const perform = (selection, expectedTurnId, action = "editAndResend") => actions.execute({
    action, operationId: "fixture-turn-selection", expectedTurnId, ...selection,
  }, { checkpoint: () => writes.push(["checkpoint"]) });
  return { actions, reads, writes, perform };
}

test("complete native candidates require one history page on a session longer than 12 pages", async () => {
  const first = input("item-1", "latest", "first text");
  const newest = input("item-2", "latest", "second text");
  const pages = new Map(Array.from({ length: 15 }, (_, i) => [i ? String(i) : null, {
    messages: i ? [input("older-" + i, "turn-" + i)] : [first, newest],
    nextBefore: i < 14 ? String(i + 1) : null,
  }]));
  const f = actionsUsing(pages, selection => ({ head: "latest", latest: newest,
    candidates: [first, newest],
    target: [first, newest].find(m => m.id === selection.messageId),
    canRollback: true, rollbackAnyUserTurn: true, matchNativeTurnIds: true,
  }));

  const ambiguous = await f.actions.read({ turnId: "latest" });
  assert.deepEqual(ambiguous.selection.candidates, [
    { messageId: first.id, turnId: "latest" }, { messageId: newest.id, turnId: "latest" },
  ]);
  assert.deepEqual(f.reads, [null]);
  const selection = { turnId: "latest", messageId: newest.id };
  const chosen = await f.actions.read(selection);
  assert.deepEqual(chosen.input, { messageId: newest.id, text: newest.text });
  assert.equal(chosen.turnActions.retryTurn.available, true);
  await f.perform(selection, chosen.expectedTurnId, "retryTurn");
  assert.deepEqual(f.reads, [null, null, null]);
  assert.deepEqual(f.writes, [["rollback", newest.id], ["checkpoint"], ["sent", newest.text]]);
});

test("a known turn boundary also binds a legacy ID in the newest page without scanning older pages", async () => {
  const native = input("native-item", "latest", "original");
  const exported = input("exported-id", "latest", "original");
  const pages = new Map([[null, { messages: [input("older-id", "older"), exported], nextBefore: "unread" }]]);
  const f = actionsUsing(pages, (_selection, hint) => {
    assert.equal(hint, "latest");
    return { latest: native, target: native, candidates: [native], canRollback: true, matchNativeTurnIds: true };
  });
  const menu = await f.actions.read({ messageId: exported.id });
  assert.deepEqual(menu.input, { messageId: exported.id, text: exported.text });
  assert.equal(menu.turnActions.rollbackTurn.available, true);
  assert.deepEqual(f.reads, [null]);
});

test("authoritative native membership can resolve a message whose export has no turn ID", async () => {
  const native = input("ag-1224", "execution-id", "fixture");
  const exported = input(native.id, undefined, "fixture");
  const f = actionsUsing(new Map([[null, { messages: [exported], nextBefore: null }]]), () => ({
    latest: native, target: native, candidates: [native], canRollback: true, rollbackAnyUserTurn: true,
  }));
  const selected = await f.actions.read({ messageId: native.id, turnId: "execution-id" });
  assert.equal(selected.input.messageId, native.id);
  assert.equal(selected.turnActions.rollbackTurn.available, true);
  const wrong = await f.actions.read({ messageId: native.id, turnId: "another-execution" });
  assert.equal(wrong.input, undefined);
  assert.equal(wrong.turnActions.rollbackTurn.available, false);
});

test("history-only selection detects split groups and withholds a guess across a missing page", async () => {
  const recent = input("recent", "shared", "identical");
  const earlier = input("earlier", "shared", "identical");
  const pages = new Map([
    [null, { messages: [recent], nextBefore: "older" }],
    ["older", { messages: [earlier], nextBefore: null }],
  ]);
  const f = actionsUsing(pages, selection => ({
    latest: recent, target: selection.messageId === earlier.id ? earlier : recent,
    canRollback: true, rollbackAnyUserTurn: true,
  }));
  const menu = await f.actions.read({ turnId: "shared" });
  assert.deepEqual(menu.selection.candidates, [
    { messageId: "earlier", turnId: "shared" }, { messageId: "recent", turnId: "shared" },
  ]);
  const editable = await f.actions.read({ turnId: "shared", messageId: "earlier" });
  assert.equal(editable.input.messageId, "earlier");
  assert.equal(editable.turnActions.retryTurn.available, false);
  assert.equal(editable.turnActions.rollbackTurn.available, true);
  assert.deepEqual(f.reads, [null, "older", null, "older"]);

  pages.delete("older");
  const partial = await f.actions.read({ turnId: "shared" });
  assert.equal(partial.input, undefined);
  assert.equal(partial.turnActions.rollbackTurn.available, false);
  await assert.rejects(f.perform({ turnId: "shared", text: "edit" }, partial.expectedTurnId),
    { code: "TURN_CHANGED" });
  assert.deepEqual(f.writes, []);
  pages.set("older", { messages: [recent], nextBefore: "older" });
  assert.equal((await f.actions.read({ turnId: "shared" })).input, undefined);
});

test("undeclared turn actions return their capability envelope without touching history", async () => {
  const f = actionsUsing(new Map(), undefined, {});
  const menu = await f.actions.read({ turnId: "other" });
  assert.equal(menu.selection, undefined);
  assert.ok(Object.values(menu.turnActions).every(c => !c.supported && !c.available));
  await assert.rejects(f.perform({ turnId: "other" }, null, "rollbackTurn"), {
    code: "TURN_ACTION_UNSUPPORTED",
  });
  assert.deepEqual(f.reads, []);
  assert.deepEqual(f.writes, []);
});
