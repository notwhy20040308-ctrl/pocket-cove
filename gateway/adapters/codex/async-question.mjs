import { codexInput } from "./input.mjs";
import { iso, message } from "../../shared/common.mjs";

const tool = "request_user_input_async";
const textValue = v => typeof v === "string" && Boolean(v.trim());

export function asyncQuestionView(item) {
  if (item?.type !== "AgentMessage" || item.delivery !== "async" || typeof item.id !== "string" || !/^[\w.-]{1,160}$/.test(item.id) ||
      !Array.isArray(item.questions) || !item.questions.length || item.questions.length > 32) return;
  const items = [];
  for (const q of item.questions) {
    const options = q?.options ?? [];
    if (!textValue(q?.title) || !Array.isArray(options) || !options.every(textValue) ||
        new Set(options).size !== options.length) return;
    items.push({ id: JSON.stringify([tool, item.id, items.length]), prompt: q.title, required: true,
      skippable: false, sensitive: false, mode: options.length ? "single" : "text",
      options: options.map((label, i) => ({ id: "o" + i, label })),
      textPolicy: options.length ? "alternative" : "required" });
  }
  if (Buffer.byteLength(JSON.stringify(items)) <= 44000) return { items };
}

export function asyncQuestion(record, threadId) {
  const { item, thread_id, turn_id } = record.payload;
  const question = asyncQuestionView(item);
  if (!threadId || thread_id !== threadId || !question || !Array.isArray(item.content)) return;
  const text = item.content.filter(p => p?.type === "Text" && typeof p.text === "string")
    .map(p => p.text).join("\n");
  if (!text.trim()) return;
  return { message: { ...message(String(item.id), "assistant", text, iso(record.timestamp)),
    kind: "question", meta: { question }, ...(turn_id && { turnId: turn_id }) } };
}

export function asyncReplyRows(text) {
  const tag = "<send_user_message_question_reply>";
  const close = "</send_user_message_question_reply>";
  if (typeof text !== "string") return;
  const wire = text.trim();
  if (Buffer.byteLength(wire) > 65536 || !wire.startsWith(tag) || !wire.endsWith(close)) return;
  let rows;
  try { rows = JSON.parse(wire.slice(tag.length, -close.length)); } catch { return; }
  if (!Array.isArray(rows) || !rows.length || rows.length > 32 || !rows.every(r =>
    typeof r?.questionItemId === "string" && typeof r.question === "string" && typeof r.answer === "string")) return;
  if (new Set(rows.map(r => r.questionItemId)).size !== rows.length) return;
  for (const row of rows) {
    let ref;
    try { ref = JSON.parse(row.questionItemId); } catch { return; }
    if (!Array.isArray(ref) || ref.length !== 3 || ref[0] !== tool || typeof ref[1] !== "string" || !/^[\w.-]{1,160}$/.test(ref[1]) ||
        !Number.isSafeInteger(ref[2]) || ref[2] < 0 || ref[2] >= 32) return;
  }
  return rows;
}

// Completed rollout items are thread-bound. Only a later turn's final answer
// settles an earlier question; an async question itself also uses final_answer.
export function asyncProgress(item, turnId) {
  if (item?.type === "AgentMessage" && item.phase === "final_answer" && !item.delivery && turnId)
    return { completedTurn: turnId };
  if (item?.type !== "UserMessage" || !Array.isArray(item.content) || !item.content.length) return;
  const text = item.content.filter(v => ["Text", "text"].includes(v?.type)).map(v => v.text).join("\n");
  const rows = asyncReplyRows(text);
  if (rows) return { rows, clientId: item.client_id };
  if (text.trim().startsWith("<send_user_message_question_reply>")) return;
  return { userInput: true };
}

export function asyncReply(text) {
  const rows = asyncReplyRows(text);
  if (!rows) return;
  const items = rows.map(r => ({ id: r.questionItemId, prompt: r.question, mode: "text", selectedLabels: [],
    writeInText: r.answer, skipped: false }));
  return { text: rows.map(r => r.question + "\n" + r.answer).join("\n\n"),
    meta: { questionAnswer: { version: 1, cancelled: false, items } } };
}

export async function replayAsyncAnswer(message, threadId, findEarlier) {
  const items = message.meta.questionAnswer.items;
  const groups = new Map();
  for (const item of items) {
    const [, callId] = JSON.parse(item.id);
    if (!groups.has(callId)) {
      const record = await findEarlier(callId, r => r.type === "event_msg" && r.payload?.type === "item_completed" &&
        r.payload.thread_id === threadId && r.payload.item?.id === callId && r.payload.item.delivery === "async");
      groups.set(callId, asyncQuestionView(record?.payload.item)?.items ?? []);
    }
    const q = groups.get(callId).find(q => q.id === item.id && q.prompt === item.prompt);
    if (!q) continue;
    item.mode = q.mode;
    if (q.options.some(o => o.label === item.writeInText)) {
      item.selectedLabels = [item.writeInText];
      item.writeInText = "";
    }
  }
  return { message };
}

export function asyncAnswerRows(question, answer) {
  return question.items.map(q => {
    const selected = answer.items.find(a => a.id === q.id);
    const label = q.options.find(o => o.id === selected.optionIds?.[0])?.label;
    return { questionItemId: q.id, question: q.prompt, answer: label ?? selected.text };
  });
}

// Async question cards are completed AgentMessage items, not outstanding server callbacks.
// A reply on an active thread belongs to that exact turn. An idle thread needs a new input.
export async function deliverAsyncAnswer(call, thread, id, turnId, text, clientId) {
  if (thread?.id !== id || !["active", "idle"].includes(thread.status?.type)) {
    throw Object.assign(new Error("Codex owner is unavailable"), { code: "PENDING_OWNER_UNAVAILABLE" });
  }
  const input = { threadId: id, clientUserMessageId: clientId, input: codexInput(text) };
  const rejected = () => Object.assign(new Error("Codex rejected the answer"), { code: "UPSTREAM_REJECTED" });
  async function submit(method, params) {
    try { return await call(method, params); }
    catch (error) {
      if (error.deliveryRejected) throw Object.assign(error, { code: "PENDING_OWNER_UNAVAILABLE" });
      if (error.message === "Codex rejected " + method) throw rejected();
      throw error;
    }
  }
  if (thread.status.type === "active") {
    const steered = await submit("turn/steer", { ...input, expectedTurnId: turnId });
    if (steered?.turnId !== turnId) throw Error("Codex answer acknowledgement is uncertain");
    return;
  }
  const added = await submit("thread/queue/add", input);
  const ticket = added?.queuedSubmission?.id;
  if (typeof ticket !== "string" || !ticket) throw Error("Codex answer admission is uncertain");
  const selection = { threadId: id, queuedSubmissionId: ticket };
  const started = await call("thread/queue/start", selection).catch(() => undefined);
  if (started?.turn?.id) return;
  // A concurrent turn can win the start. Cancel only our still-queued input.
  // Missing acknowledgements remain reconcilable against the original native user item.
  if ((await call("thread/queue/delete", selection).catch(() => undefined))?.deleted) throw rejected();
  throw Error("Codex answer start is uncertain");
}
