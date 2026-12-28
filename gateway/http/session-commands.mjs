import { timed } from "../runtime/request-timing.mjs";
import { relationHeader } from "../contracts/session-topology.mjs";
import { HttpError } from "../shared/common.mjs";
import { richMessageSource } from "../contracts/rich-media-source.mjs";
import { safeCopies } from "../application/rich-text.mjs";
import { splitSessionKey } from "../contracts/session-key.mjs";
import { admitSubmission, validOperationId } from "../storage/operations.mjs";
import { attachmentIdentities } from "../storage/attachments.mjs";
import { validRuntimeOperationId } from "../contracts/operation-key.mjs";
import { matchOperationPath } from "../contracts/mobile-routes.mjs";
import { validateRuntimeOperation } from "./runtime-routes.mjs";

export function workReference(value) {
  if (value === undefined) return undefined;
  if (!value || !["projectId", "taskId"].every((key) => typeof value[key] === "string" &&
    /^[A-Za-z0-9._:-]{1,120}$/.test(value[key]))
    || !Number.isSafeInteger(value.generation) || value.generation < 1) {
    throw new HttpError(400, "INVALID_WORK", "任务及执行轮次格式有误");
  }
  return { projectId: value.projectId, taskId: value.taskId, generation: value.generation };
}

function executionSession(session) {
  const { project, apm, ...execution } = session;
  return execution;
}

export function executionReceipt(receipt) {
  const { work, ...view } = receipt;
  if (view.result?.session) view.result = { ...view.result, session: executionSession(view.result.session) };
  if (view.result?.operation) view.result = { ...view.result, operation: executionReceipt(view.result.operation) };
  if (view.initialOperation) view.initialOperation = executionReceipt(view.initialOperation);
  return view;
}

export function resolveInitialDelivery({ sessionId, createOperationId, initialOperationId, firstMessageMode, initialMessageSha256, createReceipt, sends }) {
  if (!initialOperationId) {
    return {
      initialDelivery: { recorded: false, verified: false, state: "no_initial_message" },
      initialDeliveryVerified: false,
      initialDeliveryState: "no_initial_message",
    };
  }
  if (firstMessageMode === "inline" && initialOperationId === createOperationId) {
    const receiptState = createReceipt?.receiptState;
    const completed = receiptState === "completed";
    const state = completed ? "inline_completed" : (receiptState ?? "evidence_missing");
    const initialDelivery = {
      recorded: Boolean(createReceipt),
      verified: completed && Boolean(initialMessageSha256),
      state,
      mode: "inline",
      sessionId,
      operationId: initialOperationId,
      ...(initialMessageSha256 ? { textSha256: initialMessageSha256 } : {}),
    };
    return {
      initialDelivery,
      initialDeliveryVerified: initialDelivery.verified,
      initialDeliveryState: state,
    };
  }
  const prov = sends?.operationProvenance?.(sessionId, initialOperationId);
  if (!prov) {
    return {
      initialDelivery: {
        recorded: false,
        verified: false,
        state: "evidence_missing",
        mode: firstMessageMode ?? "after_create",
        sessionId,
        operationId: initialOperationId,
      },
      initialDeliveryVerified: false,
      initialDeliveryState: "evidence_missing",
    };
  }
  const shaOk = !initialMessageSha256 || !prov.textSha256 || prov.textSha256 === initialMessageSha256;
  const verified = Boolean(prov.verified && prov.sessionId === sessionId && shaOk);
  const state = verified ? prov.state : (!shaOk ? "prompt_mismatch" : prov.state);
  const initialDelivery = { ...prov, verified, state, mode: firstMessageMode ?? "after_create" };
  return {
    initialDelivery,
    initialDeliveryVerified: verified,
    initialDeliveryState: state,
  };
}

const validPublicOperation = id => validOperationId(id) || validRuntimeOperationId(id);

export function sessionCommandsHttp({ body, json, delivery, lifecycle, sends, files, holdSessionWrites }) {
  const opConflict = () => new HttpError(409, "OP_CONFLICT", "该操作编号已用于另一条请求");
  const attachIdentities = (receipt, includeText) => {
    if (!includeText || !files?.resolveDetailed || !Array.isArray(receipt?.attachmentIds) || !receipt.attachmentIds.length) {
      return receipt;
    }
    return { ...receipt, attachments: attachmentIdentities(files.resolveDetailed(receipt.attachmentIds, receipt.sessionId)) };
  };
  const sendView = (receipt, key, runtime, executionOnly) => {
    const view = executionOnly ? executionReceipt(receipt) : richMessageSource(key) ? safeCopies(receipt) : receipt;
    return runtime ? { ...view, sessionKey: key } : view;
  };
  return {
    async create(req, res, runtime, executionOnly) {
      if (holdSessionWrites) {
        throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后新建会话");
      }
      const input = await body(req);
      if (!input || typeof input !== "object" || Array.isArray(input)) throw new HttpError(400, "INVALID_JSON", "请提交会话创建参数");
      if (runtime) validateRuntimeOperation(input, true);
      const { platform, ...rest } = input;
      if (platform !== undefined && rest.agent !== undefined && platform !== rest.agent) throw new HttpError(422, "INVALID_AGENT", "请选择同一个平台");
      const operationId = rest.operationId ?? rest.clientOpId;
      if (validPublicOperation(operationId) && sends.get(operationId)) throw opConflict();
      const created = await delivery.create({ ...rest, agent: rest.agent ?? platform });
      const session = executionOnly ? executionSession(created.session) : created.session;
      const key = session.id;
      const receipt = operationId === undefined ? undefined : lifecycle.receipt?.(operationId);
      const outcome = receipt && {
        operationId, sessionId: key, receiptState: receipt.receiptState,
        ...(receipt.canResume ? { canResume: true } : {}),
      };
      const status = receipt?.canResume ? 202 : runtime && created.replayed ? 200 : 201;
      if (!runtime) { json(res, status, { ok: true, ...created, ...outcome, session }); return; }
      const { platform: agent, id } = splitSessionKey(key);
      json(res, status, { ok: true, ...created, ...outcome,
        session: { ...session, sessionKey: key, platform: agent, nativeId: id, cwd: session.cwd ?? rest.cwd ?? null, createdAt: session.createdAt ?? session.updatedAt } });
    },
    async send(req, res, key, peer, { runtime = false, executionOnly = false, forceSteer = false } = {}) {
      const content = await body(req);
      const operationId = content?.operationId ?? content?.clientOpId;
      if (content?.activeChange !== undefined || content?.includeChanges === true) {
        throw new HttpError(410, "WORK_CHANGES_MOVED", "项目变更由 APM 工作台管理");
      }
      if (runtime) validateRuntimeOperation(content, true);
      if (!forceSteer && content?.queueAction !== undefined) {
        const action = content.queueAction;
        if (!validPublicOperation(operationId) || !validPublicOperation(action?.operationId) ||
            !["check","cancel","skip","promote"].includes(action?.action) || operationId === action.operationId ||
            Object.keys(content).some(k => !["operationId","clientOpId","queueAction"].includes(k)) ||
            content.clientOpId !== undefined && content.clientOpId !== operationId) {
          throw new HttpError(422, "INVALID_QUEUE_ACTION", "请选择待处理的排队消息");
        }
        if (sends.get(operationId)) throw opConflict();
        const result = await lifecycle.run(key + ":queue-action", content, async () => {
          const change = await delivery.queueAction(key, action.operationId, action.action);
          if (!change) throw new HttpError(404, "OPERATION_NOT_FOUND", "没有找到此会话的排队操作");
          if (change.changed === false) throw new HttpError(409, "QUEUE_ACTION_CONFLICT", "原操作已推进，请先核对回执");
          return {
            operation: executionReceipt(change.receipt),
            ...(change.promoted ? { promoted: executionReceipt(change.promoted) } : {}),
            ...(change.promotionError ? { promotionError: change.promotionError } : {}),
            ...(change.recalledInput ? { recalledInput: change.recalledInput } : {}),
          };
        });
        if (result.promotionError) {
          const { status, code, message } = result.promotionError;
          json(res, status, { ...result, ok: false, code, message, retryable: false });
        } else {
          json(res, 200, { ok: true, ...result, operation: executionOnly ? executionReceipt(result.operation) : result.operation });
        }
        return;
      }
      if (forceSteer && content?.mode !== undefined && content.mode !== "steer") {
        throw new HttpError(422, "INVALID_SEND_MODE", "此入口用于即时引导");
      }
      const rawImmediate = runtime && !forceSteer && content?.mode === "immediate";
      const mode = forceSteer || rawImmediate ? "steer" : content?.mode;
      if (content?.fallbackToQueue !== undefined && typeof content.fallbackToQueue !== "boolean") {
        throw new HttpError(422, "INVALID_SEND_MODE", "fallbackToQueue 需要布尔值");
      }
      const fallbackToQueue = content?.fallbackToQueue === true;
      if (fallbackToQueue && mode !== "steer") {
        throw new HttpError(422, "INVALID_SEND_MODE", "仅即时引导或 immediate 模式支持 fallbackToQueue");
      }
      const list = content?.attachments === undefined ? [] : content.attachments;
      if (!Array.isArray(list) || list.length > 8) {
        throw new HttpError(422, "INVALID_ATTACHMENTS", "一次最多发送 8 个附件");
      }
      const attachmentIds = list.map((item) => typeof item === "string" ? item : item?.id);
      if (attachmentIds.some((id) => typeof id !== "string") || new Set(attachmentIds).size !== attachmentIds.length) {
        throw new HttpError(422, "INVALID_ATTACHMENTS", "请选择不同的有效附件");
      }
      if (peer.attachmentMode === "none" && attachmentIds.length) {
        throw new HttpError(422, "ATTACHMENTS_UNAVAILABLE", peer.attachmentUnavailableMessage ?? "当前会话暂不支持发送附件");
      }
      if (mode !== undefined && !["queue", "steer"].includes(mode)) {
        throw new HttpError(422, "INVALID_SEND_MODE", "请选择排队发送或即时引导");
      }
      if (content?.isolated !== undefined && typeof content.isolated !== "boolean") {
        throw new HttpError(422, "INVALID_MESSAGE", "isolated 需要布尔值");
      }
      const text = content?.text === undefined ? "" : content.text;
      if (typeof text !== "string" || (!text.trim() && !attachmentIds.length) || text.length > 12000
        || !validPublicOperation(operationId)
        || (content.clientOpId !== undefined && content.clientOpId !== operationId)) {
        throw new HttpError(400, "INVALID_MESSAGE", "请提供正文或附件，并使用同一个有效操作编号");
      }
      const relation = relationHeader(content.relation);
      if (mode === "steer") {
        if (lifecycle.receipt?.(operationId)) throw opConflict();
        const expectedTurnId = content.expectedTurnId;
        const start = expectedTurnId === undefined;
        if ((!start && !validOperationId(expectedTurnId)) || content.work !== undefined) {
          throw new HttpError(422, "INVALID_STEER", "即时引导需要有效的当前轮编号");
        }
        const previous = delivery.receipt(operationId);
        const { submission } = await timed("admission", () => admitSubmission(() => peer.steer({
          operationId, expectedTurnId: start ? null : expectedTurnId, text, attachmentIds, relation,
          requestedMode: rawImmediate ? "immediate" : "steer", fallbackToQueue,
          unpinnedImmediate: rawImmediate && fallbackToQueue && start,
        })));
        const receipt = await timed("submit", () => submission);
        json(res, 202, sendView(runtime && previous ? { ...receipt, replayed: true } : receipt, key, runtime, executionOnly));
        return;
      }
      if (executionOnly && content.work !== undefined) throw new HttpError(422, "WORK_CONTEXT_UNAVAILABLE", "请从工作台提交任务绑定");
      const input = {
        clientOpId: operationId, text, attachmentIds, relation, work: workReference(content.work), isolated: content.isolated === true, useMobileModel: true,
      };
      if (lifecycle.receipt?.(operationId)) throw opConflict();
      const previous = delivery.receipt(operationId);
      const { submission } = await timed("admission", () => admitSubmission(() => delivery.send(peer, input, peer.forceQueue || mode === "queue")));
      if (req.headers.prefer === "respond-async") {
        void Promise.resolve(submission).catch(() => { });
        json(res, 202, sendView({ ok: true, ...delivery.receipt(operationId), ...(runtime && previous ? { replayed: true } : {}) }, key, runtime, executionOnly));
      } else {
        const receipt = await timed("submit", () => submission);
        json(res, 202, sendView(runtime && previous ? { ...receipt, replayed: true } : receipt, key, runtime, executionOnly));
      }
    },
    lookup(req, res, path, runtime, executionOnly, url) {
      const operation = matchOperationPath(path, { allowByRef: true });
      if (operation && req.method === "GET") {
        let operationId;
        try { operationId = decodeURIComponent(operation.segment); }
        catch { throw new HttpError(400, "INVALID_OPERATION", "操作编号格式有误"); }
        if (!validPublicOperation(operationId)) throw new HttpError(400, "INVALID_OPERATION", "操作编号格式有误");
        const includeText = runtime && url?.searchParams.get("includeText") === "1";
        let receipt = delivery.receipt(operationId, operation.byRef, { includeText });
        if (receipt) {
          receipt = attachIdentities(receipt, includeText);
          if (runtime && !receipt.kind) receipt = { ...receipt, kind: "message_send" };
        } else if (!operation.byRef) {
          receipt = lifecycle.receipt?.(operationId);
          const creation = lifecycle.creationByOperation?.(operationId);
          const createdSessionId = creation?.sessionId ?? receipt?.sessionId ?? receipt?.result?.session?.id ?? receipt?.result?.sessionId;
          const isSessionCreate = Boolean(creation || receipt?.kind === "session_create" || receipt?.result?.session?.id);
          if (isSessionCreate && createdSessionId) {
            const initialOpId = creation?.initialOperationId ?? receipt?.initialOperationId ??
              receipt?.result?.initialOperationId ?? receipt?.result?.operation?.operationId ?? null;
            const rawChild = initialOpId && initialOpId !== operationId
              ? delivery.receipt(initialOpId, false, { includeText }) : undefined;
            const child = rawChild?.sessionId === createdSessionId ? attachIdentities(rawChild, includeText) : undefined;
            const initialMessageSha256 = creation?.initialMessageSha256 ?? receipt?.initialMessageSha256 ?? receipt?.result?.initialMessageSha256 ?? null;
            const initialText = child?.text ?? creation?.initialMessageText ?? undefined;
            const deliveryInfo = resolveInitialDelivery({
              sessionId: createdSessionId,
              createOperationId: operationId,
              initialOperationId: initialOpId,
              firstMessageMode: creation?.firstMessageMode ?? receipt?.result?.firstMessageMode ?? null,
              initialMessageSha256,
              createReceipt: receipt,
              sends,
            });
            receipt = {
              ...(receipt ?? { operationId, receiptState: "completed" }),
              kind: "session_create",
              operationId,
              createOperationId: operationId,
              sessionId: createdSessionId,
              ...(initialOpId ? { initialOperationId: initialOpId } : {}),
              ...(initialMessageSha256 ? { initialMessageSha256 } : {}),
              ...(creation ? {
                agent: creation.agent,
                cwd: creation.cwd,
                model: creation.model,
                title: creation.title,
                firstMessageMode: creation.firstMessageMode,
                createdAt: creation.createdAt,
              } : {}),
              ...deliveryInfo,
              ...(child ? { initialOperation: child } : {}),
              ...(includeText && typeof initialText === "string" ? { text: initialText } : {}),
              ...(includeText && child?.attachments ? { attachments: child.attachments } : {}),
              ...(receipt?.result ? {
                result: {
                  ...receipt.result,
                  sessionId: createdSessionId,
                  ...(child ? { operation: child } : {}),
                },
              } : {}),
            };
          } else {
            const childId = receipt?.result?.deliveryOperationId ?? receipt?.result?.operation?.operationId;
            if (childId && receipt.result.sessionId) {
              const child = delivery.receipt(childId, false, { includeText });
              if (child?.sessionId === receipt.result.sessionId) {
                const enrichedChild = attachIdentities(child, includeText);
                receipt = { ...receipt, sessionId: enrichedChild.sessionId,
                  receiptState: enrichedChild.receiptState, result: { sessionId: enrichedChild.sessionId, operation: enrichedChild } };
              }
            }
          }
        }
        if (!receipt) throw new HttpError(404, "OPERATION_NOT_FOUND", "没有找到此操作的回执");
        const view = executionOnly ? executionReceipt(receipt) : richMessageSource(receipt.sessionId) ? safeCopies(receipt) : receipt;
        json(res, 200, runtime ? { ok: true, ...view, sessionKey: view.sessionId ?? view.result?.session?.id } : { ok: true, ...view });
        return true;
      }
      return false;
    },
  };
}
