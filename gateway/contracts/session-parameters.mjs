import { HttpError } from "../shared/common.mjs";

const limits = {
  contextWindowTokens: [4096, 10_000_000],
  autoCompactTokens: [1024, 10_000_000],
  maxOutputTokens: [1, 1_000_000],
};

function scopes(contextWindow, autoCompact, maxOutput, outputField) {
  return Object.freeze({
    contextWindowTokens: Object.freeze({ scope: contextWindow }),
    autoCompactTokens: Object.freeze({ scope: autoCompact }),
    maxOutputTokens: Object.freeze({ scope: maxOutput, ...(outputField && { nativeField: outputField }) }),
  });
}

const observed = scopes("read_only", "unsupported", "unsupported");
export const parameterCapabilities = Object.freeze({
  codex: scopes("create_only", "create_only", "unsupported"),
  aistudio: scopes("read_only", "unsupported", "session", "maxOutputLength"),
  antigravity: observed,
});

const plain = value => value !== null && typeof value === "object" &&
  [Object.prototype, null].includes(Object.getPrototypeOf(value));
const invalid = message => new HttpError(422, "INVALID_SESSION_PARAMETERS", message);

export function validateSessionParameters(parameters) {
  if (!plain(parameters)) throw invalid("会话运行参数需要使用对象");
  for (const [key, value] of Object.entries(parameters)) {
    if (!Object.hasOwn(limits, key)) throw invalid("未知的会话运行参数：" + key);
    const [min, max] = limits[key];
    if (!Number.isSafeInteger(value) || value < min || value > max) {
      throw invalid(key + " 需要是 " + min + " 到 " + max + " 之间的整数");
    }
  }
  if (parameters.autoCompactTokens > parameters.contextWindowTokens) {
    throw invalid("自动压缩阈值不能超过上下文窗口");
  }
  return parameters;
}

export function creationParameters(platform, input) {
  const selected = {};
  for (const key of Object.keys(limits)) {
    if (!Object.hasOwn(input, key)) continue;
    if (parameterCapabilities[platform]?.[key]?.scope !== "create_only") {
      throw invalid("当前平台新建会话时不支持设置 " + key);
    }
    selected[key] = input[key];
  }
  return validateSessionParameters(selected);
}

export function parseModelOverrides(value = {}) {
  if (!plain(value)) throw invalid("modelOverrides 需要使用平台和模型组成的键");
  for (const [key, parameters] of Object.entries(value)) {
    const match = /^([a-z]+):([A-Za-z0-9*._/-]{1,160})$/.exec(key);
    if (!match || !Object.hasOwn(parameterCapabilities, match[1])) throw invalid("无效的模型覆盖键：" + key);
    validateSessionParameters(parameters);
    if (!Object.keys(parameters).length || Object.keys(parameters).some(name =>
      parameterCapabilities[match[1]][name].scope === "unsupported")) throw invalid("无效的模型默认参数：" + key);
  }
  return value;
}

function matchesModel(pattern, modelId) {
  if (!pattern.includes("*")) return pattern === modelId;
  const parts = pattern.split("*");
  const prefix = parts.shift(), suffix = parts.pop();
  if (!modelId.startsWith(prefix) || !modelId.endsWith(suffix)) return false;
  let cursor = prefix.length;
  for (const part of parts) {
    const index = modelId.indexOf(part, cursor);
    if (index < 0) return false;
    cursor = index + part.length;
  }
  return cursor <= modelId.length - suffix.length;
}

export function resolveModelParameterDefaults(platform, modelId, configuredOverrides = {}) {
  if (typeof modelId !== "string" || !modelId) return {};
  const defaults = platform === "codex" && /astra/i.test(modelId) ? { contextWindowTokens: 500000 } : {};
  const matches = [];
  for (const [key, parameters] of Object.entries(configuredOverrides)) {
    const [agent, pattern] = key.split(":");
    if (agent !== platform) continue;
    if (!matchesModel(pattern, modelId)) continue;
    matches.push({ parameters, specificity: pattern.includes("*") ? pattern.replaceAll("*", "").length : Infinity });
  }
  // Broader patterns supply fallbacks. Later entries win ties with equal specificity.
  for (const match of matches.sort((a, b) => a.specificity - b.specificity)) Object.assign(defaults, match.parameters);
  return defaults;
}
