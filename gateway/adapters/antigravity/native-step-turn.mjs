import { validSessionId } from "./native-connection.mjs";

export const cascadeField = value => String(value ?? "").replace(/^CORTEX_STEP_(?:TYPE|STATUS)_/, "");

export function executionId(step) {
  const value = step?.metadata?.executionId;
  return typeof value === "string" && validSessionId.test(value) ? value : undefined;
}

// Older bridges omit source coordinates. When present, they must agree with the scoped RPC page.
export function ownsNativeStep(step, sessionId, index) {
  const source = step?.metadata?.sourceTrajectoryStepInfo;
  return Boolean(step) && (source?.cascadeId == null || source.cascadeId === sessionId) &&
    (source?.stepIndex == null || source.stepIndex === index);
}

export function sameNativeBoundary(a, b) {
  return a && b && a.type === b.type && executionId(a) === executionId(b) &&
    a.metadata?.createdAt === b.metadata?.createdAt &&
    a.metadata?.sourceTrajectoryStepInfo?.trajectoryId === b.metadata?.sourceTrajectoryStepInfo?.trajectoryId;
}

export function inputAnchor(steps, offset, end, sessionId, run, trajectory) {
  for (let i = end - 1; i >= 0; i--) {
    const step = steps[i], index = offset + i;
    const source = step?.metadata?.sourceTrajectoryStepInfo;
    const type = cascadeField(step?.type);
    if (!ownsNativeStep(step, sessionId, index) ||
        (source?.trajectoryId && trajectory && source.trajectoryId !== trajectory) ||
        (step.metadata?.executionId && executionId(step) !== run) || type === "SYSTEM_MESSAGE") return null;
    if (type === "USER_INPUT") return nativeUserInput(step) && executionId(step) === run ? "ag-" + index : null;
  }
  // The page starts inside the run. Its preceding input may be in the previous page.
  return undefined;
}

export function nativeUserInput(step) {
  const source = step?.metadata?.source;
  return cascadeField(step?.type) === "USER_INPUT" && (source == null ||
    source === "USER_EXPLICIT" || source === "CORTEX_STEP_SOURCE_USER_EXPLICIT");
}
