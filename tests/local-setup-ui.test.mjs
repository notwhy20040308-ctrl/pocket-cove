import assert from "node:assert/strict";
import { EventEmitter, once } from "node:events";
import { existsSync } from "node:fs";
import { mkdir, mkdtemp, readdir, readFile, rm, writeFile } from "node:fs/promises";
import { createServer, request as httpRequest } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { createAgentControl } from "../gateway/create-agent-control.mjs";
import { readConfig } from "../gateway/config.mjs";
import { localSetupUiRoutes } from "../gateway/http/local-setup-ui.mjs";
import { HttpError } from "../gateway/shared/common.mjs";
import {
  applyFirewallAction,
  defaultSetupProvider,
  enumerateSetupAddresses,
  inspectFirewallStatus,
  localizeAdapterStatus,
  renderQrSvg,
  runSetupDiagnostics,
} from "../gateway/tools/setup/setup-provider.mjs";
import { openBrowserUrl, parseUpArgs, runUp } from "../gateway/tools/setup/up.mjs";

const INITIAL_APP_KEY = "K9x2mP8qR4vW7nB1yT5cH3jF6zL0dG2s";
const CONTROL_TOKEN = "a".repeat(32) + "0123456789abcdef";

function rawLoopbackRequest({ port, method = "GET", path, headers = {}, body }) {
  return new Promise((resolve, reject) => {
    const payload = body === undefined ? null : Buffer.from(typeof body === "string" ? body : JSON.stringify(body), "utf8");
    const reqHeaders = {
      Connection: "close",
      ...headers,
      ...(payload !== null && !Object.keys(headers).some((k) => k.toLowerCase() === "content-length")
        ? { "Content-Length": payload.length }
        : {}),
    };
    const req = httpRequest(
      {
        hostname: "127.0.0.1",
        port,
        method,
        path,
        headers: reqHeaders,
      },
      (res) => {
        const chunks = [];
        res.on("data", (c) => chunks.push(c));
        res.on("end", () => {
          const text = Buffer.concat(chunks).toString("utf8");
          let parsed = null;
          try { parsed = JSON.parse(text); } catch { /* non-JSON */ }
          resolve({ status: res.statusCode ?? 0, headers: res.headers, text, json: parsed });
        });
      },
    );
    req.on("error", reject);
    if (payload !== null) req.write(payload);
    req.end();
  });
}

function mockResponse() {
  const headers = {};
  return {
    statusCode: 0,
    headers,
    body: "",
    setHeader(name, value) { headers[name.toLowerCase()] = value; },
    removeHeader(name) { delete headers[name.toLowerCase()]; },
    writeHead(status, extra = {}) {
      this.statusCode = status;
      for (const [k, v] of Object.entries(extra)) headers[k.toLowerCase()] = v;
      return this;
    },
    end(chunk = "") {
      this.body += Buffer.isBuffer(chunk) ? chunk.toString("utf8") : String(chunk);
      return this;
    },
  };
}

async function startIsolatedGateway(t, { withConfigFile = true, customSetupProvider } = {}) {
  const dir = await mkdtemp(join(tmpdir(), "pocket-cove-setup-ui-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));

  const stateDir = join(dir, "runtime");
  await mkdir(stateDir, { recursive: true });
  const configPath = join(dir, "gateway.json");
  const initialDiskConfig = {
    host: "127.0.0.1",
    port: 8899,
    appKey: INITIAL_APP_KEY,
    runtimeDirectory: "runtime",
    customAdvancedFlag: { preserved: true, count: 42 },
    allowedOrigins: ["https://keep-untouched.example"],
    projectPeers: {},
    customAliases: {},
  };
  if (withConfigFile) {
    await writeFile(configPath, JSON.stringify(initialDiskConfig, null, 2) + "\n", "utf8");
  }

  const baseConfig = withConfigFile
    ? await readConfig(configPath)
    : {
        host: "127.0.0.1",
        port: 0,
        appKey: INITIAL_APP_KEY,
        stateDir,
        attachmentsDirectory: join(dir, "attachments"),
        defaultWorkspaces: [],
        projectPeers: {},
        customAliases: {},
        codexExe: process.execPath,
        codexHome: join(dir, "codex-home"),
        antigravityBrain: join(dir, "agy-brain"),
        antigravityUsageSnapshot: null,
        lumiBaseUrl: "http://127.0.0.1:1",
        lumiDatabase: join(dir, "unused.sqlite"),
      };

  const config = {
    ...baseConfig,
    controlToken: CONTROL_TOKEN,
    codexHome: join(dir, "codex-home"),
    antigravityBrain: join(dir, "agy-brain"),
    antigravityUsageSnapshot: null,
    lumiBaseUrl: "http://127.0.0.1:1",
    lumiDatabase: join(dir, "unused.sqlite"),
  };

  const setupProvider = customSetupProvider ?? {
    ...defaultSetupProvider,
    enumerateAddresses: (opts) => defaultSetupProvider.enumerateAddresses({
      ...opts,
      ifaces: {
        "Wi-Fi": [{ address: "192.168.1.42", family: "IPv4", internal: false }],
        "Tailscale": [{ address: "100.88.12.34", family: "IPv4", internal: false }],
      },
    }),
    runDiagnostics: async ({ port }) => ({
      ok: true,
      checkedAt: "2026-12-02T03:00:00.000Z",
      status: "PASS",
      checks: [
        { id: "gateway", name: "Gateway", status: "pass", rawStatus: "PASS", summary: `Healthy on ${port}` },
        { id: "codex", name: "Codex", status: "pass", rawStatus: "PASS", summary: "Ready" },
        { id: "antigravity", name: "Antigravity", status: "skipped", rawStatus: "SKIPPED", summary: "Not active" },
      ],
    }),
    inspectFirewall: async ({ port }) => ({
      supported: true,
      platform: "win32",
      port,
      status: "not_allowed",
      ruleName: `Pocket Cove Gateway ${port}`,
      managedRulePresent: false,
      portAllowed: false,
      customBlockNotice: false,
      command: `netsh advfirewall firewall add rule name="Pocket Cove Gateway ${port}" dir=in action=allow protocol=TCP localport=${port}`,
      removeCommand: `netsh advfirewall firewall delete rule name="Pocket Cove Gateway ${port}"`,
    }),
    applyFirewall: async ({ action, port }) => ({
      applied: true,
      needsElevation: false,
      command: action === "allow"
        ? `netsh advfirewall firewall add rule name="Pocket Cove Gateway ${port}" dir=in action=allow protocol=TCP localport=${port}`
        : `netsh advfirewall firewall delete rule name="Pocket Cove Gateway ${port}"`,
      firewall: {
        supported: true,
        platform: "win32",
        port,
        status: action === "allow" ? "allowed" : "not_allowed",
        ruleName: `Pocket Cove Gateway ${port}`,
        managedRulePresent: action === "allow",
        portAllowed: action === "allow",
        customBlockNotice: false,
        command: `netsh advfirewall firewall add rule name="Pocket Cove Gateway ${port}" dir=in action=allow protocol=TCP localport=${port}`,
        removeCommand: `netsh advfirewall firewall delete rule name="Pocket Cove Gateway ${port}"`,
      },
    }),
  };

  const gw = await createAgentControl(config, { setupProvider });
  gw.server.listen(0, "127.0.0.1");
  await once(gw.server, "listening");
  t.after(async () => {
    gw.server.closeAllConnections();
    await gw.close();
  });

  const port = gw.server.address().port;
  return { dir, configPath, initialDiskConfig, config, gw, port, setupToken: gw.setupToken };
}

test("Setup firewall history reconciles manual changes, old ports and unread revisions over authenticated HTTP", async t => {
  const rule = (name, enabled, action, localPort) => [
    "Rule Name: " + name, "Enabled: " + enabled, "Direction: In",
    "Protocol: TCP", "LocalPort: " + localPort, "Action: " + action,
  ].join("\n");
  let blocked = true;
  let collision = false;
  let unreadable = false;
  let allow = false;
  const provider = {...defaultSetupProvider, inspectFirewall: ({port}) => inspectFirewallStatus({
    port, platform:"win32", execFileImpl:async () => {
      if (unreadable) throw Error("offline");
      return [
        rule("AgentPocket Gateway 8900", "Yes", "Allow", 8900),
        rule("Tailscale QA", blocked ? "Yes" : "No", "Block", port),
        collision ? rule("Tailscale QA", "Yes", "Allow", port) : "",
        allow ? rule("Pocket Cove Gateway 8901", "Yes", "Allow", 8901) : "",
        rule("Unrelated disabled rule", "No", "Block", port),
      ].join("\n");
    },
  })};
  const {port, setupToken} = await startIsolatedGateway(t, {customSetupProvider:provider});
  const path = "/__agent_pocket/setup/firewall/history";
  const headers = {"X-Pocket-Setup-Token":setupToken};
  const get = () => rawLoopbackRequest({port,path,headers}).then(r => r.json);
  const seen = revision => rawLoopbackRequest({port,path:path+"/seen",headers,method:"POST",body:{revision}}).then(r => r.json);
  assert.equal((await rawLoopbackRequest({port,path})).status,401);
  const first = await get();
  assert.equal(first.entries.length,1);
  assert.equal(first.entries[0].port,8900);
  assert.match(first.entries[0].restoreCommand,/delete rule.*dir=in protocol=TCP localport=8900$/);
  assert.equal((await get()).revision,first.revision);
  blocked = false;
  const disabled = await get();
  assert.equal(disabled.entries[0].kind,"block");
  assert.match(disabled.entries[0].restoreCommand,/new enable=yes$/);
  assert.equal((await seen(first.revision)).hasUnread,true);
  assert.equal((await seen(disabled.revision)).hasUnread,false);
  allow = true;
  collision = true;
  const another = await get();
  assert.equal(another.hasUnread,true);
  assert.equal(another.entries.find(row => row.kind === "block").restoreCommand,null);
  assert.equal(another.entries[0].port,8901);
  unreadable = true;
  const offline = await get();
  assert.equal(offline.revision,another.revision);
  assert.equal(offline.observed,false);
  assert.ok(offline.entries.every(row => row.restoreCommand === null));
});

test("Local setup launches Codex or restores its shortcut only on authenticated same-origin actions", async t => {
  const calls = [];
  const provider = {...defaultSetupProvider, desktopEntry:async (action, path) => {
    calls.push({action,path});
    return {ok:true, code:action === "open" ? "OPEN_REQUESTED" : "SHORTCUT_READY"};
  }};
  const {port, setupToken, configPath} = await startIsolatedGateway(t, {customSetupProvider:provider});
  const base = "/__agent_pocket/setup/desktop/";
  const headers = {"X-Pocket-Setup-Token":setupToken};
  const request = (name, options) => rawLoopbackRequest({port,path:base+name,headers,method:"POST",body:{},...options});
  assert.equal((await request("open",{headers:{}})).status,401);
  assert.equal((await request("open",{headers:{...headers,Origin:"https://other.invalid"}})).status,403);
  assert.equal((await request("open",{method:"GET",body:undefined})).status,405);
  assert.equal((await request("open",{body:{command:"custom"}})).status,422);
  assert.deepEqual(calls,[]);
  assert.equal((await request("shortcut")).json.code,"SHORTCUT_READY");
  assert.equal((await request("open")).json.code,"OPEN_REQUESTED");
  assert.deepEqual(calls,[{action:"ensure",path:configPath},{action:"open",path:configPath}]);
});

test("Security: non-loopback remote addresses are rejected with 403 LOCAL_SETUP_REQUIRED on HTML and API", async () => {
  const setupToken = "b".repeat(64);
  const route = localSetupUiRoutes({
    config: { host: "0.0.0.0", port: 8899, appKey: INITIAL_APP_KEY, controlToken: CONTROL_TOKEN },
    setupToken,
  });

  for (const remoteAddress of ["192.168.1.99", "10.0.0.5", "100.88.1.2", "::ffff:192.168.1.99", "2001:db8::1"]) {
    for (const [method, path] of [
      ["GET", "/setup"],
      ["GET", "/setup/"],
      ["GET", "/__agent_pocket/setup/state"],
      ["POST", "/__agent_pocket/setup/config"],
      ["POST", "/__agent_pocket/setup/firewall"],
    ]) {
      const req = {
        method,
        headers: {
          host: "127.0.0.1:8899",
          "x-pocket-setup-token": setupToken,
        },
        socket: { remoteAddress, localPort: 8899 },
      };
      await assert.rejects(
        route(req, mockResponse(), new URL("http://127.0.0.1:8899" + path)),
        (err) => err instanceof HttpError && err.status === 403 && err.code === "LOCAL_SETUP_REQUIRED",
        `expected 403 LOCAL_SETUP_REQUIRED for ${remoteAddress} ${method} ${path}`,
      );
    }
  }
});

test("Security: DNS-rebinding Host guard rejects foreign hosts/ports with 403 INVALID_LOCAL_HOST", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t);

  for (const badHost of [
    `evil.example:${port}`,
    `192.168.99.6:${port}`,
    `127.0.0.1.evil.example:${port}`,
    `localhost:${port === 65535 ? 65534 : port + 1}`,
    "evil.example",
  ]) {
    const htmlRes = await rawLoopbackRequest({ port, path: "/setup", headers: { Host: badHost } });
    assert.equal(htmlRes.status, 403, `GET /setup with Host=${badHost} must be 403`);
    assert.equal(htmlRes.json?.code, "INVALID_LOCAL_HOST");

    const apiRes = await rawLoopbackRequest({
      port,
      path: "/__agent_pocket/setup/state",
      headers: { Host: badHost, "X-Pocket-Setup-Token": setupToken },
    });
    assert.equal(apiRes.status, 403, `GET state with Host=${badHost} must be 403`);
    assert.equal(apiRes.json?.code, "INVALID_LOCAL_HOST");
  }

  for (const goodHost of [`127.0.0.1:${port}`, `localhost:${port}`, `LOCALHOST:${port}`, `[::1]:${port}`, "127.0.0.1", "localhost", "[::1]"]) {
    const okRes = await rawLoopbackRequest({ port, path: "/setup", headers: { Host: goodHost } });
    assert.equal(okRes.status, 200, `GET /setup with valid Host=${goodHost} must succeed`);
  }
});

test("Security: setup API requires valid setupToken or controlToken and rejects bad Origin/Sec-Fetch-Site on POST", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t);

  for (const [method, path] of [
    ["GET", "/__agent_pocket/setup/state"],
    ["GET", "/__agent_pocket/setup/qr"],
    ["POST", "/__agent_pocket/setup/config"],
    ["POST", "/__agent_pocket/setup/rotate-key"],
    ["POST", "/__agent_pocket/setup/firewall"],
    ["POST", "/__agent_pocket/setup/sentinel"],
  ]) {
    const missing = await rawLoopbackRequest({ port, method, path, body: method === "POST" ? {} : undefined });
    assert.equal(missing.status, 401, `missing token on ${method} ${path} must be 401`);
    assert.equal(missing.json?.code, "LOCAL_SETUP_AUTH_REQUIRED");

    const wrong = await rawLoopbackRequest({
      port,
      method,
      path,
      headers: { "X-Pocket-Setup-Token": "wrong-token-value" },
      body: method === "POST" ? {} : undefined,
    });
    assert.equal(wrong.status, 401, `wrong token on ${method} ${path} must be 401`);
    assert.equal(wrong.json?.code, "LOCAL_SETUP_AUTH_REQUIRED");
  }

  // X-Pocket-Control fallback also authenticates setup endpoints.
  const viaControl = await rawLoopbackRequest({
    port,
    path: "/__agent_pocket/setup/state",
    headers: { "X-Pocket-Control": CONTROL_TOKEN },
  });
  assert.equal(viaControl.status, 200);
  assert.equal(viaControl.json?.ok, true);

  // Bad Origin / Sec-Fetch-Site headers on POST must be rejected with 403.
  for (const badHeaders of [
    { Origin: "https://evil.example" },
    { Origin: `http://192.168.99.6:${port}` },
    { Origin: "null" },
    { Origin: `http://127.0.0.1:${port === 65535 ? 65534 : port + 1}` },
    { "Sec-Fetch-Site": "cross-site" },
  ]) {
    const res = await rawLoopbackRequest({
      port,
      method: "POST",
      path: "/__agent_pocket/setup/config",
      headers: { "X-Pocket-Setup-Token": setupToken, "Content-Type": "application/json", ...badHeaders },
      body: { host: "127.0.0.1", port: 8899 },
    });
    assert.equal(res.status, 403, `POST config with ${JSON.stringify(badHeaders)} must be 403`);
    assert.equal(res.json?.code, "INVALID_LOCAL_ORIGIN");
  }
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
    assert.ok(!res.text.includes("\u638c\u6e7e"), "HTML shell must use Pocket Cove uniformly without \u638c\u6e7e");
    assert.ok(!/\u9732\u7c73|\x6c\x75\x6d\x69/i.test(res.text), "HTML shell must not contain legacy names");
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

test("Setup API: state & qr return valid vector SVG QR and exact agentpocket://pair URI", async (t) => {
  const { port, setupToken, configPath } = await startIsolatedGateway(t);

  const stateRes = await rawLoopbackRequest({
    port,
    path: "/__agent_pocket/setup/state",
    headers: { "X-Pocket-Setup-Token": setupToken },
  });
  assert.equal(stateRes.status, 200);
  assert.equal(stateRes.headers["cache-control"], "no-store");
  assert.equal(stateRes.headers["x-frame-options"], "DENY");
  assert.equal(stateRes.headers["access-control-allow-origin"], undefined);

  const state = stateRes.json;
  assert.equal(state.ok, true);
  assert.equal(state.port, port);
  assert.equal(state.configPath, configPath);
  assert.equal(state.configWritable, true);
  assert.equal(state.restartRequired, false);
  assert.equal(state.firewall.supported, true);
  assert.equal(state.firewall.port, port);
  assert.equal(state.firewall.ruleName, `Pocket Cove Gateway ${port}`);
  assert.equal(state.firewall.portAllowed, false);
  assert.ok(Array.isArray(state.addresses) && state.addresses.length >= 3);
  assert.ok(state.addresses.some((a) => a.ip === "192.168.1.42" && a.kind === "lan"));
  assert.ok(state.addresses.some((a) => a.ip === "100.88.12.34" && a.kind === "tailscale"));
  assert.ok(state.addresses.some((a) => a.ip === "127.0.0.1" && a.kind === "loopback"));
  assert.match(state.pairing.svg, /^<svg[^>]*>.*<path d="M.*<\/svg>$/);
  assert.match(state.pairing.pairUri, /^agentpocket:\/\/pair\?v=1&/);
  const parsedPair = new URL(state.pairing.pairUri);
  assert.equal(parsedPair.searchParams.get("key"), INITIAL_APP_KEY);
  assert.equal(parsedPair.searchParams.get("mode"), "lan");

  const qrRes = await rawLoopbackRequest({
    port,
    path: "/__agent_pocket/setup/qr?address=100.88.12.34",
    headers: { "X-Pocket-Setup-Token": setupToken },
  });
  assert.equal(qrRes.status, 200);
  assert.equal(qrRes.json.address, "100.88.12.34");
  assert.match(qrRes.json.svg, /^<svg[^>]*>.*<\/svg>$/);
  const tsUri = new URL(qrRes.json.pairUri);
  assert.equal(tsUri.searchParams.get("lan"), `http://100.88.12.34:${port}`);
  assert.equal(tsUri.searchParams.get("key"), INITIAL_APP_KEY);

  const badQr = await rawLoopbackRequest({
    port,
    path: "/__agent_pocket/setup/qr?address=" + encodeURIComponent("http://evil.com/x"),
    headers: { "X-Pocket-Setup-Token": setupToken },
  });
  assert.equal(badQr.status, 400);
  assert.equal(badQr.json?.code, "INVALID_ADDRESS");
});

test("Setup API: POST /config atomically saves validated fields, preserves unknown keys, writes .bak, and rejects invalid inputs with 422", async (t) => {
  const { dir, configPath, port, setupToken } = await startIsolatedGateway(t);
  const beforeRaw = await readFile(configPath, "utf8");

  for (const invalidBody of [
    { host: "192.168.1.99", port: 8899 },
    { host: "evil.example", port: 8899 },
    { host: "127.0.0.1", port: 80 },
    { host: "127.0.0.1", port: 70000 },
    { host: "127.0.0.1", port: 8899.5 },
    { host: "127.0.0.1", port: "8899" },
    { documentRoots: [""] },
    { documentRoots: "not-an-array" },
    { codexExe: "bad\nline" },
  ]) {
    const bad = await rawLoopbackRequest({
      port,
      method: "POST",
      path: "/__agent_pocket/setup/config",
      headers: {
        "X-Pocket-Setup-Token": setupToken,
        "Content-Type": "application/json",
        Origin: `http://127.0.0.1:${port}`,
        "Sec-Fetch-Site": "same-origin",
      },
      body: invalidBody,
    });
    assert.equal(bad.status, 422, `expected 422 for ${JSON.stringify(invalidBody)}`);
    assert.equal(bad.json?.code, "INVALID_CONFIG");
  }
  assert.equal(await readFile(configPath, "utf8"), beforeRaw, "invalid saves must leave gateway.json untouched");
  assert.deepEqual((await readdir(dir)).filter((n) => n.includes(".tmp.")), []);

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
      host: "0.0.0.0",
      port: 9123,
      codexExe: "codex",
      documentRoots: ["D:/workspace/demo"],
      apmConnectionFile: "",
    },
  });
  assert.equal(saveRes.status, 200);
  assert.equal(saveRes.json.ok, true);
  assert.equal(saveRes.json.saved, true);
  assert.equal(saveRes.json.restartRequired, true);
  assert.ok(saveRes.json.restartReasons.includes("host"));
  assert.ok(saveRes.json.restartReasons.includes("port"));

  const afterParsed = JSON.parse(await readFile(configPath, "utf8"));
  assert.equal(afterParsed.host, "0.0.0.0");
  assert.equal(afterParsed.port, 9123);
  assert.equal(afterParsed.codexExe, "codex");
  assert.deepEqual(afterParsed.documentRoots, ["D:/workspace/demo"]);
  assert.equal(afterParsed.apmConnectionFile, null);
  assert.equal(afterParsed.appKey, INITIAL_APP_KEY);
  assert.deepEqual(afterParsed.customAdvancedFlag, { preserved: true, count: 42 });
  assert.deepEqual(afterParsed.allowedOrigins, ["https://keep-untouched.example"]);

  assert.equal(existsSync(`${configPath}.bak`), true);
  assert.equal(await readFile(`${configPath}.bak`, "utf8"), beforeRaw);
  assert.deepEqual((await readdir(dir)).filter((n) => n.includes(".tmp.")), []);
});

test("Setup API: POST /config returns 409 CONFIG_PATH_UNAVAILABLE when running without a writable config file", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t, { withConfigFile: false });
  const res = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/config",
    headers: { "X-Pocket-Setup-Token": setupToken, "Content-Type": "application/json" },
    body: { host: "127.0.0.1", port: 8899 },
  });
  assert.equal(res.status, 409);
  assert.equal(res.json?.code, "CONFIG_PATH_UNAVAILABLE");
});

test("Setup API: POST /rotate-key persists atomically, applies live immediately, invalidates old appKey, and returns fresh QR", async (t) => {
  const { configPath, port, setupToken } = await startIsolatedGateway(t);

  const beforeHealth = await rawLoopbackRequest({
    port,
    path: "/api/health?readonly=1",
    headers: { "X-Pocket-App-Key": INITIAL_APP_KEY },
  });
  assert.equal(beforeHealth.status, 200);

  const rotRes = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/rotate-key",
    headers: {
      "X-Pocket-Setup-Token": setupToken,
      "Content-Type": "application/json",
      Origin: `http://127.0.0.1:${port}`,
    },
    body: { address: "192.168.1.42" },
  });
  assert.equal(rotRes.status, 200);
  assert.equal(rotRes.json.ok, true);
  assert.equal(rotRes.json.rotated, true);
  assert.equal(rotRes.json.persisted, true);
  assert.equal(rotRes.json.appliedLive, true);
  assert.equal(rotRes.json.restartRequired, false);
  const newKey = rotRes.json.appKey;
  assert.ok(typeof newKey === "string" && newKey.length >= 32);
  assert.notEqual(newKey, INITIAL_APP_KEY);
  assert.match(rotRes.json.svg, /^<svg[^>]*>.*<\/svg>$/);
  assert.equal(new URL(rotRes.json.pairUri).searchParams.get("key"), newKey);
  assert.equal(new URL(rotRes.json.pairUri).searchParams.get("lan"), `http://192.168.1.42:${port}`);

  const disk = JSON.parse(await readFile(configPath, "utf8"));
  assert.equal(disk.appKey, newKey);
  assert.deepEqual(disk.customAdvancedFlag, { preserved: true, count: 42 });
  assert.equal(existsSync(`${configPath}.bak`), true);

  // Old key must fail immediately; new key must succeed immediately!
  const oldHealth = await rawLoopbackRequest({
    port,
    path: "/api/health?readonly=1",
    headers: { "X-Pocket-App-Key": INITIAL_APP_KEY },
  });
  assert.equal(oldHealth.status, 401);

  const newHealth = await rawLoopbackRequest({
    port,
    path: "/api/health?readonly=1",
    headers: { "X-Pocket-App-Key": newKey },
  });
  assert.equal(newHealth.status, 200);
  assert.equal(newHealth.json?.ok, true);
});

test("Setup API: POST /sentinel returns structured diagnostic checks without leaking secrets", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t);
  const res = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/sentinel",
    headers: {
      "X-Pocket-Setup-Token": setupToken,
      "Content-Type": "application/json",
      Origin: `http://127.0.0.1:${port}`,
    },
    body: {},
  });
  assert.equal(res.status, 200);
  assert.equal(res.json.ok, true);
  assert.ok(typeof res.json.checkedAt === "string");
  assert.ok(Array.isArray(res.json.checks) && res.json.checks.length >= 2);
  assert.equal(res.json.checks[0].id, "gateway");
  assert.equal(res.json.checks[0].status, "pass");
  assert.ok(!res.text.includes(INITIAL_APP_KEY));
  assert.ok(!res.text.includes(setupToken));
});

test("CLI integration: up.mjs prints Local Config UI URL with setupToken and supports --open without PowerShell", async (t) => {
  assert.equal(parseUpArgs(["--open"]).open, true);

  // Verify cross-platform browser opener uses cmd.exe on Windows (never PowerShell), open on macOS, xdg-open on Linux.
  const calls = [];
  const fakeSpawn = (cmd, args) => {
    calls.push([cmd, args]);
    return { unref() {} };
  };
  const validUrl = "http://127.0.0.1:8899/setup#token=" + "f".repeat(64);
  assert.equal(openBrowserUrl(validUrl, { platform: "win32", spawnImpl: fakeSpawn }), true);
  assert.equal(openBrowserUrl(validUrl, { platform: "darwin", spawnImpl: fakeSpawn }), true);
  assert.equal(openBrowserUrl(validUrl, { platform: "linux", spawnImpl: fakeSpawn }), true);
  assert.equal(openBrowserUrl("https://evil.example/setup", { platform: "win32", spawnImpl: fakeSpawn }), false);
  assert.deepEqual(calls, [
    ["cmd.exe", ["/d", "/c", "start", "", validUrl]],
    ["open", [validUrl]],
    ["xdg-open", [validUrl]],
  ]);

  const dir = await mkdtemp(join(tmpdir(), "pocket-cove-up-ui-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));
  const configPath = join(dir, "gateway.json");

  let expectedKey = "";
  const srv = createServer((req, res) => {
    if (req.url === "/api/health" && req.headers["x-pocket-app-key"] === expectedKey) {
      res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({ ok: true, app: "agent-pocket-gateway", version: "0.1.0-test" }));
      return;
    }
    res.writeHead(404).end();
  });
  srv.listen(0, "127.0.0.1");
  await once(srv, "listening");
  t.after(async () => {
    srv.closeAllConnections();
    await new Promise((r) => srv.close(r));
  });
  const port = srv.address().port;

  let attempts = 0;
  let capturedEnvToken = "";
  const openedUrls = [];
  const out = [];
  const session = await runUp(
    {
      configPath,
      port,
      open: true,
      ifaces: { Ethernet: [{ address: "192.168.50.10", family: "IPv4", internal: false }] },
    },
    {
      pollIntervalMs: 10,
      checkPort: async () => true,
      isTTY: true,
      process: new EventEmitter(),
      write: (text) => out.push(text),
      openBrowser: (url) => { openedUrls.push(url); return true; },
      probeGatewayHealth: async ({ appKey }) => {
        expectedKey = appKey;
        attempts += 1;
        if (attempts === 1) return { state: "unreachable" };
        return { state: "ready", health: { ok: true, app: "agent-pocket-gateway", version: "0.1.0-test" } };
      },
      spawn: (_exec, _args, spawnOpts) => {
        capturedEnvToken = spawnOpts.env.AGENT_POCKET_SETUP_TOKEN;
        const child = new EventEmitter();
        child.exitCode = null;
        child.signalCode = null;
        child.kill = () => { child.exitCode = 0; child.emit("exit", 0, null); };
        return child;
      },
    },
  );
  await session.stop();

  assert.ok(capturedEnvToken && capturedEnvToken.length === 64);
  const expectedUrl = `http://127.0.0.1:${port}/setup#token=${capturedEnvToken}`;
  assert.equal(session.setupUrl, expectedUrl);
  assert.ok(out.join("").includes(`Local Config UI: ${expectedUrl}`));
  assert.deepEqual(openedUrls, [expectedUrl]);
});

test("Setup provider: renderQrSvg produces valid SVG path and runSetupDiagnostics maps sentinel reports cleanly", async () => {
  const svg = renderQrSvg("agentpocket://pair?v=1&lan=http%3A%2F%2F192.168.1.42%3A8899&key=" + INITIAL_APP_KEY + "&mode=lan");
  assert.match(svg, /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg" viewBox="0 0 \d+ \d+" shape-rendering="crispEdges"/);
  assert.match(svg, /<rect width="\d+" height="\d+" fill="#ffffff"\/>/);
  assert.match(svg, /<path d="M[\d ]+h\d+v1h-\d+z/);

  const diag = await runSetupDiagnostics({
    config: { port: 8899, appKey: INITIAL_APP_KEY },
    port: 8899,
    runSentinelImpl: async ({ rawConfig }) => {
      assert.equal(rawConfig.port, 8899);
      return {
        checkedAt: "2026-12-02T04:00:00.000Z",
        status: "DEGRADED",
        gateway: { status: "PASS", version: "0.1.0-test", readyAdapterCount: 1, adapterCount: 2 },
        platforms: [
          { id: "codex", status: "PASS", version: "0.118.0" },
          { id: "antigravity", status: "DEGRADED", action: "Open Antigravity IDE", degradedTo: "cache_only" },
        ],
      };
    },
  });
  assert.equal(diag.ok, true);
  assert.equal(diag.status, "DEGRADED");
  assert.deepEqual(diag.checks.map((c) => [c.id, c.status]), [
    ["gateway", "pass"],
    ["codex", "pass"],
    ["antigravity", "warn"],
  ]);
  assert.match(diag.checks[0].summary, /0\.1\.0-test/);
  assert.equal(diag.checks[2].action, "Open Antigravity IDE");
});

test("Setup API: POST /firewall enforces security guards, explicit confirm:true, valid actions, and handles allow/remove/elevation", async (t) => {
  let mode = "allow_ok";
  const appliedCalls = [];
  const customSetupProvider = {
    ...defaultSetupProvider,
    enumerateAddresses: (opts) => defaultSetupProvider.enumerateAddresses({
      ...opts,
      ifaces: { "Wi-Fi": [{ address: "192.168.1.42", family: "IPv4", internal: false }] },
    }),
    inspectFirewall: async ({ port }) => ({
      supported: true,
      platform: "win32",
      port,
      status: mode === "after_allow" ? "allowed" : "not_allowed",
      ruleName: `Pocket Cove Gateway ${port}`,
      managedRulePresent: mode === "after_allow",
      portAllowed: mode === "after_allow",
      customBlockNotice: false,
      command: `netsh advfirewall firewall add rule name="Pocket Cove Gateway ${port}" dir=in action=allow protocol=TCP localport=${port}`,
      removeCommand: `netsh advfirewall firewall delete rule name="Pocket Cove Gateway ${port}"`,
    }),
    applyFirewall: async ({ action, port }) => {
      appliedCalls.push({ action, port, mode });
      const cmd = action === "allow"
        ? `netsh advfirewall firewall add rule name="Pocket Cove Gateway ${port}" dir=in action=allow protocol=TCP localport=${port}`
        : `netsh advfirewall firewall delete rule name="Pocket Cove Gateway ${port}"`;
      if (mode === "needs_elevation") {
        return {
          applied: false,
          needsElevation: true,
          command: cmd,
          firewall: {
            supported: true,
            platform: "win32",
            port,
            status: "not_allowed",
            ruleName: `Pocket Cove Gateway ${port}`,
            managedRulePresent: false,
            portAllowed: false,
            customBlockNotice: false,
            command: cmd,
            removeCommand: `netsh advfirewall firewall delete rule name="Pocket Cove Gateway ${port}"`,
          },
        };
      }
      mode = action === "allow" ? "after_allow" : "after_remove";
      return {
        applied: true,
        needsElevation: false,
        command: cmd,
        firewall: {
          supported: true,
          platform: "win32",
          port,
          status: action === "allow" ? "allowed" : "not_allowed",
          ruleName: `Pocket Cove Gateway ${port}`,
          managedRulePresent: action === "allow",
          portAllowed: action === "allow",
          customBlockNotice: false,
          command: `netsh advfirewall firewall add rule name="Pocket Cove Gateway ${port}" dir=in action=allow protocol=TCP localport=${port}`,
          removeCommand: `netsh advfirewall firewall delete rule name="Pocket Cove Gateway ${port}"`,
        },
      };
    },
  };

  const { port, setupToken } = await startIsolatedGateway(t, { customSetupProvider });
  const validHeaders = {
    "X-Pocket-Setup-Token": setupToken,
    "Content-Type": "application/json",
    Origin: `http://127.0.0.1:${port}`,
    "Sec-Fetch-Site": "same-origin",
  };

  // Host guard on POST /firewall
  const badHost = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/firewall",
    headers: { ...validHeaders, Host: `evil.example:${port}` },
    body: { action: "allow", confirm: true },
  });
  assert.equal(badHost.status, 403);
  assert.equal(badHost.json?.code, "INVALID_LOCAL_HOST");

  // Origin / Sec-Fetch-Site guard on POST /firewall
  const badOrigin = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/firewall",
    headers: { ...validHeaders, Origin: "https://evil.example" },
    body: { action: "allow", confirm: true },
  });
  assert.equal(badOrigin.status, 403);
  assert.equal(badOrigin.json?.code, "INVALID_LOCAL_ORIGIN");

  const badFetchSite = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/firewall",
    headers: { ...validHeaders, "Sec-Fetch-Site": "cross-site" },
    body: { action: "allow", confirm: true },
  });
  assert.equal(badFetchSite.status, 403);
  assert.equal(badFetchSite.json?.code, "INVALID_LOCAL_ORIGIN");

  // Missing or false confirm rejected with 422 CONFIRMATION_REQUIRED
  for (const unconfirmed of [{ action: "allow" }, { action: "allow", confirm: false }, { action: "remove", confirm: "true" }]) {
    const res = await rawLoopbackRequest({
      port,
      method: "POST",
      path: "/__agent_pocket/setup/firewall",
      headers: validHeaders,
      body: unconfirmed,
    });
    assert.equal(res.status, 422);
    assert.equal(res.json?.code, "CONFIRMATION_REQUIRED");
  }

  // Invalid action rejected with 422 INVALID_FIREWALL_ACTION
  for (const badAction of ["delete", "reset", "allow; calc.exe", "", null]) {
    const res = await rawLoopbackRequest({
      port,
      method: "POST",
      path: "/__agent_pocket/setup/firewall",
      headers: validHeaders,
      body: { action: badAction, confirm: true },
    });
    assert.equal(res.status, 422);
    assert.equal(res.json?.code, "INVALID_FIREWALL_ACTION");
  }
  assert.equal(appliedCalls.length, 0);

  // 1. Allow succeeds
  const allowRes = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/firewall",
    headers: validHeaders,
    body: { action: "allow", confirm: true },
  });
  assert.equal(allowRes.status, 200);
  assert.equal(allowRes.json.ok, true);
  assert.equal(allowRes.json.applied, true);
  assert.equal(allowRes.json.needsElevation, false);
  assert.equal(allowRes.json.firewall.managedRulePresent, true);
  assert.equal(allowRes.json.firewall.portAllowed, true);

  // 2. Remove succeeds
  const removeRes = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/firewall",
    headers: validHeaders,
    body: { action: "remove", confirm: true },
  });
  assert.equal(removeRes.status, 200);
  assert.equal(removeRes.json.ok, true);
  assert.equal(removeRes.json.applied, true);
  assert.equal(removeRes.json.firewall.managedRulePresent, false);
  assert.equal(removeRes.json.firewall.portAllowed, false);

  // 3. Non-admin fallback returns needsElevation: true with exact netsh command
  mode = "needs_elevation";
  const elevRes = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/firewall",
    headers: validHeaders,
    body: { action: "allow", confirm: true },
  });
  assert.equal(elevRes.status, 200);
  assert.equal(elevRes.json.ok, true);
  assert.equal(elevRes.json.applied, false);
  assert.equal(elevRes.json.needsElevation, true);
  assert.equal(
    elevRes.json.command,
    `netsh advfirewall firewall add rule name="Pocket Cove Gateway ${port}" dir=in action=allow protocol=TCP localport=${port}`,
  );
});

test("Setup provider: inspectFirewallStatus & applyFirewallAction parse English/Chinese netsh output and enforce fixed args without PowerShell", async () => {
  // Non-Windows platform returns not_applicable without calling netsh
  let nonWinCalled = false;
  const nonWin = await inspectFirewallStatus({
    port: 8899,
    platform: "darwin",
    execFileImpl: () => { nonWinCalled = true; },
  });
  assert.equal(nonWinCalled, false);
  assert.equal(nonWin.supported, false);
  assert.equal(nonWin.status, "not_applicable");
  assert.equal(nonWin.command, null);

  // English Windows netsh output: ignore LocalPort: Any program rule, detect explicit range + Tailscale block
  const englishOutput = [
    "",
    "Rule Name:                            Browser Generic Inbound",
    "----------------------------------------------------------------------",
    "Enabled:                              Yes",
    "Direction:                            In",
    "Protocol:                             TCP",
    "LocalPort:                            Any",
    "Action:                               Allow",
    "",
    "Rule Name:                            Pocket Cove Gateway 8899",
    "----------------------------------------------------------------------",
    "Enabled:                              Yes",
    "Direction:                            In",
    "Protocol:                             TCP",
    "LocalPort:                            8899",
    "Action:                               Allow",
    "",
    "Rule Name:                            Custom Tailscale Block Policy",
    "----------------------------------------------------------------------",
    "Enabled:                              Yes",
    "Direction:                            In",
    "Protocol:                             Any",
    "LocalPort:                            Any",
    "Action:                               Block",
  ].join("\r\n");

  const enStatus = await inspectFirewallStatus({
    port: 8899,
    platform: "win32",
    execFileImpl: async (file, args) => {
      assert.equal(file, "netsh.exe");
      assert.deepEqual(args, ["advfirewall", "firewall", "show", "rule", "name=all"]);
      return { stdout: englishOutput, stderr: "" };
    },
  });
  assert.equal(enStatus.supported, true);
  assert.equal(enStatus.status, "allowed");
  assert.equal(enStatus.managedRulePresent, true);
  assert.equal(enStatus.portAllowed, true);
  assert.equal(enStatus.customBlockNotice, true);
  assert.equal(enStatus.blockingRules.length, 1);
  assert.match(enStatus.blockingRules[0].name, /Tailscale/i);
  assert.equal(
    enStatus.blockingRules[0].disableCommand,
    `netsh advfirewall firewall set rule name="${enStatus.blockingRules[0].name}" new enable=no`,
  );

  // When only generic LocalPort: Any rule exists, portAllowed must remain false
  const onlyAnyOutput = [
    "Rule Name:                            Some Browser App",
    "----------------------------------------------------------------------",
    "Enabled:                              Yes",
    "Direction:                            In",
    "Protocol:                             TCP",
    "LocalPort:                            Any",
    "Action:                               Allow",
  ].join("\r\n");
  const notAllowedStatus = await inspectFirewallStatus({
    port: 8899,
    platform: "win32",
    execFileImpl: async () => ({ stdout: onlyAnyOutput, stderr: "" }),
  });
  assert.equal(notAllowedStatus.portAllowed, false);
  assert.equal(notAllowedStatus.managedRulePresent, false);
  assert.equal(notAllowedStatus.status, "not_allowed");
  assert.deepEqual(notAllowedStatus.blockingRules, []);

  // Chinese Windows netsh output parsing (explicit port + disabled rule ignored + port block notice)
  const chineseOutput = [
    "规则名称:                             已禁用的旧规则",
    "----------------------------------------------------------------------",
    "已启用:                               否",
    "方向:                                 入",
    "协议:                                 TCP",
    "本地端口:                             9001",
    "操作:                                 允许",
    "",
    "规则名称:                             Pocket Cove Gateway 9001",
    "----------------------------------------------------------------------",
    "已启用:                               是",
    "方向:                                 入",
    "协议:                                 TCP",
    "本地端口:                             9001",
    "操作:                                 允许",
    "",
    "规则名称:                             自定义端口拦截",
    "----------------------------------------------------------------------",
    "已启用:                               是",
    "方向:                                 入",
    "协议:                                 TCP",
    "本地端口:                             9000-9010",
    "操作:                                 阻止",
  ].join("\r\n");

  const zhStatus = await inspectFirewallStatus({
    port: 9001,
    platform: "win32",
    execFileImpl: async () => ({ stdout: chineseOutput, stderr: "" }),
  });
  assert.equal(zhStatus.managedRulePresent, true);
  assert.equal(zhStatus.portAllowed, true);
  assert.equal(zhStatus.customBlockNotice, true);
  assert.deepEqual(zhStatus.blockingRules, [
    {
      name: "自定义端口拦截",
      disableCommand: 'netsh advfirewall firewall set rule name="自定义端口拦截" new enable=no',
    },
  ]);

  // applyFirewallAction: allow + remove + Chinese elevation failure fallback
  const invocations = [];
  let ruleInstalled = false;
  const mockExec = async (file, args) => {
    invocations.push([file, args]);
    if (args[2] === "add") {
      ruleInstalled = true;
      return { stdout: "Ok.\r\n", stderr: "" };
    }
    if (args[2] === "delete") {
      ruleInstalled = false;
      return { stdout: "Deleted 1 rule(s).\r\n", stderr: "" };
    }
    if (args[2] === "show") {
      return { stdout: ruleInstalled ? englishOutput : "", stderr: "" };
    }
    throw new Error("unexpected args");
  };

  const allowResult = await applyFirewallAction({ action: "allow", port: 8899, platform: "win32", execFileImpl: mockExec });
  assert.equal(allowResult.applied, true);
  assert.equal(allowResult.needsElevation, false);
  assert.equal(allowResult.firewall.managedRulePresent, true);
  assert.deepEqual(invocations[0], [
    "netsh.exe",
    ["advfirewall", "firewall", "add", "rule", "name=Pocket Cove Gateway 8899", "dir=in", "action=allow", "protocol=TCP", "localport=8899"],
  ]);

  const removeResult = await applyFirewallAction({ action: "remove", port: 8899, platform: "win32", execFileImpl: mockExec });
  assert.equal(removeResult.applied, true);
  assert.equal(removeResult.firewall.managedRulePresent, false);
  assert.deepEqual(invocations[2], [
    "netsh.exe",
    ["advfirewall", "firewall", "delete", "rule", "name=Pocket Cove Gateway 8899"],
  ]);

  const elevResult = await applyFirewallAction({
    action: "allow",
    port: 8899,
    platform: "win32",
    execFileImpl: async (_file, args) => {
      if (args[2] === "show") return { stdout: "", stderr: "" };
      const err = new Error("Command failed");
      err.code = 1;
      err.stdout = "请求的操作需要提升(作为管理员运行)。";
      throw err;
    },
  });
  assert.equal(elevResult.applied, false);
  assert.equal(elevResult.needsElevation, true);
  assert.equal(
    elevResult.command,
    'netsh advfirewall firewall add rule name="Pocket Cove Gateway 8899" dir=in action=allow protocol=TCP localport=8899',
  );

  // Invalid inputs rejected with RangeError
  await assert.rejects(applyFirewallAction({ action: "bad", port: 8899, platform: "win32" }), RangeError);
  await assert.rejects(applyFirewallAction({ action: "allow", port: 80, platform: "win32" }), RangeError);
});

test("Setup provider: Tailscale-first default and virtual WSL/Hyper-V bridge demotion", () => {
  const ifaces = {
    "vEthernet (WSL)": [{ address: "172.21.112.1", family: "IPv4", internal: false }],
    "vEthernet (Default Switch)": [{ address: "172.27.64.1", family: "IPv4", internal: false }],
    "Wi-Fi": [{ address: "192.168.99.42", family: "IPv4", internal: false }],
    "Tailscale": [{ address: "100.88.12.34", family: "IPv4", internal: false }],
  };

  const lanBound = enumerateSetupAddresses({ ifaces, bindHost: "0.0.0.0", port: 8899 });
  assert.equal(lanBound.defaultAddress, "100.88.12.34");
  assert.equal(lanBound.addresses[0].ip, "100.88.12.34");
  assert.equal(lanBound.addresses[0].kind, "tailscale");
  assert.equal(lanBound.addresses[0].recommended, true);
  assert.equal(lanBound.addresses[0].primary, true);

  const primaryIps = lanBound.addresses.filter((a) => a.primary).map((a) => a.ip);
  assert.deepEqual(primaryIps, ["100.88.12.34", "192.168.99.42", "127.0.0.1"]);

  const secondaryIps = lanBound.addresses.filter((a) => !a.primary).map((a) => a.ip);
  assert.deepEqual(secondaryIps, ["172.21.112.1", "172.27.64.1"]);
  assert.ok(lanBound.addresses.filter((a) => !a.primary).every((a) => a.virtual === true));

  // Without Tailscale, physical LAN is default & recommended (never virtual 172.* bridges).
  const noTailscale = enumerateSetupAddresses({
    ifaces: {
      "vEthernet (WSL)": [{ address: "172.21.112.1", family: "IPv4", internal: false }],
      "Wi-Fi": [{ address: "192.168.99.42", family: "IPv4", internal: false }],
    },
    bindHost: "0.0.0.0",
    port: 8899,
  });
  assert.equal(noTailscale.defaultAddress, "192.168.99.42");
  assert.equal(noTailscale.addresses[0].ip, "192.168.99.42");
  assert.equal(noTailscale.addresses[0].recommended, true);
});

test("Setup provider: localizeAdapterStatus removes all Chinese leakage in English mode", () => {
  const samples = [
    { id: "codex", label: "Codex", ready: true, status: "ready", detail: "本机会话可读，等待消息可进入原 Codex 队列" },
    { id: "codex", label: "Codex", ready: true, status: "ready", detail: "本机会话索引与原生写入就绪" },
    { id: "antigravity", label: "Antigravity", ready: true, status: "ready", detail: "会话原件可读，投递桥尚未接入" },
    { id: "antigravity", label: "Antigravity", ready: true, status: "ready", detail: "会话原件可读，本机会话使用投递桥" },
    { id: "ai_studio", label: "AI Studio", ready: true, status: "ready", detail: "实验性接口已启用" },
    { id: "custom", label: "自定义", ready: false, status: "issue", detail: "未知中文报错信息" },
  ];
  for (const sample of samples) {
    const out = localizeAdapterStatus(sample);
    assert.ok(out.detailZh.length > 0);
    assert.ok(out.detailEn.length > 0);
    assert.doesNotMatch(out.labelEn, /[\u3400-\u9fff]/, `labelEn for ${sample.id} must have zero CJK`);
    assert.doesNotMatch(out.detailEn, /[\u3400-\u9fff]/, `detailEn for ${sample.detail} must have zero CJK`);
  }
});

test("START.cmd: uses CRLF, zero PowerShell, restarts on double-click, and offers interactive winget Node.js LTS install only when invoked without CLI args", async () => {
  const startRaw = await readFile(join(process.cwd(), "START.cmd"), "utf8");
  assert.equal((startRaw.match(/(?<!\r)\n/g) || []).length, 0, "START.cmd must use CRLF line endings");
  assert.doesNotMatch(startRaw, /powershell|pwsh|wmic/i);
  assert.match(startRaw, /:missing_node/);
  assert.match(startRaw, /:old_node/);
  assert.match(startRaw, /if not "%~1"==""(?: if \/i not "%~1"=="--setup")? goto manual_node_help/i);
  assert.match(startRaw, /where winget\.exe/i);
  assert.match(startRaw, /choice \/c YN/i);
  assert.match(startRaw, /winget\.exe install -e --id OpenJS\.NodeJS\.LTS --accept-package-agreements --accept-source-agreements/);
  assert.match(startRaw, /gateway\\tools\\setup\\up\.mjs" --open --restart/);
});

test("Setup UI script: More menu unread dot, firewall history modal rendering, post-render seen ack, pagination, and degraded states", async (t) => {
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
  let historyMode = "page1";
  let renderedCountWhenSeenCalled = -1;

  async function fakeFetch(url, opts = {}) {
    const method = opts.method || "GET";
    const parsedBody = opts.body ? JSON.parse(opts.body) : undefined;
    calls.push({ method, url, headers: opts.headers || {}, body: parsedBody });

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
          addresses: [{ ip: "192.168.1.42", kind: "lan", primary: true, recommended: true, labelZh: "局域网", labelEn: "LAN" }],
          defaultAddress: "192.168.1.42",
          pairing: { appKey: INITIAL_APP_KEY, appKeyMasked: "K9x2••••dG2s", defaultAddress: "192.168.1.42", pairUri: "agentpocket://pair?v=1", svg: "" },
          firewall: { supported: true, port: 8899, status: "allowed", managedRulePresent: true, portAllowed: true, blockingRules: [] },
          firewallHistory: { available: true, observed: true, revision: 7, seenRevision: 5, hasUnread: true },
          adapters: [],
          fields: [],
          config: { host: "0.0.0.0", port: 8899 },
          restartRequired: false,
        }),
      };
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
});

test("Setup API: POST /shutdown enforces guards, confirm:true, exposes stopped UI, and triggers graceful close()", async (t) => {
  const { port, setupToken } = await startIsolatedGateway(t);
  const validHeaders = {
    "X-Pocket-Setup-Token": setupToken,
    "Content-Type": "application/json",
    Origin: `http://127.0.0.1:${port}`,
    "Sec-Fetch-Site": "same-origin",
  };

  const pageRes = await rawLoopbackRequest({ port, path: "/setup" });
  assert.equal(pageRes.status, 200);
  assert.ok(pageRes.text.includes('id="stopGatewayBtn"'));
  assert.ok(pageRes.text.includes('id="stopConfirmSheet"'));
  assert.ok(pageRes.text.includes('id="stoppedCard"'));
  assert.ok(pageRes.text.includes('id="recheckGatewayBtn"'));

  const stateRes = await rawLoopbackRequest({
    port,
    path: "/__agent_pocket/setup/state",
    headers: { "X-Pocket-Setup-Token": setupToken },
  });
  assert.equal(stateRes.status, 200);
  assert.equal(stateRes.json?.canShutdown, true);

  const getRes = await rawLoopbackRequest({
    port,
    method: "GET",
    path: "/__agent_pocket/setup/shutdown",
    headers: { "X-Pocket-Setup-Token": setupToken },
  });
  assert.equal(getRes.status, 405);

  const badHost = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/shutdown",
    headers: { ...validHeaders, Host: `evil.example:${port}` },
    body: { confirm: true },
  });
  assert.equal(badHost.status, 403);
  assert.equal(badHost.json?.code, "INVALID_LOCAL_HOST");

  const badOrigin = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/shutdown",
    headers: { ...validHeaders, Origin: "https://evil.example" },
    body: { confirm: true },
  });
  assert.equal(badOrigin.status, 403);
  assert.equal(badOrigin.json?.code, "INVALID_LOCAL_ORIGIN");

  for (const unconfirmed of [{}, { confirm: false }, { confirm: "true" }]) {
    const res = await rawLoopbackRequest({
      port,
      method: "POST",
      path: "/__agent_pocket/setup/shutdown",
      headers: validHeaders,
      body: unconfirmed,
    });
    assert.equal(res.status, 422);
    assert.equal(res.json?.code, "CONFIRMATION_REQUIRED");
  }

  const okRes = await rawLoopbackRequest({
    port,
    method: "POST",
    path: "/__agent_pocket/setup/shutdown",
    headers: validHeaders,
    body: { confirm: true },
  });
  assert.equal(okRes.status, 200);
  assert.equal(okRes.json?.ok, true);
  assert.equal(okRes.json?.stopping, true);
  assert.equal(okRes.json?.port, port);

  let closed = false;
  for (let i = 0; i < 30; i += 1) {
    try {
      await rawLoopbackRequest({
        port,
        path: "/__agent_pocket/setup/state",
        headers: { "X-Pocket-Setup-Token": setupToken },
      });
      await new Promise((r) => setTimeout(r, 40));
    } catch {
      closed = true;
      break;
    }
  }
  assert.equal(closed, true, "gateway should close after confirmed POST /__agent_pocket/setup/shutdown");
});


