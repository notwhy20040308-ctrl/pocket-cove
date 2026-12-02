import { HttpError, sameSecret } from "../shared/common.mjs";
import { validOperationId } from "../storage/operations.mjs";
import { workReference } from "./session-commands.mjs";
import { body, isLoopback } from "./request.mjs";
import { json } from "./json-response.mjs";

export function localControlRoutes({ config, close, coordination, files }) {
  return async (req, res, url) => {
    const path = url.pathname;
    const local = isLoopback(req);
    if (path === "/__agent_pocket/stop") {
      if (!local) {
        throw new HttpError(403, "LOCAL_CONTROL_REQUIRED", "仅允许通过本机回环地址停止网关");
      }
      if (req.method !== "POST") {
        throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 停止本机网关");
      }
      if (!config.controlToken || !sameSecret(req.headers["x-pocket-control"], config.controlToken)) {
        throw new HttpError(401, "LOCAL_CONTROL_AUTH_REQUIRED", "请通过本机控制工具停止网关");
      }
      json(res, 200, { ok: true, stopped: true });
      setImmediate(() => void close());
      return true;
    }
    if (path === "/__agent_pocket/artifacts") {
      if (!local || !config.controlToken || !sameSecret(req.headers["x-pocket-control"], config.controlToken)) {
        throw new HttpError(401, "ARTIFACT_CONTROL_REQUIRED", "请通过本机发布工具交付文件");
      }
      if (req.method === "GET") {
        const found = files.published(url.searchParams.get("operation") ?? "");
        if (!found) throw new HttpError(404, "ARTIFACT_NOT_FOUND", "找不到此文件交付");
        json(res, 200, { ok: true, message: found });
        return true;
      }
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请提交文件交付");
      if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关");
      const value = await body(req);
      const { operationId, sessionId, attachments: ids, sourceMessageId } = value ?? {};
      if (!validOperationId(operationId) || typeof sessionId !== "string" || !Array.isArray(ids)
        || ids.length < 1 || ids.length > 8 || new Set(ids).size !== ids.length
        || ids.some((id) => typeof id !== "string")
        || (sourceMessageId !== undefined && (typeof sourceMessageId !== "string" || sourceMessageId.length > 120))) {
        throw new HttpError(422, "INVALID_ARTIFACT", "请提供交付编号、原会话和有效附件");
      }
      const work = workReference(value.work);
      if (!work) throw new HttpError(422, "INVALID_WORK", "请选择原任务与执行轮次");
      if (!files.published(operationId)) {
        await coordination.validateWork(work, sessionId);
        await coordination.peer(sessionId).page(null, 1);
      }
      const result = files.publish({ operationId, sessionId, work, sourceMessageId, ids });
      json(res, result.replayed ? 200 : 201, { ok: true, ...result });
      return true;
    }
    return false;
  };
}
