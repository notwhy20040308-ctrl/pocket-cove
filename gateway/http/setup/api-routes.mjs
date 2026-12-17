import { randomBytes } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import { copyFile, readFile, rename, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { HttpError, now } from "../../shared/common.mjs";
import { body } from "../request.mjs";
import { json } from "../json-response.mjs";
import { discoverPlatforms } from "../runtime-routes.mjs";
import { buildMaintenanceStatus } from "../../tools/setup/ssh-setup.mjs";
import { enrollment } from "../../tools/setup/terminal-enrollment.mjs";
import { firewallInventory } from "../../tools/setup/setup-provider.mjs";
import { firewallHistory } from "../../tools/setup/firewall-history.mjs";
import { readMobileActivity } from "./mobile-activity.mjs";
import { assertLocalOrigin, assertSetupAuth, maskSecret } from "./security.mjs";

const VALID_BIND_HOSTS = new Set(["0.0.0.0", "127.0.0.1", "::1", "::"]);
const CONTROL_CHARS_RE = /[\x00-\x1f\x7f]/;
const GATEWAY_UUID_RE = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

async function readLocalGatewayId(stateDir) {
  if (!stateDir) return null;
  try {
    const raw = (await readFile(join(stateDir, "gateway-id"), "utf8")).trim().toLowerCase();
    return GATEWAY_UUID_RE.test(raw) ? raw : null;
  } catch {
    return null;
  }
}

function buildLocalMaintenanceStatus({
  addresses = [],
  tailscale = null,
  sshSetup,
  gatewayVersion,
  localGatewayId,
  observedAt,
}) {
  const tsAddr = addresses.find((a) => a.kind === "tailscale")?.ip ?? null;
  const lanAddr = addresses.find((a) => a.kind === "lan" && !a.virtual)?.ip
    ?? addresses.find((a) => a.kind === "lan")?.ip
    ?? null;
  let network;
  if (tailscale?.connected) {
    network = { state: "reachable", route: "direct", rttMs: null, address: tailscale.primaryIp || tsAddr, observedAt };
  } else if (lanAddr) {
    network = { state: "reachable", route: "direct", rttMs: null, address: lanAddr, observedAt };
  } else if (tailscale?.status === "installed_offline") {
    network = { state: "offline", route: "unknown", rttMs: null, address: null, observedAt };
  } else {
    network = { state: "unknown", route: "unknown", rttMs: null, address: null, observedAt };
  }

  const sshState = sshSetup && typeof sshSetup.state === "string"
    ? sshSetup.state
    : sshSetup === null
      ? "unavailable"
      : "unknown";

  return buildMaintenanceStatus({
    observedAt,
    network,
    gateway: {
      state: "online",
      version: gatewayVersion,
      gatewayId: localGatewayId,
      observedAt,
    },
    ssh: {
      state: sshState,
      observedAt,
    },
  });
}

async function readRawConfigFile(configPath) {
  if (!configPath || !existsSync(configPath)) return null;
  const rawText = (await readFile(configPath, "utf8")).replace(/^\uFEFF/, "");
  const parsed = JSON.parse(rawText);
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new HttpError(500, "INVALID_CONFIG_FILE", "配置文件格式无效");
  }
  return parsed;
}

async function atomicUpdateConfigFile(configPath, provider, mutate) {
  const existing = await readRawConfigFile(configPath);
  if (!existing) {
    throw new HttpError(409, "CONFIG_PATH_UNAVAILABLE", "当前网关未绑定可写的配置文件");
  }
  const nextRaw = { ...existing };
  mutate(nextRaw);

  const tempPath = `${configPath}.tmp.${process.pid}.${randomBytes(4).toString("hex")}`;
  const serialized = JSON.stringify(nextRaw, null, 2) + "\n";
  try {
    await writeFile(tempPath, serialized, { encoding: "utf8", mode: 0o600 });
    try {
      await provider.validateConfigFile(tempPath);
    } catch (error) {
      throw new HttpError(422, "INVALID_CONFIG", error?.message || "配置校验未通过");
    }
    if (existsSync(configPath)) {
      await copyFile(configPath, `${configPath}.bak`);
    }
    await rename(tempPath, configPath);
    return nextRaw;
  } catch (error) {
    await rm(tempPath, { force: true }).catch(() => {});
    throw error;
  }
}

function readExtraValues(source, extraFields) {
  const values = {};
  for (const field of extraFields) {
    const raw = source?.[field.key];
    if (field.kind === "stringArray") {
      values[field.key] = Array.isArray(raw) ? raw.filter((item) => typeof item === "string") : [];
    } else {
      values[field.key] = typeof raw === "string" ? raw : "";
    }
  }
  return values;
}

function sameExtraValue(a, b, kind) {
  if (kind === "stringArray") {
    const left = Array.isArray(a) ? a : [];
    const right = Array.isArray(b) ? b : [];
    return left.length === right.length && left.every((item, idx) => item === right[idx]);
  }
  return (a ?? "") === (b ?? "");
}

function validateConfigPatch(payload, extraFields) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    throw new HttpError(400, "INVALID_JSON", "请提交 JSON 配置对象");
  }
  const patch = {};

  if (payload.host !== undefined) {
    if (typeof payload.host !== "string" || !VALID_BIND_HOSTS.has(payload.host.trim())) {
      throw new HttpError(422, "INVALID_CONFIG", "监听地址仅支持 0.0.0.0、127.0.0.1、:: 或 ::1");
    }
    patch.host = payload.host.trim();
  }

  if (payload.port !== undefined) {
    if (typeof payload.port !== "number" || !Number.isInteger(payload.port) || payload.port < 1024 || payload.port > 65535) {
      throw new HttpError(422, "INVALID_CONFIG", "端口必须是 1024 至 65535 之间的整数");
    }
    patch.port = payload.port;
  }

  for (const field of extraFields) {
    if (payload[field.key] === undefined) continue;
    const raw = payload[field.key];
    if (field.kind === "string") {
      if (raw === null) {
        patch[field.key] = "";
        continue;
      }
      if (typeof raw !== "string") {
        throw new HttpError(422, "INVALID_CONFIG", `${field.key} 必须是字符串`);
      }
      const trimmed = raw.trim();
      if (trimmed.length > (field.maxLength ?? 500) || CONTROL_CHARS_RE.test(trimmed)) {
        throw new HttpError(422, "INVALID_CONFIG", `${field.key} 长度超限或包含非法控制字符`);
      }
      patch[field.key] = trimmed;
    } else if (field.kind === "stringArray") {
      if (raw === null) {
        patch[field.key] = [];
        continue;
      }
      if (!Array.isArray(raw)) {
        throw new HttpError(422, "INVALID_CONFIG", `${field.key} 必须是字符串数组`);
      }
      if (raw.length > (field.maxItems ?? 32)) {
        throw new HttpError(422, "INVALID_CONFIG", `${field.key} 最多支持 ${field.maxItems ?? 32} 项`);
      }
      const cleaned = [];
      for (const item of raw) {
        if (typeof item !== "string") {
          throw new HttpError(422, "INVALID_CONFIG", `${field.key} 的每一项必须是字符串`);
        }
        const trimmed = item.trim();
        if (!trimmed || trimmed.length > (field.maxItemLength ?? 1024) || CONTROL_CHARS_RE.test(trimmed)) {
          throw new HttpError(422, "INVALID_CONFIG", `${field.key} 包含空项、超长路径或非法字符`);
        }
        cleaned.push(trimmed);
      }
      patch[field.key] = cleaned;
    }
  }

  return patch;
}

function classifyAdapterStatus(item) {
  if (item?.ready === true) return "ready";
  const detail = String(item?.detail ?? "");
  if (/未配置|未启用|not configured|not found|disabled/i.test(detail)) return "not_configured";
  return "issue";
}

export function createSetupApiHandler({
  config,
  registry,
  extensions = [],
  gatewayId = "",
  gatewayVersion = "0.0.0",
  token,
  close,
  setupProvider,
  hostLabel,
  ifaces,
}) {
  async function resolveGatewayId() {
    const live = typeof gatewayId === "string" ? gatewayId.trim().toLowerCase() : "";
    if (GATEWAY_UUID_RE.test(live)) return live;
    return await readLocalGatewayId(config?.stateDir);
  }
  const terminal = enrollment(config, {
    ...(setupProvider.terminalLink ? { link: setupProvider.terminalLink } : {}),
    ...(setupProvider.readTailscaleStatus ? { readStatus: setupProvider.readTailscaleStatus } : {}),
    ...(setupProvider.probeGateway ? { probeGateway: setupProvider.probeGateway } : {}),
    ...(setupProvider.probeSsh ? { probeSsh: setupProvider.probeSsh } : {}),
  });
  const bridge = setupProvider.browserBridge;
  const extraFields = setupProvider.extraFields ?? [];
  let firewallQueue = Promise.resolve();
  let autostartQueue = Promise.resolve();
  let updateInProgress = false;

  function currentMobileActivity() {
    if (typeof setupProvider.getMobileActivity === "function") {
      return setupProvider.getMobileActivity();
    }
    return readMobileActivity(config);
  }

  function isPortable() {
    return typeof setupProvider.isPortableInstall === "function"
      ? Boolean(setupProvider.isPortableInstall())
      : false;
  }

  function sequenceAutostart(task) {
    const result = autostartQueue.then(task);
    autostartQueue = result.catch(() => {});
    return result;
  }

  let configWrites = Promise.resolve();
  function updateConfig(path, mutate) {
    const result = configWrites.then(() => atomicUpdateConfigFile(path, setupProvider, mutate));
    configWrites = result.catch(() => {});
    return result;
  }

  function bridgeStatus(raw, adapters) {
    if (!bridge) return null;
    const adapter = adapters.find(item => item.id === bridge.id);
    const settings = bridge.settings(raw);
    return {
      label: bridge.label,
      ...settings,
      adapterLoaded: Boolean(adapter),
      browserConnected: Boolean(adapter?.ready),
      canLaunch: Boolean(typeof bridge.launch === "function" && bridge.canLaunch !== false && configPathOf()),
      restartRequired: bridge.needsRestart(raw, config),
      commands: bridge.commands(configPathOf()),
    };
  }

  function sequenceFirewall(task) {
    const result = firewallQueue.then(task);
    firewallQueue = result.catch(() => {});
    return result;
  }

  function history(options) {
    try { return { available: true, ...firewallHistory(config.stateDir, options) }; }
    catch { return { available: false, error: "HISTORY_UNAVAILABLE" }; }
  }

  function inspectWithHistory(port, options = {}) {
    return sequenceFirewall(async () => {
      const firewall = await setupProvider.inspectFirewall?.({ port }).catch(() => null);
      const inventory = firewall?.[firewallInventory];
      const observed = Array.isArray(inventory);
      const result = history({ ...options, inventory });
      if (!observed && result.entries) {
        for (const entry of result.entries) entry.restoreCommand = null;
      }
      return { firewall, firewallHistory: { ...result, observed } };
    });
  }

  let initialDisk = null;
  if (typeof config?.configFile === "string" && config.configFile.trim() && existsSync(config.configFile.trim())) {
    try {
      const parsed = JSON.parse(readFileSync(config.configFile.trim(), "utf8").replace(/^\uFEFF/, ""));
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) initialDisk = parsed;
    } catch { /* ignore unreadable initial config */ }
  }
  const initialSnapshot = {
    host: typeof initialDisk?.host === "string" ? initialDisk.host : (config?.host ?? "127.0.0.1"),
    port: initialDisk?.port !== undefined && Number.isInteger(Number(initialDisk.port))
      ? Number(initialDisk.port)
      : (config?.port ?? 8899),
    extra: readExtraValues(initialDisk ?? config, extraFields),
  };

  function configPathOf() {
    return typeof config?.configFile === "string" && config.configFile.trim() ? config.configFile.trim() : null;
  }

  async function collectSanitizedConfig(rawDisk) {
    const source = rawDisk ?? config ?? {};
    return {
      host: typeof source.host === "string" ? source.host : (config?.host ?? "127.0.0.1"),
      port: Number.isInteger(Number(source.port)) ? Number(source.port) : (config?.port ?? 8899),
      ...readExtraValues(source, extraFields),
      appKeyPresent: Boolean(config?.appKey || source.appKey),
      appKeyMasked: maskSecret(config?.appKey || source.appKey || ""),
    };
  }

  function computeRestartReasons(rawDisk) {
    if (!rawDisk) return [];
    const reasons = [];
    if (bridge?.needsRestart(rawDisk, config)) reasons.push("browserBridge");
    const diskHost = typeof rawDisk.host === "string" ? rawDisk.host : initialSnapshot.host;
    if (diskHost !== initialSnapshot.host) reasons.push("host");
    const diskPort = rawDisk.port !== undefined ? Number(rawDisk.port) : initialSnapshot.port;
    if (Number.isInteger(diskPort) && diskPort !== initialSnapshot.port) reasons.push("port");
    const diskExtra = readExtraValues(rawDisk, extraFields);
    for (const field of extraFields) {
      if (!field.restartOnChange) continue;
      if (!sameExtraValue(diskExtra[field.key], initialSnapshot.extra[field.key], field.kind)) {
        reasons.push(field.key);
      }
    }
    return reasons;
  }

  async function collectAdapters(rawDisk) {
    const localize = typeof setupProvider.localizeAdapter === "function"
      ? (entry) => setupProvider.localizeAdapter(entry)
      : (entry) => entry;
    const list = [];
    if (registry) {
      const platforms = await discoverPlatforms(registry, undefined, { readOnly: true });
      for (const platform of platforms) {
        if (!registry.get(platform.id)) continue;
        list.push(localize({
          id: platform.id,
          label: platform.label || platform.id,
          ready: Boolean(platform.ready),
          status: classifyAdapterStatus(platform),
          detail: typeof platform.detail === "string" ? platform.detail : "",
          ...(platform.desktopBridge && { desktopBridge: platform.desktopBridge }),
        }));
      }
    }
    const probes = extensions.flatMap((ext) => ext.healthProbes ?? []);
    for (const [key, probe] of probes) {
      const isApm = key === "apm";
      if (isApm && !config?.apmConnectionFile && !rawDisk?.apmConnectionFile) continue;
      try {
        const res = await probe({ readOnly: true });
        list.push(localize({
          id: key,
          label: key.toUpperCase(),
          ready: Boolean(res?.ready),
          status: classifyAdapterStatus(res),
          detail: typeof res?.detail === "string" ? res.detail : "",
        }));
      } catch {
        list.push(localize({
          id: key,
          label: key.toUpperCase(),
          ready: false,
          status: "issue",
          detail: "暂不可用",
        }));
      }
    }
    return list;
  }

  return async function handleSetupApi(req, res, url, actualPort) {
    assertSetupAuth(req, { setupToken: token, controlToken: config?.controlToken });
    const path = url.pathname;
    const livePort = actualPort ?? (Number.isInteger(config?.port) && config.port > 0 ? config.port : 8899);

    if (path === "/__agent_pocket/setup/terminal") {
      if (req.method === "GET") {
        json(res, 200, {ok:true,...await terminal.pending()});
      } else if (req.method === "POST") {
        assertLocalOrigin(req, actualPort);
        const input = await body(req, 2048);
        if (input?.action === "request") {
          json(res, 200, await terminal.request(input.gatewayId));
          return true;
        }
        const result = await terminal.confirm(input).catch(() => ({ok:false, code:"REQUEST_CHANGED"}));
        json(res, 200, result);
      } else throw new HttpError(405,"METHOD_NOT_ALLOWED","Use GET or POST");
      return true;
    }

    if (path === "/__agent_pocket/setup/peers") {
      if (req.method !== "GET") throw new HttpError(405, "METHOD_NOT_ALLOWED", "GET only");
      const rows = await terminal.peers(() => setupProvider.discoveredPeers?.());
      json(res, 200, { ok: true, peers: rows.map(({ name, gatewayId, incomingOnly }) =>
        ({ name, gatewayId, ...(incomingOnly ? {incomingOnly:true} : {}) })) });
      return true;
    }

    if (path === "/__agent_pocket/setup/maintenance-status") {
      if (req.method !== "GET") throw new HttpError(405, "METHOD_NOT_ALLOWED", "GET only");
      const observedAt = now();
      const { addresses } = typeof setupProvider.enumerateAddresses === "function"
        ? setupProvider.enumerateAddresses({
          ...(ifaces !== undefined ? { ifaces } : {}),
          bindHost: config?.host ?? "127.0.0.1",
          lanHost: config?.lanHost,
          port: livePort,
        })
        : { addresses: [] };
      const tailscale = typeof setupProvider.inspectTailscale === "function"
        ? setupProvider.inspectTailscale({ ...(ifaces !== undefined ? { ifaces } : {}) })
        : null;
      const [sshSetup, localGatewayId, peerSnapshot] = await Promise.all([
        Promise.resolve().then(() => setupProvider.inspectSshSetup?.()).catch(() => undefined),
        readLocalGatewayId(config?.stateDir),
        terminal.maintenanceStatus({
          discover: typeof setupProvider.discoveredPeers === "function" ? () => setupProvider.discoveredPeers() : undefined,
          now: () => observedAt,
        }),
      ]);
      const local = buildLocalMaintenanceStatus({
        addresses,
        tailscale,
        sshSetup,
        gatewayVersion,
        localGatewayId,
        observedAt,
      });
      json(res, 200, {
        ok: true,
        observedAt,
        local,
        peers: peerSnapshot.peers,
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/status") {
      if (req.method !== "GET") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 GET 读取连接状态");
      json(res, 200, {
        ok: true,
        version: gatewayVersion,
        port: livePort,
        mobileActivity: currentMobileActivity(),
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/update-check") {
      if (req.method !== "GET") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 GET 检查更新");
      if (typeof setupProvider.checkLiteUpdate !== "function") {
        throw new HttpError(501, "UPDATE_UNSUPPORTED", "当前实例不支持在线检查更新");
      }
      const installedVersion = typeof setupProvider.readReleaseVersion === "function"
        ? setupProvider.readReleaseVersion()
        : gatewayVersion;
      const check = await setupProvider.checkLiteUpdate({ currentVersion: installedVersion });
      json(res, 200, {
        ...check,
        portableInstall: isPortable(),
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/update-apply") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 应用更新");
      assertLocalOrigin(req, actualPort);
      const payload = await body(req, 4 * 1024);
      if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
        throw new HttpError(400, "INVALID_JSON", "请提交 JSON 请求对象");
      }
      if (payload.confirm !== true) {
        throw new HttpError(422, "CONFIRMATION_REQUIRED", "请确认后再应用轻量更新");
      }
      if (typeof setupProvider.checkLiteUpdate !== "function" || typeof setupProvider.applyLiteUpdate !== "function") {
        throw new HttpError(501, "UPDATE_UNSUPPORTED", "当前实例不支持一键轻量更新");
      }
      if (!isPortable()) {
        throw new HttpError(409, "UPDATE_PORTABLE_ONLY", "仅便携安装包支持页面一键更新，源码目录请使用 git pull");
      }
      if (updateInProgress) {
        throw new HttpError(409, "UPDATE_IN_PROGRESS", "已有更新正在执行，请稍候");
      }
      updateInProgress = true;
      try {
        const installedVersion = typeof setupProvider.readReleaseVersion === "function"
        ? setupProvider.readReleaseVersion()
        : gatewayVersion;
      const check = await setupProvider.checkLiteUpdate({ currentVersion: installedVersion });
        if (!check?.ok) {
          throw new HttpError(502, "UPDATE_CHECK_FAILED", check?.error || "检查更新失败");
        }
        if (!check.updateAvailable) {
          json(res, 200, {
            ok: true,
            applied: false,
            alreadyUpToDate: true,
            currentVersion: check.currentVersion,
            latestVersion: check.latestVersion,
            tagName: check.tagName,
          });
          return true;
        }
        if (!check.zipUrl || !check.sha256Url) {
          throw new HttpError(502, "MISSING_RELEASE_ASSETS", "发布包缺少便携 ZIP 或 SHA256SUMS 校验文件");
        }
        const applied = await setupProvider.applyLiteUpdate({
          zipUrl: check.zipUrl,
          sha256Url: check.sha256Url,
          zipName: check.zipName || "",
        });
        json(res, 200, {
          ok: true,
          applied: true,
          restartRequired: true,
          currentVersion: check.currentVersion,
          latestVersion: check.latestVersion,
          tagName: check.tagName,
          sha256: applied.sha256,
          updatedEntries: applied.updatedEntries,
        });
        return true;
      } finally {
        updateInProgress = false;
      }
    }

    if (path === "/__agent_pocket/setup/state") {
      if (req.method !== "GET") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 GET 读取配置状态");
      const observedAt = now();
      const configPath = configPathOf();
      const rawDisk = await readRawConfigFile(configPath).catch(() => null);
      const { addresses, defaultAddress } = setupProvider.enumerateAddresses({
        ...(ifaces !== undefined ? { ifaces } : {}),
        bindHost: config?.host ?? "127.0.0.1",
        lanHost: config?.lanHost,
        port: livePort,
      });
      const tailscale = typeof setupProvider.inspectTailscale === "function"
        ? setupProvider.inspectTailscale({ ...(ifaces !== undefined ? { ifaces } : {}) })
        : null;
      const tsAddr = addresses.find((a) => a.kind === "tailscale")?.url || (tailscale?.primaryIp ? `http://${tailscale.primaryIp}:${livePort}` : "");
      const [adapters, sshSetup, localGatewayId, autostart] = await Promise.all([
        collectAdapters(rawDisk),
        setupProvider.inspectSshSetup?.(),
        resolveGatewayId(),
        typeof setupProvider.inspectAutostart === "function"
          ? setupProvider.inspectAutostart({ configPath, stateDir: config?.stateDir }).catch(() => null)
          : null,
      ]);
      const pairing = setupProvider.buildPairing({
        address: defaultAddress,
        port: livePort,
        appKey: config?.appKey ?? "",
        tailscaleUrl: tsAddr,
        hostLabel,
        gatewayId: localGatewayId ?? "",
      });
      const maintenanceStatus = buildLocalMaintenanceStatus({
        addresses,
        tailscale,
        sshSetup,
        gatewayVersion,
        localGatewayId,
        observedAt,
      });
      const sanitizedConfig = await collectSanitizedConfig(rawDisk);
      const restartReasons = computeRestartReasons(rawDisk);
      const { firewall, firewallHistory: historySummary } = await inspectWithHistory(livePort);

      json(res, 200, {
        ok: true,
        version: gatewayVersion,
        bindHost: config?.host ?? "127.0.0.1",
        port: livePort,
        canShutdown: typeof close === "function",
        configPath,
        configWritable: Boolean(configPath && existsSync(configPath)),
        hostLabel,
        addresses,
        defaultAddress,
        tailscale,
        sshSetup,
        maintenanceStatus,
        pairing: {
          appKeyMasked: maskSecret(config?.appKey ?? ""),
          appKey: config?.appKey ?? "",
          defaultAddress,
          pairUri: pairing.pairUri,
          svg: pairing.svg,
        },
        firewall,
        firewallHistory: historySummary,
        autostart,
        mobileActivity: currentMobileActivity(),
        portableInstall: isPortable(),
        desktopLauncherSupported: process.platform === "win32" && Boolean(configPath),
        adapters,
        browserBridge: bridgeStatus(rawDisk ?? config, adapters),
        fields: extraFields,
        config: sanitizedConfig,
        restartRequired: restartReasons.length > 0,
        restartReasons,
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/qr") {
      if (req.method !== "GET") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 GET 获取配对二维码");
      const { addresses, defaultAddress } = setupProvider.enumerateAddresses({
        ...(ifaces !== undefined ? { ifaces } : {}),
        bindHost: config?.host ?? "127.0.0.1",
        lanHost: config?.lanHost,
        port: livePort,
      });
      const requested = (url.searchParams.get("address") ?? defaultAddress).trim();
      if (!setupProvider.isSafeAddress(requested)) {
        throw new HttpError(400, "INVALID_ADDRESS", "无效的配对地址");
      }
      const tsAddr = requested === "127.0.0.1" || requested === "::1"
        ? ""
        : (addresses.find((a) => a.kind === "tailscale")?.url || "");
      const localGatewayId = await resolveGatewayId();
      const pairing = setupProvider.buildPairing({
        address: requested,
        port: livePort,
        appKey: config?.appKey ?? "",
        tailscaleUrl: tsAddr,
        hostLabel,
        gatewayId: localGatewayId ?? "",
      });
      json(res, 200, {
        ok: true,
        address: pairing.address,
        pairUri: pairing.pairUri,
        svg: pairing.svg,
      });
      return true;
    }

    if (bridge && path === "/__agent_pocket/setup/browser-bridge") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "Use POST");
      assertLocalOrigin(req, actualPort);
      const input = await body(req, 1024);
      if (typeof input?.enabled !== "boolean" || Object.keys(input).length !== 1) {
        throw new HttpError(422, "INVALID_CONFIG", "Expected a browser bridge enabled flag");
      }
      const next = await updateConfig(configPathOf(), draft => bridge.configure(draft, input.enabled));
      const restartReasons = computeRestartReasons(next);
      json(res, 200, {
        ok: true,
        ...bridge.settings(next),
        restartReasons,
      });
      return true;
    }

    if (bridge && path === "/__agent_pocket/setup/browser-bridge/launch") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "Use POST");
      assertLocalOrigin(req, actualPort);
      if (typeof bridge.launch !== "function" || bridge.canLaunch === false) {
        throw new HttpError(400, "BRIDGE_LAUNCH_UNSUPPORTED", "当前环境不支持一键启动专用浏览器");
      }
      const configPath = configPathOf();
      const rawDisk = configPath ? await readRawConfigFile(configPath).catch(() => null) : null;
      const settings = bridge.settings(rawDisk ?? config);
      if (!settings?.configured) {
        throw new HttpError(409, "BRIDGE_NOT_ENABLED", "请先启用浏览器连接配置");
      }
      const result = await bridge.launch(configPath);
      json(res, 200, { ok: true, ...result });
      return true;
    }

    if (path === "/__agent_pocket/setup/config") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 保存配置");
      assertLocalOrigin(req, actualPort);
      const configPath = configPathOf();
      if (!configPath || !existsSync(configPath)) {
        throw new HttpError(409, "CONFIG_PATH_UNAVAILABLE", "当前网关未绑定可写的配置文件");
      }
      const payload = await body(req, 64 * 1024);
      const patch = validateConfigPatch(payload, extraFields);
      const nextRaw = await updateConfig(configPath, (draft) => {
        if (patch.host !== undefined) draft.host = patch.host;
        if (patch.port !== undefined) draft.port = patch.port;
        for (const field of extraFields) {
          if (patch[field.key] === undefined) continue;
          const val = patch[field.key];
          if (field.kind === "string") {
            if (!val) {
              if (field.clearMode === "null") draft[field.key] = null;
              else delete draft[field.key];
            } else {
              draft[field.key] = val;
            }
          } else if (field.kind === "stringArray") {
            if (!val.length) {
              if (Array.isArray(draft[field.key]) || draft[field.key] === undefined) {
                delete draft[field.key];
              }
            } else {
              draft[field.key] = val;
            }
          }
        }
      });
      const restartReasons = computeRestartReasons(nextRaw);
      json(res, 200, {
        ok: true,
        saved: true,
        restartRequired: restartReasons.length > 0,
        restartReasons,
        config: await collectSanitizedConfig(nextRaw),
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/rotate-key") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 重置密钥");
      assertLocalOrigin(req, actualPort);
      const configPath = configPathOf();
      if (!configPath || !existsSync(configPath)) {
        throw new HttpError(409, "CONFIG_PATH_UNAVAILABLE", "当前网关未绑定可写的配置文件");
      }
      const payload = await body(req, 16 * 1024, {});
      const { addresses, defaultAddress } = setupProvider.enumerateAddresses({
        ...(ifaces !== undefined ? { ifaces } : {}),
        bindHost: config?.host ?? "127.0.0.1",
        lanHost: config?.lanHost,
        port: livePort,
      });
      const requestedAddress = typeof payload?.address === "string" && payload.address.trim()
        ? payload.address.trim()
        : defaultAddress;
      if (!setupProvider.isSafeAddress(requestedAddress)) {
        throw new HttpError(400, "INVALID_ADDRESS", "无效的配对地址");
      }
      const nextKey = setupProvider.generateAppKey();
      await updateConfig(configPath, (draft) => {
        draft.appKey = nextKey;
      });
      // Request auth checks config.appKey dynamically on every request, so the rotated key applies immediately.
      config.appKey = nextKey;
      const tsAddr = requestedAddress === "127.0.0.1" || requestedAddress === "::1"
        ? ""
        : (addresses.find((a) => a.kind === "tailscale")?.url || "");
      const localGatewayId = await resolveGatewayId();
      const pairing = setupProvider.buildPairing({
        address: requestedAddress,
        port: livePort,
        appKey: nextKey,
        tailscaleUrl: tsAddr,
        hostLabel,
        gatewayId: localGatewayId ?? "",
      });
      json(res, 200, {
        ok: true,
        rotated: true,
        persisted: true,
        appliedLive: true,
        restartRequired: false,
        appKey: nextKey,
        appKeyMasked: maskSecret(nextKey),
        address: pairing.address,
        pairUri: pairing.pairUri,
        svg: pairing.svg,
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/desktop/open" || path === "/__agent_pocket/setup/desktop/shortcut") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "Use POST");
      assertLocalOrigin(req, actualPort);
      const payload = await body(req, 1024, {});
      if (!payload || typeof payload !== "object" || Array.isArray(payload) || Object.keys(payload).length) {
        throw new HttpError(422, "INVALID_DESKTOP_ACTION", "Expected an empty object");
      }
      const result = await setupProvider.desktopEntry(path.endsWith("/open") ? "open" : "ensure", configPathOf());
      json(res, 200, result);
      return true;
    }

    if (path === "/__agent_pocket/setup/firewall/history") {
      if (req.method !== "GET") throw new HttpError(405, "METHOD_NOT_ALLOWED", "Use GET");
      const before = url.searchParams.has("before") ? Number(url.searchParams.get("before")) : undefined;
      if (before !== undefined && (!Number.isSafeInteger(before) || before < 1)) {
        throw new HttpError(422, "INVALID_HISTORY_CURSOR", "Invalid history cursor");
      }
      const snapshot = await inspectWithHistory(livePort, { before, details: true });
      json(res, snapshot.firewallHistory.available ? 200 : 503, snapshot.firewallHistory);
      return true;
    }

    if (path === "/__agent_pocket/setup/firewall/history/seen") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "Use POST");
      assertLocalOrigin(req, actualPort);
      const payload = await body(req, 1024);
      if (!Number.isSafeInteger(payload?.revision) || payload.revision < 0) {
        throw new HttpError(422, "INVALID_HISTORY_REVISION", "Invalid history revision");
      }
      const result = await sequenceFirewall(() => history({ seen: payload.revision }));
      json(res, result.available ? 200 : 503, result);
      return true;
    }

    if (path === "/__agent_pocket/setup/autostart") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 设置开机自启动");
      assertLocalOrigin(req, actualPort);
      const configPath = configPathOf();
      if (!configPath || !existsSync(configPath)) {
        throw new HttpError(409, "CONFIG_PATH_UNAVAILABLE", "当前网关未绑定可写的配置文件");
      }
      const payload = await body(req, 4 * 1024);
      if (!payload || typeof payload !== "object" || Array.isArray(payload) || typeof payload.enabled !== "boolean" || Object.keys(payload).length !== 1) {
        throw new HttpError(422, "INVALID_AUTOSTART_ACTION", "请提供布尔值 enabled 参数");
      }
      if (typeof setupProvider.applyAutostart !== "function") {
        throw new HttpError(501, "AUTOSTART_UNSUPPORTED", "当前环境不支持自动配置开机自启动");
      }
      const result = await sequenceAutostart(() => setupProvider.applyAutostart({
        enabled: payload.enabled,
        configPath,
        stateDir: config?.stateDir,
      }));
      json(res, 200, {
        ok: true,
        applied: Boolean(result?.applied),
        ...(result?.error ? { error: result.error } : {}),
        autostart: result?.autostart ?? null,
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/firewall") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 操作防火墙规则");
      assertLocalOrigin(req, actualPort);
      const payload = await body(req, 16 * 1024);
      if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
        throw new HttpError(400, "INVALID_JSON", "请提交 JSON 请求对象");
      }
      if (payload.action !== "allow" && payload.action !== "remove") {
        throw new HttpError(422, "INVALID_FIREWALL_ACTION", "防火墙操作仅支持 allow 或 remove");
      }
      if (payload.confirm !== true) {
        throw new HttpError(422, "CONFIRMATION_REQUIRED", "请先阅读风险说明并明确确认防火墙操作");
      }
      if (typeof setupProvider.applyFirewall !== "function") {
        throw new HttpError(501, "FIREWALL_UNSUPPORTED", "当前环境不支持自动防火墙管理");
      }
      const result = await sequenceFirewall(async () => {
        const applied = await setupProvider.applyFirewall({ action: payload.action, port: livePort });
        const inventory = applied?.firewall?.[firewallInventory];
        const summary = history({ action: applied?.applied ? payload.action : undefined, port: livePort, inventory });
        return { ...applied, history: summary };
      });
      json(res, 200, {
        ok: true,
        action: payload.action,
        port: livePort,
        applied: Boolean(result?.applied),
        needsElevation: Boolean(result?.needsElevation),
        ...(result?.command ? { command: result.command } : {}),
        ...(result?.message ? { message: result.message } : {}),
        firewall: result?.firewall ?? null,
        firewallHistory: result.history,
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/sentinel") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 运行诊断");
      assertLocalOrigin(req, actualPort);
      await body(req, 16 * 1024, {});
      const configPath = configPathOf();
      const rawDisk = await readRawConfigFile(configPath).catch(() => null);
      const result = await setupProvider.runDiagnostics({
        config,
        rawConfig: rawDisk,
        port: livePort,
      });
      json(res, 200, {
        ok: true,
        checkedAt: result?.checkedAt ?? now(),
        status: result?.status ?? "SKIPPED",
        checks: Array.isArray(result?.checks) ? result.checks : [],
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/shutdown") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 关闭网关服务");
      assertLocalOrigin(req, actualPort);
      const payload = await body(req, 4 * 1024);
      if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
        throw new HttpError(400, "INVALID_JSON", "请提交 JSON 请求对象");
      }
      if (payload.confirm !== true) {
        throw new HttpError(422, "CONFIRMATION_REQUIRED", "请确认后再关闭本机网关服务");
      }
      if (typeof close !== "function") {
        throw new HttpError(501, "SHUTDOWN_UNSUPPORTED", "当前网关实例不支持从页面关闭");
      }
      json(res, 200, {
        ok: true,
        stopping: true,
        port: livePort,
        stoppedAt: now(),
      });
      setImmediate(() => void close());
      return true;
    }

    throw new HttpError(404, "NOT_FOUND", "配置接口不存在");
  };
}
