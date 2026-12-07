import { splitSessionKey } from "./session-key.mjs";

const labels = { spawn: "派发任务", message: "传递消息", wait: "等待会话", close: "关闭会话" };

export function subagentLink(targetSessionId, title, actionKind, direction = "outbound") {
  if (!splitSessionKey(targetSessionId) || !Object.hasOwn(labels, actionKind) ||
      !["outbound", "inbound"].includes(direction)) return;
  const targetTitle = typeof title === "string" && /^[\p{L}\p{N} _·-]{1,48}$/u.test(title.trim())
    ? title.trim() : direction === "inbound" ? "来源会话" : "目标会话";
  return { targetSessionId, targetTitle, direction, actionKind, summary: labels[actionKind] + " · " + targetTitle };
}
