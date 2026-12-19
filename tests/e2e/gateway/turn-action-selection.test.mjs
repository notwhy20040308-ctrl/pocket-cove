import assert from "node:assert/strict";
import { mkdir, readFile, unlink, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import zlib from "node:zlib";
import { test } from "node:test";
import { at, fixture, id, jsonl, path, row } from "./fixture.mjs";

const actionPath = path("codex:" + id, "turn-actions");
const actionNames = ["retryTurn", "editAndResend", "rollbackTurn"];
const nativeUser = (id, text) => ({ type: "userMessage", id, content: [{ type: "text", text }] });
const turn = (id, ...items) => ({ id, items, status: "completed" });

test("HTTP selects inputs from an eight-input turn, refuses blind retry and rolls back then sends the edit once", async t => {
  const f = await fixture(t, { codexManagedInstance: true });
  const historyFile = f.queue + ".history.json";
  const thread = { historyMode: "paginated" };
  const turns = [
    turn("head", nativeUser("input-a", "same text"), nativeUser("input-b", "same text"),
      nativeUser("input-c", "specific steer"), nativeUser("input-d", "C:/private/accounts/sample.txt"),
      nativeUser("input-e", "API_KEY=private-credential"), nativeUser("input-f", "f".repeat(12001)),
      { type: "userMessage", id: "input-g", content: [{ type: "image", url: "file:///private.png" }] },
      nativeUser("input-h", "last steer")),
    turn("previous", nativeUser("previous-input", "an earlier input")),
  ];
  const before = JSON.stringify({ thread, turns });
  await writeFile(historyFile, before);
  const exported = [["specific steer", "alias-c", "head"], ["same text", "alias-repeat", "head"],
    ["different export", "alias-unknown", "head"], ["earlier", "alias-previous", "previous"]].map(([text, alias, group], i) => {
    const record = row("user", text, alias, i);
    record.payload.internal_chat_message_metadata_passthrough = { turn_id: group };
    return record;
  });
  await writeFile(f.codexLog, jsonl(exported));
  const read = async (query = "") => {
    const res = await f.fetcher(actionPath + query);
    assert.equal(res.status, 200);
    assert.equal(res.headers.get("cache-control"), "no-store");
    return res.json();
  };
  const selectedTurn = await read("?turnId=head");
  assert.equal(selectedTurn.selection, undefined);
  assert.deepEqual(selectedTurn.input, { messageId: "input-a", text: "same text" });
  assert.equal(selectedTurn.rollbackPreview.userInputCount, 8);
  assert.equal(selectedTurn.turnActions.rollbackTurn.available, true);
  assert.equal(selectedTurn.turnActions.editAndResend.mode, "revertAndResend");
  assert.equal(selectedTurn.turnActions.editAndResend.available, true);
  assert.deepEqual(selectedTurn.turnInputs.map(m => [m.index, m.messageId, m.plain]),
    [..."abcdefgh"].map((letter, i) => [i + 1, "input-" + letter, !["f","g"].includes(letter)]));
  assert.doesNotMatch(JSON.stringify(selectedTurn.turnInputs), /private|accounts|credential/);
  assert.equal(selectedTurn.turnInputs[5].text.length, 12000);
  assert.equal(selectedTurn.turnInputs[6].text, "");
  const withImage = await read("?turnId=head&messageId=input-g");
  assert.equal(withImage.input.text, "");
  assert.equal(withImage.turnActions.editAndResend.available, true);
  assert.equal(withImage.turnActions.editAndResend.mode, "revertAndResend");
  const defaults = await read();
  assert.equal(defaults.turnActions.retryTurn.available, false);
  assert.equal(defaults.turnActions.rollbackTurn.available, true);
  assert.equal(defaults.selection, undefined);
  for (const query of ["?messageId=alias-c", "?messageId=alias-c&turnId=head"]) {
    const menu = await read(query);
    assert.deepEqual(menu.input, { messageId: "alias-c", text: "specific steer" });
    assert.equal(menu.turnInputs[2].messageId, "alias-c");
    assert.equal(menu.turnActions.editAndResend.available, true);
  }
  for (const alias of ["alias-repeat", "alias-unknown"]) {
    assert.deepEqual((await read("?messageId=" + alias)).input, selectedTurn.input);
  }

  const post = (options, operationId) => f.fetcher(actionPath, { method: "POST",
    body: JSON.stringify({ expectedTurnId: selectedTurn.expectedTurnId, operationId, ...options }) });
  for (const [i, selection] of [{}, { turnId: "head" }, { messageId: "input-h" }].entries()) {
    const res = await post({ action: "retryTurn", ...selection }, "retry-multiple-" + i);
    assert.equal(res.status, 409);
    assert.equal((await res.json()).error, "TURN_ACTION_UNAVAILABLE");
  }
  for (const [turnId, messageId] of [["previous", "input-a"], ["missing", "input-b"], ["head", "missing"], ["head", "alias-previous"]]) {
    const snapshot = await read("?" + new URLSearchParams({ turnId, messageId }));
    assert.equal(snapshot.input, undefined);
    for (const name of actionNames) assert.equal(snapshot.turnActions[name].available, false);
    const res = await post({ action: "rollbackTurn", turnId, messageId }, "mismatch-" + turnId + "-" + messageId);
    assert.equal(res.status, 409);
    assert.equal((await res.json()).error, "TURN_CHANGED");
  }
  assert.equal((await f.fetcher(actionPath + "?turnId=head&turnId=previous")).status, 422);
  assert.equal((await f.fetcher(actionPath + "?messageId=%00")).status, 422);
  assert.equal(await readFile(historyFile, "utf8"), before);
  await assert.rejects(readFile(f.queue), { code: "ENOENT" });

  const earlier = await read("?messageId=input-a");
  assert.deepEqual(earlier.input, { messageId: "input-a", text: "same text" });
  assert.equal(earlier.turnActions.retryTurn.available, false);
  assert.equal(earlier.turnActions.editAndResend.mode, "revertAndResend");
  const latest = await read("?turnId=head&messageId=input-h");
  assert.deepEqual(latest.input, { messageId: "input-h", text: "last steer" });
  assert.equal(latest.turnActions.retryTurn.reason, "多输入轮次请使用「编辑重发」");
  const edit = { action: "editAndResend", turnId: "head", text: "edited a", revert: true };
  const applied = await post(edit, "explicit-edit-a");
  assert.equal(applied.status, 200);
  const receipt = await applied.json();
  assert.equal(receipt.removedTurnId, "head");
  assert.equal(receipt.rolledBack, true);
  const replay = await post(edit, "explicit-edit-a");
  assert.equal(replay.status, 200);
  assert.equal((await replay.json()).replayed, true);
  assert.deepEqual(JSON.parse(await readFile(historyFile, "utf8")).turns, turns.slice(1));
  const sends = (await readFile(f.queue, "utf8")).trim().split("\n").map(line => JSON.parse(line).text);
  assert.equal(sends.length, 1);
  assert.ok(sends[0].endsWith("edited a"));
  const single = await read();
  assert.equal(single.expectedTurnId, "previous");
  assert.equal(single.rollbackPreview.userInputCount, 1);
  assert.equal(single.turnActions.retryTurn.available, true);
});

test("turn-only rollback of multiple inputs checks the queue and removes the full native turn once", async t => {
  const f = await fixture(t, { codexManagedInstance: true });
  const historyFile = f.queue + ".history.json";
  const history = { thread: { historyMode: "paginated" }, turns: [
    turn("head", nativeUser("first", "one"), nativeUser("second", "two")), turn("keep", nativeUser("old", "old")),
  ] };
  await writeFile(historyFile, JSON.stringify({ ...history, nativeQueue: [{ id: "waiting" }] }));
  const post = operationId => f.fetcher(actionPath, { method: "POST", body: JSON.stringify({
    action: "rollbackTurn", turnId: "head", expectedTurnId: "head", operationId,
  }) });
  assert.equal((await post("queue-blocks-revert")).status, 409);
  assert.equal(JSON.parse(await readFile(historyFile, "utf8")).turns.length, 2);
  await writeFile(historyFile, JSON.stringify(history));
  const replies = await Promise.all([post("revert-whole"), post("revert-whole")]);
  assert.deepEqual(replies.map(response => response.status), [200,200]);
  const results = await Promise.all(replies.map(response => response.json()));
  assert.ok(results.every(r => r.rolledBack && r.removedTurnId === "head"));
  assert.equal(results.filter(r => r.replayed).length, 1);
  assert.deepEqual(JSON.parse(await readFile(historyFile, "utf8")).turns, history.turns.slice(1));
  await assert.rejects(readFile(f.queue), { code: "ENOENT" });
});

test("Codex resolves a native turn across pages and accepts a provable single rollout alias", async t => {
  const f = await fixture(t, { codexManagedInstance: true });
  const older = turn("deep", nativeUser("native-deep", "aliased input"));
  const turns = Array.from({ length: 64 }, (_, i) => turn("turn-" + i, nativeUser("user-" + i, "fixture")));
  turns.push(older);
  await writeFile(f.queue + ".history.json", JSON.stringify({ thread: { historyMode: "paginated" }, turns }));
  const exported = row("user", "aliased input", "export-deep", 1);
  exported.payload.internal_chat_message_metadata_passthrough = { turn_id: "deep" };
  await writeFile(f.codexLog, jsonl([
    { type: "event_msg", timestamp: at(0), payload: { type: "task_started", turn_id: "deep" } },
    exported,
    { type: "event_msg", timestamp: at(2), payload: { type: "task_complete", turn_id: "deep" } },
  ]));
  for (const [query, messageId] of [["?turnId=deep", "native-deep"], ["?messageId=export-deep", "export-deep"]]) {
    const response = await f.fetcher(actionPath + query);
    assert.equal(response.status, 200);
    const result = await response.json();
    assert.deepEqual(result.input, { messageId, text: "aliased input" });
    assert.equal(result.turnActions.rollbackTurn.available, true);
  }
});

test("turnId reads an attachment input and retains the plain-input write policy", async t => {
  const f = await fixture(t, { codexManagedInstance: true });
  const image = { type: "image", url: "https://example.invalid/fixture" };
  await writeFile(f.queue + ".history.json", JSON.stringify({ thread: { historyMode: "paginated" }, turns: [
    turn("with-caption", { type: "userMessage", id: "image-caption", content: [
      { type: "text", text: "caption C:/private/accounts/sample.txt" }, image,
    ] }),
    turn("without-caption", { type: "userMessage", id: "image-only", content: [image] }),
  ] }));
  const caption = await (await f.fetcher(actionPath + "?turnId=with-caption")).json();
  assert.equal(caption.input.messageId, "image-caption");
  assert.match(caption.input.text, /^caption /);
  assert.doesNotMatch(caption.input.text, /private|accounts/);
  assert.equal(caption.turnActions.editAndResend.available, false);
  assert.equal(caption.turnActions.retryTurn.available, false);
  assert.equal(caption.turnActions.rollbackTurn.available, true);
  const noCaption = await (await f.fetcher(actionPath + "?turnId=without-caption")).json();
  assert.deepEqual(noCaption.input, { messageId: "image-only", text: "" });
  for (const query of ["", "?messageId=image-caption"]) {
    const snapshot = await (await f.fetcher(actionPath + query)).json();
    assert.equal(snapshot.input, undefined);
  }
  const rejected = await f.fetcher(actionPath, { method: "POST", body: JSON.stringify({
    action: "editAndResend", operationId: "edit-attachment", text: "changed", turnId: "with-caption",
    expectedTurnId: caption.expectedTurnId,
  }) });
  assert.equal(rejected.status, 409);
  await assert.rejects(readFile(f.queue), { code: "ENOENT" });
});

test("an interrupted or failed idle Codex turn supports native revertAndResend and still enforces queue/active guards", async t => {
  const f = await fixture(t, { codexManagedInstance: true });
  const historyFile = f.queue + ".history.json";
  const selected = { turnId: "head", messageId: "input" };
  const makeHistory = (status) => ({
    thread: { historyMode: "paginated" },
    turns: [
      { ...turn("head", nativeUser("input", "original typed text")), status },
      turn("previous", nativeUser("older-input", "an earlier turn")),
    ],
  });
  const history = makeHistory("interrupted");
  const baseline = JSON.stringify(history);
  await writeFile(historyFile, baseline);
  const read = async (selection = selected) => {
    const res = await f.fetcher(actionPath + "?" + new URLSearchParams(selection));
    assert.equal(res.status, 200);
    return res.json();
  };
  const menu = await read();
  const post = (operationId, overrides = {}) => f.fetcher(actionPath, { method: "POST", body: JSON.stringify({
    action: "editAndResend", ...selected, expectedTurnId: menu.expectedTurnId,
    text: "corrected typed text", revert: true, operationId, ...overrides,
  }) });
  assert.deepEqual(menu.input, { messageId: "input", text: "original typed text" });
  assert.deepEqual(menu.turnActions.editAndResend, { supported: true, available: true, reason: null, mode: "revertAndResend" });
  assert.equal(menu.turnActions.rollbackTurn.available, true);
  assert.equal(menu.turnActions.retryTurn.available, true);
  assert.equal(menu.turnActions.retryTurn.mode, "revertAndResend");
  const earlierMenu = await read({ messageId: "older-input" });
  assert.equal(earlierMenu.turnActions.editAndResend.available, true);
  assert.equal(earlierMenu.turnActions.editAndResend.mode, "revertAndResend");

  // Failed terminal head also supports native revertAndResend.
  await writeFile(historyFile, JSON.stringify(makeHistory("failed")));
  const failedMenu = await read();
  assert.equal(failedMenu.turnActions.editAndResend.available, true);
  assert.equal(failedMenu.turnActions.editAndResend.mode, "revertAndResend");
  assert.equal(failedMenu.turnActions.rollbackTurn.available, true);

  // Native queue and active inProgress turns still block writes.
  await writeFile(historyFile, JSON.stringify({ ...history, nativeQueue: [{ id: "waiting" }] }));
  assert.equal((await read()).turnActions.editAndResend.available, false);
  assert.equal((await post("queue-race")).status, 409);
  await assert.rejects(readFile(f.queue), { code: "ENOENT" });

  const newerTurn = { ...turn("new-head", nativeUser("new-input", "another turn")), status: "inProgress" };
  await writeFile(historyFile, JSON.stringify({ ...history, turns: [newerTurn, ...history.turns] }));
  assert.equal((await read()).turnActions.editAndResend.available, false);
  assert.equal((await post("new-head-race")).status, 409);
  await assert.rejects(readFile(f.queue), { code: "ENOENT" });

  // Explicit revert:false still appends without rewriting history if user opts out.
  await writeFile(historyFile, baseline);
  const appended = await post("explicit-append-optout", { revert: false });
  assert.equal(appended.status, 200);
  const appendedResult = await appended.json();
  assert.equal(appendedResult.rolledBack, undefined);
  assert.equal(await readFile(historyFile, "utf8"), baseline);

  // Default revert:true reverts the interrupted turn in place and sends the edited prompt once.
  const applied = await post("revert-interrupted-once");
  assert.equal(applied.status, 200);
  const result = await applied.json();
  assert.equal(result.rolledBack, true);
  assert.equal(result.removedTurnId, "head");
  const replay = await post("revert-interrupted-once");
  assert.equal(replay.status, 200);
  assert.equal((await replay.json()).replayed, true);
  assert.deepEqual(JSON.parse(await readFile(historyFile, "utf8")).turns, history.turns.slice(1));
  const sends = (await readFile(f.queue, "utf8")).trim().split("\n").map(line => JSON.parse(line).text);
  assert.equal(sends.length, 2);
  assert.ok(sends[1].endsWith("corrected typed text"));
});

test("mobile reroll replaces only the chosen turn and reloads history across compressed native segments", async t => {
  const f = await fixture(t, { codexManagedInstance: true });
  const thread = "01a22499-f800-7000-8000-000000000101";
  const previousSegment = "01a22ee6-b000-7000-8000-000000000102";
  const currentSegment = "01a23933-6800-7000-8000-000000000103";
  const codexHome = join(f.root, "codex");
  const rollout = (date, stamp, suffix) =>
    join(codexHome, "sessions", ...date.split("-"), "rollout-" + date + "T" + stamp + "-" + thread + suffix + ".jsonl");
  const root = rollout("2026-11-29", "03-48-56", "");
  const previous = rollout("2026-12-01", "22-23-58", "_" + previousSegment);
  const current = rollout("2026-12-03", "23-22-26", "_" + currentSegment);
  await Promise.all([root,previous,current].map(p => mkdir(dirname(p),{recursive:true})));
  const meta = (ordinal, parent, prefix) => jsonl([{
    timestamp:at(ordinal), ordinal, type:"session_meta", payload:{
      id:thread, history_mode:"paginated",
      ...(parent && { history_base:{thread_id:parent,end_ordinal_exclusive:ordinal,end_byte_offset:Buffer.byteLength(prefix)} }),
    },
  }]);
  function message(ordinal, role, name, turnId, text = name) {
    const record = row(role,text,name,ordinal);
    record.payload.internal_chat_message_metadata_passthrough = { turn_id:turnId };
    return jsonl([{ timestamp:record.timestamp, ordinal, type:record.type, payload:record.payload }]);
  }
  const first = meta(0) + message(1,"user","old-user","first") + message(2,"assistant","old-reply","first");
  const retained = meta(3,thread,first) + message(4,"user","keep-user","keep") + message(5,"assistant","keep-reply","keep");
  const before = retained + message(6,"user","replace-user","replace","retry this input") +
    message(7,"assistant","replaced-reply","replace");
  await writeFile(root, first);
  await writeFile(previous, before);
  const db = new DatabaseSync(join(codexHome,"state_5.sqlite"));
  t.after(() => db.close());
  db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?)").run(thread,"Reroll QA",previous,0,0,"",0);
  await writeFile(f.queue + ".history.json",JSON.stringify({
    thread:{historyMode:"paginated"}, turns:[
      turn("replace",nativeUser("replace-user","retry this input")),
      turn("keep",nativeUser("keep-user","keep-user")),
      turn("first",nativeUser("old-user","old-user")),
    ],
  }));

  const mobile = action => path("codex:"+thread,action).replace("/api/","/m/v1/json/");
  const ids = page => page.messages.map(m => m.id);
  const read = async (route) => {
    const result = await f.fetcher(route);
    assert.equal(result.status,200);
    return result.json();
  };
  const original = await read(mobile("messages")+"?limit=20");
  assert.deepEqual(ids(original),["old-user","old-reply","keep-user","keep-reply","replace-user","replaced-reply"]);
  const actions = mobile("turn-actions");
  const anchor = { turnId:"replace", messageId:"replace-user" };
  const menu = await read(actions+"?"+new URLSearchParams(anchor));
  assert.equal(menu.turnActions.retryTurn.mode,"revertAndResend");
  const request = { ...anchor, action:"retryTurn", expectedTurnId:menu.expectedTurnId, operationId:"mobile-reroll-one", revert:true };
  const post = () => f.fetcher(actions,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(request)});
  const accepted = await post();
  const receipt = await accepted.json();
  assert.equal(accepted.status,200, JSON.stringify(receipt));
  assert.equal(receipt.removedTurnId,"replace");

  // Native publishes a continuation and compresses the canonical ancestor.
  if (typeof zlib.zstdCompressSync === "function") {
    await writeFile(root + ".zst", zlib.zstdCompressSync(Buffer.from(first)));
    await unlink(root);
  }
  await writeFile(current,meta(6,previousSegment,retained) +
    message(7,"user","retry-user","retry","retry this input") + message(8,"assistant","retry-reply","retry"));
  db.prepare("UPDATE threads SET rollout_path=? WHERE id=?").run(current,thread);

  const replay = await post();
  assert.equal(replay.status,200);
  assert.equal((await replay.json()).replayed,true);
  assert.equal((await readFile(f.queue,"utf8")).trim().split("\n").length,1);
  const newest = await read(mobile("messages")+"?limit=3");
  assert.deepEqual(ids(newest),["keep-reply","retry-user","retry-reply"]);
  const older = await read(mobile("messages")+"?"+new URLSearchParams({limit:3,before:newest.nextBefore}));
  assert.deepEqual(ids(older),["old-user","old-reply","keep-user"]);
  assert.equal(older.nextBefore,null);
  const stale = await f.fetcher(mobile("messages")+"?"+new URLSearchParams({before:original.latestEventId}));
  assert.equal(stale.status,410);
});
