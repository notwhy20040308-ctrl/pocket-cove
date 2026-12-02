import assert from "node:assert/strict";
import { test } from "node:test";
import { mkdir, mkdtemp, readFile, readdir, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { codexAccountProbe } from "../gateway/adapters/codex/account-probe.mjs";
import { codexAccount } from "../gateway/adapters/codex/account.mjs";
import { tmpdir } from "node:os";

test("preserves the time of the last usable quota across both RPC failures and empty replies", async () => {
  let time = Date.parse("2026-11-24T00:00:00Z");
  let account = { type: "chatgpt", email: "first@example.invalid", planType: "pro" };
  let readFails = false;
  let quotas = { rateLimitsByLimitId: { codex: null }, rateLimits: { limitId: "codex",
    primary: { windowDurationMins: 300, usedPercent: 0, resetsAt: 1795478400 } } };
  const rpc = { async call(method) {
    if (method === "account/read") {
      if (readFails) throw Error("account transport offline");
      return { account };
    }
    if (quotas instanceof Error) throw quotas;
    return quotas;
  } };
  const reader = codexAccount(rpc, { clock: () => time, key: "test-gateway" });
  async function refresh() { time += 31000; return reader.read(); }

  const first = await reader.read();
  assert.equal(first.status, "available");
  assert.equal(first.quotaPools[0].windows[0].usedPercent, 0);
  assert(!JSON.stringify(first).includes(account.email));
  for (const failure of [new Error("rate limit timeout"), {}]) {
    quotas = failure;
    const saved = await refresh();
    assert.deepEqual(saved, { ...first, status: "stale" });
  }
  readFails = true;
  assert.deepEqual(await refresh(), { ...first, status: "stale" });
  readFails = false;
  quotas = { rateLimits: { primary: { windowDurationMins: 10080, usedPercent: 100 } } };
  const restored = await refresh();
  assert.equal(restored.status, "available");
  assert.equal(restored.quotaPools[0].windows[0].usedPercent, 100);
  assert.notEqual(restored.observedAt, first.observedAt);
  time += 86_400_000;
  quotas = {};
  assert.equal((await reader.read()).status, "unavailable");

  account = { ...account, email: "second@example.invalid" };
  const changed = await refresh();
  assert.equal(changed.status, "unavailable");
  assert.notEqual(changed.accountEpoch, first.accountEpoch);
  assert.equal(changed.quotaPools, undefined);
  account = null;
  const signedOut = await refresh();
  assert.equal(signedOut.loginState, "signed_out");
  assert.equal(signedOut.quotaPools, undefined);
});

const provider = {
  account: { type: "chatgpt", email: "fixture@example.invalid", planType: "pro" },
  limits: { rateLimits: { limitId: "codex", primary: { windowDurationMins: 300, usedPercent: 0 },
    secondary: { windowDurationMins: 10080, usedPercent: 22 } } },
};

test("Codex desktop account read wins, including a verified logout", async () => {
  const calls = [];
  let time = 0;
  let account = provider.account;
  const reader = codexAccount({ async call(method) {
    calls.push(method);
    return method === "account/read" ? { account } : provider.limits;
  } }, { clock: () => time, fallback: () => assert.fail("fell back from an authoritative desktop response") });
  assert.equal((await reader.read()).status, "available");
  assert.deepEqual(calls, ["account/read", "account/rateLimits/read"]);
  time += 31_000;
  account = null;
  const result = await reader.read();
  assert.deepEqual(calls, ["account/read", "account/rateLimits/read", "account/read"]);
  assert.equal(result.loginState, "signed_out");
  assert.equal(result.quotaPools, undefined);
});

test("an unavailable desktop reads quota through only the isolated account protocol", async t => {
  const evidence = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(evidence, { recursive: true });
  const root = await mkdtemp(join(evidence, "quota-probe-"));
  t.after(() => rm(root, { recursive: true, force: true }));
  const codexHome = join(root, "desktop");
  const stateDir = join(root, "runtime");
  await Promise.all([mkdir(codexHome), mkdir(stateDir)]);
  const authFile = join(codexHome, "auth.json");
  const auth = { tokens: { access_token: "short-fixture-access", refresh_token: "never-forward-this",
    id_token: "never-forward-this-id", account_id: "test-account" } };
  await writeFile(authFile, JSON.stringify(auth));
  const fixture = join(root, "native-account.mjs");
  const trace = join(root, "calls.jsonl");
  await writeFile(fixture, `
    import assert from "node:assert/strict";
    import { appendFileSync, existsSync } from "node:fs";
    import { join } from "node:path";
    import { createInterface } from "node:readline";
    const [trace, desktop] = process.argv.slice(2);
    const home = process.env.CODEX_HOME;
    assert.notEqual(home, desktop);
    assert.equal(process.cwd().toLowerCase(), home.toLowerCase());
    assert.equal(existsSync(join(home, "auth.json")), false);
    assert(process.argv.includes('cli_auth_credentials_store="ephemeral"'));
    const result = ${JSON.stringify(provider)};
    for await (const line of createInterface({ input: process.stdin })) {
      const { method, id, params } = JSON.parse(line);
      appendFileSync(trace, JSON.stringify({ method, home })+"\\n");
      let reply;
      switch (method) {
        case "initialize": reply = {}; break;
        case "initialized": continue;
        case "account/login/start":
          assert.deepEqual(params, { type: "chatgptAuthTokens", accessToken: "short-fixture-access", chatgptAccountId: "test-account" });
          reply = {}; break;
        case "account/read":
          assert.deepEqual(params, { refreshToken: false });
          reply = { account: result.account }; break;
        case "account/rateLimits/read": reply = result.limits; break;
        default: assert.fail(method);
      }
      console.log(JSON.stringify({ id, result: reply }));
    }
  `);
  const offline = { async call() { throw Error("bridge offline"); } };
  const fallback = codexAccountProbe({ codexHome, stateDir, codexExe: process.execPath,
    codexCliArgs: [fixture, trace, codexHome] });
  let time = 0;
  const reader = codexAccount(offline, { clock: () => time, fallback });
  const actual = await reader.read();
  assert.equal(actual.status, "available");
  assert.deepEqual(actual.quotaPools[0].windows.map(window => [window.durationSeconds, window.usedPercent]),
    [[18_000, 0], [604_800, 22]]);
  const calls = (await readFile(trace, "utf8")).trim().split("\n").map(JSON.parse);
  assert.deepEqual(calls.map(entry => entry.method),
    ["initialize", "initialized", "account/login/start", "account/read", "account/rateLimits/read"]);
  assert.deepEqual(await readdir(stateDir), []);
  assert.equal(await readFile(authFile, "utf8"), JSON.stringify(auth));

  await rm(authFile);
  time += 31_000;
  const signedOut = await reader.read();
  assert.equal(signedOut.loginState, "signed_out");
  assert.equal(signedOut.quotaPools, undefined);
  assert.equal((await readFile(trace, "utf8")).trim().split("\n").length, calls.length);
});

test("a readable desktop account does not inherit a different account's fallback quota", async () => {
  const reader = codexAccount({ async call(method) {
    if (method === "account/read") return { account: provider.account };
    throw Error("desktop rate limits offline");
  } }, { fallback: query => query({ async call(method) {
    return method === "account/read" ? { account: { ...provider.account, email: "other@example.invalid" } } : provider.limits;
  } }) });
  const result = await reader.read();
  assert.equal(result.status, "unavailable");
  assert.equal(result.quotaPools, undefined);
});

test("ISS-065 restart restores quota until the 24h boundary and forgets changed or signed-out accounts", async t => {
  const stateDir = await mkdtemp(join(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir(), "codex-quota-"));
  t.after(() => rm(stateDir, { recursive: true, force: true }));
  let time = 0;
  let account = provider.account;
  let limits = provider.limits;
  const restart = () => codexAccount({ async call(method) {
    if (account === undefined) throw Error("desktop offline");
    return method === "account/read" ? { account } : limits;
  } }, { stateDir, key: "gateway-fixture", clock: () => time });
  const first = await restart().read();
  assert.equal(first.status, "available");
  limits = {};
  const expected = { ...first, status: "stale" };
  assert.deepEqual(await restart().read(), expected);
  account = undefined;
  time = 86_400_000 - 1;
  const reader = restart();
  assert.deepEqual(await reader.read(), expected);
  time++;
  assert.equal((await reader.read()).status, "unavailable");
  time = 1000;
  for (const changed of [null, { ...provider.account, email: "another@example.invalid" }]) {
    account = provider.account;
    limits = provider.limits;
    assert.equal((await restart().read()).status, "available");
    limits = {};
    account = changed;
    assert.equal((await restart().read()).quotaPools, undefined);
    account = undefined;
    assert.equal((await restart().read()).quotaPools, undefined);
  }
});
