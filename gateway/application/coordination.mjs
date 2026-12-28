import { directorySnapshot, directoryWrite, invalidateDirectory, readDirectoryBefore } from "./directory-snapshots.mjs";
import { groupOverviewReads } from "./group-overview-reads.mjs";
import { safeCopies, safeDisplay } from "./rich-text.mjs";
import { richMessageSource } from "../contracts/rich-media-source.mjs";
import { normalizeDeliveryReceipt } from "../contracts/delivery-receipt.mjs";
import { createSession } from "./session-creation.mjs";
import { stat } from "node:fs/promises";
import { resolve } from "node:path";
import { attachmentSummaries, filePrompt } from "../storage/attachments.mjs";
import { isPreDeliveryFallbackRejection } from "../storage/operations.mjs";

function deliveryInput(text, items, fallback, images) {
  if (!images?.length) return { transport: fallback, nativeParts: [] };
  const inlined = new Set(images.map(({ id }) => id));
  const transport = filePrompt(text.trim() ? text : "请看这份附件。", items.filter(({ id }) => !inlined.has(id)));
  return { transport, nativeParts: images.map(({ part }) => part), dispatchedText: transport };
}
import { HttpError } from "../shared/common.mjs";
import { setTimeout as delay } from "node:timers/promises";
import { buildProgress, progressPulse, running } from "./run-progress.mjs";
import { queuedStartState } from "../contracts/session-commands.mjs";
import { projectSendModes } from "./send-modes.mjs";
import { platformDescriptor } from "../contracts/platform-descriptor.mjs";
import { workspaceKey } from "../shared/workspace-path.mjs";
import { matchesSessionFamily, sessionFamily } from "../contracts/session-family.mjs";
import { splitSessionKey } from "../contracts/session-key.mjs";
import { matchSessionHeader, searchDirectorySessions, sessionSearchWorkspace } from "./session-search.mjs";

async function runningQueueSupport(platform, id, session) {
  if (session?.acceptsRunningQueue !== undefined) return session.acceptsRunningQueue;
  const adapter = platform.session;
  const declared = typeof adapter.acceptsRunningQueue === "function"
    ? await adapter.acceptsRunningQueue(id) : adapter.acceptsRunningQueue;
  // Some routes determine admission only when preparing a specific send.
  return declared ?? platform.capabilities.acceptsRunningQueue ?? (adapter.prepareSend ? undefined : false);
}

async function idleForQueuedDelivery(platform, id, prepared, facts) {
  const localBatch = platform.capabilities.batchQueuedTextAtTurnEnd;
  const nativeQueue = prepared?.acceptsRunningQueue === true;
  const count = localBatch || nativeQueue ? facts.batchPrefixLength() : 0;
  const waitForTurn = localBatch && count > 0;
  if (nativeQueue && !waitForTurn && count < 2) return false;

  let session;
  try {
    session = await platform.session.describe(id, { fresh: true });
  } catch (error) {
    if (waitForTurn && !(error.status >= 400 && error.status < 500)) {
      throw new HttpError(503, "WAITING_FOR_NATIVE_OWNER", "等待原会话连接恢复");
    }
    if (nativeQueue && !waitForTurn) return false;
    throw error;
  }
  const queueStart = queuedStartState(session.status, session.currentTurnId) &&
    (session.status === "idle" || session.idleQueueStart === true);
  const busy = session.currentTurnId || ["running", "streaming", "in_progress"].includes(session.status) ||
    (session.status === "waiting" && !queueStart);
  if (busy && (waitForTurn || !(prepared?.acceptsRunningQueue ?? await runningQueueSupport(platform, id, session)))) {
    throw new HttpError(409, "WAITING_FOR_ACTIVE_TURN", "已排队，等待当前轮结束");
  }
  if (waitForTurn && !queueStart) {
    throw new HttpError(503, "WAITING_FOR_NATIVE_OWNER", "等待原会话确认轮次状态");
  }
  return queueStart;
}

function sessionProjection(registry, metadata, aliases, holdSessionWrites, deliveries, catalogs) {
  return async (session, deadline) => {
    const { workspace, platformTitle, cleanedFirstPrompt, accountRef: nativeAccountRef, modelSettings, slashCatalogProfile, sessionContext, steerConfigured, steerSupported, steerOwnerOffline, immediateIdle, idleQueueStart, canInterruptTurn, ...publicSession } = session;
    const rawWorkspace = workspace ?? publicSession.cwd;
    const { workTitle, fields } = metadata?.(session) ?? {};
    const customAlias = aliases.get(session.id);
    const platform = registry.get(session.agent);
    const policy = platform.capabilities;
    const accountRef = nativeAccountRef === platform.account?.ref ? nativeAccountRef : null;
    const nativeTitle = policy.preferSessionTitle ? session.title : platformTitle;
    const displayTitle = customAlias || nativeTitle || workTitle || cleanedFirstPrompt || session.title;
    const writable = session.writable && !holdSessionWrites;
    const queueSupport = () => runningQueueSupport(platform, splitSessionKey(session.id)?.id, session);
    const acceptsRunningQueue = writable && !policy.batchQueuedTextAtTurnEnd &&
      (deadline === undefined || session.acceptsRunningQueue !== undefined
        ? await queueSupport().catch(() => undefined)
        : (await readDirectoryBefore(queueSupport, deadline))?.value);
    const capabilities = ["read", "observe", ...(writable ? ["send"] : []),
      ...(writable && Object.values(policy.turnActions ?? {}).includes(true) ? ["turnActions"] : []),
      ...(writable && steerSupported ? ["steer"] : []),
      ...(writable && canInterruptTurn ? ["interruptTurn"] : []),
      ...(writable && deliveries?.hasCancelableQueue?.(session.id, Boolean(platform.session.cancelNativeQueued)) ? ["cancelQueued"] : []),
      ...(writable && policy.emergencyStop ? ["emergencyStop"] : []),
      ...(policy.canArchive && session.canArchive !== false ? (session.archived ? ["unarchive"] : ["archive"]) : []),
      ...(modelSettings ? ["modelSettings"] : []),
      ...(accountRef ? ["accountQuota"] : []),
      ...(platform.telemetry?.supported ? ["sessionContext", "sessionTelemetry"] : sessionContext ? ["sessionContext"] : [])];
    return {
      ...(!session.sessionKind ? sessionFamily(session.id) : {}), ...publicSession, writable, title: displayTitle, displayTitle,
      ...(nativeTitle ? { platformTitle: nativeTitle } : {}), ...(customAlias ? { customAlias } : {}),
      timestampMs: Date.parse(session.updatedAt), capabilities, acceptsRunningQueue,
      ...platformDescriptor(platform, accountRef),
      ...(catalogs && { slashCatalogRevision: catalogs.hint(session).slashCatalogRevision }),
      sendModes: projectSendModes(writable, capabilities, session.status, session.currentTurnId, {
        immediate: steerConfigured, steerOwnerOffline, immediateIdle, idleQueueStart,
        acceptsRunningQueue,
      }),
      ...fields,
      ...(typeof rawWorkspace === "string" && rawWorkspace ? { [sessionSearchWorkspace]: rawWorkspace } : {}),
    };
  };
}

export function createCoordination({ registry, catalogs, projectContext, pins, deliveries, files, hidden, customAliases = {}, defaultWorkspaces = [], holdSessionWrites = false }) {
  const aliases = new Map(Object.entries(customAliases));
  async function projectSessions(sessions, metadata, includeCatalog = true, deadline) {
    if (metadata === undefined) metadata = projectContext?.metadata(await projectContext.snapshot());
    const project = sessionProjection(registry, metadata, aliases, holdSessionWrites, deliveries, includeCatalog ? catalogs : undefined);
    const rows = await Promise.all(sessions.map(session => project(session, deadline)));
    for (const row of rows) if (richMessageSource(row.id)) {
      for (const field of ["preview", "title", "platformTitle", "displayTitle", "headline"]) {
        if (row[field]) row[field] = safeDisplay(row[field]);
      }
      if (row.goal && typeof row.goal === "object") row.goal = safeCopies(row.goal);
      if (Array.isArray(row.pastGoals) && row.pastGoals.length) row.pastGoals = safeCopies(row.pastGoals);
    }
    return rows;
  }
  const projectExecution = sessionProjection(registry, undefined, aliases, holdSessionWrites, deliveries, catalogs);
  const projectHistory = sessionProjection(registry, undefined, aliases, holdSessionWrites, deliveries);
  async function describeSession(raw, nativeId, includeProject = false, active = true) {
    const session = includeProject ? (await projectSessions([raw]))[0] : await projectExecution(raw);
    if (!includeProject && richMessageSource(session.id)) {
      if (session.goal && typeof session.goal === "object") session.goal = safeCopies(session.goal);
      if (Array.isArray(session.pastGoals) && session.pastGoals.length) session.pastGoals = safeCopies(session.pastGoals);
    }
    return { ...session, ...catalogs?.hint(raw, active), sessionKey: session.id, platform: session.agent, nativeId,
      cwd: raw.workspace ?? raw.cwd ?? null, currentTurnId: session.currentTurnId ?? null,
      archived: session.archived === true, model: raw.model ?? raw.modelId ?? null };
  }
  function resolvePeer(key) {
    const peer = registry.parse(key);
    if (!peer) {
      throw new HttpError(404, "SESSION_NOT_FOUND", "会话不可用");
    }
    return { adapter: peer.platform.session, ...peer };
  }

  async function readSessionSources(agent, limit, query = {}, deadline) {
    if (agent !== "all" && !registry.get(agent)?.session) {
      throw new HttpError(400, "UNKNOWN_AGENT", "请选择支持的会话来源");
    }
    // The catalogue sends explicit false flags while the project timeline omits them.
    const filters = Object.entries(query).filter(([key, value]) =>
      value !== undefined && !(value === false && ["includeExec", "includeSubagents"].includes(key)))
      .sort(([a], [b]) => a.localeCompare(b));
    // Share platform directory snapshots across /api/agents/sessions, /api/runtime/v1/sessions,
    // /api/timeline, /api/agents/session-groups, and /api/workbench/projects regardless of requested
    // agent="all" vs single-agent or smaller limit slices.
    const snapshot = (source, scan) => directorySnapshot(registry, JSON.stringify([source, filters]), scan,
      { liveInspection: agent !== "all" || query.parentSessionId !== undefined, limit, deadline });
    if (query.parentSessionId !== undefined) {
      const parent = splitSessionKey(query.parentSessionId);
      if (!parent) throw new HttpError(400, "INVALID_SESSION", "父会话编号格式有误");
      if (agent !== "all" && agent !== parent.platform) return { rows: [], missingPlatforms: new Set() };
      const session = registry.get(parent.platform)?.session;
      const rows = session?.listSubagents ? await snapshot(parent.platform, () => session.listSubagents(limit, query)) : [];
      return { rows, missingPlatforms: new Set() };
    }
    const listPlatform = ({ id, session }) => snapshot(id, () => session.list(limit, query));
    if (agent !== "all") {
      const port = registry.get(agent);
      if (query.archivedOnly && port.capabilities?.canArchive !== true) return { rows: [], missingPlatforms: new Set() };
      return { rows: await listPlatform(port), missingPlatforms: new Set() };
    }
    const platforms = [...registry.values()].filter(port => !query.archivedOnly || port.capabilities?.canArchive === true);
    const results = await Promise.allSettled(platforms.map(listPlatform));
    const rows = [], missingPlatforms = new Set();
    for (const [index, result] of results.entries()) {
      if (result.status === "fulfilled" && result.value) rows.push(...result.value);
      else missingPlatforms.add(platforms[index].id);
    }
    if (query.archivedOnly && platforms.length > 0 && missingPlatforms.size === platforms.length) {
      throw new HttpError(503, "ARCHIVED_SESSIONS_UNAVAILABLE", "无法读取已归档会话，请稍后重试");
    }
    return { rows, missingPlatforms };
  }
  async function readSessions(agent, limit, query) {
    return (await readSessionSources(agent, limit, query)).rows;
  }
  async function rawSession(key) {
    const { adapter, id } = resolvePeer(key);
    return adapter.describe(id);
  }

  const pinWrites = new Map();
  function localPins() {
    return [...(pins?.snapshot() ?? [])].filter(([key]) => {
      const peer = registry.parse(key);
      return !peer?.platform.session.ownsNativePin?.(peer.id);
    });
  }

  async function pinSnapshot(agent, strict = false, read = port => port.session.pinnedSessions?.()) {
    const ports = agent === "all" ? registry.values() : [registry.get(agent)].filter(Boolean);
    const native = await Promise.allSettled([...ports].map(read));
    if (strict && native.some(row => row.status === "rejected")) throw new HttpError(503, "PIN_UNAVAILABLE", "暂时无法核对原生置顶状态");
    const selected = new Map();
    for (const result of native) {
      if (result.status === "fulfilled") for (const key of result.value ?? []) {
        selected.set(key, { pinned: true, pinnedAt: null, pinSource: "native" });
      }
    }
    for (const [key, pin] of localPins()) selected.set(key, pin);
    return selected;
  }

  function pinPeer(encoded) {
    let decoded;
    try { decoded = decodeURIComponent(encoded); }
    catch { throw new HttpError(400, "INVALID_SESSION", "会话编号格式有误"); }
    const peer = resolvePeer(decoded);
    return { ...peer, key: peer.platform.id + ":" + peer.id };
  }

  async function visiblePinTarget({ adapter, id, key }) {
    const session = await adapter.describe(id);
    if (!session || session.archived || hidden?.has(key)) throw new HttpError(404, "SESSION_NOT_FOUND", "会话不可用");
    return session;
  }

  function pinFact(snapshot, key) {
    return snapshot.get(key) ?? { pinned: false, pinnedAt: null, pinSource: "none" };
  }

  const groupRead = groupOverviewReads({
    platforms: () => registry.values(), localPins, hidden, running,
    member: async (key, signal) => {
      const { adapter, id } = resolvePeer(key);
      const query = {includeSubagents:true};
      const row = adapter.directoryMember ? await adapter.directoryMember(id, query, {overview:true,signal}) :
        await adapter.describe(id,{signal});
      if (row && matchesSessionFamily(row,query)) return row;
    },
    metadata: async () => projectContext?.metadata(await projectContext.snapshot()),
    project: async (row, metadata) => {
      if (metadata?.inArchivedProject?.(row)) return;
      const [session] = await projectSessions([row],metadata ?? (() => ({})));
      if (pins && !holdSessionWrites) session.capabilities.push("pin");
      return session;
    },
    progress: async (row, signal) => {
      const {platform,id} = resolvePeer(row.id);
      const trace = await platform.session.progress?.(id,row,{signal});
      const facts = buildProgress(row,trace,undefined,platform.capabilities);
      return {...progressPulse(facts), ...(facts?.pendingApproval && {pendingApproval:facts.pendingApproval}),
        ...(facts?.goal && {goal:facts.goal})};
    },
  });
  async function groupMembers(assigned, pending) {
    const assignedKeys = new Set(assigned);
    const key = JSON.stringify(["group-overview", [...assignedKeys].sort(), [...pending].sort()]);
    return directorySnapshot(registry,key,() => groupRead(assignedKeys,pending), {cacheMs:0, copy:page=>page});
  }

  async function enrichGroupActivity(rows, assigned) {
    const active = rows.filter(row => running(row) && (row.pinned || assigned.has(row.id)));
    for (let i = 0; i < active.length; i += 6) await Promise.all(active.slice(i, i + 6).map(async row => {
      const { platform, id } = resolvePeer(row.id);
      const facts = await observeProgress(platform, id, row).catch(() => undefined);
      if (!facts) return;
      Object.assign(row, progressPulse(facts));
      if (facts.pendingApproval) row.pendingApproval = facts.pendingApproval;
      if (facts.goal) row.goal = facts.goal;
    }));
  }

  async function projectDirectory(agent, limit, query = {}, groupMemberIds, relatedIds = new Set(), deadline) {
    const groupMembers = new Set(groupMemberIds);
    const unavailablePins = new Set();
    const readPins = deadline === undefined ? undefined : async port => {
      if (!port.session.pinnedSessions) return;
      const observed = await readDirectoryBefore(() => port.session.pinnedSessions(), deadline);
      if (!observed) unavailablePins.add(port.id);
      return observed?.value;
    };
    const projectRead = deadline === undefined
      ? projectContext?.snapshot()
      : readDirectoryBefore(() => projectContext?.snapshot(), deadline).then(result => result?.value);
    const [{ rows, missingPlatforms }, state, pinState] = await Promise.all([
      readSessionSources(agent, limit, query, deadline), projectRead, pinSnapshot(agent, false, readPins),
    ]);
    const archivedOnly = query?.archivedOnly === true;
    const projectUnavailable = deadline !== undefined && Boolean(projectContext) && !state;
    const metadata = state ? projectContext.metadata(state) : projectUnavailable ? () => ({}) : undefined;
    const excluded = archivedOnly ? undefined : metadata?.inArchivedProject;
    const candidates = new Map(rows.map(row => [row.id, row]));
    // Native lists are sliced before mobile project visibility is known. Refill
    // only a full, affected source. Keep the shared native snapshot unfiltered.
    if (excluded) await Promise.all([...Map.groupBy(rows, row => row.agent)].map(async ([source, page]) => {
      let size = limit;
      while (page.length >= size && page.filter(row => !excluded(row)).length < limit) {
        size *= 2;
        const more = await readSessionSources(source, size, query, deadline).catch(() => undefined);
        if (!more?.rows) { missingPlatforms.add(source); break; }
        page = more.rows;
        for (const row of page.filter(row => !excluded(row)).slice(0, limit)) candidates.set(row.id, row);
      }
    }));
    const incompleteMembers = new Set();
    const enrichmentDeadline = deadline === undefined ? undefined : deadline + 250;
    if (!archivedOnly) {
      const bindings = state?.sessionProjectBindings ?? state?.bindings ?? [];
      const known = new Set([...relatedIds, ...groupMembers, ...(state?.manual?.keys() ?? []), ...bindings.map(row => row.sessionId)]);
      for (const [key, value] of pinState) if (value.pinned) known.add(key);
      const counts = Map.groupBy([...candidates.values()], row => row.agent);
      const extra = await Promise.allSettled([...known].map(async key => {
        const platform = splitSessionKey(key)?.platform;
        if (candidates.has(key) || hidden?.has(key) || (agent !== "all" && platform !== agent) ||
            (deadline !== undefined && missingPlatforms.has(platform))) return;
        if (!groupMembers.has(key) && !relatedIds.has(key) && !pinState.get(key)?.pinned && (counts.get(platform)?.length ?? 0) < limit) return;
        const peer = resolvePeer(key);
        if (!peer.adapter.directoryMember) return;
        if (enrichmentDeadline === undefined) return peer.adapter.directoryMember(peer.id, query);
        const observed = await readDirectoryBefore(async () => {
          try { return await peer.adapter.directoryMember(peer.id, query); }
          catch (error) { if (error?.status !== 404) throw error; }
        }, enrichmentDeadline);
        if (!observed) incompleteMembers.add(platform);
        return observed?.value;
      }));
      for (const result of extra) {
        if (result.status === "fulfilled" && result.value) candidates.set(result.value.id, result.value);
      }
    }
    const visible = archivedOnly
      ? [...candidates.values()]
          .filter(row => (row.archived === true || Boolean(hidden?.has(row.id))) && matchesSessionFamily(row, query))
          .map(row => row.archived === true ? row : { ...row, archived: true })
      : [...candidates.values()].filter(row => !row.archived && !hidden?.has(row.id) && !excluded?.(row) && matchesSessionFamily(row, query));
    const sessions = await projectSessions(visible, metadata, true, enrichmentDeadline);
    for (const session of sessions) {
      Object.assign(session, archivedOnly ? { pinned: false, pinnedAt: null, pinSource: "none" } : pinFact(pinState, session.id));
      if (!archivedOnly && pins && !holdSessionWrites) session.capabilities.push("pin");
    }
    if (groupMemberIds) await enrichGroupActivity(sessions, groupMembers);
    if (deadline !== undefined) {
      for (const platform of unavailablePins) missingPlatforms.add(platform);
      for (const platform of incompleteMembers) missingPlatforms.add(platform);
    }
    return { sessions, state, missingPlatforms, projectUnavailable };
  }

  async function observeProgress(platform, id, session, live) {
    const trace = running(session) || session?.extensions?.backgroundActive || session?.goal || session?.pastGoals?.length || session?.checkIdleProgress
      ? await Promise.resolve().then(() => platform.session.progress?.(id, session)).catch(() => undefined)
      : undefined;
    return buildProgress(session, trace, live, platform.capabilities);
  }
  async function attachProgressPulses(sessions, deadline) {
    const active = sessions.filter(running);
    for (let i = 0; i < active.length; i += 6) await Promise.all(active.slice(i, i + 6).map(async session => {
      const { platform, id } = resolvePeer(session.id);
      const read = () => observeProgress(platform, id, session);
      if (deadline === undefined) Object.assign(session, progressPulse(await read()));
      else {
        const observed = await readDirectoryBefore(read, deadline);
        if (observed) Object.assign(session, progressPulse(observed.value));
      }
    }));
  }
  const validateWork = projectContext?.validateWork ?? (() => {
    throw new HttpError(503, "PROJECT_STATE_UNAVAILABLE", "正等待项目状态回读");
  });
  function formatRecalledInput(sessionKey, entry, source) {
    if (!entry) return undefined;
    const text = typeof entry.text === "string" ? entry.text : "";
    const attachmentIds = Array.isArray(entry.attachmentIds)
      ? entry.attachmentIds.filter(id => typeof id === "string" && id)
      : [];
    let attachments = [];
    if (attachmentIds.length && files?.resolve) {
      try { attachments = attachmentSummaries(files.resolve(attachmentIds, sessionKey)); }
      catch { attachments = []; }
    }
    if (!attachments.length && Array.isArray(entry.attachments) && entry.attachments.length) {
      attachments = entry.attachments;
    }
    if (!text.trim() && !attachments.length && !attachmentIds.length) return undefined;
    return {
      source,
      ...(entry.operationId ? { operationId: entry.operationId } : {}),
      ...(entry.reference ? { reference: entry.reference } : {}),
      text,
      ...(source === "queued" || attachmentIds.length ? { attachmentIds } : {}),
      ...(attachments.length ? { attachments } : {}),
    };
  }
  async function recallTurnFromHistory(adapter, id, turnId) {
    if (!turnId) return undefined;
    if (typeof adapter.recallTurnInput === "function") {
      const direct = await Promise.resolve().then(() => adapter.recallTurnInput(id, turnId)).catch(() => undefined);
      if (direct) return direct;
    }
    if (typeof adapter.page === "function") {
      const page = await Promise.resolve().then(() => adapter.page(id, null, 20)).catch(() => undefined);
      const matched = (page?.messages ?? []).filter(msg => msg?.role === "user" && msg?.turnId === turnId);
      if (matched.length) {
        const text = matched.map(msg => typeof msg.text === "string" ? msg.text : "").filter(Boolean).join("\n\n");
        const attachments = matched.flatMap(msg => Array.isArray(msg.attachments) ? msg.attachments : []);
        const attachmentIds = attachments.map(item => item?.id).filter(itemId => typeof itemId === "string" && itemId);
        if (text.trim() || attachments.length || attachmentIds.length) {
          return { text, attachmentIds, attachments };
        }
      }
    }
    return undefined;
  }

  return {
    validateWork, readSessions, projectSessions, projectDirectory, groupMembers, rawSession, formatRecalledInput,
    async sourceProjectId(key) {
      if (!projectContext) return;
      // Optional provenance must not turn a slow project service into a
      // blocking dependency for durable handoff.
      const result = await readDirectoryBefore(async () =>
        projectContext.classify(await rawSession(key)), performance.now() + 150);
      return result?.value?.projectId ?? undefined;
    },
    invalidateDirectory() { invalidateDirectory(registry); },
    async readPin(encoded, strict = false) {
      const peer = pinPeer(encoded);
      await visiblePinTarget(peer);
      return { sessionId: peer.key, ...pinFact(await pinSnapshot(peer.platform.id, strict), peer.key),
        canPin: Boolean(pins && !holdSessionWrites) };
    },
    async setPin(encoded, input) {
      if (!pins || holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
      const peer = pinPeer(encoded);
      const { key, id, adapter } = peer;
      const prior = pins.replay(key, input ?? {});
      if (prior) return prior;
      await visiblePinTarget(peer);
      const { pinned, operationId } = input;
      const pending = pinWrites.get(operationId);
      if (pending) {
        if (pending.key !== key || pending.pinned !== pinned) {
          throw new HttpError(409, "OP_CONFLICT", "此操作编号已用于其他置顶决定");
        }
        return { ...await pending.result, replayed: true };
      }
      const replay = pins.replay(key, input);
      if (replay) return replay;
      if (!adapter.ownsNativePin?.(id)) {
        const result = pins.commit(key, input);
        invalidateDirectory(registry);
        return result;
      }
      const result = directoryWrite(registry, adapter.setPinned(id, pinned)
        .then(() => pins.commit(key, input, "native")));
      pinWrites.set(operationId, { key, pinned, result });
      try { return await result; }
      finally { pinWrites.delete(operationId); }
    },
    async listPage(agent, limit, query, projectId, { offset = 0, q = "", updatedAfterMs, hotAfterMs, signal,
      directoryOnly = false, foreground = false } = {}) {
      // Read past the page boundary so that a full source slice never masquerades as a final page.
      const windowEnd = Math.min(offset + 500, 10001);
      const fetchLimit = directoryOnly && q ? windowEnd + 1 :
        q || offset > 0 || limit > 60 ? Math.max(300, offset + limit + 1) : 100;
      // Local archives are removed after the adapters have sliced their results.
      const deadline = foreground ? performance.now() + 1200 : undefined;
      const { sessions, state, missingPlatforms, projectUnavailable } = await projectDirectory(
        agent, fetchLimit + (hidden?.size ?? 0), query, undefined, undefined, deadline);
      const incomplete = missingPlatforms.size > 0 || projectUnavailable;
      const missing = missingPlatforms.size ? { missingPlatforms: [...missingPlatforms].sort() } : {};
      const archivedOnly = query?.archivedOnly === true;
      const sorted = sessions.filter(row => projectId === undefined || row.projectId === projectId)
        .sort(archivedOnly
          ? (a, b) => (b.archivedAt ?? b.updatedAt ?? "").localeCompare(a.archivedAt ?? a.updatedAt ?? "") ||
              b.updatedAt.localeCompare(a.updatedAt) || a.id.localeCompare(b.id)
          : (a, b) => Number(b.pinned) - Number(a.pinned) ||
              (b.pinnedAt ?? "").localeCompare(a.pinnedAt ?? "") ||
              b.updatedAt.localeCompare(a.updatedAt) || a.id.localeCompare(b.id));
      if (directoryOnly && q) {
        // Offset counts inspected directory entries, including misses. Do not open
        // per-session histories merely because a second PC is present in a picker.
        const matches = [];
        let cursor = offset;
        while (cursor < sorted.length && cursor < windowEnd && matches.length < limit) {
          const row = sorted[cursor++];
          const hit = matchSessionHeader(row, q);
          if (hit) matches.push({ ...row, searchMatchedIn: hit.matchedIn,
            ...(hit.snippet && {searchSnippet:hit.snippet}) });
        }
        const hasMore = !incomplete && cursor < sorted.length && cursor <= 10000;
        return { sessions:matches, offset, limit, query:q, scope:"directory", hasMore,
          ...(hasMore && {nextOffset:cursor}), projectRevision:state?.projectRevision,
          partial:true, ...missing, apmStale:Boolean(state?.stale) };
      }
      const baseMatched = q
        ? await searchDirectorySessions(sorted, q, { peerFor: (id) => this.peer(id), sanitize: true, signal })
        : sorted;
      const platformCounts = !q && !archivedOnly
        ? Object.fromEntries(
            baseMatched.reduce((acc, row) => {
              if (row?.agent) acc.set(row.agent, (acc.get(row.agent) ?? 0) + 1);
              return acc;
            }, new Map())
          )
        : undefined;
      let matched = baseMatched;
      let olderCount = 0;
      if (updatedAfterMs && !q) {
        matched = [];
        for (const row of baseMatched) {
          const ts = Date.parse(row.updatedAt);
          const keep = row.pinned || running(row) || !Number.isFinite(ts) || ts >= updatedAfterMs;
          if (keep) matched.push(row);
          else olderCount++;
        }
      }
      const total = matched.length;
      const sliced = matched.slice(offset, offset + limit);
      if (!archivedOnly) await attachProgressPulses(sliced, foreground ? performance.now() + 150 : undefined);
      const visible = (hotAfterMs && !q) ? sliced.map(row => {
        const ts = Date.parse(row.updatedAt);
        if (row.pinned || running(row) || !Number.isFinite(ts) || ts >= hotAfterMs) return row;
        const { preview: _p, cleanedFirstPrompt: _cfp, goal: _g, pastGoals: _pg, ...slim } = row;
        return { ...slim, preview: "", loadTier: "warm" };
      }) : sliced;
      return {
        sessions: visible,
        total,
        ...(platformCounts ? { platformCounts } : {}),
        offset,
        limit,
        hasMore: !incomplete && (offset + visible.length < total || olderCount > 0),
        ...(!incomplete && olderCount > 0 ? { olderCount } : {}),
        ...(updatedAfterMs ? { updatedAfterMs } : {}),
        ...(q ? { query: q } : {}),
        projectRevision: state?.projectRevision,
        partial: true,
        ...missing,
        apmStale: projectUnavailable || Boolean(state?.stale),
      };
    },
    async list(agent, limit, query) { return (await this.listPage(agent, limit, query)).sessions; },
    async runtimeListPage(agent, limit, query, { offset = 0, q = "", updatedAfterMs, hotAfterMs, signal } = {}) {
      const archivedOnly = query?.archivedOnly === true;
      const fetchLimit = q || offset > 0 || limit > 60 ? Math.max(300, offset + limit + 1) : 100;
      const rows = (await readSessions(agent, fetchLimit + (hidden?.size ?? 0), query))
        .filter(row => archivedOnly ? (row.archived === true || Boolean(hidden?.has(row.id))) : (!row.archived && !hidden?.has(row.id)))
        .sort(archivedOnly
          ? (a, b) => (b.archivedAt ?? b.updatedAt ?? "").localeCompare(a.archivedAt ?? a.updatedAt ?? "") ||
              b.updatedAt.localeCompare(a.updatedAt) || a.id.localeCompare(b.id)
          : (a, b) => b.updatedAt.localeCompare(a.updatedAt) || a.id.localeCompare(b.id));
      const described = await Promise.all(rows.map(session => describeSession(session, registry.parse(session.id)?.id, false, false)));
      const baseMatched = q
        ? await searchDirectorySessions(described, q, { peerFor: (id) => this.peer(id), sanitize: false, signal })
        : described;
      let matched = baseMatched;
      let olderCount = 0;
      if (updatedAfterMs && !q) {
        matched = [];
        for (const row of baseMatched) {
          const ts = Date.parse(row.updatedAt);
          const keep = running(row) || !Number.isFinite(ts) || ts >= updatedAfterMs;
          if (keep) matched.push(row);
          else olderCount++;
        }
      }
      const total = matched.length;
      const sliced = matched.slice(offset, offset + limit);
      if (!archivedOnly) await attachProgressPulses(sliced);
      const sessions = (hotAfterMs && !q) ? sliced.map(row => {
        const ts = Date.parse(row.updatedAt);
        if (running(row) || !Number.isFinite(ts) || ts >= hotAfterMs) return row;
        const { preview: _p, cleanedFirstPrompt: _cfp, goal: _g, pastGoals: _pg, ...slim } = row;
        return { ...slim, preview: "", loadTier: "warm" };
      }) : sliced;
      return {
        sessions,
        total,
        offset,
        limit,
        hasMore: offset + sessions.length < total || olderCount > 0,
        ...(olderCount > 0 ? { olderCount } : {}),
        ...(updatedAfterMs ? { updatedAfterMs } : {}),
        ...(q ? { query: q } : {}),
      };
    },
    async runtimeList(agent, limit, query) { return (await this.runtimeListPage(agent, limit, query)).sessions; },
    async workspaces({ includeProject = true } = {}) {
      const registered = includeProject ? await projectContext?.workspaces() ?? [] : [];
      const candidates = [
        ...registered,
        ...defaultWorkspaces,
        ...[...registry.values()].flatMap(({ session }) => session.workspaces?.() ?? []),
      ];
      const seen = new Set();
      const out = [];
      const cleanPath = (value) => value.trim().replace(/^\\\\\?\\/, "").replace(/^\/\/\?\//, "");
      for (const raw of candidates) {
        if (typeof raw !== "string" || !raw.trim()) continue;
        const stripped = cleanPath(raw);
        if (!stripped) continue;
        const normalized = resolve(stripped);
        const key = workspaceKey(normalized);
        if (!key || seen.has(key)) continue;
        try {
          if ((await stat(normalized)).isDirectory()) {
            seen.add(key);
            out.push(normalized.replaceAll("\\", "/"));
          }
        } catch { /* skip missing paths */ }
        if (out.length >= Math.max(16,registered.length)) break;
      }
      return out;
    },
    createSession(input, provision, sourceSettings) {
      return directoryWrite(registry, createSession({
        registry, aliases,
        sendFirst: (key, message) => this.peer(key).send(message),
        projectSession: async (session) => (await projectSessions([session]))[0],
      }, input, provision, sourceSettings));
    },
    peer(key) {
      const { adapter, platform, id } = resolvePeer(key);
      const policy = platform.capabilities;
      const control = adapter.turnControl?.has(id) ? adapter.turnControl : undefined;
      const unavailable = () => Object.assign(new HttpError(409, "STEER_UNAVAILABLE", "此会话暂时无法即时发送"), { deliveryRejected: true });
      async function goalCapability(session, options) {
        if (holdSessionWrites || !session.writable || session.archived || hidden?.has(key) ||
            !adapter.canClearGoal || !adapter.clearGoal) return false;
        try {
          const probe = adapter.canClearGoal(id, options);
          return (options?.browsing ? await Promise.race([probe, delay(40, false, { ref: false })]) : await probe) === true;
        }
        catch { return false; }
      }
      async function withGoalCapability(session, canClearGoal = undefined) {
        canClearGoal ??= await goalCapability(session);
        return { ...session, canClearGoal, capabilities: canClearGoal ? [...session.capabilities, "clearGoal"] : session.capabilities };
      }
      async function idleSession() {
        const raw = await adapter.describe(id, { fresh: true });
        const session = await projectExecution(raw);
        if (!session.writable) throw new HttpError(409, "SESSION_READ_ONLY", "当前会话暂可阅读");
        if (session.currentTurnId || ["running", "streaming", "in_progress"].includes(session.status)) {
          throw Object.assign(new HttpError(409, "TURN_CHANGED", "原会话已开始新一轮，请刷新后选择发送方式"), { deliveryRejected: true });
        }
        const immediate = session.sendModes.immediate;
        if (!immediate.available || immediate.target !== "new_turn") throw unavailable();
        return raw;
      }
      function buildQueuePath({ clientOpId, text, work, attachmentIds = [], mode }) {
        const desktopMedia = attachmentIds.length > 0 && policy.attachmentMode === "local_path";
        const tracked = mode === "queue";
        return {
          canReconcile: adapter.canReconcile?.(id, tracked),
          expectedText: tracked && !desktopMedia ? text : undefined,
          validate: async (profile, facts) => {
            const items = attachmentIds.length ? files.resolve(attachmentIds, key) : [];
            const fallback = desktopMedia ? filePrompt(text, items) : text;
            if (desktopMedia) await facts.expectText(fallback);
            const prepared = await adapter.prepareSend?.(id, { ...facts, operationId: clientOpId, attachments: items });
            let idleQueue = false;
            if (mode === "queue") {
              const ahead = deliveries.queueHead(key, clientOpId);
              if (ahead) throw Object.assign(new HttpError(409, "WAITING_FOR_QUEUE_HEAD", "等待前一条消息核对"), { waitingAhead: ahead });
              idleQueue = await idleForQueuedDelivery(platform, id, prepared, facts);
            }
            let selection;
            try { selection = await adapter.validateSend(id, profile, prepared, { mode }); }
            catch (error) {
              if (mode === "queue" && policy.isTransientError?.(error)) throw new HttpError(503, "WAITING_FOR_NATIVE_OWNER", "等待原会话连接恢复");
              throw error;
            }
            if (work) await validateWork(work);
            const images = desktopMedia ? await adapter.prepareImages?.(id, items, selection) : undefined;
            return { selection, items, idleQueue, ...deliveryInput(text, items, fallback, images),
              observationOffset: mode === "queue" ? await adapter.deliveryOffset?.(id, selection) : undefined };
          },
          dispatch: ({ selection, items, transport, nativeParts }, combined) => {
            const reference = deliveries.get(clientOpId)?.reference;
            if (desktopMedia) files.rememberDesktop(key, transport, text, items, nativeParts.length ? reference : undefined);
            return adapter.send(id, combined ?? transport, clientOpId, reference, items, tracked, mode, selection, nativeParts);
          },
        };
      }
      return {
        attachmentMode: policy.attachmentMode,
        attachmentUnavailableMessage: policy.attachmentUnavailableMessage,
        forceQueue: policy.forceQueue,
        maxStreamIntervalMs: adapter.maxStreamIntervalMs,
        async clearGoal() {
          const raw = await adapter.describe(id, { fresh: true });
          if (!(await goalCapability(raw))) throw new HttpError(409, "GOAL_CLEAR_UNAVAILABLE", "当前会话无法清除目标");
          const result = await directoryWrite(registry, adapter.clearGoal(id));
          if (result?.cleared !== true || result.goal !== null) {
            throw new HttpError(502, "GOAL_CLEAR_UNCONFIRMED", "尚未收到原生目标清除回执，请刷新会话核对");
          }
          return { cleared: true, goal: null };
        },
        turnAction: adapter.turnAction && (input => directoryWrite(registry, adapter.turnAction(id, input))),
        readStudioConfig: adapter.readStudioConfig?.bind(adapter, id),
        patchStudioConfig: adapter.patchStudioConfig && (input => directoryWrite(registry, adapter.patchStudioConfig(id, input))),
        async readerAccess() {
          const session = await projectExecution(await adapter.describe(id,{fresh:true}));
          return { id:session.id, archived:session.archived, readable:session.capabilities?.includes("read") === true };
        },
        async describe({ includeProject = false, fresh = false, preserveReplyOrder = false } = {}) {
          const session = await describeSession(await adapter.describe(id, { fresh, preserveReplyOrder }), id, includeProject);
          if (running(session)) Object.assign(session, progressPulse(await observeProgress(platform, id, session)));
          return withGoalCapability(session);
        },
        async status({ readProgress = (_session, read) => read() } = {}) {
          const raw = await adapter.describe(id, { preserveReplyOrder: true });
          const session = await withGoalCapability(await describeSession(raw, id));
          const report = adapter.statusProgress && await readProgress(session, async () => ({
            progress: await adapter.statusProgress(id, raw),
          }));
          const progress = report?.progress;
          return {
            ...(adapter.statusProgress && !report ? { progressUnavailable: true } : {}),
            sessionKey: key, slashCatalogRevision: session.slashCatalogRevision, slashCatalog: session.slashCatalog,
            status: session.status, writable: session.writable, currentTurnId: session.currentTurnId, canClearGoal: session.canClearGoal,
            lastEventAt: progress?.lastEventAt ?? raw.lastEventAt ?? session.updatedAt,
            waitReason: progress?.waitReason ?? raw.waitReason,
            pendingApproval: progress?.pendingApproval ?? raw.pendingApproval,
            activeStepStartedAt: progress?.activeStepStartedAt ?? raw.activeStepStartedAt,
            headline: progress?.headline ?? raw.headline ?? (raw.extensions?.backgroundActive
              ? (Number.isSafeInteger(raw.extensions?.backgroundTaskCount) && raw.extensions.backgroundTaskCount > 0
                ? "后台 " + raw.extensions.backgroundTaskCount + " 个任务进行中"
                : "后台任务进行中")
              : undefined),
            ...(raw.goal ? { goal: raw.goal } : {}),
            ...(raw.pastGoals?.length ? { pastGoals: raw.pastGoals } : {}),
            extensions: raw.extensions,
            sendModes: session.sendModes, capabilities: session.capabilities };
        },
        activitySource: adapter.activitySource && (async (activityId, signal, execution) => {
          signal?.throwIfAborted();
          const source = await adapter.activitySource(id, activityId, signal, execution);
          signal?.throwIfAborted();
          return { ...source, session:await projectExecution(source.session), mediaWorkspace:source.session.workspace };
        }),
        activityDiff: adapter.activityDiff && (async (activityId, options, signal) => {
          signal?.throwIfAborted();
          return adapter.activityDiff(id, activityId, { ...options, signal });
        }),
        mediaSource: adapter.mediaSource && (async (messageId, signal) => {
          signal?.throwIfAborted();
          const source = await adapter.mediaSource(id, messageId, signal);
          signal?.throwIfAborted();
          return { ...source, session:await projectExecution(source.session), mediaWorkspace:source.session.workspace };
        }),
        searchMessages: adapter.searchMessages && ((query, options) => adapter.searchMessages(id, query, options)),
        async page(before, limit, { includeProject = true, signal } = {}) {
          signal?.throwIfAborted();
          const head = before == null;
          const readPage = adapter.page(id, before, limit);
          // Project labels are optional for a transcript. Keep null distinct from
          // undefined (which tells projectSessions to fetch the snapshot again).
          const wantsMetadata = head && includeProject && projectContext;
          const readMetadata = wantsMetadata ? Promise.race([
            Promise.resolve().then(() => projectContext.snapshot()).then(projectContext.metadata).catch(() => null),
            delay(120, null, { ref: false }),
          ]) : null;
          const [page, canClearGoal, metadata] = await Promise.all([
            readPage, head ? readPage.then(({ session }) => goalCapability(session, { browsing: true })) : false, readMetadata,
          ]);
          signal?.throwIfAborted();
          deliveries?.topology?.indexPage(key, page);
          const deadline = performance.now() + 40;
          const session = includeProject ? (await projectSessions([page.session], metadata, head, deadline))[0]
            : await (head ? projectExecution : projectHistory)(page.session, deadline);
          return { ...page, mediaWorkspace: page.session.workspace,
            session: { ...await withGoalCapability(session, canClearGoal),
              ...(wantsMetadata && !metadata && { projectMetadataPending: true }),
              ...(head && catalogs?.hint(page.session, true)) } };
        },
        async changes(after, signal) {
          signal?.throwIfAborted();
          const delta = await adapter.changes(id, after, signal);
          deliveries?.topology?.indexEvents(key, delta?.events);
          return delta;
        },
        validateCursor(after) { return adapter.validateCursor(id, after); },
        withRepairCursors(after, repairs) { return adapter.withRepairCursors?.(id, after, repairs) ?? after; },
        progress(session, live) { return observeProgress(platform, id, session, live); },
        tools(anchor) { return adapter.tools?.(id, anchor) ?? { availability: "unavailable", tools: [] }; },
        watchTurn() { return control?.watch?.(id); },
        activeTurn() { return control?.activeTurn(id); },
        steer({ operationId, expectedTurnId, text, attachmentIds = [], relation, requestedMode = "steer", fallbackToQueue = false, unpinnedImmediate = false }) {
          const start = !unpinnedImmediate && expectedTurnId === null;
          const desktopMedia = policy.attachmentMode === "local_path";
          const modelProfile = adapter.modelSettings?.deliveryProfile?.(id);
          const queueFallback = fallbackToQueue ? buildQueuePath({ clientOpId: operationId, text, attachmentIds, mode: "queue" }) : undefined;
          const retryDelays = [150, 350];
          const retryCodes = new Set(["TURN_CHANGED", "TURN_IDLE", "TURN_SYNCING"]);
          async function prepareIdleRoute(profile, facts, items, fallback) {
            const session = await idleSession();
            let selection;
            if (session.immediateIdle && control?.canStartIdle?.(id)) {
              selection = await control.prepareIdle?.(id, profile);
            }
            if (!selection) {
              const prepared = await adapter.prepareSend?.(id, { ...facts, operationId, attachments: items });
              try { selection = await adapter.validateSend(id, profile, prepared); }
              catch (error) {
                if (error.code === "WAITING_FOR_NATIVE_OWNER") throw unavailable();
                throw error;
              }
              const images = desktopMedia && items.length ? await adapter.prepareImages?.(id, items, selection) : undefined;
              const observationOffset = await adapter.deliveryOffset?.(id, selection);
              // Recheck after preparing the route and media, before claiming dispatch.
              await idleSession();
              return { routeKind: "idle", queuedStart: true, selection, items, ...deliveryInput(text, items, fallback, images), observationOffset };
            }
            const images = desktopMedia && items.length ? await control.prepareImages?.(id, items, selection, true) : undefined;
            const observationOffset = await adapter.deliveryOffset?.(id, selection);
            return { routeKind: "idle", queuedStart: false, selection, items, ...deliveryInput(text, items, fallback, images), observationOffset };
          }
          async function preparePinnedSteerRoute(turnId, profile, facts, items, fallback) {
            if (attachmentIds.length && !desktopMedia) {
              throw new HttpError(422, "ATTACHMENTS_UNAVAILABLE", "当前会话的即时引导不支持附件，请选择排队发送");
            }
            if (!control) throw unavailable();
            let selection;
            if (control.prepareSteer) {
              selection = await control.prepareSteer(id, turnId, {
                ...facts, operationId, profile, strictTurnPin: fallbackToQueue && Boolean(turnId),
              });
            }
            else if (await control.activeTurn(id) !== turnId) {
              throw Object.assign(new HttpError(409, "TURN_CHANGED", "原轮已变化，请刷新后选择发送方式"), { deliveryRejected: true });
            }
            const images = desktopMedia && items.length ? await control.prepareImages?.(id, items, selection, false) : undefined;
            return { routeKind: "steer", targetTurnId: turnId, selection, items, ...deliveryInput(text, items, fallback, images) };
          }
          async function dispatchIdleResult(plan, reference) {
            const { queuedStart, selection, items, transport, nativeParts, observationOffset } = plan;
            const result = await (queuedStart ? adapter.send(id, transport, operationId, reference, items, true, "queue", selection, nativeParts)
              : control.startIdle(id, transport, operationId, reference, selection, nativeParts));
            if (result?.applied || result?.idleStartUnconfirmed) return result;
            if (result?.turnId) return { ...result, applied: true };
            if (!queuedStart && result?.idleAdmissionConfirmed) {
              if (requestedMode === "immediate" && adapter.observe) {
                const settleDelays = [0, 80, 150, 250, 350];
                const createdAt = deliveries.get(operationId)?.createdAt;
                for (const waitMs of settleDelays) {
                  if (waitMs > 0) await delay(waitMs, undefined, { ref: false });
                  const fact = await Promise.resolve().then(() => adapter.observe(
                    id, operationId, reference, observationOffset, false, createdAt, result,
                  )).catch(() => undefined);
                  if (fact && ["applied", "completed"].includes(fact.state) &&
                      (fact.inputId || fact.turnId || fact.nativeRef)) {
                    return {
                      ...result,
                      ...(fact.state === "completed"
                        ? { completed: true, ...(fact.turnOutcome ? { turnOutcome: fact.turnOutcome } : {}),
                            ...(typeof fact.result === "string" ? { result: fact.result } : {}) }
                        : { applied: true }),
                      deferred: false,
                      startUnconfirmed: false,
                      ...(fact.inputId ? { inputId: fact.inputId } : {}),
                      ...(fact.turnId ? { turnId: fact.turnId } : {}),
                      ...(fact.nativeRef ? { ticket: fact.nativeRef } : {}),
                    };
                  }
                }
              }
              return result;
            }
            const current = await adapter.describe(id, { fresh: true }).catch(() => undefined);
            if (current && (current.currentTurnId || ["running", "streaming", "in_progress"].includes(current.status))) {
              const fact = await Promise.resolve().then(() => adapter.observe?.(id, operationId, reference, observationOffset,
                false, deliveries.get(operationId)?.createdAt, result)).catch(() => undefined);
              if (fact?.inputId && ["applied", "completed"].includes(fact.state) &&
                  (!current.currentTurnId || fact.turnId === current.currentTurnId)) {
                return { ...result, applied: true, deferred: false, inputId: fact.inputId, turnId: fact.turnId };
              }
              // The original intake accepted the request, but it cannot condition submission on idle.
              return { ...result, idleStartUnconfirmed: true };
            }
            return result;
          }
          async function prepareUnpinnedImmediate(profile, facts, items, fallback) {
            const raw = await adapter.describe(id, { fresh: true });
            const session = await projectExecution(raw);
            if (!session.writable) throw Object.assign(new HttpError(409, "SESSION_READ_ONLY", "当前会话暂可阅读"), { deliveryRejected: true });
            const isRunning = Boolean(session.currentTurnId || ["running", "streaming", "in_progress"].includes(session.status));
            if (isRunning) {
              const liveTurn = session.currentTurnId || (await control?.activeTurn(id).catch(() => null));
              if (!liveTurn) {
                throw Object.assign(new HttpError(409, "TURN_SYNCING", "原会话正在同步当前轮次"), { deliveryRejected: true });
              }
              if (!control || !session.capabilities.includes("steer")) {
                throw Object.assign(unavailable(), { deliveryRejected: true });
              }
              return preparePinnedSteerRoute(liveTurn, profile, facts, items, fallback);
            }
            return prepareIdleRoute(profile, facts, items, fallback);
          }
          return directoryWrite(registry, deliveries.send(key, operationId, text, async (profile, facts) => {
            const items = attachmentIds.length ? files.resolve(attachmentIds, key) : [];
            const fallback = desktopMedia ? filePrompt(text, items) : text;
            if (desktopMedia && items.length) await facts.expectText(fallback);
            if (unpinnedImmediate) {
              let lastError;
              for (let attempt = 0; attempt <= retryDelays.length; attempt++) {
                try {
                  const plan = await prepareUnpinnedImmediate(profile, facts, items, fallback);
                  return { ...plan, retryProfile: profile, retryFacts: facts, retryItems: items, retryFallback: fallback };
                } catch (error) {
                  lastError = error;
                  const retryable = isPreDeliveryFallbackRejection(error, { duringDispatch: false, codes: retryCodes });
                  if (!retryable || attempt >= retryDelays.length) throw error;
                  await delay(retryDelays[attempt], undefined, { ref: false });
                }
              }
              throw lastError;
            }
            if (start) return prepareIdleRoute(profile, facts, items, fallback);
            return preparePinnedSteerRoute(expectedTurnId, profile, facts, items, fallback);
          }, async (plan) => {
            const reference = deliveries.get(operationId)?.reference;
            const executePlan = async (currentPlan) => {
              if (desktopMedia && currentPlan.items.length) {
                files.rememberDesktop(key, currentPlan.transport, text, currentPlan.items, currentPlan.nativeParts.length ? reference : undefined);
              }
              if (currentPlan.routeKind === "steer") {
                return control.steer(id, currentPlan.targetTurnId, currentPlan.transport, operationId, reference, currentPlan.selection, currentPlan.nativeParts);
              }
              return dispatchIdleResult(currentPlan, reference);
            };
            if (!unpinnedImmediate) return executePlan(plan);
            let currentPlan = plan;
            for (let attempt = 0; attempt <= retryDelays.length; attempt++) {
              try {
                return await executePlan(currentPlan);
              } catch (error) {
                const preDeliveryTurnShift = isPreDeliveryFallbackRejection(error, { duringDispatch: true, codes: retryCodes });
                if (!preDeliveryTurnShift || attempt >= retryDelays.length) throw error;
                await delay(retryDelays[attempt], undefined, { ref: false });
                currentPlan = await prepareUnpinnedImmediate(plan.retryProfile, plan.retryFacts, plan.retryItems, plan.retryFallback);
              }
            }
          }, {
            mode: "steer", requestedMode, fallbackToQueue, expectedTurnId: unpinnedImmediate ? null : expectedTurnId,
            attachmentIds, modelProfile, relation, queueFallback,
            expectedText: desktopMedia && attachmentIds.length ? undefined : text,
            canReconcile: start || unpinnedImmediate ? adapter.canReconcile?.(id, true) : control?.canReconcile?.(id)
          })).then(normalizeDeliveryReceipt);
        },
        async stop(input, { legacy, mobileEmergency } = {}) {
          invalidateDirectory(registry);
          const clearQueue = input.clearQueue === true;
          const restoreQueue = clearQueue ? deliveries.pauseQueue?.(key) : undefined;
          try {
            const useStop = legacy || (mobileEmergency && policy.emergencyStop);
            const { cancellations, ...result } = await (useStop ? adapter.stop(id, input) : adapter.interrupt(id, input));
            if (clearQueue) {
              for (const fact of cancellations ?? []) deliveries.observe(fact.operationId, fact);
            }
            const clearedPrepared = clearQueue
              ? (deliveries.cancelPreparedDetailed ? deliveries.cancelPreparedDetailed(key) : { count: deliveries.cancelPrepared(key), cancelled: [] })
              : { count: 0, cancelled: [] };
            const effective = result.effective ?? "queue_only";
            const turnInterrupted = result.stopped === true && effective !== "queue_only";
            const interruptedTurnId = turnInterrupted ? (result.interruptedTurnId ?? input.expectedTurnId) : undefined;
            const recalledQueue = clearQueue
              ? (clearedPrepared.cancelled.at(-1)
                ?? (cancellations?.length ? deliveries.recallFor?.(cancellations.at(-1).operationId) : undefined))
              : undefined;
            let recalledTurn;
            if (input.mode === "interrupt_turn" && !recalledQueue && turnInterrupted && interruptedTurnId) {
              recalledTurn = deliveries.recallForTurn?.(key, interruptedTurnId)
                ?? await recallTurnFromHistory(adapter, id, interruptedTurnId);
            }
            const recalledInput = input.mode === "interrupt_turn" && (recalledQueue
              ? formatRecalledInput(key, recalledQueue, "queued")
              : formatRecalledInput(key, recalledTurn, "interrupted_turn"));
            return {
              ...result, sessionKey: key, clearedQueueCount: (clearQueue ? (result.clearedQueueCount ?? 0) : 0) + clearedPrepared.count,
              effective,
              ...(recalledInput ? { recalledInput } : {}),
            };
          } finally { invalidateDirectory(registry); restoreQueue?.(); }
        },
        archive() {
          if (!adapter.archive) throw new HttpError(409, "ARCHIVE_UNSUPPORTED", "当前会话不支持归档");
          return directoryWrite(registry, adapter.archive(id));
        },
        unarchive() {
          if (!adapter.unarchive) throw new HttpError(409, "ARCHIVE_UNSUPPORTED", "当前会话不支持恢复归档");
          return directoryWrite(registry, adapter.unarchive(id));
        },
        hasCancelableQueue() {
          return deliveries.hasCancelableQueue(key, Boolean(adapter.cancelNativeQueued));
        },
        cancelNativeQueued(admissionId) {
          return directoryWrite(registry, adapter.cancelNativeQueued?.(id, admissionId));
        },
        async observe(operationId, { wakeQueue = false } = {}) {
          let receipt = deliveries.get(operationId);
          if (receipt?.coalescedBatchId && receipt.coalescedBatchId !== operationId) {
            operationId = receipt.coalescedBatchId;
            receipt = deliveries.get(operationId);
          }
          const fact = await adapter.observe?.(id, operationId, receipt?.reference, deliveries.observationOffset(operationId),
            deliveries.isLateObservation(operationId), receipt?.createdAt, deliveries.observationContext(operationId));
          if (wakeQueue && !holdSessionWrites && adapter.retryQueuedStart && !deliveries.isQueuePaused(key) && (!fact || fact.state === "queued")) {
            const waiting = deliveries.get(operationId);
            if ((waiting?.effectiveMode ?? waiting?.requestedMode) === "queue" && waiting.queueDisposition === "native_queued" &&
                waiting.admissionId && !waiting.inputId && !waiting.turnId) {
              const canStart = () => !deliveries.isQueuePaused(key) && deliveries.get(operationId)?.queueDisposition === "native_queued";
              await Promise.resolve().then(() => directoryWrite(registry, adapter.retryQueuedStart(id, waiting.admissionId, canStart))).catch(() => {});
            }
          }
          return fact;
        },
        enqueue(input) { return this.send({ ...input, mode: "queue" }); },
        send({ clientOpId, text, work, attachmentIds = [], mode, nativeTarget, useMobileModel = false, isolated = false, relation, firstMessage = false, recovery = false }) {
          const modelProfile = useMobileModel || firstMessage ? adapter.modelSettings?.deliveryProfile?.(id, { firstMessage }) : undefined;
          const queuePath = buildQueuePath({ clientOpId, text, work, attachmentIds, mode });
          const dispatch = firstMessage && !mode ? async (selection, combined) => {
            const result = await queuePath.dispatch(selection, combined);
            if (result?.applied || result?.completed) return result;
            if (result?.turnId && !result?.startUnconfirmed) return { ...result, applied: true };
            if (result?.nativeAccepted && !result?.inputId && !result?.turnId && adapter.observe) {
              const reference = deliveries.get(clientOpId)?.reference;
              const createdAt = deliveries.get(clientOpId)?.createdAt;
              for (const waitMs of [0, 80, 150, 250, 350]) {
                if (waitMs > 0) await delay(waitMs, undefined, { ref: false });
                const fact = await Promise.resolve().then(() => adapter.observe(
                  id, clientOpId, reference, selection?.observationOffset, false, createdAt, result,
                )).catch(() => undefined);
                if (fact && ["applied", "completed"].includes(fact.state) && (fact.inputId || fact.turnId || fact.nativeRef)) {
                  return {
                    ...result,
                    ...(fact.state === "completed"
                      ? { completed: true, ...(fact.turnOutcome ? { turnOutcome: fact.turnOutcome } : {}),
                          ...(typeof fact.result === "string" ? { result: fact.result } : {}) }
                      : { applied: true }),
                    ...(fact.inputId ? { inputId: fact.inputId } : {}),
                    ...(fact.turnId ? { turnId: fact.turnId } : {}),
                    ...(fact.nativeRef ? { ticket: fact.nativeRef } : {}),
                  };
                }
              }
            }
            return result;
          } : queuePath.dispatch;
          return directoryWrite(registry, deliveries.send(key, clientOpId, text,
            queuePath.validate,
            dispatch,
            {
              work, canReconcile: queuePath.canReconcile, attachmentIds, mode, nativeTarget, modelProfile, isolated, relation, validateWork, recovery,
              expectedText: queuePath.expectedText,
            })).then(normalizeDeliveryReceipt);
        },
      };
    },
  };
}
