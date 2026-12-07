import { logRecentRecords } from "../history/log-feed.mjs";

const opening = "<heartbeat>";
const receipt = /^<heartbeat>\s*<automation_id>([^<>\s]+)<\/automation_id>\s*<decision>(NOTIFY|DONT_NOTIFY)<\/decision>\s*<message>([\s\S]*?)<\/message>\s*<\/heartbeat>$/u;

// Return a projection only for a complete terminal envelope, or an unfinished
// envelope on the live path. Ordinary text never needs to open the rollout.
export function heartbeatCandidate(text, partial = false) {
  const end = text.trimEnd();
  const at = end.indexOf(opening);
  const prefix = at >= 0 ? end.slice(0, at) : "";
  if (at >= 0 && (!prefix.trim() || /\n[^\S\n]*$/u.test(prefix))) {
    const match = receipt.exec(end.slice(at));
    if (match && !match[3].includes("</heartbeat>")) {
      if (match[2] === "DONT_NOTIFY") return { text: "" };
      if (match[3].trim()) return { text: match[3].trim() };
    }
    if (partial) return { text: end.slice(0, at).trimEnd() };
  }
  if (partial) {
    const tail = end.slice(end.lastIndexOf("\n") + 1).trim();
    if (tail && opening.startsWith(tail)) return { text: end.slice(0, end.lastIndexOf(tail)).trimEnd() };
  }
}

export async function heartbeatTurn(file, turnId, beforeOffset) {
  if (!file || !turnId) return false;
  const result = await logRecentRecords(file, turnId, row => {
    const p = row.payload;
    if (row.type === "event_msg" && p?.type === "task_started" && p.turn_id === turnId) {
      return { scheduled: p.turn_attribution?.turn_trigger === "automation_heartbeat_scheduled" };
    }
  }, () => true, { beforeOffset, accept: line => line.includes('"task_started"') && line.includes(turnId) });
  return result.records[0]?.scheduled === true;
}
