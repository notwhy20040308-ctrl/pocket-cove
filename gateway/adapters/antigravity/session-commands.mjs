import { HttpError, summarize } from "../../shared/common.mjs";

export function antigravitySessionCommands({ native, get, page, invalidateListing, fullContent, config, useNative, bridge }) {
  return {
    async create({ cwd, title, initialMessage, model, approvalPolicy, sandbox, onCreated } = {}) {
      if (approvalPolicy !== undefined || sandbox !== undefined) {
        throw new HttpError(422, "CREATE_POLICY_UNSUPPORTED", "当前平台的新会话沿用原生审批与权限配置");
      }
      const ideCreate = config.antigravityAgentApi?.connectionFile || config.antigravityAgentApi?.createIdeVersion;
      const firstText = typeof initialMessage === "string" ? initialMessage.trim() : "";
      if (!firstText) {
        throw new HttpError(422, "INITIAL_MESSAGE_REQUIRED", "新建 Antigravity 会话需要填写首条消息");
      }
      const createdSession = id => ({
        ...summarize("antigravity", id, title || ("Antigravity · " + id.slice(0, 8)), new Date().toISOString(),
          { preview: firstText.replace(/\s+/g, " "), writable: true, status: ideCreate ? "idle" : "running" }),
        platformTitle: title || "", ...(cwd ? { workspace: cwd } : {}),
        sessionKind: "primary", subagentCount: 0, activeSubagentCount: 0,
        cleanedFirstPrompt: firstText.slice(0, 80),
        ...(config.antigravityUsageSnapshot !== null ? { accountRef: "antigravity:local", sessionContext: true } : {}),
      });
      const { id } = await native.create({ cwd, initialMessage: firstText, model, onCreated: id => onCreated?.(id, createdSession(id)) });
      invalidateListing();
      if (ideCreate) return { id, session: createdSession(id) };
      for (let i = 0; i < 20; i++) {
        try {
          const found = await page(id, null, 2, 128 * 1024);
          return {
            id,
            session: {
              ...found.session,
              ...(title && !found.session.platformTitle ? { platformTitle: title } : {}),
            },
          };
        } catch {
          await new Promise((resolve) => setTimeout(resolve, 125));
        }
      }
      return { id, session: createdSession(id) };
    },
    async validateSend(id, modelProfile, _prepared, { mode } = {}) {
      if (modelProfile) {
        if (!useNative(id)) throw new HttpError(409, "MODEL_SETTINGS_UNAVAILABLE", "请打开原 Antigravity 会话后重发");
        return { ...await native.prepareProfileDelivery(id, modelProfile), gatewayQueued: mode === "queue" };
      }
      if (useNative(id)) {
        const row = await get(id).catch(error => {
          if (error.code !== "SESSION_NOT_FOUND") throw error;
          return undefined;
        });
        const connection = await native.validate(id, { requireTrajectory: !row });
        return connection.mode === "cli" ? connection : { connection, gatewayQueued: mode === "queue" };
      }
      await get(id);
      if (!bridge.has(id)) throw new HttpError(409, "SESSION_READ_ONLY", "此 Antigravity 会话暂可阅读，发送请使用桌面端");
    },
    prepareImages(_id, items, selection) {
      if (selection?.connection && selection.supportsImages !== false) return native.prepareImages(items, selection.connection);
    },
    canReconcile: (id) => useNative(id) || bridge.canReconcile(id),
    async observe(id, operationId, reference, observationOffset, _mode, _createdAt, factContext) {
      if (!useNative(id)) return bridge.observe(id, operationId);
      const row = await get(id).catch(error => {
        if (error.code !== "SESSION_NOT_FOUND") throw error;
        return undefined;
      });
      if (row) {
        return native.observe(id, operationId, reference, row.file, record => fullContent(id, record), observationOffset, factContext);
      }
      return native.observe(id, operationId, reference, undefined, undefined, observationOffset, factContext);
    },
    async send(id, text, clientOpId, reference, _attachments, _tracked, _mode, selection, media) {
      const result = await (useNative(id) ? native.send(id, text, reference, selection, media)
        : bridge.send(id, "[来自手机 AgentPocket]\n" + text, clientOpId));
      invalidateListing();
      return result;
    },
  };
}
