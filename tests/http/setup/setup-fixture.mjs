import { once } from "node:events";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { request as httpRequest } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createAgentControl } from "../../../gateway/create-agent-control.mjs";
import { readConfig } from "../../../gateway/config.mjs";
import { defaultSetupProvider } from "../../../gateway/tools/setup/setup-provider.mjs";

export const INITIAL_APP_KEY = "K9x2mP8qR4vW7nB1yT5cH3jF6zL0dG2s";
export const CONTROL_TOKEN = "a".repeat(32) + "0123456789abcdef";

export function rawLoopbackRequest({ port, method = "GET", path, headers = {}, body }) {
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
          const bytes = Buffer.concat(chunks);
          const text = bytes.toString("utf8");
          let parsed = null;
          try { parsed = JSON.parse(text); } catch { /* non-JSON */ }
          resolve({ status: res.statusCode ?? 0, headers: res.headers, bytes, text, json: parsed });
        });
      },
    );
    req.on("error", reject);
    if (payload !== null) req.write(payload);
    req.end();
  });
}

export function mockResponse() {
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

export async function startIsolatedGateway(t, { withConfigFile = true, customSetupProvider, diskOverrides = {} } = {}) {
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
    ...diskOverrides,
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
        "Wi-Fi": [{ address: "10.0.0.42", family: "IPv4", internal: false }],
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
    inspectAutostart: async ({ configPath: cfgPath }) => ({
      supported: Boolean(cfgPath),
      enabled: false,
      platform: "win32",
      mechanism: "windows-task-scheduler",
      taskName: "PocketCoveGatewayAutostart",
    }),
    applyAutostart: async ({ enabled }) => ({
      applied: true,
      autostart: {
        supported: true,
        enabled,
        platform: "win32",
        mechanism: "windows-task-scheduler",
        taskName: "PocketCoveGatewayAutostart",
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
