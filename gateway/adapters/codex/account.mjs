import { createHmac, randomUUID } from "node:crypto";
import { mkdir, readFile, rename, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";

const freshQuotaGraceMs = 200;
const percent = (value) => Number.isFinite(value) && value >= 0 && value <= 100;
const seconds = (value) => Number.isSafeInteger(value) && value > 0;
const identityOf = account => account?.type === "chatgpt" && typeof account.email === "string" ? account.email.trim() : "";
const knownAccount = account => account === null || Boolean(account?.type);

function windowView(window) {
  if (!percent(window?.usedPercent) || !seconds(window.windowDurationMins)) return;
  return {
    durationSeconds: window.windowDurationMins * 60,
    usedPercent: window.usedPercent,
    ...(seconds(window.resetsAt) ? { resetsAt: window.resetsAt } : {}),
  };
}

function quotaPools(result) {
  const pools = new Map();
  const add = (id, pool) => {
    const windows = [windowView(pool?.primary), windowView(pool?.secondary)].filter(Boolean);
    if (!windows.length || pools.has(id)) return;
    pools.set(id, { id, windows,
      ...(pool.limitName ? { name: pool.limitName } : {}),
      ...(pool.normalModelSlug ? { modelIds: [pool.normalModelSlug] } : {}) });
  };
  for (const [id, pool] of Object.entries(result?.rateLimitsByLimitId ?? {})) add(id, pool);
  if (result?.rateLimits) add(result.rateLimits.limitId ?? "codex", result.rateLimits);
  return [...pools.values()];
}

export function codexAccount(rpc, { clock = Date.now, key, stateDir, fallback, budgetMs = 10_000 } = {}) {
  const source = "codex.app-server";
  const base = { accountRef: "codex:local", platform: "codex", source };
  let snapshot, expires = 0, inFlight;
  const ttl = 24 * 60 * 60 * 1000;
  const file = stateDir && key ? join(stateDir, "codex-quota.json") : undefined;
  let lastGood, owner, loaded = false;
  let diskWrite = Promise.resolve();
  const now = () => new Date(clock()).toISOString();
  const usable = view => {
    const age = clock() - Date.parse(view?.observedAt);
    return age >= 0 && age < ttl;
  };
  const stale = fallback => usable(lastGood) ? { ...lastGood, status: "stale" } : fallback;
  const signature = view => createHmac("sha256", key).update("codex:snapshot:" + JSON.stringify(view)).digest("hex");

  async function restore(signal) {
    if (loaded || !file) return;
    let saved;
    try { saved = JSON.parse(await readFile(file, { encoding: "utf8", signal })); }
    catch { /* A missing or invalid cache is populated by the next quota read. */ }
    signal.throwIfAborted();
    loaded = true;
    if (saved?.view?.accountEpoch && saved.mac === signature(saved.view) && usable(saved.view)) {
      lastGood = saved.view;
      owner = saved.view.accountEpoch;
    }
  }

  function persist(view, signal) {
    if (!file) return;
    // Keep an observed sign-out or account change ahead of every later quota write.
    diskWrite = diskWrite.then(async () => {
      if (!view) return rm(file, { force: true });
      signal.throwIfAborted();
      const draft = file + "." + randomUUID();
      try {
        await mkdir(stateDir, { recursive: true });
        signal.throwIfAborted();
        await writeFile(draft, JSON.stringify({ view, mac: signature(view) }), { flag: "wx", mode: 0o600, signal });
        signal.throwIfAborted();
        await rename(draft, file);
      } finally { await rm(draft, { force: true }).catch(() => {}); }
    }).catch(() => { /* The live quota is still available when storage is offline. */ });
    return diskWrite;
  }

  async function query(connection, signal, observe) {
    signal.throwIfAborted();
    const { account } = await connection.call("account/read", { refreshToken: false }) ?? {};
    signal.throwIfAborted();
    // Account ownership is known before the rate-limit RPC can stall.
    observe?.(account);
    if (account?.type !== "chatgpt") return { account };
    let limits;
    try { limits = await connection.call("account/rateLimits/read"); }
    catch { /* A verified account can still use its cached quota. */ }
    signal.throwIfAborted();
    return { account, pools: quotaPools(limits) };
  }

  function refresh(offerStale) {
    const controller = new AbortController();
    const { signal } = controller;
    let account, signedIn, fresh, pendingWrite;
    let timer, staleTimer;
    function observe(next) {
      if (!knownAccount(next) || account === next) return;
      account = next;
      const identity = identityOf(account);
      const accountEpoch = key && identity
        ? createHmac("sha256", key).update("codex:quota:" + identity).digest("hex").slice(0, 32)
        : undefined;
      const nextOwner = accountEpoch ?? (identity || undefined);
      if (!nextOwner || owner !== nextOwner) {
        lastGood = undefined;
        pendingWrite = persist(undefined);
      }
      owner = nextOwner;
      signedIn = account && { loginState: "signed_in",
        ...(account.planType ? { plan: { type: account.planType } } : {}), ...(accountEpoch && { accountEpoch }) };
      if (usable(lastGood) && staleTimer === undefined) {
        staleTimer = setTimeout(() => {
          const view = currentView();
          if (view.status === "stale") offerStale(view);
        }, freshQuotaGraceMs);
      }
    }
    function currentView(allowStale = true) {
      if (fresh) return fresh;
      const view = { ...base, ...signedIn, status: "unavailable", observedAt: now() };
      if (account === null) return { ...view, loginState: "signed_out" };
      if (account?.type && account.type !== "chatgpt") return { ...view, status: "unsupported" };
      return allowStale ? stale(view) : view;
    }

    const deadline = new Promise(resolve => {
      timer = setTimeout(() => {
        controller.abort();
        resolve(currentView(knownAccount(account)));
      }, budgetMs);
    });
    const attempt = (async () => {
      await restore(signal);
      let result = await query(rpc, signal, observe).catch(() => undefined);
      signal.throwIfAborted();
      const missing = !knownAccount(result?.account);
      if (fallback && (missing || result?.pools?.length === 0)) {
        const alternate = await fallback(connection => query(connection, signal, missing ? observe : undefined), signal)
          .catch(() => undefined);
        signal.throwIfAborted();
        const primaryIdentity = identityOf(result?.account);
        if (alternate && (missing || primaryIdentity && primaryIdentity === identityOf(alternate.account))) {
          result = alternate;
          observe(result.account);
        }
      }
      if (result?.account?.type === "chatgpt" && result.pools?.length) {
        fresh = { ...base, ...signedIn, status: "available", quotaPools: result.pools, observedAt: now() };
        if (identityOf(result.account)) {
          lastGood = fresh;
          pendingWrite = persist(fresh, signal);
        }
      }
      await pendingWrite;
      return currentView();
    })().catch(() => currentView(!signal.aborted || knownAccount(account)));
    return Promise.race([attempt, deadline]).finally(() => {
      clearTimeout(timer);
      clearTimeout(staleTimer);
    });
  }

  function read() {
    if (inFlight) {
      return inFlight.stale && !usable(inFlight.stale) ? inFlight.completed : inFlight.response;
    }
    if (clock() < expires && snapshot) return Promise.resolve(snapshot);
    const early = Promise.withResolvers();
    const request = {};
    request.completed = refresh(view => {
      request.stale = view;
      early.resolve(view);
    }).then((value) => {
      snapshot = value;
      expires = clock() + (value.status === "available" ? 30000 : 4000);
      if (value.status === "stale") expires = Math.min(expires, Date.parse(value.observedAt) + ttl);
      return value;
    }).finally(() => { inFlight = undefined; });
    request.response = Promise.race([request.completed, early.promise]);
    inFlight = request;
    return request.response;
  }

  return { read };
}
