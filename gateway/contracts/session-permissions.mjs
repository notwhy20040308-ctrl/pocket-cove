import { HttpError } from "../shared/common.mjs";

export const sandboxes = Object.freeze(["read-only", "workspace-write", "danger-full-access"]);
export const approvalPolicies = Object.freeze(["on-request", "untrusted", "never"]);

export function permissionPatch(input) {
  const invalid = () => new HttpError(422, "INVALID_PERMISSIONS", "请选择有效的会话权限并附上版本和操作编号");
  if (!input || typeof input !== "object" || Array.isArray(input)) throw invalid();
  const { expectedRevision, operationId, sandbox, approvalPolicy } = input;
  if (Object.keys(input).some(key => !["expectedRevision", "operationId", "sandbox", "approvalPolicy"].includes(key)) ||
      typeof expectedRevision !== "string" || !/^[a-f0-9]{32}$/.test(expectedRevision) ||
      typeof operationId !== "string" || !/^[a-z0-9._:-]{8,128}$/i.test(operationId) ||
      (sandbox === undefined && approvalPolicy === undefined) ||
      (sandbox !== undefined && !sandboxes.includes(sandbox)) ||
      (approvalPolicy !== undefined && !approvalPolicies.includes(approvalPolicy))) throw invalid();
  return { expectedRevision, operationId, ...(sandbox !== undefined && { sandbox }), ...(approvalPolicy !== undefined && { approvalPolicy }) };
}
