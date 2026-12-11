import { pendingPath, pendingRoute, answerLimit } from "../contracts/mobile-routes.mjs";
import { states } from "../contracts/pending-interactions.mjs";
import { HttpError } from "../shared/common.mjs";
import { body, number } from "./request.mjs";
import { json } from "./json-response.mjs";

function stream(req, res, store, streams) {
  const { feedId } = store;
  const cursor = req.headers["last-event-id"];
  const head = store.seq();
  const match = typeof cursor === "string" && /^([a-z0-9-]+):(\d+)$/.exec(cursor);
  const valid = match && match[1] === feedId && Number(match[2]) >= store.floor() && Number(match[2]) <= head;
  let seq = valid ? Number(match[2]) : head;
  res.writeHead(200, { "content-type": "text/event-stream", "cache-control": "no-store", "x-accel-buffering": "no" });
  res.write(": ready\n\n");
  function emit(name, data) {
    return res.write("id: " + feedId + ":" + seq + "\nevent: pending_interaction." + name +
      "\ndata: " + JSON.stringify({ schemaVersion: 1, feedId, seq, priority: "blocking", ...data }) + "\n\n");
  }
  if (cursor && !valid) emit("reset", { reason: "cursor_mismatch" });
  let blocked = false, scheduled;
  function pump() {
    if (blocked || scheduled || res.destroyed) return;
    if (seq < store.floor()) {
      seq = store.seq();
      emit("reset", { reason: "retention" });
      return;
    }
    for (const event of store.eventsAfter(seq)) {
      const { interactionId, sessionId, platform, kind, revision, state } = JSON.parse(event.summary);
      seq = event.seq;
      if (!emit(event.type, { interactionId, sessionId, platform, kind, revision, state })) {
        blocked = true;
        res.once("drain", () => { blocked = false; pump(); });
        return;
      }
    }
    if (seq < store.seq()) scheduled = setImmediate(() => { scheduled = undefined; pump(); });
  }
  streams.add(res);
  store.listeners.add(pump);
  const heartbeat = setInterval(() => { if (!blocked && !res.writableNeedDrain) res.write(": heartbeat\n\n"); }, 15000).unref();
  res.once("close", () => {
    clearInterval(heartbeat); clearImmediate(scheduled);
    store.listeners.delete(pump); streams.delete(res);
  });
  pump();
}
export function pendingRoutes(service, streams) {
  return async (req, res, url, streaming) => {
    if (!url.pathname.startsWith(pendingPath)) return false;
    const route = pendingRoute(req.method, req.url);
    if (!route) throw new HttpError(404, "NOT_FOUND", "待办接口不存在");
    if (!service) throw new HttpError(503, "INTERACTION_UNAVAILABLE", "待办存储暂不可用");
    const { store } = service;
    if (route.action === "stream") { streaming(); stream(req, res, store, streams); }
    if (route.action === "list") {
      await service.initialRead;
      const q = url.searchParams;
      const status = q.get("status") ?? "pending";
      if (status !== "all" && !states.includes(status)) throw new HttpError(400, "INVALID_STATUS", "未知的待办状态");
      const page = store.list({ sessionId: q.get("sessionId"), status, limit: number(q, "limit", 32, 100), cursor: q.get("cursor") });
      json(res, 200, { ok: true, ...page, sourceCoverage: service.coverage }, { validator: true });
    }
    if (route.action === "detail") json(res, 200, { ok: true, interaction: service.detail(route.id) }, { validator: true });
    if (route.action === "answer" || route.action === "dismiss" || route.action === "receipt") {
      const result = route.action === "receipt" ? store.receipt(store.op(route.id)) :
        await service[route.action](route.id, await body(req, answerLimit));
      json(res, result.status, result.body);
    }
    return true;
  };
}
