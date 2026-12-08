import { directoryWrite } from "./directory-snapshots.mjs";
import { HttpError } from "../shared/common.mjs";
import { modelSettingsPatch, modelValue, normalizedModelOptions } from "../contracts/model-settings.mjs";

const unavailable = () =>
  new HttpError(409, "MODEL_SETTINGS_UNAVAILABLE", "该会话当前从原平台管理模型设置");

export function sessionModelSettings({ registry, telemetry, holdSessionWrites }) {
  async function lastExecution(sessionId) {
    try {
      const latest = await (telemetry.readObservedModel ? telemetry.readObservedModel(sessionId) : telemetry.readL1(sessionId));
      if (!modelValue(latest?.actualModelId)) return undefined;
      return { modelId: latest.actualModelId, thinking: latest.thinkingEffort ?? null, observedAt: latest.observedAt };
    } catch { return undefined; }
  }

  async function read(agent, id, sessionId, observed = false) {
    const { session, capabilities } = registry.get(agent) ?? {};
    const port = session?.modelSettings;
    let native;
    if (port?.supports(id)) {
      try { native = await port.read(id); }
      catch (error) {
        if (!["MODEL_SETTINGS_UNAVAILABLE", "UPSTREAM_UNAVAILABLE", "UPSTREAM_TIMEOUT", "UPSTREAM_ERROR",
          "UPSTREAM_FAILED", "UPSTREAM_REJECTED"].includes(error?.code) && !capabilities?.isTransientError?.(error)) throw error;
        native = { availability: "unavailable", writable: false };
      }
    }
    return project(port, native, capabilities, sessionId, observed ? await lastExecution(sessionId) : undefined);
  }

  function project(port, native, capabilities, sessionId, execution) {
    const options = normalizedModelOptions(native?.options);
    const writable = !holdSessionWrites && native?.writable === true;
    const availability = native?.availability ?? (native ? "available" : "unsupported");
    return {
      schemaVersion: 1, ok: true, sessionId,
      scope: native?.scope ?? capabilities?.modelSettingsScope ?? "session",
      parameterCapabilities: capabilities?.parameterCapabilities,
      effective: native?.effective ?? "native",
      ...(native?.writeConsistency === "value_checked" ? { writeConsistency: native.writeConsistency } : {}),
      ...(modelValue(native?.provider) ? { provider: native.provider } : {}),
      current: { modelId: modelValue(native?.current?.modelId) ? native.current.modelId : null,
        thinking: modelValue(native?.current?.thinking) ? native.current.thinking : null },
      options, ...(modelValue(native?.revision) ? { revision: native.revision } : {}),
      availability, writable,
      controls: {
        model: options.length && writable && port?.write ? "select" : native?.current?.modelId || options.length ? "read_only" : "unsupported",
        thinking: native?.thinkingControl ?? (options.some((item) => item.thinking.length)
          ? writable && port?.write ? "select" : "read_only" : native?.current?.thinking ? "read_only" : "unsupported"),
      },
      ...(native?.status ? { status: native.status } : {}),
      ...(execution ? { lastExecution: execution } : {}),
    };
  }

  return {
    read,
    async write(agent, id, sessionId, value) {
      if (holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后保存");
      const patch = modelSettingsPatch(value);
      const { session, capabilities } = registry.get(agent) ?? {};
      const port = session?.modelSettings;
      if (!port?.supports(id) || !port.write) throw unavailable();
      const saved = await directoryWrite(registry, port.write(id, patch));
      return project(port, saved, capabilities, sessionId, saved.effective === "next_gateway_turn" ? await lastExecution(sessionId) : undefined);
    },
  };
}
