import { randomUUID } from "node:crypto";
import { stat } from "node:fs/promises";
import { isAbsolute, resolve } from "node:path";
import { HttpError, sha } from "../shared/common.mjs";
import { creationParameters } from "../contracts/session-parameters.mjs";
import { FirstMessage } from "../contracts/session-commands.mjs";
import { sessionActionSemantics } from "../contracts/platform-descriptor.mjs";

export async function createSession({ registry, aliases, sendFirst, projectSession },
  input = {}, provision, sourceSettings) {
  const { agent, cwd = input.workspace, title, initialMessage, model, approvalPolicy, sandbox, operationId, clientOpId, purpose } = input;
  const parameters = creationParameters(agent, input);
  if (purpose !== undefined && purpose !== "managed") {
    throw new HttpError(422, "INVALID_SESSION_PURPOSE", "请选择受管会话或沿用当前桌面环境");
  }
  if (provision?.previous) return finishCreation(provision.previous);
  const platform = registry.get(agent);
  if (!platform?.capabilities.canCreate) {
    const available = [...registry.values()].filter(item => item.capabilities.canCreate).map(item => item.label).join(" 与 ");
    throw new HttpError(400, "UNSUPPORTED_AGENT", available ? "新建会话仅支持 " + available : "当前未开放新建会话");
  }
  const { capabilities: { firstMessage }, session: adapter } = platform;
  if (!adapter?.create) {
    throw Object.assign(new HttpError(501, "CREATE_UNAVAILABLE", "当前平台适配器暂未开放新建会话"), { preSideEffect: true });
  }
  let resolvedCwd;
  if (cwd !== undefined && cwd !== null && String(cwd).trim() !== "") {
    const text = String(cwd).trim().replace(/^\\\\\?\\/, "").replace(/^\/\/\?\//, "");
    if (!isAbsolute(text) || text.length > 260) {
      throw new HttpError(422, "INVALID_WORKSPACE", "工作目录需要填写有效的本机绝对路径");
    }
    try {
      if (!(await stat(text)).isDirectory()) throw new Error("not dir");
      resolvedCwd = resolve(text);
    } catch {
      throw new HttpError(422, "INVALID_WORKSPACE", "找不到指定的工作目录，请核对路径");
    }
  }
  const cleanTitle = typeof title === "string" ? title.trim() : "";
  if (cleanTitle.length > 120 || cleanTitle.includes("\n") || cleanTitle.includes("\r")) {
    throw new HttpError(422, "INVALID_TITLE", "会话标题需在 120 字以内且不包含换行");
  }
  const cleanMessage = typeof initialMessage === "string" ? initialMessage.trim() : "";
  if (cleanMessage.length > 12000) {
    throw new HttpError(422, "INVALID_MESSAGE", "首条消息过长，请控制在 12000 字以内");
  }
  if (sessionActionSemantics(platform.capabilities).requiresInitialMessage && !cleanMessage) {
    throw new HttpError(422, "INITIAL_MESSAGE_REQUIRED", "新建 " + platform.label + " 会话需要填写首条消息");
  }
  const cleanModel = typeof model === "string" && model.trim() ? model.trim() : undefined;
  if (cleanModel && cleanModel.length > 120) {
    throw new HttpError(422, "INVALID_MODEL", "模型名称格式有误");
  }

  const requestId = operationId ?? clientOpId;
  const initialOperationId = cleanMessage && (firstMessage === FirstMessage.INLINE ? requestId
    : firstMessage === FirstMessage.AFTER_CREATE ? "create-" + (requestId ? sha(requestId) : randomUUID()) : undefined);
  const initialMessageSha256 = cleanMessage ? sha(cleanMessage) : undefined;
  let confirmedId;
  function recordCreation(id, session) {
    if (confirmedId !== undefined && confirmedId !== id) {
      throw new HttpError(502, "CREATE_ID_MISMATCH", "原生新建会话编号与已记录编号不一致");
    }
    confirmedId = id;
    const snapshot = { ...session, id: agent + ":" + id };
    const receipt = { session: snapshot, ...(initialOperationId ? { initialOperationId } : {}),
      ...(initialMessageSha256 ? { initialMessageSha256 } : {}),
      ...(firstMessage ? { firstMessageMode: firstMessage } : {}),
      ...(sourceSettings && { resetModel: { model: cleanModel, effort: sourceSettings.effort ?? null,
        provider: sourceSettings.modelProvider ?? null } }) };
    provision?.recordCreation?.({
      sessionId: snapshot.id,
      createOperationId: requestId,
      initialOperationId: initialOperationId ?? null,
      initialMessageSha256: initialMessageSha256 ?? null,
      initialMessageText: cleanMessage || null,
      agent,
      cwd: resolvedCwd ?? snapshot.cwd ?? null,
      model: cleanModel ?? null,
      title: cleanTitle || snapshot.title || null,
      firstMessageMode: firstMessage ?? null,
      createdAt: new Date().toISOString(),
    });
    provision?.checkpoint(receipt);
    return receipt;
  }
  const created = await adapter.create({
    cwd: resolvedCwd,
    title: cleanTitle || undefined,
    initialMessage: cleanMessage || undefined,
    model: cleanModel,
    ...sourceSettings,
    ...parameters,
    approvalPolicy: approvalPolicy ?? undefined,
    sandbox: sandbox ?? undefined,
    ...(purpose === undefined ? {} : { purpose }),
    ...(provision ? { onCreated: recordCreation } : {}),
  });
  return finishCreation(recordCreation(created.id, created.session));

  async function finishCreation(receipt) {
    const { session, initialOperationId, initialMessageSha256: savedSha, resetModel, ...rest } = receipt;
    const resolvedMessageSha = savedSha ?? (typeof initialMessage === "string" && initialMessage.trim() ? sha(initialMessage.trim()) : undefined);
    const sessionKey = session.id;
    if (resetModel) {
      const target = registry.parse(sessionKey);
      if (!target?.platform.session.persistResetModel)
        throw new HttpError(409, "RESET_OWNER_UNAVAILABLE", "新会话已创建，等待原连接保存模型");
      await target.platform.session.persistResetModel(target.id, resetModel);
    }
    const cleanTitle = typeof title === "string" ? title.trim() : "";
    if (cleanTitle && !session.platformTitle) aliases.set(sessionKey, cleanTitle);
    let operation;
    if (initialOperationId && initialOperationId !== (operationId ?? clientOpId)) {
      try {
        operation = await sendFirst(sessionKey, {
          clientOpId: initialOperationId,
          text: initialMessage.trim(),
          firstMessage: true, useMobileModel: typeof model === "string" && Boolean(model.trim()),
        });
      } catch (error) {
        if (!error?.receipt) provision?.defer();
        operation = { ...error?.receipt, error: error?.code || "SEND_FAILED", message: error?.message || "首条消息发送待重试" };
      }
    }
    const projected = await projectSession(session);
    return {
      ...rest,
      session: projected,
      ...(initialOperationId && { initialOperationId }),
      ...(resolvedMessageSha && { initialMessageSha256: resolvedMessageSha }),
      ...(operation ? { operation } : {}),
    };
  }
}
