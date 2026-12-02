// Normalizes the native App Server and rollout representations without consulting Desktop preferences.
import { approvalPolicies } from "../../contracts/session-permissions.mjs";

const names = new Map([
  ["readOnly", "read-only"], ["readonly", "read-only"], ["read-only", "read-only"],
  ["workspaceWrite", "workspace-write"], ["workspace-write", "workspace-write"],
  ["dangerFullAccess", "danger-full-access"], ["danger-full-access", "danger-full-access"], ["disabled", "danger-full-access"],
  ["externalSandbox", "external-sandbox"], ["external-sandbox", "external-sandbox"],
]);

function decode(value) {
  if (typeof value === "string" && value.startsWith("{")) {
    try { return JSON.parse(value); } catch { return undefined; }
  }
  return value;
}

export function permissionValues(sandbox, approval) {
  const raw = decode(sandbox);
  const rule = decode(approval);
  return {
    sandbox: names.get(typeof raw === "string" ? raw : raw?.type) ?? null,
    approvalPolicy: typeof rule === "string" && [...approvalPolicies, "on-failure", "unless-trusted"].includes(rule)
      ? rule : rule?.granular ? "granular" : null,
  };
}

export function permissionMode(sandbox, approvalPolicy) {
  if (sandbox === "read-only") return "readonly";
  if (sandbox === "danger-full-access" && approvalPolicy === "never") return "full";
  if (["untrusted", "on-request", "on-failure", "unless-trusted", "granular"].includes(approvalPolicy)) return "approval";
  if (sandbox === "workspace-write" && approvalPolicy === "never") return "workspace";
  return null;
}

export function nativeSandbox(value) {
  switch (value) {
    case "read-only": return { type: "readOnly", networkAccess: false };
    case "workspace-write": return { type: "workspaceWrite", networkAccess: false, writableRoots: [] };
    case "danger-full-access": return { type: "dangerFullAccess" };
  }
}
