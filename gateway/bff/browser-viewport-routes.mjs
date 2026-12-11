import { browserCoordinator, approvedPage } from "../adapters/browser/coordinator.mjs";
import { browserRoute, supportsBrowserViewport } from "../contracts/browser-viewport.mjs";
import { body, isLoopback } from "../http/request.mjs";
import { json, matchesEtag } from "../http/json-response.mjs";
import { requestAuth } from "../http/runtime-routes.mjs";
import { HttpError } from "../shared/common.mjs";

const capture = "/__agent_pocket/browser/";
export function browserViewportRoutes(config, { coordination, registry, hidden }) {
  const view = browserCoordinator({ hidden });
  async function visible(id) {
    if (!registry.parse(id) || hidden.has(id)) throw new HttpError(404, "SESSION_NOT_FOUND", "会话不可用");
    const session = await coordination.rawSession(id);
    if (!session || session.archived) throw new HttpError(404, "SESSION_NOT_FOUND", "会话不可用");
  }
  return {
    publications: [{ event: "browserViewport", read: id => supportsBrowserViewport(id) ? view.state(id) : undefined,
      revision: state => JSON.stringify(state) }],
    close: view.clear,
    async local(req, res, url) {
      if (!url.pathname.startsWith(capture)) return false;
      if (!isLoopback(req) || req.headers["x-pocket-edge"] || !/^127\.0\.0\.1:\d+$/.test(req.headers.host ?? "")) {
        throw new HttpError(403, "LOCAL_ONLY", "浏览器绑定仅限本机");
      }
      const action = url.pathname.slice(capture.length);
      if (action === "pair" && req.method === "GET") {
        res.writeHead(200, { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store",
          "referrer-policy": "no-referrer", "content-security-policy": "default-src 'none'; frame-ancestors 'none'" })
          .end("请在这个标签页点击 AgentPocket 浏览器预览扩展。");
        return true;
      }
      if (req.method !== "POST") return false;
      if (action === "issue") {
        if (req.headers.origin || !requestAuth(req.headers, config, false)) throw new HttpError(401, "AUTH_REQUIRED", "需要本机凭据");
        const { sessionId, page, label } = await body(req, 4096);
        if (!browserRoute("/api/agents/sessions/" + sessionId + "/browser/state")) throw new HttpError(400, "INVALID_SESSION", "会话编号无效");
        await visible(sessionId);
        const approved = approvedPage(page);
        const ticket = view.issue(sessionId, page, label ?? "");
        json(res, 201, { pairingUrl: "http://" + req.headers.host + capture + "pair#" + ticket + "|" + encodeURIComponent(approved.origin) });
        return true;
      }
      if (!["claim", "publish"].includes(action)) return false;
      if (!/^chrome-extension:\/\/[a-p]{32}$/.test(req.headers.origin ?? "")) throw new HttpError(403, "EXTENSION_REQUIRED", "需要已绑定的扩展");
      const token = req.headers["x-pocket-viewport"];
      if (action === "claim") json(res, 200, view.claim(token));
      else { view.publish(token, await body(req, 264 * 1024)); json(res, 200, { ok: true }); }
      return true;
    },
    async handle(req, res, url) {
      const match = browserRoute(req.url);
      if (!match || req.method !== "GET") return false;
      await visible(match.sessionId);
      if (match.resource === "state") { json(res, 200, view.state(match.sessionId)); return true; }
      const frame = view.frame(match.sessionId);
      if (!frame) throw new HttpError(404, "VIEWPORT_INACTIVE", "当前没有浏览器画面");
      const headers = { etag: frame.etag, "cache-control": "private, no-store", "x-content-type-options": "nosniff" };
      if (matchesEtag(req.headers["if-none-match"], frame.etag)) res.writeHead(304, headers).end();
      else res.writeHead(200, { ...headers, "content-type": "image/jpeg", "content-length": frame.bytes.length }).end(frame.bytes);
      return true;
    },
  };
}
