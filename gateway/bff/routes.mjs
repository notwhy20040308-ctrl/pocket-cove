import { performanceReports } from "../storage/performance-reports.mjs";
import { join } from "node:path";
import { HttpError, sameSecret } from "../shared/common.mjs";
import { appUiConfigPath, appUpdatesCurrentPath, appV3CatalogPath, matchAppUpdateArtifact, matchSessionPath, performanceReportsPath, performanceReportLimit, projectsPath, releaseChannel, themeFilePath, timelinePath } from "../contracts/mobile-routes.mjs";
import { appReleases } from "./app-releases.mjs";
import { taskNotifications } from "./notifications.mjs";
import { bodyBytes, body, isLoopback, number, searchQuery } from "../http/request.mjs";
import { json, observedAt } from "../http/json-response.mjs";
import { createV3CatalogStore } from "../http/v3-catalog-store.mjs";
import { readProjectTimeline } from "./project-timeline.mjs";
import { hasApmConnection } from "./apm/project-source.mjs";
import { workbenchTarget } from "./apm/workbench-proxy.mjs";

const apmDisabledBody = {
  ok: false,
  code: "APM_DISABLED",
  error: "APM_DISABLED",
  enabled: false,
  hop: "gateway_bff",
  phase: "apm_fetch",
  upstreamStatus: null,
  retryable: false,
  message: "此电脑尚未启用工程中枢，可在手机设置中开启",
};

export function mobileRoutes(config, { coordination, registry }) {
  const directory = config.appReleaseDirectory;
  const channels = directory && {
    stable: appReleases(directory, "stable", config.appPackageName),
    dev: appReleases(join(directory, "dev"), "dev", config.appPackageName),
  };
  function selected(url) {
    const channel = releaseChannel(url.searchParams);
    if (!channel || (url.search && url.search !== "?channel=dev"))
      throw new HttpError(400, "INVALID_RELEASE_CHANNEL", "请选择有效的发行频道");
    return { channel, releases: channels[channel] };
  }
  const reports = performanceReports(config.stateDir, { enableCompression: true });
  const notifications = taskNotifications(join(config.stateDir, "task-notifications.sqlite"));
  const v3CatalogDir = config.v3CatalogDirectory || (directory ? join(directory, "v3-catalog") : null);
  const v3Catalog = v3CatalogDir ? createV3CatalogStore(v3CatalogDir) : null;
  if (v3Catalog) v3Catalog.startWatch();
  return {
    healthProbes: [],
    publications: [
      ...(channels ? [
        { event: "appUpdate", read: channel => channels[channel].announcement(), revision: value => value.versionCode },
        { event: "uiConfig", subscribe: (channel, listener) => channels[channel].subscribeUiConfig(listener), revision: value => value.revision },
      ] : []),
      ...(v3Catalog ? [
        { event: "v3Catalog", read: async () => v3Catalog.getSnapshot().catalog, revision: value => value.contentSha256 },
      ] : []),
    ],
    async local(req, res, url) {
      const path = url.pathname;
      const local = isLoopback(req);
      if (path === "/__agent_pocket/notifications" && req.method === "POST") {
        if (!local || !config.controlToken || !sameSecret(req.headers["x-pocket-control"], config.controlToken)) {
          throw new HttpError(401, "NOTIFICATION_CONTROL_REQUIRED", "请从电脑登记任务完成通知");
        }
        const result = notifications.publish(await body(req));
        json(res, result.replayed ? 200 : 201, { ok: true, ...result });
        return true;
      }
      return false;
    },
    async handle(req, res, url) {
      if (req.method === "POST" && req.url === performanceReportsPath) {
        const [status, result] = reports.accept(await bodyBytes(req, performanceReportLimit));
        json(res, status, result);
        return true;
      }
      const path = url.pathname;
      if (req.method === "GET" && path === timelinePath && url.searchParams.get("view") === "notifications") {
        const raw = url.searchParams.get("after") ?? "0";
        const after = Number(raw);
        if (!/^\d+$/.test(raw) || !Number.isSafeInteger(after)) {
          throw new HttpError(400, "INVALID_CURSOR", "通知游标无效");
        }
        json(res, 200, { ok: true, ...notifications.list(after) });
        return true;
      }
      if (req.method === "GET" && path === appUpdatesCurrentPath && channels) {
        const { channel, releases } = selected(url);
        const release = await releases.manifest();
        json(res, 200, { ok: true, channel, ...release }, { validator: true });
        return true;
      }
      if (req.method === "GET" && path === appUiConfigPath && channels) {
        const { channel, releases } = selected(url);
        const uiConfig = await releases.uiConfig();
        if (!uiConfig) throw new HttpError(404, "UI_CONFIG_NOT_FOUND", "当前频道暂无远程 UI 配置");
        json(res, 200, { ok: true, channel, ...uiConfig }, { validator: true });
        return true;
      }
      if (req.method === "GET" && path === appV3CatalogPath && v3Catalog) {
        json(res, 200, { ok: true, ...v3Catalog.getSnapshot().catalog }, { validator: true });
        return true;
      }
      const theme = themeFilePath.exec(req.url);
      if (theme && channels && req.method === "GET") {
        await selected(url).releases.downloadTheme(theme[1], req, res);
        return true;
      }
      const apk = matchAppUpdateArtifact(path);
      if (apk && channels && (req.method === "GET" || req.method === "HEAD")) {
        const { releases } = selected(url);
        await releases.download(apk.versionCode, req, res, apk.deltaSha256);
        return true;
      }
      if (req.method === "GET" && path === timelinePath) {
        const q = searchQuery(url.searchParams, { required: false, maxLength: 200 });
        const timeline = await readProjectTimeline({ registry, coordination },
          url.searchParams.get("groupBy") ?? "project", url.searchParams.get("projectId"), number(url.searchParams, "limit", 60, 300),
          { modern: url.searchParams.get("viewVersion") === "2", q });
        json(res, 200, { ok: true, updatedAt: observedAt(timeline.projects), ...timeline }, { validator: true });
        return true;
      }
      if (!hasApmConnection(config)) {
        if (req.method === "GET" && path === projectsPath) {
          const page = await readProjectTimeline({ registry, coordination }, "project", undefined, 0, { catalogue: true });
          json(res, 200, { ok: true, enabled: false, ...page }, { validator: true });
          return true;
        }
        const sessionRoute = matchSessionPath(path);
        if ((req.method === "PATCH" && sessionRoute?.action === "project") || workbenchTarget(req.method, url)) {
          json(res, 503, apmDisabledBody);
          return true;
        }
      }
      return false;
    },
    close() {
      for (const releases of Object.values(channels ?? {})) releases.close();
      reports.close();
      notifications.close();
      v3Catalog?.close();
    },
  };
}
