import { workbenchTarget } from "./workbench-proxy.mjs";
import { createApmWorkbenchProvider, createWorkbenchProvider } from "./workbench-provider.mjs";
import { hubEnablePath, hubStatusPath } from "../../contracts/workbench-hub.mjs";
import { readProjectTimeline } from "../project-timeline.mjs";
import { isWorkbenchPath, matchSessionPath, projectsPath, requestLimit } from "../../contracts/mobile-routes.mjs";
import { HttpError, createInFlightCoalescer } from "../../shared/common.mjs";
import { timed } from "../../runtime/request-timing.mjs";
import { body } from "../../http/request.mjs";
import { json } from "../../http/json-response.mjs";

export function projectRoutes(config, context = {}, hub, injectedProvider) {
  const ownedProvider = !hub && !injectedProvider;
  let join = createInFlightCoalescer();
  const externalProvider = injectedProvider ?? (ownedProvider
    ? createWorkbenchProvider({
        config,
        coordination: context?.coordination,
        projectContext: context?.projectContext,
      })
    : hub.external
      ? createApmWorkbenchProvider({
          config,
          coordination: context?.coordination,
          projectContext: context?.projectContext,
        })
      : null);
  const workbenchDescriptor = () => {
    if (externalProvider) {
      return { provider: externalProvider.id, capabilities: externalProvider.capabilities() };
    }
    const enabled = hub.configured();
    return {
      provider: enabled ? "local-hub" : "local-workspace",
      capabilities: { projects: enabled, issues: enabled, ideas: enabled, batches: enabled, missions: false, collab: false },
    };
  };
  async function projectCatalogue(url) {
    const [page, coordinators] = await Promise.all([
      timed("projectDirectory", () => join("projects", undefined,
        () => readProjectTimeline(context, "project", undefined, 0, { catalogue: true }))),
      url.searchParams.get("include_coordinators") === "1"
        ? timed("coordinators", () => join("coordinators", undefined,
          () => externalProvider?.readCoordinators?.(context.gatewayId)))
        : undefined,
    ]);
    return { ...page, workbench: workbenchDescriptor(), coordinators };
  }
  async function setupService() {
    if (!hub) {
      const caps = externalProvider.capabilities();
      const ready = Object.values(caps).some(Boolean);
      return { id: "workbench", labelZh: "工程中枢", labelEn: "Engineering Hub", ready,
        status: ready ? "ready" : "not_configured",
        detailZh: ready ? "工程中枢提供方已就绪" : "当前为轻量工作区模式",
        detailEn: ready ? "Workbench provider is ready" : "Running in local workspace mode" };
    }
    const state = await hub.status(context.gatewayId);
    const ready = state.enabled;
    const off = state.status === "disabled";
    return {id:"workbench", labelZh:"工程中枢", labelEn:"Engineering Hub", ready,
      status:ready ? "ready" : off ? "not_configured" : "issue",
      detailZh:ready ? (state.mode === "local" ? "本机账本已就绪" : "已连接指定的 APM") : off ? "可在手机设置中开启" : "暂时无法读取账本",
      detailEn:ready ? (state.mode === "local" ? "Local ledger is ready" : "Connected to the configured APM") : off ? "Turn on in phone settings" : "Ledger is unavailable"};
  }
  return {
    isWritePath: isWorkbenchPath,
    capabilities: () => ({apm: !hub ? Object.values(externalProvider.capabilities()).some(Boolean) : hub.configured()}),
    healthFields: () => ({ workbench: workbenchDescriptor() }),
    setupService,
    async handle(req, res, url) {
      if (!hub) {
        if (req.method === "GET" && url.pathname === projectsPath) {
          const page = await projectCatalogue(url);
          json(res, 200, { ok: true, enabled: true, apmAvailable: true, ...page }, { validator: true });
          return true;
        }
        const route = matchSessionPath(url.pathname);
        const updateProject = req.method === "PATCH" && route?.action === "project";
        try {
          if (!updateProject) return Boolean(await externalProvider.handleRoute(req, res, url, context));
          if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
          let key;
          try { key = decodeURIComponent(route.key); }
          catch { throw new HttpError(400, "INVALID_SESSION", "会话编号格式有误"); }
          const input = await body(req, requestLimit(req.method, url.pathname));
          const result = await context.projectContext.update(key, input, context.coordination.rawSession);
          json(res, 200, { ok: true, ...result });
          return true;
        } finally {
          if (updateProject || (req.method !== "GET" && isWorkbenchPath(url.pathname))) {
            join = createInFlightCoalescer();
            externalProvider?.invalidateReads?.();
          }
        }
      }
      const expectedMode = req.headers["x-pocket-expected-hub-mode"];
      if (expectedMode !== undefined && url.pathname.startsWith("/api/workbench/") &&
          expectedMode !== (hub.external ? "external" : "local")) {
        throw new HttpError(409, "HUB_MODE_CHANGED", "工程中枢的账本已切换，请重新打开");
      }
      if (url.pathname === hubStatusPath || url.pathname === hubEnablePath) {
        const enable = url.pathname === hubEnablePath;
        if (url.search || req.method !== (enable ? "POST" : "GET")) throw new HttpError(405, "METHOD_NOT_ALLOWED", "Unsupported hub action");
        if (enable) {
          if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
          const input = await body(req, 1024, {});
          if (!input || typeof input !== "object" || Array.isArray(input) || Object.keys(input).length) {
            throw new HttpError(422, "INVALID_HUB_REQUEST", "Expected an empty object");
          }
        }
        const state = await hub.status(context.gatewayId, enable);
        if (enable) join = createInFlightCoalescer();
        res.setHeader("Cache-Control", "no-store");
        json(res, 200, state);
        return true;
      }
      if (!hub.configured()) return false;
      if (req.method === "GET" && url.pathname === projectsPath) {
        const page = await projectCatalogue(url);
        json(res, 200, { ok: true, enabled: true, ...page }, { validator: true });
        return true;
      }
      const route = matchSessionPath(url.pathname);
      const updateProject = req.method === "PATCH" && route?.action === "project";
      try {
        if (updateProject) {
          if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
          let key;
          try { key = decodeURIComponent(route.key); }
          catch { throw new HttpError(400, "INVALID_SESSION", "会话编号格式有误"); }
          const input = await body(req, requestLimit(req.method, url.pathname));
          const result = await context.projectContext.update(key, input, context.coordination.rawSession);
          json(res, 200, { ok: true, ...result });
          return true;
        }
        if (externalProvider) return Boolean(await externalProvider.handleRoute(req, res, url, context));
        const path = workbenchTarget(req.method, url);
        if (!path) return false;
        const write = req.method !== "GET";
        if (write && config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
        const result = hub.handleLocal(req.method, path, write ? await body(req, 128 * 1024, {}) : undefined);
        json(res, result.status, result.body, { validator: !write && result.status === 200 });
        return true;
      } finally {
        if (updateProject || (req.method !== "GET" && isWorkbenchPath(url.pathname))) {
          join = createInFlightCoalescer();
          externalProvider?.invalidateReads?.();
        }
      }
    },
    close() {
      if (ownedProvider) externalProvider?.close?.();
    },
  };
}
