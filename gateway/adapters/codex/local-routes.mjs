import { HttpError, sameSecret } from "../../shared/common.mjs";
import { validOperationId } from "../../storage/operations.mjs";

export function codexLocalRoutes(config, turnControl, boundary) {
  return [{
    match: (req, path) => req.method === "POST" && path === "/__agent_pocket/codex-stop",
    async handle(req, res, { local, body, json }) {
      if (!local || req.headers["x-pocket-edge"] || !config.controlToken ||
          !sameSecret(req.headers["x-pocket-control"], config.controlToken)) {
        throw new HttpError(401, "CODEX_STOP_CONTROL_REQUIRED", "需要本机 Codex 接续信任");
      }
      const { sessionId, turnId } = (await body(req, 2048)) ?? {};
      const live = !config.holdSessionWrites && boundary?.has(sessionId) && validOperationId(turnId) &&
        (await turnControl.activeTurn(sessionId)) === turnId;
      const continuation = live ? boundary.claim(sessionId, turnId) : undefined;
      json(res, 200, { ok: true, ...(continuation ? { continuation } : {}) });
    },
  }];
}
