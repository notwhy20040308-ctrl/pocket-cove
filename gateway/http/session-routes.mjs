import { timed } from "../runtime/request-timing.mjs";
import { join } from "node:path";
import { fileReview, reviewLocator } from "../application/file-review.mjs";
import { reviewObservations } from "../storage/review-observations.mjs";
import { attachmentSummaries } from "../storage/attachments.mjs";
import { reviewFile, reviewTime } from "../contracts/review-file.mjs";
import { HttpError } from "../shared/common.mjs";
import { richMedia } from "../application/rich-media.mjs";
import { imageStorage } from "../storage/rich-media.mjs";
import { documentPreview } from "../application/document-preview.mjs";
import { downloadMedia } from "./rich-media.mjs";
import { richMessageSource } from "../contracts/rich-media-source.mjs";
import { sessionScheduledTasks } from "../contracts/scheduled-tasks.mjs";
import { documentMediaRoots, mediaRoots } from "../contracts/rich-media-roots.mjs";
import { documentRoots } from "../contracts/document-roots.mjs";
import { safeCopies, safeDisplay } from "../application/rich-text.mjs";
import { activityExecutionQuery } from "../contracts/activity-execution.mjs";
import { supportsQueuePromotion } from "../application/send-modes.mjs";
import { activityOwner, progressPulse, running } from "../application/run-progress.mjs";
import { streamRead, streamReads } from "./stream-reads.mjs";
import { stream } from "./sse.mjs";
import { body, number, searchQuery } from "./request.mjs";
import { json, sendNotModified } from "./json-response.mjs";
import { searchSessionMessages } from "../application/session-search.mjs";
import { validateRuntimeOperation } from "./runtime-routes.mjs";
import { executionReceipt, resolveInitialDelivery } from "./session-commands.mjs";
import { normalizeDeliveryReceipt } from "../contracts/delivery-receipt.mjs";
import { permissionPatch } from "../contracts/session-permissions.mjs";
import { modelSettingsPatch } from "../contracts/model-settings.mjs";
import { validateSlashInput } from "../application/slash-commands.mjs";
import { acceptsLegacyReleaseChannel, attachmentDownload, isSessionWriteHeld, matchPlatformPermissionsPath, matchSessionPath, matchSessionTurnToolsPath, mediaDownload, requestLimit } from "../contracts/mobile-routes.mjs";

import { parseTurnAction, parseTurnSelection } from "../contracts/turn-actions.mjs";
import { sessionTurnActions } from "../application/turn-actions.mjs";

function withReceiptIdentity(message, history) {
  const id = message.role === "user" && history.operationIds.get(message.reference);
  return id && !message.operationId ? { ...message, operationId: id } : message;
}

// Read off the SSE delivery path so native filesystem or IDE latency cannot delay chat tokens.
function scheduledTaskUpdates(readTasks) {
  let latest, pending, nextRead = 0;
  return {
    event: "scheduledTasks", revision: value => JSON.stringify(value),
    read() {
      if (!pending && Date.now() >= nextRead) {
        pending = readTasks().then(value => { latest = value; }).catch(() => {})
          .finally(() => { nextRead = Date.now() + 2000; pending = undefined; });
      }
      return latest;
    },
  };
}

export function sessionRoutes({ config, gatewayId, coordination, catalogs, sessionCommands, modelSettings, files, sends,
    lifecycle, streams, metrics, registry, telemetry, publications, sharedRead, shutdown, hidden, confirmBoard }) {
  const media = richMedia({ gatewayId, appKey: config.appKey,
    rootsFor: (key, workspace) => mediaRoots(config, key, workspace),
    documentMediaRootsFor: (key, workspace) => documentMediaRoots(config, key, workspace, documentRoots(config, key, workspace)),
    confirmBoard,
    storage: imageStorage({ previewCacheDir: config.stateDir ? join(config.stateDir, "rich-media-previews") : undefined }),
    toolResultAllowed:key => !Object.hasOwn(config.richMediaRoots ?? {}, key) || mediaRoots(config, key).length > 0,
    sessionTargetAllowed: key => Boolean(registry.parse(key)),
    referencesFor: (key, message) => {
      const target = registry.parse(key);
      return target?.platform.session.messageReferences?.(target.id, message);
    },
    hidden, clock: config.richMediaClock, peer: key => coordination.peer(key) });
  shutdown.addEventListener("abort", media.close, { once: true });
  const documents = documentPreview({ config, coordination, hidden });
  shutdown.addEventListener("abort", documents.close, { once: true });
  const reviews = fileReview({ gatewayId, key:config.appKey || gatewayId,
    storage:reviewObservations(config.stateDir ? join(config.stateDir,"reader-history.sqlite") : ":memory:"),
    async grant(source,signal) {
      if (hidden?.has(source.key)) throw new HttpError(404,"REVIEW_UNAVAILABLE","审阅来源不可用");
      if (source.view === "document") {
        const doc = await documents.readDocument(source.key,source,signal);
        if (hidden?.has(source.key)) throw new HttpError(404,"REVIEW_UNAVAILABLE","审阅来源不可用");
        return {
          file:doc.reviewFile,
          payload:doc.payload,
          locator:{...source,rev:doc.sourceRevision},
          evidence:doc.payload.mtimeMs,
          mediaContext:{
            session:doc.session,
            workspace:doc.workspace,
            messageId:source.messageId,
            isTempReport:doc.isTempReport === true,
            ...(doc.inlineImages?.length ? { inlineImages: doc.inlineImages } : {}),
          },
        };
      }
      const owner = coordination.peer(source.key);
      const session = await owner.readerAccess();
      if (session?.id !== source.key || session.archived || !session.readable || !owner.activityDiff)
        throw new HttpError(404,"REVIEW_UNAVAILABLE","审阅来源不可用");
      const diff = await owner.activityDiff(source.activityId,source,signal);
      if (!diff || hidden?.has(source.key)) throw new HttpError(404,"REVIEW_UNAVAILABLE","审阅来源不可用");
      return { file:diff[reviewFile], sourceTime:diff[reviewTime], evidence:[diff.op,diff.diffScope,diff.truncated],
        payload:{ok:true,sessionId:source.key,activityId:source.activityId,childId:diff.childId,
          path:diff.path,op:diff.op,diffScope:diff.diffScope,added:diff.added,removed:diff.removed,
          diff:diff.diff,truncated:diff.truncated,byteLength:diff.byteLength} };
    },
    async enrichDocumentMedia({ source, documentFile, content, docKind, mediaContext }, signal) {
      if (!mediaContext?.session) return [];
      return media.projectDocumentMedia(source.key, {
        session: mediaContext.session,
        workspace: mediaContext.workspace,
        messageId: mediaContext.messageId,
        documentFile,
        content,
        docKind,
        inlineImages: mediaContext.inlineImages,
        includeDocRoots: mediaContext.isTempReport !== true,
      }, signal);
    },
  });
  shutdown.addEventListener("abort", reviews.close, { once:true });
  // Secondary reads share one short window per observed state. A stalled
  // progress provider never takes a slot reserved for transcript deltas.
  const supplemental = streamReads({ milliseconds: 120, concurrencyPerSource: 2 });
  shutdown.addEventListener("abort", supplemental.close, { once: true });
  function supplement(key, session, kind, read, signal = shutdown) {
    const identity = JSON.stringify([key, kind, session.currentTurnId, session.updatedAt, session.status]);
    return supplemental.read(identity, signal, read, key).catch(() => undefined);
  }

  async function pendingSnapshot(key, session, history = {}) {
    const target = registry.parse(key);
    const adapter = target?.platform.session;
    const nativeInputs = adapter?.queuedInputs && sends.hasReleasedQueue(key)
      ? await supplement(key, session, "queue", () => adapter.queuedInputs(target.id)) : [];
    const snapshot = sends.pendingSnapshot(key, nativeInputs, {
      writable: !config.holdSessionWrites,
      hasCancelNative: Boolean(adapter?.cancelNativeQueued),
      canSteer: supportsQueuePromotion(session),
      projectHistory: history.projectHistory ?? (adapter?.historyDeliveryReferences === true),
      ...history,
    });
    if (nativeInputs === undefined) snapshot.pendingOperationsTruncated = true;
    snapshot.pendingOperations = snapshot.pendingOperations.map(({ attachmentIds, ...pending }) => {
      if (!attachmentIds?.length) return pending;
      try { return { ...pending, attachments: attachmentSummaries(files.resolve(attachmentIds, key)) }; }
      catch (error) {
        if (error.status !== 404) throw error;
        return pending;
      }
    });
    return snapshot;
  }

  async function turnTools(key, messageId, runtime) {
    const result = await coordination.peer(key).tools(messageId);
    if (runtime || !richMessageSource(key) || !result.tools) return result;
    return { ...result, tools:result.tools.map(tool => {
      const copy = { ...tool };
      for (const field of ["name", "title", "summary", "detailSummary", "target"]) {
        if (typeof copy[field] === "string") copy[field] = safeDisplay(copy[field]);
      }
      return copy;
    }) };
  }

  function mutate(scope, input, runtime, execute, replayAliases) {
    if (runtime) validateRuntimeOperation(input);
    const id = input?.operationId ?? input?.clientOpId;
    if (typeof id === "string" && sends.get(id)) {
      throw new HttpError(409, "OP_CONFLICT", "该操作编号已用于另一条请求");
    }
    return lifecycle.run(scope, input, execute, replayAliases);
  }
  async function handle(req, res, url, onStream, runtime, executionOnly) {
    const path = url.pathname;
    const asset = !runtime && req.method === "GET" && mediaDownload(req.url);
    if (asset) return downloadMedia(media, asset, req, res, shutdown);
    if (sessionCommands.lookup(req, res, path, runtime, executionOnly, url)) return;
    const trace = matchSessionTurnToolsPath(path);
    if (trace && req.method === "GET") {
      let sessionId, messageId;
      try {
        sessionId = decodeURIComponent(trace.key);
        messageId = decodeURIComponent(trace.messageId);
      } catch { throw new HttpError(400, "INVALID_TURN", "请选择实际消息"); }
      if (!/^[\w.:|-]{1,200}$/.test(messageId)) throw new HttpError(400, "INVALID_TURN", "请选择实际消息");
      const result = await turnTools(sessionId, messageId, runtime);
      json(res, 200, { ok: true, sessionId, messageId, ...result });
      return;
    }
    const platformId = !runtime && matchPlatformPermissionsPath(path);
    if (platformId) {
      const platform = registry.get(platformId);
      if (!platform && !registry.declaration(platformId)) throw new HttpError(404, "NOT_FOUND", "入口不存在");
      if (req.method !== "GET" && req.method !== "PATCH") {
        throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用该入口对应的方法");
      }
      if (config.holdSessionWrites && req.method === "PATCH") {
        throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，原回执可继续查看");
      }
      if (url.search || req.url.includes("?")) {
        throw new HttpError(400, "INVALID_PERMISSIONS_QUERY", "权限接口无需查询参数");
      }
      const settings = platform?.session?.permissions;
      if (!settings || settings.scope !== "platform") {
        throw new HttpError(404, "PERMISSIONS_UNSUPPORTED", "此平台未提供平台级权限管理");
      }
      res.setHeader("Cache-Control", "no-store");
      if (req.method === "GET") {
        json(res, 200, await settings.read());
      } else {
        const parse = settings.parsePatch ?? permissionPatch;
        const patch = parse(await body(req, requestLimit(req.method, path)));
        const result = await mutate(platformId + ":permissions", patch, runtime,
          () => settings.write(undefined, patch));
        telemetry.invalidatePlatform(platformId);
        json(res, 200, result);
      }
      return;
    }
    const match = matchSessionPath(path);
    if (!match) throw new HttpError(404, "NOT_FOUND", "入口不存在");
    let key;
    try { key = decodeURIComponent(match.key); }
    catch { throw new HttpError(400, "INVALID_SESSION", "会话编号格式有误"); }
    const action = match.action;
    if (config.holdSessionWrites && isSessionWriteHeld(req.method, action)) {
      throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，原回执可继续查看");
    }
    const peer = coordination.peer(key);
    const pageOptions = { includeProject: !executionOnly };
    const copies = !runtime && richMessageSource(key) ? safeCopies : value => value;
    const actions = () => sessionTurnActions({ ...registry.parse(key), key, peer,
      create: coordination.createSession.bind(coordination), deliveryReceipt: sends.get, held: config.holdSessionWrites });
    const readTasks = async () => {
      const { platform, id } = registry.parse(key);
      const snapshot = await sessionScheduledTasks(platform.session, id);
      return { ...snapshot, tasks: snapshot.tasks.map(task => ({ ...task, name: safeDisplay(task.name),
        ...(task.lastRun?.summary && { lastRun:{ ...task.lastRun, summary:safeDisplay(task.lastRun.summary) } }),
      })) };
    };
    if (action === "goal/clear" && req.method === "POST") {
      const input = await body(req, requestLimit(req.method, path));
      if (req.url.includes("?") || typeof input?.operationId !== "string" || Object.keys(input).length !== 1) {
        throw new HttpError(400, "INVALID_OPERATION", "清除会话目标需要唯一的 operationId");
      }
      const { cleared, goal } = await mutate(key + ":goal/clear", input, runtime, () => peer.clearGoal());
      json(res, 200, { ok: true, cleared, goal });
    } else if (action === "turn-actions" && req.method === "GET") {
      const selection = parseTurnSelection(url.searchParams);
      res.setHeader("Cache-Control", "no-store");
      json(res, 200, copies(await actions().read(selection)));
    } else if (action === "turn-actions" && req.method === "POST") {
      const input = parseTurnAction(await body(req, requestLimit(req.method, path)));
      const result = await mutate(key + ":" + action, input, runtime, provision => actions().execute(input, provision));
      coordination.invalidateDirectory();
      json(res, 200, { ok: true, operationId: input.operationId, ...result });
    } else if (req.method === "GET" && action === "slash-commands") {
      json(res, 200, await catalogs.read(await coordination.rawSession(key), url.searchParams.get("cursor")), { validator: true });
    } else if (req.method === "POST" && action === "slash-commands/execute") {
      const input = await body(req, requestLimit(req.method, path));
      validateSlashInput(input);
      const { replayed, ...receipt } = await mutate(key + ":" + action, input, runtime, async provision => {
        if (provision.previous) return provision.previous;
        if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关");
        return catalogs.execute(await coordination.rawSession(key), input, provision);
      });
      json(res, 202, receipt);
    } else if (req.method === "GET" && action === undefined) {
      const detail = await peer.describe({ ...pageOptions, preserveReplyOrder: true });
      const turnActions = await actions().capabilities();
      json(res, 200, { ok: true, ...detail, turnActions });
    } else if (req.method === "GET" && action === "status") {
      const status = await peer.status({
        readProgress: (session, read) => supplement(key, session, "status-progress", read),
      });
      const scheduledTasks = !executionOnly && url.searchParams.get("include") === "scheduledTasks"
        ? await readTasks() : undefined;
      const fullQueueText = runtime && url.searchParams.get("fullQueueText") === "1";
      let creationProvenance;
      if (runtime) {
        const creation = lifecycle.creationBySession?.(key);
        const opSummary = sends.sessionOperationsSummary?.(key, creation?.initialOperationId ?? null, creation?.createdAt ?? null)
          ?? { totalOperations: 0, extraOperationCount: 0, extraOperationIds: [], provenanceEvidenceComplete: false };
        if (creation) {
          const initOpRaw = creation.initialOperationId && creation.initialOperationId !== creation.createOperationId
            ? sends.get(creation.initialOperationId) : undefined;
          const initOp = initOpRaw ? executionReceipt(normalizeDeliveryReceipt(initOpRaw)) : undefined;
          const createReceipt = lifecycle.receipt?.(creation.createOperationId);
          const deliveryInfo = resolveInitialDelivery({
            sessionId: creation.sessionId,
            createOperationId: creation.createOperationId,
            initialOperationId: creation.initialOperationId,
            firstMessageMode: creation.firstMessageMode,
            initialMessageSha256: creation.initialMessageSha256,
            createReceipt,
            sends,
          });
          const provenanceEvidenceComplete = Boolean(
            opSummary.provenanceEvidenceComplete && deliveryInfo.initialDeliveryState !== "evidence_missing",
          );
          creationProvenance = {
            recorded: true,
            sessionId: creation.sessionId,
            createOperationId: creation.createOperationId,
            initialOperationId: creation.initialOperationId,
            initialMessageSha256: creation.initialMessageSha256,
            firstMessageMode: creation.firstMessageMode,
            agent: creation.agent,
            cwd: creation.cwd,
            model: creation.model,
            title: creation.title,
            createdAt: creation.createdAt,
            ...deliveryInfo,
            ...(initOp ? { initialOperation: initOp } : {}),
            ...opSummary,
            provenanceEvidenceComplete,
            crossInjectionDetected: opSummary.extraOperationCount > 0,
          };
        } else {
          creationProvenance = {
            recorded: false,
            sessionId: key,
            ...opSummary,
            crossInjectionDetected: false,
          };
        }
      }
      json(res, 200, {
        ok: true, ...copies(status), ...copies(await pendingSnapshot(key, status, { fullQueueText, ...(runtime ? { projectHistory: false } : {}) })),
        scheduledTasks,
        ...(creationProvenance ? { creationProvenance } : {}),
      });
    } else if (req.method === "GET" && action === "studio-config") {
      if (!peer.readStudioConfig) throw new HttpError(404, "UNSUPPORTED_CONFIG", "此会话没有页面设置");
      const result = await peer.readStudioConfig();
      json(res, 200, { ...result, writable: result.writable && !config.holdSessionWrites }, { validator: true });
    } else if ((req.method === "POST" && action === "turn-action") || (req.method === "PATCH" && action === "studio-config")) {
      const apply = action === "turn-action" ? peer.turnAction : peer.patchStudioConfig;
      if (!apply) throw new HttpError(409, "UNSUPPORTED_ACTION", "此会话不支持该操作");
      const input = await body(req, requestLimit(req.method, path));
      const result = await mutate(key + ":" + action, input, runtime, () => apply(input));
      json(res, 202, result);
    } else if (!runtime && action === "permissions" && (req.method === "GET" || req.method === "PATCH")) {
      const target = registry.parse(key);
      if (url.search || req.url.includes("?")) throw new HttpError(400, "INVALID_PERMISSIONS_QUERY", "权限接口无需查询参数");
      const settings = target?.platform.session.permissions;
      if (!settings) throw new HttpError(404, "PERMISSIONS_UNSUPPORTED", "此平台未提供会话权限管理");
      res.setHeader("Cache-Control", "no-store");
      if (req.method === "GET") json(res, 200, await settings.read(target.id));
      else {
        const parse = settings.parsePatch ?? permissionPatch;
        const patch = parse(await body(req, requestLimit(req.method, path)));
        const mutationScope = settings.scope === "platform" ? target.platform.id + ":permissions" : key + ":permissions";
        const result = await mutate(mutationScope, patch, runtime,
          () => settings.write(target.id, patch));
        if (settings.scope === "platform") telemetry.invalidatePlatform(target.platform.id);
        else telemetry.invalidate(key);
        json(res, 200, result);
      }
    } else if (action === "model-settings" && (req.method === "GET" || req.method === "PATCH")) {
      const split = key.indexOf(":");
      const agent = key.slice(0, split), id = key.slice(split + 1);
      let settings;
      if (req.method === "GET") settings = await modelSettings.read(agent, id, key, url.searchParams.get("observed") === "1");
      else {
        const input = await body(req, requestLimit(req.method, path));
        const { operationId, clientOpId, ...patch } = input ?? {};
        const selection = modelSettingsPatch(input && typeof input === "object" && !Array.isArray(input) ? patch : input);
        settings = await mutate(key + ":model-settings", { ...selection, operationId, clientOpId }, runtime,
          () => modelSettings.write(agent, id, key, selection));
      }
      json(res, 200, settings);
    } else if (req.method === "GET" && action === "messages") {
      if (!runtime && url.searchParams.has("review")) {
        const closed = new AbortController();
        const abort = () => closed.abort();
        res.once("close",abort);
        try {
          const signal = AbortSignal.any([closed.signal,shutdown,AbortSignal.timeout(11000)]);
          const source = reviewLocator(key,url.searchParams);
          json(res,200,await timed("review", () => reviews.read(source,url.searchParams,signal)));
        } finally { res.off("close",abort); }
        return;
      }
      if (url.searchParams.get("view") === "activity") {
        const activityId = url.searchParams.get("activityId") ?? "";
        if (!/^[\w.:-]{1,115}$/.test(activityId)) throw new HttpError(400, "INVALID_ACTIVITY", "活动编号格式有误");
        const hasChildId = url.searchParams.has("childId");
        const childId = hasChildId ? url.searchParams.get("childId") : undefined;
        const includeDiff = url.searchParams.get("includeDiff") === "1";
        const execution = activityExecutionQuery(url.searchParams);
        if (hasChildId || includeDiff) {
          if (execution) throw new HttpError(400, "INVALID_ACTIVITY_OUTPUT", "工具输出与文件差异需分别读取");
          if (hasChildId && !/^[\w.:-]{1,120}$/.test(childId ?? "")) {
            throw new HttpError(404, "DIFF_UNAVAILABLE", "当前记录没有该文件的差异内容");
          }
          if (!peer.activityDiff || hidden?.has(key)) {
            throw new HttpError(404, "DIFF_UNAVAILABLE", "当前记录没有该文件的差异内容");
          }
          const closed = new AbortController();
          const abort = () => closed.abort();
          res.once("close", abort);
          let diff;
          try {
            const signal = AbortSignal.any([closed.signal, shutdown, AbortSignal.timeout(11000)]);
            diff = await timed("diff", () => peer.activityDiff(activityId, { childId, includeDiff }, signal));
          } finally { res.off("close", abort); }
          if (!diff) throw new HttpError(404, "DIFF_UNAVAILABLE", "当前记录没有该文件的差异内容");
          json(res, 200, {
            ok: true,
            sessionId: key,
            activityId,
            childId: diff.childId,
            path: diff.path,
            op: diff.op,
            diffScope: diff.diffScope,
            added: diff.added,
            removed: diff.removed,
            diff: diff.diff,
            truncated: diff.truncated,
            byteLength: diff.byteLength,
          }, { validator: true, alwaysVary: true });
          return;
        }
        const target = registry.parse(key);
        let detail;
        if (!runtime && peer.activitySource) {
          const closed = new AbortController();
          const abort = () => closed.abort();
          res.once("close", abort);
          try {
            const signal = AbortSignal.any([closed.signal, shutdown, AbortSignal.timeout(11000)]);
            const view = await timed("activity", () => peer.activitySource(activityId, signal, execution));
            detail = await media.projectActivity(key, view, signal);
          } finally { res.off("close", abort); }
        } else detail = await target?.platform.session.activityDetail?.(target.id, activityId, { execution });
        if (!detail) throw new HttpError(404, "ACTIVITY_UNAVAILABLE", "当前记录没有这条活动的详情");
        const activity = runtime || !richMessageSource(key) ? detail :
          { ...detail, input:safeDisplay(detail.input), output:safeDisplay(detail.output) };
        json(res, 200, { ok: true, sessionId: key, activity }, { validator: true });
        return;
      }
      if (url.searchParams.get("view") === "document-media") {
        if (runtime) throw new HttpError(404, "DOCUMENT_NOT_FOUND", "当前入口未开放文档预览");
        const messageId = url.searchParams.get("messageId") ?? "";
        const rawIndex = url.searchParams.get("refIndex") ?? "";
        if (!/^\d{1,3}$/.test(rawIndex)) throw new HttpError(400, "INVALID_REF_INDEX", "文档索引格式有误");
        const refIndex = Number(rawIndex);
        const rev = url.searchParams.has("rev") ? url.searchParams.get("rev") : undefined;
        const subPath = url.searchParams.has("subPath") ? url.searchParams.get("subPath") : undefined;
        const rawTarget = url.searchParams.get("target") ?? "";
        if (!rawTarget || rawTarget.length > 512) throw new HttpError(400, "INVALID_MEDIA_TARGET", "媒体路径无效");
        const closed = new AbortController();
        const abort = () => closed.abort();
        res.once("close", abort);
        try {
          const signal = AbortSignal.any([closed.signal, shutdown, AbortSignal.timeout(11000)]);
          const isInlineVirtualTarget = rawTarget.trim().replace(/^\.\//, "").toLowerCase().startsWith("__pocket_inline/");
          let item;
          if (isInlineVirtualTarget) {
            const docRes = await timed("document", () => documents.readDocument(
              key,
              { messageId, refIndex, rev, subPath },
              signal
            ));
            item = await media.resolveDocumentMedia(key, {
              session: docRes.session,
              workspace: docRes.workspace,
              messageId,
              documentFile: docRes.reviewFile,
              rawTarget,
              includeDocRoots: docRes.isTempReport !== true,
              inlineImages: docRes.inlineImages ?? [],
            }, signal);
          } else {
            const doc = await timed("document", () => documents.resolveDocumentTarget(
              key,
              { messageId, refIndex, rev, subPath },
              signal
            ));
            item = await media.resolveDocumentMedia(key, {
              session: doc.session,
              workspace: doc.workspace,
              messageId,
              documentFile: doc.reviewFile,
              rawTarget,
              includeDocRoots: doc.isTempReport !== true,
            }, signal);
          }
          if (!item) throw new HttpError(404, "MEDIA_NOT_FOUND", "图片不可用");
          res.setHeader("Cache-Control", "no-store");
          json(res, 200, { ok: true, media: item });
        } finally { res.off("close", abort); }
        return;
      }
      if (url.searchParams.get("view") === "document") {
        if (runtime) throw new HttpError(404, "DOCUMENT_NOT_FOUND", "当前入口未开放文档预览");
        const messageId = url.searchParams.get("messageId") ?? "";
        const rawIndex = url.searchParams.get("refIndex") ?? "";
        if (!/^\d{1,3}$/.test(rawIndex)) throw new HttpError(400, "INVALID_REF_INDEX", "文档索引格式有误");
        const refIndex = Number(rawIndex);
        const rev = url.searchParams.has("rev") ? url.searchParams.get("rev") : undefined;
        const subPath = url.searchParams.has("subPath") ? url.searchParams.get("subPath") : undefined;
        const closed = new AbortController();
        const abort = () => closed.abort();
        res.once("close", abort);
        let result;
        let embeddedMedia = [];
        let mediaIncomplete = false;
        try {
          const signal = AbortSignal.any([closed.signal, shutdown, AbortSignal.timeout(11000)]);
          result = await timed("document", () => documents.readDocument(
            key,
            {
              messageId,
              refIndex,
              rev,
              subPath,
              ifNoneMatch: req.headers["if-none-match"],
              acceptEncoding: req.headers["accept-encoding"],
            },
            signal
          ));
          if (!result.notModified &&
              typeof result.payload?.content === "string" &&
              (result.payload?.docKind === "html" || result.payload.content.includes("![")) &&
              result.session) {
            embeddedMedia = await media.projectDocumentMedia(key, {
              session: result.session,
              workspace: result.workspace,
              messageId,
              documentFile: result.reviewFile,
              content: result.payload.content,
              docKind: result.payload?.docKind,
              inlineImages: result.inlineImages,
              includeDocRoots: result.isTempReport !== true,
            }, signal).catch(() => {
              mediaIncomplete = true;
              return [];
            });
            if (embeddedMedia?.incomplete) mediaIncomplete = true;
          }
        } finally { res.off("close", abort); }
        if (result.notModified) {
          sendNotModified(res, result.etag, { varies: result.varies, alwaysVary: true });
          return;
        }
        const payload = embeddedMedia.length ? { ...result.payload, embeddedMedia } : result.payload;
        if (mediaIncomplete) {
          res.setHeader("Cache-Control", "no-store");
          json(res, 200, payload);
        } else {
          json(res, 200, payload, { validator: result.validator, alwaysVary: true });
        }
        return;
      }
      if (url.searchParams.get("view") === "tools") {
        const messageId = url.searchParams.get("messageId") ?? "";
        if (!/^[\w.:|-]{1,200}$/.test(messageId)) throw new HttpError(400, "INVALID_TURN", "请选择实际消息");
        json(res, 200, { ok: true, sessionId: key, messageId, ...await timed("tools", () => turnTools(key, messageId, runtime)) });
        return;
      }
      const readStartedAt = Date.now();
      const page = await timed("history", () => peer.page(url.searchParams.get("before"), number(url.searchParams, "limit", 20, 50), pageOptions));
      const { session, nextBefore, latestEventId } = page;
      const messages = [];
      const lifetime = new AbortController();
      const abort = () => lifetime.abort();
      res.once("close", abort);
      try {
        const signal = AbortSignal.any([shutdown, lifetime.signal, AbortSignal.timeout(8000)]);
        for (const message of page.messages) {
          if (res.destroyed) return;
          if (runtime) {
            messages.push(message);
            continue;
          }
          const provisional = page.provisionalMessageIds?.includes(message.id);
          const { refs: documentRefs, resolveLink } = documents.projectMessage(
            key, session, message, page.mediaWorkspace, { provisional }
          );
          const projected = await timed("media", () => media.project(key, session, message, {
            workspace: page.mediaWorkspace, provisional, signal, documentTarget: resolveLink,
          }));
          messages.push(documentRefs.length ? { ...projected, documentRefs } : projected);
        }
      } finally { res.off("close", abort); }
      let progress;
      if (!url.searchParams.has("before")) {
        if (running(session) || session.extensions?.backgroundActive || session.goal || session.pastGoals?.length) {
          const report = await timed("progress", () => supplement(key, session, "progress", () => peer.progress(session)));
          progress = report && copies(report);
          if (progress && (running(session) || session.extensions?.backgroundActive)) {
            Object.assign(session, progressPulse(progress));
          }
        }
        const delivered = files.recentDeliveries(key).map(({ message }) => JSON.parse(message));
        for (const message of delivered) messages.push(runtime ? message : await media.project(key, session, message, { delivery: true }));
        if (delivered.length) messages.sort((a, b) => Date.parse(a.createdAt) - Date.parse(b.createdAt));
      }
      const visibleHistory = timed("confirmHistory", () => sends.confirmHistory(key, page.messages));
      const pending = !url.searchParams.has("before") ? await timed("pending", () =>
        pendingSnapshot(key, session, { readStartedAt, visibleHistory })) : undefined;
      json(res, 200, { ok: true, session, messages: messages.map(m => withReceiptIdentity(m, visibleHistory)), nextBefore, latestEventId, progress,
        ...(page.activities?.length && { activities: copies(page.activities) }), ...copies(pending) });
    } else if (req.method === "GET" && action === "messages/search") {
      const q = searchQuery(url.searchParams, { required: true, maxLength: 200 });
      const limit = number(url.searchParams, "limit", 30, 50);
      const closed = new AbortController();
      const abort = () => closed.abort();
      res.once("close", abort);
      try {
        const signal = AbortSignal.any([closed.signal, shutdown]);
        const result = await searchSessionMessages(peer, q, {
          limit,
          sanitize: !runtime,
          signal,
        });
        if (res.destroyed) return;
        json(res, 200, { ok: true, sessionId: key, query: q, ...result });
      } finally { res.off("close", abort); }
    } else if (req.method === "GET" && action === "artifacts") {
      const task = url.searchParams.get("taskId");
      if (!task || !/^[A-Za-z0-9._:-]{1,120}$/.test(task)) throw new HttpError(400, "INVALID_WORK", "请选择原任务");
      const limit = number(url.searchParams, "limit", 20, 50);
      const before = number(url.searchParams, "before", Number.MAX_SAFE_INTEGER, Number.MAX_SAFE_INTEGER);
      const rows = files.taskDeliveries(key, task, before, limit + 1);
      json(res, 200, {
        ok: true, deliveries: rows.slice(0, limit).map(({ message }) => JSON.parse(message)),
        nextBefore: rows.length > limit ? rows[limit - 1].seq : null
      });
    } else if (req.method === "POST" && (action === "messages" || action === "steer")) {
      await sessionCommands.send(req, res, key, peer, { runtime, executionOnly, forceSteer: action === "steer" });
    } else if (req.method === "GET" && action === "operations") {
      const receipts = sends.list(key, number(url.searchParams, "limit", 10, 100));
      json(res, 200, { ok: true, operations: executionOnly ? receipts.map(executionReceipt) : copies(receipts) });
    } else if (req.method === "POST" && (action === "stop" || action === "interrupt")) {
      const input = await body(req, requestLimit(req.method, path), {});
      const actionMode = input?.action === "emergencyStop" ? "emergency_stop" : undefined;
      if (!input || typeof input !== "object" || Array.isArray(input)
        || (input.action !== undefined && (!actionMode || input.mode !== undefined && input.mode !== actionMode))
        || (input.mode !== undefined && !["interrupt_turn", "emergency_stop"].includes(input.mode))
        || (input.clearQueue !== undefined && typeof input.clearQueue !== "boolean")
        || (input.expectedTurnId !== undefined && (typeof input.expectedTurnId !== "string" || input.expectedTurnId.length > 160))) {
        throw new HttpError(422, "INVALID_INTERRUPT", "请选择有效的打断方式和轮次");
      }
      const legacy = !executionOnly && action === "stop" && input.mode !== "interrupt_turn" &&
        (input.operationId ?? input.clientOpId) === undefined;
      const declaredMode = input.mode ?? (legacy ? "emergency_stop" : "interrupt_turn");
      const mode = input.mode ?? actionMode ?? declaredMode;
      const legacyStopDefaults = action === "stop" && !input.mode && input.expectedTurnId === undefined;
      const request = { ...input, mode, clearQueue: input.clearQueue ?? (legacyStopDefaults && !actionMode) };
      const mobileEmergency = !executionOnly && action === "stop" && mode === "emergency_stop";
      const sharedInterrupt = mode === "interrupt_turn" && !legacyStopDefaults;
      const { clearQueue, ...identityFields } = request;
      const identity = sharedInterrupt ? { ...identityFields, ...(clearQueue ? { clearQueue } : {}) }
        : { ...input, mode: declaredMode };
      // Completed pre-upgrade mutations may be keyed by either route and the original clearQueue field.
      const replayAliases = sharedInterrupt ? ["stop", "interrupt"].flatMap(previous => [
        { scope: key + ":" + previous, input: { ...input, mode } },
        { scope: key + ":" + previous, input: { ...identityFields, clearQueue } },
      ]) : undefined;
      const result = await mutate(key + ":" + (sharedInterrupt ? "interrupt" : action), identity, runtime,
        () => peer.stop(request, { legacy, mobileEmergency }), replayAliases);
      json(res, 200, { ok: true, ...result });
    } else if (req.method === "POST" && (action === "archive" || action === "unarchive")) {
      const input = await body(req, requestLimit(req.method, path), {});
      const result = await mutate(key + ":" + action, input, runtime, () => peer[action]());
      json(res, 200, { ok: true, gatewayId, ...result });
    } else if (req.method === "GET" && action === "stream") {
      if (!acceptsLegacyReleaseChannel(url.searchParams)) throw new HttpError(400, "INVALID_RELEASE_CHANNEL", "请选择有效的发行频道");
      if (res.destroyed || req.aborted || shutdown.aborted) return;
      if (streams.size >= 64) throw new HttpError(503, "STREAM_BUSY", "实时连接已满，请稍后重连");
      const lifetime = new AbortController();
      const release = () => {
        streams.delete(res);
        lifetime.abort();
      };
      const onShutdown = () => res.destroy();
      streams.add(res);
      res.once("close", release);
      req.once("aborted", release);
      shutdown.addEventListener("abort", onShutdown, { once: true });
      const readWithin = (operation) => streamRead(lifetime.signal, operation, config.streamReadTimeoutMs ?? 5000);
      const shared = (operation, cursor, work) => sharedRead(JSON.stringify([operation, key, cursor, executionOnly]), lifetime.signal, work, key);
      const head = () => shared("head", null, signal => peer.page(null, 1, { ...pageOptions, signal }));
      let native;
      try {
        const snapshot = await head();
        const after = req.headers["last-event-id"] || url.searchParams.get("after") || snapshot.latestEventId;
        if (after !== snapshot.latestEventId) {
          try { await readWithin(() => peer.validateCursor(after)); }
          catch (error) {
            if (error.code !== "INVALID_CURSOR" && error.code !== "CURSOR_EXPIRED") throw error;
            json(res, 410, {
              ok: false, code: "CURSOR_EXPIRED", error: "CURSOR_EXPIRED", cursorExpired: true,
              latestEventId: (await head()).latestEventId, message: "会话记录已更新，请重新读取"
            });
            return;
          }
        }
        const repairs = url.searchParams.getAll("repairFrom").slice(0, 8).filter(value => value.length <= 1200);
        const resume = repairs.length ? await readWithin(() => peer.withRepairCursors(after, repairs)) : after;
        onStream();
        native = peer.watchTurn();
        const initialState = running(snapshot.session) ? "running" : snapshot.session.status;
        const initialProgress = initialState === "running" || snapshot.session.extensions?.backgroundActive || snapshot.session.goal || snapshot.session.pastGoals?.length
          ? await supplement(key, snapshot.session, "live-progress", () => peer.progress(snapshot.session, native?.snapshot()), lifetime.signal) : undefined;
        if (lifetime.signal.aborted) return;
        const provisional = new Set(snapshot.provisionalMessageIds);
        const replaying = after !== snapshot.latestEventId;
        const initialReplies = snapshot.messages.filter(message => message.role === "assistant" &&
          message.status === "final" && !provisional.has(message.id));
        await stream(req, res, {
          gatewayId,
          signal: lifetime.signal, after: resume, replaying, initialState, initialTurnId: snapshot.session.currentTurnId,
          initialProgress: !replaying || initialState === "running" ? initialProgress : undefined, initialReplies,
          unexportedMessages: snapshot.unexportedMessages, copies,
          project: async (m, options) => {
            const history = sends.confirmHistory(key, [m]);
            if (runtime) return withReceiptIdentity(m, history);
            const { refs: documentRefs, resolveLink } = documents.projectMessage(
              key, snapshot.session, m, snapshot.mediaWorkspace, options
            );
            const projected = await media.project(key, snapshot.session, m,
              { ...options, workspace: snapshot.mediaWorkspace, signal: lifetime.signal, documentTarget: resolveLink });
            return withReceiptIdentity(documentRefs.length ? { ...projected, documentRefs } : projected, history);
          },
          initialExtensions: snapshot.session.extensions, slashCatalog: snapshot.session.slashCatalog,
          progress: (status, currentTurnId, live, extensions, goal) => readWithin(() => peer.progress({
            ...snapshot.session, status, currentTurnId, extensions, checkIdleProgress: true,
            ...(goal ? { goal } : {}),
          }, live)),
          writable: snapshot.session.writable, holdSessionWrites: config.holdSessionWrites === true, capabilities: snapshot.session.capabilities,
          initialSendModes: snapshot.session.sendModes,
          change: (cursor) => shared("delta", cursor, (signal) => peer.changes(cursor, signal)),
          latest: async () => (await head()).latestEventId,
          interval: Math.min(config.streamWindowMs ?? 200, peer.maxStreamIntervalMs ?? Infinity),
          ping: config.pingMs, backpressure: config.backpressureMs,
          activityOwner: activityOwner(snapshot.session), sessionId: key, metrics, queueDepth: () => sends.queueDepth(), activeStreams: () => streams.size,
          cancelQueued: () => peer.hasCancelableQueue(),
          native,
          context: registry.parse(key)?.platform.telemetry?.supported ? () => shared("context", null, () => telemetry.readL1(key)) : undefined,
          publications: executionOnly ? [] : [...publications.map(item => item.subscribe
            ? { ...item, subscribe: listener => item.subscribe(listener, key) }
            : { ...item, read: () => readWithin(() => item.read(key)) }),
            scheduledTaskUpdates(readTasks),
            { event: "slashCatalogChanged", revision: value => JSON.stringify(value),
              read: () => catalogs.activeHint(key) }],
          deliveries: (cursor) => cursor === undefined ? files.recentDeliveries(key) : files.newDeliveries(key, cursor),
        });
      } finally {
        res.removeListener("close", release);
        req.removeListener("aborted", release);
        shutdown.removeEventListener("abort", onShutdown);
        release();
        native?.close();
      }
    } else {
      throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用该入口对应的方法");
    }
  }
  async function downloadAttachment(id, req, res, url) {
    const asset = attachmentDownload(req.url) && media.userAttachment(id, url.search === "?thumb=1" ? "thumb" : "full");
    if (asset) return downloadMedia(media, asset, req, res, shutdown);
    return files.download(id, req, res);
  }
  return { handle, downloadAttachment, media, documents };
}
