import { platformIdentities } from "../../contracts/platform-identities.mjs";
import { discoveredPeers } from "../device-handoff/discover.mjs";
import { inspectSshSetup } from "./ssh-setup.mjs";
import { browserBridge } from "./browser-bridge.mjs";
import { execFile } from "node:child_process";
import { existsSync } from "node:fs";
import { hostname, networkInterfaces } from "node:os";
import { promisify } from "node:util";
import { readConfig } from "../../config.mjs";
import { buildPairingUri, classifyNetworkInterfaces, generateAppKey } from "./init-pairing.mjs";
import { encodeQrMatrix } from "./qr-terminal.mjs";
import { runSentinel } from "../upstream-sentinel.mjs";
import { desktopEntry } from "./desktop-entry.mjs";
import { historyInventory, safeRuleName } from "./firewall-history.mjs";
import { detectTailscaleEnvironment } from "./tailscale-env.mjs";
import { applyAutostart, inspectAutostart } from "./autostart.mjs";
import {
  applyLiteGatewayUpdate,
  checkLiteGatewayUpdate,
  isPortableInstall,
  readInstalledGatewayVersion,
} from "./lite-update.mjs";

// Detailed local observation used only by the authenticated setup history.
export const firewallInventory = Symbol("firewallInventory");

const execFileAsync = promisify(execFile);
const FIREWALL_RULE_PREFIX = "Pocket Cove Gateway";
const FIREWALL_PROBE_TIMEOUT_MS = 4000;
const FIREWALL_APPLY_TIMEOUT_MS = 6000;
const FIREWALL_MAX_BUFFER_BYTES = 16 * 1024 * 1024;

const CONTROL_CHARS_RE = /[\x00-\x1f\x7f]/;
const IPV4_RE = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/;
const IPV6_RE = /^\[?([0-9a-fA-F:]{2,45})\]?$/;
const HOSTNAME_RE = /^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*$/;
const VIRTUAL_INTERFACE_RE = /(?:vethernet|wsl|hyper-v|docker|virtualbox|vmware|vbox|loopback|teredo|isatap|bridge|br-|veth|podman|default switch|host-only|npcap|tap|tun|zerotier)/i;
const CJK_RE = /[\u3400-\u9fff]/;

function parseIpv4Parts(ip) {
  const parts = String(ip ?? "").trim().split(".").map(Number);
  if (parts.length !== 4 || parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return null;
  return parts;
}

function isTailscaleIpv4(ip) {
  const parts = parseIpv4Parts(ip);
  return Boolean(parts && parts[0] === 100 && parts[1] >= 64 && parts[1] <= 127);
}

function isPrivateLanIpv4(ip) {
  const parts = parseIpv4Parts(ip);
  if (!parts) return false;
  return parts[0] === 10 || (parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31) || (parts[0] === 192 && parts[1] === 168);
}

function isRfc1918_172(ip) {
  const parts = parseIpv4Parts(ip);
  return Boolean(parts && parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31);
}

export const SETUP_EXTRA_FIELDS = Object.freeze([
  Object.freeze({
    key: "codexExe",
    kind: "string",
    section: "general",
    maxLength: 500,
    clearMode: "delete",
    restartOnChange: true,
    placeholder: "codex",
    labelZh: "Codex 路径",
    labelEn: "Codex CLI Path",
    hintZh: "留空自动探测",
    hintEn: "Blank to auto-detect",
  }),
  Object.freeze({
    key: "defaultWorkspaces",
    kind: "stringArray",
    section: "general",
    maxItems: 32,
    maxItemLength: 1024,
    clearMode: "delete",
    restartOnChange: true,
    placeholder: "D:/workspace/project",
    labelZh: "项目与素材工作区",
    labelEn: "Project & Media Workspaces",
    hintZh: "每行一个项目或素材目录，文档与图片/视频预览自动放行",
    hintEn: "One workspace/media directory per line; enables docs & rich media previews",
  }),
  Object.freeze({
    key: "documentRoots",
    kind: "stringArray",
    section: "advanced",
    maxItems: 32,
    maxItemLength: 1024,
    clearMode: "delete",
    restartOnChange: true,
    placeholder: "D:/workspace/project",
    labelZh: "文档根目录",
    labelEn: "Document Roots",
    hintZh: "每行一个目录，留空随会话工作区",
    hintEn: "One directory per line; blank follows workspace",
  }),
  Object.freeze({
    key: "apmConnectionFile",
    kind: "string",
    section: "advanced",
    maxLength: 500,
    clearMode: "null",
    restartOnChange: true,
    placeholder: "",
    labelZh: "APM 连接文件",
    labelEn: "APM Connection File",
    hintZh: "留空表示未接入",
    hintEn: "Leave blank if unused",
  }),
]);

export function isSafeSetupAddress(value) {
  if (typeof value !== "string") return false;
  const trimmed = value.trim();
  if (!trimmed || trimmed.length > 253 || CONTROL_CHARS_RE.test(trimmed)) return false;
  const ipv4 = IPV4_RE.exec(trimmed);
  if (ipv4) {
    return ipv4.slice(1).every((part) => {
      if (part.length > 1 && part.startsWith("0")) return false;
      const n = Number(part);
      return Number.isInteger(n) && n >= 0 && n <= 255;
    });
  }
  const ipv6 = IPV6_RE.exec(trimmed);
  if (ipv6 && ipv6[1].includes(":")) {
    return true;
  }
  return HOSTNAME_RE.test(trimmed);
}

/**
 * Renders a crisp, zero-dependency vector SVG QR code from any UTF-8 payload.
 * Merges horizontally adjacent dark modules into a single compact <path>.
 */
export function renderQrSvg(text, { quietZone = 4, darkColor = "#0f172a", lightColor = "#ffffff" } = {}) {
  const { matrix, size } = encodeQrMatrix(text);
  const total = size + quietZone * 2;
  const segments = [];
  for (let r = 0; r < size; r++) {
    const row = matrix[r];
    let c = 0;
    while (c < size) {
      if (row[c] !== 1) {
        c += 1;
        continue;
      }
      const start = c;
      while (c < size && row[c] === 1) c += 1;
      const run = c - start;
      segments.push(`M${start + quietZone} ${r + quietZone}h${run}v1h-${run}z`);
    }
  }
  return (
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${total} ${total}" ` +
    `shape-rendering="crispEdges" role="img" aria-label="Pairing QR Code">` +
    `<rect width="${total}" height="${total}" fill="${lightColor}"/>` +
    `<path d="${segments.join("")}" fill="${darkColor}"/>` +
    `</svg>`
  );
}

export function enumerateSetupAddresses({
  ifaces = networkInterfaces(),
  bindHost = "127.0.0.1",
  lanHost,
  port = 8899,
} = {}) {
  const seen = new Set();
  const tailscaleEntries = [];
  const lanPrimaryEntries = [];
  const lan172Entries = [];
  const lanVirtualEntries = [];

  for (const [ifaceName, entries] of Object.entries(ifaces ?? {})) {
    if (!Array.isArray(entries)) continue;
    const ifaceVirtual = VIRTUAL_INTERFACE_RE.test(ifaceName);
    for (const entry of entries) {
      if (!entry || entry.internal) continue;
      const family = typeof entry.family === "number" ? (entry.family === 4 ? "IPv4" : "IPv6") : entry.family;
      if (family !== "IPv4" || !entry.address) continue;
      const ip = entry.address.trim();
      if (!isSafeSetupAddress(ip)) continue;
      if (isTailscaleIpv4(ip)) {
        if (!tailscaleEntries.some((x) => x.ip === ip)) {
          tailscaleEntries.push({ ip, ifaceName, virtual: false });
        }
      } else if (isPrivateLanIpv4(ip)) {
        const is172 = isRfc1918_172(ip);
        if (ifaceVirtual) {
          if (!lanVirtualEntries.some((x) => x.ip === ip)) {
            lanVirtualEntries.push({ ip, ifaceName, virtual: true });
          }
        } else if (is172) {
          if (!lan172Entries.some((x) => x.ip === ip)) {
            lan172Entries.push({ ip, ifaceName, virtual: false });
          }
        } else if (!lanPrimaryEntries.some((x) => x.ip === ip)) {
          lanPrimaryEntries.push({ ip, ifaceName, virtual: false });
        }
      }
    }
  }

  // Fallback to classifyNetworkInterfaces only if custom shape passed
  if (!tailscaleEntries.length && !lanPrimaryEntries.length && !lan172Entries.length && !lanVirtualEntries.length) {
    const net = classifyNetworkInterfaces(ifaces);
    for (const ip of net.tailscale) tailscaleEntries.push({ ip, ifaceName: "Tailscale", virtual: false });
    for (const ip of net.lan) {
      if (isRfc1918_172(ip)) lan172Entries.push({ ip, ifaceName: "", virtual: true });
      else lanPrimaryEntries.push({ ip, ifaceName: "", virtual: false });
    }
  }

  const hasTailscale = tailscaleEntries.length > 0;
  const hasPreferredLan = lanPrimaryEntries.length > 0;
  const addresses = [];

  const pushAddr = (ip, kind, { primary = true, virtual = false, recommended = false, interfaceName = "" } = {}) => {
    const clean = String(ip ?? "").trim();
    if (!clean || seen.has(clean) || !isSafeSetupAddress(clean)) return;
    seen.add(clean);
    const hostPart = clean.includes(":") && !clean.startsWith("[") ? `[${clean}]` : clean;
    const url = `http://${hostPart}:${port}`;
    const shortLabelZh = kind === "tailscale" ? "Tailscale" : kind === "lan" ? (virtual ? "虚拟网卡" : "局域网") : "本机";
    const shortLabelEn = kind === "tailscale" ? "Tailscale" : kind === "lan" ? (virtual ? "Virtual" : "LAN") : "Local";
    const labelZh = kind === "tailscale" ? `Tailscale · ${clean}` : kind === "lan" ? `${virtual ? "虚拟网卡" : "局域网"} · ${clean}` : `本机 · ${clean}`;
    const labelEn = kind === "tailscale" ? `Tailscale · ${clean}` : kind === "lan" ? `${virtual ? "Virtual" : "LAN"} · ${clean}` : `Local · ${clean}`;
    addresses.push({
      ip: clean,
      url,
      label: labelEn,
      labelZh,
      labelEn,
      shortLabelZh,
      shortLabelEn,
      kind,
      primary,
      virtual,
      recommended,
      ...(interfaceName ? { interfaceName } : {}),
    });
  };

  // 1. Tailscale first (recommended default for seamless Wi-Fi + 5G pairing)
  tailscaleEntries.forEach((entry, idx) => {
    pushAddr(entry.ip, "tailscale", {
      primary: idx === 0,
      virtual: false,
      recommended: idx === 0,
      interfaceName: entry.ifaceName,
    });
  });

  // 2. Explicit lanHost (if configured)
  const cleanLanHost = typeof lanHost === "string" ? lanHost.trim() : "";
  if (cleanLanHost && isSafeSetupAddress(cleanLanHost)) {
    const kind = isTailscaleIpv4(cleanLanHost) ? "tailscale" : "lan";
    pushAddr(cleanLanHost, kind, {
      primary: true,
      virtual: false,
      recommended: !hasTailscale,
    });
  }

  // 3. Primary physical LAN (RFC1918 class C / 10.x first; fallback to 172.16-31 only if no preferred physical LAN exists)
  if (hasPreferredLan) {
    pushAddr(lanPrimaryEntries[0].ip, "lan", {
      primary: true,
      virtual: false,
      recommended: !hasTailscale && !cleanLanHost,
      interfaceName: lanPrimaryEntries[0].ifaceName,
    });
  } else if (lan172Entries.length > 0) {
    pushAddr(lan172Entries[0].ip, "lan", {
      primary: true,
      virtual: false,
      recommended: !hasTailscale && !cleanLanHost,
      interfaceName: lan172Entries[0].ifaceName,
    });
  }

  // 4. Loopback always available in primary row
  pushAddr("127.0.0.1", "loopback", { primary: true, virtual: false, recommended: false });

  // 5. Secondary physical LAN & demoted 172.16/12 / virtual bridges (collapsed under "+N" in UI)
  for (const entry of lanPrimaryEntries.slice(1)) {
    pushAddr(entry.ip, "lan", { primary: false, virtual: false, interfaceName: entry.ifaceName });
  }
  const secondary172 = hasPreferredLan ? lan172Entries : lan172Entries.slice(1);
  for (const entry of secondary172) {
    pushAddr(entry.ip, "lan", { primary: false, virtual: true, interfaceName: entry.ifaceName });
  }
  for (const entry of lanVirtualEntries) {
    pushAddr(entry.ip, "lan", { primary: false, virtual: true, interfaceName: entry.ifaceName });
  }

  let defaultAddress = "127.0.0.1";
  if (cleanLanHost && seen.has(cleanLanHost)) {
    defaultAddress = cleanLanHost;
  } else if (bindHost === "0.0.0.0" || bindHost === "::") {
    defaultAddress =
      tailscaleEntries[0]?.ip
      ?? lanPrimaryEntries[0]?.ip
      ?? lan172Entries[0]?.ip
      ?? lanVirtualEntries[0]?.ip
      ?? addresses[0]?.ip
      ?? "127.0.0.1";
  } else if (bindHost && bindHost !== "127.0.0.1" && bindHost !== "::1" && isSafeSetupAddress(bindHost)) {
    if (!seen.has(bindHost)) {
      pushAddr(bindHost, isTailscaleIpv4(bindHost) ? "tailscale" : "lan", { primary: true });
    }
    defaultAddress = bindHost;
  }

  return { addresses, defaultAddress };
}

const ADAPTER_LABELS = new Map([
  ["apm", { zh: "APM", en: "APM" }],
  ...platformIdentities.flatMap(({ id, label, setupLabels, setupAliases = [] }) =>
    [id, ...setupAliases].map(key => [key, setupLabels ?? { zh: label, en: label }])),
]);

const ADAPTER_DETAIL_RULES = Object.freeze([
  { match: /原生写入就绪/, zh: "索引与原生写入就绪", en: "Index & native write ready" },
  { match: /等待消息可进入原\s*Codex\s*队列/i, zh: "会话可读 · 消息可入队", en: "Sessions readable · Queue active" },
  { match: /等待原\s*Codex\s*桌面连接恢复/i, zh: "会话可读 · 等待桌面端", en: "Sessions readable · Waiting for desktop" },
  { match: /本机会话使用投递桥/, zh: "会话可读 · 投递桥就绪", en: "Sessions readable · Bridge active" },
  { match: /投递桥尚未接入/, zh: "会话可读 · 只读模式", en: "Sessions readable · Read-only" },
  ...platformIdentities.flatMap(identity => identity.setupDetails ?? []),
  { match: /当前未启用/, zh: "未启用", en: "Not enabled" },
  { match: /暂不可用/, zh: "暂不可用", en: "Unavailable" },
]);

export function localizeAdapterStatus(item) {
  const id = String(item?.id ?? "").trim();
  const knownLabel = ADAPTER_LABELS.get(id.toLowerCase());
  const rawLabel = typeof item?.label === "string" && item.label.trim() ? item.label.trim() : id;
  const labelZh = knownLabel ? knownLabel.zh : rawLabel;
  const labelEn = knownLabel ? knownLabel.en : (CJK_RE.test(rawLabel) ? (id ? id.toUpperCase() : "Service") : rawLabel);

  const status = item?.status || (item?.ready ? "ready" : "not_configured");
  const rawDetail = typeof item?.detail === "string" ? item.detail.trim() : "";

  let detailZh = rawDetail;
  let detailEn = rawDetail;

  const matched = ADAPTER_DETAIL_RULES.find((rule) => rule.match.test(rawDetail));
  if (matched) {
    detailZh = matched.zh;
    detailEn = matched.en;
  } else if (!rawDetail) {
    detailZh = status === "ready" ? "已就绪" : status === "not_configured" ? "未配置" : "需检查";
    detailEn = status === "ready" ? "Ready" : status === "not_configured" ? "Not configured" : "Needs attention";
  } else if (CJK_RE.test(rawDetail)) {
    detailZh = rawDetail;
    detailEn = status === "ready" ? "Ready" : status === "not_configured" ? "Not configured" : "Needs attention";
  } else {
    detailEn = rawDetail;
    if (/^ready$/i.test(rawDetail)) detailZh = "已就绪";
    else if (/^not configured$/i.test(rawDetail)) detailZh = "未配置";
    else if (/^not active$/i.test(rawDetail)) detailZh = "未启动";
    else detailZh = rawDetail;
  }

  return {
    ...item,
    label: rawLabel,
    labelZh,
    labelEn,
    detail: rawDetail,
    detailZh,
    detailEn,
  };
}

export function buildSetupPairing({
  address,
  port,
  appKey,
  tailscaleUrl = "",
  publicUrl = "",
  hostLabel = hostname(),
  gatewayId = "",
}) {
  const cleanAddress = String(address ?? "").trim();
  if (!isSafeSetupAddress(cleanAddress)) {
    throw new RangeError("Invalid pairing address");
  }
  const hostPart = cleanAddress.includes(":") && !cleanAddress.startsWith("[")
    ? `[${cleanAddress}]`
    : cleanAddress;
  const lanUrl = `http://${hostPart}:${port}`;
  const effectiveTsUrl = tailscaleUrl || (isTailscaleIpv4(cleanAddress) ? lanUrl : "");
  const pairUri = buildPairingUri({
    lanUrl,
    tailscaleUrl: effectiveTsUrl,
    publicUrl,
    appKey,
    hostLabel,
    gatewayId,
  });
  const svg = renderQrSvg(pairUri);
  return { address: cleanAddress, lanUrl, tailscaleUrl: effectiveTsUrl, pairUri, svg };
}

function mapSentinelStatus(status) {
  if (status === "PASS") return "pass";
  if (status === "DEGRADED") return "warn";
  if (status === "BROKEN") return "error";
  return "skipped";
}

function summarizeGatewayCheck(gw) {
  if (!gw) return "No gateway probe data";
  if (gw.status === "PASS") {
    const parts = [];
    if (gw.version) parts.push(`v${gw.version}`);
    if (typeof gw.adapterCount === "number") parts.push(`${gw.readyAdapterCount ?? 0}/${gw.adapterCount} ready`);
    return parts.length ? `Healthy (${parts.join(", ")})` : "Healthy";
  }
  return gw.action || gw.brokenLayer || gw.degradedTo || gw.status;
}

function summarizeGatewayCheckZh(gw) {
  if (!gw) return "无探测数据";
  if (gw.status === "PASS") {
    const parts = [];
    if (gw.version) parts.push(`v${gw.version}`);
    if (typeof gw.adapterCount === "number") parts.push(`${gw.readyAdapterCount ?? 0}/${gw.adapterCount} 就绪`);
    return parts.length ? `正常（${parts.join(" · ")}）` : "正常";
  }
  return gw.action || gw.brokenLayer || gw.degradedTo || gw.status;
}

function summarizePlatformCheck(platform) {
  if (!platform) return "No platform probe data";
  if (platform.status === "PASS") {
    const extras = [];
    if (platform.version) extras.push(`v${platform.version}`);
    return extras.length ? `Ready (${extras.join(", ")})` : "Ready";
  }
  if (platform.status === "SKIPPED") {
    return platform.action || "Not installed or not active on this machine";
  }
  return platform.action || platform.brokenLayer || platform.degradedTo || platform.status;
}

function summarizePlatformCheckZh(platform) {
  if (!platform) return "无探测数据";
  if (platform.status === "PASS") {
    const extras = [];
    if (platform.version) extras.push(`v${platform.version}`);
    return extras.length ? `就绪（${extras.join(" · ")}）` : "就绪";
  }
  if (platform.status === "SKIPPED") {
    return platform.action || "未安装或未运行";
  }
  return platform.action || platform.brokenLayer || platform.degradedTo || platform.status;
}

export async function runSetupDiagnostics({
  config,
  rawConfig,
  port,
  timeoutMs = 2500,
  totalDeadlineMs = 8000,
  runSentinelImpl = runSentinel,
} = {}) {
  const effectiveRaw = {
    ...(rawConfig && typeof rawConfig === "object" ? rawConfig : {}),
    host: "127.0.0.1",
    port: port ?? rawConfig?.port ?? config?.port ?? 8899,
    appKey: config?.appKey ?? rawConfig?.appKey,
  };
  const report = await runSentinelImpl({
    configPath: config?.configFile && existsSync(config.configFile) ? config.configFile : undefined,
    rawConfig: effectiveRaw,
    timeoutMs,
    totalDeadlineMs,
  });

  const checks = [];
  if (report?.gateway) {
    const summaryEn = summarizeGatewayCheck(report.gateway);
    checks.push({
      id: "gateway",
      name: "Gateway",
      nameZh: "网关",
      nameEn: "Gateway",
      status: mapSentinelStatus(report.gateway.status),
      rawStatus: report.gateway.status,
      summary: summaryEn,
      summaryEn,
      summaryZh: summarizeGatewayCheckZh(report.gateway),
      ...(report.gateway.action ? { action: report.gateway.action } : {}),
    });
  }
  for (const platform of report?.platforms ?? []) {
    const id = String(platform.id ?? "adapter");
    const known = ADAPTER_LABELS[id.toLowerCase()];
    const displayName = known?.en ?? (id === "codex" ? "Codex" : id === "antigravity" ? "Antigravity" : id);
    const summaryEn = summarizePlatformCheck(platform);
    checks.push({
      id,
      name: displayName,
      nameZh: known?.zh ?? displayName,
      nameEn: displayName,
      status: mapSentinelStatus(platform.status),
      rawStatus: platform.status,
      summary: summaryEn,
      summaryEn,
      summaryZh: summarizePlatformCheckZh(platform),
      ...(platform.action ? { action: platform.action } : {}),
    });
  }

  return {
    ok: true,
    checkedAt: report?.checkedAt ?? new Date().toISOString(),
    status: report?.status ?? "SKIPPED",
    checks,
  };
}

function runExecFile(execFileImpl, file, args, opts) {
  if (execFileImpl === execFile) {
    return execFileAsync(file, args, opts);
  }
  return new Promise((resolve, reject) => {
    let settled = false;
    const done = (err, stdout = "", stderr = "") => {
      if (settled) return;
      settled = true;
      if (err) reject(err);
      else resolve({ stdout: String(stdout ?? ""), stderr: String(stderr ?? "") });
    };
    try {
      const ret = execFileImpl(file, args, opts, done);
      if (ret && typeof ret.then === "function") {
        ret.then(
          (val) => {
            if (settled) return;
            settled = true;
            if (typeof val === "string") resolve({ stdout: val, stderr: "" });
            else resolve({ stdout: String(val?.stdout ?? ""), stderr: String(val?.stderr ?? "") });
          },
          (err) => {
            if (settled) return;
            settled = true;
            reject(err);
          },
        );
      }
    } catch (err) {
      done(err);
    }
  });
}

function assertValidFirewallPort(port) {
  if (typeof port !== "number" || !Number.isInteger(port) || port < 1024 || port > 65535) {
    throw new RangeError("Firewall port must be an integer between 1024 and 65535");
  }
  return port;
}

export function firewallRuleNameForPort(port) {
  const safePort = assertValidFirewallPort(port);
  return `${FIREWALL_RULE_PREFIX} ${safePort}`;
}

export function buildFirewallCommands(port) {
  const safePort = assertValidFirewallPort(port);
  const ruleName = `${FIREWALL_RULE_PREFIX} ${safePort}`;
  return {
    ruleName,
    allowCommand: `netsh advfirewall firewall add rule name="${ruleName}" dir=in action=allow protocol=TCP localport=${safePort}`,
    removeCommand: `netsh advfirewall firewall delete rule name="${ruleName}"`,
  };
}

export function buildFirewallDisableCommand(ruleName) {
  if (!safeRuleName(ruleName)) return "";
  return `netsh advfirewall firewall set rule name="${ruleName}" new enable=no`;
}

function localPortMatches(spec, targetPort) {
  if (typeof spec !== "string") return false;
  const trimmed = spec.trim();
  if (!trimmed || /^(?:any|任何|all)$/i.test(trimmed)) return false;
  for (const rawPart of trimmed.split(",")) {
    const part = rawPart.trim();
    if (!part) continue;
    const rangeMatch = /^(\d{1,5})\s*-\s*(\d{1,5})$/.exec(part);
    if (rangeMatch) {
      const low = Number(rangeMatch[1]);
      const high = Number(rangeMatch[2]);
      if (Number.isInteger(low) && Number.isInteger(high) && low <= targetPort && targetPort <= high) {
        return true;
      }
      continue;
    }
    if (/^\d{1,5}$/.test(part) && Number(part) === targetPort) {
      return true;
    }
  }
  return false;
}

function parseNetshRuleBlocks(output) {
  if (typeof output !== "string" || !output.trim()) return [];
  const rules = [];
  let current = null;
  for (const rawLine of output.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || /^-+$/.test(line)) continue;
    const match = /^([^:：]+)[:：]\s*(.*)$/.exec(line);
    if (!match) continue;
    const key = match[1].trim();
    const value = match[2].trim();
    if (/^(?:rule\s*name|规则名称|規則名稱)$/i.test(key)) {
      if (current) rules.push(current);
      current = { ruleName: value, enabled: null, direction: "", protocol: "", localPort: "", action: "" };
      continue;
    }
    if (!current) continue;
    if (/^(?:enabled|已启用|已啟用)$/i.test(key)) {
      if (/^(?:yes|是|true)$/i.test(value)) current.enabled = true;
      if (/^(?:no|否|false)$/i.test(value)) current.enabled = false;
    } else if (/^(?:direction|方向)$/i.test(key)) {
      if (/^(?:in|入|入站)$/i.test(value)) current.direction = "in";
      else if (/^(?:out|出|出站)$/i.test(value)) current.direction = "out";
      else current.direction = value.toLowerCase();
    } else if (/^(?:protocol|协议|協議)$/i.test(key)) {
      current.protocol = value.toUpperCase();
    } else if (/^(?:localport|本地端口|本機連接埠)$/i.test(key)) {
      current.localPort = value;
    } else if (/^(?:action|操作|動作)$/i.test(key)) {
      if (/^(?:allow|允许|允許)$/i.test(value)) current.action = "allow";
      else if (/^(?:block|阻止|封鎖)$/i.test(value)) current.action = "block";
      else current.action = value.toLowerCase();
    }
  }
  if (current) rules.push(current);
  return rules;
}

export function parseFirewallRuleOutput(output, port) {
  const safePort = assertValidFirewallPort(port);
  const expectedRuleName = `${FIREWALL_RULE_PREFIX} ${safePort}`.toLowerCase();
  let managedRulePresent = false;
  let portAllowed = false;
  const blockingRules = [];
  const seenBlocking = new Set();

  const rules = parseNetshRuleBlocks(output);
  const names = new Map();
  for (const rule of rules) {
    const key = rule.ruleName.toLowerCase();
    names.set(key, (names.get(key) ?? 0) + 1);
  }
  for (const rule of rules) {
    if (!rule.enabled || rule.direction !== "in") continue;
    const tcpCompatible = !rule.protocol
      || rule.protocol === "TCP"
      || rule.protocol === "6"
      || rule.protocol === "ANY"
      || rule.protocol === "任何";
    const portMatched = localPortMatches(rule.localPort, safePort);

    if (rule.action === "allow") {
      if (rule.ruleName.toLowerCase() === expectedRuleName && tcpCompatible && (portMatched || !rule.localPort)) {
        managedRulePresent = true;
        portAllowed = true;
      } else if (tcpCompatible && portMatched) {
        portAllowed = true;
      }
    } else if (rule.action === "block") {
      if (/tailscale/i.test(rule.ruleName) || (tcpCompatible && portMatched)) {
        const cleanName = String(rule.ruleName ?? "").replace(/[\r\n\x00-\x1f\x7f]/g, "").trim();
        const key = cleanName.toLowerCase();
        if (cleanName && !seenBlocking.has(key)) {
          seenBlocking.add(key);
          blockingRules.push({
            name: cleanName,
            disableCommand: names.get(key) === 1 ? buildFirewallDisableCommand(rule.ruleName) : "",
          });
        }
      }
    }
  }

  return {
    [firewallInventory]: rules.length && rules.every(r => r.action && r.direction && typeof r.enabled === "boolean")
      ? historyInventory(rules, safePort, new Set(blockingRules.map(r => r.name))) : null,
    managedRulePresent,
    portAllowed,
    customBlockNotice: blockingRules.length > 0,
    blockingRules,
  };
}

export async function inspectFirewallStatus({
  port = 8899,
  platform = process.platform,
  execFileImpl = execFile,
} = {}) {
  const numericPort = Number(port);
  const safePort = Number.isInteger(numericPort) && numericPort >= 1024 && numericPort <= 65535 ? numericPort : 8899;
  const { ruleName, allowCommand, removeCommand } = buildFirewallCommands(safePort);

  if (platform !== "win32") {
    return {
      supported: false,
      platform,
      port: safePort,
      status: "not_applicable",
      ruleName,
      managedRulePresent: false,
      portAllowed: false,
      customBlockNotice: false,
      blockingRules: [],
      command: null,
      removeCommand: null,
    };
  }

  try {
    const { stdout } = await runExecFile(
      execFileImpl,
      "netsh.exe",
      ["advfirewall", "firewall", "show", "rule", "name=all"],
      {
        timeout: FIREWALL_PROBE_TIMEOUT_MS,
        maxBuffer: FIREWALL_MAX_BUFFER_BYTES,
        windowsHide: true,
        encoding: "buffer",
      },
    );
    let output = stdout;
    if (Buffer.isBuffer(stdout)) {
      try { output = new TextDecoder("utf-8", {fatal:true}).decode(stdout); }
      catch { output = new TextDecoder("gb18030").decode(stdout); }
    }
    const parsed = parseFirewallRuleOutput(output, safePort);
    return {
      supported: true,
      platform: "win32",
      port: safePort,
      status: parsed.portAllowed ? "allowed" : "not_allowed",
      [firewallInventory]: parsed[firewallInventory],
      ruleName,
      managedRulePresent: parsed.managedRulePresent,
      portAllowed: parsed.portAllowed,
      customBlockNotice: parsed.customBlockNotice,
      blockingRules: parsed.blockingRules,
      command: allowCommand,
      removeCommand,
    };
  } catch {
    return {
      supported: true,
      platform: "win32",
      port: safePort,
      status: "unknown",
      ruleName,
      managedRulePresent: false,
      portAllowed: false,
      customBlockNotice: false,
      blockingRules: [],
      command: allowCommand,
      removeCommand,
    };
  }
}

export async function applyFirewallAction({
  action,
  port,
  platform = process.platform,
  execFileImpl = execFile,
} = {}) {
  if (action !== "allow" && action !== "remove") {
    throw new RangeError("Firewall action must be 'allow' or 'remove'");
  }
  const safePort = assertValidFirewallPort(port);
  const { ruleName, allowCommand, removeCommand } = buildFirewallCommands(safePort);
  const command = action === "allow" ? allowCommand : removeCommand;

  if (platform !== "win32") {
    const firewall = await inspectFirewallStatus({ port: safePort, platform, execFileImpl });
    return {
      applied: false,
      supported: false,
      needsElevation: false,
      command: null,
      firewall,
    };
  }

  const args = action === "allow"
    ? [
        "advfirewall",
        "firewall",
        "add",
        "rule",
        `name=${ruleName}`,
        "dir=in",
        "action=allow",
        "protocol=TCP",
        `localport=${safePort}`,
      ]
    : [
        "advfirewall",
        "firewall",
        "delete",
        "rule",
        `name=${ruleName}`,
      ];

  try {
    await runExecFile(execFileImpl, "netsh.exe", args, {
      timeout: FIREWALL_APPLY_TIMEOUT_MS,
      windowsHide: true,
      encoding: "utf8",
    });
    const firewall = await inspectFirewallStatus({ port: safePort, platform, execFileImpl });
    return {
      applied: true,
      needsElevation: false,
      command,
      firewall,
    };
  } catch (err) {
    const combined = [err?.stdout, err?.stderr, err?.message].filter(Boolean).join("\n");
    if (action === "remove" && /no rules match|没有与指定标准相匹配|找不到符合/i.test(combined)) {
      const firewall = await inspectFirewallStatus({ port: safePort, platform, execFileImpl });
      return {
        applied: true,
        needsElevation: false,
        command,
        firewall,
      };
    }
    const needsElevation =
      /elevation|administrator|requires elevation|access is denied|请求的操作需要提升|需要提升|管理员|拒绝访问/i.test(combined)
      || err?.code === "EACCES"
      || err?.code === "EPERM"
      || err?.code === 1;
    const firewall = await inspectFirewallStatus({ port: safePort, platform, execFileImpl });
    return {
      applied: false,
      needsElevation,
      command,
      ...(!needsElevation && err?.message ? { message: err.message } : {}),
      firewall,
    };
  }
}

export const defaultSetupProvider = Object.freeze({
  desktopEntry,
  browserBridge,
  extraFields: SETUP_EXTRA_FIELDS,
  isSafeAddress: isSafeSetupAddress,
  enumerateAddresses: enumerateSetupAddresses,
  localizeAdapter: localizeAdapterStatus,
  buildPairing: buildSetupPairing,
  renderQrSvg,
  generateAppKey,
  validateConfigFile: (tempPath) => readConfig(tempPath),
  runDiagnostics: runSetupDiagnostics,
  inspectFirewall: inspectFirewallStatus,
  applyFirewall: applyFirewallAction,
  inspectAutostart,
  applyAutostart,
  inspectTailscale: detectTailscaleEnvironment,
  inspectSshSetup,
  discoveredPeers,
  checkLiteUpdate: checkLiteGatewayUpdate,
  applyLiteUpdate: applyLiteGatewayUpdate,
  isPortableInstall,
  readReleaseVersion: readInstalledGatewayVersion,
});
