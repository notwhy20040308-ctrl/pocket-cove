import { HttpError } from "../../shared/common.mjs";

function assertBridgeAuth(req, local, browser) {
  if (!local || req.headers["x-pocket-edge"] || !browser?.authenticate(req.headers["x-pocket-studio-key"])) {
    throw new HttpError(401, "STUDIO_BRIDGE_AUTH_REQUIRED", "这个入口用于本机浏览器桥");
  }
}

export function aiStudioLocalRoutes(config, browser) {
  return [
    {
      longPoll: true,
      match: (req, path) => req.method === "GET" && path === "/api/local/ai-studio/pending-signal",
      async handle(req, res, { local, json, url, shutdown }) {
        assertBridgeAuth(req, local, browser);
        const raw = url.searchParams.get("timeoutMs") ?? "25000";
        if (!/^\d+$/.test(raw)) throw new HttpError(400, "INVALID_TIMEOUT", "等待时间须为毫秒数");
        const timeout = Math.min(25000, Number(raw));
        const connections = req.headers["x-pocket-studio-connections"];
        const owners = connections === undefined ? null : new Set(connections.split(","));
        const client = new AbortController();
        const disconnect = () => client.abort();
        res.once("close", disconnect);
        try {
          const { cursor, ...notice } = await browser.pendingSignal(req.headers["x-pocket-studio-cursor"], owners,
            timeout, AbortSignal.any([shutdown, client.signal]));
          if (shutdown.aborted) return res.destroy();
          if (res.destroyed) return;
          res.setHeader("X-Pocket-Studio-Cursor", cursor);
          json(res, 200, notice);
        } finally {
          res.off("close", disconnect);
        }
      },
    },
    {
      match: (req, path) => req.method === "GET" && path === "/api/local/ai-studio/status",
      async handle(req, res, { local, json }) {
        assertBridgeAuth(req, local, browser);
        json(res, 200, {
          ok: true,
          allowDynamicSessions: browser.allowDynamicSessions(),
          registeredIds: browser.listSessionIds(),
        });
      },
    },
    {
      match: (req, path) => req.method === "POST" && /^\/api\/local\/ai-studio\/([\w-]{8,128})\/register$/.exec(path),
      async handle(req, res, { match, local, body, json }) {
        assertBridgeAuth(req, local, browser);
        const result = browser.registerSession(match[1], await body(req, 64 * 1024));
        json(res, 200, { ok: true, ...result });
      },
    },
    {
      match: (req, path) => req.method === "POST" && /^\/api\/local\/ai-studio\/([\w-]{8,128})\/unregister$/.exec(path),
      async handle(req, res, { match, local, json, observe }) {
        assertBridgeAuth(req, local, browser);
        const { cancellations, ...result } = browser.unregisterSession(match[1]);
        for (const fact of cancellations ?? []) observe(fact.operationId, fact);
        json(res, 200, { ok: true, ...result });
      },
    },
    {
      match: (req, path) => req.method === "POST" && /^\/api\/local\/ai-studio\/([\w-]{8,128})\/(keepalive|tab-closed|wake-result)$/.exec(path),
      async handle(req, res, { match, local, body, json }) {
        assertBridgeAuth(req, local, browser);
        const result = browser.updateTabLease(match[1], await body(req, 4096), match[2] === "tab-closed", match[2] === "wake-result");
        json(res, 200, { ok: true, ...result });
      },
    },
    {
      match: (req, path) => req.method === "POST" && /^\/api\/local\/ai-studio\/([\w-]{8,128})\/exchange$/.exec(path),
      async handle(req, res, { match, local, body, json, observe }) {
        assertBridgeAuth(req, local, browser);
        const { fact, ...reply } = browser.exchange(match[1], await body(req, 16 * 1024 * 1024), !config.holdSessionWrites);
        if (fact) observe(fact.operationId, fact);
        json(res, 200, { ok: true, ...reply });
      },
    },
  ];
}
