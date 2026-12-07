import { subagentLink } from "../../contracts/subagent-link.mjs";
import { codexCollabActivity } from "../history/subagent-call.mjs";
import { nativeToolChildren } from "../history/tool-children.mjs";

const uuid = /^[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}$/i;

export function followupTurn(call) {
  if (call?.type === "function_call" && (call.name === "collaboration.followup_task" ||
      (call.name === "followup_task" && call.namespace === "collaboration"))) {
    return call.internal_chat_message_metadata_passthrough?.turn_id;
  }
}

export function qualifyFollowup(activity, turnId) {
  if (activity.name !== "subagent_interacted" || !turnId || activity.turnId !== turnId) return activity;
  const link = subagentLink(activity.subagentLink.targetSessionId, activity.subagentLink.targetTitle, "spawn");
  return { ...activity, name: "followup_task", title: link.summary, detailSummary: link.summary, subagentLink: link };
}

export function codexItemActivity(payload, threadId) {
  const legacy = codexCollabActivity(payload, threadId);
  if (legacy) return { ...legacy, turnId: payload.turn_id };
  const item = payload?.item;
  if (!threadId || payload?.thread_id !== threadId || !["item_started", "item_completed"].includes(payload.type) ||
      typeof payload.turn_id !== "string" || !payload.turn_id || !item || typeof item.id !== "string" ||
      !/^[\w.-]{1,115}$/.test(item.id)) return;
  const base = { id: item.id, kind: "tool", turnId: payload.turn_id, detailAvailable: false };
  if (item.type === "CommandExecution") {
    const [command] = nativeToolChildren(item);
    if (!command) return;
    const title = [command.command ?? "运行本机命令", command.target].filter(Boolean).join(" · ");
    return { ...base, name: "exec_command", toolKind: "command", title, detailSummary: title, detailAvailable: true,
      state: payload.type === "item_started" ? "running" : command.state, exitCode: command.exitCode };
  }
  if (item.type !== "SubAgentActivity" || !uuid.test(item.agent_thread_id) || item.agent_thread_id === threadId ||
      !["started", "interacted", "completed"].includes(item.kind)) return;
  const done = item.kind === "completed";
  const label = typeof item.agent_path === "string" ? item.agent_path.split("/").at(-1) : undefined;
  const link = subagentLink("codex:" + item.agent_thread_id, label, item.kind === "started" ? "spawn" : "message",
    done ? "inbound" : "outbound");
  const title = done ? "子代理完成 · " + link.targetTitle : link.summary;
  return { ...base, name: "subagent_" + item.kind, toolKind: "agent", title, detailSummary: title,
    state: payload.type === "item_completed" ? "returned" : "running", subagentLink: link };
}
