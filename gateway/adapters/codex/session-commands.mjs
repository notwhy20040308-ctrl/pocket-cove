import { approvalPolicies, sandboxes } from "../../contracts/session-permissions.mjs";
import { permissionValues } from "./permission-values.mjs";
import { creationParameters, resolveModelParameterDefaults, validateSessionParameters } from "../../contracts/session-parameters.mjs";
import { deliverAsyncAnswer } from "./async-question.mjs";
import { codexImages, codexInput, hasCodexImages, imagesNeedDesktop } from "./input.mjs";
import { codexFileCommands } from "./slash-commands.mjs";
import { desktopGoalEntry } from "./goal-command.mjs";
import { HttpError, summarize } from "../../shared/common.mjs";
import { logPage } from "../history/log-feed.mjs";

const queuedLine = /^Queued message ([A-Za-z0-9_-]{1,128}) for thread ([A-Za-z0-9_-]{1,128})\.$/m;
const requiredApprovalFields = ["mcp_elicitations", "rules", "sandbox_approval"];
const allowedApprovalFields = new Set([...requiredApprovalFields, "request_permissions", "skill_approval"]);

const waitForOriginalOwner = () => new HttpError(503, "WAITING_FOR_NATIVE_OWNER", "等待原 Codex 桌面连接恢复");

function validApprovalPolicy(value) {
  if (approvalPolicies.includes(value)) return true;
  if (value === null || typeof value !== "object" || Array.isArray(value) || Object.keys(value).length !== 1) return false;
  const settings = value.granular;
  return settings !== null && typeof settings === "object" && !Array.isArray(settings)
    && requiredApprovalFields.every(key => Object.hasOwn(settings, key))
    && Object.entries(settings).every(([key, enabled]) => allowedApprovalFields.has(key) && typeof enabled === "boolean");
}

export function codexSessionCommands({ ensureRpc, nativeId, get, recordFor, titles, project, bridge, desktop, stop, codexWorkFact, config, runCli, queueReady, permissions }) {
  const managed = config.codexManagedInstance === true;

  async function prepareSend(id, { attachments } = {}) {
    const needsNativeImage = hasCodexImages(attachments);
    if (managed) return { kind: "background", acceptsRunningQueue: true };
    if (desktop?.has(id) || (!bridge.has(id) && desktop?.candidate?.(id))) {
      try {
        const selection = await desktop.checkQueue(id);
        return { kind: "native", acceptsRunningQueue: true, selection };
      } catch {
        if (!needsNativeImage && await queueReady?.()) return { kind: "native-queue-only", acceptsRunningQueue: false };
        return { kind: "owner-wait", acceptsRunningQueue: !needsNativeImage };
      }
    }
    if (needsNativeImage) return { kind: "owner-wait", acceptsRunningQueue: false };
    if (bridge.has(id)) return { kind: "bridge", acceptsRunningQueue: false };
    if (await queueReady?.()) return { kind: "native-queue-only", acceptsRunningQueue: false };
    return { kind: "owner-wait", acceptsRunningQueue: true };
  }

  async function enqueueInAppServer(threadId, input, operationId) {
    return ensureRpc().withWriter(async (rpc, retain) => {
      retain(threadId);
      await rpc.call("thread/resume", { threadId, excludeTurns: true });
      const result = await rpc.call("thread/queue/add", {
        threadId,
        input,
        clientUserMessageId: operationId,
      });
      const ticket = result?.queuedSubmission?.id;
      if (typeof ticket !== "string" || !ticket) throw new Error("Codex queue acknowledgement is missing");
      // The enqueue acknowledgement stays valid if a concurrent turn wins the start.
      const started = await rpc.call("thread/queue/start", { threadId, queuedSubmissionId: ticket }).catch(() => null);
      return { admissionId: ticket, queueDisposition: "accepted",
        ...(typeof started?.turn?.id === "string" ? { turnId: started.turn.id } : { startUnconfirmed: true }) };
    });
  }

  return {
    submitAsyncAnswer(id, turnId, text, clientId) {
      if (!managed) return desktop.submitAsyncAnswer(id, turnId, text, clientId);
      return ensureRpc().withWriter(async (rpc, retain) => {
        retain(id);
        const { thread } = await rpc.call("thread/resume", { threadId: id, excludeTurns: true }).catch(() => ({}));
        return deliverAsyncAnswer((method, params) => rpc.call(method, params), thread, id, turnId, text, clientId);
      });
    },
    async discoverSlashCommands(id) {
      if (desktop) return desktop.discoverSlashCommands(id);
      const files = await codexFileCommands(config.codexHome, managed ? config.codexHome : "", managed && (async (input, checkpoint, operationId) => {
        if ((await get(id)).archived) throw new HttpError(409, "SESSION_READ_ONLY", "会话已归档");
        checkpoint({ nativeId: id });
        try {
          const result = await enqueueInAppServer(id, input, operationId);
          return { receiptState: "accepted", admissionId: result.admissionId, turnId: result.turnId };
        } catch { return { receiptState: "uncertain" }; }
      }));
      return [desktopGoalEntry, ...files];
    },
    async create(input = {}) {
      const { cwd, title, model, approvalPolicy, sandbox, onCreated } = input;
      const { contextWindowTokens, autoCompactTokens } = validateSessionParameters({
        ...resolveModelParameterDefaults("codex", model, config.modelOverrides), ...creationParameters("codex", input),
      });
      if (approvalPolicy !== undefined && !validApprovalPolicy(approvalPolicy)) {
        throw new HttpError(422, "INVALID_APPROVAL_POLICY", "请选择当前平台支持的审批策略");
      }
      if (sandbox !== undefined && !sandboxes.includes(sandbox)) {
        throw new HttpError(422, "INVALID_SANDBOX", "请选择当前平台支持的沙箱权限");
      }
      const durableTitle = title || "Codex 会话";
      function extensions(settings) {
        const values = permissionValues(settings?.sandbox, settings?.approvalPolicy);
        return values.sandbox && values.approvalPolicy ? values : undefined;
      }
      const fallbackSession = (thread, writable, settings) => ({
        ...summarize("codex", thread.id, durableTitle, new Date().toISOString(),
          { preview: "", writable, status: "idle" }),
        workspace: cwd || thread.cwd || "",
        ...(settings && { extensions: settings }),
        canArchive: managed,
        platformTitle: title || "",
        cleanedFirstPrompt: "",
        ...(config.codexAccount ? { accountRef: "codex:local" } : {}),
      });
      let checkpointed;
      const record = (thread, nativeSettings) => {
        const id = thread?.id;
        if (typeof id !== "string" || !nativeId.test(id) || checkpointed === id) return;
        onCreated?.(id, fallbackSession(thread, managed || Boolean(desktop?.has(id) || bridge.has(id)), extensions(nativeSettings)));
        checkpointed = id;
        permissions?.created(id, nativeSettings);
      };
      let started;
      try {
        const params = { ephemeral: false };
        if (contextWindowTokens !== undefined || autoCompactTokens !== undefined) {
          params.config = {
            ...(contextWindowTokens !== undefined && { model_context_window: contextWindowTokens }),
            ...(autoCompactTokens !== undefined && { model_auto_compact_token_limit: autoCompactTokens }),
          };
        }
        if (input.modelProvider) params.modelProvider = input.modelProvider;
        if (input.historyMode) params.historyMode = input.historyMode;
        if (input.effort) {
          if (!["none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra"].includes(input.effort))
            throw new HttpError(422, "INVALID_EFFORT", "模型思考强度无效");
          params.config = { ...params.config, model_reasoning_effort: input.effort };
        }
        if (cwd) params.cwd = cwd;
        if (model) params.model = model;
        if (approvalPolicy !== undefined) params.approvalPolicy = approvalPolicy;
        if (sandbox !== undefined) params.sandbox = sandbox;
        if (!managed) {
          started = await desktop?.createThread?.(params, durableTitle, record);
          if (started === undefined) {
            throw new HttpError(409, "CODEX_OWNER_UNAVAILABLE", "创建交互会话需要连接原 Codex 桌面");
          }
        } else started = await ensureRpc().withWriter(async (rpc, retain) => {
          const result = await rpc.call("thread/start", params);
          const id = result?.thread?.id;
          if (nativeId.test(id ?? "")) {
            retain(id);
            record(result.thread, result);
            // Naming materializes an empty native rollout before the writer exits.
            await rpc.call("thread/name/set", { threadId: id, name: durableTitle });
          }
          return result;
        });
      } catch (error) {
        if (error instanceof HttpError) throw error;
        throw new HttpError(502, "CODEX_CREATE_FAILED", "创建 Codex 会话失败：" + (error?.message || "app-server 不可用"));
      }
      const thread = started?.thread;
      const threadId = typeof thread?.id === "string" ? thread.id : "";
      if (!nativeId.test(threadId)) {
        throw new HttpError(502, "CODEX_CREATE_FAILED", "Codex 未返回有效会话编号");
      }
      record(thread, started);
      for (let i = 0; i < 20; i++) {
        try {
          const found = await get(threadId);
          const [result, sessionTitles] = await Promise.all([
            logPage(found.file, found.scope, recordFor(found.id), null, 2).catch(() => ({ messages: [], status: "idle" })),
            titles(),
          ]);
          const session = await project(found, title || sessionTitles.get(threadId), found.file,
            { writable: managed || Boolean(desktop?.has(threadId) || bridge.has(threadId)), status: result.status });
          const initialPermissions = extensions(started);
          return { id: threadId, session: initialPermissions
            ? { ...session, extensions: { ...session.extensions, ...initialPermissions } } : session };
        } catch {
          await new Promise((resolve) => setTimeout(resolve, 120));
        }
      }
      return { id: threadId, session: fallbackSession(thread, managed || Boolean(bridge.has(threadId) || desktop?.has(threadId)), extensions(started)) };
    },
    prepareSend,
    ...(desktop ? {
      cancelNativeQueued: (id, admissionId) => desktop.cancelQueued(id, admissionId),
      retryQueuedStart: (id, admissionId, canStart) => desktop.retryQueuedStart(id, admissionId, canStart),
    } : {}),
    prepareImages(_id, items, route) {
      if (route?.kind === "native" || route?.kind === "background") return codexImages(items);
      if (hasCodexImages(items)) throw imagesNeedDesktop();
    },
    async validateSend(id, _profile, prepared) {
      const route = prepared ?? await prepareSend(id);
      if (route.kind === "owner-wait") throw waitForOriginalOwner();
      const row = await get(id);
      if (row.archived) throw new HttpError(409, "SESSION_READ_ONLY", "已归档的 Codex 会话不可写入");
      return route;
    },
    canReconcile: (id) => desktop?.has(id) || !bridge.has(id) || bridge.canReconcile(id),
    async observe(id, operationId, reference, _observationOffset, late, _createdAt, observation) {
      if (!desktop?.has(id) && bridge.has(id)) return bridge.observe(id, operationId);
      const fact = await codexWorkFact((await get(id)).file, id, operationId, reference, stop?.resolve(operationId),
        desktop?.controls?.(id), late, observation);
      if (fact || !observation?.checkQueuePresence || !desktop?.hasQueuedAdmission) return fact;
      const { admissionId } = observation;
      const present = await desktop.hasQueuedAdmission(id, admissionId).catch(() => undefined);
      if (present === false && observation.checkInlineStart) {
        return { operationId, sessionId: "codex:" + id, state: "unconfirmed", admissionId, queueEmpty: true };
      }
      if (present) {
        return { operationId, sessionId: "codex:" + id, state: "queued", admissionId, queuePresent: true };
      }
    },
    async send(id, text, operationId, reference, items, isWorkChange, _mode, selection, images) {
      const route = selection ?? await prepareSend(id, { attachments: items });
      if (route.kind === "owner-wait") throw waitForOriginalOwner();
      if (hasCodexImages(items) && !images?.length) throw imagesNeedDesktop();
      if (route.kind === "bridge") return bridge.send(id, text, operationId);
      try {
        const label = isWorkChange ? "AgentPocket 协作" : "AgentPocket";
        const prompt = `【${label} ${reference}】\n${text}`;
        if (route.kind === "native") return await desktop.enqueue(id, prompt, operationId, route.selection, images ?? []);
        if (route.kind === "native-queue-only") {
          // The bare queue command persists input for the original owner and never resumes the thread.
          const { stdout } = await runCli(["queue", "--thread", id, "--message=" + prompt], 10_000);
          const native = queuedLine.exec(stdout);
          if (native?.[2] === id) return { admissionId: native[1], queueDisposition: "accepted", startUnconfirmed: true };
          let json;
          try { json = JSON.parse(stdout); } catch { /* Only a native UI receipt can confirm admission. */ }
          const ticket = json?.message_id ?? json?.messageId;
          const thread = json?.thread_id ?? json?.threadId;
          if (thread === id && nativeId.test(ticket ?? "")) {
            return { admissionId: ticket, queueDisposition: "accepted", startUnconfirmed: true };
          }
          // Historic transports may take effect without a usable acknowledgement.
          return { startUnconfirmed: true };
        }
        return await enqueueInAppServer(id, codexInput(prompt, images), operationId);
      } catch (error) {
        if (error instanceof HttpError) throw error;
        throw new HttpError(502, "DELIVERY_UNCERTAIN", "Codex 入队回执未确认，请检查原会话");
      }
    },
  };
}
