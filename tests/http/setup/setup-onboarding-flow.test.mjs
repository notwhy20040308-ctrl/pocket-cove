import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { defaultSetupProvider, SETUP_EXTRA_FIELDS } from "../../../gateway/tools/setup/setup-provider.mjs";
import { INITIAL_APP_KEY, rawLoopbackRequest, startIsolatedGateway } from "./setup-fixture.mjs";

test("Setup provider: defaultWorkspaces is in general section while documentRoots moves to advanced and both save cleanly", async (t) => {
  const wsField = SETUP_EXTRA_FIELDS.find((f) => f.key === "defaultWorkspaces");
  const docField = SETUP_EXTRA_FIELDS.find((f) => f.key === "documentRoots");
  assert.ok(wsField, "defaultWorkspaces must be in SETUP_EXTRA_FIELDS");
  assert.equal(wsField.kind, "stringArray");
  assert.equal(wsField.section, "general");
  assert.equal(wsField.labelZh, "项目与素材工作区");
  assert.equal(wsField.labelEn, "Project & Media Workspaces");
  assert.ok(docField, "documentRoots must remain in SETUP_EXTRA_FIELDS");
  assert.equal(docField.section, "advanced");

  const { configPath, port, setupToken } = await startIsolatedGateway(t);
  const saveRes = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/config",
    headers: {
      "X-Pocket-Setup-Token": setupToken,
      "Content-Type": "application/json",
      Origin: `http://127.0.0.1:${port}`,
      "Sec-Fetch-Site": "same-origin",
    },
    body: {
      defaultWorkspaces: ["D:/workspace/demo", "D:/ArtSource"],
      documentRoots: ["D:/workspace/docs"],
    },
  });
  assert.equal(saveRes.status, 200);
  assert.equal(saveRes.json.ok, true);
  assert.deepEqual(saveRes.json.config.defaultWorkspaces, ["D:/workspace/demo", "D:/ArtSource"]);
  assert.deepEqual(saveRes.json.config.documentRoots, ["D:/workspace/docs"]);
  assert.ok(saveRes.json.restartReasons.includes("defaultWorkspaces"));

  const disk = JSON.parse(await readFile(configPath, "utf8"));
  assert.deepEqual(disk.defaultWorkspaces, ["D:/workspace/demo", "D:/ArtSource"]);
  assert.deepEqual(disk.documentRoots, ["D:/workspace/docs"]);
});

test("Setup API: /status tracks authenticated mobile requests without counting setup UI or unauthorized traffic", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t);
  const setupHeaders = { "X-Pocket-Setup-Token": setupToken };

  // Unauthenticated /status rejected with 401
  assert.equal((await rawLoopbackRequest({ port, path: "/__agent_pocket/setup/status" })).status, 401);

  // Initial baseline is 0
  const s0 = await rawLoopbackRequest({ port, path: "/__agent_pocket/setup/status", headers: setupHeaders });
  assert.equal(s0.status, 200);
  assert.equal(s0.json.ok, true);
  assert.deepEqual(s0.json.mobileActivity, {
    lastSeenAt: null,
    totalAuthenticatedRequests: 0,
    recentClientCount: 0,
  });

  // Setup state calls & unauthenticated /api/health MUST NOT increment mobileActivity
  await rawLoopbackRequest({ port, path: "/__agent_pocket/setup/state", headers: setupHeaders });
  const unauthHealth = await rawLoopbackRequest({ port, path: "/api/health" });
  assert.equal(unauthHealth.status, 401);

  const s1 = await rawLoopbackRequest({ port, path: "/__agent_pocket/setup/status", headers: setupHeaders });
  assert.equal(s1.json.mobileActivity.totalAuthenticatedRequests, 0);

  // Authenticated mobile requests to /api/health and /api/v3/* increment counters & client count
  const h1 = await rawLoopbackRequest({
    port,
    path: "/api/health?readonly=1",
    headers: { "X-Pocket-App-Key": INITIAL_APP_KEY, "X-Pocket-Device-Id": "phone-a" },
  });
  assert.equal(h1.status, 200);

  await rawLoopbackRequest({
    port,
    path: "/api/v3/catalog",
    headers: { "X-Pocket-App-Key": INITIAL_APP_KEY, "X-Pocket-Device-Id": "phone-b" },
  });

  const s2 = await rawLoopbackRequest({ port, path: "/__agent_pocket/setup/status", headers: setupHeaders });
  assert.equal(s2.status, 200);
  assert.equal(s2.json.mobileActivity.totalAuthenticatedRequests, 2);
  assert.equal(s2.json.mobileActivity.recentClientCount, 2);
  assert.ok(typeof s2.json.mobileActivity.lastSeenAt === "string" && s2.json.mobileActivity.lastSeenAt.length > 0);

  // /state also exposes mobileActivity
  const stateRes = await rawLoopbackRequest({ port, path: "/__agent_pocket/setup/state", headers: setupHeaders });
  assert.equal(stateRes.json.mobileActivity.totalAuthenticatedRequests, 2);
});

test("Setup API: /update-check and /update-apply enforce auth, origin, confirm:true, portable-only guard, and apply cleanly", async (t) => {
  let portable = false;
  let applyCalls = 0;
  const customProvider = {
    ...defaultSetupProvider,
    isPortableInstall: () => portable,
    checkLiteUpdate: async ({ currentVersion }) => ({
      ok: true,
      currentVersion,
      latestVersion: "0.2.0",
      updateAvailable: true,
      tagName: "v0.2.0",
      zipName: "pocket-cove-gateway-v0.2.0.zip",
      zipUrl: "https://example.invalid/pocket-cove-gateway-v0.2.0.zip",
      zipSize: 2_097_152,
      sha256Url: "https://example.invalid/SHA256SUMS-v0.2.0.txt",
      releaseUrl: "https://github.com/notwhy20040308-ctrl/pocket-cove/releases/tag/v0.2.0",
      publishedAt: "2026-12-16T12:00:00Z",
    }),
    applyLiteUpdate: async (opts) => {
      applyCalls += 1;
      assert.equal(opts.zipUrl, "https://example.invalid/pocket-cove-gateway-v0.2.0.zip");
      assert.equal(opts.sha256Url, "https://example.invalid/SHA256SUMS-v0.2.0.txt");
      return { ok: true, sha256: "a".repeat(64), updatedEntries: ["gateway", "START.cmd"] };
    },
  };

  const { port, setupToken } = await startIsolatedGateway(t, { customSetupProvider: customProvider });
  const headers = {
    "X-Pocket-Setup-Token": setupToken,
    "Content-Type": "application/json",
    Origin: `http://127.0.0.1:${port}`,
    "Sec-Fetch-Site": "same-origin",
  };

  // Auth guards
  assert.equal((await rawLoopbackRequest({ port, path: "/__agent_pocket/setup/update-check" })).status, 401);
  assert.equal((await rawLoopbackRequest({ port, method: "POST", path: "/__agent_pocket/setup/update-apply", body: { confirm: true } })).status, 401);

  // Check returns update metadata + portableInstall flag
  const check1 = await rawLoopbackRequest({ port, path: "/__agent_pocket/setup/update-check", headers: { "X-Pocket-Setup-Token": setupToken } });
  assert.equal(check1.status, 200);
  assert.equal(check1.json.ok, true);
  assert.equal(check1.json.updateAvailable, true);
  assert.equal(check1.json.portableInstall, false);

  // Reject bad origin, missing confirm, and non-portable git checkout
  const badOrigin = await rawLoopbackRequest({
    port, method: "POST", path: "/__agent_pocket/setup/update-apply",
    headers: { ...headers, Origin: "https://evil.example" },
    body: { confirm: true },
  });
  assert.equal(badOrigin.status, 403);

  const noConfirm = await rawLoopbackRequest({
    port, method: "POST", path: "/__agent_pocket/setup/update-apply",
    headers,
    body: { confirm: false },
  });
  assert.equal(noConfirm.status, 422);
  assert.equal(noConfirm.json.code, "CONFIRMATION_REQUIRED");

  const notPortable = await rawLoopbackRequest({
    port, method: "POST", path: "/__agent_pocket/setup/update-apply",
    headers,
    body: { confirm: true },
  });
  assert.equal(notPortable.status, 409);
  assert.equal(notPortable.json.code, "UPDATE_PORTABLE_ONLY");
  assert.equal(applyCalls, 0);

  // Portable install applies cleanly
  portable = true;
  const applied = await rawLoopbackRequest({
    port, method: "POST", path: "/__agent_pocket/setup/update-apply",
    headers,
    body: { confirm: true },
  });
  assert.equal(applied.status, 200);
  assert.equal(applied.json.ok, true);
  assert.equal(applied.json.applied, true);
  assert.equal(applied.json.restartRequired, true);
  assert.equal(applied.json.tagName, "v0.2.0");
  assert.equal(applyCalls, 1);
});

test("Setup UI 3-step onboarding flow: live phone handshake banner, 1-click autostart, 5G guide, update check, and auto-opening advancedOpsDetails", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t);
  const htmlRes = await rawLoopbackRequest({ port, path: "/setup" });
  assert.equal(htmlRes.status, 200);
  assert.match(htmlRes.text, /id="pairSuccessBanner"/);
  assert.match(htmlRes.text, /id="pairSuccessAutostartBtn"/);
  assert.match(htmlRes.text, /id="advancedOpsDetails"/);
  assert.match(htmlRes.text, /id="tsGuideDetails"/);
  assert.match(htmlRes.text, /id="checkUpdateBtn"/);
  assert.match(htmlRes.text, /id="updateBanner"/);
  assert.match(htmlRes.text, /手机已配对连接成功！现在可以直接关闭本页。/);
  assert.match(htmlRes.text, /Phone connected! You can close this page now\./);

  const scriptMatch = /<script>([\s\S]*?)<\/script>/.exec(htmlRes.text);
  assert.ok(scriptMatch);
  const idMatches = [...htmlRes.text.matchAll(/\bid="([^"]+)"/g)].map((m) => m[1]);

  function makeClassList(initial = []) {
    const set = new Set(initial);
    return {
      add: (...cls) => cls.forEach((c) => set.add(c)),
      remove: (...cls) => cls.forEach((c) => set.delete(c)),
      contains: (c) => set.has(c),
      toggle: (c, force) => {
        if (force === undefined) {
          if (set.has(c)) { set.delete(c); return false; }
          set.add(c); return true;
        }
        if (force) set.add(c); else set.delete(c);
        return Boolean(force);
      },
      toString: () => [...set].join(" "),
    };
  }

  function makeEl(tag, id = "") {
    const listeners = new Map();
    const attrs = new Map();
    let _textContent = "";
    return {
      tagName: tag.toUpperCase(),
      id,
      open: false,
      className: "",
      classList: makeClassList(),
      children: [],
      dataset: {},
      style: {},
      value: "",
      title: "",
      disabled: false,
      get textContent() {
        return this.children.length === 0 ? _textContent : _textContent + this.children.map((c) => c.textContent).join("");
      },
      set textContent(v) { _textContent = String(v ?? ""); this.children = []; },
      setAttribute(k, v) { attrs.set(k, String(v)); },
      getAttribute(k) { return attrs.get(k) ?? null; },
      appendChild(child) { this.children.push(child); return child; },
      append(...nodes) { for (const n of nodes) this.children.push(n); },
      addEventListener(type, fn) {
        if (!listeners.has(type)) listeners.set(type, []);
        listeners.get(type).push(fn);
      },
      dispatch(type, event = {}) {
        const evt = { target: this, preventDefault() {}, stopPropagation() {}, ...event };
        for (const fn of listeners.get(type) || []) fn(evt);
        return evt;
      },
      focus() {},
      select() {},
      remove() {},
    };
  }

  const byId = new Map();
  for (const id of idMatches) {
    const tagMatch = new RegExp(`<([a-z0-9]+)[^>]*\\bid="${id}"[^>]*class="([^"]*)"`, "i").exec(htmlRes.text);
    const el = makeEl(tagMatch ? tagMatch[1] : "div", id);
    if (tagMatch && tagMatch[2]) {
      for (const cls of tagMatch[2].split(/\s+/).filter(Boolean)) el.classList.add(cls);
    }
    byId.set(id, el);
  }

  const scheduledTimers = [];
  let nextTimerId = 1;
  const fakeSetTimeout = (fn, ms) => {
    const id = nextTimerId++;
    scheduledTimers.push({ id, fn, ms, cleared: false });
    return id;
  };
  const fakeClearTimeout = (id) => {
    const item = scheduledTimers.find((t) => t.id === id);
    if (item) item.cleared = true;
  };

  let mobileReqs = 1;
  let autostartEnabled = false;
  const calls = [];
  async function fakeFetch(url, opts = {}) {
    const method = opts.method || "GET";
    const parsedBody = opts.body ? JSON.parse(opts.body) : undefined;
    calls.push({ method, url, body: parsedBody });
    if (url === "/__agent_pocket/setup/state") {
      return {
        ok: true, status: 200,
        json: async () => ({
          ok: true,
          version: "0.1.13",
          bindHost: "0.0.0.0",
          port: 8899,
          configPath: "D:/tmp/gateway.json",
          configWritable: true,
          portableInstall: true,
          addresses: [{ ip: "100.88.12.34", kind: "tailscale", primary: true, recommended: true, labelZh: "Tailscale", labelEn: "Tailscale" }],
          defaultAddress: "100.88.12.34",
          tailscale: { status: "not_installed", downloadUrl: "https://tailscale.com/download", installCommand: "winget install Tailscale.Tailscale" },
          pairing: { appKey: INITIAL_APP_KEY, appKeyMasked: "K9x2••••dG2s", defaultAddress: "100.88.12.34", pairUri: "agentpocket://pair?v=1", svg: "" },
          firewall: { supported: true, port: 8899, status: "allowed", managedRulePresent: true, portAllowed: true, blockingRules: [] },
          firewallHistory: { available: true, observed: true, revision: 1, seenRevision: 1, hasUnread: false },
          autostart: { supported: true, enabled: autostartEnabled },
          mobileActivity: { lastSeenAt: null, totalAuthenticatedRequests: mobileReqs, recentClientCount: 0 },
          browserBridge: { label: "Browser Bridge", configured: false, dynamic: false, adapterLoaded: false, browserConnected: false, canLaunch: true, restartRequired: false, commands: { build: "b", launch: "l" } },
          adapters: [],
          fields: [],
          config: { host: "0.0.0.0", port: 8899 },
          restartRequired: false,
        }),
      };
    }
    if (url === "/__agent_pocket/setup/status") {
      return {
        ok: true, status: 200,
        json: async () => ({
          ok: true,
          version: "0.1.13",
          port: 8899,
          mobileActivity: { lastSeenAt: "2026-12-16T14:00:00.000Z", totalAuthenticatedRequests: mobileReqs, recentClientCount: 1 },
        }),
      };
    }
    if (url === "/__agent_pocket/setup/autostart") {
      autostartEnabled = Boolean(parsedBody.enabled);
      return { ok: true, status: 200, json: async () => ({ ok: true, applied: true, autostart: { supported: true, enabled: autostartEnabled } }) };
    }
    if (url === "/__agent_pocket/setup/update-check") {
      return {
        ok: true, status: 200,
        json: async () => ({
          ok: true, currentVersion: "0.1.13", latestVersion: "0.1.14", updateAvailable: true,
          tagName: "v0.1.14", zipSize: 2_100_000, portableInstall: true,
          releaseUrl: "https://github.com/notwhy20040308-ctrl/pocket-cove/releases/tag/v0.1.14",
        }),
      };
    }
    if (url === "/__agent_pocket/setup/update-apply") {
      return { ok: true, status: 200, json: async () => ({ ok: true, applied: true, restartRequired: true, tagName: "v0.1.14", latestVersion: "0.1.14" }) };
    }
    if (url === "/__agent_pocket/setup/browser-bridge") {
      return { ok: true, status: 200, json: async () => ({ configured: true, dynamic: true, restartReasons: ["browserBridge"] }) };
    }
    if (url === "/__agent_pocket/setup/browser-bridge/launch") {
      return { ok: true, status: 200, json: async () => ({ ok: true, launched: true, pid: 12345 }) };
    }
    if (url === "/__agent_pocket/setup/terminal") return { ok: true, status: 200, json: async () => ({ ok: true, requests: [], outgoing: [] }) };
    if (url === "/__agent_pocket/setup/peers") return { ok: true, status: 200, json: async () => ({ ok: true, peers: [] }) };
    throw new Error("unexpected fetch: " + url);
  }

  const fakeDocument = {
    title: "",
    visibilityState: "visible",
    documentElement: makeEl("html"),
    body: makeEl("body"),
    getElementById: (id) => byId.get(id) ?? makeEl("div", id),
    createElement: (tag) => makeEl(tag),
    createElementNS: (_ns, tag) => makeEl(tag),
    querySelector: () => null,
    querySelectorAll: () => [],
    addEventListener: () => {},
    execCommand: () => true,
  };

  const store = new Map([["pocket_cove_setup_lang", "zh"]]);
  const sessionStore = new Map([["pocket_cove_setup_token:http://127.0.0.1:8899", setupToken]]);
  const makeStorage = (m) => ({ getItem: (k) => m.get(k) ?? null, setItem: (k, v) => m.set(k, String(v)), removeItem: (k) => m.delete(k) });

  const runner = new Function(
    "document", "location", "history", "localStorage", "sessionStorage", "navigator", "fetch", "DOMParser", "matchMedia", "setTimeout", "clearTimeout",
    scriptMatch[1],
  );
  runner(
    fakeDocument,
    { origin: "http://127.0.0.1:8899", pathname: "/setup", search: "", hash: "" },
    { replaceState() {} },
    makeStorage(store),
    makeStorage(sessionStore),
    { language: "zh-CN", clipboard: { writeText: async () => {} } },
    fakeFetch,
    class { parseFromString() { return { documentElement: null }; } },
    () => ({ matches: false }),
    fakeSetTimeout,
    fakeClearTimeout,
  );

  await new Promise((r) => setTimeout(r, 20));

  // Initial state: pairSuccessBanner hidden, advancedOpsDetails closed, 5G guide populated, status poll scheduled at 5000ms
  assert.equal(byId.get("pairSuccessBanner").classList.contains("hidden"), true);
  assert.equal(byId.get("advancedOpsDetails").open, false);
  assert.match(byId.get("tsGuideStep2").textContent, /Tailscale · 100\.x\.y\.z/);
  const pollTimer = scheduledTimers.find((t) => !t.cleared && t.ms === 5000);
  assert.ok(pollTimer, "5s status poll must be scheduled when visible");

  // Simulate phone connecting -> next status poll reveals pairSuccessBanner + 1-click autostart button!
  mobileReqs = 2;
  await pollTimer.fn();
  assert.equal(byId.get("pairSuccessBanner").classList.contains("hidden"), false);
  assert.equal(byId.get("pairSuccessText").textContent, "手机已配对连接成功！现在可以直接关闭本页。");
  assert.equal(byId.get("pairSuccessAutostartBtn").classList.contains("hidden"), false);

  // Clicking 1-click autostart enables autostart and hides shortcut button
  byId.get("pairSuccessAutostartBtn").dispatch("click");
  await new Promise((r) => setTimeout(r, 15));
  assert.equal(autostartEnabled, true);
  assert.equal(byId.get("pairSuccessAutostartBtn").classList.contains("hidden"), true);

  // Check Update -> Update Now -> Confirm Update
  byId.get("checkUpdateBtn").dispatch("click");
  await new Promise((r) => setTimeout(r, 15));
  assert.equal(byId.get("updateBanner").classList.contains("hidden"), false);
  assert.match(byId.get("updateBannerText").textContent, /v0\.1\.14/);
  assert.equal(byId.get("updateApplyOpenBtn").classList.contains("hidden"), false);
  byId.get("updateApplyOpenBtn").dispatch("click");
  byId.get("updateConfirmBtn").dispatch("click");
  await new Promise((r) => setTimeout(r, 15));
  assert.ok(calls.some((c) => c.url === "/__agent_pocket/setup/update-apply" && c.body?.confirm === true));
  assert.match(byId.get("updateBannerText").textContent, /已更新至 v0\.1\.14/);

  // Browser bridge card sits directly in Step 3: enable + one-click launch works without expanding advancedOpsDetails
  byId.get("studioToggleBtn").dispatch("click");
  await new Promise((r) => setTimeout(r, 15));
  assert.equal(byId.get("studioRestart").classList.contains("hidden"), false);
  assert.equal(byId.get("studioLaunchNowBtn").classList.contains("hidden"), false);
  byId.get("studioLaunchNowBtn").dispatch("click");
  await new Promise((r) => setTimeout(r, 15));
  assert.ok(calls.some((c) => c.method === "POST" && c.url === "/__agent_pocket/setup/browser-bridge/launch"));
  assert.equal(byId.get("studioToast").classList.contains("hidden"), false);
});
