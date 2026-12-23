import { HttpError } from "../../shared/common.mjs";
import { fingerprint } from "../../contracts/pending-interactions.mjs";
import { approvalPayload, approvalHash } from "./pending-approval.mjs";

const stateOf = step => String(step.status ?? "").replace(/^CORTEX_STEP_STATUS_/, "");
const ownerId = c => fingerprint([c.pid ?? null, c.httpPort, c.csrfToken, c.lsVersion]);
const nonempty = s => typeof s === "string" && Boolean(s.trim());
// Enable native interaction writeback for Antigravity LS >= 2.34.0 (including 3.x+, rejecting <2.34.0 or malformed).
function supportsWritableVersion(lsVersion) {
  const m = /^(\d+)\.(\d+)\.(\d+)(?:[-+].*)?$/.exec(String(lsVersion ?? "").trim());
  if (!m) return false;
  const major = Number(m[1]), minor = Number(m[2]);
  return major > 2 || (major === 2 && minor >= 34);
}
const knownBranches = ["askQuestion", "permission", "runCommand", "filePermission"];
const interactionEnvelopeKeys = new Set(["trajectoryId", "stepIndex", "cascadeId", "executionId"]);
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
  const rawBranchSource = step.requestedInteraction ?? lastResponse;
  const rawKeys = rawBranchSource && typeof rawBranchSource === "object"
    ? Object.keys(rawBranchSource).filter(k =>
        !interactionEnvelopeKeys.has(k) && rawBranchSource[k] != null && typeof rawBranchSource[k] === "object")
    : [];
  const knownBranch = rawKeys.find(k => knownBranches.includes(k));
  const unknownBranch = !knownBranch ? rawKeys[0] : undefined;
  const branch = knownBranch ?? unknownBranch ?? "askQuestion";
  const binding = { owner, session, cascadeId: loc.cascadeId, trajectoryId: loc.trajectoryId,
    stepIndex: loc.stepIndex, executionId, branch,
    callId: step.metadata.toolCall?.id ?? null,
    waitingAt: step.metadata.internalMetadata?.statusTransitions?.findLast(t =>
      t.updatedStatus === "CORTEX_STEP_STATUS_WAITING")?.timestamp ?? null };
  const key = keyOf(binding);
  const status = stateOf(step);
  const completed = step.completedInteractions?.findLast(x => x.response?.[branch])?.response[branch];
  if (status !== "WAITING") {
    if (!["DONE","CLEARED","ERROR","CANCELED","CANCELLED"].includes(status)) return;
    return { key, binding, closed: true, untypedClosure: !step.requestedInteraction && !lastResponse,
      desktop: Boolean(completed && !completed.cancelled),
      resultHash: completed && !completed.cancelled && !unknownBranch
        ? (branch === "askQuestion" ? nativeAnswerHash(completed.responses) : approvalHash(branch, completed))
        : undefined };
  }
  if (unknownBranch) {
    if (completed) return;
    return { key, binding, readOnlyFallback: true,
      item: { sessionId: "antigravity:" + loc.cascadeId, platform: "antigravity", turnId: executionId, kind: "approval",
        summary: "原生交互待处理（" + unknownBranch + "）",
        approval: { subject: unknownBranch, reason: "原 IDE 发起了新版交互请求，当前暂不支持移动端直答，请在桌面端处理。", decisions: [] },
        availability: "available", canAnswer: false } };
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

export function questionPort({ config, sessions, has, connections, views, owner, executionTail, nativeRequest, clock = Date.now }) {
  if (config?.pendingInteractions?.enabled !== true || !(config.connectionFile || config.daemonDirectory)) return;
  const writeEnabled = config.pendingInteractions.readOnly === false;
  const canWrite = (connection, kind) =>
    writeEnabled && (kind === "approval" || kind === "question") && supportsWritableVersion(connection?.lsVersion);

  async function capabilities() {
    const active = writeEnabled ? await connections() : [];
    const available = kind => ({ observe: true, answer: active.some(connection => canWrite(connection, kind)) });
    return { schemaVersion: 1, approval: available("approval"), question: available("question") };
  }

  const cleanIdleStamps = new Map();
  const lastScannedAt = new Map();
  const idleRecheckMs = 30_000;
  const urgentBatchLimit = 16;
  const idleBatchLimit = 4;
  const touchScanTime = (id, now) => {
    lastScannedAt.delete(id);
    lastScannedAt.set(id, now);
    if (lastScannedAt.size > 512) lastScannedAt.delete(lastScannedAt.keys().next().value);
  };
  const summaryStamp = (resident, session) => {
    const summary = resident?.summaries?.[session];
    if (!summary || summary.status !== "CASCADE_RUN_STATUS_IDLE") return undefined;
    return `${ownerId(resident.connection)}:${summary.status}:${summary.stepCount ?? ""}`;
  };
  async function scan(resident, session) {
    const summary = resident.summaries[session];
    const { steps } = await executionTail(resident.connection, session, summary, 48);
    const source = ownerId(resident.connection);
    const decoded = steps.flatMap(step => {
      const row = decodeQuestion(step, session, source, false);
      if (row?.item) row.item.canAnswer = !row.readOnlyFallback && canWrite(resident.connection, row.item.kind);
      return row ?? [];
    });
    const hasOpen = decoded.some(row => row?.item && !row.closed);
    const stamp = !hasOpen ? summaryStamp(resident, session) : undefined;
    const now = clock();
    if (stamp) {
      cleanIdleStamps.delete(session);
      cleanIdleStamps.set(session, { stamp, scannedAt: now, expiresAt: now + idleRecheckMs });
      if (cleanIdleStamps.size > 512) cleanIdleStamps.delete(cleanIdleStamps.keys().next().value);
    } else {
      cleanIdleStamps.delete(session);
    }
    return decoded;
  }

  async function observePending(known) {
    const all = await views();
    const now = clock();
    const knownSessions = new Set(known.map(b => b.session));
    const urgent = new Set();
    const dueIdle = [];
    for (const view of all) for (const [id, s] of Object.entries(view.summaries ?? {})) {
      if (has(id) && !knownSessions.has(id) && /RUNNING|WAITING/.test(s.status ?? "")) urgent.add(id);
    }
    for (const id of sessions) {
      if (knownSessions.has(id) || urgent.has(id)) continue;
      const source = owner(all, id);
      if (!source) {
        // Evict clean stamp whenever a session disappears or its owner disconnects so reconnect forces a fresh scan.
        cleanIdleStamps.delete(id);
        lastScannedAt.delete(id);
        continue;
      }
      const stamp = summaryStamp(source, id);
      const saved = cleanIdleStamps.get(id);
      if (!stamp || (saved && saved.stamp !== stamp)) {
        urgent.add(id);
      } else if (!saved || now >= saved.expiresAt) {
        dueIdle.push(id);
      }
    }
    const oldestFirst = (a, b) =>
      (lastScannedAt.get(a) ?? 0) - (lastScannedAt.get(b) ?? 0) || (a < b ? -1 : a > b ? 1 : 0);
    const urgentBatch = [...urgent].sort(oldestFirst).slice(0, urgentBatchLimit);
    const idleBatch = dueIdle.sort(oldestFirst).slice(0, idleBatchLimit);
    const tracked = [...new Set([...knownSessions, ...urgentBatch, ...idleBatch])];
    for (const id of tracked) touchScanTime(id, now);
    const rows = [];
    await Promise.all(tracked.map(async id => {
      const source = owner(all, id);
      if (source) {
        try { rows.push(...await scan(source, id)); } catch { /* Keep the prior binding stale. */ }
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
    if (!Array.isArray(answer?.items)) throw new HttpError(422, "INVALID_ANSWER", "请检查回答格式");
    const byId = new Map(answer.items.map(a => [a?.id, a]));
    return current.templates.map((entry, i) => {
      const id = current.item.question.items[i].id;
      const a = byId.get(id);
      if (!a) throw new HttpError(422, "INVALID_ANSWER", "缺少题目的回答：" + id);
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
  return { capabilities, observePending, readPending, answerPending, expectedHash };
}
