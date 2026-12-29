import { wakeCompaction, clearCompaction } from "../../application/compaction-wakeup.mjs";
import { compactMenuEntry, compactUnavailable, codexFileCommands, desktopMenuCommands, pathKey } from "./slash-commands.mjs";
import { deliverAsyncAnswer } from "./async-question.mjs";
import { codexInput } from "./input.mjs";
import { clearDesktopGoal, discoverGoalCommand } from "./goal-command.mjs";
import { mergeDesktopMenu, registeredCommands } from "./registered-commands.mjs";
import { existsSync, readFileSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { setTimeout as delay } from "node:timers/promises";
import { HttpError, sha } from "../../shared/common.mjs";
import { parameterCapabilities, resolveModelParameterDefaults } from "../../contracts/session-parameters.mjs";
import { desktopControl } from "./native-control.mjs";
import { interruptOwnedTurn } from "./interrupt.mjs";
import { codexTurnFacts } from "./turn-actions.mjs";
import { modelSettingsChanged as changed, modelSettingsPatch, modelSettingsSelection, modelSettingLabels as thinkingLabels, modelValue } from "../../contracts/model-settings.mjs";

const threadKey = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const supportedVersion = (v) => Number.isInteger(v) && v >= 1;
const ownerUpgradeRequired = () => new HttpError(409, "MODEL_SETTINGS_OWNER_UPGRADE_REQUIRED", "当前 Codex 桌面桥仅开放模型设置读取");
const unconfirmed = () => new HttpError(409, "MODEL_SETTINGS_UNCONFIRMED", "Codex 设置回执待核对，请刷新状态");
const unavailable = () => new HttpError(409, "MODEL_SETTINGS_UNAVAILABLE", "当前会话需接入原 Codex App Server");
const ownerUnavailable = () => new HttpError(422, "CODEX_OWNER_UNAVAILABLE", "暂时无法连接这个会话所属的 Codex 进程");
const turnChanged = () => Object.assign(new HttpError(409, "TURN_CHANGED", "原轮已变化，请刷新后选择发送方式"), { deliveryRejected: true });
const desktopRequestTimedOut = error => error.upstreamStatus === 504 || error.name === "TimeoutError";

function desktopCreateParams(home, params) {
  if (!home || params.approvalPolicy !== undefined || params.sandbox !== undefined) return params;
  let db;
  try {
    db = new DatabaseSync(join(home, ".codex-global-state.sqlite"), { readOnly: true });
    // Resolve the active Desktop account and its local selection in one snapshot.
    const row = db.prepare(`
      SELECT preference.value FROM settings AS owner
      JOIN settings AS preference ON preference.scope = 'electron-owner-atoms:' || json_extract(owner.value, '$')
      WHERE owner.scope = 'global' AND owner.key = 'electron-renderer-content-owner'
        AND preference.scope <> 'electron-owner-atoms:signed-out'
        AND preference.key = 'permission-selection-by-host-id:local'
    `).get();
    const selection = row && JSON.parse(row.value);
    if (selection?.kind === "agent-mode" && selection.agentMode === "full-access") {
      return { ...params, approvalPolicy: "never", sandbox: "danger-full-access" };
    }
  } catch { /* An unavailable Desktop preference leaves policy resolution to App Server. */ }
  finally { db?.close(); }
  return params;
}

export function codexDesktop(config, lookup, options = {}) {
  const registration = config.codexNativeDesktop;
  if (!registration) return;
  if (!Array.isArray(registration.sessions) ||
      registration.sessions.some((id) => typeof id !== "string" || !/^[\w-]{1,128}$/.test(id))) {
    throw new Error("Register the Codex threads owned by the desktop App Server");
  }
  const notifyInvalidated = (id) => options?.onInvalidate?.(id);
  const ids = new Set(registration.sessions);
  const native = desktopControl(registration);
  const rpc = native;
  try {
    for (const id of JSON.parse(readFileSync(join(dirname(registration.controlFile), "created-sessions.json"), "utf8"))) {
      if (typeof id === "string" && threadKey.test(id)) ids.add(id);
    }
  } catch { /* The bridge may not have created any threads yet. */ }
  const writes = new Map();
  const settings = new Map();
  const threadOwners = new Map();
  const pendingCompactions = new Map();
  function forgetCompaction(id) {
    const request = pendingCompactions.get(id);
    if (!request) return;
    clearTimeout(request.timeout);
    pendingCompactions.delete(id);
    clearCompaction("codex:" + id);
  }
  function clearPending() {
    for (const id of pendingCompactions.keys()) forgetCompaction(id);
  }
  let catalogueOwner;
  let modelList;
  let modelExpires = 0;
  let lifecycle;
  const goalCapabilities = new Map();
  function readLifecycle(owner, options) {
    return native.status(owner, options).then(data => ({
      initialized: data.initialized === true,
      canCreate: data.initialized === true && data.canCreate === true,
      canResetSession: data.canResetSession === true,
      canCreateConfig: data.initialized === true && data.canCreateConfig === true,
      canResumeConfig: data.initialized === true && data.canResumeConfig === true,
      canArchive: data.initialized === true && data.canArchive === true,
      canInterrupt: data.initialized === true && data.canInterrupt === true,
      canResumeThread: data.initialized === true && data.canResumeThread === true,
      canAnswerPending: data.initialized === true && data.canAnswerPending === true,
      canReadTurnQueue: data.initialized === true && data.canReadTurnQueue === true,
      canRevertHistory: data.initialized === true && supportedVersion(data.turnRevertVersion) && data.canRevertHistory === true,
      canRevertInterrupted: data.initialized === true && Number.isInteger(data.turnRevertVersion) && data.turnRevertVersion >= 2 && data.canRevertHistory === true,
    }), () => ({}));
  }

  function lifecycleCapabilities(fresh = false, options) {
    if (options?.readOnly) {
      return readLifecycle(undefined, { readOnly: true });
    }
    if (fresh || !lifecycle || Date.now() >= lifecycle.until) {
      lifecycle = { value: readLifecycle(), until: Date.now() + 3000 };
    }
    return lifecycle.value;
  }

  rpc.subscribe?.((method) => {
    if (method === "disconnect") {
      modelExpires = 0;
      goalCapabilities.clear();
      clearPending();
      threadOwners.clear();
      notifyInvalidated();
    }
  });

  const settingsStatus = (thread) => ["idle", "active"].includes(thread.status?.type);
  const candidate = id => ids.has(id) || (typeof id === "string" && threadKey.test(id) &&
    (!registration.autoDiscover || existsSync(registration.controlFile)));

  async function ownedThread(id, owner) {
    if (!candidate(id)) throw ownerUnavailable();
    const read = await rpc.call("thread/read", { threadId: id, includeTurns: false }, owner).catch(error => {
      if (error instanceof HttpError) throw error;
      throw ownerUnavailable();
    });
    if (read?.thread?.id !== id) throw ownerUnavailable();
    if (read.thread.status?.type !== "notLoaded") ids.add(id);
    return read.thread;
  }

  async function resolveThreadOwner(id, preferredOwner) {
    if (preferredOwner) {
      const thread = await ownedThread(id, preferredOwner);
      return { owner: preferredOwner, thread };
    }
    const primary = await native.binding().catch(() => { throw ownerUnavailable(); });
    const primaryThread = await ownedThread(id, primary);
    if (primaryThread.status?.type !== "notLoaded") {
      threadOwners.delete(id);
      return { owner: primary, thread: primaryThread };
    }
    const peers = await native.peerBindings?.(primary).catch(() => []) ?? [];
    if (!peers.length) {
      threadOwners.delete(id);
      return { owner: primary, thread: primaryThread };
    }
    const probed = await Promise.all(peers.map(async peer => {
      const thread = await ownedThread(id, peer).catch(() => undefined);
      return thread ? { owner: peer, thread } : undefined;
    }));
    const chosen = probed.find(hit => hit?.thread.status?.type === "active")
      ?? probed.find(hit => hit?.thread.status?.type === "idle");
    if (chosen) {
      threadOwners.delete(id);
      threadOwners.set(id, chosen.owner);
      if (threadOwners.size > 512) threadOwners.delete(threadOwners.keys().next().value);
      return chosen;
    }
    threadOwners.delete(id);
    return { owner: primary, thread: primaryThread };
  }

  async function current(id, settingsOnly = false, binding, allowNotLoaded = false) {
    if (!candidate(id) || (await lookup(id)).archived) throw unavailable();
    const thread = await ownedThread(id, binding).catch(() => { throw unavailable(); });
    if ((!allowNotLoaded && thread.status?.type === "notLoaded") || (settingsOnly && typeof thread.model !== "string")) {
      throw unavailable();
    }
    return thread;
  }

  const view = (thread) => ({ modelId: thread.model, thinking: thread.reasoningEffort ?? null });
  const revision = (thread) => sha(JSON.stringify([thread.id, thread.modelProvider, view(thread)])).slice(0, 24);
  const ownerKey = owner => JSON.stringify([owner.port, owner.pid, owner.nativePid]);
  async function catalogue(owner) {
    const key = ownerKey(owner);
    if (catalogueOwner === key && modelList && Date.now() < modelExpires) return modelList;
    const windows = new Map();
    if (config.codexHome) {
      const cached = await readFile(join(config.codexHome, "models_cache.json"), "utf8").then(JSON.parse).catch(() => null);
      for (const item of Array.isArray(cached?.models) ? cached.models : []) {
        if (Number.isSafeInteger(item?.context_window) && item.context_window > 0) windows.set(item.slug, item.context_window);
      }
    }
    const options = [];
    const seen = new Set();
    let cursor;
    do {
      const page = await rpc.call("model/list", { cursor, limit: 64, includeHidden: false }, owner).catch(() => { throw unavailable(); });
      for (const item of page.data) {
        if (item.hidden) continue;
        const defaults = resolveModelParameterDefaults("codex", item.model, config.modelOverrides);
        const contextWindowTokens = defaults.contextWindowTokens ?? windows.get(item.model);
        options.push({ ...(contextWindowTokens && { contextWindowTokens }), id: item.model, label: item.displayName, defaultThinking: item.defaultReasoningEffort,
          thinking: item.supportedReasoningEfforts.map(({ reasoningEffort }) =>
            ({ value: reasoningEffort, label: thinkingLabels[reasoningEffort] ?? reasoningEffort })) });
      }
      cursor = page.nextCursor;
      if (cursor && seen.has(cursor)) throw new Error("Codex returned a repeated model cursor");
      seen.add(cursor);
    } while (cursor && options.length < 256);
    settings.clear();
    if (catalogueOwner && catalogueOwner !== key) notifyInvalidated();
    catalogueOwner = key;
    modelExpires = Date.now() + 60000;
    return (modelList = options);
  }

  async function readSettings(id, owner, prefetchedThread) {
    const readThread = async () => {
      if (prefetchedThread) {
        if (!candidate(id) || (await lookup(id)).archived || typeof prefetchedThread.model !== "string") {
          throw unavailable();
        }
        return prefetchedThread;
      }
      return current(id, true, owner, true);
    };
    const [thread, status, options] = await Promise.all([
      readThread(),
      native.status(owner).catch(() => undefined),
      catalogue(owner),
    ]);
    const checked = status?.initialized === true && status.canCheckModelWrite === true;
    const resumable = status?.initialized === true && status.canResumeThread === true;
    const before = modelView(thread, options, checked, resumable);
    settings.set(id, { owner: ownerKey(owner), before });
    return before;
  }

  async function read(id) {
    const { owner, thread } = await resolveThreadOwner(id).catch(() => { throw unavailable(); });
    return readSettings(id, owner, thread);
  }

  async function pinOwner() {
    const owner = await native.binding().catch(() => undefined);
    const status = owner && await native.status(owner, { readOnly: true }).catch(() => undefined);
    if (status?.initialized === true && supportedVersion(status.pinVersion)) return owner;
  }

  async function permissionOwner() {
    const owner = await native.binding().catch(() => undefined);
    const status = owner && await native.status(owner).catch(() => undefined);
    if (status?.initialized !== true) return { reason: "PERMISSIONS_OWNER_UNAVAILABLE" };
    if (!supportedVersion(status.permissionSettingsVersion)) return { reason: "PERMISSIONS_OWNER_UPGRADE_REQUIRED" };
    return { owner };
  }

  const permissions = {
    async read(id) {
      if (!candidate(id)) return { reason: "PERMISSIONS_OWNER_UNAVAILABLE" };
      const { owner, reason } = await permissionOwner();
      if (!owner) return { reason };
      const result = await rpc.call("thread/permissions/read", { threadId: id }, owner).catch(() => undefined);
      return result?.permission ? result : { reason: result ? "PERMISSIONS_OWNER_SNAPSHOT_MISSING" : "PERMISSIONS_OWNER_UNAVAILABLE" };
    },
    async write(id, { expectedRevision, sandbox, approvalPolicy }) {
      const { owner, reason } = await permissionOwner();
      if (!owner) {
        if (reason === "PERMISSIONS_OWNER_UPGRADE_REQUIRED") return { reason };
        throw new HttpError(409, "PERMISSIONS_OWNER_UNAVAILABLE", "原 Codex 桌面暂不可用");
      }
      try {
        return await rpc.call("thread/permissions/compare-update", { threadId: id, expectedRevision, sandbox, approvalPolicy }, owner);
      } catch (error) {
        if (error instanceof HttpError) throw error;
        if (error.code === "PERMISSIONS_CHANGED")
          throw new HttpError(409, error.code, "会话权限或原生加载状态已变化，请刷新后再切换");
        if (error.code === "PERMISSIONS_REJECTED")
          throw new HttpError(422, error.code, "Codex 拒绝此沙箱或审批策略");
        if (error.code === "PERMISSIONS_OWNER_UNAVAILABLE")
          throw new HttpError(409, error.code, "原 Codex 桌面暂不可用");
        throw new HttpError(502, "PERMISSIONS_UNCONFIRMED", "Codex 权限回执未确认，请回读权限和操作状态");
      }
    },
  };

  async function canCheckModelWrite(owner) {
    const status = await native.status(owner).catch(() => undefined);
    return status?.initialized === true && status.canCheckModelWrite === true;
  }

  async function canResumeThread(owner) {
    const status = await native.status(owner).catch(() => undefined);
    return status?.initialized === true && status.canResumeThread === true;
  }

  function isResumeRequiredError(error) {
    return error?.code === -32600 && (!error.nativeMessage || /resume/i.test(error.nativeMessage));
  }

  async function resumeLoadedThread(id, owner, capabilityVerified = false) {
    if (!capabilityVerified && !await canResumeThread(owner)) return undefined;
    const ready = thread => thread?.id === id && ["idle", "active"].includes(thread.status?.type);
    let verifyUntil = 0;
    try {
      const resumed = await native.call("thread/resume", { threadId: id, excludeTurns: true }, owner);
      if (!resumed) return undefined;
      if (ready(resumed.thread)) return resumed.thread;
    } catch (error) {
      if (!desktopRequestTimedOut(error)) throw error;
      // 超时后原桌面仍可能完成恢复，回读同一宿主以确认结果。 / The same desktop may finish resuming after the deadline, so verify its state.
      verifyUntil = performance.now() + 2500;
    }
    for (;;) {
      const reloaded = await native.call("thread/read", { threadId: id, includeTurns: false }, owner);
      const thread = reloaded?.thread;
      if (ready(thread)) return thread;
      const remaining = verifyUntil - performance.now();
      if (remaining <= 0 || thread?.id !== id || thread.status?.type !== "notLoaded") return undefined;
      await delay(Math.min(250, remaining));
    }
  }

  async function startQueuedSubmission(id, ticket, owner) {
    try {
      return await native.call("thread/queue/start", { threadId: id, queuedSubmissionId: ticket }, owner);
    } catch (error) {
      if (!isResumeRequiredError(error)) throw error;
      if (!await resumeLoadedThread(id, owner)) throw error;
      return await native.call("thread/queue/start", { threadId: id, queuedSubmissionId: ticket }, owner);
    }
  }

  // The app server accepts a value update. Its wire contract has no conditional revision.
  function modelView(thread, options, checked, resumable = false) {
    const canWrite = checked && !config.holdSessionWrites &&
      (settingsStatus(thread) || (thread.status?.type === "notLoaded" && resumable));
    return { scope: "session", effective: "next_turn", parameterCapabilities: parameterCapabilities.codex,
      ...(checked ? { writeConsistency: "value_checked" } : { availability: "read_only" }),
      provider: thread.modelProvider, current: view(thread), options, revision: revision(thread), status: thread.status?.type,
      writable: canWrite };
  }

  async function ensureLoadedForModelWrite(id, owner, expectedRevision) {
    const resumed = await resumeLoadedThread(id, owner).catch(() => undefined);
    if (!resumed || !settingsStatus(resumed)) {
      notifyInvalidated(id);
      throw changed();
    }
    const verified = typeof resumed.model === "string"
      ? resumed
      : await current(id, true, owner, false).catch(() => undefined);
    if (!verified || !settingsStatus(verified) || revision(verified) !== expectedRevision) {
      notifyInvalidated(id);
      throw changed();
    }
    return verified;
  }

  function write(id, patch) {
    if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后保存");
    patch = modelSettingsPatch(patch);
    const job = (writes.get(id) ?? Promise.resolve()).catch(() => {}).then(async () => {
      const cached = settings.get(id);
      const preferred = threadOwners.get(id) ?? await native.binding().catch(() => { throw changed(); });
      const warm = cached?.owner === ownerKey(preferred) && cached.before.revision === patch.revision &&
        Date.now() < modelExpires && cached.before.options === modelList;
      if (warm && (await lookup(id)).archived) throw changed();
      let owner = preferred;
      let before;
      if (warm) {
        before = cached.before;
      } else {
        let thread;
        ({ owner, thread } = await resolveThreadOwner(id).catch(() => { throw changed(); }));
        before = await readSettings(id, owner, thread);
      }
      if (!before.writeConsistency) throw ownerUpgradeRequired();
      if (!before.writable || patch.revision !== before.revision) throw changed();
      const { modelId, thinking } = modelSettingsSelection(before, patch);
      if (before.current.modelId === modelId && before.current.thinking === thinking) {
        if (!warm) {
          ids.add(id);
          notifyInvalidated(id);
          return before;
        }
        const thread = await current(id, true, owner, true);
        const resumable = thread.status?.type === "notLoaded" && await canResumeThread(owner);
        if (revision(thread) !== patch.revision || (!settingsStatus(thread) && !resumable)) throw changed();
        ids.add(id);
        notifyInvalidated(id);
        return modelView(thread, before.options, true, resumable);
      }
      const params = { threadId: id, model: modelId, effort: thinking };
      const expected = { model: before.current.modelId, effort: before.current.thinking, provider: before.provider ?? null };
      let retriedResume = false;
      if (before.status === "notLoaded") {
        await ensureLoadedForModelWrite(id, owner, before.revision);
        retriedResume = true;
      }
      let after;
      for (;;) {
        try {
          const result = await rpc.call("thread/settings/compare-update", { ...params, expected }, owner);
          after = result?.thread;
          break;
        } catch (error) {
          if (!retriedResume && error.code === "MODEL_SETTINGS_CHANGED") {
            const live = await current(id, true, owner, true).catch(() => undefined);
            if (live?.status?.type === "notLoaded" && revision(live) === before.revision && await canResumeThread(owner)) {
              await ensureLoadedForModelWrite(id, owner, before.revision);
              retriedResume = true;
              continue;
            }
          }
          notifyInvalidated(id);
          if (error.code === "MODEL_SETTINGS_CHANGED") throw changed();
          throw unconfirmed();
        }
      }
      if (after?.id !== id || after.model !== modelId || (after.reasoningEffort ?? null) !== thinking ||
          after.modelProvider !== before.provider || !settingsStatus(after)) {
        notifyInvalidated(id);
        throw unconfirmed();
      }
      const saved = modelView(after, before.options, true, true);
      ids.add(id);
      settings.set(id, { owner: ownerKey(owner), before: saved });
      notifyInvalidated(id);
      return saved;
    });
    writes.set(id, job);
    const release = () => { if (writes.get(id) === job) writes.delete(id); };
    void job.then(release, release);
    return job;
  }

  // A read-only check must never call thread/resume: the registered server
  // can be a different process from the one currently running the desktop thread.
  async function observeTurn(id, binding, endedTurn) {
    if (!candidate(id) || (await lookup(id)).archived) throw ownerUnavailable();
    const { owner, thread } = await resolveThreadOwner(id, binding).catch(() => { throw ownerUnavailable(); });
    const ownerReadyAtMs = owner.readyAtMs;
    if (thread.status?.type === "idle") return { turn: null, status: "idle", ownerReadyAtMs };
    if (thread.status?.type === "notLoaded") {
      if (await canResumeThread(owner)) {
        ids.add(id);
        return { turn: null, status: "notLoaded", ownerReadyAtMs };
      }
      throw ownerUnavailable();
    }
    if (thread.status?.type !== "active") throw ownerUnavailable();
    const request = pendingCompactions.get(id);
    const page = await rpc.call("thread/turns/list", {
      threadId: id, limit: 1, sortDirection: "desc", itemsView: request ? "full" : "notLoaded"
    }, owner).catch(() => undefined);
    const turn = page?.data?.[0];
    if (endedTurn && turn?.id === endedTurn && ["completed", "failed", "interrupted"].includes(turn.status)) {
      return { turn: null, status: "idle", ownerReadyAtMs };
    }
    if (turn?.status !== "inProgress" || !modelValue(turn.id)) return { turn: undefined, status: "active", ownerReadyAtMs };
    if (request && turn.items?.some(item => item.type === "userMessage")) forgetCompaction(id);
    else if (request && request.baselineTurnId !== undefined && turn.id !== request.baselineTurnId &&
        sha(ownerKey(owner)) === request.ownerRevision) {
      request.observedTurnId = turn.id;
    }
    return { turn: turn.id, status: "active", ownerReadyAtMs };
  }

  async function activeTurn(id, binding, endedTurn) {
    return (await observeTurn(id, binding, endedTurn)).turn;
  }

  async function prepareIdle(id, binding) {
    if (!candidate(id) || (await lookup(id)).archived) return;
    const resolved = await resolveThreadOwner(id, binding).catch(() => undefined);
    if (!resolved) return;
    const { owner, thread } = resolved;
    if (thread.status?.type === "active") throw turnChanged();
    if (thread.status?.type === "notLoaded") {
      if (await canResumeThread(owner)) {
        ids.add(id);
        return owner;
      }
      return undefined;
    }
    if (thread.status?.type !== "idle") throw ownerUnavailable();
    return owner;
  }

  async function enqueueInput(id, input, operationId, owner, commandRevision) {
    const { owner: target, thread } = await resolveThreadOwner(id, owner)
      .catch(error => { throw Object.assign(error, { deliveryRejected: true }); });
    if (thread.status?.type === "notLoaded") {
      const resumed = await resumeLoadedThread(id, target).catch(error => {
        if (error instanceof HttpError) throw error;
        return undefined;
      });
      if (!resumed) throw Object.assign(ownerUnavailable(), { deliveryRejected: true });
    }
    forgetCompaction(id);
    const result = await native.call("thread/queue/add", {
      threadId: id, clientUserMessageId: operationId,
      input
    }, target, commandRevision);
    const ticket = result?.queuedSubmission?.id;
    if (typeof ticket !== "string" || !ticket) throw new Error("Codex queue acknowledgement is missing");
    // An owned desktop thread may already be active. The native queue keeps the receipt.
    let started;
    try { started = await startQueuedSubmission(id, ticket, target); }
    catch { return { admissionId: ticket, queueDisposition: "accepted", startUnconfirmed: true }; }
    return { admissionId: ticket, queueDisposition: "accepted",
      ...(modelValue(started?.turn?.id) ? { turnId: started.turn.id } : {}) };
  }

  return {
    has: (id) => ids.has(id), candidate, supportsSettings: candidate, read, write, activeTurn, observeTurn,
    controls: (id) => ids.has(id),
    async discoverSlashCommands(id) {
      const owner = candidate(id) && await native.binding().catch(() => undefined);
      const status = owner && await native.status(owner).catch(() => undefined);
      const thread = status?.initialized && await ownedThread(id, owner).catch(() => undefined);
      const ready = thread && (settingsStatus(thread) || thread.status?.type === "notLoaded" && status.canResumeThread);
      if (ready) ids.add(id);
      const ownerRevision = owner ? sha(ownerKey(owner)) : "";
      const dispatch = ready && (async (input, checkpoint, operationId, commandRevision) => {
        if ((await lookup(id)).archived) throw new HttpError(409, "SESSION_READ_ONLY", "会话已归档");
        const anchor = { ownerRevision, nativeId: id };
        checkpoint(anchor);
        try {
          const result = await enqueueInput(id, input, operationId, owner, commandRevision);
          return { ...anchor, admissionId: result.admissionId, turnId: result.turnId, receiptState: "accepted" };
        } catch (error) {
          if (error instanceof HttpError) throw error;
          if (error.code === "CATALOG_STALE") throw new HttpError(409, "CATALOG_STALE", "命令包已更新，请刷新后重新确认");
          if (error.upstreamStatus === 422 || Number.isInteger(error.code)) {
            throw new HttpError(422, "CODEX_COMMAND_REJECTED", "原 Codex 桌面拒绝了命令");
          }
          return { ...anchor, receiptState: "uncertain" };
        }
      });
      let nativeSkills;
      if (thread?.cwd && status.canListSkills) {
        const response = await native.call("skills/list", { threadId: id }, owner).catch(() => undefined);
        const targetCwd = pathKey(thread.cwd);
        const catalog = response?.data?.find(row => typeof row?.cwd === "string" && pathKey(row.cwd) === targetCwd);
        if (Array.isArray(catalog?.skills)) nativeSkills = catalog.skills;
      }
      const [files, goal] = await Promise.all([
        codexFileCommands(config.codexHome, ownerRevision, dispatch, nativeSkills),
        discoverGoalCommand({ native, owner, ownerRevision, status, thread, lookup }),
      ]);
      const menu = [...files, ...(thread ? desktopMenuCommands : [])];
      const compact = ready && status.canCompact === true ? { ...compactMenuEntry,
        executionKind: "rpc_action", definition: ["thread/compact/start", ownerRevision],
        async execute(text, checkpoint) {
          if ((await lookup(id)).archived) throw new HttpError(409, "SESSION_READ_ONLY", "会话已归档");
          let currentThread = await ownedThread(id, owner);
          if (currentThread.status?.type === "notLoaded" && status.canResumeThread) {
            currentThread = await resumeLoadedThread(id, owner);
          }
          if (currentThread?.status?.type !== "idle") throw new HttpError(409, "SESSION_BUSY", "当前轮结束后可压缩");
          const page = currentThread.turns?.length ? undefined : await rpc.call("thread/turns/list",
            { threadId: id, limit: 1, sortDirection: "desc", itemsView: "notLoaded" }, owner).catch(() => undefined);
          const baselineTurnId = currentThread.turns?.at(-1)?.id ?? (Array.isArray(page?.data) ? page.data[0]?.id ?? null : undefined);
          const startedAt = Date.now();
          const anchor = { ownerRevision, nativeId: id, acceptedAtMs: startedAt, acceptedAt: new Date(startedAt).toISOString() };
          checkpoint(anchor);
          try {
            const result = await native.call("thread/compact/start", { threadId: id }, owner, status.commandPackRevision);
            if (!result || typeof result !== "object" || Array.isArray(result)) throw new Error("Invalid compact response");
            forgetCompaction(id);
            const timeout = setTimeout(() => forgetCompaction(id), Math.max(0, startedAt + 180_000 - Date.now()));
            timeout.unref();
            pendingCompactions.set(id, { startedAt, baselineTurnId, ownerRevision, owner, timeout });
            if (pendingCompactions.size > 64) forgetCompaction(pendingCompactions.keys().next().value);
            wakeCompaction("codex:" + id);
            return { ...anchor, receiptState: "accepted" };
          } catch (error) {
            if (error instanceof HttpError) throw error;
            if (error.code === "CATALOG_STALE") throw new HttpError(409, "CATALOG_STALE", "命令包已更新，请刷新后重新确认");
            if ([403, 409].includes(error.upstreamStatus)) {
              throw new HttpError(409, "CODEX_OWNER_CHANGED", "原 Codex 桌面连接已变化");
            }
            if (error.upstreamStatus === 422 || Number.isInteger(error.code)) {
              throw new HttpError(422, "CODEX_COMPACT_REJECTED", "原 Codex 桌面拒绝了压缩请求");
            }
            return { ...anchor, receiptState: "uncertain", error: "CODEX_COMPACT_UNCERTAIN" };
          }
        } } : undefined;
      const registered = registeredCommands({ status, goal, compact, dispatch, owner, native });
      return mergeDesktopMenu(registered ?? [compact ?? { ...compactMenuEntry, description: compactUnavailable }, goal], menu);
    },
    nativeAvailable: (options) => lifecycleCapabilities(true, options).then(status => status.initialized === true),
    lifecycleCapabilities, pending: native.pending, permissions,
    async canClearGoal(id, { browsing = false } = {}) {
      if (!candidate(id)) return false;
      try {
        const owner = await native.binding();
        const probe = async () => {
          const status = await native.status(owner, { readOnly: true });
          if (status.initialized !== true || !supportedVersion(status.goalClearVersion)) return false;
          const availability = await native.call("thread/goal/clear-status", { threadId: id }, owner);
          return availability?.canClear === true;
        };
        if (!browsing) return await probe();
        const key = ownerKey(owner);
        let entry = goalCapabilities.get(id);
        if (entry?.key !== key || entry.until <= Date.now()) {
          entry = { key, until: Infinity };
          const current = entry;
          current.result = probe().catch(() => false).finally(() => { current.until = Date.now() + 1000; });
          goalCapabilities.delete(id);
          goalCapabilities.set(id, current);
          if (goalCapabilities.size > 256) goalCapabilities.delete(goalCapabilities.keys().next().value);
        }
        return await entry.result;
      } catch { return false; }
    },
    async clearGoal(id) {
      const owner = await native.binding().catch(() => { throw ownerUnavailable(); });
      const status = await native.status(owner).catch(() => { throw ownerUnavailable(); });
      if (!candidate(id) || status.initialized !== true || !supportedVersion(status.goalClearVersion))
        throw new HttpError(409, "CODEX_GOAL_UNAVAILABLE", "当前桌面桥未开放目标清除");
      goalCapabilities.delete(id);
      try { return await clearDesktopGoal(native, owner, id); }
      finally { goalCapabilities.delete(id); }
    },
    async turnActionFacts(id, selection, displayedTurnId) {
      const { owner } = await resolveThreadOwner(id);
      const status = await readLifecycle(owner);
      if (!status.canRevertHistory || !status.canReadTurnQueue) {
        const reset = await this.resetContext(id).catch(() => undefined);
        return { reset, rollbackSupported: false, rollbackReason: "当前桌面桥没有开放受保护的历史回滚" };
      }
      const facts = await codexTurnFacts((method, params) => native.call(method, params, owner), id, selection,
        { allowReset: status.canCreate && status.canResetSession, displayedTurnId, allowInterruptedRollback: status.canRevertInterrupted });
      return { ...facts, owner, deliveryTarget: JSON.stringify({ port: owner.port, pid: owner.pid, nativePid: owner.nativePid }) };
    },
    async rollbackTurn(id, expectedHeadTurnId, beforeTurnId, owner, queueWaiting, messageId) {
      const status = await readLifecycle(owner);
      if (!status.canRevertHistory || !status.canReadTurnQueue || queueWaiting()) {
        throw new HttpError(409, "TURN_CHANGED", "当前桌面连接或队列已变化，请重新打开菜单");
      }
      if (messageId) {
        const facts = await codexTurnFacts((method, params) => native.call(method, params, owner), id,
          { turnId: beforeTurnId, messageId }, { allowReset: false, allowInterruptedRollback: status.canRevertInterrupted });
        if (!facts.canRollback || facts.head !== expectedHeadTurnId || queueWaiting())
          throw new HttpError(409, "TURN_CHANGED", "当前桌面轮次或队列已变化，请重新打开菜单");
      }
      const result = await native.call("thread/revert", { threadId: id, beforeTurnId, expectedHeadTurnId }, owner)
        .catch(error => {
          if (error instanceof HttpError) throw error;
          if (error.code === "TURN_CHANGED" || [403, 409].includes(error.upstreamStatus)) {
            throw new HttpError(409, "TURN_CHANGED", "当前桌面连接或队列已变化，请重新打开菜单");
          }
          throw new HttpError(502, "ROLLBACK_UNCONFIRMED", "回滚回执待核对");
        });
      if (result?.removedTurnId !== beforeTurnId)
        throw new HttpError(502, "ROLLBACK_UNCONFIRMED", "回滚回执待核对");
      return { removedTurnId: result.removedTurnId };
    },
    async persistResetModel(id, { model, effort, provider }) {
      const owner = await native.binding();
      let thread = await ownedThread(id, owner);
      if ((thread.model && thread.model !== model) || (thread.reasoningEffort && thread.reasoningEffort !== effort))
        throw new HttpError(409, "RESET_TARGET_CHANGED", "新会话的模型设置已变化，请核对后继续");
      if (thread.status?.type === "notLoaded") thread = await resumeLoadedThread(id, owner);
      if (thread?.status?.type !== "idle" || !thread.model || (provider && thread.modelProvider !== provider))
        throw new HttpError(409, "RESET_TARGET_CHANGED", "新会话的状态已变化，请核对后继续");
      const result = await native.call("thread/settings/compare-update", { threadId: id, model, effort,
        expected: { model: thread.model, effort: thread.reasoningEffort ?? null, provider: thread.modelProvider ?? null } }, owner);
      if (result?.thread?.id !== id || result.thread.model !== model || (result.thread.reasoningEffort ?? null) !== effort)
        throw new HttpError(502, "RESET_MODEL_UNCONFIRMED", "新会话已创建，模型设置待核对");
    },
    async resetContext(id) {
      const owner = await native.binding();
      const status = await readLifecycle(owner);
      if (!status.canCreate || !status.canResetSession) return;
      const thread = await current(id, true, owner, true);
      if (!thread.cwd || !thread.model) return;
      return { cwd: thread.cwd, model: thread.model, effort: thread.reasoningEffort,
        modelProvider: thread.modelProvider, historyMode: thread.historyMode };
    },
    async createThread(params, title, onStarted) {
      const owner = await native.binding().catch(() => undefined);
      if (!owner) return;
      const status = await readLifecycle(owner);
      if (!status.canCreate) return;
      if (params.config?.model_reasoning_effort && !status.canResetSession) throw ownerUnavailable();
      if (!status.canCreateConfig) {
        const { config: ignored, ...legacy } = params;
        params = legacy;
      }
      const started = await native.call("thread/start", desktopCreateParams(config.codexHome, params), owner);
      const id = started?.thread?.id;
      if (typeof id === "string" && threadKey.test(id)) {
        ids.add(id);
        onStarted?.(started.thread, started);
        if (title) await native.call("thread/name/set", { threadId: id, name: title }, owner);
      }
      return started;
    },
    cancelPendingCompaction(id, userAt) {
      if (Date.parse(userAt) >= pendingCompactions.get(id)?.startedAt) forgetCompaction(id);
    },
    close() { clearPending(); rpc.close?.(); },
    liveTurnState: (id, turn) => ids.has(id) ? native.liveTurnState(id, turn, threadOwners.get(id)).catch(() => undefined) : undefined,
    async compaction(id, turn, rollout) {
      const request = pendingCompactions.get(id);
      if (!request) return;
      if (Date.parse(rollout?.completedAt) >= request.startedAt) {
        forgetCompaction(id);
        return { ...rollout, trigger: "manual" };
      }
      if (Date.now() - request.startedAt >= 180_000) {
        forgetCompaction(id);
        return;
      }
      if (!turn || turn !== request.observedTurnId) {
        const observation = await observeTurn(id, request.owner).catch(() => undefined);
        turn = observation?.turn;
      }
      if (pendingCompactions.get(id) !== request) return;
      const owner = threadOwners.get(id) ?? request.owner;
      if (sha(ownerKey(owner)) !== request.ownerRevision) {
        forgetCompaction(id);
        return;
      }
      const snapshot = await native.liveTurnState(id, turn || id, owner).catch(() => undefined);
      if (pendingCompactions.get(id) !== request) return;
      const event = snapshot?.compaction;
      if (event && Date.parse(event.completedAt ?? event.startedAt) >= request.startedAt) {
        if (event.state !== "active") forgetCompaction(id);
        return { ...event, startedAt: event.startedAt ?? new Date(request.startedAt).toISOString(), trigger: "manual" };
      }
      if (turn && turn === request.observedTurnId && turn !== request.baselineTurnId) {
        return { state: "active", trigger: "manual", eventId: "cx-cp-" + turn + "-thread",
          source: "codex.compact", startedAt: new Date(request.startedAt).toISOString() };
      }
    },
    liveReply: (id, turn) => ids.has(id) ? native.liveReply(id, turn, threadOwners.get(id)).catch(() => undefined) : undefined,
    previousReply: id => ids.has(id) ? native.previousReply(id).catch(() => undefined) : undefined,
    readAccount: (method, params) => native.call(method, params),
    canWriteNativePin: async () => Boolean(await pinOwner()),
    async setPinned(id, pinned) {
      const owner = candidate(id) && await pinOwner();
      if (!owner) {
        throw new HttpError(503, "CODEX_PIN_OWNER_UNAVAILABLE", "请打开支持置顶同步的 Codex 桌面桥");
      }
      const result = await native.call("thread/pin/set", { threadId: id, pinned }, owner)
        .catch(() => undefined);
      if (result?.pinned !== pinned) {
        throw new HttpError(502, "CODEX_PIN_UNCONFIRMED", "Codex 置顶结果待核对，请刷新后重试");
      }
    },
    async archive(id, value) {
      const owner = await native.binding().catch(() => { throw ownerUnavailable(); });
      await ownedThread(id, owner);
      await native.call(value ? "thread/archive" : "thread/unarchive", { threadId: id }, owner);
    },
    async interrupt(id, expectedTurnId) {
      if (!candidate(id)) return;
      const primary = await native.binding().catch(() => undefined);
      if (!primary) return;
      const peers = await native.peerBindings?.(primary).catch(() => []) ?? [];
      const owner = peers.length ? (await resolveThreadOwner(id).catch(() => undefined))?.owner ?? primary : primary;
      return interruptOwnedTurn({ call: (method, params) => native.call(method, params, owner) }, id, expectedTurnId);
    },
    async hasQueuedAdmission(id, admissionId) {
      if (!candidate(id)) return;
      const primary = await native.binding();
      const peers = await native.peerBindings?.(primary).catch(() => []) ?? [];
      let allEmpty = true;
      for (const owner of [primary, ...peers]) {
        const queue = await native.call("thread/queue/list", { threadId: id, limit: 1 }, owner);
        if (!Array.isArray(queue?.data)) return;
        if (queue.data.some(item => item?.id === admissionId)) return true;
        if (queue.data.length || queue.nextCursor != null) allEmpty = false;
      }
      // The bridge returns at most one entry. A different head is inconclusive.
      if (allEmpty) return false;
    },
    async retryQueuedStart(id, admissionId, canStart) {
      if (!candidate(id)) return;
      const { owner, thread } = await resolveThreadOwner(id);
      if (thread?.id !== id || !["idle", "notLoaded"].includes(thread.status?.type) || (await lookup(id)).archived || !canStart()) return;
      if (thread.status?.type === "notLoaded" && await canResumeThread(owner)) {
        const resumed = await resumeLoadedThread(id, owner, true);
        if (!resumed || resumed.status?.type !== "idle" || !canStart()) return;
      }
      await startQueuedSubmission(id, admissionId, owner);
    },
    async cancelQueued(id, admissionId) {
      if (!candidate(id)) return false;
      const { owner } = await resolveThreadOwner(id);
      const result = await native.call("thread/queue/delete", { threadId: id, queuedSubmissionId: admissionId }, owner);
      return result?.deleted === true;
    },
    async checkQueue(id, owner = undefined) {
      if (!candidate(id) || (await lookup(id)).archived) throw unavailable();
      const resolved = await resolveThreadOwner(id, owner).catch(() => { throw unavailable(); });
      const { owner: target, thread } = resolved;
      if (thread.status?.type === "notLoaded") {
        if (!await canResumeThread(target)) throw unavailable();
        ids.add(id);
      } else if (!["idle", "active"].includes(thread.status?.type)) {
        throw unavailable();
      }
      return target;
    },
    async submitAsyncAnswer(id, turnId, text, clientId) {
      let owner, thread;
      try {
        if ((await lookup(id)).archived) throw ownerUnavailable();
        ({ owner, thread } = await resolveThreadOwner(id));
        if (thread.status?.type === "notLoaded") thread = await resumeLoadedThread(id, owner);
      } catch {
        throw Object.assign(ownerUnavailable(), { code: "PENDING_OWNER_UNAVAILABLE" });
      }
      return deliverAsyncAnswer((method, params) => native.call(method, params, owner), thread, id, turnId, text, clientId);
    },
    enqueue: (id, text, operationId, owner, images) => enqueueInput(id, codexInput(text, images), operationId, owner),
    prepareIdle,
    async prepareSteer(id) {
      const { owner, thread } = await resolveThreadOwner(id);
      if (thread.status?.type === "idle") throw turnChanged();
      if (thread.status?.type !== "active") throw ownerUnavailable();
      return owner;
    },
    async startIdle(id, text, operationId, reference, selection, images) {
      if (!candidate(id) || (await lookup(id)).archived) throw Object.assign(ownerUnavailable(), { deliveryRejected: true });
      const resolved = await resolveThreadOwner(id, selection).catch(() => undefined);
      if (!resolved) throw Object.assign(ownerUnavailable(), { deliveryRejected: true });
      const { owner, thread } = resolved;
      if (thread.status?.type === "active") throw turnChanged();
      if (thread.status?.type === "notLoaded") {
        const resumed = await resumeLoadedThread(id, owner).catch(error => {
          if (error instanceof HttpError) throw error;
          return undefined;
        });
        if (!resumed) throw Object.assign(ownerUnavailable(), { deliveryRejected: true });
        if (resumed.status?.type === "active") throw turnChanged();
        if (resumed.status?.type !== "idle") throw Object.assign(ownerUnavailable(), { deliveryRejected: true });
      } else if (thread.status?.type !== "idle") {
        throw Object.assign(ownerUnavailable(), { deliveryRejected: true });
      }
      const prompt = `【AgentPocket ${reference}】\n${text}`;
      let admissionTimeout;
      forgetCompaction(id);
      const result = await native.call("thread/queue/add", {
        threadId: id, clientUserMessageId: operationId,
        input: codexInput(prompt, images)
      }, owner).catch(error => {
        if (!desktopRequestTimedOut(error)) throw error;
        admissionTimeout = error;
      });
      const ticket = result?.queuedSubmission?.id;
      if (!admissionTimeout && !modelValue(ticket)) throw new Error("Codex queue acknowledgement is missing");
      // Starting this submission by ID cannot consume an unrelated waiting message.
      const admission = ticket ? { admissionId: ticket } : {};
      const started = ticket ? await startQueuedSubmission(id, ticket, owner).catch(() => null) : undefined;
      if (modelValue(started?.turn?.id)) return { applied: true, admissionId: ticket, turnId: started.turn.id };
      const recent = await native.call("thread/turns/list", {
        threadId: id, limit: 1, sortDirection: "desc", itemsView: "full",
      }, owner).catch(() => undefined);
      const turn = recent?.data?.[0];
      const inputs = turn?.items?.filter(item => item.type === "userMessage") ?? [];
      const matches = inputs.some(item => item.clientUserMessageId === operationId || item.content?.some(part =>
        part.type === "text" && (part.text === prompt || part.text === prompt + "\n" || part.text === prompt + "\r\n")));
      if (matches && modelValue(turn.id)) return { applied: true, ...admission, turnId: turn.id };
      if (admissionTimeout) throw admissionTimeout;
      const competing = !matches && turn?.status === "inProgress" && inputs.some(item =>
        item.content?.some(part => part.type === "text" && typeof part.text === "string" && part.text.trim()));
      if (competing) return { admissionId: ticket, idleStartUnconfirmed: true };
      // Admission is final. The receipt ledger links the later user item to this ticket.
      return { admissionId: ticket, queueDisposition: "accepted", nativeAccepted: true, idleAdmissionConfirmed: true, startUnconfirmed: true };
    },
    async steer(id, expectedTurnId, text, operationId, reference, owner, images) {
      let result;
      try {
        // App Server validates expectedTurnId at input delivery. The history listing may lag the active turn.
        result = await rpc.call("turn/steer", { threadId: id, expectedTurnId, clientUserMessageId: operationId,
          input: codexInput(`【AgentPocket ${reference}】\n${text}`, images) }, owner);
      } catch (error) {
        if (error.message === "Codex rejected turn/steer") {
          const observed = await observeTurn(id, owner).catch(() => undefined);
          if (observed?.status === "idle" || (observed?.turn && observed.turn !== expectedTurnId)) throw turnChanged();
          throw Object.assign(new HttpError(422, "CODEX_STEER_REJECTED", "原 Codex 进程拒绝了即时输入，请查看会话状态"),
            { deliveryRejected: true });
        }
        throw error;
      }
      if (result?.turnId !== expectedTurnId) throw new Error("Codex did not confirm the requested turn");
      return { applied: true, turnId: result.turnId };
    },
  };
}
