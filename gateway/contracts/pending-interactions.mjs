import { HttpError, sha } from "../shared/common.mjs";

export const unsupportedPending = Object.freeze({ schemaVersion: 1,
  approval: Object.freeze({ observe: false, answer: false }),
  question: Object.freeze({ observe: false, answer: false }) });
export const operationPattern = /^[A-Za-z0-9_-]{8,128}$/;
export const states = ["pending", "answered", "dismissed_on_desktop", "expired", "superseded", "skipped"];

// Adapters advertise only decisions that the original request can apply.
const decisionLabels = Object.freeze({
  allow_once: "允许这一次", deny: "拒绝", allow_session: "在本会话允许", allow_always: "始终允许",
});

export function approvalDecision(id, scopeLabel) {
  if (!Object.hasOwn(decisionLabels, id)) throw new TypeError("Unknown approval decision");
  if (id === "allow_always" && !scopeLabel?.trim()) throw new TypeError("Persistent approval requires a visible rule scope");
  return { id, label: decisionLabels[id], ...(scopeLabel?.trim() ? { scopeLabel: scopeLabel.trim() } : {}) };
}

export function fingerprint(value) {
  return sha(JSON.stringify(value, (_, v) => v && typeof v === "object" && !Array.isArray(v)
    ? Object.fromEntries(Object.keys(v).sort().map(k => [k, v[k]])) : v));
}

export function operationSignature(id, revision, answer) {
  if (answer.kind === "question" && Array.isArray(answer.items) &&
      answer.items.every(a => a && typeof a.id === "string" && (a.optionIds === undefined ||
        (Array.isArray(a.optionIds) && a.optionIds.every(option => typeof option === "string"))))) {
    const items = answer.items.map(a => ({ optionIds: [], text: "", skipped: false, ...a,
      ...(a.optionIds ? { optionIds: [...a.optionIds].sort() } : {}) }));
    items.sort((a, b) => a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
    return fingerprint([id, revision, { ...answer, items }]);
  }
  return fingerprint([id, revision, answer]);
}

export function summaryOf({ question, approval, ...summary }) { return summary; }

export function validateAnswer(item, answer) {
  const fail = (id = "") => { throw new HttpError(422, "INVALID_ANSWER", id ? "请检查题目 " + id : "请检查回答格式"); };
  if (!answer || answer.kind !== item.kind) fail();
  if (item.kind === "approval") {
    if (Object.keys(answer).length !== 2 || !item.approval.decisions.some(d => d.id === answer.decision)) fail();
    return;
  }
  const questions = item.question.items;
  if (Object.keys(answer).length !== 2 || !Array.isArray(answer.items) || answer.items.length !== questions.length) fail();
  const byId = new Map(answer.items.map(a => [a?.id, a]));
  for (const q of questions) {
    const a = byId.get(q.id);
    if (!a || Object.keys(a).some(k => !["id","optionIds","text","skipped"].includes(k))) fail(q.id);
    const { optionIds = [], text = "", skipped = false } = a;
    if (!Array.isArray(optionIds) || new Set(optionIds).size !== optionIds.length ||
        !optionIds.every(id => q.options.some(o => o.id === id)) || typeof skipped !== "boolean" ||
        typeof text !== "string" || Buffer.byteLength(text) > 8192) fail(q.id);
    if (skipped) {
      if (!q.skippable || text || optionIds.length) fail(q.id);
      continue;
    }
    const written = Boolean(text.trim());
    if (q.sensitive || (!optionIds.length && !written) ||
        (q.mode === "single" && optionIds.length > 1) ||
        optionIds.length > (q.maxSelections ?? Infinity) || optionIds.length < (q.minSelections ?? 0) ||
        (q.textPolicy === "none" && text) || (q.textPolicy === "alternative" && optionIds.length && text) ||
        (q.textPolicy === "required" && !written)) fail(q.id);
  }
}
