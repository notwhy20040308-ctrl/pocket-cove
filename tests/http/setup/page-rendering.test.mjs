import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { CONTROL_TOKEN, INITIAL_APP_KEY, rawLoopbackRequest, startIsolatedGateway } from "./setup-fixture.mjs";

test("setup reads only discovered identities without updating the pairing configuration", async t => {
  const peer = {name:"Office",gatewayId:"11111111-2222-4333-8444-555555555555"};
  const { port, setupToken, configPath } = await startIsolatedGateway(t, {
    customSetupProvider: {discoveredPeers:async()=>[{...peer,address:"100.99.1.2"}]},
  });
  const initial = await readFile(configPath);
  const path = "/__agent_pocket/setup/peers";
  const headers = {"X-Pocket-Setup-Token":setupToken};
  assert.notEqual((await rawLoopbackRequest({port,path})).status,200);
  assert.deepEqual((await rawLoopbackRequest({port,path,headers})).json,{ok:true,peers:[peer]});
  assert.deepEqual(await readFile(configPath),initial);
});

test("Setup assets use the bundled icons, support HEAD, and stay inside the local setup namespace", async t => {
  const { port } = await startIsolatedGateway(t);
  for (const skin of ["day", "night"]) {
    const name = `app-icon-${skin}.webp`;
    const path = "/setup/assets/" + name;
    const expected = await readFile(new URL("../../../gateway/http/assets/" + name, import.meta.url));
    const get = await rawLoopbackRequest({port, path});
    assert.equal(get.status, 200);
    assert.equal(get.headers["content-type"], "image/webp");
    assert.deepEqual(get.bytes, expected);
    const head = await rawLoopbackRequest({port, path, method:"HEAD"});
    assert.equal(head.status, 200);
    assert.equal(Number(head.headers["content-length"]), expected.length);
    assert.equal(head.bytes.length, 0);
    assert.equal(head.headers["cache-control"], "no-store");
    assert.match(head.headers["content-security-policy"], /frame-ancestors 'none'/);
  }
  assert.equal((await rawLoopbackRequest({port, path:"/setup/assets/other.webp"})).status, 404);
  assert.equal((await rawLoopbackRequest({port, path:"/setup/assets/app-icon-day.webp", method:"POST"})).status, 405);
});

test("Security & HTML shell: GET /setup and /setup/ return strict security headers and leak zero secrets", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t);

  for (const path of ["/setup", "/setup/"]) {
    const res = await rawLoopbackRequest({ port, path });
    assert.equal(res.status, 200);
    assert.match(res.headers["content-type"], /^text\/html; charset=utf-8/i);
    assert.equal(res.headers["cache-control"], "no-store");
    assert.equal(res.headers["x-content-type-options"], "nosniff");
    assert.equal(res.headers["x-frame-options"], "DENY");
    assert.equal(res.headers["referrer-policy"], "no-referrer");
    assert.match(res.headers["content-security-policy"], /default-src 'none'/);
    assert.match(res.headers["content-security-policy"], /frame-ancestors 'none'/);
    assert.match(res.headers["content-security-policy"], /base-uri 'none'/);
    assert.equal(res.headers["access-control-allow-origin"], undefined);
    assert.ok(!res.text.includes(INITIAL_APP_KEY), "HTML shell must never embed appKey");
    assert.ok(!res.text.includes(setupToken), "HTML shell must never embed setupToken");
    assert.ok(!res.text.includes(CONTROL_TOKEN), "HTML shell must never embed controlToken");
    assert.ok(!res.text.includes("掌湾"), "HTML shell must use Pocket Cove uniformly without 掌湾");
    assert.ok(!/露米|lumi/i.test(res.text), "HTML shell must not contain legacy names");
    assert.ok(!/\son[a-z]+\s*=/i.test(res.text), "HTML shell must not use inline event handlers");
    assert.ok(!/\.innerHTML\s*=/.test(res.text), "HTML shell must not assign innerHTML");
    assert.match(res.text, /history\.replaceState/);
    assert.match(res.text, /id="faviconLink" rel="icon" type="image\/webp" href="data:image\/webp;base64,/);
    assert.match(res.text, /class="brand-icon brand-icon-day" src="data:image\/webp;base64,/);
    assert.match(res.text, /class="brand-icon brand-icon-night" src="data:image\/webp;base64,/);
    assert.doesNotMatch(res.text, /Pocket Cove Prism/);
    assert.match(res.text, /class="hero-scan-callout"/);
    assert.match(res.text, /class="uri-copy-btn"/);
    assert.match(res.text, /id="fwBlockNotice" class="fw-block-box hidden"/);
    assert.match(res.text, /data-skin="glass"/);
    assert.match(res.text, /skinGlassBtn/);
    assert.match(res.text, /skinPaperBtn/);
    assert.match(res.text, /id="moreMenuBtn"/);
    assert.match(res.text, /id="moreUnreadDot"/);
    assert.match(res.text, /id="moreMenuDropdown"/);
    assert.match(res.text, /id="openFwHistoryBtn"/);
    assert.match(res.text, /id="fwHistoryMenuDot"/);
    assert.match(res.text, /id="fwHistoryModal"/);
    assert.match(res.text, /id="fwHistoryLoadMoreBtn"/);
    assert.match(res.text, /fwAllowConfirmPanel/);
    assert.match(res.text, /fwRemoveConfirmPanel/);
    assert.match(res.text, /fwElevationBox/);
    assert.match(res.text, /\/__agent_pocket\/setup\/firewall/);
    assert.match(res.text, /\/__agent_pocket\/setup\/firewall\/history/);
    assert.match(res.text, /\/__agent_pocket\/setup\/firewall\/history\/seen/);
    assert.match(res.text, /--modal-backdrop-blur:\s*none;/);
    assert.match(res.text, /demo-note/);
    assert.match(res.text, /#F6F1E5/i);
    assert.match(res.text, /#040812/i);

    // Inline script must parse cleanly and maintain 100% ZH/EN key parity with zero CJK in EN.
    const scriptMatch = /<script>([\s\S]*?)<\/script>/.exec(res.text);
    assert.ok(scriptMatch, "HTML shell must include inline script");
    assert.doesNotThrow(() => new Function(scriptMatch[1]), "inline script must parse cleanly");
    const i18nMatch = /const I18N = (\{[\s\S]*?\n  \});/.exec(scriptMatch[1]);
    assert.ok(i18nMatch, "inline script must define I18N table");
    const i18n = new Function(`return ${i18nMatch[1]}`)();
    assert.deepEqual(Object.keys(i18n.zh).sort(), Object.keys(i18n.en).sort());
    for (const reqKey of [
      "moreMenu",
      "fwHistoryMenu",
      "fwHistoryTitle",
      "fwHistorySubtitle",
      "fwHistoryLoading",
      "fwHistoryUnavailable",
      "fwHistoryUnobserved",
      "fwHistoryEmpty",
      "fwHistoryRestoreTip",
      "fwHistoryKindAllow",
      "fwHistoryKindBlock",
      "fwHistoryStateAllowActive",
      "fwHistoryStateAllowInactive",
      "fwHistoryStateBlockActive",
      "fwHistoryStateBlockInactive",
      "fwHistoryCopyRestore",
      "fwHistoryLoadMore",
    ]) {
      assert.ok(typeof i18n.zh[reqKey] === "string" && i18n.zh[reqKey].length > 0, `ZH key ${reqKey} required`);
      assert.ok(typeof i18n.en[reqKey] === "string" && i18n.en[reqKey].length > 0, `EN key ${reqKey} required`);
    }
    for (const [k, val] of Object.entries(i18n.en)) {
      assert.doesNotMatch(String(val), /[\u3400-\u9fff]/, `EN key ${k} must contain zero Chinese characters`);
    }
  }
});

test("Setup UI script: local services, firewall history and SSH access approval", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t);
  const htmlRes = await rawLoopbackRequest({ port, path: "/setup" });
  assert.equal(htmlRes.status, 200);
  const scriptMatch = /<script>([\s\S]*?)<\/script>/.exec(htmlRes.text);
  assert.ok(scriptMatch);

  // Extract all id="..." attributes from the rendered HTML to instantiate minimal DOM nodes.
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
    const el = {
      tagName: tag.toUpperCase(),
      id,
      className: "",
      classList: makeClassList(),
      children: [],
      dataset: {},
      style: {},
      value: "",
      title: "",
      disabled: false,
      focused: false,
      get textContent() {
        if (this.children.length === 0) return _textContent;
        return _textContent + this.children.map((c) => c.textContent).join("");
      },
      set textContent(v) {
        _textContent = String(v ?? "");
        this.children = [];
      },
      setAttribute(k, v) { attrs.set(k, String(v)); },
      getAttribute(k) { return attrs.get(k) ?? null; },
      appendChild(child) { this.children.push(child); return child; },
      append(...nodes) { for (const n of nodes) this.children.push(n); },
      addEventListener(type, fn) {
        if (!listeners.has(type)) listeners.set(type, []);
        listeners.get(type).push(fn);
      },
      dispatch(type, event = {}) {
        const evt = {
          target: el,
          preventDefault() {},
          stopPropagation() { this._stopped = true; },
          ...event,
        };
        for (const fn of listeners.get(type) || []) fn(evt);
        return evt;
      },
      focus() { this.focused = true; },
      select() {},
      remove() {},
    };
    return el;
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

  const docListeners = new Map();
  const fakeDocument = {
    title: "",
    documentElement: makeEl("html"),
    body: makeEl("body"),
    getElementById: (id) => {
      if (!byId.has(id)) byId.set(id, makeEl("div", id));
      return byId.get(id);
    },
    createElement: (tag) => makeEl(tag),
    createElementNS: (_ns, tag) => makeEl(tag),
    querySelector: () => null,
    querySelectorAll: () => [],
    addEventListener: (type, fn) => {
      if (!docListeners.has(type)) docListeners.set(type, []);
      docListeners.get(type).push(fn);
    },
    dispatch: (type, event = {}) => {
      const evt = { preventDefault() {}, stopPropagation() {}, ...event };
      for (const fn of docListeners.get(type) || []) fn(evt);
      return evt;
    },
    execCommand: () => true,
  };

  const calls = [];
  const terminalRequest = {
    gatewayId: "11111111-2222-4333-8444-555555555555", name: "Office Desktop",
    ip: "100.99.1.2", fingerprint: "SHA256:fixture", accepted: false,
  };
  const terminalRequests = [];
  let historyMode = "page1";
  let renderedCountWhenSeenCalled = -1;

  async function fakeFetch(url, opts = {}) {
    const method = opts.method || "GET";
    const parsedBody = opts.body ? JSON.parse(opts.body) : undefined;
    calls.push({ method, url, headers: opts.headers || {}, body: parsedBody });

    if (url === "/__agent_pocket/setup/terminal") {
      if (parsedBody?.action === "request") return {ok:true,json:async()=>({ok:true,status:"waiting_for_local_approval"})};
      return { ok: true, json: async () => method === "POST"
        ? { ok: true, code: "CONFIGURED" }
        : { ok: true, account: "Riley", administrator: true, requests: structuredClone(terminalRequests) } };
    }
    if (url === "/__agent_pocket/setup/peers") {
      return {ok:true, json:async()=>({ok:true, peers:[{name:"Office Desktop",gatewayId:"11111111-2222-4333-8444-555555555555"}]})};
    }
    if (url === "/__agent_pocket/setup/state") {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          ok: true,
          version: "0.1.0-test",
          bindHost: "0.0.0.0",
          port: 8899,
          configPath: "D:/tmp/gateway.json",
          configWritable: true,
          addresses: [{ ip: "10.0.0.42", kind: "lan", primary: true, recommended: true, labelZh: "局域网", labelEn: "LAN" }],
          defaultAddress: "10.0.0.42",
          pairing: { appKey: INITIAL_APP_KEY, appKeyMasked: "K9x2••••dG2s", defaultAddress: "10.0.0.42", pairUri: "agentpocket://pair?v=1", svg: "" },
          firewall: { supported: true, port: 8899, status: "allowed", managedRulePresent: true, portAllowed: true, blockingRules: [] },
          firewallHistory: { available: true, observed: true, revision: 7, seenRevision: 5, hasUnread: true },
          sshSetup: { state: "missing" },
          browserBridge: { label: "AI Studio", configured: false, dynamic: false, adapterLoaded: false, browserConnected: false, restartRequired: false,
            commands: { build: "build command", launch: "launch command" } },
          adapters: [],
          fields: [],
          config: { host: "0.0.0.0", port: 8899 },
          restartRequired: false,
        }),
      };
    }

    if (url === "/__agent_pocket/setup/browser-bridge") {
      return { ok: true, json: async () => ({ configured: parsedBody.enabled, dynamic: parsedBody.enabled,
        restartReasons: parsedBody.enabled ? ["browserBridge"] : [] }) };
    }

    if (url === "/__agent_pocket/setup/firewall/history") {
      if (historyMode === "unavailable") {
        return {
          ok: false,
          status: 503,
          json: async () => ({ available: false, error: "HISTORY_UNAVAILABLE", observed: false }),
        };
      }
      if (historyMode === "unobserved") {
        return {
          ok: true,
          status: 200,
          json: async () => ({
            available: true,
            observed: false,
            revision: 7,
            seenRevision: 7,
            hasUnread: false,
            nextBefore: null,
            entries: [
              { id: 7, kind: "allow", port: 8899, name: "Pocket Cove Gateway 8899", active: true, observedAt: "2026-12-02T07:00:00.000Z", restoreCommand: null },
            ],
          }),
        };
      }
      if (historyMode === "empty") {
        return {
          ok: true,
          status: 200,
          json: async () => ({
            available: true,
            observed: true,
            revision: 0,
            seenRevision: 0,
            hasUnread: false,
            nextBefore: null,
            entries: [],
          }),
        };
      }
      return {
        ok: true,
        status: 200,
        json: async () => ({
          available: true,
          observed: true,
          revision: 7,
          seenRevision: 5,
          hasUnread: true,
          nextBefore: 6,
          entries: [
            {
              id: 7,
              kind: "allow",
              port: 8899,
              name: "Pocket Cove Gateway 8899",
              active: true,
              observedAt: "2026-12-02T07:00:00.000Z",
              restoreCommand: 'netsh advfirewall firewall delete rule name="Pocket Cove Gateway 8899" dir=in protocol=TCP localport=8899',
            },
            {
              id: 6,
              kind: "block",
              port: 8899,
              name: "Custom Block Rule",
              active: false,
              observedAt: "2026-12-02T06:30:00.000Z",
              restoreCommand: null,
            },
          ],
        }),
      };
    }

    if (url === "/__agent_pocket/setup/firewall/history?before=6") {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          available: true,
          observed: true,
          revision: 7,
          seenRevision: 7,
          hasUnread: false,
          nextBefore: null,
          entries: [
            {
              id: 5,
              kind: "block",
              port: 8899,
              name: "Tailscale Block",
              active: true,
              observedAt: "2026-12-02T06:00:00.000Z",
              restoreCommand: 'netsh advfirewall firewall set rule name="Tailscale Block" dir=in new enable=yes',
            },
          ],
        }),
      };
    }

    if (url === "/__agent_pocket/setup/firewall/history/seen") {
      renderedCountWhenSeenCalled = byId.get("fwHistoryList").children.length;
      return {
        ok: true,
        status: 200,
        json: async () => ({
          available: true,
          revision: 7,
          seenRevision: parsedBody.revision,
          hasUnread: false,
        }),
      };
    }

    throw new Error("unexpected fetch: " + method + " " + url);
  }

  const store = new Map([["pocket_cove_setup_lang", "zh"]]);
  const sessionStore = new Map([["pocket_cove_setup_token:http://127.0.0.1:8899", setupToken]]);
  const makeStorage = (m) => ({
    getItem: (k) => (m.has(k) ? m.get(k) : null),
    setItem: (k, v) => m.set(k, String(v)),
    removeItem: (k) => m.delete(k),
  });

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
    setTimeout,
    clearTimeout,
  );

  // Flush microtasks for initial loadState()
  await new Promise((r) => setTimeout(r, 20));

  assert.equal(byId.get("peerTile")?.classList.contains("hidden"), false);
  assert.equal(byId.get("peerNames").textContent, "Office Desktop");
  assert.equal(byId.get("sshSetupTile")?.classList.contains("hidden"), false);
  assert.equal(byId.get("sshStatus").textContent, "未安装");
  assert.equal(byId.get("sshWindowsSettings").href, "ms-settings:optionalfeatures");
  assert.equal(byId.get("studioToggleBtn").textContent, "启用");
  assert.equal(byId.get("studioCommands").classList.contains("hidden"), true);
  byId.get("studioToggleBtn").dispatch("click");
  await new Promise(r => setImmediate(r));
  assert.deepEqual(calls.find(c => c.url.endsWith("/browser-bridge")).body, { enabled: true });
  assert.equal(byId.get("studioStatus").textContent, "已配置 · 网关未加载");
  assert.equal(byId.get("studioRestart").classList.contains("hidden"), false);
  assert.equal(byId.get("studioLaunchCommand").textContent, "launch command");
  assert.equal(byId.get("studioCommands").classList.contains("hidden"), false);
  byId.get("langBtn").dispatch("click");
  assert.equal(byId.get("studioToggleBtn").textContent, "Disable");
  assert.equal(byId.get("sshStatus").textContent, "Not installed");
  byId.get("langBtn").dispatch("click");

  // 1. Initial load shows More button & unread dots, and NEVER calls /seen.
  assert.equal(byId.get("moreMenuWrap").classList.contains("hidden"), false);
  assert.equal(byId.get("moreUnreadDot").classList.contains("hidden"), false);
  assert.equal(byId.get("fwHistoryMenuDot").classList.contains("hidden"), false);
  assert.equal(calls.some((c) => c.url.includes("/seen")), false, "GET /state must never consume unread badge");

  // 2. Open More dropdown and click Firewall History.
  byId.get("moreMenuBtn").dispatch("click");
  assert.equal(byId.get("moreMenuDropdown").classList.contains("hidden"), false);
  byId.get("openFwHistoryBtn").dispatch("click");
  assert.equal(byId.get("moreMenuDropdown").classList.contains("hidden"), true);
  assert.equal(byId.get("fwHistoryModal").classList.contains("hidden"), false);

  await new Promise((r) => setTimeout(r, 20));

  // 3. Verify list rendered BEFORE /seen was posted, and unread dots cleared after /seen.
  const listEl = byId.get("fwHistoryList");
  assert.equal(listEl.children.length, 2);
  assert.equal(renderedCountWhenSeenCalled, 2, "POST /seen must fire only after list entries are rendered");
  const seenCall = calls.find((c) => c.url === "/__agent_pocket/setup/firewall/history/seen");
  assert.ok(seenCall);
  assert.equal(seenCall.method, "POST");
  assert.deepEqual(seenCall.body, { revision: 7 });
  assert.equal(seenCall.headers["X-Pocket-Setup-Token"], setupToken);
  assert.equal(byId.get("moreUnreadDot").classList.contains("hidden"), true);
  assert.equal(byId.get("fwHistoryMenuDot").classList.contains("hidden"), true);

  // Entry 0 has restoreCommand (3 children: top, name, cmdRow); Entry 1 has null restoreCommand (2 children: top, name).
  assert.equal(listEl.children[0].children.length, 3);
  assert.match(listEl.children[0].textContent, /端口放行/);
  assert.match(listEl.children[0].textContent, /当前生效/);
  assert.match(listEl.children[0].textContent, /复制恢复命令/);
  assert.equal(listEl.children[1].children.length, 2, "null restoreCommand must hide command box and copy button");
  assert.match(listEl.children[1].textContent, /拦截规则已停用/);
  assert.match(listEl.children[1].textContent, /已恢复拦截/);
  assert.equal(byId.get("fwHistoryRestoreTip").classList.contains("hidden"), false);

  // 4. Pagination loads next page and hides footer when nextBefore is null.
  assert.equal(byId.get("fwHistoryFoot").classList.contains("hidden"), false);
  byId.get("fwHistoryLoadMoreBtn").dispatch("click");
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(listEl.children.length, 3);
  assert.match(listEl.children[2].textContent, /当前停用中/);
  assert.equal(byId.get("fwHistoryFoot").classList.contains("hidden"), true);

  // 5. Switching to English updates modal text with zero Chinese characters.
  byId.get("langBtn").dispatch("click");
  assert.doesNotMatch(byId.get("fwHistoryTitle").textContent, /[\u3400-\u9fff]/);
  assert.doesNotMatch(byId.get("fwHistorySubtitle").textContent, /[\u3400-\u9fff]/);
  assert.doesNotMatch(byId.get("fwHistoryRestoreTip").textContent, /[\u3400-\u9fff]/);
  assert.doesNotMatch(listEl.children[0].textContent, /[\u3400-\u9fff]/);
  assert.match(listEl.children[0].textContent, /Port Allow/);
  assert.match(listEl.children[0].textContent, /Copy restore command/);

  // 6. Escape closes modal and restores focus to More button.
  fakeDocument.dispatch("keydown", { key: "Escape" });
  assert.equal(byId.get("fwHistoryModal").classList.contains("hidden"), true);
  assert.equal(byId.get("moreMenuBtn").focused, true);

  // 7. Degraded states: observed === false hides restore commands & shows notice.
  historyMode = "unobserved";
  byId.get("openFwHistoryBtn").dispatch("click");
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(byId.get("fwHistoryNotice").classList.contains("hidden"), false);
  assert.equal(byId.get("fwHistoryRestoreTip").classList.contains("hidden"), true);
  assert.equal(byId.get("fwHistoryList").children[0].children.length, 2);

  // 8. Degraded states: available === false (503) shows unavailable notice without calling /seen.
  const seenCountBefore = calls.filter((c) => c.url.includes("/seen")).length;
  historyMode = "unavailable";
  byId.get("openFwHistoryBtn").dispatch("click");
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(byId.get("fwHistoryEmpty").classList.contains("hidden"), false);
  assert.match(byId.get("fwHistoryEmpty").textContent, /unavailable/i);
  assert.equal(calls.filter((c) => c.url.includes("/seen")).length, seenCountBefore);

  // 9. Empty state shows empty message cleanly.
  historyMode = "empty";
  byId.get("openFwHistoryBtn").dispatch("click");
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(byId.get("fwHistoryEmpty").classList.contains("hidden"), false);
  assert.match(byId.get("fwHistoryEmpty").textContent, /No firewall changes/i);
  byId.get("fwHistoryCloseBtn").dispatch("click");

  // A newly discovered PC needs explicit approval to use the current administrator account.
  assert.equal(byId.get("terminalConsent").classList.contains("hidden"), true);
  terminalRequests.push(terminalRequest);
  byId.get("refreshBtn").dispatch("click");
  await new Promise(r => setImmediate(r));
  assert.equal(byId.get("terminalConsent").classList.contains("hidden"), false);
  assert.match(byId.get("terminalAccount").textContent, /Riley/);
  const requests = byId.get("terminalRequests");
  assert.match(requests.textContent, /Office Desktop/);
  assert.ok(requests.textContent.includes(terminalRequest.ip));
  const descendants = node => node.children.flatMap(child => [child, ...descendants(child)]);
  const consent = descendants(requests).find(el => el.type === "checkbox");
  const allow = descendants(requests).find(el => el.tagName === "BUTTON");
  assert.equal(consent.checked, false);
  assert.equal(allow.disabled, true);
  consent.checked = true;
  consent.dispatch("change");
  assert.equal(allow.disabled, false);
  const approvals = () => calls.filter(c => c.url.endsWith("/terminal") && c.method === "POST");
  assert.equal(approvals().length, 0);
  allow.dispatch("click");
  await new Promise(r => setImmediate(r));
  assert.equal(approvals().length, 1);
  assert.deepEqual(approvals()[0].body, {
    gatewayId: terminalRequest.gatewayId, fingerprint: terminalRequest.fingerprint, account: "Riley", administrator: true,
  });
  assert.match(requests.textContent, /Authorized/);
  assert.equal(descendants(requests).some(el => el.tagName === "BUTTON"), false);
  const reverse = byId.get("terminalReverse");
  assert.match(reverse.textContent,/This PC → Office Desktop/);
  assert.match(requests.textContent,/Office Desktop → This PC/);
  descendants(reverse).find(el => el.tagName === "BUTTON").dispatch("click");
  await new Promise(r => setImmediate(r));
  assert.deepEqual(approvals()[1].body,{action:"request",gatewayId:terminalRequest.gatewayId});
  assert.match(reverse.textContent,/other PC/);
  assert.match(requests.textContent,/Authorized/);
});
