import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { once } from "node:events";
import { mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { codexRpc } from "../../../gateway/adapters/codex/rpc.mjs";
import { desktopControl } from "../../../gateway/adapters/codex/native-control.mjs";
import { createGateway } from "../../../gateway/create-gateway.mjs";
import { publishPack } from "../../../gateway/tools/codex-desktop-control/command-packs.mjs";

const codexExe = process.env.POCKET_NATIVE_CODEX;
const evidence = process.env.AGENT_POCKET_EVIDENCE;
const header = "x-pocket-app-key";

test("ISS-273 confirmed phone /goal reaches the isolated native owner once", {
  skip: !codexExe || !evidence, timeout: 35000,
}, async t => {
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "goal-gateway-"));
  const home = join(root, "home");
  await mkdir(home);
  const controlFile = join(root, "bridge-ready.json");
  const tokenFile = join(root, "bridge.auth");
  const token = randomBytes(32).toString("hex");
  await writeFile(tokenFile, token);

  const firstGoalRequest = Promise.withResolvers();
  const thirdCommandRequest = Promise.withResolvers();
  const ordinaryRequest = Promise.withResolvers();
  const finishOrdinary = Promise.withResolvers();
  t.after(finishOrdinary.resolve);
  let requests = 0;
  const provider = createServer(async (req, res) => {
    if (!req.url.endsWith("/responses")) { res.writeHead(404).end(); return; }
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    if (Buffer.concat(chunks).toString().includes("third-command verified: ledger")) thirdCommandRequest.resolve();
    if (++requests > 1) {
      firstGoalRequest.resolve();
      return;
    }
    ordinaryRequest.resolve();
    await finishOrdinary.promise;
    const message = { id: "ordinary", type: "message", role: "assistant", status: "completed",
      content: [{ type: "output_text", text: "Ordinary QA turn.", annotations: [] }] };
    res.writeHead(200, { "content-type": "text/event-stream" });
    for (const [type, data] of [
      ["response.output_item.added", { output_index: 0, item: { ...message, content: [], status: "in_progress" } }],
      ["response.output_item.done", { output_index: 0, item: message }],
      ["response.completed", { response: { id: "ordinary-response", object: "response", model: "gpt-5.4",
        status: "completed", output: [message], usage: { input_tokens: 8, output_tokens: 2, total_tokens: 10 } } }],
    ]) res.write("event: " + type + "\ndata: " + JSON.stringify({ type, ...data }) + "\n\n");
    res.end();
  }).listen(0, "127.0.0.1");
  await once(provider, "listening");
  t.after(() => { provider.closeAllConnections(); provider.close(); });
  await writeFile(join(home, "config.toml"), [
    'model_provider = "pocket_test"', 'approval_policy = "never"', 'sandbox_mode = "read-only"',
    "[features]", "goals = true", "[model_providers.pocket_test]", 'name = "Goal QA"',
    'base_url = "http://127.0.0.1:' + provider.address().port + '/v1"',
    'wire_api = "responses"', "request_max_retries = 0", "stream_max_retries = 0",
  ].join("\n"));
  const config = {
    appKey: randomBytes(24).toString("hex"), stateDir: join(root, "gateway"), codexHome: home, slashCatalogRefreshMs: 250,
    codexExe, codexServerCwd: root, antigravityBrain: root, lumiDatabase: join(root, "disabled"),
    lumiBaseUrl: "http://127.0.0.1:1", fridgeBaseUrl: "http://127.0.0.1:1",
    codexNativeDesktop: { controlFile, tokenFile, sessions: [] },
  };
  const oldEnv = { ...process.env };
  Object.assign(process.env, { POCKET_PROBE_ROOT: root, POCKET_PROBE_CODEX: codexExe, POCKET_PROBE_MODE: "isolated",
    POCKET_PROBE_TOKEN: token, NO_PROXY: "127.0.0.1,localhost", no_proxy: "127.0.0.1,localhost" });
  t.after(() => {
    for (const key of ["POCKET_PROBE_ROOT", "POCKET_PROBE_CODEX", "POCKET_PROBE_MODE", "POCKET_PROBE_TOKEN", "NO_PROXY", "no_proxy"]) {
      if (oldEnv[key] === undefined) delete process.env[key];
      else process.env[key] = oldEnv[key];
    }
  });
  const ownerConfig = { ...config, codexManagedInstance: true, codexExe: process.execPath,
    codexCliArgs: [join(import.meta.dirname, "../../../gateway/tools/codex-desktop-control/stdio-bridge.mjs")] };
  const owner = codexRpc(ownerConfig);
  t.after(() => owner.close());
  const notes = [];
  owner.subscribe((method, params) => {
    if (method === "turn/started" || method === "thread/goal/updated") {
      notes.push({ method, threadId: params.threadId, turnId: params.turn?.id ?? params.turnId });
    }
  });
  const { thread } = await owner.call("thread/start", { cwd: root, ephemeral: false, excludeTurns: true });
  const id = thread.id;
  const threadId = { threadId: id };
  await owner.call("thread/name/set", { ...threadId, name: "ISS-273 isolated mobile goal QA" });
  const getGoal = () => owner.call("thread/goal/get", threadId);
  const bridge = desktopControl(config.codexNativeDesktop);
  assert.equal((await bridge.status()).goalCommandVersion, 1);
  const startGateway = async () => {
    const gateway = await createGateway(config);
    gateway.server.listen(0, "127.0.0.1");
    await once(gateway.server, "listening");
    return gateway;
  };
  let gateway = await startGateway();
  t.after(() => gateway.close());
  const headers = { [header]: config.appKey, "content-type": "application/json" };
  const url = path => "http://127.0.0.1:" + gateway.server.address().port + path;
  const sessionPath = "/api/agents/sessions/" + encodeURIComponent("codex:" + id);
  const request = (path, body) => fetch(url(sessionPath + path), {
    headers, ...(body && { method: "POST", body: JSON.stringify(body) }),
  });
  const executePath = "/slash-commands/execute";
  const before = await getGoal();
  assert.deepEqual(before, { goal: null });
  const streamCancel = new AbortController();
  t.after(() => streamCancel.abort());
  const stream = await fetch(url(sessionPath + "/stream"), { headers, signal: streamCancel.signal });
  assert.equal(stream.status, 200);
  const streamReader = stream.body.getReader();
  assert.equal((await streamReader.read()).done, false);
  const beforeHotSwap = await bridge.binding();
  const disabled = join(root, "compact-only.mjs");
  await writeFile(disabled, "export const abi=1,goalCommandVersion=0;export const compact=({startCompact})=>startCompact();");
  await publishPack(root, disabled);
  await delay(1100);
  const disabledCatalog = await (await request("/slash-commands")).json();
  assert.equal(disabledCatalog.slashCommands.find(row => row.name === "goal").executionKind, "discovery_only");
  let eventText = "";
  const decoder = new TextDecoder();
  async function waitForCatalog(revision) {
    for (;;) {
      const end = eventText.indexOf("\n\n");
      if (end >= 0) {
        const block = eventText.slice(0, end);
        eventText = eventText.slice(end + 2);
        if (block.includes("event: slashCatalogChanged") && block.includes(revision)) return;
      } else {
        const chunk = await streamReader.read();
        assert.equal(chunk.done, false);
        eventText += decoder.decode(chunk.value, { stream: true });
      }
    }
  }
  await waitForCatalog(disabledCatalog.catalogRevision);
  const installed = await publishPack(root, join(import.meta.dirname, "../../../gateway/tools/codex-desktop-control/command-handlers.mjs"));
  await delay(1100);
  assert.equal((await bridge.status()).commandPackRevision, installed.active);
  assert.deepEqual(await bridge.binding(), beforeHotSwap);
  const liveCatalog = await (await request("/slash-commands")).json();
  assert.notEqual(liveCatalog.catalogRevision, disabledCatalog.catalogRevision);
  await waitForCatalog(liveCatalog.catalogRevision);
  streamCancel.abort();
  const catalogResponse = await request("/slash-commands");
  const catalog = await catalogResponse.json();
  const command = catalog.slashCommands.find(item => item.name === "goal");
  assert.deepEqual(Object.fromEntries(["id", "executionKind", "argsSpec", "requiresArgs", "confirmNeeded"]
    .map(key => [key, command[key]])), {
    id: "session.goal", executionKind: "rpc_action", argsSpec: "text", requiresArgs: true, confirmNeeded: true,
  });
  const cached = await fetch(url(sessionPath + "/slash-commands"), {
    headers: { ...headers, "if-none-match": catalogResponse.headers.get("etag") },
  });
  assert.equal(cached.status, 304);
  assert.deepEqual(await getGoal(), before);

  const input = {
    commandId: command.id, operationId: "isolated-mobile-goal", scopeId: catalog.scopeId,
    expectedEntryRevision: command.entryRevision, args: { text: "  隔离 QA：原生目标。只回复 QA_GOAL_OK。  " },
  };
  const empty = await request(executePath, { ...input, operationId: "isolated-empty-goal", args: { text: " \n " } });
  assert.equal(empty.status, 422);
  assert.equal((await empty.json()).code, "INVALID_COMMAND_ARGS");
  const oversize = await request(executePath, { ...input, operationId: "isolated-long-goal", args: { text: "a".repeat(4001) } });
  assert.equal(oversize.status, 413);
  for (const [method, params] of [
    ["thread/goal/set", { ...threadId, objective: "raw set" }],
    ["thread/goal/clear", threadId],
    ["thread/goal/create", { ...threadId, objective: "a".repeat(4001) }],
    ["thread/goal/create", { ...threadId, objective: "invalid payload", origin: "automatic" }],
    ["thread/goal/create", { ...threadId, objective: "invalid payload", tokenBudget: 10 }],
    ["thread/goal/get", { ...threadId, includeTurns: true }],
  ]) await assert.rejects(bridge.call(method, params), /HTTP 422/);
  await assert.rejects(bridge.call("thread/goal/create", {
    threadId: "01234567-0123-4567-89ab-0123456789ab", objective: "Wrong owner",
  }), { code: "CODEX_GOAL_UNAVAILABLE" });

  const message = await request("/messages", { operationId: "isolated-ordinary-goal-text", mode: "queue",
    text: "/goal is an ordinary chat message here." });
  assert.equal(message.status, 202, await message.text());
  await ordinaryRequest.promise;
  const busy = await request(executePath, { ...input, operationId: "isolated-busy-goal" });
  assert.equal(busy.status, 409);
  assert.equal((await busy.json()).code, "CODEX_GOAL_BUSY");
  assert.deepEqual(await getGoal(), before);
  finishOrdinary.resolve();
  let threadStatus;
  for (let i = 0; i < 50; i++) {
    threadStatus = (await owner.call("thread/read", { ...threadId, includeTurns: false })).thread.status.type;
    if (requests === 1 && threadStatus === "idle") break;
    await delay(50);
  }
  assert.equal(threadStatus, "idle");
  assert.equal(requests, 1);
  assert.deepEqual(await getGoal(), before);

  // The upstream finishes the request, while the caller loses its HTTP response.
  let dropped;
  const proxy = createServer(async (req, res) => {
    try {
      const body = [];
      for await (const chunk of req) body.push(chunk);
      const response = await fetch(url(sessionPath + executePath), {
        method: "POST", headers, body: Buffer.concat(body),
      });
      dropped = { status: response.status, receipt: await response.json() };
    } finally { res.destroy(); }
  }).listen(0, "127.0.0.1");
  await once(proxy, "listening");
  t.after(() => { proxy.closeAllConnections(); proxy.close(); });
  await assert.rejects(fetch("http://127.0.0.1:" + proxy.address().port, {
    method: "POST", headers, body: JSON.stringify(input),
  }));
  assert.equal(dropped?.status, 202, JSON.stringify(dropped));
  assert.equal(dropped.receipt.receiptState, "accepted");
  assert.equal(dropped.receipt.turnId, undefined);
  const after = await getGoal();
  assert.equal(after.goal.threadId, id);
  assert.equal(after.goal.objective, input.args.text.trim());
  assert.equal(after.goal.status, "active");
  await firstGoalRequest.promise;
  const goalTurn = notes.filter(item => item.method === "turn/started" && item.threadId === id).at(-1)?.turnId;
  assert.ok(goalTurn);
  assert.equal(notes.filter(item => item.method === "turn/started" && item.threadId === id).length, 2);
  assert.equal(notes.filter(item => item.method === "thread/goal/updated" && item.threadId === id).length, 1);

  const retry = await request(executePath, input);
  assert.equal(retry.status, 202);
  assert.deepEqual(await retry.json(), dropped.receipt);
  const conflict = await request(executePath, { ...input, args: { text: "Changed input on the same operation" } });
  assert.equal(conflict.status, 409);
  assert.equal((await conflict.json()).code, "OP_CONFLICT");
  const existing = await request(executePath, { ...input, operationId: "isolated-existing-goal", args: { text: "Candidate replacement" } });
  assert.equal(existing.status, 409);
  assert.equal((await existing.json()).code, "CODEX_GOAL_EXISTS");
  assert.deepEqual(await getGoal(), after);

  await gateway.close();
  gateway = await startGateway();
  const reloaded = await request(executePath, input);
  assert.equal(reloaded.status, 202);
  assert.deepEqual(await reloaded.json(), dropped.receipt);
  const receipt = await fetch(url("/api/operations/" + input.operationId), { headers }).then(res => res.json());
  assert.equal(receipt.receiptState, "accepted");
  assert.deepEqual(receipt.result, dropped.receipt);
  assert.deepEqual(await getGoal(), after);
  assert.equal(requests, 2);
  const reconnect = new AbortController();
  const afterReload = await fetch(url(sessionPath + "/stream"), { headers, signal: reconnect.signal });
  try {
    assert.equal(afterReload.status, 200);
    assert.equal((await afterReload.body.getReader().read()).done, false);
  } finally { reconnect.abort(); }
  const afterReplay = await getGoal();
  await owner.call("turn/interrupt", { ...threadId, turnId: goalTurn });
  const paused = await owner.call("thread/goal/set", { ...threadId, origin: "user", status: "paused" });
  assert.equal(paused.goal.objective, after.goal.objective);
  const oldBridge = await bridge.binding();
  await owner.close();
  const reopened = codexRpc(ownerConfig);
  t.after(() => reopened.close());
  const unloaded = await reopened.call("thread/read", { ...threadId, includeTurns: false });
  assert.equal(unloaded.thread.status.type, "notLoaded");
  let newBridge;
  for (let i = 0; i < 50; i++) {
    const binding = await bridge.binding().catch(() => undefined);
    if (binding && binding.pid !== oldBridge.pid) { newBridge = binding; break; }
    await delay(50);
  }
  assert.ok(newBridge);
  const discover = async () => (await (await request("/slash-commands")).json()).slashCommands.find(row => row.id === command.id);
  const unloadedCommand = await discover();
  assert.equal(unloadedCommand.executionKind, "rpc_action");
  const unloadedOverwrite = await request(executePath, {
    ...input, operationId: "isolated-unloaded-existing-goal", expectedEntryRevision: unloadedCommand.entryRevision,
    args: { text: "Should not overwrite paused goal after restart" },
  });
  assert.equal(unloadedOverwrite.status, 409);
  assert.equal((await unloadedOverwrite.json()).code, "CODEX_GOAL_EXISTS");
  const afterBridgeReload = await reopened.call("thread/goal/get", threadId);
  assert.equal(afterBridgeReload.goal.objective, after.goal.objective);
  assert.equal(afterBridgeReload.goal.status, "paused");
  const reopenedCommand = await discover();
  assert.equal(reopenedCommand.executionKind, "rpc_action");
  assert.notEqual(reopenedCommand.entryRevision, command.entryRevision);
  assert.deepEqual(await (await request(executePath, input)).json(), dropped.receipt);
  assert.equal(requests, 2);

  const extra = join(root, "independent-command.json");
  await writeFile(extra, JSON.stringify({ id:"pack.qa-review", name:"qa-review", description:"QA review",
    argsSpec:"text", requiresArgs:true, effect:"message.enqueue", textTemplate:"third-command verified: {input}" }));
  const extension = await publishPack(root,"--add",extra);
  await delay(1100);
  assert.equal((await bridge.status()).commandPackRevision,extension.active);
  const newMenu = await (await request("/slash-commands")).json();
  const extraEntry = newMenu.slashCommands.find(row=>row.id==="pack.qa-review");
  assert.equal(extraEntry?.executionKind,"rpc_action");
  const extraInput = {operationId:"qa-third-command", commandId:extraEntry.id, scopeId:newMenu.scopeId,
    expectedEntryRevision:extraEntry.entryRevision,args:{text:"ledger"}};
  const extraResponse=await request(executePath,extraInput);
  const extraReceipt=await extraResponse.json();
  assert.equal(extraResponse.status,202,JSON.stringify(extraReceipt));
  await thirdCommandRequest.promise;
  assert.deepEqual(await (await request(executePath,extraInput)).json(),extraReceipt);
  await publishPack(root,"--remove",extraEntry.id);
  await delay(1100);
  const removed=await request(executePath,{...extraInput,operationId:"qa-removed-command"});
  assert.equal(removed.status,409);
  assert.equal((await removed.json()).code,"CATALOG_STALE");
  assert.equal((await bridge.binding()).pid,newBridge.pid);
  await writeFile(join(root, "result.json"), JSON.stringify({
    threadId: id, before, after, afterReplay, afterBridgeReload, command, receipt: dropped.receipt,
    catalogRevalidation: cached.status, blank: empty.status, busy: busy.status, conflict: conflict.status, existing: existing.status,
    hotSwap: { from: "discovery_only", to: command.executionKind, sameNativeOwner: true,
      catalogChangedOnOriginalStream: true, installed: installed.active },
    droppedResponse: true, gatewayReloadReplay: reloaded.status, reconnectedSse: afterReload.status,
    extension: {registered:extraEntry.id,nativeSawRenderedText:true, replay:extraReceipt.receiptState,removed:removed.status},
    providerRequests: requests, goalTurn, notifications: notes,
  }, null, 2));
});
