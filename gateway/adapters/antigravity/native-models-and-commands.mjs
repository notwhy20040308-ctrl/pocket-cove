import { fileURLToPath, pathToFileURL } from "node:url";
import { HttpError, sha } from "../../shared/common.mjs";
import { modelSettingLabels, modelSettingsChanged, modelSettingsSelection, modelValue } from "../../contracts/model-settings.mjs";
import { nextInvocation, workspaceKeys } from "./native-connection.mjs";
import { wakeCompaction } from "../../application/compaction-wakeup.mjs";
import { installedCommands, slashDefinitions } from "./slash-commands.mjs";

export const nativeDefaultProfile = "__native_default__";

function modelFields(label) {
  const suffix = /\s*\((\w+)\)\s*$/.exec(label);
  const level = suffix?.[1].toLowerCase();
  if (level === "thinking" || Object.hasOwn(modelSettingLabels, level)) {
    return { baseModel: label.slice(0, suffix.index), thinkingLevel: level,
      thinkingLabel: level === "thinking" ? "思考" : modelSettingLabels[level] };
  }
  return { baseModel: label, thinkingLevel: null, thinkingLabel: null };
}

export function createNativeModelsAndCommands(config, connection, execution, modelProfiles, readWorkspace, readToolConfig) {
  const { endpoint, endpoints, has, invalidateSummary, nativeRequest, owner, summarySnapshot } = connection;
  const { currentExecution, invalidateStepProbe, observedState, probeTrajectoryState } = execution;
  const firstDeliveries = new Map();
  const firstDeliveryTtlMs = Number.isFinite(config?.firstDeliveryTtlMs) && config.firstDeliveryTtlMs >= 0
    ? config.firstDeliveryTtlMs : 60_000;
  const modelLabelTtlMs = 60_000;
  const modelLabelOfflineTtlMs = 5_000;
  let modelLabelCache;

  function pruneFirstDeliveries(nowMs = Date.now()) {
    for (const [key, entry] of firstDeliveries) {
      if (nowMs >= entry.expiresAt) firstDeliveries.delete(key);
    }
  }

  function readFirstDelivery(id) {
    const entry = firstDeliveries.get(id);
    if (!entry) return undefined;
    if (Date.now() >= entry.expiresAt) {
      firstDeliveries.delete(id);
      return undefined;
    }
    return entry;
  }

  function rememberFirstDelivery(id, delivery) {
    const nowMs = Date.now();
    pruneFirstDeliveries(nowMs);
    firstDeliveries.delete(id);
    firstDeliveries.set(id, { ...delivery, expiresAt: nowMs + firstDeliveryTtlMs });
    if (firstDeliveries.size > 128) firstDeliveries.delete(firstDeliveries.keys().next().value);
  }

  function extractModelLabels(profiles) {
    const labels = new Map();
    for (const profile of Array.isArray(profiles) ? profiles : []) {
      const display = typeof profile?.label === "string" ? profile.label.trim() : "";
      if (!display || /^MODEL_PLACEHOLDER_/i.test(display)) continue;
      for (const key of [profile.modelOrAlias?.model, profile.modelId, profile.modelOrAlias?.alias]) {
        if (typeof key === "string" && key.trim() && !labels.has(key.trim())) {
          labels.set(key.trim(), display);
        }
      }
    }
    return labels;
  }

  function rememberModelLabels(profiles) {
    const labels = extractModelLabels(profiles);
    if (!labels.size) return;
    const version = sha(JSON.stringify([...labels.entries()].sort((a, b) => a[0].localeCompare(b[0])))).slice(0, 16);
    modelLabelCache = { value: Promise.resolve({ labels, version }), expires: Date.now() + modelLabelTtlMs };
  }

  function modelLabels() {
    if (!(config?.connectionFile || config?.daemonDirectory)) {
      return Promise.resolve({ labels: new Map(), version: "" });
    }
    if (modelLabelCache && Date.now() < modelLabelCache.expires) return modelLabelCache.value;
    const entry = { expires: Infinity };
    entry.value = (async () => {
      try {
        const available = await endpoints();
        if (!available.length) {
          entry.expires = Date.now() + modelLabelOfflineTtlMs;
          return { labels: new Map(), version: "" };
        }
        // GetCascadeModelConfigData({}) is platform-global; query the newest live LS.
        const sorted = [...available].sort((a, b) => b.registeredAt - a.registeredAt || a.httpPort - b.httpPort);
        let profiles;
        for (const connection of sorted) {
          const catalog = await nativeRequest(connection, "GetCascadeModelConfigData", {}, 2500).catch(() => undefined);
          if (Array.isArray(catalog?.clientModelConfigs) && catalog.clientModelConfigs.length) {
            profiles = catalog.clientModelConfigs;
            break;
          }
        }
        const labels = extractModelLabels(profiles);
        const version = labels.size
          ? sha(JSON.stringify([...labels.entries()].sort((a, b) => a[0].localeCompare(b[0])))).slice(0, 16)
          : "";
        entry.expires = Date.now() + (labels.size ? modelLabelTtlMs : modelLabelOfflineTtlMs);
        return { labels, version };
      } catch {
        entry.expires = Date.now() + modelLabelOfflineTtlMs;
        return { labels: new Map(), version: "" };
      }
    })();
    modelLabelCache = entry;
    return entry.value;
  }

  async function ownedModelCatalogue(id, resident) {
    resident ??= owner(await summarySnapshot(), id);
    const connection = resident?.connection ?? await endpoint(id);
    const catalog = await nativeRequest(connection, "GetCascadeModelConfigData", {}, 3500);
    const profiles = Array.isArray(catalog?.clientModelConfigs) ? catalog.clientModelConfigs : [];
    rememberModelLabels(profiles);
    return { connection, profiles, defaultProfile: catalog?.defaultOverrideModelConfig };
  }

  function profilePlannerConfig(profile) {
    const candidate = profile?.modelOrAlias;
    if (modelValue(candidate?.model)) return { planModel: candidate.model };
    if (modelValue(candidate?.alias)) return { requestedModel: { alias: candidate.alias } };
  }

  function deliveryModel(profiles, defaultProfile, requested) {
    if (requested !== nativeDefaultProfile) return profiles.find(item => item.modelId === requested);
    return defaultProfile ?? (profiles.length === 1 ? profiles[0] : undefined);
  }

  async function readModelSettings(id) {
    const { profiles } = await ownedModelCatalogue(id);
    const options = profiles.filter(p => modelValue(p.modelId) && p.modelId !== nativeDefaultProfile &&
      profilePlannerConfig(p)).map(({ modelId, label, supportsImages }) => ({
      id: modelId, label, ...modelFields(modelValue(label) ? label : modelId),
      thinking: [], inputTypes: supportsImages === true ? ["text", "image"] : ["text"]
    }));
    const current = modelProfiles?.read(id);
    const writable = Boolean(current) && options.length > 0;
    if (writable) {
      const label = "沿用反重力默认";
      options.unshift({ id: nativeDefaultProfile, label, ...modelFields(label), thinking: [] });
    }
    return { scope: "gateway", effective: "next_gateway_turn", provider: "Antigravity IDE · 仅 AgentPocket 发信",
      current: { modelId: current?.profile ?? null, thinking: null }, revision: current?.revision,
      options, availability: writable ? "available" : "read_only", writable, thinkingControl: "profile" };
  }

  async function writeModelSettings(id, patch) {
    const before = await readModelSettings(id);
    if (patch.revision !== before.revision) throw modelSettingsChanged();
    if (!before.writable) throw new HttpError(409, "MODEL_SETTINGS_UNAVAILABLE", "当前原生会话没有可选模型档位");
    const selected = modelSettingsSelection(before, patch).modelId;
    const profile = selected === nativeDefaultProfile ? null : selected;
    if (profile === before.current.modelId) return before;
    const saved = modelProfiles.save(id, profile, patch.revision);
    return { ...before, current: { modelId: saved.profile, thinking: null }, revision: saved.revision };
  }

  async function prepareProfileDelivery(id, modelProfile, resident) {
    const first = readFirstDelivery(id);
    if (first?.profile === modelProfile) return first.selection;
    const { connection, profiles, defaultProfile } = await ownedModelCatalogue(id, resident);
    const profile = deliveryModel(profiles, defaultProfile, modelProfile);
    const plannerConfig = profilePlannerConfig(profile);
    if (!plannerConfig) throw new HttpError(422, "MODEL_UNAVAILABLE", "该消息选用的反重力档位已经下线，请选择新档位后重发");
    return { connection, plannerConfig, supportsImages: profile.supportsImages };
  }

  function mergePlannerConfig(plannerConfig) {
    const toolConfig = readToolConfig?.();
    if (!plannerConfig && !toolConfig) return undefined;
    return { ...(plannerConfig ?? {}), ...(toolConfig ? { toolConfig } : {}) };
  }

  async function discoverSlashCommands(id) {
    if (!has(id) || !(config?.connectionFile || config?.daemonDirectory)) return [];
    const views = await summarySnapshot(0);
    const resident = owner(views, id);
    const connection = resident?.connection ?? (views.length === 1 ? views[0].connection : undefined);
    if (!connection) {
      throw views.length > 1
        ? new HttpError(503, "ANTIGRAVITY_BRIDGE_AMBIGUOUS", "请在原 Antigravity IDE 打开目标会话")
        : new HttpError(503, "ANTIGRAVITY_BRIDGE_OFFLINE", "请在原 IDE 打开目标会话");
    }
    const owned = c => sha(JSON.stringify([c.httpPort, c.pid, c.csrfToken]));
    const ownerRevision = owned(connection);
    const workspace = readWorkspace(id);
    const workspaceUris = workspace ? [workspace.startsWith("file:") ? workspace : pathToFileURL(workspace).href]
      : workspaceKeys(resident?.summaries?.[id]?.workspaces).map(path => pathToFileURL(path).href);
    const profile = modelProfiles?.read(id)?.profile;
    const profilePlanner = profile ? (await prepareProfileDelivery(id, profile, resident ?? { connection })).plannerConfig : undefined;
    const initialPlanner = mergePlannerConfig(profilePlanner);
    const cascadeConfig = initialPlanner ? { plannerConfig: initialPlanner } : {};
    const [slash, workflows, installed, prompts] = await Promise.all([
      nativeRequest(connection, "GetSlashCommands", { cascadeId: id, workspaceUris, cascadeConfig }, 3500),
      nativeRequest(connection, "GetAllWorkflows", { workspaceUris }, 3500)
        .catch(error => { if (error.status === 404 || error.status === 501) return {}; throw error; }),
      installedCommands(config.geminiHome, workspaceUris.map(uri => fileURLToPath(uri))),
      // Like the IDE, keep the slash and workflow results when the optional MCP metadata service is offline.
      nativeRequest(connection, "ListMcpPrompts", {}, 3500).catch(() => ({})),
    ]);
    return slashDefinitions([...(slash.commands ?? []), ...installed], workflows.workflows ?? [], prompts.prompts ?? [], ownerRevision, async (item, text, checkpoint) => {
      const latestViews = await summarySnapshot(0);
      const latest = owner(latestViews, id);
      const latestConnection = latest?.connection ?? (latestViews.length === 1 ? latestViews[0].connection : undefined);
      if (!latestConnection || owned(latestConnection) !== ownerRevision || readWorkspace(id) !== workspace ||
          modelProfiles?.read(id)?.profile !== profile) throw new HttpError(409, "OWNER_CHANGED", "原会话连接或配置已切换");
      const summary = latest?.summaries?.[id];
      let observed = observedState(id, summary);
      let stepCount = summary?.stepCount;
      if (!summary && !observed.status) {
        const probed = await probeTrajectoryState(latestConnection, id, { fresh: true });
        if (probed) {
          observed = probed;
          stepCount = probed.stepCount;
        }
      }
      if (!observed.idleConfirmed && !(summary && (await currentExecution(connection, id, latest.summaries))?.backgroundWaiting)) {
        throw new HttpError(409, "SESSION_BUSY", "当前轮结束后可执行命令");
      }
      const startedAt = Date.now();
      const anchor = { ownerRevision, nativeId: id, startStepIndex: stepCount ?? 0,
        acceptedAtMs: startedAt, acceptedAt: new Date(startedAt).toISOString() };
      checkpoint(anchor);
      try {
        const execPlanner = mergePlannerConfig(profilePlanner);
        const execCascadeConfig = execPlanner ? { plannerConfig: execPlanner } : {};
        const response = await nativeRequest(connection, "SendUserCascadeMessage", { cascadeId: id,
          items: [{ item }, ...(text ? [{ text }] : [])], messageOrigin: "AGENT_MESSAGE_ORIGIN_IDE",
          deliveryStrategy: nextInvocation, cascadeConfig: execCascadeConfig }, 6000);
        if (!response || typeof response !== "object" || Array.isArray(response)) throw new Error("Invalid slash response");
        if (item.slashCommand?.info?.name === "compact" && /^(?:SLASH_COMMAND_TYPE_)?SYSTEM$/.test(item.slashCommand.info.type)) {
          wakeCompaction("antigravity:" + id);
        }
        return { ...anchor, receiptState: "accepted" };
      } catch (error) {
        if (error.code === "UPSTREAM_REJECTED") throw new HttpError(422, "ANTIGRAVITY_COMMAND_REJECTED", "原 IDE 拒绝了命令");
        return { ...anchor, receiptState: "uncertain", error: "ANTIGRAVITY_COMMAND_UNCERTAIN" };
      } finally { invalidateStepProbe(id); invalidateSummary(); }
    });
  }

  return {
    modelLabels, readModelSettings, writeModelSettings, prepareProfileDelivery, discoverSlashCommands,
    deliveryModel, profilePlannerConfig, rememberModelLabels, mergePlannerConfig,
    rememberFirstDelivery,
    clearFirstDelivery: id => firstDeliveries.delete(id),
    sessionInfo: async id => {
      const first = readFirstDelivery(id);
      return first ? { lastModifiedTime: first.lastModifiedTime } : owner(await summarySnapshot(), id)?.summaries[id];
    },
    deliveryProfile: (id, { firstMessage } = {}) => modelProfiles?.read(id).profile ?? (firstMessage ? nativeDefaultProfile : undefined),
  };
}
