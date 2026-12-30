import { spawn } from "node:child_process";
import { randomUUID } from "node:crypto";
import { createInterface } from "node:readline";
import { pathToFileURL } from "node:url";
import { HttpError } from "../../shared/common.mjs";
import { nativeImages } from "../native-images.mjs";
import { nextInvocation, validSessionId, windowOrder, workspaceKey } from "./native-connection.mjs";
import { nativeDefaultProfile } from "./native-models-and-commands.mjs";

const whenIdle = "MESSAGE_DELIVERY_STRATEGY_WHEN_IDLE";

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

export function createNativeDelivery(config, connection, execution, models, modelProfiles) {
  const { endpoint, endpoints, executableReady, has, hasRegistered, invalidateSummary, nativeRequest,
    readSummaries, registerSession, trajectories } = connection;
  const { currentExecution, invalidateStepProbe, invalidateTurn, observedState, probeTrajectoryState } = execution;
  const { clearFirstDelivery, deliveryModel, mergePlannerConfig, prepareProfileDelivery, profilePlannerConfig,
    rememberFirstDelivery, rememberModelLabels } = models;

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

  function validateDelivery(id, reference) {
    if (!has(id)) {
      throw Object.assign(new HttpError(409, "SESSION_READ_ONLY", "本机会话暂未登记为 AgentPocket 可投递"), { deliveryRejected: true });
    }
    if (typeof reference !== "string" || !/^P-[0-9A-Z]+$/.test(reference)) {
      throw Object.assign(new HttpError(422, "INVALID_OPERATION_REFERENCE", "投递需要原发信回执编号"), { deliveryRejected: true });
    }
  }

  function prepareImages(items, connection) {
    const version = /^(\d+)\.(\d+)/.exec(connection?.lsVersion ?? "");
    if (!version || Number(version[1]) < 2 || Number(version[1]) === 2 && Number(version[2]) < 34) return;
    return nativeImages(items, async (item, file) => ({ mimeType: item.mediaType,
      inlineData: (await file.readFile()).toString("base64"), displayName: item.name }));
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
    invalidateStepProbe(id);
    invalidateSummary();
    return {};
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
    clearFirstDelivery(id);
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
      throw Object.assign(new HttpError(409, "TURN_CHANGED", "原会话已开始新一轮，请刷新后选择发送方式"), { deliveryRejected: true });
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
    clearFirstDelivery(id);
    return { deferred: true, idleAdmissionConfirmed: true };
  }

  async function prepareSteer(id, _expectedTurnId, profile) {
    if (profile) return prepareProfileDelivery(id, profile);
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
    const strictPin = Boolean(selection?.strictTurnPin) && typeof expectedTurnId === "string" && expectedTurnId.length > 0;
    if (view.idleConfirmed || execution?.backgroundWaiting) {
      if (strictPin) {
        throw Object.assign(new HttpError(409, "TURN_IDLE", "原轮已结束，当前会话空闲"), { deliveryRejected: true });
      }
      return startIdle(id, text, reference, { ...selection, connection }, media);
    }
    if (!execution?.activeTurnId || execution.activeTurnId !== expectedTurnId) {
      throw Object.assign(new HttpError(409, "TURN_CHANGED", "原轮已变化，请刷新后选择发送方式"), { deliveryRejected: true });
    }
    await sendNative(connection, id, text, reference, nextInvocation, selection?.plannerConfig, media);
    clearFirstDelivery(id);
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
    invalidateTurn(id);
    invalidateSummary();
    return { stopped: true, effective: "native_interrupt", interruptedTurnId: actualTurn, clearedQueueCount: 0 };
  }

  function preSideEffectError(error) {
    if (error instanceof HttpError) return Object.assign(error, { preSideEffect: true });
    return error;
  }

  async function createInIde(connection, { cwd, model, onCreated }) {
    let models;
    try {
      models = await nativeRequest(connection, "GetCascadeModelConfigData", {}, 3500);
    } catch (error) {
      throw preSideEffectError(error);
    }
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
    rememberFirstDelivery(id, { profile: model ?? nativeDefaultProfile, lastModifiedTime: new Date().toISOString(),
      selection: { connection, plannerConfig, supportsImages: profile.supportsImages } });
    await registerSession(id);
    if (model && modelProfiles) modelProfiles.save(id, model, modelProfiles.read(id).revision);
    invalidateSummary();
    onCreated?.(id);
    return { id };
  }

  const parseSemver = v => {
    const m = /^(\d+)\.(\d+)\.(\d+)(?:[-+].*)?$/.exec(String(v ?? "").trim());
    return m ? [Number(m[1]), Number(m[2]), Number(m[3])] : null;
  };
  const compareSemver = (a, b) => (a[0] - b[0]) || (a[1] - b[1]) || (a[2] - b[2]);

  function selectCreateCandidates(available, configured) {
    const exact = available.filter(({ lsVersion }) => lsVersion === configured);
    if (exact.length) return exact;
    if (available.length === 1) {
      const [fallback] = available;
      console.warn("Antigravity create IDE version fallback " + JSON.stringify({
        configured: configured.slice(0, 80), detected: fallback.lsVersion.slice(0, 80),
      }));
      return [fallback];
    }
    const distinct = [...new Set(available.map(({ lsVersion }) => lsVersion).filter(Boolean))];
    if (distinct.length === 1) {
      console.warn("Antigravity create IDE uniform version fallback " + JSON.stringify({
        configured: configured.slice(0, 80), detected: distinct[0].slice(0, 80), count: available.length,
      }));
      return available;
    }
    const base = parseSemver(configured);
    if (base) {
      const compatible = available
        .map(conn => ({ conn, ver: parseSemver(conn.lsVersion) }))
        .filter(({ ver }) => ver && compareSemver(ver, base) >= 0);
      if (compatible.length) {
        compatible.sort((a, b) => compareSemver(b.ver, a.ver));
        const best = compatible[0].ver;
        const selected = compatible.filter(({ ver }) => compareSemver(ver, best) === 0).map(({ conn }) => conn);
        console.warn("Antigravity create IDE semver upgrade fallback " + JSON.stringify({
          configured: configured.slice(0, 80), detected: selected[0].lsVersion.slice(0, 80), count: selected.length,
        }));
        return selected;
      }
    }
    return [];
  }

  async function create({ cwd, initialMessage, model, effort, mode, onCreated }) {
    if (config?.connectionFile) {
      let connection;
      try { connection = await endpoint(); } catch (error) { throw preSideEffectError(error); }
      return createInIde(connection, { cwd, model, onCreated });
    }
    if (config?.createIdeVersion) {
      const available = await endpoints();
      const candidates = selectCreateCandidates(available, config.createIdeVersion);
      if (!candidates.length) {
        throw preSideEffectError(new HttpError(503, "ANTIGRAVITY_CREATE_IDE_UNAVAILABLE", "请确认用于新建会话的 Antigravity IDE 实例"));
      }
      if (candidates.length === 1) return createInIde(candidates[0], { cwd, model, onCreated });
      const target = workspaceKey(cwd);
      const views = await readSummaries(candidates, true);
      const latest = view => Object.values(view.summaries ?? {}).reduce((time, row) =>
        Math.max(time, Date.parse(row?.lastModifiedTime) || 0), view.connection.registeredAt);
      const ranked = views.map(view => ({ ...view, matches: Number(view.workspaces.includes(target)), latest: latest(view) }));
      ranked.sort((a, b) => b.matches - a.matches || b.latest - a.latest || windowOrder(a, b));
      return createInIde(ranked[0].connection, { cwd, model, onCreated });
    }
    if (!(await executableReady())) {
      throw preSideEffectError(new HttpError(503, "ANTIGRAVITY_CLI_UNAVAILABLE", "本机未配置可用的 Antigravity CLI (agy.exe)"));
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

  return { send, prepareIdle, startIdle, prepareSteer, steer, interrupt, prepareImages, create };
}
