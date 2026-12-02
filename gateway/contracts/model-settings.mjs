import { HttpError, clip } from "../shared/common.mjs";

export const modelSettingLabels = {
  off: "关闭", none: "关闭", minimal: "最少", low: "低", medium: "中", high: "高",
  xhigh: "极高", max: "最高", ultra: "超强",
};

export const modelValue = (value) => typeof value === "string" && value.trim() === value &&
  value.length > 0 && value.length <= 160 && !/[\u0000-\u001f\u007f]/.test(value);

export const modelSettingsChanged = () =>
  new HttpError(409, "MODEL_SETTINGS_CHANGED", "会话设置或运行状态已变化，请刷新");

export function modelSettingsPatch(patch) {
  const revision = patch?.revision ?? patch?.expectedRevision;
  if (!patch || typeof patch !== "object" || Array.isArray(patch) || !modelValue(revision) ||
      (Object.hasOwn(patch, "revision") && patch.revision !== revision) ||
      (Object.hasOwn(patch, "expectedRevision") && patch.expectedRevision !== revision) ||
      Object.keys(patch).some((key) => !["revision", "expectedRevision", "modelId", "thinking"].includes(key)) ||
      (!Object.hasOwn(patch, "modelId") && !Object.hasOwn(patch, "thinking")) ||
      (Object.hasOwn(patch, "modelId") && !modelValue(patch.modelId)) ||
      (Object.hasOwn(patch, "thinking") && patch.thinking !== null && !modelValue(patch.thinking))) {
    throw new HttpError(422, "INVALID_MODEL_SETTINGS", "请选择模型或思考强度，并带上当前修订");
  }
  const { expectedRevision, ...selection } = patch;
  return { ...selection, revision };
}

export function modelSettingsSelection(before, patch) {
  const modelId = patch.modelId ?? before.current.modelId;
  const model = before.options.find(({ id, availability }) => id === modelId && availability !== "unavailable");
  if (!model) throw new HttpError(422, "MODEL_UNAVAILABLE", "请选择平台当前可用的模型");
  const supports = (level) => model.thinking.some(({ value }) => value === level);
  const keep = supports(before.current.thinking);
  const expected = keep ? before.current.thinking : model.defaultThinking ?? (model.thinking.length ? undefined : null);
  const thinking = Object.hasOwn(patch, "thinking") ? patch.thinking : expected;
  if (!(supports(thinking) || (thinking === null && model.thinking.length === 0))) {
    throw new HttpError(422, "THINKING_UNAVAILABLE", "请选择所选模型支持的思考强度");
  }
  return { modelId, thinking };
}

export function normalizedModelOptions(options) {
  const unique = new Map();
  for (const option of Array.isArray(options) ? options : []) {
    if (!modelValue(option?.id) || unique.has(option.id)) continue;
    const levels = new Map();
    for (const entry of Array.isArray(option.thinking) ? option.thinking : []) {
      if (!modelValue(entry?.value) || levels.has(entry.value)) continue;
      levels.set(entry.value, { value: entry.value, label: modelValue(entry.label) ? entry.label
        : modelSettingLabels[entry.value] ?? entry.value });
      if (levels.size === 16) break;
    }
    unique.set(option.id, {
      id: option.id, label: typeof option.label === "string" && option.label.trim() ? clip(option.label.trim(), 160) : option.id,
      thinking: [...levels.values()],
      ...(levels.has(option.defaultThinking) ? { defaultThinking: option.defaultThinking } : {}),
      ...(Number.isSafeInteger(option.contextWindowTokens) && option.contextWindowTokens > 0
        ? { contextWindowTokens: option.contextWindowTokens } : {}),
      ...(Array.isArray(option.inputTypes) ? { inputTypes: option.inputTypes.filter(modelValue).slice(0, 8) } : {}),
      ...(modelValue(option.baseModel) ? { baseModel: option.baseModel } : {}),
      ...(modelValue(option.thinkingLevel) ? { thinkingLevel: option.thinkingLevel } : {}),
      ...(modelValue(option.thinkingLabel) ? { thinkingLabel: option.thinkingLabel } : {}),
      ...(option.availability === "unavailable" ? { availability: "unavailable" } : {}),
    });
    if (unique.size === 256) break;
  }
  return [...unique.values()];
}
