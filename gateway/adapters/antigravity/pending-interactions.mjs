import { fingerprint } from "../../contracts/pending-interactions.mjs";
import { approvalPayload, approvalHash } from "./pending-approval.mjs";

const stateOf = step => String(step.status ?? "").replace(/^CORTEX_STEP_STATUS_/, "");
const ownerId = c => fingerprint([c.pid ?? null, c.httpPort, c.csrfToken, c.lsVersion]);
const nonempty = s => typeof s === "string" && Boolean(s.trim());
const keyOf = ({ session, ...source }) => fingerprint(source);
const sameSlot = (x, y) => x.owner === y.owner && x.cascadeId === y.cascadeId &&
  x.trajectoryId === y.trajectoryId && x.stepIndex === y.stepIndex;
function stateFor(rows, binding) {
  const key = keyOf(binding);
  const exact = rows.find(r => r.key === key);
  if (exact) return exact;
  if (rows.some(r => r.untypedClosure && keyOf({ ...r.binding, branch: binding.branch }) === key))
    return { binding, key, closed: true };
  if (rows.some(r => r.item && sameSlot(binding, r.binding))) return { binding, key, closed: true, superseded: true };
}

function questionsOf(step) {
  if (step.requestedInteraction && !step.requestedInteraction.askQuestion) return;
  let entries = step.requestedInteraction?.askQuestion?.questions ?? step.askQuestion?.questions;
  if (!entries && (step.generic?.name === "ask_question" || step.metadata?.toolCall?.name === "ask_question")) {
    const args = step.generic?.args;
    let data = args?.questions ?? args?.Questions ?? args?.Arguments ?? args?.ArgumentsJson;
    try { if (typeof data === "string") data = JSON.parse(data); } catch { return; }
    entries = data?.questions ?? data;
  }
  if (!Array.isArray(entries) || !entries.length) return;
  const items = [], templates = [];
  for (const [i, q] of entries.entries()) {
    if (!q || q.sensitive || q.isSecret) return;
    const prompt = q.question ?? q.Question;
    const values = q.options ?? q.Options ?? [];
    if (!nonempty(prompt) || !Array.isArray(values)) return;
    const multi = q.isMultiSelect ?? q.is_multi_select ?? q.IsMultiSelect ?? false;
    if (typeof multi !== "boolean") return;
    const options = values.map((o, j) => typeof o === "string" ? { id: String(j + 1), label: o } :
      { id: o?.id || o?.Id || String(j + 1), label: o?.text ?? o?.Text ?? o?.id,
        ...(o?.recommended === true ? { recommended: true } : {}) });
    if (options.some(o => !nonempty(o.id) || !nonempty(o.label)) || new Set(options.map(o => o.id)).size !== options.length) return;
    const item = { prompt, mode: options.length ? multi ? "multi" : "single" : "text",
      options, required: false, skippable: true, sensitive: false,
      textPolicy: options.length ? "supplement" : "required" };
    items.push({ id: "q" + (i + 1) + "_" + fingerprint(item).slice(0, 12), ...item });
    templates.push({ question: prompt, isMultiSelect: multi, options: options.map(({ id, label }) => ({ id, text: label })) });
  }
  if (Buffer.byteLength(JSON.stringify(items)) > 44 * 1024) return;
  return { items, templates };
}

function nativeAnswerHash(responses) {
  if (!Array.isArray(responses)) return;
  return fingerprint(responses.map(r => ({ ids: r.selectedOptionIds ?? [], text: r.writeInResponse ?? "", skipped: r.skipped ?? false })));
}

export function decodeQuestion(step, session, owner, writable) {
  const loc = step.metadata?.sourceTrajectoryStepInfo;
  if (!nonempty(loc?.cascadeId) || !nonempty(loc.trajectoryId) ||
      !Number.isSafeInteger(loc.stepIndex) || loc.stepIndex < 0) return;
  const executionId = step.metadata.executionId ?? null;
  const lastResponse = step.completedInteractions?.at(-1)?.response;
  const branch = Object.keys(step.requestedInteraction ?? lastResponse ?? {}).find(k =>
    ["askQuestion","permission","runCommand","filePermission"].includes(k)) ?? "askQuestion";
  const binding = { owner, session, cascadeId: loc.cascadeId, trajectoryId: loc.trajectoryId,
    stepIndex: loc.stepIndex, executionId, branch,
    callId: step.metadata.toolCall?.id ?? null,
    waitingAt: step.metadata.internalMetadata?.statusTransitions?.findLast(t =>
      t.updatedStatus === "CORTEX_STEP_STATUS_WAITING")?.timestamp ?? null };
  const key = keyOf(binding);
  const status = stateOf(step);
  const completed = step.completedInteractions?.findLast(x => x.response?.[branch])?.response[branch];
  if (status !== "WAITING") {
    if (!["DONE","CLEARED","ERROR","CANCELLED"].includes(status)) return;
    return { key, binding, closed: true, untypedClosure: !step.requestedInteraction && !lastResponse,
      desktop: Boolean(completed && !completed.cancelled),
      resultHash: completed && !completed.cancelled ? branch === "askQuestion" ? nativeAnswerHash(completed.responses) : approvalHash(branch, completed) : undefined };
  }
  // A prior response on the same waiting step cannot identify a new callback.
  if (completed) {
    const waits = step.metadata.internalMetadata?.statusTransitions?.filter(t => t.updatedStatus === "CORTEX_STEP_STATUS_WAITING") ?? [];
    if (waits.length < 2 || !binding.waitingAt || !step.requestedInteraction?.askQuestion) return;
  }
  if (branch !== "askQuestion") {
    const view = approvalPayload(step, branch);
    if (!view) return;
    return { key, binding, answers: view.answers,
      item: { sessionId: "antigravity:" + loc.cascadeId, platform: "antigravity", turnId: executionId, kind:"approval",
        summary: branch === "runCommand" ? "命令执行审批" : "资源访问审批", approval:view.approval, availability:"available", canAnswer:writable } };
  }
  const questions = questionsOf(step);
  if (!questions) return;
  return { key, binding, templates: questions.templates, nativeRevision: fingerprint(questions.items),
    item: { sessionId: "antigravity:" + loc.cascadeId, platform: "antigravity", turnId: executionId,
      kind: "question", summary: questions.items[0].prompt.slice(0, 96),
      question: { items: questions.items }, availability: "available", canAnswer: writable } };
}

export function questionPort({ config, sessions, has, views, owner, executionTail, nativeRequest }) {
  if (config?.pendingInteractions?.enabled !== true || !(config.connectionFile || config.daemonDirectory)) return;
  const writeEnabled = config.pendingInteractions.readOnly === false;
  let offset = 0;
  // Skip redundant 48-step executionTail RPCs for sessions whose summary is strictly IDLE
  // with unchanged owner & stepCount, with a bounded 30s recheck TTL and immediate reset on disconnect.
  const cleanIdleStamps = new Map();
  const cleanIdleTtlMs = 30_000;
  async function scan(resident, session) {
    const summary = resident.summaries[session];
    const { steps } = await executionTail(resident.connection, session, summary, 48);
    return steps.flatMap(step => decodeQuestion(step, session, ownerId(resident.connection),
      writeEnabled && resident.connection.lsVersion === "2.34.0") ?? []);
  }

  async function observePending(known) {
    const all = await views();
    const active = new Set(sessions);
    for (const view of all) for (const [id, s] of Object.entries(view.summaries ?? {})) {
      if (has(id) && /RUNNING|WAITING/.test(s.status)) active.add(id);
    }
    const ids = [...active].sort();
    const batch = ids.slice(offset, offset + 4);
    offset = offset + 4 < ids.length ? offset + 4 : 0;
    const knownSessions = new Set(known.map(b => b.session));
    const tracked = [...new Set([...knownSessions, ...batch])];
    const rows = [];
    const now = Date.now();
    await Promise.all(tracked.map(async id => {
      const source = owner(all, id);
      if (!source) {
        cleanIdleStamps.delete(id);
        return;
      }
      const summary = source.summaries?.[id];
      const strictlyIdle = summary?.status === "CASCADE_RUN_STATUS_IDLE";
      const idleStamp = strictlyIdle && !knownSessions.has(id)
        ? `${ownerId(source.connection)}:${summary.status}:${summary.stepCount ?? ""}:${summary.lastModifiedTime ?? ""}`
        : null;
      const saved = idleStamp ? cleanIdleStamps.get(id) : undefined;
      if (idleStamp && saved?.stamp === idleStamp && now - saved.checkedAt < cleanIdleTtlMs) return;
      try {
        const scanned = await scan(source, id);
        rows.push(...scanned);
        if (idleStamp && !scanned.some(r => r.item)) {
          cleanIdleStamps.set(id, { stamp: idleStamp, checkedAt: now });
          if (cleanIdleStamps.size > 128) cleanIdleStamps.delete(cleanIdleStamps.keys().next().value);
        } else {
          cleanIdleStamps.delete(id);
        }
      } catch {
        cleanIdleStamps.delete(id);
      }
    }));
    for (const binding of known) {
      const result = stateFor(rows, binding);
      if (result && !rows.includes(result)) rows.push(result);
    }
    return { rows, availability: all.some(v => v.summaries) ? "available" : "unavailable" };
  }
  async function readPending(binding) {
    const resident = owner(await views(), binding.session);
    if (!resident || ownerId(resident.connection) !== binding.owner) return;
    const rows = await scan(resident, binding.session);
    const row = stateFor(rows, binding);
    if (row) return { ...row, connection: resident.connection };
  }
  function responsesFor(current, answer) {
    const byId = new Map(answer.items.map(a => [a.id, a]));
    return current.templates.map((entry, i) => {
      const a = byId.get(current.item.question.items[i].id);
      return { ...entry, selectedOptionIds: a.optionIds ?? [], skipped: a.skipped ?? false, writeInResponse: a.text ?? "" };
    });
  }
  function expectedHash(current, answer) {
    return current.answers ? approvalHash(current.binding.branch, current.answers.get(answer.decision)) : nativeAnswerHash(responsesFor(current, answer));
  }
  async function answerPending(current, answer) {
    const result = current.answers ? current.answers.get(answer.decision) : { responses: responsesFor(current, answer), cancelled: false };
    const { cascadeId, trajectoryId, stepIndex } = current.binding;
    await nativeRequest(current.connection, "HandleCascadeUserInteraction", { cascadeId, interaction: {
      trajectoryId, stepIndex, [current.binding.branch]: result } }, 2200);
    return expectedHash(current, answer);
  }
  return { observePending, readPending, answerPending, expectedHash, writeEnabled };
}
