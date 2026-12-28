import { open } from "node:fs/promises";
import { setTimeout as sleep } from "node:timers/promises";
import { HttpError, sha } from "../../shared/common.mjs";
import { incompleteTurnInput } from "../../contracts/turn-actions.mjs";
import { pocketInputPrefix } from "./native-connection.mjs";
import { cascadeField, executionId, ownsNativeStep, nativeUserInput } from "./native-step-turn.mjs";
import { needsFullContent } from "./full-transcript.mjs";

const fromPlatform = /^The following is a <SYSTEM_MESSAGE>[^\n]*\n\n<SYSTEM_MESSAGE>\n\[Message\][^\n]* content=/;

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
  const match = body.match(pocketInputPrefix);
  if (!match) return;
  return { reference: match[1], text: body.slice(match[0].length) };
}

export function createNativeTurnActions(config, connection, execution) {
  const { endpoint, has, invalidateSummary, nativeRequest, owner, summarySnapshot, trajectories } = connection;
  const { confirmTerminal, executionSteps, executionTail, invalidateStepProbe, invalidateTurn, markTerminalContinuation, observedState, terminalExecution } = execution;
  const revertedSessions = new Map();
  const latestExecution = steps => executionId(steps.findLast(step => executionId(step)));

  function taggedInput(body, operationId) {
    if (typeof body !== "string") return;
    const message = body.match(pocketInputPrefix);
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
    const knownMatch = typeof factContext.inputId === "string" ? /^agy-step:(0|[1-9]\d*)$/.exec(factContext.inputId) : null;
    const knownIndex = knownMatch ? Number(knownMatch[1]) : undefined;
    const summaryUserIndex = summary?.lastUserInputStepIndex != null &&
      Number.isSafeInteger(Number(summary.lastUserInputStepIndex)) && Number(summary.lastUserInputStepIndex) >= 0
      ? Number(summary.lastUserInputStepIndex) : undefined;
    let nativeInput;
    if (input && input.index < stepOffset && !factContext.turnId) {
      const [step] = await executionSteps(connection, id, input.index, 1);
      if (match(step)) nativeInput = step;
    } else {
      const index = input ? input.index - stepOffset : steps.findLastIndex(step => match(step));
      const candidate = index >= 0 ? match(steps[index]) : undefined;
      if (candidate) {
        nativeInput = steps[index];
        input ??= { index: index + stepOffset, text: candidate.text };
      }
    }
    if (!input) {
      for (const candidateIndex of new Set([knownIndex, summaryUserIndex])) {
        if (!Number.isSafeInteger(candidateIndex) || candidateIndex < 0 || candidateIndex >= stepOffset) continue;
        const [step] = await executionSteps(connection, id, candidateIndex, 1).catch(() => []);
        const candidate = match(step);
        if (candidate) {
          nativeInput = step;
          input = { index: candidateIndex, text: candidate.text };
          break;
        }
      }
    }
    const inputId = input && "agy-step:" + input.index;
    const turnId = executionId(nativeInput) ?? (inputId && factContext.inputId === inputId ? factContext.turnId : undefined);
    if (!input) return;
    const cached = turnId && terminalExecution(id, turnId);
    let terminalTurnId = turnId;
    let terminal = turnId && (cached && cached.lastStepIndex > input.index ? cached :
      await confirmTerminal(connection, id, summary, steps, turnId, stepOffset).catch(() => undefined));
    if (!terminal && turnId && summary?.status === "CASCADE_RUN_STATUS_IDLE") {
      const obs = observedState?.(id, summary) ?? { idleConfirmed: true };
      const tailTurnId = latestExecution(steps);
      if (obs.idleConfirmed && !obs.extensions?.backgroundActive && tailTurnId && tailTurnId !== turnId) {
        const hasOtherTurnInput = (slice, sliceOffset) => slice.some((step, i) => {
          const abs = sliceOffset + i;
          if (abs <= input.index) return false;
          const type = cascadeField(step?.type);
          if (type === "USER_INPUT") return true;
          if (type === "SYSTEM_MESSAGE") {
            const raw = step?.systemMessage?.content ?? step?.content;
            const tagged = taggedInput(raw, operationId);
            if (tagged && tagged.reference !== reference) return true;
          }
          return false;
        });
        let singleTurnContinuation = !hasOtherTurnInput(steps, stepOffset);
        if (singleTurnContinuation && summaryUserIndex !== undefined) {
          singleTurnContinuation = summaryUserIndex === input.index;
        } else if (singleTurnContinuation && stepOffset > input.index + 1) {
          const span = stepOffset - (input.index + 1);
          if (span > 2048) {
            singleTurnContinuation = false;
          } else {
            let end = stepOffset;
            while (end > input.index + 1 && singleTurnContinuation) {
              const size = Math.min(128, end - (input.index + 1));
              const offset = end - size;
              const page = await executionSteps(connection, id, offset, size).catch(() => []);
              if (page.length < size || hasOtherTurnInput(page, offset)) {
                singleTurnContinuation = false;
                break;
              }
              end = offset;
            }
          }
        }
        if (singleTurnContinuation) {
          const cachedTail = terminalExecution(id, tailTurnId);
          const tailTerminal = cachedTail && cachedTail.lastStepIndex > input.index
            ? cachedTail
            : await confirmTerminal(connection, id, summary, steps, tailTurnId, stepOffset, undefined, false, [turnId]).catch(() => undefined);
          if (tailTerminal) {
            if (tailTerminal === cachedTail) markTerminalContinuation?.(id, turnId, cachedTail, Number(summary?.stepCount));
            terminal = tailTerminal;
            terminalTurnId = tailTurnId;
          }
        }
      }
    }
    const reply = terminal && steps.findLast(step => executionId(step) === terminalTurnId && cascadeField(step.type) === "PLANNER_RESPONSE" &&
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
      ...(observed?.terminal?.errorDetail ? { errorDetail: observed.terminal.errorDetail } : {}),
      ...(observed?.result ? { result: observed.result } : {}),
    };
  }

  function revertedSince(id, fileMtimeMs) {
    const mark = revertedSessions.get(id);
    if (!mark) return false;
    if (Number.isFinite(fileMtimeMs) && fileMtimeMs > mark.atMs + 250) {
      revertedSessions.delete(id);
      return false;
    }
    return Date.now() - mark.atMs < 10 * 60 * 1000;
  }

  function shortRevertPath(fileUri) {
    if (typeof fileUri !== "string" || !fileUri) return "";
    try {
      const parsed = fileUri.startsWith("file://") ? decodeURIComponent(new URL(fileUri).pathname) : fileUri;
      const parts = parsed.replace(/\\/g, "/").split("/").filter(Boolean);
      return parts.length <= 2 ? parts.join("/") : parts.slice(-2).join("/");
    } catch {
      return fileUri.split(/[\\/]/).filter(Boolean).slice(-2).join("/");
    }
  }

  function shortRevertAction(actionType) {
    const raw = String(actionType ?? "").replace(/^CODE_REVERT_ACTION_TYPE_/i, "").toLowerCase();
    if (raw === "delete") return "delete";
    if (raw === "create") return "create";
    return raw || "modify";
  }

  function extractNativeUserStep(step, index) {
    const ui = step?.userInput ?? {};
    const items = Array.isArray(ui.items) ? ui.items : [];
    const textParts = items.filter(item => typeof item?.text === "string").map(item => item.text);
    const hasNonTextItem = items.some(item => item && typeof item.text !== "string");
    const hasMedia = Array.isArray(ui.media) && ui.media.length > 0;
    const rawText = textParts.length ? textParts.join("\n") : (typeof ui.userResponse === "string" ? ui.userResponse : "");
    const cleanText = antigravityUserBody({ content: rawText }).replace(pocketInputPrefix, "");
    const plain = Boolean(cleanText.trim()) && !hasNonTextItem && !hasMedia;
    return {
      index,
      role: "user",
      id: "ag-" + index,
      turnId: "ag-" + index,
      text: cleanText,
      [incompleteTurnInput]: !plain,
    };
  }

  function inputRevision(step) {
    return sha(JSON.stringify([step?.metadata?.sourceTrajectoryStepInfo, executionId(step), step?.userInput]));
  }

  const pendingFacts = new WeakMap();
  async function turnActionFacts(id, selection = {}, fresh = false) {
    if (!has(id) || !(config?.connectionFile || config?.daemonDirectory)) {
      return { rollbackReason: "请在 Antigravity IDE 中保持该会话打开" };
    }
    const cached = owner(await summarySnapshot(fresh ? 0 : undefined), id);
    const resident = cached ?? (!fresh && owner(await summarySnapshot(0), id));
    const summary = resident?.summaries?.[id];
    const connection = resident?.connection;
    if (!connection || !summary) {
      return { rollbackReason: "请在 Antigravity IDE 中打开目标会话后再回滚" };
    }
    if (fresh) return readFacts(id, selection, connection, summary);
    const key = JSON.stringify([id, selection.turnId, selection.messageId]);
    let jobs = pendingFacts.get(resident);
    if (!jobs) { jobs = new Map(); pendingFacts.set(resident, jobs); }
    if (!jobs.has(key)) jobs.set(key, readFacts(id, selection, connection, summary).finally(() => jobs.delete(key)));
    return jobs.get(key);
  }

  async function readFacts(id, selection, connection, summary) {
    const stepCount = Number(summary.stepCount);
    const idle = summary.status === "CASCADE_RUN_STATUS_IDLE";
    const busyReason = "请等当前回复结束或先停止生成";
    const missing = { target: null, candidates: [], canRollback: false, rollbackReason: "找不到所选用户输入" };
    const { turnId, messageId } = selection;
    const selected = turnId !== undefined ? turnId : messageId;
    if (!idle && selected === undefined) return { rollbackReason: busyReason };
    if (!Number.isSafeInteger(stepCount) || stepCount < 1)
      return { rollbackReason: "原生轨迹尚未读到可回滚的用户轮次" };
    let index;
    if (selected !== undefined) {
      if (typeof selected !== "string" || !/^ag-(?:0|[1-9]\d*)$/.test(selected) ||
          (messageId !== undefined && selected !== messageId)) return missing;
      index = Number(selected.slice(3));
      if (!Number.isSafeInteger(index) || index >= stepCount) return missing;
    }
    const pages = new Map();
    async function stepAt(i) {
      const offset = i - i % 80;
      if (!pages.has(offset)) {
        const size = Math.min(80, stepCount - offset);
        const rows = await executionSteps(connection, id, offset, size).catch(() => []);
        pages.set(offset, rows.length >= size && rows.length <= stepCount - offset ? rows.slice(0, size) : []);
      }
      const step = pages.get(offset)[i - offset];
      return ownsNativeStep(step, id, i) ? step : undefined;
    }
    async function userAtOrBefore(i) {
      for (; i >= 0; i--) {
        const step = await stepAt(i);
        if (!step) return undefined;
        if (nativeUserInput(step)) return i;
      }
      return -1;
    }
    const latestIndex = await userAtOrBefore(stepCount - 1);
    if (latestIndex == null || latestIndex < 0)
      return { rollbackReason: "原生轨迹尚未读到可回滚的用户轮次" };
    const latestStep = await stepAt(latestIndex);
    const latest = extractNativeUserStep(latestStep, latestIndex);
    index ??= latestIndex;
    const selectedStep = await stepAt(index);
    if (!nativeUserInput(selectedStep)) return { ...missing, latest };
    const target = index === latestIndex ? latest : extractNativeUserStep(selectedStep, index);
    const targetRevision = inputRevision(selectedStep);
    const head = sha(JSON.stringify([id, connection.httpPort, connection.csrfToken, stepCount,
      latestIndex, inputRevision(latestStep), index, targetRevision]));
    const located = { head, latest, target, candidates: [target], rollbackAnyUserTurn: true };
    if (!idle) return { ...located, canRollback: false, rollbackReason: busyReason };
    const preceding = await userAtOrBefore(index - 1);
    if (preceding == null || preceding < 0) {
      return { ...located, canRollback: false,
        rollbackReason: preceding === -1 ? "首条消息无法回滚，请新建会话" : "原生轨迹尚未读到此前的用户输入" };
    }
    const targetStepIndex = target.index - 1;
    let preview;
    try {
      preview = await nativeRequest(connection, "GetRevertPreview", { cascadeId: id, stepIndex: targetStepIndex }, 2500);
    } catch {
      return { ...located, canRollback: false, rollbackReason: "当前 Antigravity 桥不支持回滚预览" };
    }
    if (!preview || (preview.codeEditPreviews !== undefined && !Array.isArray(preview.codeEditPreviews)))
      return { ...located, canRollback: false, rollbackReason: "尚未读到原生文件回滚清单" };
    const fileChanges = Array.isArray(preview.codeEditPreviews)
      ? preview.codeEditPreviews.map(item => ({
        fileUri: item?.fileUri ?? "",
        path: shortRevertPath(item?.fileUri),
        action: shortRevertAction(item?.actionType),
      }))
      : [];
    return {
      ...located,
      head: sha(JSON.stringify([head, fileChanges])),
      canRollback: true,
      rollbackTargetStepIndex: targetStepIndex,
      rollbackUserStepIndex: target.index,
      rollbackPreview: {
        removedStepCount: Math.max(1, stepCount - target.index),
        fileChanges,
      },
      _connection: connection,
      _targetRevision: targetRevision,
    };
  }

  async function rollbackTurn(id, expectedTurnId, selection = {}) {
    const facts = await turnActionFacts(id, selection, true);
    if (!expectedTurnId || !facts.canRollback || facts.head !== expectedTurnId || !Number.isSafeInteger(facts.rollbackTargetStepIndex)) {
      throw new HttpError(409, "TURN_CHANGED", facts.rollbackReason || "会话轮次或状态已变化，请重新打开菜单");
    }
    const fileChanges = facts.rollbackPreview?.fileChanges ?? [];
    if (fileChanges.length > 0 && selection?.confirmFileRevert !== true) {
      throw new HttpError(409, "FILE_REVERT_CONFIRM_REQUIRED", "撤回此轮会同时还原工作区文件，请先确认文件清单");
    }
    const connection = facts._connection;
    const resident = owner(await summarySnapshot(0), id);
    if (resident?.connection.httpPort !== connection.httpPort || resident.connection.csrfToken !== connection.csrfToken ||
        resident.summaries[id]?.status !== "CASCADE_RUN_STATUS_IDLE" ||
        Number(resident.summaries[id].stepCount) !== facts.rollbackUserStepIndex + facts.rollbackPreview.removedStepCount)
      throw new HttpError(409, "TURN_CHANGED", "会话轮次或状态已变化，请重新打开菜单");
    const [selectedStep] = await executionSteps(connection, id, facts.rollbackUserStepIndex, 1);
    if (!ownsNativeStep(selectedStep, id, facts.rollbackUserStepIndex) ||
        !nativeUserInput(selectedStep) || inputRevision(selectedStep) !== facts._targetRevision)
      throw new HttpError(409, "TURN_CHANGED", "所选用户输入已变化，请重新打开菜单");
    await nativeRequest(connection, "RevertToCascadeStep", {
      cascadeId: id,
      stepIndex: facts.rollbackTargetStepIndex,
    }, 8000).catch(error => {
      throw new HttpError(502, "ROLLBACK_FAILED", error?.message || "Antigravity 回滚请求失败");
    });
    if (invalidateTurn) invalidateTurn(id);
    else invalidateStepProbe(id);
    invalidateSummary();
    revertedSessions.set(id, { atMs: Date.now(), ceilingStepIndex: facts.rollbackUserStepIndex });
    let confirmed = false;
    for (let attempt = 0; attempt < 3; attempt++) {
      const views = await summarySnapshot(0);
      const after = owner(views, id)?.summaries?.[id];
      if (after && Number(after.stepCount) <= facts.rollbackUserStepIndex) {
        confirmed = true;
        break;
      }
      await sleep(120);
    }
    if (!confirmed) {
      throw new HttpError(502, "ROLLBACK_UNCONFIRMED", "已发起回滚，但尚未读到回退后的步数");
    }
    return {
      removedStepCount: facts.rollbackPreview.removedStepCount,
      rollbackStepIndex: facts.rollbackUserStepIndex,
      fileChanges,
    };
  }

  return { observe, turnActionFacts, rollbackTurn, revertedSince };
}
