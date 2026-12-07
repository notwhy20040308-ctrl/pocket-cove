import { HttpError } from "../shared/common.mjs";
import { validRuntimeOperationId } from "./operation-key.mjs";

// Adapter evidence for inputs whose native parts cannot be reconstructed from their display text.
export const incompleteTurnInput = Symbol("incompleteTurnInput");
export const nativeTurnInputId = Symbol("nativeTurnInputId");
export const maxTurnInputLength = 12000;
export const multipleInputRetryReason = "多输入轮次请使用「编辑重发」";

const selectionKeys = ["turnId", "messageId"];
const validId = id => typeof id === "string" && id.length > 0 && id.length <= 256 && !/[\x00-\x1f]/.test(id);
const invalidSelection = selection => selectionKeys.some(k => k in selection && !validId(selection[k]));

export const turnActionModes = Object.freeze({
  retryTurn: "queue", editAndResend: "queue", rollbackTurn: "native", resetSession: "newSession",
});

export function parseTurnSelection(params) {
  const selection = Object.fromEntries(params);
  if (params.size !== Object.keys(selection).length || invalidSelection(selection) ||
      Object.keys(selection).some(k => !selectionKeys.includes(k))) {
    throw new HttpError(422, "INVALID_TURN", "请选择实际消息");
  }
  return selection;
}

export function turnActionCapabilities(declaration = {}, unavailable = {}, modeOverrides = {}) {
  return Object.fromEntries(Object.entries(turnActionModes).map(([action, mode]) => {
    const supported = declaration[action] === true;
    const reason = supported ? unavailable[action] ?? null : declaration[action] || "此平台没有提供这项操作";
    const resolvedMode = supported ? (modeOverrides[action] ?? mode) : "none";
    return [action, { supported, available: supported && !reason, reason, mode: resolvedMode }];
  }));
}

export function parseTurnAction(input) {
  const allowedKeys = ["action", "operationId", "expectedTurnId", ...selectionKeys, "text", "revert", "confirmFileRevert"];
  if (!input || typeof input !== "object" || Array.isArray(input) || typeof input.action !== "string" ||
      !Object.hasOwn(turnActionModes, input.action) || !validRuntimeOperationId(input.operationId)
      || !(input.expectedTurnId === null || validId(input.expectedTurnId))
      || invalidSelection(input)
      || ["revert", "confirmFileRevert"].some(k => k in input && typeof input[k] !== "boolean")
      || Object.keys(input).some(k => !allowedKeys.includes(k))
      || (input.action === "editAndResend" ? !(typeof input.text === "string" && input.text.trim() &&
        input.text.length <= maxTurnInputLength) : "text" in input)
      || (input.action === "resetSession" && (input.turnId || input.messageId))) {
    throw new HttpError(422, "INVALID_TURN_ACTION", "请核对操作、轮次、正文和操作编号");
  }
  return input;
}
