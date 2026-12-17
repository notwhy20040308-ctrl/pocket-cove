// The installed background.js supplies GATEWAY_BASE and STUDIO_KEY.
const alarmName = "agentpocket-studio-lease";
const tabPrefix = "studio-tab:";
const protectionPrefix = "studio-auto-discard:";
const pending = new Map();

// One bounded fetch per worker. A 25 s reply fits MV3's 30 s fetch deadline.
// Each cycle calls storage.session, and a restarted worker restores the subscription.
const signalBase = GATEWAY_BASE;
let subscription, refreshGeneration = 0;
const signalOwners = new Map();

function delay(ms, signal) {
  return new Promise(resolve => {
    function done() {
      clearTimeout(timer);
      signal.removeEventListener("abort", done);
      resolve();
    }
    const timer = setTimeout(done, ms);
    if (signal.aborted) done();
    else signal.addEventListener("abort", done, { once: true });
  });
}

async function listenForPending(targets, signal) {
  let cursor, retry = 500;
  const connections = [...targets.values()].map(link => link.connectionId).join(",");
  while (!signal.aborted) {
    try {
      const headers = { "X-Pocket-Studio-Key": STUDIO_KEY, "X-Pocket-Studio-Connections": connections };
      if (cursor) headers["X-Pocket-Studio-Cursor"] = cursor;
      const response = await fetch(signalBase + "/api/local/ai-studio/pending-signal", {
        headers, redirect: "error", cache: "no-store",
        signal: AbortSignal.any([signal, AbortSignal.timeout(28000)]),
      });
      if (!response.ok) throw Error("pending signal unavailable");
      const notice = await response.json();
      if (!Array.isArray(notice?.sessionIds)) throw Error("invalid pending signal");
      cursor = response.headers.get("X-Pocket-Studio-Cursor");
      retry = 500;
      if (notice.wake) {
        await Promise.allSettled([...new Set(notice.sessionIds)].map(id => {
          const target = targets.get(id);
          if (!target) return;
          return forTab(target.tabId, async () => {
            const link = await binding(target.tabId);
            if (!link?.connected || link.connectionId !== target.connectionId) return;
            const tab = await chrome.tabs.get(target.tabId);
            if (signal.aborted || tab.discarded || tab.frozen || promptId(tab.url) !== id) return;
            await wakePage(target.tabId, link);
            await chrome.storage.session.set({ [tabPrefix + target.tabId]: link });
          });
        }));
        // Coalesce bursts between polls. The cursor replays intervening enqueues.
        await delay(250, signal);
      }
      if (!signal.aborted) await refreshSubscription();
    } catch {
      if (signal.aborted) return;
      await delay(retry, signal);
      retry = Math.min(15000, retry * 2);
    }
  }
}

async function refreshSubscription() {
  const generation = ++refreshGeneration;
  const state = await chrome.storage.session.get(null);
  if (generation !== refreshGeneration) return;
  const targets = new Map();
  for (const [key, link] of Object.entries(state)) {
    if (!key.startsWith(tabPrefix) || !link?.connected) continue;
    const tabId = Number(key.slice(tabPrefix.length));
    const ownerAt = link.ownerAt ?? 0;
    if (!targets.has(link.id) || ownerAt > targets.get(link.id).ownerAt
        || (ownerAt === targets.get(link.id).ownerAt && signalOwners.get(link.id) === tabId)) {
      targets.set(link.id, { connectionId: link.connectionId, tabId, ownerAt });
    }
  }
  for (const id of signalOwners.keys()) if (!targets.has(id)) signalOwners.delete(id);
  const signature = [...targets.values()].map(link => link.connectionId).sort().join(",");
  if (subscription?.signature === signature) return;
  subscription?.controller.abort();
  subscription = undefined;
  if (!targets.size) return;
  const controller = new AbortController();
  subscription = { signature, controller };
  void listenForPending(targets, controller.signal);
}

function promptId(url) {
  try {
    const parsed = new URL(url);
    if (parsed.origin === "https://aistudio.google.com") {
      return /^(?:\/app)?\/prompts\/([A-Za-z0-9_-]{8,128})$/.exec(parsed.pathname)?.[1];
    }
  } catch {}
}

// Order an in-flight exchange before a close, including after an MV3 worker restart.
function forTab(tabId, task) {
  const previous = pending.get(tabId) || Promise.resolve();
  const next = previous.catch(() => {}).then(task);
  pending.set(tabId, next);
  const clear = () => { if (pending.get(tabId) === next) pending.delete(tabId); };
  next.then(clear, clear);
  return next;
}

async function request(method, path, payload) {
  const response = await fetch(GATEWAY_BASE + path, {
    method, redirect: "error", headers: { "Content-Type": "application/json", "X-Pocket-Studio-Key": STUDIO_KEY },
    body: payload === undefined ? undefined : JSON.stringify(payload),
    signal: AbortSignal.timeout(15000),
  });
  return { ok: response.ok, status: response.status, data: await response.json().catch(() => null) };
}

async function binding(tabId) {
  const key = tabPrefix + tabId;
  return (await chrome.storage.session.get(key))[key];
}

function leaseRequest(link, action) {
  return request("POST", "/api/local/ai-studio/" + link.id + "/" + action,
    { workerId: link.workerId, connectionId: link.connectionId,
      pageLifecycle: link.pageLifecycle, lastWake: link.lastWake });
}

function lifecycle(tab) {
  if (tab.discarded) return "discarded";
  if (tab.frozen) return "frozen";
  return tab.frozen === false && tab.discarded === false ? "active" : "unknown";
}

// Session bindings survive worker suspension. This separate undo record also
// survives an extension reload, when Chrome clears storage.session.
async function protect(tabId, link) {
  const tab = await chrome.tabs.get(tabId);
  if (tab.discarded || promptId(tab.url) !== link.id) return;
  const key = protectionPrefix + tabId;
  if (typeof tab.autoDiscardable !== "boolean" || typeof chrome.tabs.update !== "function") {
    link.originalAutoDiscardable = "unknown";
    return;
  }
  const undo = await chrome.storage.local.get(key);
  link.originalAutoDiscardable = undo[key] === true || tab.autoDiscardable;
  if (tab.autoDiscardable) {
    await chrome.storage.local.set({ [key]: true });
    try { await chrome.tabs.update(tabId, { autoDiscardable: false }); }
    catch (err) { await chrome.storage.local.remove(key); throw err; }
  }
}

async function restore(tabId) {
  const key = protectionPrefix + tabId;
  if (!(await chrome.storage.local.get(key))[key]) return;
  const tab = await chrome.tabs.get(tabId).catch(() => null);
  if (tab?.autoDiscardable === false) await chrome.tabs.update(tabId, { autoDiscardable: true });
  await chrome.storage.local.remove(key);
}

async function release(tabId, link, pageLifecycle = "unknown") {
  if (!link) return;
  // A dropped close is bounded by the gateway lease. Never renew this tab again.
  await chrome.storage.session.remove(tabPrefix + tabId);
  if (signalOwners.get(link.id) === tabId) signalOwners.delete(link.id);
  await refreshSubscription().catch(() => {});
  await Promise.all([restore(tabId), leaseRequest({ ...link, pageLifecycle }, "tab-closed").catch(() => {})]);
}

async function bridge(msg, sender) {
  const tabId = sender.tab.id;
  const id = promptId(sender.url);
  const base = "/api/local/ai-studio/";
  if (!id || id === "new_chat" || sender.frameId !== 0) throw Error("无效会话地址");
  if (msg.method === "GET" && msg.path === base + "status") return request("GET", msg.path);
  const action = ["exchange", "register", "unregister"].find(name => msg.path === base + id + "/" + name);
  if (!action || msg.method !== "POST") throw Error("无效会话请求");
  const tab = await chrome.tabs.get(tabId);
  if (tab.discarded || promptId(tab.url) !== id) throw Error("会话已切换");

  let link = await binding(tabId);
  if (link && (link.id !== id || (action === "exchange" && link.workerId !== msg.payload?.workerId))) {
    await release(tabId, link);
    link = undefined;
  }
  if (action === "unregister") await release(tabId, link);
  if (action !== "exchange") return request("POST", msg.path, msg.payload);

  // Save the identity before sending. A lost first reply must retry with the same lease owner.
  if (!link) {
    await restore(tabId);
    link = { id, workerId: msg.payload?.workerId, connectionId: crypto.randomUUID(), connected: false };
    await chrome.storage.session.set({ [tabPrefix + tabId]: link });
  }
  const pageLifecycle = lifecycle(tab);
  const result = await request("POST", msg.path, { ...msg.payload, connectionId: link.connectionId,
    pageLifecycle, lastWake: link.lastWake });
  const accepted = result.ok && result.data?.ok === true;
  const newOwner = accepted && signalOwners.get(id) !== tabId;
  if (newOwner) {
    signalOwners.set(id, tabId);
    // Recover the latest owner when multiple tabs for one prompt survive MV3 suspension.
    link.ownerAt = performance.timeOrigin + performance.now();
  }
  if (accepted && (newOwner || !link.connected || link.originalAutoDiscardable === undefined
      || link.pageLifecycle !== pageLifecycle || link.needsExchange)) {
    // Always deliver an accepted command, even if Chrome rejects a tab setting.
    if (link.originalAutoDiscardable === undefined) {
      await protect(tabId, link).catch(() => { link.originalAutoDiscardable = "unknown"; });
    }
    Object.assign(link, { connected: true, pageLifecycle, needsExchange: false });
    await chrome.storage.session.set({ [tabPrefix + tabId]: link }).catch(() => {});
  }
  if (newOwner) void refreshSubscription().catch(() => {});
  return result;
}

chrome.runtime.onMessage.addListener((msg, sender, respond) => {
  if (msg?.type !== "POCKET_BRIDGE_FETCH" || !Number.isInteger(sender.tab?.id)) return;
  forTab(sender.tab.id, () => bridge(msg, sender)).then(respond, error =>
    respond({ ok: false, status: 0, error: String(error.message || error) }));
  return true;
});

async function wakePage(tabId, link) {
  const timeout = AbortSignal.timeout(2500);
  let result, phase;
  try {
    const reply = await Promise.race([
      chrome.tabs.sendMessage(tabId, { type: "POCKET_BRIDGE_WAKE", id: link.id }, { frameId: 0 }),
      new Promise(resolve => timeout.addEventListener("abort", () => resolve(null), { once: true })),
    ]);
    result = reply?.active ? "active" : timeout.aborted ? "timeout" : "inactive";
    phase = ["idle", "lock", "register", "exchange", "page"].includes(reply?.phase) ? reply.phase : "unknown";
  } catch { result = "unreachable"; }
  link.lastWake = { at: Date.now(), result, phase: phase ?? "unknown" };
  return result === "active";
}

async function maintain(tabId) {
  const link = await binding(tabId);
  if (!link) return restore(tabId);
  const tab = await chrome.tabs.get(tabId).catch(() => null);
  if (!tab || tab.discarded || promptId(tab.url) !== link.id) return release(tabId, link, tab?.discarded ? "discarded" : "unknown");
  // A frozen tab retains its document and cannot run handlers until it thaws.
  // Its existing lease may queue work, but only a real exchange can claim it.
  link.pageLifecycle = lifecycle(tab);
  const responsive = !tab.frozen && await wakePage(tabId, link);
  await chrome.storage.session.set({ [tabPrefix + tabId]: link });
  if (!link.connected) return; // A lost first reply needs a page exchange before renewal.
  const reply = await leaseRequest(link, tab.frozen || responsive ? "keepalive" : "wake-result");
  if ((tab.frozen || responsive) && reply.ok && reply.data?.renewed === false && !link.needsExchange) {
    link.needsExchange = true;
    // Request a page exchange after the rejection. WAKE acknowledges scheduling;
    // the actual exchange enters forTab after maintain releases this tab.
    if (responsive) await wakePage(tabId, link);
    await chrome.storage.session.set({ [tabPrefix + tabId]: link });
  }
}

async function reconcile() {
  const state = await chrome.storage.session.get(null);
  const undo = await chrome.storage.local.get(null);
  const ids = new Set([...Object.keys(state).filter(k => k.startsWith(tabPrefix)).map(k => Number(k.slice(tabPrefix.length))),
    ...Object.keys(undo).filter(k => k.startsWith(protectionPrefix)).map(k => Number(k.slice(protectionPrefix.length)))]);
  await Promise.allSettled([...ids].map(tabId => {
    return forTab(tabId, () => maintain(tabId));
  }));
  await refreshSubscription();
}

async function ensureAlarm() {
  if (!(await chrome.alarms.get(alarmName))) await chrome.alarms.create(alarmName, { periodInMinutes: 0.5 });
}
chrome.runtime.onInstalled.addListener(async () => { await ensureAlarm(); await reconcile(); });
chrome.runtime.onStartup.addListener(async () => {
  // Tab IDs belong to one browser session. Drop old undo records before an ID can be reused.
  const undo = await chrome.storage.local.get(null);
  await Promise.all(Object.keys(undo).filter(k => k.startsWith(protectionPrefix)).map(key => {
    const tabId = Number(key.slice(protectionPrefix.length));
    return forTab(tabId, async () => { if (!await binding(tabId)) await chrome.storage.local.remove(key); });
  }));
  await ensureAlarm();
});
void ensureAlarm();
void refreshSubscription().catch(() => {});
chrome.alarms.onAlarm.addListener(alarm => { if (alarm.name === alarmName) return reconcile(); });
chrome.tabs.onRemoved.addListener(tabId =>
  forTab(tabId, async () => release(tabId, await binding(tabId))).catch(() => {}));
chrome.tabs.onUpdated.addListener((tabId, change) => {
  if (change.url === undefined && !change.discarded && change.frozen === undefined) return;
  return forTab(tabId, async () => {
    const link = await binding(tabId);
    if (!link) return restore(tabId);
    if (change.discarded || (change.url !== undefined && promptId(change.url) !== link.id)) {
      await release(tabId, link, change.discarded ? "discarded" : "unknown");
    } else if (change.frozen !== undefined) await maintain(tabId);
  }).catch(() => {});
});
