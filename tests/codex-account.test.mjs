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

test("ISS-323 a fallback that never settles shares one deadline and can be retried after four seconds", { timeout: 2000 }, async () => {
  let time = 0;
  let online = false;
  let accountReads = 0;
  let fallbackCalls = 0;
  let fallbackSignal;
  const never = new Promise(() => {});
  const reader = codexAccount({ async call(method) {
    if (method === "account/read") {
      accountReads++;
      if (!online) throw Error("desktop offline");
      return { account: provider.account };
    }
    return provider.limits;
  } }, { clock: () => time, budgetMs: 40, fallback: (_query, signal) => {
    fallbackCalls++;
    fallbackSignal = signal;
    return never;
  } });

  const first = reader.read();
  assert.equal(reader.read(), first);
  const unavailable = await first;
  assert.equal(unavailable.status, "unavailable");
  assert.equal(fallbackCalls, 1);
  assert.ok(fallbackSignal instanceof AbortSignal && fallbackSignal.aborted);
  online = true;
  time += 3999;
  assert.equal(await reader.read(), unavailable);
  assert.equal(accountReads, 1);
  time++;
  const available = await reader.read();
  assert.equal(available.status, "available");
  time += 29_999;
  assert.equal(await reader.read(), available);
  assert.equal(accountReads, 2);
  time++;
  assert.equal((await reader.read()).status, "available");
  assert.equal(accountReads, 3);
  assert.equal(fallbackCalls, 1);
});

test("ISS-323 a verified account can still use its own unchanged quota when rate limits hang", { timeout: 2000 }, async () => {
  let time = 0;
  let limits = provider.limits;
  const reader = codexAccount({ async call(method) {
    return method === "account/read" ? { account: provider.account } : limits;
  } }, { clock: () => time, budgetMs: 40 });
  const first = await reader.read();
  time += 30_000;
  limits = new Promise(() => {});
  assert.deepEqual(await reader.read(), { ...first, status: "stale" });
});

test("a Codex identity that misses its deadline cannot expose the previous account's quota", { timeout: 2000 }, async () => {
  let time = 0;
  const oldAccount = { account: provider.account };
  const newAccount = { account: { ...provider.account, email: "changed@example.invalid" } };
  const late = Promise.withResolvers();
  let identity = oldAccount;
  let quota = provider.limits;
  const reader = codexAccount({ async call(method) {
    return method === "account/read" ? identity : quota;
  } }, { clock: () => time, key: "fixture", budgetMs: 40 });
  const initial = await reader.read();
  assert.equal(initial.status, "available");
  time += 30_000;
  identity = late.promise;
  const pending = await reader.read();
  assert.equal(pending.status, "unavailable");
  assert.equal(pending.accountEpoch, undefined);
  assert.equal(pending.quotaPools, undefined);

  late.resolve(newAccount);
  time += 4000;
  identity = newAccount;
  quota = {};
  const changed = await reader.read();
  assert.notEqual(changed.accountEpoch, initial.accountEpoch);
  assert.equal(changed.quotaPools, undefined);
});

test("ISS-323 an expired fallback cannot start an account query after the next read succeeds", { timeout: 2000 }, async () => {
  let time = 0;
  const release = Promise.withResolvers();
  let fallbackReads = 0;
  const reader = codexAccount({ async call(method) {
    if (time === 0) throw Error("desktop offline");
    return method === "account/read" ? { account: provider.account } : provider.limits;
  } }, { clock: () => time, budgetMs: 40, async fallback(query) {
    await release.promise;
    return query({ async call() {
      fallbackReads++;
      return { account: null };
    } });
  } });
  assert.equal((await reader.read()).status, "unavailable");
  time += 4000;
  const available = await reader.read();
  assert.equal(available.status, "available");
  release.resolve();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(fallbackReads, 0);
  assert.equal(await reader.read(), available);
});

test("ISS-323 a changed account with a hanging quota read evicts old quota and cannot publish late results", { timeout: 2000 }, async t => {
  const stateDir = await mkdtemp(join(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir(), "quota-deadline-"));
  t.after(() => rm(stateDir, { recursive: true, force: true }));
  const file = join(stateDir, "codex-quota.json");
  let time = 0;
  let account = provider.account;
  let limits = provider.limits;
  const reader = codexAccount({ async call(method) {
    return method === "account/read" ? { account } : limits;
  } }, { stateDir, key: "gateway-fixture", clock: () => time, budgetMs: 80 });
  const initial = await reader.read();
  assert.equal(JSON.parse(await readFile(file, "utf8")).view.accountEpoch, initial.accountEpoch);

  time += 30_000;
  account = { ...account, email: "switched@example.invalid" };
  const late = Promise.withResolvers();
  limits = late.promise;
  const timedOut = await reader.read();
  assert.equal(timedOut.status, "unavailable");
  assert.equal(timedOut.loginState, "signed_in");
  assert.ok(timedOut.accountEpoch);
  assert.notEqual(timedOut.accountEpoch, initial.accountEpoch);
  assert.equal(timedOut.quotaPools, undefined);
  await assert.rejects(readFile(file), { code: "ENOENT" });

  time += 4000;
  limits = { rateLimits: { primary: { windowDurationMins: 300, usedPercent: 55 } } };
  const current = await reader.read();
  assert.equal(current.status, "available");
  assert.equal(current.accountEpoch, timedOut.accountEpoch);
  assert.equal(current.quotaPools[0].windows[0].usedPercent, 55);
  const stored = await readFile(file, "utf8");
  late.resolve(provider.limits);
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(await readFile(file, "utf8"), stored);
  assert.equal(await reader.read(), current);
  account = undefined;
  time += 30_000;
  assert.deepEqual(await reader.read(), { ...current, status: "stale" });
});

test("ISS-323 a verified account change or logout is recorded before a hanging fallback returns", { timeout: 2000 }, async t => {
  for (const source of ["desktop", "fallback"]) {
    for (const loginState of source === "desktop" ? ["signed_in"] : ["signed_in", "signed_out"]) {
      await t.test(source + " " + loginState, async sub => {
        const stateDir = await mkdtemp(join(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir(), "quota-owner-"));
        sub.after(() => rm(stateDir, { recursive: true, force: true }));
        let time = 0;
        const next = loginState === "signed_out" ? null : { ...provider.account, email: "next@example.invalid" };
        let fallbackCalls = 0;
        const never = new Promise(() => {});
        const reader = codexAccount({ async call(method) {
          if (method === "account/read") return { account: time === 0 ? provider.account : source === "desktop" ? next : undefined };
          return time === 0 ? provider.limits : {};
        } }, { stateDir, key: "gateway-fixture", clock: () => time, budgetMs: 350, async fallback(query) {
          fallbackCalls++;
          if (source === "fallback") {
            await query({ call: async method => method === "account/read" ? { account: next } : {} });
          }
          return never;
        } });
        const initial = await reader.read();
        time += 30_000;
        const view = await reader.read();
        assert.equal(view.status, "unavailable");
        assert.equal(view.loginState, loginState);
        assert.notEqual(view.accountEpoch, initial.accountEpoch);
        assert.equal(view.quotaPools, undefined);
        assert.equal(fallbackCalls, 1);
        await assert.rejects(readFile(join(stateDir, "codex-quota.json")), { code: "ENOENT" });
      });
    }
  }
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
