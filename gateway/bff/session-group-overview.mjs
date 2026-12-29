import { running } from "../application/run-progress.mjs";
import { classifySessionOperator, cleanPreviewText } from "../storage/session-groups.mjs";

function runningMember(row) {
  return running(row) || ["streaming", "in_progress"].includes(row.status) || row.extensions?.backgroundActive === true ||
    row.backgroundActive === true || Number(row.activeSubagentCount ?? row.extensions?.activeSubagentCount) > 0;
}
export function activeMember(row) {
  return runningMember(row) || ["queued", "waiting", "scheduled"].includes(row.status);
}
const preview = row => cleanPreviewText(row?.runHeadline || row?.headline || row?.summary || row?.preview || row?.title || "");
function resolveGroupAudience(group, rows) {
  if (group.audience === "ai" || group.audience === "human") return group.audience;
  if (/^(?:AI\s*后台|AI\s*工蜂|AI\s*测试|测试与探针)/i.test(String(group.name ?? "").trim())) return "ai";
  if (rows.length >= 2 && rows.every(r => r.operatorKind !== "human")) return "ai";
  return "human";
}
export function archiveEligible(row, group, pending) {
  const goalFinished = ["completed", "done", "cancelled"].includes(row?.goal?.status);
  return row && !row.archived && !row.pinned && !row.stale && row.id !== group.leadSessionId &&
    (group.workerSessionIds?.includes(row.id) || row.sessionKind === "subagent" || Boolean(row.parentSessionId)) &&
    ["idle", "done", "completed"].includes(row.status) && !activeMember(row) &&
    (row.status !== "idle" || Number(row.turnCount) > 0 || Boolean(row.lastCompletedTurnId) || goalFinished) &&
    !row.pendingApproval && row.waitReason !== "approval" && !pending.has(row.id) &&
    (!row.goal || goalFinished) && row.capabilities?.includes("archive");
}
export function groupOverview(snapshot, sessions, pending = new Map(), prefixes) {
  const members = {};
  const buckets = new Map(snapshot.groups.map(g => [g.groupId, []]));
  for (const row of sessions) {
    if (row.archived) continue;
    const groupId = snapshot.assignments[row.id];
    const isPending = pending.has(row.id) || Boolean(row.pendingApproval) || row.waitReason === "approval";
    if (!groupId && !row.pinned && !isPending) continue;
    const { operatorKind } = classifySessionOperator(row, prefixes);
    const member = {
      id: row.id, agent: row.agent, title: row.title, preview: row.preview, summary: row.summary,
      updatedAt: row.updatedAt, status: row.status, currentTurnId: row.currentTurnId,
      sessionKind: row.sessionKind, parentSessionId: row.parentSessionId, capabilities: row.capabilities,
      pinned: Boolean(row.pinned), writable: row.writable, active: activeMember(row), running: runningMember(row), pending: isPending,
      operatorKind,
      pendingTitle: pending.get(row.id) || row.pendingApproval?.title || "", runHeadline: row.runHeadline || row.headline,
      activeSubagentCount: row.activeSubagentCount ?? row.extensions?.activeSubagentCount ?? 0,
      goalTitle: typeof row.goal === "string" ? row.goal : row.goal?.objective || row.goal?.title,
    };
    members[row.id] = member;
    buckets.get(groupId)?.push(member);
  }
  const groups = snapshot.groups.map(group => {
    const rows = buckets.get(group.groupId).sort((a,b) => (b.updatedAt || "").localeCompare(a.updatedAt || ""));
    const lead = rows.find(row => row.id === group.leadSessionId);
    const focus = rows.find(row => row.pending) || rows.find(row => row.active) || lead || rows[0];
    const audience = resolveGroupAudience(group, rows);
    const aiCount = rows.filter(r => r.operatorKind !== "human").length;
    return { ...group, audience, humanCount: rows.length - aiCount, aiCount,
      runningCount: rows.filter(row => row.running).length, pendingCount: rows.filter(row => row.pending).length,
      totalCount: rows.length, leadSessionId: group.leadSessionId ?? null, leadPreview: preview(lead),
      focusPreview: cleanPreviewText(focus?.pendingTitle || "") || preview(focus), updatedAt: [group.updatedAt, rows[0]?.updatedAt].filter(Boolean).sort().at(-1) };
  });
  return { ...snapshot, groups, members };
}
