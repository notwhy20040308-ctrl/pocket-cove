import { realpath, stat } from "node:fs/promises";
import { isAbsolute, relative } from "node:path";
import { HttpError, jsonUpstream } from "../../shared/common.mjs";

export const nativeId = /^[A-Za-z0-9_-]{1,128}$/;
export const missing = () => new HttpError(404, "SESSION_NOT_FOUND", "会话不可用");
export const cleared = { stopped: false, detail: "此会话由桌面端停止" };
export const staleRunningMs = 45 * 60 * 1000;
export const staleRunning = (at) => Date.now() - at > staleRunningMs;

export const toolName = (value) => typeof value === "string" && /^[\w.:-]{1,100}$/.test(value) ? value : "tool";

export async function safePath(file, root) {
  const [resolved, parent] = await Promise.all([realpath(file), realpath(root)]);
  const inside = relative(parent, resolved);
  if (!inside || inside === ".." || inside.startsWith("../") || inside.startsWith("..\\") || isAbsolute(inside)) throw missing();
  if (!(await stat(resolved)).isFile()) throw missing();
  return resolved;
}

export function registeredBridge(config, agent) {
  const bridge = config[agent + "Bridge"];
  const headers = bridge?.key ? { authorization: "Bearer " + bridge.key } : {};
  const route = (id) => "/sessions/" + encodeURIComponent(id);
  return {
    has(id) { return bridge?.sessions.has(id) ?? false; },
    canReconcile(id) { return this.has(id) && bridge.reconcile === true; },
    async send(id, text, operationId) {
      const result = await jsonUpstream(bridge.url, route(id) + "/messages", {
        data: { text, clientOpId: operationId }, headers, timeout: 8000,
      });
      if (result?.ok !== true || result.queued !== true) throw new HttpError(502,
        "DELIVERY_UNCERTAIN", "平台投递回执待核对");
      return { ticket: result.ticket ?? result.messageId };
    },
    async observe(id, operationId) {
      if (!this.canReconcile(id)) return;
      const value = await jsonUpstream(bridge.url,
        route(id) + "/operations/" + encodeURIComponent(operationId), { headers, timeout: 1500 });
      if (value?.operationId !== operationId || value.sessionId !== agent + ":" + id) return;
      return {
        operationId, sessionId: value.sessionId, state: value.state, nativeRef: value.nativeRef,
        turnOutcome: value.turnOutcome, result: value.result
      };
    },
  };
}
