import { workbenchProxy } from "./workbench-proxy.mjs";
import { readProjectTimeline } from "../project-timeline.mjs";
import { matchSessionPath, projectsPath, requestLimit } from "../../contracts/mobile-routes.mjs";
import { HttpError } from "../../shared/common.mjs";
import { body } from "../../http/request.mjs";
import { json } from "../../http/json-response.mjs";

export function projectRoutes(config, context) {
  const proxy = workbenchProxy(config);
  return { async handle(req, res, url) {
    if (req.method === "GET" && url.pathname === projectsPath) {
      const page = await readProjectTimeline(context, "project", undefined, 0, { catalogue: true });
      json(res, 200, { ok: true, enabled: true, ...page }, { validator: true });
      return true;
    }
    const route = matchSessionPath(url.pathname);
    if (req.method === "PATCH" && route?.action === "project") {
      if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
      let key;
      try { key = decodeURIComponent(route.key); }
      catch { throw new HttpError(400, "INVALID_SESSION", "会话编号格式有误"); }
      const input = await body(req, requestLimit(req.method, url.pathname));
      const result = await context.projectContext.update(key, input, context.coordination.rawSession);
      json(res, 200, { ok: true, ...result });
      return true;
    }
    return proxy(req, res, url);
  } };
}
