import { subagentLink } from "../../contracts/subagent-link.mjs";
import { shortName, toolArgs, toolText } from "./turn-changes.mjs";

const actions = {
  codex: { spawn_agent: "spawn", send_input: "message", send_message: "message", wait: "wait",
    wait_agent: "wait", close_agent: "close" },
  antigravity: { invoke_subagent: "spawn", send_message: "message" },
};
const threadId = /^[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}$/i;
const nativeActions = { spawnagent: "spawn", sendinput: "message", sendmessage: "message", wait: "wait", closeagent: "close" };

export function inboundAntigravityActivity(row) {
  if (row.type !== "SYSTEM_MESSAGE" || row.source !== "SYSTEM" || row.status !== "DONE" ||
      !Number.isSafeInteger(row.step_index) || typeof row.content !== "string") return;
  const header = /^(?:The following is a <SYSTEM_MESSAGE>[^\n]*\n\r?\n)?<SYSTEM_MESSAGE>\r?\n\[Message\] timestamp=\S+ sender=(\S+) priority=\w+ content=/.exec(row.content.slice(0, 1024));
  if (!header || !threadId.test(header[1])) return;
  const link = subagentLink("antigravity:" + header[1], undefined, "message", "inbound");
  return { id: "ag-mail-" + row.step_index, kind: "tool", name: "send_message", state: "returned", title: link.summary, subagentLink: link };
}

export function codexCollabActivity(payload, currentThread) {
  const item = payload?.item;
  if (!["item_started", "item_completed"].includes(payload?.type) ||
      !["CollabAgentToolCall", "collabAgentToolCall"].includes(item?.type) || !currentThread ||
      payload.thread_id !== currentThread || typeof item.id !== "string" || !/^[\w.-]{1,115}$/.test(item.id)) return;
  const sender = item.sender_thread_id ?? item.senderThreadId;
  const receivers = item.receiver_thread_ids ?? item.receiverThreadIds;
  const tool = String(item.tool).replaceAll("_", "").toLowerCase();
  if (!Object.hasOwn(nativeActions, tool) || !Array.isArray(receivers)) return;
  const outbound = sender === currentThread;
  if (outbound ? receivers.length !== 1 : !receivers.includes(currentThread)) return;
  const target = outbound ? receivers[0] : sender;
  if (!threadId.test(target) || target === currentThread) return;
  const state = String(item.status).toLowerCase();
  const link = subagentLink("codex:" + target, item.nickname ?? item.role, nativeActions[tool], outbound ? "outbound" : "inbound");
  return { id: item.id, name: item.tool, kind: "tool", title: link.summary, subagentLink: link,
    state: payload.type === "item_started" ? "running" : state === "failed" ? "failed" : "returned" };
}

export function subagentResult(output) {
  const raw = typeof output === "string" ? output.slice(0, 16384) : output;
  const data = toolArgs(raw);
  const agent = data.agent_id ?? data.agentId ?? data.thread_id ?? data.conversationId ??
    /(?:conversation[_ ]?id|thread[_ ]?id|agent[_ ]?id)\s*:\s*([a-f0-9-]{36})/i.exec(typeof raw === "string" ? raw : "")?.[1];
  return { agent, nickname: data.agent_nickname ?? data.nickname ?? data.role };
}

export function subagentCall(platform, name, raw, result) {
  const method = shortName(name);
  if (!Object.hasOwn(actions[platform], method)) return;
  const kind = actions[platform][method];
  const args = toolArgs(raw);
  const ids = args.ids ?? args.targets ?? args.thread_ids;
  if (kind === "wait" && Array.isArray(ids) && ids.length !== 1) return;
  let target = kind === "spawn" ? result?.agent ?? args.Recipient :
    args.Recipient ?? args.target ?? args.id ?? args.agent_id ?? args.thread_id ?? ids?.[0];
  target = toolText(target?.threadId ?? target?.agentId ?? target);
  if (target?.startsWith(platform + ":")) target = target.slice(platform.length + 1);
  if (!threadId.test(target ?? "")) return;
  const title = result?.nickname ?? args.nickname ?? args.role ?? args.Role ?? args.TypeName ?? args.agent_type ?? args.task_name;
  return subagentLink(platform + ":" + target, toolText(title), kind);
}

// Project only the typed activity fields. Native messages and attachments can contain arbitrary objects.
export const linkedSessionReads = new Set(["page", "changes", "progress", "activityDetail", "activitySource", "tools"]);

export function projectToolLinks(result, resolve) {
  if (!result) return result;
  const project = row => row?.subagentLink ? { ...row, subagentLink: resolve(row.subagentLink) } : row;
  let value = project(result);
  for (const field of ["activities", "tools", "messages"]) {
    if (value[field]?.some(row => row.subagentLink)) value = { ...value, [field]: value[field].map(project) };
  }
  if (value.events?.some(e => e.message?.subagentLink || e.activities?.some(row => row.subagentLink))) {
    value = { ...value, events: value.events.map(event => ({ ...event,
      ...(event.message && { message: project(event.message) }),
      ...(event.activities && { activities: event.activities.map(project) }) })) };
  }
  if (value.detail?.subagentLink) value = { ...value, detail: project(value.detail) };
  return value;
}

export function namedToolLink(link, titleFor, publicKey = id => id) {
  const native = link.targetSessionId.slice(link.targetSessionId.indexOf(":") + 1);
  const title = ["目标会话", "来源会话"].includes(link.targetTitle) ? titleFor(native) ?? link.targetTitle : link.targetTitle;
  return subagentLink(publicKey(link.targetSessionId), title, link.actionKind, link.direction);
}
