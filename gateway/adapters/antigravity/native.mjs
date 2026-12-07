import { plannerMeta } from "./planner-phase.mjs";
import { nativeImages } from "../native-images.mjs";
import { spawn } from "node:child_process";
import { randomUUID } from "node:crypto";
import { constants } from "node:fs";
import { access, open, readFile, readdir, stat } from "node:fs/promises";
import { join, normalize } from "node:path";
import { connect } from "node:net";
import { createInterface } from "node:readline";
import { fileURLToPath, pathToFileURL } from "node:url";
import { setTimeout as sleep } from "node:timers/promises";
import { HttpError, iso, jsonUpstream, message, sha, updateGatewayConfig } from "../../shared/common.mjs";
import { modelSettingLabels, modelSettingsChanged, modelSettingsSelection, modelValue } from "../../contracts/model-settings.mjs";
import { antigravityBackgroundWait } from "../history/run-trace.mjs";
import { shortName, toolArgs } from "../history/turn-changes.mjs";
import { needsFullContent } from "./full-transcript.mjs";
import { readQueuedInputs } from "./queued-inputs.mjs";
import { installedCommands, slashDefinitions } from "./slash-commands.mjs";
import { questionPort } from "./pending-interactions.mjs";

const prefix = /^\[来自手机 AgentPocket · (P-[0-9A-Z]+)\]\n/;
const fromPlatform = /^The following is a <SYSTEM_MESSAGE>[^\n]*\n\n<SYSTEM_MESSAGE>\n\[Message\][^\n]* content=/;
const nativeService = "/exa.language_server_pb.LanguageServerService/";
const whenIdle = "MESSAGE_DELIVERY_STRATEGY_WHEN_IDLE";
const nextInvocation = "MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION";
const nativeDefaultProfile = "__native_default__";
const validSessionId = /^[A-Za-z0-9_-]{8,128}$/;

const cascadeField = value => String(value ?? "").replace(/^CORTEX_STEP_(?:TYPE|STATUS)_/, "");
const runningStep = new Set(["GENERATING", "RUNNING", "PENDING", "WAITING", "QUEUED"]);

function foregroundFinished(steps, executionId, completeTail, backgroundCandidate = false) {
  const sameRun = steps.filter(step => step.metadata?.executionId === executionId);
  const latestInput = sameRun.findLastIndex(step => cascadeField(step.type) === "USER_INPUT");
  const tail = sameRun.slice(latestInput + 1);
  if (!tail.length) return false;
  const latest = tail.at(-1);
  const recentAt = Date.parse(latest.metadata?.createdAt ?? latest.createdAt);
  const finalReply = completeTail && latest === steps.at(-1) && cascadeField(latest.type) === "PLANNER_RESPONSE" &&
    cascadeField(latest.status) === "DONE" && !latest.plannerResponse?.toolCalls?.length &&
    Boolean((latest.plannerResponse?.modifiedResponse || latest.plannerResponse?.response)?.trim());
  let background = false;
  let foreground = false;
  const pendingCalls = new Set();
  for (const step of tail) {
    const type = cascadeField(step.type);
    const status = cascadeField(step.status);
    if (type === "PLANNER_RESPONSE") {
      for (const call of step.plannerResponse?.toolCalls ?? []) if (call.id) pendingCalls.add(call.id);
      if (runningStep.has(status) || step === latest && step.plannerResponse?.toolCalls?.length) foreground = true;
      continue;
    }
    pendingCalls.delete(step.metadata?.toolCall?.id);
    const kind = type === "INVOKE_SUBAGENT" ? "subagent" : type === "SCHEDULE" || type === "SCHEDULE_TASK" ? "timer"
      : type === "RUN_COMMAND" ? antigravityBackgroundWait("run_command", step.runCommand ?? {})
        : antigravityBackgroundWait(shortName(step.generic?.name ?? step.toolCall?.name),
          toolArgs(step.generic?.arguments ?? step.generic?.args ?? step.toolCall?.arguments));
    if (kind && ["DONE", "WAITING"].includes(status)) background = true;
    else if (runningStep.has(status)) foreground = true;
  }
  return !foreground && !pendingCalls.size && (finalReply || (backgroundCandidate && background && Date.now() - recentAt >= 1500));
}


export function antigravityUserBody(record) {
  const { content } = record;
  if (typeof content !== "string") return "";
  if (!content.startsWith("<USER_REQUEST>")) return content;
  const envelope = /^<USER_REQUEST>(\r?\n)(?:([\s\S]*)\1)?<\/USER_REQUEST>(?:\r?\n<ADDITIONAL_METADATA>[\s\S]*<\/ADDITIONAL_METADATA>)?(?:\r?\n<USER_SETTINGS_CHANGE>[\s\S]*<\/USER_SETTINGS_CHANGE>)?\s*$/.exec(content);
  if (envelope) return envelope[2] ?? "";
  // Compact exports can end inside the request or its metadata. Keep the input reference visible for repair.
  if (needsFullContent(record)) {
    return content.replace(/^<USER_REQUEST>\r?\n/, "").replace(/\r?\n<\/USER_REQUEST>\r?\n<ADDITIONAL_METADATA>[\s\S]*$/, "");
  }
  return content;
}

function modelFields(label) {
  const suffix = /\s*\((\w+)\)\s*$/.exec(label);
  const level = suffix?.[1].toLowerCase();
  if (level === "thinking" || Object.hasOwn(modelSettingLabels, level)) {
    return { baseModel: label.slice(0, suffix.index), thinkingLevel: level,
      thinkingLabel: level === "thinking" ? "思考" : modelSettingLabels[level] };
  }
  return { baseModel: label, thinkingLevel: null, thinkingLabel: null };
}

export function pocketAntigravityInput(record) {
  if (record?.status !== "DONE" ||
    typeof record.content !== "string" || !Number.isSafeInteger(record.step_index)) return;
  let body = record.content;
  if (record.type === "SYSTEM_MESSAGE" && record.source === "SYSTEM") {
    body = body.replace(fromPlatform, "");
    const ending = "\n</SYSTEM_MESSAGE>";
    if (body === record.content || !body.endsWith(ending)) return;
    body = body.slice(0, -ending.length);
  } else if (record.type === "USER_INPUT" && record.source === "USER_EXPLICIT") {
    body = antigravityUserBody(record);
  } else {
    return;
  }
  const match = body.match(prefix);
  if (!match) return;
  return { reference: match[1], text: body.slice(match[0].length) };
}

function extractConversationId(packet) {
  if (!packet || typeof packet !== "object") return undefined;
  const candidates = [
    packet.conversation_id, packet.conversationId, packet.session_id, packet.sessionId,
    packet.cascade_id, packet.cascadeId,
    packet.init?.conversation_id, packet.init?.conversationId, packet.init?.session_id, packet.init?.sessionId,
    packet.conversation?.id, packet.result?.conversation_id, packet.result?.conversationId,
  ];
  return candidates.find((v) => typeof v === "string" && validSessionId.test(v));
}

function workspaceKey(value) {
  if (typeof value !== "string" || !value) return;
  try {
    const path = normalize(value.startsWith("file:") ? fileURLToPath(value) : value).replace(/[\\/]+$/, "");
    return process.platform === "win32" ? path.toLowerCase() : path;
  } catch { return undefined; }
}

function workspaceKeys(values) {
  return (Array.isArray(values) ? values : [values]).map(value =>
    workspaceKey(value?.workspaceFolderAbsoluteUri ?? value?.workspaceUri ?? value?.uri ?? value)).filter(Boolean);
}

function windowOrder(a, b) {
  return b.connection.registeredAt - a.connection.registeredAt || a.connection.httpPort - b.connection.httpPort;
}

export function antigravityAgentApi(config, modelProfiles, readActivity = () => undefined, rememberReplies = () => {}, readWorkspace = () => undefined, readToolConfig = () => undefined) {
  const sessions = config?.sessions instanceof Set ? config.sessions : new Set(config?.sessions ?? []);
  const hasRegistered = (id) => sessions.has(id);
  const discoverIdeSessions = config?.discoverIdeSessions !== false &&
    Boolean(config?.connectionFile || config?.daemonDirectory);
  const has = (id) => hasRegistered(id) ||
    (discoverIdeSessions && typeof id === "string" && validSessionId.test(id));
  const firstDeliveries = new Map();
  const turnSnapshots = new Map();
  const terminalExecutions = new Map();
  const queueSnapshots = new Map();
  const stepProbeCache = new Map();
  const modelLabelTtlMs = 60_000;
  const modelLabelOfflineTtlMs = 5_000;
  const idleProbeTtlMs = 3000;
  const runningProbeTtlMs = 1000;
  const missingProbeTtlMs = 3000;
  let modelLabelCache;
  let lastViewCount = 0;

  function queuedInputs(id) {
    const cached = queueSnapshots.get(id);
    if (cached && cached.expires > Date.now()) return cached.value;
    const value = endpoint(id).then(connection => readQueuedInputs("http://127.0.0.1:" + connection.httpPort +
      nativeService + "StreamAgentStateUpdates", connection.csrfToken, id, prefix)).catch(() => []);
    queueSnapshots.delete(id);
    queueSnapshots.set(id, { value, expires: Date.now() + 2000 });
    if (queueSnapshots.size > 32) queueSnapshots.delete(queueSnapshots.keys().next().value);
    return value;
  }

  async function registerSession(id) {
    if (!validSessionId.test(id)) return;
    sessions.add(id);
    const configFile = config?.configFile;
    if (!configFile) return;
    updateGatewayConfig(configFile, (raw) => {
      raw.antigravityAgentApi ??= {};
      const list = raw.antigravityAgentApi.sessions ?? [];
      if (list.includes(id)) return false;
      raw.antigravityAgentApi.sessions = [...list, id];
      return true;
    });
  }

  async function executableReady() {
    if (!config?.executable) return false;
    try {
      await access(config.executable, constants.F_OK);
      return true;
    } catch {
      return false;
    }
  }

  async function endpoints() {
    let files = config?.connectionFile ? [config.connectionFile] : [];
    if (!files.length && config?.daemonDirectory) {
      const names = await readdir(config.daemonDirectory).catch(() => []);
      files = names.filter((name) => /^hub_[0-9]+\.json$/.test(name))
        .map((name) => join(config.daemonDirectory, name));
    }
    const available = [];
    for (const file of files) {
      let info;
      try {
        info = JSON.parse((await readFile(file, "utf8")).replace(/^\uFEFF/, ""));
        if (!Number.isInteger(info.httpPort) || info.httpPort < 1 || info.httpPort > 65535 ||
          typeof info.csrfToken !== "string" || !info.csrfToken || typeof info.lsVersion !== "string") continue;
        if (Number.isSafeInteger(info.pid)) process.kill(info.pid, 0);
      } catch { continue; }
      const live = await new Promise((resolve) => {
        const socket = connect({ host: "127.0.0.1", port: info.httpPort });
        function finish(result) { socket.destroy(); resolve(result); }
        socket.once("connect", () => finish(true));
        socket.once("error", () => finish(false));
        socket.setTimeout(160, () => finish(false));
      });
      if (live && !available.some(({ httpPort }) => httpPort === info.httpPort)) {
        const registeredAt = (await stat(file).catch(() => undefined))?.mtimeMs ?? 0;
        available.push({ ...info, registeredAt });
      }
    }
    return available;
  }

  function owner(views, id) {
    const matching = views.filter(({ summaries }) => summaries && Object.hasOwn(summaries, id));
    if (matching.length < 2) return matching[0];
    const running = matching.filter(({ summaries }) => summaries[id]?.status === "CASCADE_RUN_STATUS_RUNNING");
    if (running.length === 1) return running[0];
    const target = workspaceKey(readWorkspace(id));
    const targets = target ? [target] : matching.flatMap(view => workspaceKeys(view.summaries[id]?.workspaces));
    const matchesWorkspace = view => Number(view.workspaces.some(path => targets.includes(path)));
    return matching.sort((a, b) => matchesWorkspace(b) - matchesWorkspace(a) ||
      (Number(b.summaries[id]?.stepCount) || 0) - (Number(a.summaries[id]?.stepCount) || 0) ||
      (Date.parse(b.summaries[id]?.lastModifiedTime) || 0) - (Date.parse(a.summaries[id]?.lastModifiedTime) || 0) ||
      windowOrder(a, b))[0];
  }

  async function endpoint(id) {
    const available = await endpoints();
    if (available.length === 1) return available[0];
    const found = owner(await readSummaries(available), id);
    if (found) return found.connection;
    if (available.length > 1) {
      throw new HttpError(503, "ANTIGRAVITY_BRIDGE_AMBIGUOUS", "请在原 Antigravity IDE 打开目标会话");
    }
    throw new HttpError(503, "ANTIGRAVITY_BRIDGE_OFFLINE", "请在 Antigravity IDE 打开目标会话");
  }

  async function sendViaCli(id, text, reference) {
    if (!(await executableReady())) {
      throw new HttpError(503, "ANTIGRAVITY_BRIDGE_OFFLINE", "Antigravity CLI 与桌面投递入口均不可用");
    }
    const prompt = "[来自手机 AgentPocket · " + reference + "]\n" + text;
    const args = [...(config.cliArgs ?? []), "-p", prompt, "--conversation", id, "--output-format", "stream-json"];
    const child = spawn(config.executable, args, {
      cwd: config.defaultCwd || undefined,
      windowsHide: true,
      stdio: ["ignore", "pipe", "pipe"],
    });
    await new Promise((resolve, reject) => {
      let settled = false;
      let errText = "";
      const done = (fn, val) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        child.stdout.resume();
        child.stderr.resume();
        child.unref();
        fn(val);
      };
      const timer = setTimeout(() => done(resolve, undefined), 2200);
      child.stderr.on("data", (chunk) => { errText += chunk.toString("utf8").slice(0, 400); });
      createInterface({ input: child.stdout }).on("line", (line) => {
        try {
          const parsed = JSON.parse(line);
          if (parsed) done(resolve, undefined);
        } catch { /* wait */ }
      });
      child.once("error", () => done(reject, new HttpError(502, "DELIVERY_UNCERTAIN", "无法启动 Antigravity CLI 投递消息")));
      child.once("exit", (code) => {
        if (code === 0) done(resolve, undefined);
        else done(reject, new HttpError(502, "DELIVERY_UNCERTAIN", errText.trim() || "Antigravity CLI 投递失败"));
      });
    });
    return {};
  }

  async function validate(id, { requireTrajectory = false } = {}) {
    try {
      const connection = await endpoint(id);
      if (requireTrajectory && !(await trajectories(connection))?.[id]) {
        throw new HttpError(404, "SESSION_NOT_FOUND", "Antigravity IDE 中找不到该会话");
      }
      return connection;
    } catch (error) {
      if (error.code === "ANTIGRAVITY_BRIDGE_OFFLINE" && hasRegistered(id) && !config?.connectionFile && await executableReady()) return { mode: "cli" };
      throw error;
    }
  }

  function validateDelivery(id, reference) {
    if (!has(id)) {
      throw new HttpError(409, "SESSION_READ_ONLY", "本机会话暂未登记为 AgentPocket 可投递");
    }
    if (typeof reference !== "string" || !/^P-[0-9A-Z]+$/.test(reference)) {
      throw new HttpError(422, "INVALID_OPERATION_REFERENCE", "投递需要原发信回执编号");
    }
  }

  function nativeRequest(connection, method, data, timeout) {
    return jsonUpstream("http://127.0.0.1:" + connection.httpPort, nativeService + method, {
      data,
      headers: { "Connect-Protocol-Version": "1", "X-Codeium-Csrf-Token": connection.csrfToken },
      timeout,
    });
  }

  async function trajectories(connection, excludeSubtrajectories = true) {
    const view = await nativeRequest(connection, "GetAllCascadeTrajectories", { excludeSubtrajectories }, 1800);
    return view?.trajectorySummaries;
  }

  async function windowWorkspaces(connection) {
    const paths = workspaceKeys(connection.workspaceUris ?? connection.workspace ?? connection.cwd);
    if (paths.length) return paths;
    const response = await nativeRequest(connection, "GetWorkspaceInfos", {}, 1000).catch(() => undefined);
    return workspaceKeys(response?.workspaceInfos);
  }

  function readSummaries(connections, excludeSubtrajectories = true) {
    return Promise.all(connections.map(async connection => {
      const [summaries, workspaces] = await Promise.all([trajectories(connection, excludeSubtrajectories).catch(() => undefined),
        connections.length > 1 ? windowWorkspaces(connection) : []]);
      return { connection, summaries, workspaces };
    }));
  }

  let snapshot;
  function summarySnapshot(maxAge = 800) {
    if (!snapshot || Date.now() - snapshot.checkedAt >= maxAge) {
      const next = { checkedAt: Infinity, value: endpoints().then(readSummaries)
        .catch(() => []).then(views => { lastViewCount = views.length; return views; })
        .finally(() => { next.checkedAt = Date.now(); }) };
      snapshot = next;
    }
    return snapshot.value;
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
    const first = firstDeliveries.get(id);
    if (first?.profile === modelProfile) return first.selection;
    const { connection, profiles, defaultProfile } = await ownedModelCatalogue(id, resident);
    const profile = deliveryModel(profiles, defaultProfile, modelProfile);
    const plannerConfig = profilePlannerConfig(profile);
    if (!plannerConfig) throw new HttpError(422, "MODEL_UNAVAILABLE", "该消息选用的反重力档位已经下线，请选择新档位后重发");
    return { connection, plannerConfig, supportsImages: profile.supportsImages };
  }

  function observedState(id, summary) {
    const hubIdle = summary?.status === "CASCADE_RUN_STATUS_IDLE";
    const hubRunning = summary?.status === "CASCADE_RUN_STATUS_RUNNING";
    if (!hubIdle && !hubRunning) return { status: undefined, idleConfirmed: false };
    const local = readActivity(id);
    const stepCount = Number(summary.stepCount);
    const sameRevision = summary.stepCount != null && local?.step_count != null &&
      Number.isSafeInteger(stepCount) && stepCount >= 0 && Number(local.step_count) === stepCount;
    const localIdle = sameRevision && local.status === "CASCADE_RUN_STATUS_IDLE";
    // An idle foreground on the same trajectory revision can coexist with a running Hub.
    const backgroundActive = localIdle && local.not_fully_idle === 1;
    const foregroundStatus = hubIdle || backgroundActive ? "idle" : "running";
    return { status: foregroundStatus,
      executionPhase: backgroundActive ? "background_waiting" : hubIdle ? "idle" : "foreground_active",
      idleConfirmed: foregroundStatus === "idle",
      backgroundCandidate: hubRunning && local?.not_fully_idle === 1,
      extensions: { foregroundStatus,
        ...(backgroundActive || (hubIdle && localIdle && local.not_fully_idle === 0) ? { backgroundActive } : {}) } };
  }

  async function recentState(id, { includeTurn = false, fresh = false } = {}) {
    if (!has(id)) return {};
    const views = await summarySnapshot(fresh ? 0 : undefined);
    const summary = owner(views, id)?.summaries?.[id];
    const view = observedState(id, summary);
    if (view.status !== "running") return view;
    const execution = await recentExecution(id, false, fresh, views);
    if (execution?.backgroundWaiting && execution.stepCount === Number(summary.stepCount)) {
      return { status: "idle", idleConfirmed: true, extensions: execution.extensions, currentTurnId: null };
    }
    const currentTurnId = includeTurn ? execution?.activeTurnId ?? null : null;
    return includeTurn ? { ...view, currentTurnId } : view;
  }

  async function executionSteps(connection, id, stepOffset, limit) {
    const tail = await nativeRequest(connection, "GetCascadeTrajectorySteps", {
      cascadeId: id, stepOffset, ...(limit === undefined ? {} : { limit }),
      disableRehydration: true, verbosity: "CLIENT_TRAJECTORY_VERBOSITY_PROD_UI",
    }, 1800);
    return Array.isArray(tail?.steps) ? tail.steps : [];
  }

  async function executionTail(connection, id, summary, count) {
    const total = Number(summary?.stepCount);
    if (!Number.isSafeInteger(total) || total < 1) return { steps: [], stepOffset: 0 };
    const stepOffset = Math.max(0, total - count);
    return { steps: await executionSteps(connection, id, stepOffset), stepOffset };
  }

  function stateFromSteps(id, steps, stepOffset) {
    if (!Array.isArray(steps) || !steps.length) return undefined;
    const stepCount = stepOffset + steps.length;
    const lastInputIdx = steps.findLastIndex(step => cascadeField(step?.type) === "USER_INPUT");
    const tail = lastInputIdx >= 0 ? steps.slice(lastInputIdx) : steps;
    const activeStep = tail.findLast(step => runningStep.has(cascadeField(step?.status)));
    const latest = tail.at(-1);
    const latestType = cascadeField(latest?.type);
    const latestStatus = cascadeField(latest?.status);
    const local = readActivity(id);
    const activeTurnId = latestExecution(tail) ?? latestExecution(steps) ?? null;
    if (activeStep) {
      const backgroundCandidate = local?.not_fully_idle === 1;
      if (activeTurnId && foregroundFinished(steps, activeTurnId, true, backgroundCandidate)) {
        return {
          status: "idle",
          executionPhase: backgroundCandidate ? "background_waiting" : "idle",
          idleConfirmed: true,
          stepCount,
          activeTurnId: null,
          currentTurnId: null,
          extensions: { foregroundStatus: "idle", ...(backgroundCandidate ? { backgroundActive: true } : {}) },
        };
      }
      return {
        status: "running",
        executionPhase: "foreground_active",
        idleConfirmed: false,
        stepCount,
        activeTurnId,
        currentTurnId: activeTurnId,
        extensions: { foregroundStatus: "running" },
      };
    }
    const terminalStatuses = new Set(["DONE", "ERROR", "CANCELED", "CANCELLED", "INTERRUPTED", "CLEARED"]);
    if (terminalStatuses.has(latestStatus)) {
      const pendingCalls = new Set();
      for (const step of tail) {
        const type = cascadeField(step?.type);
        if (type === "PLANNER_RESPONSE") {
          for (const call of step.plannerResponse?.toolCalls ?? []) if (call?.id) pendingCalls.add(call.id);
        } else {
          pendingCalls.delete(step?.metadata?.toolCall?.id);
        }
      }
      const recentAt = Date.parse(latest?.metadata?.createdAt ?? latest?.createdAt);
      const freshStep = Number.isFinite(recentAt) && Date.now() - recentAt < 60_000;
      if (freshStep && (latestType === "USER_INPUT" || (latestType === "PLANNER_RESPONSE" && (pendingCalls.size > 0 || latest?.plannerResponse?.toolCalls?.length > 0)))) {
        return {
          status: "running",
          executionPhase: "foreground_active",
          idleConfirmed: false,
          stepCount,
          activeTurnId,
          currentTurnId: activeTurnId,
          extensions: { foregroundStatus: "running" },
        };
      }
      return {
        status: "idle",
        executionPhase: "idle",
        idleConfirmed: true,
        stepCount,
        activeTurnId: null,
        currentTurnId: null,
        extensions: { foregroundStatus: "idle" },
      };
    }
    return undefined;
  }

  function probeTrajectoryState(connection, id, { fresh = false } = {}) {
    const cached = stepProbeCache.get(id);
    if (!fresh && cached && cached.port === connection.httpPort && Date.now() < cached.expires) {
      return cached.value;
    }
    const entry = { port: connection.httpPort, expires: Infinity, settled: undefined };
    entry.value = (async () => {
      try {
        const localCount = Number(readActivity(id)?.step_count);
        const hint = Number.isSafeInteger(localCount) && localCount > 0 ? localCount : 0;
        let stepOffset = hint > 0 ? Math.max(0, hint - 8) : 0;
        let steps = await executionSteps(connection, id, stepOffset);
        if (!steps.length && stepOffset > 0) {
          stepOffset = 0;
          steps = await executionSteps(connection, id, 0);
        }
        const state = stateFromSteps(id, steps, stepOffset);
        entry.settled = state;
        entry.expires = Date.now() + (state?.status === "running" ? runningProbeTtlMs : state ? idleProbeTtlMs : missingProbeTtlMs);
        return state;
      } catch {
        entry.settled = undefined;
        entry.expires = Date.now() + missingProbeTtlMs;
        return undefined;
      }
    })();
    stepProbeCache.delete(id);
    stepProbeCache.set(id, entry);
    if (stepProbeCache.size > 128) stepProbeCache.delete(stepProbeCache.keys().next().value);
    return entry.value;
  }

  async function probeState(id, { includeTurn = false, fresh = false } = {}) {
    if (!has(id)) return undefined;
    const views = await summarySnapshot(fresh ? 0 : undefined);
    if (owner(views, id) || views.length !== 1) return undefined;
    const probed = await probeTrajectoryState(views[0].connection, id, { fresh });
    if (!probed) return undefined;
    const currentTurnId = includeTurn ? probed.activeTurnId ?? null : null;
    return includeTurn ? { ...probed, currentTurnId } : probed;
  }

  function cachedProbeState(id, { includeTurn = false } = {}) {
    if (!has(id) || lastViewCount !== 1) return undefined;
    const cached = stepProbeCache.get(id);
    if (!cached || Date.now() >= cached.expires || !cached.settled) return undefined;
    const probed = cached.settled;
    const currentTurnId = includeTurn ? probed.activeTurnId ?? null : null;
    return includeTurn ? { ...probed, currentTurnId } : probed;
  }
  function executionId(step) {
    const value = step?.metadata?.executionId;
    return typeof value === "string" && validSessionId.test(value) ? value : undefined;
  }
  function latestExecution(steps) {
    return executionId(steps.findLast(step => executionId(step)));
  }
  async function confirmTerminal(connection, id, summary, steps, expected, stepOffset, lastReplyIndex) {
    if (!expected || latestExecution(steps) !== expected) return;
    const latestInput = steps.findLast(step => cascadeField(step.type) === "USER_INPUT");
    if (latestInput && executionId(latestInput) !== expected) return;
    if (stepOffset + steps.length !== Number(summary?.stepCount)) return;
    const lastStep = steps.at(-1);
    // An idle CASCADE can contain only the admitted USER_INPUT while the executor starts.
    // Setup errors may have no executionId and immediately follow that input.
    const error = cascadeField(lastStep?.type) === "ERROR_MESSAGE" && cascadeField(lastStep.status) === "DONE";
    const terminalReply = foregroundFinished(steps, expected, true);
    const replyText = step => {
      if (executionId(step) !== expected || cascadeField(step.type) !== "PLANNER_RESPONSE" ||
          cascadeField(step.status) !== "DONE" || step.plannerResponse?.toolCalls?.length) return;
      const text = step.plannerResponse?.modifiedResponse || step.plannerResponse?.response;
      if (typeof text === "string" && text.trim()) return text;
    };
    const inTurn = steps.slice(latestInput ? steps.indexOf(latestInput) + 1 : 0);
    let reply = inTurn.findLast(step => executionId(step) === expected && cascadeField(step.type) === "PLANNER_RESPONSE");
    if (!error && !reply && !latestInput && Number.isSafeInteger(lastReplyIndex) && lastReplyIndex < stepOffset) {
      [reply] = await executionSteps(connection, id, lastReplyIndex, 1);
    }
    const result = reply && replyText(reply);
    if (!error && !result) return;
    const finished = snapshot => observedState(id, snapshot).idleConfirmed ||
      (snapshot?.status === "CASCADE_RUN_STATUS_RUNNING" && terminalReply);
    if (!finished(summary)) return;
    const confirmed = (await trajectories(connection))?.[id];
    if (confirmed?.stepCount == null || Number(confirmed.stepCount) !== Number(summary.stepCount) ||
      !finished(confirmed)) return;
    const outcome = error ? "error" : "completed";
    const key = id + ":" + expected;
    const fact = { turnId: expected, outcome, lastStepIndex: stepOffset + steps.length - 1, result: error ? lastStep.errorMessage?.error?.userErrorMessage : result?.slice(0, 12000) };
    terminalExecutions.delete(key);
    terminalExecutions.set(key, fact);
    if (terminalExecutions.size > 256) terminalExecutions.delete(terminalExecutions.keys().next().value);
    return fact;
  }
  function plannerMessages({ steps, stepOffset }, turnId, terminal = false) {
    return steps.flatMap((step, index) => {
      const { plannerResponse, metadata, status } = step;
      if (executionId(step) !== turnId || step.type !== "CORTEX_STEP_TYPE_PLANNER_RESPONSE" ||
          !(terminal ? status === "CORTEX_STEP_STATUS_DONE"
            : ["CORTEX_STEP_STATUS_GENERATING", "CORTEX_STEP_STATUS_RUNNING", "CORTEX_STEP_STATUS_DONE"].includes(status))) return [];
      const text = plannerResponse?.modifiedResponse || plannerResponse?.response;
      if (typeof text !== "string" || !text.trim()) return [];
      const done = status === "CORTEX_STEP_STATUS_DONE";
      return [message("ag-" + (stepOffset + index), "assistant", text, iso(metadata.createdAt),
        done ? "final" : "streaming", plannerMeta(plannerResponse.toolCalls?.length, done))];
    });
  }

  async function currentExecution(connection, id, supplied, includeMessages = true, previous) {
    const summaries = supplied ?? await trajectories(connection);
    const summary = summaries && Object.hasOwn(summaries, id) ? summaries[id] : null;
    const observed = observedState(id, summary);
    if (observed.status !== "running") return null;
    const stepCount = Number(summary.stepCount);
    const count = observed.backgroundCandidate ? 16 : 8;
    const hint = previous?.summaryStepCount === stepCount && previous.observedStepCount > stepCount
      ? previous.observedStepCount : stepCount;
    let tail = await executionTail(connection, id, { stepCount: hint }, count);
    if (!tail.steps.length && hint !== stepCount) tail = await executionTail(connection, id, summary, count);
    const { steps, stepOffset } = tail;
    const observedStepCount = stepOffset + steps.length;
    const activeTurnId = latestExecution(steps);
    if (!activeTurnId) return null;
    if (foregroundFinished(steps, activeTurnId, observedStepCount === stepCount, observed.backgroundCandidate)) {
      return { activeTurnId: null, backgroundWaiting: true, stepCount, messages: [],
        extensions: { foregroundStatus: "idle", ...(observed.backgroundCandidate ? { backgroundActive: true } : {}) } };
    }
    const messages = includeMessages ? plannerMessages(tail, activeTurnId) : [];
    return { activeTurnId, summaryStepCount: stepCount, observedStepCount,
      replySteps: messages.map(message => Number(message.id.slice(3))),
      // The steps can already be final while an earlier inventory still says the turn is running.
      messages: observedStepCount === stepCount ? messages : messages.filter(message => message.status !== "final") };
  }

  async function activeTurn(id) {
    if (!has(id)) return null;
    try { return (await currentExecution(await endpoint(id), id))?.activeTurnId ?? null; }
    catch { return null; }
  }

  const ownedObservationGraceMs = 1500;
  const terminalTextBudgetMs = 200;
  const terminalReplayMs = 60_000;
  const terminalRetryMs = 5000;
  const trackedReplyLimit = 128;

  async function terminalSnapshot(connection, id, summary, previous) {
    const tail = await executionTail(connection, id, summary, 8);
    const terminal = await confirmTerminal(connection, id, summary, tail.steps, previous.activeTurnId, tail.stepOffset, previous.replySteps?.at(-1));
    if (!terminal) return;
    const earlier = [];
    const offsets = (previous.replySteps ?? []).filter(step => step < tail.stepOffset);
    for (let index = 0; index < offsets.length; index += 8) {
      if (Date.now() >= previous.terminalDeadline) return;
      const group = await Promise.all(offsets.slice(index, index + 8).map(async stepOffset => {
        const rows = await executionSteps(connection, id, stepOffset, 1);
        return plannerMessages({ steps: rows.slice(0, 1), stepOffset }, terminal.turnId, true);
      }));
      earlier.push(...group.flat());
    }
    return { terminalTurnId: terminal.turnId, terminalMessages: [...earlier, ...plannerMessages(tail, terminal.turnId, true)],
      terminalMessageExpires: Date.now() + terminalReplayMs };
  }

  function expireObservation(pending, confirmedAbsent = false) {
    if (!pending.status || confirmedAbsent || Date.now() - pending.observedAt >= ownedObservationGraceMs) {
      Object.assign(pending, { unobserved: true, status: undefined, last: null, extensions: undefined,
        idleConfirmed: false, terminalTurnId: undefined, terminalMessages: undefined });
    }
    return null;
  }

  function recentExecution(id, streaming = false, fresh = false, inventory) {
    if (!has(id)) return null;
    let cached = turnSnapshots.get(id);
    const delay = !streaming ? 800 : cached?.last?.activeTurnId ? 175 : 250;
    if (!cached || (fresh && Number.isFinite(cached.checkedAt)) || Date.now() - cached.checkedAt >= delay) {
      const pending = { checkedAt: Infinity, last: cached?.last, closing: cached?.closing, status: cached?.status,
        idleConfirmed: cached?.idleConfirmed, extensions: cached?.extensions, terminalTurnId: cached?.terminalTurnId,
        terminalMessages: cached?.terminalMessageExpires > Date.now() ? cached.terminalMessages : undefined,
        terminalMessageExpires: cached?.terminalMessageExpires,
        unobserved: cached?.unobserved, ownerPort: cached?.ownerPort, observedAt: cached?.observedAt,
        // Keep native step reads responsive while discovery uses the shared inventory cadence.
        value: (inventory ? Promise.resolve(inventory) : summarySnapshot(fresh ? 0 : undefined)).then(async (views) => {
          const view = owner(views, id);
          let summary = view?.summaries?.[id];
          let observed = observedState(id, summary);
          if (turnSnapshots.get(id) !== pending) return null;
          if (!observed.status) {
            const former = views.find(({ connection }) => connection.httpPort === pending.ownerPort);
            return expireObservation(pending, Boolean(former?.summaries && !Object.hasOwn(former.summaries, id)));
          }
          let execution;
          if (observed.status === "running") {
            try {
              const previous = pending.ownerPort === view.connection.httpPort ? pending.last : undefined;
              execution = await currentExecution(view.connection, id, view.summaries, true, previous);
            } catch (error) {
              if (!streaming || !pending.last?.activeTurnId || turnSnapshots.get(id) !== pending) throw error;
              // When the summary predates a slow final write, check the native state before expiring the live turn.
              const recovered = owner(await summarySnapshot(0), id);
              if (recovered?.connection.httpPort !== view.connection.httpPort) throw error;
              summary = recovered.summaries?.[id];
              observed = observedState(id, summary);
              if (!observed.idleConfirmed) throw error;
            }
          }
          if (turnSnapshots.get(id) !== pending) return null;
          if (observed.idleConfirmed || execution?.backgroundWaiting) {
            const previous = pending.last?.activeTurnId
              ? { ...pending.last, terminalDeadline: Date.now() + terminalRetryMs } : pending.closing;
            const closing = previous?.terminalDeadline > Date.now() ? previous : undefined;
            const readCompletion = closing && terminalSnapshot(view.connection, id, summary, closing).catch(() => undefined);
            const completion = readCompletion && await Promise.race([readCompletion, sleep(terminalTextBudgetMs, null, { ref: false })]);
            if (turnSnapshots.get(id) !== pending) return null;
            Object.assign(pending, { status: "idle", idleConfirmed: true,
              extensions: execution?.extensions ?? observed.extensions,
              last: execution, closing, unobserved: false, ownerPort: view.connection.httpPort,
              observedAt: Date.now() });
            const confirmed = completion === null ? await readCompletion : completion;
            if (confirmed && turnSnapshots.get(id) === pending) {
              rememberReplies(id, confirmed.terminalMessages);
              Object.assign(pending, confirmed, { closing: undefined });
            }
            return execution;
          }
          if (execution?.activeTurnId) {
            const earlier = pending.last?.activeTurnId === execution.activeTurnId ? pending.last.replySteps ?? [] : [];
            execution.replySteps = [...new Set([...earlier, ...execution.replySteps])].slice(-trackedReplyLimit);
            const reported = new Set(pending.last?.activeTurnId === execution.activeTurnId ? pending.last.finalReplyIds : []);
            const finalReplies = execution.messages.filter(message => message.status === "final" && !reported.has(message.id));
            rememberReplies(id, finalReplies);
            execution.finalReplyIds = [...reported, ...finalReplies.map(message => message.id)].slice(-trackedReplyLimit);
          }
          Object.assign(pending, { status: observed.status,
            idleConfirmed: observed.idleConfirmed, last: execution, closing: undefined,
            extensions: observed.extensions,
            terminalTurnId: undefined, terminalMessages: undefined, unobserved: false, ownerPort: view.connection.httpPort, observedAt: Date.now() });
          return execution;
        }).catch(() => expireObservation(pending)).finally(() => { pending.checkedAt = Date.now(); }) };
      turnSnapshots.delete(id);
      turnSnapshots.set(id, pending);
      if (turnSnapshots.size > 128) turnSnapshots.delete(turnSnapshots.keys().next().value);
      cached = pending;
    }
    return cached.value;
  }

  async function pollExecution(id, started) {
    if (started) {
      turnSnapshots.delete(id);
      stepProbeCache.delete(id);
      snapshot = undefined;
    }
    const refresh = recentExecution(id, true);
    // Give the active turn's terminal update a chance to reach this frame.
    const pending = turnSnapshots.get(id);
    if (pending?.last?.activeTurnId && pending.checkedAt === Infinity) {
      await Promise.race([refresh, sleep(25, undefined, { ref: false })]);
    }
    const cached = turnSnapshots.get(id);
    return { status: cached?.status, turnId: cached?.last?.activeTurnId,
      terminalTurnId: cached?.terminalTurnId,
      terminalMessages: cached?.terminalMessageExpires > Date.now() ? cached.terminalMessages : undefined,
      idleConfirmed: !started && cached?.idleConfirmed === true,
      extensions: cached?.extensions, unobserved: cached?.unobserved === true };
  }

  function watch(id) {
    if (!has(id)) return;
    return {
      snapshot() {
        const recent = turnSnapshots.get(id)?.last;
        return { activeTurnId: recent?.activeTurnId, messages: recent?.messages ?? [], tools: [] };
      },
      close() {},
    };
  }

  function prepareImages(items, connection) {
    const version = /^(\d+)\.(\d+)/.exec(connection?.lsVersion ?? "");
    if (!version || Number(version[1]) < 2 || Number(version[1]) === 2 && Number(version[2]) < 34) return;
    return nativeImages(items, async (item, file) => ({ mimeType: item.mediaType,
      inlineData: (await file.readFile()).toString("base64"), displayName: item.name }));
  }

  function mergePlannerConfig(plannerConfig) {
    const toolConfig = readToolConfig?.();
    if (!plannerConfig && !toolConfig) return undefined;
    return { ...(plannerConfig ?? {}), ...(toolConfig ? { toolConfig } : {}) };
  }

  async function sendNative(connection, id, text, reference, deliveryStrategy, plannerConfig, media) {
    const mergedPlanner = mergePlannerConfig(plannerConfig);
    const response = await nativeRequest(connection, "SendUserCascadeMessage", {
      cascadeId: id,
      items: [{ text: "[来自手机 AgentPocket · " + reference + "]\n" + text }],
      messageOrigin: "AGENT_MESSAGE_ORIGIN_IDE",
      deliveryStrategy,
      ...(media?.length ? { media } : {}),
      ...(mergedPlanner ? { cascadeConfig: { plannerConfig: mergedPlanner } } : {}),
    }, 6000).catch(() => {
      throw new HttpError(502, "DELIVERY_UNCERTAIN", "投递回执待核对，请继续查看原会话");
    });
    if (!response || typeof response !== "object" || Array.isArray(response)) {
      throw new HttpError(502, "DELIVERY_UNCERTAIN", "投递回执待核对，请继续查看原会话");
    }
    stepProbeCache.delete(id);
    snapshot = undefined;
    return {};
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
      const anchor = { ownerRevision, nativeId: id, startStepIndex: stepCount ?? 0 };
      checkpoint(anchor);
      try {
        const execPlanner = mergePlannerConfig(profilePlanner);
        const execCascadeConfig = execPlanner ? { plannerConfig: execPlanner } : {};
        const response = await nativeRequest(connection, "SendUserCascadeMessage", { cascadeId: id,
          items: [{ item }, ...(text ? [{ text }] : [])], messageOrigin: "AGENT_MESSAGE_ORIGIN_IDE",
          deliveryStrategy: nextInvocation, cascadeConfig: execCascadeConfig }, 6000);
        if (!response || typeof response !== "object" || Array.isArray(response)) throw new Error("Invalid slash response");
        return { ...anchor, receiptState: "accepted" };
      } catch (error) {
        if (error.code === "UPSTREAM_REJECTED") throw new HttpError(422, "ANTIGRAVITY_COMMAND_REJECTED", "原 IDE 拒绝了命令");
        return { ...anchor, receiptState: "uncertain", error: "ANTIGRAVITY_COMMAND_UNCERTAIN" };
      } finally { stepProbeCache.delete(id); snapshot = undefined; }
    });
  }

  async function queueStrategy(connection, id) {
    const summaries = await trajectories(connection);
    const observed = observedState(id, summaries?.[id]);
    if (observed.idleConfirmed) return nextInvocation;
    if (observed.status === "running" && (await currentExecution(connection, id, summaries))?.backgroundWaiting) {
      return nextInvocation;
    }
    return whenIdle;
  }

  async function send(id, text, reference, selected, media) {
    validateDelivery(id, reference);
    if (selected?.mode === "cli") return sendViaCli(id, text, reference);
    let connection;
    try {
      connection = selected?.connection ?? await endpoint(id);
    } catch (error) {
      if (error.code === "ANTIGRAVITY_BRIDGE_OFFLINE" && hasRegistered(id) && !config?.connectionFile && await executableReady()) {
        return sendViaCli(id, text, reference);
      }
      throw error;
    }

    const strategy = selected?.gatewayQueued ? nextInvocation : await queueStrategy(connection, id).catch(() => whenIdle);
    await sendNative(connection, id, text, reference, strategy, selected?.plannerConfig, media);
    firstDeliveries.delete(id);
    return { queueDisposition: "accepted", nativeAccepted: true };
  }

  async function prepareIdle(id, profile) {
    const selection = profile ? await prepareProfileDelivery(id, profile) : { connection: await endpoint(id) };
    const summaries = await trajectories(selection.connection).catch(() => undefined);
    const hasSummary = Boolean(summaries && Object.hasOwn(summaries, id));
    let view = observedState(id, hasSummary ? summaries[id] : undefined);
    if (!hasSummary && !view.status) {
      const probed = await probeTrajectoryState(selection.connection, id, { fresh: true });
      if (probed) view = probed;
    }
    if (view.status === "running") {
      if (hasSummary && (await currentExecution(selection.connection, id, summaries))?.backgroundWaiting) return selection;
      throw new HttpError(409, "TURN_CHANGED", "原会话已开始新一轮，请刷新后选择发送方式");
    }
    if (!view.idleConfirmed) {
      throw new HttpError(409, "ANTIGRAVITY_IDLE_UNCONFIRMED", "暂时无法确认原反重力会话空闲");
    }
    return selection;
  }

  async function startIdle(id, text, reference, selection, media) {
    validateDelivery(id, reference);
    // WHEN_IDLE can wait for a child even after the parent has finished its reply.
    await sendNative(selection.connection, id, text, reference, nextInvocation, selection.plannerConfig, media);
    return { deferred: true, idleAdmissionConfirmed: true };
  }

  async function prepareSteer(id) {
    return { connection: await endpoint(id) };
  }

  async function steer(id, expectedTurnId, text, reference, selection, media) {
    validateDelivery(id, reference);
    const connection = selection?.connection ?? await endpoint(id);
    const summaries = await trajectories(connection);
    const hasSummary = Boolean(summaries && Object.hasOwn(summaries, id));
    let view = observedState(id, hasSummary ? summaries[id] : undefined);
    let execution = view.status === "running" ? await currentExecution(connection, id, summaries) : null;
    if (!hasSummary && !view.status) {
      const probed = await probeTrajectoryState(connection, id, { fresh: true });
      if (probed) {
        view = probed;
        execution = probed.status === "running" ? { activeTurnId: probed.activeTurnId } : null;
      }
    }
    if (view.idleConfirmed || execution?.backgroundWaiting) {
      return startIdle(id, text, reference, { ...selection, connection }, media);
    }
    if (!execution?.activeTurnId || execution.activeTurnId !== expectedTurnId) {
      throw new HttpError(409, "TURN_CHANGED", "原轮已变化，请刷新后选择发送方式");
    }
    await sendNative(connection, id, text, reference, nextInvocation, undefined, media);
    return { applied: true, turnId: execution.activeTurnId };
  }

  async function interrupt(id, expectedTurnId) {
    if (!has(id)) return;
    const unconfirmed = () => new HttpError(502, "INTERRUPT_UNCONFIRMED", "Antigravity 中断回执待核对");
    const connection = await endpoint(id).catch(() => { throw unconfirmed(); });
    const summaries = await trajectories(connection).catch(() => { throw unconfirmed(); });
    const hasSummary = Boolean(summaries && Object.hasOwn(summaries, id));
    let active = hasSummary ? await currentExecution(connection, id, summaries).catch(() => { throw unconfirmed(); }) : null;
    if (!hasSummary) {
      const probed = await probeTrajectoryState(connection, id, { fresh: true });
      if (probed?.status === "running") active = { activeTurnId: probed.activeTurnId };
    }
    const actualTurn = active?.activeTurnId ?? null;
    if ((actualTurn || expectedTurnId) && actualTurn !== expectedTurnId) {
      throw new HttpError(409, "TURN_CHANGED", "原轮已变化，请刷新后选择中断轮次");
    }
    if (!validSessionId.test(actualTurn ?? "")) return;
    // The native request targets the invocation of this cascade, without a turn precondition.
    const response = await nativeRequest(connection, "CancelCascadeInvocation", {
      cascadeId: id,
      killBackgroundTasks: false,
    }, 6000).catch(() => undefined);
    if (!response || typeof response !== "object" || Array.isArray(response)) {
      throw unconfirmed();
    }
    turnSnapshots.delete(id);
    stepProbeCache.delete(id);
    snapshot = undefined;
    return { stopped: true, effective: "native_interrupt", interruptedTurnId: actualTurn, clearedQueueCount: 0 };
  }

  async function createInIde(connection, { cwd, model, onCreated }) {
    const models = await nativeRequest(connection, "GetCascadeModelConfigData", {}, 3500);
    const profiles = models?.clientModelConfigs ?? [];
    rememberModelLabels(profiles);
    const profile = deliveryModel(profiles, models?.defaultOverrideModelConfig, model ?? nativeDefaultProfile);
    const plannerConfig = profilePlannerConfig(profile);
    if (!plannerConfig) {
      throw new HttpError(422, "ANTIGRAVITY_MODEL_UNAVAILABLE", "该 IDE 没有可用的所选模型，请从模型列表明确选择");
    }
    const requestedId = randomUUID();
    const started = await nativeRequest(connection, "StartCascade", {
      cascadeId: requestedId,
      ...(plannerConfig.planModel ? { requestedModel: plannerConfig.planModel } : {}),
      source: "CORTEX_TRAJECTORY_SOURCE_CASCADE_CLIENT",
      trajectoryType: "CORTEX_TRAJECTORY_TYPE_CASCADE",
      ...(cwd ? { workspaceUris: [pathToFileURL(cwd).href] } : {}),
    }, 6000);
    const id = started?.cascadeId;
    if (typeof id !== "string" || !validSessionId.test(id)) {
      throw new HttpError(502, "AGY_CREATE_FAILED", "Antigravity IDE 未返回有效会话编号");
    }
    firstDeliveries.set(id, { profile: model ?? nativeDefaultProfile, lastModifiedTime: new Date().toISOString(),
      selection: { connection, plannerConfig, supportsImages: profile.supportsImages } });
    await registerSession(id);
    if (model && modelProfiles) modelProfiles.save(id, model, modelProfiles.read(id).revision);
    snapshot = undefined;
    onCreated?.(id);
    return { id };
  }

  async function create({ cwd, initialMessage, model, effort, mode, onCreated }) {
    if (config?.connectionFile) {
      return createInIde(await endpoint(), { cwd, model, onCreated });
    }
    if (config?.createIdeVersion) {
      const available = await endpoints();
      const candidates = available.filter(({ lsVersion }) => lsVersion === config.createIdeVersion);
      if (!candidates.length && available.length === 1) {
        const [fallback] = available;
        console.warn("Antigravity create IDE version fallback " + JSON.stringify({
          configured: config.createIdeVersion.slice(0, 80), detected: fallback.lsVersion.slice(0, 80),
        }));
        return createInIde(fallback, { cwd, model, onCreated });
      }
      if (!candidates.length) {
        throw new HttpError(503, "ANTIGRAVITY_CREATE_IDE_UNAVAILABLE", "请确认用于新建会话的 Antigravity IDE 实例");
      }
      if (candidates.length === 1) return createInIde(candidates[0], { cwd, model, onCreated });
      const target = workspaceKey(cwd);
      const views = await readSummaries(candidates);
      const latest = view => Object.values(view.summaries ?? {}).reduce((time, row) =>
        Math.max(time, Date.parse(row?.lastModifiedTime) || 0), view.connection.registeredAt);
      const ranked = views.map(view => ({ ...view, matches: Number(view.workspaces.includes(target)), latest: latest(view) }));
      ranked.sort((a, b) => b.matches - a.matches || b.latest - a.latest || windowOrder(a, b));
      return createInIde(ranked[0].connection, { cwd, model, onCreated });
    }
    if (!(await executableReady())) {
      throw new HttpError(503, "ANTIGRAVITY_CLI_UNAVAILABLE", "本机未配置可用的 Antigravity CLI (agy.exe)");
    }
    const args = [...(config.cliArgs ?? []), "-p", initialMessage, "--output-format", "stream-json"];
    if (model) args.push("--model", model);
    if (effort) args.push("--effort", effort);
    if (mode) args.push("--mode", mode);

    const child = spawn(config.executable, args, {
      cwd: cwd || undefined,
      windowsHide: true,
      stdio: ["ignore", "pipe", "pipe"],
    });

    const id = await new Promise((resolve, reject) => {
      let settled = false;
      const finish = (fn, value) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        child.stdout.resume();
        child.stderr.resume();
        child.unref();
        fn(value);
      };
      const timer = setTimeout(() => {
        child.kill();
        finish(reject, new HttpError(504, "AGY_CREATE_UNCERTAIN", "Antigravity 新建会话编号等待超时，结果待核对"));
      }, 14000);

      child.stderr.resume();

      const rl = createInterface({ input: child.stdout });
      rl.on("line", (line) => {
        let parsed;
        try { parsed = JSON.parse(line); } catch { return; }
        const found = extractConversationId(parsed);
        if (found) {
          rl.close();
          finish(resolve, found);
        }
      });

      child.once("error", () => finish(reject, new HttpError(502, "AGY_CREATE_FAILED", "启动 Antigravity CLI 失败")));
      child.once("close", () => {
        finish(reject, new HttpError(502, "AGY_CREATE_UNCERTAIN", "Antigravity 未返回可核验的会话编号，结果待核对"));
      });
    });

    await registerSession(id);
    return { id };
  }

  function taggedInput(body, operationId) {
    if (typeof body !== "string") return;
    const message = body.match(prefix);
    if (message) return { reference: message[1], text: body.slice(message[0].length) };
    const desktop = operationId.startsWith("pocket-desktop-") &&
      /【AgentPocket 协作 (P-[0-9A-Z]+)】\r?\n([\s\S]*?)\r?\n【协作正文结束】(?:\r?\n|$)/.exec(body);
    if (desktop) return { reference: desktop[1], text: desktop[2] };
  }

  async function transcriptInput(operationId, reference, file, fullContent, observationOffset) {
    const handle = await open(file, "r");
    try {
      // A bounded tail contains recently consumed directives and their native steps.
      const size = (await handle.stat()).size;
      const lower = Math.max(0, size - 256 * 1024);
      const start = Number.isSafeInteger(observationOffset) && observationOffset >= 0 && observationOffset <= size
        ? Math.max(Math.min(observationOffset, lower), size - 4 * 1024 * 1024) : lower;
      const data = Buffer.alloc(size - start);
      const { bytesRead } = await handle.read(data, 0, data.length, start);
      const lines = data.subarray(0, bytesRead).toString("utf8").split("\n");
      if (start) {
        const prior = Buffer.alloc(1);
        await handle.read(prior, 0, 1, start - 1);
        if (prior[0] !== 10) lines.shift();
      }
      for (const line of lines.reverse()) {
        let row;
        try { row = JSON.parse(line); } catch { continue; }
        if (!Number.isSafeInteger(row.step_index)) continue;
        const parse = value => pocketAntigravityInput(value) ??
          (value.type === "SYSTEM_MESSAGE" && ["SYSTEM", "SYSTEM_SDK"].includes(value.source) &&
            value.status === "DONE" && operationId.startsWith("pocket-desktop-") ? taggedInput(value.content, operationId) : undefined);
        let input = parse(row);
        if (input?.reference !== reference) continue;
        if (needsFullContent(row)) {
          const content = await fullContent?.(row);
          if (content === undefined) continue;
          input = parse({ ...row, content });
          if (input?.reference !== reference) continue;
        }
        return { index: row.step_index, text: input.text };
      }
    } finally {
      await handle.close();
    }
  }

  async function hubObservation(id, operationId, reference, input, factContext) {
    const connection = await endpoint(id);
    const summary = (await trajectories(connection))?.[id];
    const { steps, stepOffset } = await executionTail(connection, id, summary, 32);
    const match = step => {
      if (cascadeField(step?.type) !== "USER_INPUT" || cascadeField(step.status) !== "DONE") return;
      const candidate = taggedInput(step.userInput?.userResponse, operationId);
      if (candidate?.reference === reference && (!input || candidate.text === input.text)) return candidate;
    };
    let nativeInput;
    if (input && input.index < stepOffset && !factContext.turnId) {
      const [step] = await executionSteps(connection, id, input.index, 1);
      if (match(step)) nativeInput = step;
    } else {
      const index = input ? input.index - stepOffset : steps.findLastIndex(step => match(step));
      const candidate = match(steps[index]);
      if (candidate) {
        nativeInput = steps[index];
        input ??= { index: index + stepOffset, text: candidate.text };
      }
    }
    const inputId = input && "agy-step:" + input.index;
    const turnId = executionId(nativeInput) ?? (inputId && factContext.inputId === inputId ? factContext.turnId : undefined);
    if (!input) return;
    const cached = turnId && terminalExecutions.get(id + ":" + turnId);
    const terminal = turnId && (cached && cached.lastStepIndex > input.index ? cached :
      await confirmTerminal(connection, id, summary, steps, turnId, stepOffset).catch(() => undefined));
    const reply = terminal && steps.findLast(step => executionId(step) === turnId && cascadeField(step.type) === "PLANNER_RESPONSE" &&
      cascadeField(step.status) === "DONE" && !step.plannerResponse?.toolCalls?.length)?.plannerResponse;
    const result = terminal?.outcome === "error" ? terminal.result : (terminal?.result ?? reply?.modifiedResponse ?? reply?.response);
    return { input, turnId, terminal, result };
  }

  async function observe(id, operationId, reference, file, fullContent, observationOffset, factContext = {}) {
    if (!has(id) || !reference) return;
    const input = file && await transcriptInput(operationId, reference, file, fullContent, observationOffset);
    const observed = await hubObservation(id, operationId, reference, input, factContext)
      .catch(error => { if (!input) throw error; });
    const matched = observed?.input ?? input;
    if (!matched) return;
    const inputId = "agy-step:" + matched.index;
    return {
      operationId, sessionId: "antigravity:" + id, state: observed?.terminal ? "completed" : "applied",
      nativeRef: inputId, inputId, observedText: matched.text,
      ...(observed?.turnId ? { turnId: observed.turnId } : {}),
      ...(observed?.terminal ? { turnOutcome: observed.terminal.outcome } : {}),
      ...(observed?.terminal?.outcome === "error" ? { reasonCode: "NATIVE_TURN_FAILED" } : {}),
      ...(observed?.result ? { result: observed.result } : {}),
    };
  }
  const pendingInteractions = questionPort({ config, sessions, has, owner, executionTail, nativeRequest,
    views: () => endpoints().then(connections => readSummaries(connections, false)) });
  async function pinnedIds(stored) {
    const views = await summarySnapshot();
    const ids = new Set(stored);
    for (const { summaries } of views) for (const [id, summary] of Object.entries(summaries ?? {})) {
      if (summary?.annotations?.pinned === true) ids.add(id);
    }
    for (const id of ids) {
      const live = owner(views, id)?.summaries[id];
      if (live && (live.annotations?.pinned !== true || live.annotations.archived === true)) ids.delete(id);
    }
    return ids;
  }
  return { pinnedIds, pendingInteractions, has, hasRegistered, validate, send, discoverSlashCommands, queuedInputs, activeTurn, recentState, probeState, cachedProbeState, modelLabels, watch, pollExecution, readModelSettings, writeModelSettings, prepareProfileDelivery,
    registeredIds: () => [...sessions],
    sessionInfo: async id => firstDeliveries.has(id) ? { lastModifiedTime: firstDeliveries.get(id).lastModifiedTime } : owner(await summarySnapshot(), id)?.summaries[id],
    deliveryProfile: (id, { firstMessage } = {}) => modelProfiles?.read(id).profile ?? (firstMessage ? nativeDefaultProfile : undefined), prepareIdle, startIdle, prepareSteer, steer, interrupt, prepareImages, observe, create, registerSession };
}
