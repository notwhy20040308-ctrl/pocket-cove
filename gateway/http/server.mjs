import { createServer } from "node:http";
import { join } from "node:path";
import { HttpError, now, sha, createInFlightCoalescer } from "../shared/common.mjs";
import { pendingStore } from "../storage/pending-interactions.mjs";
import { pendingService } from "../application/pending-interactions.mjs";
import { pendingRoutes } from "./pending-interactions.mjs";
import { operations } from "../storage/operations.mjs";
import { loadGatewayId } from "../storage/gateway-identity.mjs";
import { sessionMutations } from "../storage/session-mutations.mjs";
import { clientLogStore } from "../storage/client-logs.mjs";
import { attachmentStorage } from "../storage/attachments.mjs";
import { createMetrics } from "./metrics.mjs";
import { traceRequest, timed } from "../runtime/request-timing.mjs";
import { createOverloadGuard } from "./overload-guard.mjs";
import { hiddenSessions } from "../storage/hidden-sessions.mjs";
import { usageHeatmap } from "../application/usage-heatmap.mjs";
import { sessionModelProfiles } from "../storage/session-model-profiles.mjs";
import { openReadIndex } from "../storage/read-index/index.mjs";
import { sessionModelSettings } from "../application/model-settings.mjs";
import { sessionTelemetry } from "../application/session-telemetry.mjs";
import { slashCatalogs } from "../application/slash-commands.mjs";

import { createCoordination } from "../application/coordination.mjs";
import { sessionDelivery } from "../application/session-delivery.mjs";
import { executionReceipt, sessionCommandsHttp } from "./session-commands.mjs";
import { json } from "./json-response.mjs";
import { mobileTransport } from "./mobile-transport.mjs";
import { streamReads } from "./stream-reads.mjs";
import { body, boundedProxyRequest, isLoopback } from "./request.mjs";
import { sessionPins } from "../storage/session-pins.mjs";
import { catalogueRoutes } from "./catalogue-routes.mjs";
import { localControlRoutes } from "./local-control-routes.mjs";
import { terminalCardPath, terminalLink } from "../tools/device-handoff/terminal-link.mjs";
import { localSetupUiRoutes, resolveSetupToken } from "./local-setup-ui.mjs";
import { attachMobileActivity, createMobileActivityTracker, isTrackedMobilePath } from "./setup/mobile-activity.mjs";
import { sessionRoutes } from "./session-routes.mjs";
import { discoverPlatforms, isRuntimePath, requestAuth, resolveRuntimeRoute } from "./runtime-routes.mjs";
import { attachmentUploadPath, clientLogsMaxBytes, clientLogsPath, gatewayIdHeader, gatewayPermitted, healthPath, isWorkbenchPath, matchPlatformLaunchBridgePath, missionsPath,
  platformsPath, requestLimit } from "../contracts/mobile-routes.mjs";
import { fileTransferLimits } from "../contracts/transport-contract.mjs";
import { browserBridge } from "../tools/setup/browser-bridge.mjs";

import { collaborationPath, delegationOperation, handoffPath } from "../contracts/mobile-routes.mjs";
import { collaboration } from "./collaboration.mjs";
import { deviceFileRoutes } from "./device-files.mjs";
import { boardRoutes } from "../bff/board-routes.mjs";

const gatewayVersion = "0.1.0-coordination.306";

export async function createHttpGateway(config, { assemble, directory, nativeMappingTable, createProjectContext, closeProjectContext, createExtensions, setupProvider, usageIndex }) {
  const saveClientLog = clientLogStore(config.clientLogsDirectory ?? join(config.stateDir, "client-logs"));
  const gatewayId = await loadGatewayId(config.stateDir);
  const modelProfiles = sessionModelProfiles(join(config.stateDir, "session-model-profiles.sqlite"));
  const sends = operations(join(config.stateDir, "operations.sqlite"), undefined, {
    prefixes: config.issuePrefixes,
    observesTicketlessSteer: session => directory.parse(session, { includeDisabled: true })?.platform.observesTicketlessSteer === true,
  });
  const lifecycle = sessionMutations(join(config.stateDir, "session-mutations.sqlite"));
  const hidden = await hiddenSessions(join(config.stateDir, "hidden-sessions.json"));
  const files = await attachmentStorage(config.attachmentsDirectory ?? join(config.stateDir, "attachments"), {
    hasPendingReference: (id) => sends.hasPendingAttachment(id),
    quotaBytes: config.attachmentsQuotaBytes, clock: config.attachmentClock, registry: directory, nativeMappingTable,
  });
  const readIndex = config.hostMode === "agentbus" || !config.stateDir
    ? undefined
    : openReadIndex({ path: join(config.stateDir, "read-index.sqlite"), mode: config.readIndexMode ?? "index" });
  const registry = assemble(config, { files, hidden, modelProfiles, readIndex });
  const platformRoutes = registry.localRoutes();
  const accountReaders = Object.fromEntries(registry.accounts());
  const heatmap = usageHeatmap(registry, { timeZone: config.usageTimeZone, usageIndex });
  const telemetry = sessionTelemetry(registry, hidden, usageIndex);
  const modelSettings = sessionModelSettings({ registry, telemetry, holdSessionWrites: config.holdSessionWrites });
  const projectContext = createProjectContext?.({ registry, sends });
  const catalogs = slashCatalogs(registry, config.slashCatalogRefreshMs);
  const pins = config.hostMode === "agentbus" ? undefined : sessionPins(join(config.stateDir, "session-pins.sqlite"));
  const coordination = createCoordination({ pins, registry, catalogs, projectContext, deliveries: sends, files, hidden,
    customAliases: config.customAliases, defaultWorkspaces: config.defaultWorkspaces, holdSessionWrites: config.holdSessionWrites });
  let pending;
  const extensions = createExtensions?.({ gatewayId, registry, coordination, projectContext, hidden, sends, lifecycle,
    pendingSessions: () => pending?.store.pendingSessions() }) ?? [];
  const publications = extensions.flatMap(extension => extension.publications ?? []);
  const delivery = sessionDelivery({ coordination, lifecycle, sends, holdSessionWrites: config.holdSessionWrites });
  const links = collaboration({config,gatewayId,files,delivery,coordination});
  const deviceFiles = deviceFileRoutes({ config, gatewayId, projectContext });
  const sessionCommands = sessionCommandsHttp({ body, json, delivery, lifecycle, sends, files, holdSessionWrites: config.holdSessionWrites });
  const streams = new Set();
  if (config.hostMode !== "agentbus") {
    try {
      pending = pendingService({
        store: pendingStore(join(config.stateDir, "pending-" + sha(gatewayId + ":" + config.appKey).slice(0, 24) + ".sqlite")),
        registry, holdWrites: config.holdSessionWrites, pollMs: config.pendingPollMs });
    } catch (error) {
      console.warn("Pending interaction storage unavailable", error.code ?? error.name);
    }
  }
  const pendingRoute = pendingRoutes(pending, streams);
  const shutdown = new AbortController();
  const metrics = createMetrics(config.streamWindowMs ?? 200, { stateDir: config.stateDir });
  const overloadGuard = createOverloadGuard(config.overloadGuard);
  const reading = streamReads({ milliseconds: config.streamReadTimeoutMs, concurrencyPerSource: 4 });
  const sharedRead = reading.read;
  const localControl = localControlRoutes({ config, close, coordination, files });
  const setupToken = resolveSetupToken(config.setupToken);
  const mobileActivity = createMobileActivityTracker();
  attachMobileActivity(config, mobileActivity);
  const localSetupUi = localSetupUiRoutes({
    config, registry, extensions, gatewayId, gatewayVersion, setupToken, close,
    ...(setupProvider ? { setupProvider } : {}),
  });
  const projectDirectoryPage = extensions.find(extension => extension.projectDirectoryPage)?.projectDirectoryPage;
  const catalogue = catalogueRoutes({ gatewayId, coordination, topology: sends.topology, accountReaders, telemetry, heatmap, sessionCommands, projectDirectoryPage });
  let boards;
  const sessionRoute = sessionRoutes({ config, gatewayId, coordination, catalogs, sessionCommands, modelSettings, files, sends,
    lifecycle, streams, metrics, registry, telemetry, publications, sharedRead, shutdown: shutdown.signal, hidden,
    confirmBoard: grant => boards?.confirmBoard(grant) ?? false });
  boards = boardRoutes({
    config,
    gatewayId,
    dbPath: config.stateDir ? join(config.stateDir, "project-boards.sqlite") : ":memory:",
    projectContext,
    getDocuments: () => sessionRoute.documents,
    getMedia: () => sessionRoute.media,
    shutdown: shutdown.signal,
  });
  const acceptTransport = mobileTransport(config, gatewayId);
  const joinProbe = createInFlightCoalescer();
  function platformsFor(runtime, options) {
    const pinsEnabled = runtime ? undefined : Boolean(pins && !config.holdSessionWrites);
    return timed("platforms", () => joinProbe(JSON.stringify([pinsEnabled, !!options?.readOnly]),undefined,
      () => discoverPlatforms(registry, pinsEnabled, options)));
  }
  const handle = (runtime) => (req, res) => traceRequest(res, async trace => {
    res.setHeader(gatewayIdHeader, gatewayId);
    const started = performance.now();
    let isStream = false;
    let longPoll = false;
    const streaming = () => { isStream = true; trace.stop(); };
    const executionOnly = runtime;
    res.once("finish", () => {
      if (!isStream) {
        metrics.request(performance.now() - started, res.statusCode >= 400, {
          method: req.method, path: req.url, status: res.statusCode, longPoll, ...trace.result(),
        });
      }
    });
    try {
      const remoteAddress = req.socket?.remoteAddress;
      const clientId = req.headers["x-pocket-device-id"];
      const mobile = !runtime && req.url.startsWith("/m/v1/");
      if (mobile) {
        const accepted = await timed("transport", () => acceptTransport(req,res));
        if (!accepted) {
          if (res.statusCode === 200) mobileActivity.record({ clientId, remoteAddress });
          return;
        }
        req = accepted;
      }
      const url = new URL(req.url, "http://127.0.0.1");
      const local = !mobile && isLoopback(req);
      if (!runtime && !mobile && req.headers["x-pocket-edge"] && !gatewayPermitted(req.method, req.url)) {
        throw new HttpError(404, "NOT_FOUND", "移动入口未开放此接口");
      }
      if (!runtime && !mobile && config.hostMode!=="agentbus" && req.method==="POST" && req.url===handoffPath) {
        res.setHeader("Cache-Control","no-store");
        try {
          const result=await links.receive(req.headers["x-pocket-handoff"],await body(req));
          json(res,200,{ok:true,gatewayId,...result});
        } catch (error) {
          if (!(error instanceof HttpError)) throw error;
          json(res,error.status,{ok:false,error:error.code,gatewayId});
        }
        return;
      }
      if (!runtime && !mobile && !local && req.method==="POST" && url.pathname===terminalCardPath) {
        const socketAddress = ip => ip?.replace(/^::ffff:/, "");
        const card = await terminalLink(config).card(await body(req, 1024),
          socketAddress(req.socket.remoteAddress), socketAddress(req.socket.localAddress)).catch(() => null);
        if (!card) throw new HttpError(404,"NOT_FOUND","No terminal invitation");
        res.setHeader("Cache-Control","no-store");
        json(res,200,card);
        return;
      }
      if (runtime) {
        if (!local || !requestAuth(req.headers, config, true)) {
          throw new HttpError(401, "RUNTIME_AUTH_REQUIRED", "需要本机 AgentBus 凭据");
        }
        if (config.hostMode === "agentbus" && url.pathname === "/__agent_pocket/stop" && await localControl(req, res, url)) return;
        if (!resolveRuntimeRoute(url)) throw new HttpError(404, "NOT_FOUND", "执行接口不存在");
      } else if (!mobile) {
        if (isRuntimePath(url.pathname)) throw new HttpError(404, "NOT_FOUND", "执行接口仅在本机 AgentBus 可用");
        for (const route of platformRoutes) {
          const match = route.match(req, url.pathname);
          if (!match) continue;
          longPoll = route.longPoll === true;
          await route.handle(req, res, { match, local, body, json, url, shutdown: shutdown.signal, observe: sends.observe });
          return;
        }
        if (await localControl(req, res, url)) return;
        if (await localSetupUi(req, res, url)) return;
        for (const extension of extensions) if (await extension.local?.(req, res, url)) return;
        if (!requestAuth(req.headers, config, false)) {
          throw new HttpError(401, "AUTH_REQUIRED", "需要 AgentPocket App Key");
        }
      }
      if (!runtime && isTrackedMobilePath(url.pathname)) {
        mobileActivity.record({ clientId, remoteAddress });
      }
      const overloadDecision = overloadGuard.checkRequest(req, url.pathname);
      if (overloadDecision.shed) {
        res.setHeader("Retry-After", String(overloadDecision.retryAfterSec));
        json(res, overloadDecision.status, {
          ok: false,
          error: "GATEWAY_OVERLOADED",
          reason: overloadDecision.reason,
          retryAfterSec: overloadDecision.retryAfterSec,
          phase: "overload",
          message: "网关当前负载过高，请稍后重试",
        });
        return;
      }
      if (!runtime && await pendingRoute?.(req, res, url, streaming)) return;
      const path = url.pathname;
      const expectedGateway = req.headers["x-pocket-expected-gateway-id"];
      if (!runtime && isWorkbenchPath(path) && expectedGateway !== undefined && expectedGateway !== gatewayId) {
        throw new HttpError(409, "GATEWAY_MISMATCH", "已切换电脑，请重新打开工程中枢");
      }
      const delegation = !runtime && config.hostMode!=="agentbus" && delegationOperation(req.method,req.url);
      if (delegation) {
        const input = req.method==="GET" ? Object.fromEntries(url.searchParams) : await body(req);
        res.setHeader("Cache-Control","no-store");
        json(res,200,{ok:true,gatewayId,...await links.delegate(delegation,input)});
        return;
      }
      if (!runtime && config.hostMode!=="agentbus" && req.method==="POST" && path===collaborationPath) {
        res.setHeader("Cache-Control","no-store");
        json(res,200,{ok:true,gatewayId,...await links.manage(await body(req,2048),server.address().port)});
        return;
      }
      if (!runtime && config.hostMode !== "agentbus" && await deviceFiles(req, res, url)) return;
      if (!runtime && config.hostMode !== "agentbus" && await boards.handle(req, res, url)) return;
      if (path === missionsPath && req.method === "GET") {
        res.setHeader("X-Pocket-Gateway-Version", gatewayVersion);
      }
      if (req.method === "GET" && path === platformsPath) {
        const readOnly = url.searchParams.get("readonly") === "1" || url.searchParams.get("readonly") === "true";
        const healthOptions = readOnly ? { readOnly: true } : undefined;
        const activeBridge = setupProvider?.browserBridge ?? browserBridge;
        const bridgeSettings = activeBridge?.settings?.(config);
        const platforms = (await platformsFor(runtime, healthOptions)).map(item => {
          if (!activeBridge || item.id !== activeBridge.id) return item;
          const configured = Boolean(bridgeSettings?.configured);
          const launchable = Boolean(
            configured && typeof activeBridge.launch === "function" && activeBridge.canLaunch !== false && config.configFile
          );
          return {
            ...item,
            browserBridge: {
              supported: true,
              configured,
              connected: Boolean(item.ready),
              launchable,
            },
          };
        });
        json(res, 200, {
          ok: true,
          schemaVersion: 1,
          platforms,
        });
        return;
      }
      const launchBridgeId = !runtime && req.method === "POST" ? matchPlatformLaunchBridgePath(path) : undefined;
      if (launchBridgeId) {
        const activeBridge = setupProvider?.browserBridge ?? browserBridge;
        if (!activeBridge || launchBridgeId !== activeBridge.id || typeof activeBridge.launch !== "function") {
          throw new HttpError(404, "BRIDGE_UNAVAILABLE", "该平台不支持一键启动浏览器桥");
        }
        if (activeBridge.canLaunch === false) {
          throw new HttpError(400, "BRIDGE_LAUNCH_UNSUPPORTED", "当前电脑环境不支持一键启动专用浏览器");
        }
        const bridgeSettings = activeBridge.settings?.(config);
        if (!bridgeSettings?.configured) {
          throw new HttpError(409, "BRIDGE_NOT_ENABLED", "请先在电脑端配置页启用该网页桥并重启网关");
        }
        const launchResult = await activeBridge.launch(config.configFile);
        json(res, 200, { ok: true, platform: launchBridgeId, ...launchResult });
        return;
      }
      if (req.method === "GET" && path === "/api/metrics") {
        json(res, 200, metrics.snapshot(streams.size,await metrics.readIsolation()));
        return;
      }
      if (req.method === "GET" && path === healthPath) {
        const readOnly = url.searchParams.get("readonly") === "1" || url.searchParams.get("readonly") === "true";
        const healthOptions = readOnly ? { readOnly: true } : undefined;
        const probes = !runtime ? extensions.flatMap(extension => extension.healthProbes ?? []) : [];
        const [platforms, probeResults, healthDetails] = await Promise.all([
          platformsFor(runtime, healthOptions),
          Promise.all(probes.map(async ([key, probe]) => {
            try { return [key, await timed("probe."+key, () => joinProbe("extension:"+key+":"+readOnly,undefined, () => probe(healthOptions)))]; }
            catch { return [key, { ready: false, detail: "本机适配器暂不可用" }]; }
          })),
          Promise.all(registry.values().map((port) => port.healthDetails &&
            timed("details."+port.id, () => joinProbe("details:"+port.id+":"+readOnly,undefined, () => port.healthDetails(healthOptions))))),
        ]);
        const overload = overloadGuard.snapshot();
        const extensionHealth = !runtime
          ? Object.assign({}, ...extensions.map(extension => extension.healthFields?.()))
          : {};
        json(res, 200, {
          ok: true, app: "agent-pocket-gateway", version: gatewayVersion, time: now(),
          ...(config.hostMode ? { hostMode: config.hostMode } : {}),
          capabilities: {
            apm: false,
            ...Object.assign({}, ...extensions.map(extension => extension.capabilities?.())),
          },
          ...Object.assign({}, ...healthDetails),
          ...extensionHealth,
          ...(!runtime && { fileTransfer: fileTransferLimits }),
          gatewayId,
          sessionWritesHeld: config.holdSessionWrites === true,
          runtime: {
            eventLoopLagP99Ms: overload.eventLoopLagP99Ms,
            eventLoopLagMeanMs: overload.eventLoopLagMeanMs,
            rssMiB: overload.rssMiB,
            heapUsedMiB: overload.heapUsedMiB,
            overload,
          },
          adapters: Object.fromEntries([...platforms.filter(({ id }) => registry.get(id)).map(({ id, ...value }) => [id, value]), ...probeResults])
        });
        return;
      }
      if (!runtime && req.method === "POST" && req.url === clientLogsPath) {
        json(res, 200, await saveClientLog(await body(req, clientLogsMaxBytes)));
        return;
      }
      if (req.method === "POST" && path === attachmentUploadPath) {
        json(res, 200, { ok: true, ...await files.chunkedUpload(await body(req)) });
        return;
      }
      if (req.method === "POST" && path === "/api/attachments") {
        const { localPath, session, ...attachment } = await files.upload(req);
        json(res, 201, { ok: true, attachment });
        return;
      }
      const fileMatch = /^\/api\/attachments\/([^/]+)$/.exec(path);
      if (req.method === "GET" && fileMatch) {
        await sessionRoute.downloadAttachment(fileMatch[1], req, res, url);
        return;
      }
      if (await catalogue(req, res, url, runtime, executionOnly)) return;
      if (!runtime) {
        const proxyWrite = (req.method === "POST" || req.method === "PATCH") && extensions.some(extension => extension.isWritePath?.(path));
        const input = proxyWrite ? await boundedProxyRequest(req, requestLimit(req.method, path)) : req;
        for (const extension of extensions) if (await extension.handle?.(input, res, url)) return;
      }
      await sessionRoute.handle(req, res, url, streaming, runtime, executionOnly);
    } catch (error) {
      if (res.destroyed) return;
      if (res.headersSent) { res.destroy(); return; }
      const handled = error instanceof HttpError;
      json(res, handled ? error.status : 503, {
        ok: false,
        error: handled ? error.code : "ADAPTER_UNAVAILABLE",
        ...(error.catalogRevision ? { catalogRevision: error.catalogRevision } : {}),
        ...(error.code === "OP_CONFLICT" ? { reasonCode: "CONFLICT_PAYLOAD" } : {}),
        ...(error.receipt ? executionOnly ? executionReceipt(error.receipt) : error.receipt : {}),
        phase: !handled ? "unhandled" : error.status === 401 || error.status === 403 ? "auth" : "request",
        message: handled ? error.message : "本机适配器暂不可用",
      });
    }
  });
  const serverOptions = { headersTimeout: 5000, requestTimeout: 25000 };
  const server = createServer(serverOptions, handle(false));
  const runtimeServer = createServer(serverOptions, handle(true));
  let closing;
  function close() {
    if (!closing) closing = (async () => {
      delivery.stop();
      overloadGuard.stop();
      metrics.close();
      shutdown.abort();
      reading.close();
      for (const res of streams) res.destroy();
      await Promise.all([
        ...[server, runtimeServer].map(listener => new Promise(resolve => {
          const drain = setTimeout(() => listener.closeAllConnections(), 1000).unref();
          listener.close(() => { clearTimeout(drain); resolve(); });
        })),
        ...extensions.map(extension => extension.close?.()),
      ]);
      await pending?.close();
      await delivery.settled();
      links.close();
      boards.close();
      await catalogs.close();
      await files.stopSweep();
      await sends.close();
      await lifecycle.close();
      pins?.close();
      await heatmap.close();
      await telemetry.close();
      await usageIndex?.close();
      await hidden.flush();
      files.close();
      if (closeProjectContext) await closeProjectContext();
      else await projectContext?.close();
      await registry.close();
      await readIndex?.close();
      modelProfiles.close();
      await config.onHostClosed?.();
    })();
    return closing;
  }
  return { server, runtimeServer, close, registry, projectContext, setupToken };
}
