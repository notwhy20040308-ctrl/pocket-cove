import { createHmac, randomUUID } from "node:crypto";
import { mkdir, readFile, rename, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";

const percent = (value) => Number.isFinite(value) && value >= 0 && value <= 100;
const seconds = (value) => Number.isSafeInteger(value) && value > 0;
const identityOf = account => account?.type === "chatgpt" && typeof account.email === "string" ? account.email.trim() : "";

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

export function codexAccount(rpc, { clock = Date.now, key, stateDir, fallback } = {}) {
  const source = "codex.app-server";
  const base = { accountRef: "codex:local", platform: "codex", source };
  let snapshot, expires = 0, inFlight;
  const ttl = 24 * 60 * 60 * 1000;
  const file = stateDir && key ? join(stateDir, "codex-quota.json") : undefined;
  let lastGood, owner, loaded = false;
  const now = () => new Date(clock()).toISOString();
  const usable = view => {
    const age = clock() - Date.parse(view?.observedAt);
    return age >= 0 && age < ttl;
  };
  const stale = fallback => usable(lastGood) ? { ...lastGood, status: "stale" } : fallback;
  const signature = view => createHmac("sha256", key).update("codex:snapshot:" + JSON.stringify(view)).digest("hex");

  async function restore() {
    if (loaded || !file) return;
    loaded = true;
    try {
      const { view, mac } = JSON.parse(await readFile(file, "utf8"));
      if (mac === signature(view) && view.accountEpoch && usable(view)) {
        lastGood = view;
        owner = view.accountEpoch;
      }
    } catch { /* A missing or invalid cache is populated by the next quota read. */ }
  }

  async function persist(view) {
    if (!file) return;
    if (!view) return rm(file, { force: true }).catch(() => {});
    const draft = file + "." + randomUUID();
    try {
      await mkdir(stateDir, { recursive: true });
      await writeFile(draft, JSON.stringify({ view, mac: signature(view) }), { flag: "wx", mode: 0o600 });
      await rename(draft, file);
    } catch { /* The live quota is still available when storage is offline. */ }
    finally { await rm(draft, { force: true }).catch(() => {}); }
  }

  async function query(connection) {
    const { account } = await connection.call("account/read", { refreshToken: false });
    if (account?.type !== "chatgpt") return { account };
    const pools = quotaPools(await connection.call("account/rateLimits/read").catch(() => undefined));
    return { account, pools };
  }

  function read() {
    if (clock() < expires && snapshot) return Promise.resolve(snapshot);
    if (!inFlight) {
      inFlight = (async () => {
        await restore();
        let result = await query(rpc).catch(() => undefined);
        const missingAccount = !result?.account?.type && result?.account !== null;
        if (fallback && (missingAccount || result?.pools?.length === 0)) {
          const alternate = await fallback(query).catch(() => undefined);
          const currentIdentity = identityOf(result?.account);
          const sameAccount = currentIdentity && currentIdentity === identityOf(alternate?.account);
          if (alternate && (missingAccount || sameAccount)) result = alternate;
        }
        const { account, pools } = result ?? {};
        if (account === null) {
          lastGood = undefined;
          owner = undefined;
          await persist(undefined);
          return { ...base, status: "unavailable", loginState: "signed_out", observedAt: now() };
        }
        if (!account?.type) return stale({ ...base, status: "unavailable", observedAt: now() });
        const view = { ...base, status: "available", loginState: "signed_in",
          ...(account.planType ? { plan: { type: account.planType } } : {}), observedAt: now() };
        const identity = identityOf(account);
        if (key && identity) view.accountEpoch = createHmac("sha256", key).update("codex:quota:" + identity).digest("hex").slice(0, 32);
        const nextOwner = view.accountEpoch ?? identity;
        if (!nextOwner || owner !== nextOwner) {
          lastGood = undefined;
          await persist(undefined);
        }
        owner = nextOwner;
        if (account.type !== "chatgpt") return { ...view, status: "unsupported" };
        if (!pools?.length) return stale({ ...view, status: "unavailable" });
        const fresh = { ...view, quotaPools: pools, observedAt: now() };
        if (identity) {
          lastGood = fresh;
          await persist(fresh);
        }
        return fresh;
      })().catch(() => stale({ ...base, status: "unavailable", observedAt: now() })).then((value) => {
        snapshot = value;
        expires = clock() + (value.status === "available" ? 30000 : 4000);
        if (value.status === "stale") expires = Math.min(expires, Date.parse(value.observedAt) + ttl);
        return value;
      }).finally(() => { inFlight = undefined; });
    }
    return inFlight;
  }

  return { read };
}
