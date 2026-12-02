export const hubStatusPath = "/api/workbench/hub";
export const hubEnablePath = "/api/workbench/hub/enable";

// GET status, or POST {} to enable. A read or a failed external probe never starts a ledger.
export function hubStatus(gatewayId, mode, status) {
  return {ok:true, gatewayId, mode, status, enabled:status === "ready"};
}
