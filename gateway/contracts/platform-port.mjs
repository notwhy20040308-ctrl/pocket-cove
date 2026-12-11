import { FirstMessage } from "./session-commands.mjs";
import { turnActionModes } from "./turn-actions.mjs";

export function parameterScopes(contextWindow, autoCompact, maxOutput, outputField) {
  return Object.freeze({
    contextWindowTokens: Object.freeze({ scope: contextWindow }),
    autoCompactTokens: Object.freeze({ scope: autoCompact }),
    maxOutputTokens: Object.freeze({ scope: maxOutput, ...(outputField && { nativeField: outputField }) }),
  });
}

const requiredSessionMethods = ["health", "list", "describe", "page", "changes", "validateCursor", "validateSend", "send", "stop", "interrupt"];
const attachmentModes = new Set(["native_upload", "local_path", "none"]);
const modelScopes = new Set(["session", "gateway", "runtime"]);
const firstMessageModes = new Set(Object.values(FirstMessage));

export function validatePlatformDeclaration(port) {
  if (!port || !/^[a-z][a-z0-9_-]{0,31}$/.test(port.id ?? "") || typeof port.label !== "string" || !port.label.trim()
      || !(port.sessionIdPattern instanceof RegExp) || port.sessionIdPattern.global || port.sessionIdPattern.sticky) {
    throw new TypeError("Invalid platform declaration");
  }
  const capabilities = port.capabilities;
  for (const [field, values] of [["quotaModel", ["windowed", "bucketed", "none"]], ["archiveMode", ["native", "hidden_local"]],
    ["requiresInitialMessage", [true, false]], ["createPolicySupported", [true, false]]]) {
    if (capabilities?.[field] !== undefined && !values.includes(capabilities[field]))
      throw new TypeError("Invalid capabilities." + field + " for " + port.id);
  }
  if (!capabilities || !attachmentModes.has(capabilities.attachmentMode) || !modelScopes.has(capabilities.modelSettingsScope)) {
    throw new TypeError("Invalid capabilities for " + port.id);
  }
  for (const name of ["canSteer", "canInterrupt", "supportsModelSwitch"]) {
    if (typeof capabilities[name] !== "boolean") throw new TypeError("Invalid capabilities." + name + " for " + port.id);
  }
  if (capabilities.turnActions && (Object.keys(capabilities.turnActions).some(name => !Object.hasOwn(turnActionModes, name))
    || Object.keys(turnActionModes).some(name => capabilities.turnActions[name] !== true &&
      !(typeof capabilities.turnActions[name] === "string" && capabilities.turnActions[name].trim())))) {
    throw new TypeError("Invalid turnActions declaration for " + port.id);
  }
  if (capabilities.canCreate ? !firstMessageModes.has(capabilities.firstMessage) : capabilities.firstMessage !== undefined) {
    throw new TypeError("Invalid capabilities.firstMessage for " + port.id);
  }
  return port;
}

export function validatePlatformModule(port) {
  validatePlatformDeclaration(port);
  for (const name of requiredSessionMethods) {
    if (typeof port.session?.[name] !== "function") throw new TypeError(port.id + " is missing session." + name);
  }
  if (port.capabilities.turnActions?.rollbackTurn === true && typeof port.session.rollbackTurn !== "function")
    throw new TypeError(port.id + " is missing session.rollbackTurn");
  // turnActionFacts may return candidates: all native user inputs for the selected turn.
  // An empty array means no target was found. Omit it when native evidence is incomplete.
  // matchNativeTurnIds also declares that projected history groups are contiguous by native turn ID.
  // rollbackWholeTurn declares that reverting any member removes the entire turn. Its candidates
  // must include every native input in order, also for a default read of the current head.
  if (port.session.turnActionFacts !== undefined && typeof port.session.turnActionFacts !== "function")
    throw new TypeError(port.id + " has an invalid session.turnActionFacts");
  if ((port.session.canClearGoal !== undefined || port.session.clearGoal !== undefined) &&
      (typeof port.session.canClearGoal !== "function" || typeof port.session.clearGoal !== "function")) {
    throw new TypeError(port.id + " requires both session.canClearGoal and session.clearGoal");
  }
  if (port.session.ownsNativePin !== undefined &&
      [port.session.ownsNativePin, port.session.pinnedSessions, port.session.setPinned].some(handler => typeof handler !== "function")) {
    throw new TypeError(port.id + " requires a native pin owner, reader, and writer");
  }
  if (port.capabilities.canCreate && typeof port.session.create !== "function") throw new TypeError(port.id + " is missing session.create");
  if (port.capabilities.canArchive && (typeof port.session.archive !== "function" || typeof port.session.unarchive !== "function")) {
    throw new TypeError(port.id + " is missing archive handlers");
  }
  for (const route of port.localRoutes ?? []) {
    if (typeof route.match !== "function" || typeof route.handle !== "function") throw new TypeError("Invalid local route for " + port.id);
  }
  if (port.telemetry?.supported && typeof port.telemetry.read !== "function") throw new TypeError(port.id + " is missing telemetry.read");
  if (port.account && (!port.account.ref || typeof port.account.read !== "function")) throw new TypeError("Invalid account port for " + port.id);
  if (port.usage !== undefined) validateUsage(port.id, port.usage);
  if (typeof port.close !== "function") throw new TypeError(port.id + " is missing close");
  return port;
}

function validateUsage(id, usage) {
  if (!usage || typeof usage !== "object" || Array.isArray(usage)) {
    throw new TypeError("Invalid usage port for " + id);
  }
  const meta = usage.heatmapMeta;
  if (!meta || typeof meta !== "object" || Array.isArray(meta) || ["source", "coverage", "inputBasis"].some(key => typeof meta[key] !== "string" || !meta[key])) {
    throw new TypeError("Invalid usage.heatmapMeta for " + id);
  }
  for (const name of ["readHeatmap", "readRecapEvents"]) {
    if (usage[name] !== undefined && typeof usage[name] !== "function") {
      throw new TypeError("Invalid usage." + name + " for " + id);
    }
  }
}
