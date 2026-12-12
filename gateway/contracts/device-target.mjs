import { splitSessionKey } from "./session-key.mjs";

export function deviceTarget(gatewayId, sessionId) {
  if (typeof gatewayId !== "string" || !gatewayId.trim() || !splitSessionKey(sessionId)) {
    throw new TypeError("目标必须指定网关和完整会话编号");
  }
  return Object.freeze({ gatewayId: gatewayId.trim().toLowerCase(), sessionId });
}

export function targetKey({ gatewayId, sessionId }) {
  const target = deviceTarget(gatewayId, sessionId);
  return JSON.stringify([target.gatewayId, target.sessionId]);
}
