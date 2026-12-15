import { logRecentRecords } from "../history/log-feed.mjs";

const opening = "<heartbeat>";
const receipt = /^<heartbeat>\s*<automation_id>([^<>\s]+)<\/automation_id>\s*<decision>(NOTIFY|DONT_NOTIFY)<\/decision>\s*<message>([\s\S]*?)<\/message>\s*<\/heartbeat>$/u;

// The scheduler database records dispatch, not completion. Join the exact
// terminal envelope to its own native scheduled turn, never a nearby chat.
export async function taskRunReceipts(reader, tasks) {
  const times = new Map(tasks.map(t => [t.id, Date.parse(t.lastRun.triggeredAt)]));
  const pending = new Map(), found = new Map();
  const earliest = Math.min(...times.values());
  await logRecentRecords(reader, "scheduled-results", row => {
    if (row.type !== "event_msg") return;
    const p = row.payload;
    const at = Date.parse(row.timestamp);
    if (!p?.turn_id || !Number.isFinite(at)) return;
    if (at < earliest) return true;
    if (p.type === "task_complete" && typeof p.last_agent_message === "string") {
      const match = receipt.exec(p.last_agent_message.trim());
      if (match && times.has(match[1]) && !match[3].includes("</heartbeat>")) {
        pending.set(p.turn_id, {id:match[1], at, silent:match[2] === "DONT_NOTIFY",
          summary:match[3].trim().slice(0, 1200)});
      }
    } else if (p.type === "task_started" && p.turn_attribution?.turn_trigger === "automation_heartbeat_scheduled") {
      const end = pending.get(p.turn_id);
      if (!end || end.at < at || found.has(end.id)) return;
      const delay = at - times.get(end.id);
      if (delay >= 0 && delay < 60_000) {
        found.set(end.id, {finishedAt:new Date(end.at).toISOString(), summary:end.summary, silent:end.silent});
        if (found.size === times.size) return true;
      }
    }
  }, () => true, {budget:4*1024*1024, accept:line=>line.includes('"task_started"') || line.includes('"task_complete"')});
  return found;
}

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
