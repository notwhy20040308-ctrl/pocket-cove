import { parameterCapabilities } from "../../contracts/session-parameters.mjs";
import { existsSync, mkdirSync } from "node:fs";
import { join } from "node:path";
import { HttpError, sha } from "../../shared/common.mjs";
import { FirstMessage } from "../../contracts/session-commands.mjs";
import { codexDatabaseSource } from "./database-source.mjs";
import { codexAdapter } from "./adapter.mjs";
import { codexAccount } from "./account.mjs";
import { codexAccountProbe } from "./account-probe.mjs";
import { codexStop } from "./stop.mjs";
import { codexLocalRoutes } from "./local-routes.mjs";
import { createCodexUsage } from "./usage.mjs";
import { codexTelemetry } from "./telemetry.mjs";
import { codexTurnUsage } from "./turn-usage-view.mjs";
import { parserVersion } from "./telemetry-records.mjs";
import { codexPendingPort } from "./pending-port.mjs";
import { asyncPending } from "./async-pending.mjs";
import { linkedSessionReads, namedToolLink, projectToolLinks } from "../history/subagent-call.mjs";

const scopedId = /^[A-Za-z0-9_-]{1,128}$/;
import { codexIdentity } from "../../contracts/platform-identities.mjs";
import { desktopBridgeHealth } from "./desktop-bridge-health.mjs";

export const codexPlatform = {
  ...codexIdentity, sessionIdPattern: /^[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}$/,
  sessionScopes: { attachments: scopedId, configuration: scopedId, workChanges: scopedId, workEvidence: /^[A-Za-z0-9_-]{8,128}$/ },
  capabilities: {
    turnActions: { retryTurn: true, editAndResend: true, rollbackTurn: true, resetSession: true },
    createPolicySupported: true, archiveMode: "native", quotaModel: "windowed",
    parameterCapabilities: parameterCapabilities.codex,
    batchQueuedTextAtTurnEnd: true,
    canArchive: true, canCreate: true, canSteer: false, canInterrupt: false, supportsModelSwitch: false, firstMessage: FirstMessage.AFTER_CREATE, attachmentMode: "local_path", supportsWorkChanges: true, modelSettingsScope: "session" },
  telemetry: { supported: true, supportsTurnUsage: true, source: "codex.rollout", inputBasis: "includes_cache_read", defaultAvailability: { buckets: "unavailable" }, cursorRevisions: { all: "index-" + parserVersion } },
  usage: { heatmapMeta: { source: "codex.token_usage_record", coverage: "local_measurements", inputBasis: "includes_cache_read" }, recapInputBasis: "includes_cache_read" },
};

function managedSession(regular, worker, instance) {
  const prefix = instance + "-";
  const key = id => "codex:" + prefix + id;
  const identify = (session) => ({ ...session, id: key(session.nativeId), instanceId: instance,
    ...(session.parentSessionId ? { parentSessionId: key(session.parentSessionId.slice("codex:".length)) } : {}) });
  const isWorkerId = id => typeof id === "string" && id.startsWith(prefix);
  const route = id => {
    if (isWorkerId(id) && worker) return [worker.session, id.slice(prefix.length)];
    if (id.startsWith("managed-")) throw new HttpError(404, "SESSION_NOT_FOUND", "原 Codex 托管实例当前未接入");
    return [regular, id];
  };
  const workerReady = () => worker && existsSync(join(worker.config.codexHome, "state_5.sqlite"));

  const adapter = { ...regular };
  // Keep the gateway's public key stable and send only native IDs to the selected store.
  for (const method of ["archive", "unarchive", "describe", "directoryMember", "discoverSlashCommands", "page", "validateCursor", "changes", "progress",
    "scheduledTasks", "canClearGoal", "clearGoal", "turnActionFacts", "rollbackTurn", "persistResetModel", "statusProgress", "activityDetail", "activitySource", "tools", "messageReferences", "mediaSource", "stop", "interrupt", "recallTurnInput", "prepareSend", "validateSend", "prepareImages", "send", "observe"]) {
    adapter[method] = async (id, ...args) => {
      const [target, nativeId] = route(id);
      const raw = await target[method](nativeId, ...args);
      const result = linkedSessionReads.has(method) ? projectToolLinks(raw, link => namedToolLink(link, target.subagentTitle,
        target === regular ? undefined : sessionId => key(sessionId.slice("codex:".length)))) : raw;
      if (method === "turnActionFacts" && target !== regular && result.reset) {
        return { ...result, reset: { ...result.reset, purpose: "managed" } };
      }
      if (target === regular || !result) return result;
      if (method === "describe" || method === "directoryMember") return identify(result);
      if (["page", "mediaSource", "activitySource"].includes(method)) return { ...result, session: identify(result.session) };
      if ((method === "progress" || method === "statusProgress") && Array.isArray(result.subagents)) {
        return { ...result, subagents: result.subagents.map(child => ({ ...child, id: prefix + child.id })) };
      }
      if (["archive", "unarchive", "observe"].includes(method)) return { ...result, sessionId: key(nativeId) };
      return result;
    };
  }
  adapter.permissions = {
    read(id) {
      const [target, nativeId] = route(id);
      return target.permissions.read(nativeId);
    },
    write(id, patch) {
      const [target, nativeId] = route(id);
      return target.permissions.write(nativeId, patch);
    },
  };
  adapter.canReconcile = (id) => {
    const [target, nativeId] = route(id);
    return target.canReconcile(nativeId);
  };
  adapter.create = async ({ purpose, onCreated, ...input }) => {
    if (purpose !== "managed") return regular.create({ ...input, onCreated });
    if (!worker) throw new HttpError(503, "CODEX_MANAGED_UNAVAILABLE", "Codex 独立托管实例尚未配置");
    const { id, session } = await worker.session.create({
      ...input, onCreated: onCreated && ((nativeId, row) => onCreated(prefix + nativeId, identify(row))),
    });
    return { id: prefix + id, session: identify(session) };
  };
  adapter.list = async (limit, query = {}) => {
    const parent = query.parentSessionId;
    const managedParent = typeof parent === "string" && parent.startsWith("codex:managed-");
    const [source, scoped] = await Promise.all([
      managedParent ? [] : regular.list(limit, query),
      !workerReady() || parent && !parent.startsWith("codex:" + prefix) ? []
        : worker.session.list(limit, parent ? { ...query, parentSessionId: "codex:" + parent.slice(6 + prefix.length) } : query)
          .then(rows => rows.map(identify)),
    ]);
    return [...source, ...scoped].sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)).slice(0, limit);
  };
  adapter.pinnedSessions = async () => (await Promise.all([
    regular.pinnedSessions(), workerReady() ? worker.session.pinnedSessions() : [],
  ])).flat();
  adapter.listSubagents = adapter.list;
  return { adapter, telemetryOwner: id => {
    route(id);
    return isWorkerId(id) && worker ? { ...worker, id: id.slice(prefix.length) } : undefined;
  } };
}

export function createCodexPlatform(config, { files, hidden }) {
  const boundary = codexStop(join(config.stateDir, "codex-stop.sqlite"), config.codexStopSessions,
    config.codexStopDiscover ? config.configFile : undefined);
  const source = codexDatabaseSource(config);
  const session = codexAdapter(config, files, boundary, source);
  const observeBridge = desktopBridgeHealth(session.desktop);
  const account = config.codexAccount ? codexAccount(session.ensureRpc(), { key: config.appKey, stateDir: config.stateDir, fallback: codexAccountProbe(config) }) : null;
  const telemetry = codexTelemetry(config, source, config.codexManagedInstance ? session.ensureRpc() : undefined, session.permissions);
  const rounds = codexTurnUsage(config, source, hidden);
  const managedHome = config.codexManagedHome;
  const stablePath = process.platform === "win32" ? managedHome?.toLowerCase() : managedHome;
  const instance = stablePath && "managed-" + sha(stablePath).slice(0, 12);
  let worker;
  if (instance) {
    const workerConfig = { ...config, codexHome: config.codexManagedHome, codexManagedInstance: true,
      codexAccount: false, codexBridge: undefined, codexNativeDesktop: undefined, stateDir: join(config.stateDir, instance) };
    mkdirSync(workerConfig.stateDir, { recursive: true });
    const workerSource = codexDatabaseSource(workerConfig);
    const workerSession = codexAdapter(workerConfig, files, undefined, workerSource, id => "codex:" + instance + "-" + id);
    worker = { config: workerConfig, source: workerSource, session: workerSession,
      telemetry: codexTelemetry(workerConfig, workerSource, workerSession.ensureRpc(), workerSession.permissions),
      rounds: codexTurnUsage(workerConfig, workerSource, hidden, instance + "-") };
  }
  const combined = managedSession(session, worker, instance);
  const usage = createCodexUsage(config, telemetry, worker && { telemetry: worker.telemetry, prefix: instance + "-",
    available: () => existsSync(join(managedHome, "state_5.sqlite")) });
  const questionSource = (adapter, data, sessionKey, managed) => asyncPending({ data, sessionKey,
    canWrite: async id => Boolean(managed || (adapter.desktop?.candidate(id) &&
      await adapter.desktop.checkQueue(id).catch(() => undefined))),
    submit: (id, turnId, text, op) => adapter.submitAsyncAnswer(id, turnId, text, op) });
  return {
    ...codexPlatform, session: combined.adapter,
    pendingInteractions: codexPendingPort({ desktop: session.desktop, primary: config.codexManagedInstance ? session.ensureRpc().pending : undefined,
      worker: worker?.session.ensureRpc().pending, instance,
      asyncPrimary: questionSource(session, source, id => "codex:" + id, config.codexManagedInstance),
      asyncWorker: worker && questionSource(worker.session, worker.source, id => "codex:" + instance + "-" + id, true) }),
    capabilities: { ...codexPlatform.capabilities, canSteer: Boolean(boundary || session.desktop),
      canInterrupt: Boolean(session.desktop || worker || config.codexManagedInstance),
      supportsModelSwitch: Boolean(session.modelSettings) },
    localRoutes: codexLocalRoutes(config, session.turnControl, boundary),
    telemetry: { ...codexPlatform.telemetry, async read(publicId, { turnUsageOnly } = {}) {
      const owner = combined.telemetryOwner(publicId) ?? { id: publicId, telemetry, rounds };
      const readTurnUsage = query => owner.rounds.read(owner.id, query);
      if (turnUsageOnly) return { readTurnUsage };
      const view = await owner.telemetry.read(owner.id);
      return view && { ...view, readTurnUsage };
    } }, usage,
    account: account ? { ref: "codex:local", read: () => account.read() } : null,
    platformStatus: async (options) => ({ desktopBridge: await observeBridge(options) }),
    healthDetails: async (options) => {
      const desktopBridge = await observeBridge(options);
      return { codexNativeControl: desktopBridge.state === "attached", codexDesktopBridge: desktopBridge };
    },
    async close() {
      await telemetry.close();
      await rounds.close();
      boundary?.close();
      await session.close?.();
      await worker?.telemetry.close();
      await worker?.rounds.close();
      await worker?.session.close();
      worker?.source.close();
      source.close();
    },
  };
}
