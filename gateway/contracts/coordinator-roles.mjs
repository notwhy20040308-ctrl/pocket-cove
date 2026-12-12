import { splitSessionKey } from "./session-key.mjs";

export const roleCollection = "coordinator-roles";

// APM retains the project primary. Named duties target sessions on one gateway.
export function readRoleDirectory(row, gatewayId) {
  if (!gatewayId || !Array.isArray(row.roles)) return {};
  const roles = row.roles.filter(role => role?.gatewayId === gatewayId);
  if (!roles.every(role => typeof role.id === "string" && role.id &&
    typeof role.name === "string" && role.name.trim() && typeof role.duty === "string" &&
    typeof role.title === "string" && splitSessionKey(role.sessionId) &&
    Number.isSafeInteger(role.revision) && role.revision > 0)) return {};
  return { roleGatewayId: gatewayId, roles };
}

export function validRoleChange(data, gatewayId) {
  return Boolean(gatewayId && data?.gatewayId === gatewayId && typeof data.project === "string" &&
    data.project.trim() && typeof data.id === "string" && data.id.trim() &&
    Number.isSafeInteger(data.revision) && data.revision >= 0 &&
    (data.action === "remove" ? data.revision > 0 :
      data.action === "assign" && typeof data.name === "string" && data.name.trim() &&
      typeof data.duty === "string" && typeof data.title === "string" && splitSessionKey(data.sessionId)));
}
