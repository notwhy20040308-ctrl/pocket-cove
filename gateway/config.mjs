import { readFile } from "node:fs/promises";
import { homedir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { extensionConfig } from "./contracts/extension-config.mjs";
import { platformConfig, platformDirectory } from "./adapters/index.mjs";
import { localBase } from "./shared/common.mjs";
import { parseModelOverrides } from "./contracts/session-parameters.mjs";
import { validRuntimeToken } from "./contracts/runtime-token.mjs";
import { isPlaceholderAppKey } from "./contracts/app-key.mjs";

function parseProjectPeers(value = {}) {
  if (!value || typeof value !== "object" || Array.isArray(value) || Object.keys(value).length > 32) {
    throw new Error("Configure projectPeers as an object with up to 32 sessions");
  }
  return Object.fromEntries(Object.entries(value).map(([session, project]) => {
    if (!platformDirectory.isValidSessionId(session, "configuration", { ignorePlatformCase: true }) ||
      typeof project?.id !== "string" || !/^[a-z0-9_-]{1,64}$/.test(project.id) ||
      typeof project.name !== "string" || !project.name.trim() || project.name.length > 120) {
      throw new Error("Invalid project peer registration");
    }
    return [session, { id: project.id, name: project.name }];
  }));
}

function parseAliases(value = {}) {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw new Error("Configure customAliases as an object");
  return Object.fromEntries(Object.entries(value).map(([session, alias]) => {
    if (!platformDirectory.isValidSessionId(session, "configuration") ||
      typeof alias !== "string" || !alias.trim() || alias.includes("\n") || alias.includes("\r") || alias.length > 120) {
      throw new Error("Invalid session alias");
    }
    return [session, alias.trim()];
  }));
}

export async function readConfig(file = process.env.AGENT_POCKET_CONFIG ?? join(homedir(), ".agent-pocket", "gateway.json")) {
  const cfg = JSON.parse((await readFile(file, "utf8")).replace(/^\uFEFF/, ""));
  if (typeof cfg.appKey !== "string" || cfg.appKey.trim().length < 16 || /\s/.test(cfg.appKey.trim())) {
    throw new Error("Configure an App Key of at least 16 non-whitespace characters (run `npm run init` or `START.cmd` to generate a random key)");
  }
  if (isPlaceholderAppKey(cfg.appKey)) {
    throw new Error("Refusing to start with a placeholder or repeated-character App Key. Run `npm run init` or `START.cmd` to generate a random key.");
  }
  if (cfg.runtimeToken !== undefined && !validRuntimeToken(cfg.runtimeToken)) {
    throw new Error("Configure runtimeToken as a printable token of at least 16 characters without commas");
  }
  let agentBusUrl;
  if (cfg.agentBusUrl !== undefined) {
    const url = new URL(cfg.agentBusUrl);
    if (url.origin !== cfg.agentBusUrl || url.protocol !== "http:" || url.hostname !== "127.0.0.1" || !url.port ||
        !cfg.runtimeToken || cfg.runtimeToken === cfg.appKey) {
      throw new Error("AgentBus requires a dedicated runtimeToken and an IPv4 loopback origin");
    }
    agentBusUrl = url;
  }
  const defaultWorkspaces = cfg.defaultWorkspaces ?? [];
  if (!Array.isArray(defaultWorkspaces) || defaultWorkspaces.some(path => typeof path !== "string" || !path.trim() || path.length > 1024 || /[\0\r\n]/.test(path))) {
    throw new Error("Configure defaultWorkspaces as an array of paths");
  }
  const workspaceRoots = cfg.workspaceRoots ?? [];
  if (!Array.isArray(workspaceRoots) || workspaceRoots.some(path => typeof path !== "string" || !path.trim() || path.length > 1024 || /[\0\r\n]/.test(path))) {
    throw new Error("Configure workspaceRoots as an array of paths");
  }
  const port = Number(process.env.AGENT_POCKET_PORT ?? cfg.port ?? 8899);
  if (cfg.apmConnectionFile !== undefined && cfg.apmConnectionFile !== null &&
      (typeof cfg.apmConnectionFile !== "string" || /[\0\r\n]/.test(cfg.apmConnectionFile))) {
    throw new Error("Configure apmConnectionFile as a file path or null");
  }
  if (cfg.apmProxyTimeoutMs !== undefined && (!Number.isInteger(cfg.apmProxyTimeoutMs) ||
      cfg.apmProxyTimeoutMs < 1 || cfg.apmProxyTimeoutMs > 2 ** 31 - 1)) {
    throw new Error("Invalid apmProxyTimeoutMs");
  }
  if (!Number.isInteger(port) || port < 0 || port > 65535) throw new Error("Invalid gateway port");
  const readIndexMode = cfg.readIndexMode === undefined ? "index" : cfg.readIndexMode;
  if (!["index", "shadow", "legacy"].includes(readIndexMode)) throw new Error("Invalid readIndexMode");
  const lanHost = cfg.lanHost;
  if (lanHost !== undefined) {
    const parts = typeof lanHost === "string" && /^\d{1,3}(?:\.\d{1,3}){3}$/.test(lanHost) ? lanHost.split(".").map(Number) : [];
    const [a, b] = parts;
    if (parts.length !== 4 || parts.some((part) => part > 255) ||
      !(a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168))) {
      throw new Error("Configure lanHost as the gateway's private IPv4 address");
    }
  }
  const ingress = cfg.mobileIngressTokens;
  if (ingress !== undefined && (!ingress || typeof ingress !== "object" || Array.isArray(ingress)
      || Object.entries(ingress).some(([k, v]) => !["relay", "tailscale"].includes(k) ||
        typeof v !== "string" || !/^[\w-]{32,128}$/.test(v) || v === cfg.appKey || v === cfg.runtimeToken)
      || (ingress.relay && ingress.relay === ingress.tailscale))) throw new Error("Invalid mobileIngressTokens");
  const bridge = (value) => value ? {
    url: localBase(value.url), key: value.key,
    sessions: new Set(value.sessions ?? []), reconcile: value.reconcile === true
  } : undefined;
  return {
    configFile: resolve(file),
    host: process.env.AGENT_POCKET_HOST ?? cfg.host ?? "127.0.0.1",
    lanHost,
    port,
    appKey: cfg.appKey,
    appPackageName: cfg.appPackageName,
    mobileIngressTokens: ingress,
    runtimeToken: cfg.runtimeToken,
    agentBusUrl,
    defaultWorkspaces,
    workspaceRoots,
    richMediaRoots: cfg.richMediaRoots ?? {},
    toolMediaWorkspaces: cfg.toolMediaWorkspaces ?? {},
    ...(cfg.documentRoots !== undefined ? { documentRoots: cfg.documentRoots } : {}),
    ...(cfg.tempReportDir !== undefined ? { tempReportDir: cfg.tempReportDir } : {}),
    extraDocumentRoots: cfg.extraDocumentRoots,
    modelOverrides: parseModelOverrides(cfg.modelOverrides),
    holdSessionWrites: cfg.holdSessionWrites === true,
    stateDir: resolve(dirname(file), cfg.runtimeDirectory ?? "gateway-runtime"),
    clientLogsDirectory: resolve(dirname(file), cfg.clientLogsDirectory ?? "client-logs"),
    recapDirectory: resolve(dirname(file), cfg.recapDirectory ?? "recaps"),
    appReleaseDirectory: cfg.appReleaseDirectory ? resolve(dirname(file), cfg.appReleaseDirectory) : undefined,
    attachmentsDirectory: resolve(dirname(file), cfg.attachmentsDirectory ?? "attachments"),
    ...platformConfig(cfg, bridge, resolve(file)),
    usageTimeZone: cfg.usageTimeZone,
    apiPriceSync: cfg.apiPriceSync !== false,
    usageIndexMode: cfg.usageIndexMode ?? "index",
    readIndexMode,
    ...extensionConfig(cfg),
    projectPeers: parseProjectPeers(cfg.projectPeers),
    customAliases: parseAliases(cfg.customAliases),
    apmConnectionFile: typeof cfg.apmConnectionFile === "string" && cfg.apmConnectionFile.trim()
      ? resolve(dirname(file), cfg.apmConnectionFile.trim())
      : undefined,
    apmProxyTimeoutMs: cfg.apmProxyTimeoutMs,
    apmProjectRefs: cfg.apmProjectRefs ?? cfg.apmIdeaProjectRefs,
  };
}
