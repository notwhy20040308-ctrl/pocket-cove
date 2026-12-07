import { clip, HttpError, sha } from "../shared/common.mjs";
import { redactTextForPreview } from "../shared/document-redaction.mjs";
import { safeDisplay } from "./rich-text.mjs";
import { nativeUserImageSlots } from "../contracts/rich-media-source.mjs";
import { incompleteTurnInput, maxTurnInputLength, multipleInputRetryReason, nativeTurnInputId, turnActionCapabilities } from "../contracts/turn-actions.mjs";

const changed = () => new HttpError(409, "TURN_CHANGED", "会话轮次已变化，请重新打开菜单");
const ambiguousReason = "此轮有多条用户输入，请选择一条";
const missingReason = "找不到或无法确认所选用户输入";
const plainInput = m => m?.role === "user" && typeof m.text === "string" && m.text.trim() &&
  m.text.length <= maxTurnInputLength && !m.truncated && !m.attachments?.length && !m[nativeUserImageSlots]?.length &&
  !m[incompleteTurnInput] && !m.kind;
const turnActionWrites = new WeakMap();
const displayedInputText = Symbol("displayedInputText");
const turnOf = m => m.turnId ?? m.id;
const inputId = m => m[nativeTurnInputId] ?? m.id;
const sameInput = (a, b) => Boolean(a && b && inputId(a) === inputId(b) && turnOf(a) === turnOf(b));

function userCandidates(messages) {
  return Array.from(new Map(messages.filter(m => m?.role === "user" && m.id)
    .map(m => [JSON.stringify([turnOf(m), m.id]), m])).values());
}

function ambiguous(candidates) {
  return {
    status: "ambiguous",
    candidates: candidates.map(m => ({ messageId: m.id, turnId: turnOf(m) })),
  };
}

function attachHistory(native, displayed) {
  if (!displayed) return native;
  return {
    ...displayed, ...native,
    id: displayed.id,
    [nativeTurnInputId]: native.id,
    [displayedInputText]: displayed.text,
    [incompleteTurnInput]: native[incompleteTurnInput] || displayed[incompleteTurnInput] ||
      !plainInput(displayed),
  };
}

function inputView(target, turnId) {
  if (plainInput(target)) return { messageId: target.id, text: target.text };
  if (!turnId || !target) return undefined;
  const text = target[displayedInputText] ?? target.text;
  return { messageId: target.id, text: typeof text === "string" ? clip(text, maxTurnInputLength) : "" };
}

function previewInput(target) {
  const text = target[displayedInputText] ?? target.text;
  const { text: redacted } = redactTextForPreview(text, { maxBytes: maxTurnInputLength * 4 });
  return { messageId: target.id, text: clip(safeDisplay(redacted), maxTurnInputLength) };
}

function historyReader(adapter, id, page, selected) {
  const messages = [...page.messages];
  let before = page.nextBefore;
  const visited = new Set();
  return {
    byMessage: messageId => userCandidates(messages.filter(m => m.id === messageId)),
    byTurn: turnId => userCandidates(messages.filter(m => turnOf(m) === turnId)),
    latest: () => messages.findLast(m => m.role === "user"),
    complete: () => !before,
    // Use with adapters whose published turn IDs follow contiguous history order.
    coversTurn(turnId) {
      const first = messages.findIndex(m => m.turnId === turnId);
      return !before || (first > 0 && messages.slice(0, first).some(m => m.turnId));
    },
    async readOlder(needsMore) {
      while (before && !visited.has(before) && visited.size < 12 && needsMore()) {
        visited.add(before);
        let older;
        try { older = await adapter.page(id, before, 64); }
        catch (error) {
          if (!selected) throw error;
          break;
        }
        messages.unshift(...older.messages);
        before = older.nextBefore;
      }
    },
  };
}

async function selectInput(adapter, id, selection, history) {
  const { messageId, turnId } = selection;
  const readNative = async (selector, displayTurn) => await adapter.turnActionFacts?.(id, selector, displayTurn) ?? {};
  let displayedMatches = messageId ? history.byMessage(messageId) : [];
  const turnHint = displayedMatches.length === 1 ? displayedMatches[0].turnId : undefined;
  let native = await readNative(selection, turnHint);
  const hasNativeMessage = Array.isArray(native.candidates) && native.candidates.some(m => m.id === messageId);
  if (messageId && !displayedMatches.length && !hasNativeMessage) {
    const source = (await adapter.mediaSource?.(id, messageId))?.message;
    if (source?.id === messageId && source.role === "user") {
      displayedMatches = [source];
    } else {
      await history.readOlder(() => !history.byMessage(messageId).length);
      displayedMatches = history.byMessage(messageId);
    }
    const displayTurn = displayedMatches.length === 1 ? displayedMatches[0].turnId : undefined;
    if (native.matchNativeTurnIds && displayTurn && displayTurn !== turnHint)
      native = await readNative(selection, displayTurn);
  }

  const nativeCandidates = Array.isArray(native.candidates)
    ? userCandidates(native.candidates.filter(m => !turnId || turnOf(m) === turnId)) : undefined;
  if (messageId) {
    const displayed = displayedMatches.length === 1 ? displayedMatches[0] : undefined;
    if (displayedMatches.length > 1 || (displayed?.turnId && turnId && displayed.turnId !== turnId)) return { native };
    if (nativeCandidates) {
      const exact = nativeCandidates.filter(m => m.id === messageId);
      if (exact.length === 1) return { native, target: attachHistory(exact[0], displayed) };
      if (native.matchNativeTurnIds && displayed?.turnId &&
          nativeCandidates.every(m => m.turnId === displayed.turnId)) {
        if (native.rollbackWholeTurn && nativeCandidates.length > 1) {
          const matching = nativeCandidates.filter(m => m.text === displayed.text);
          // A rollout alias proves the turn. Bind a particular input only when its full text is unique.
          const target = matching.length === 1 && plainInput(displayed) && plainInput(matching[0])
            ? attachHistory(matching[0], displayed) : nativeCandidates[0];
          return { native, target };
        }
        if (nativeCandidates.length > 1) return { native, resolution: ambiguous(nativeCandidates) };
        if (nativeCandidates.length === 1) {
          // The rollout-only ID can be bound when the covered turn has one input in each source.
          await history.readOlder(() => !history.coversTurn(displayed.turnId));
          const candidates = userCandidates([...history.byTurn(displayed.turnId), displayed]);
          if (history.coversTurn(displayed.turnId) && candidates.length === 1)
            return { native, target: attachHistory(nativeCandidates[0], displayed) };
          if (candidates.length > 1) return { native, resolution: ambiguous(candidates) };
        }
      }
    } else if (native.target?.id === messageId &&
        (!turnId || turnOf(native.target) === turnId || (displayed && turnOf(displayed) === turnId))) {
      return { native, target: attachHistory(native.target, displayed) };
    } else if (native.target === undefined && (!turnId || (displayed && turnOf(displayed) === turnId))) {
      return { native, target: displayed };
    }
    return { native };
  }

  if (!nativeCandidates) await history.readOlder(() => true);
  const projected = history.byTurn(turnId);
  const candidates = nativeCandidates?.length > 1 ? nativeCandidates : projected;
  if (candidates.length > 1 && !(native.rollbackWholeTurn && nativeCandidates?.length > 1))
    return { native, resolution: ambiguous(candidates) };
  if (nativeCandidates) {
    const [target] = nativeCandidates;
    if (!target) return { native };
    const matches = history.byMessage(target.id);
    const [display] = matches;
    if (matches.length > 1 || (display?.turnId && display.turnId !== turnId)) return { native };
    return { native, target: attachHistory(target, display) };
  }
  if (!history.complete()) return { native };
  const [displayed] = projected;
  if (displayed && native.target?.id !== displayed.id && native.target !== undefined) {
    // Step-addressed adapters use the projected message ID for their native preview.
    native = await readNative({ ...selection, messageId: displayed.id });
  }
  if (displayed && native.target?.id === displayed.id) return { native, target: attachHistory(native.target, displayed) };
  if (displayed && native.target === undefined) return { native, target: displayed };
  return { native, target: !displayed && native.target?.turnId === turnId ? native.target : undefined };
}

function executeInOrder(adapter, id, execute) {
  let locks = turnActionWrites.get(adapter);
  if (!locks) turnActionWrites.set(adapter, locks = new Map());
  const job = (locks.get(id) ?? Promise.resolve()).then(execute, execute);
  locks.set(id, job);
  return job.finally(() => {
    if (locks.get(id) === job) locks.delete(id);
  });
}

export function sessionTurnActions({ platform, id, key, peer, create, deliveryReceipt, held }) {
  const adapter = platform.session;
  const declaration = platform.capabilities.turnActions ?? {};
  async function snapshot(selection = {}) {
    if (!Object.values(declaration).includes(true)) return { turnActions: turnActionCapabilities(declaration) };
    const scope = await adapter.currentConversationId?.(true);
    const selected = Boolean(selection.messageId || selection.turnId);
    // A selected input needs its displayed turn hint. For the latest input
    // the native head and history page can be read independently.
    const [page, latestFacts] = await Promise.all([
      adapter.page(id, null, 64),
      selected ? undefined : adapter.turnActionFacts?.(id, selection),
    ]);
    const session = page.session;
    const history = historyReader(adapter, id, page, selected);
    if (!selected) await history.readOlder(() => !history.latest());
    const resolved = selected ? await selectInput(adapter, id, selection, history) :
      { native: latestFacts ?? {} };
    const { native, resolution } = resolved;
    const displayedLatest = history.latest();
    const latestTurn = native.latest?.turnId;
    const latestAlias = !selected && native.matchNativeTurnIds && latestTurn && displayedLatest?.turnId === latestTurn &&
      plainInput(native.latest) && history.coversTurn(latestTurn) && history.byTurn(latestTurn).length === 1;
    const latest = native.latest === undefined ? displayedLatest :
      attachHistory(native.latest, latestAlias || native.latest?.id === displayedLatest?.id ? displayedLatest : undefined);
    const head = Object.hasOwn(native, "head") ? native.head : latest?.turnId ?? latest?.id ?? null;
    const current = native.head === undefined ? session.currentTurnId || head : head;
    const owner = native.owner && [native.owner.port, native.owner.pid, native.owner.nativePid];
    const expectedTurnId = scope || owner ? sha(JSON.stringify([scope, current, head, ...(owner ?? [])])) : current;
    const wholeTurnInputs = native.rollbackWholeTurn ? native.candidates : undefined;
    const multipleInputs = wholeTurnInputs?.length > 1;
    const defaultTarget = multipleInputs || (!native.matchNativeTurnIds && native.target !== undefined) ? native.target : latest;
    const target = selected ? resolved.target : defaultTarget;
    const isLatest = sameInput(target, latest);
    if (scope && scope !== await adapter.currentConversationId(true)) throw changed();
    const readOnly = held || !session.writable || session.archived;
    const disabled = readOnly ? "当前会话只可阅读" : null;
    const selectionReason = resolution ? ambiguousReason : selected && !target ? missingReason : null;
    const plainReason = native.queueReason || (!target ? missingReason : !plainInput(target) ? "这轮输入含附件、特殊内容或正文不完整" : null);
    const rollbackLatestCheck = native.rollbackAnyUserTurn ? (!target ? missingReason : null) : (!isLatest ? "只能回滚最近一轮" : null);
    const activeDeclaration = native.rollbackSupported === false ? { ...declaration,
      rollbackTurn: native.rollbackReason || "当前连接无法执行会话回滚" } : declaration;
    const queueReason = peer.hasCancelableQueue?.() ? "请先处理已排队的输入" : null;
    const differentNativeTarget = selected && native.target !== undefined && !(multipleInputs
      ? wholeTurnInputs.some(candidate => sameInput(candidate, target)) : sameInput(native.target, target));
    const rollbackReason = disabled || selectionReason || queueReason || rollbackLatestCheck || native.rollbackReason ||
      (differentNativeTarget || !native.canRollback ? "当前连接无法确认所选回滚目标" : null);
    const requiresIdle = native.strictRollback && native.rollbackAnyUserTurn && selection.revert !== false;
    const retryReason = multipleInputs ? multipleInputRetryReason : !isLatest ? "只能重试最近的用户输入" : plainReason;
    const interruptedEdit = native.interruptedEditReason !== undefined;
    const editInputReason = multipleInputs && !interruptedEdit ? native.queueReason : plainReason;
    const editTurnReason = interruptedEdit
      ? queueReason || native.interruptedEditReason
      : requiresIdle && rollbackReason;
    const unavailable = {
      retryTurn: disabled || selectionReason || retryReason || (requiresIdle && rollbackReason) || null,
      editAndResend: disabled || selectionReason || editInputReason || editTurnReason || null,
      rollbackTurn: rollbackReason,
      resetSession: disabled || (!native.reset ? "当前连接无法沿用原会话的工作区和模型设置" : null),
    };
    const rollbackAvailable = activeDeclaration.rollbackTurn === true && !unavailable.rollbackTurn;
    const modeOverrides = rollbackAvailable
      ? {
        editAndResend: "revertAndResend",
        ...(isLatest ? { retryTurn: "revertAndResend" } : {}),
      }
      : {};
    return {
      expectedTurnId,
      turnActions: turnActionCapabilities(activeDeclaration, unavailable, modeOverrides),
      target,
      selection: resolution,
      native,
      scope,
      rollbackPreview: rollbackAvailable ? (native.rollbackPreview ?? { fileChanges: [] }) : undefined,
    };
  }

  async function execute(input, provision) {
    if (provision.previous?.session) return create({}, provision);
    if (provision.previous?.deliveryOperationId) {
      const operation = deliveryReceipt(provision.previous.deliveryOperationId);
      if (!operation || operation.sessionId !== key)
        throw new HttpError(409, "SESSION_CHANGE_UNCERTAIN", "上次投递的结果待核对");
      const { rolledBack, removedTurnId } = provision.previous;
      return { sessionId: key, ...(rolledBack ? { rolledBack, ...(removedTurnId && { removedTurnId }) } : {}), operation };
    }
    if (declaration[input.action] !== true) throw new HttpError(409, "TURN_ACTION_UNSUPPORTED",
      turnActionCapabilities(declaration)[input.action].reason);
    const state = await snapshot(input);
    const capability = state.turnActions[input.action];

    if (state.selection?.status === "ambiguous") throw new HttpError(409, "TURN_SELECTION_AMBIGUOUS", ambiguousReason);
    if (state.expectedTurnId !== input.expectedTurnId || ((input.messageId || input.turnId) && !state.target)) throw changed();
    if (!capability.available) throw new HttpError(409,
      capability.supported ? "TURN_ACTION_UNAVAILABLE" : "TURN_ACTION_UNSUPPORTED", capability.reason);
    if (input.action === "resetSession") {
      const { cwd, model, purpose, ...settings } = state.native.reset;
      return create({ cwd, model, purpose, agent: platform.id, operationId: input.operationId }, provision, settings);
    }
    const revert = () => adapter.rollbackTurn(id, state.expectedTurnId,
      (input.turnId || input.messageId) ? { ...input, messageId: state.target.id } : input, {
      target: state.target, head: state.native.head, owner: state.native.owner,
      queueWaiting: () => Boolean(peer.hasCancelableQueue?.()),
    });
    if (input.action === "rollbackTurn") {
      const reverted = await revert();
      return { sessionId: key, removedTurnId: state.expectedTurnId, rolledBack: true, ...(reverted && typeof reverted === "object" ? reverted : {}) };
    }
    const text = input.action === "retryTurn" ? state.target.text : input.text;
    const canRevert = state.turnActions.rollbackTurn?.available === true && capability.mode === "revertAndResend";
    if (state.native.strictRollback && input.revert === true && !canRevert) throw new HttpError(409,
      "TURN_ACTION_UNAVAILABLE", state.turnActions.rollbackTurn.reason || "当前连接无法回滚后重发");
    const fileChanges = state.rollbackPreview?.fileChanges ?? [];
    const needsFileConfirmation = fileChanges.length > 0 && input.confirmFileRevert !== true;
    if (canRevert && input.revert === true && needsFileConfirmation)
      throw new HttpError(409, "FILE_REVERT_CONFIRM_REQUIRED", "撤回此轮会同时还原工作区文件，请先确认文件清单");

    let rolledBack = false;
    let removedTurnId;
    if (canRevert && input.revert !== false && !needsFileConfirmation) {
      const reverted = await revert();
      rolledBack = true;
      removedTurnId = reverted?.removedTurnId ?? state.expectedTurnId;
    }
    const deliveryOperationId = "ta-" + sha(JSON.stringify([key, input.operationId]));
    provision.checkpoint({ sessionId: key, deliveryOperationId, ...(rolledBack ? { rolledBack, removedTurnId } : {}) });
    const operation = await peer.enqueue({ clientOpId: deliveryOperationId, text, isolated: true,
      nativeTarget: (rolledBack && state.native.deliveryTarget) || state.scope, useMobileModel: true });
    return { sessionId: key, ...(rolledBack ? { rolledBack, removedTurnId } : {}), operation };
  }

  return {
    async capabilities() {
      try { return (await snapshot()).turnActions; }
      catch { return turnActionCapabilities(declaration, Object.fromEntries(
        Object.keys(declaration).map(name => [name, "当前连接无法确认轮次，请重新打开菜单"]))); }
    },
    async read(selection = {}) {
      const { turnActions, expectedTurnId, target, native, rollbackPreview, selection: resolution } = await snapshot(selection);
      const multipleInputs = target && native?.rollbackWholeTurn && native.candidates.length > 1;
      const input = multipleInputs ? previewInput(target) : inputView(target, selection.turnId);
      const turnInputs = multipleInputs ? native.candidates.map((m, offset) => {
        const item = sameInput(m, target) ? target : m;
        return { index: offset + 1, ...previewInput(item), plain: Boolean(plainInput(item)) };
      }) : undefined;
      return {
        turnActions,
        expectedTurnId,
        ...(resolution && { selection: resolution }),
        ...(input && { input }),
        ...(turnInputs && { turnInputs }),
        ...(rollbackPreview ? { rollbackPreview } : multipleInputs ? { rollbackPreview: { userInputCount: turnInputs.length } } : {}),
      };
    },
    execute(input, provision) {
      return executeInOrder(adapter, id, () => execute(input, provision));
    },
  };
}
