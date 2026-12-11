import { HttpError } from "../shared/common.mjs";
import { matchesSessionQuery } from "../application/session-search.mjs";

const other = { id: null, name: "未归入项目", color: "#58677A" };
const projectColor = "#31675C";
const busy = new Set(["running", "queued", "streaming", "in_progress"]);
const newest = (a, b) => b.time.localeCompare(a.time) || a.id.localeCompare(b.id);

function timelineGroups(registry, state, sessions, groupBy, projectId, limit, modern, catalogue) {
  const label = id => id === "apm" ? "APM" : registry.label(id);
  const groups = new Map();
  const projects = new Map(state.projects.map((project) => [project.id, project]));
  function append(project, entry) {
    if (projectId !== undefined && project.id !== projectId) return;
    const id = groupBy === "project" ? project.id : entry.agent;
    const name = groupBy === "project" ? project.name : label(entry.agent);
    if (!groups.has(id)) groups.set(id, { id, name, color: project.color ?? projectColor, entries: [] });
    groups.get(id).entries.push(entry);
  }
  for (const session of sessions) {
    append(session.project ?? other, {
      id: session.id, kind: "session", agent: session.agent, projectId: session.projectId ?? null,
      projectSource: session.projectSource, projectReason: session.projectReason,
      sessionId: session.id, title: session.title, summary: session.preview, timestampMs: session.timestampMs,
      status: session.status, time: session.updatedAt, apmStage: session.apm?.stage,
      writable: session.writable === true, capabilities: session.capabilities
    });
  }
  for (const task of state.tasks) {
    const project = projects.get(task.projectId);
    if (!project) continue;
    append(project, {
      id: "apm:" + task.id, kind: "apm_milestone", agent: "apm",
      sessionId: null, title: task.title, summary: task.summary,
      status: task.stage === "verified" ? "done" : task.stage, time: task.updatedAt, timestampMs: Date.parse(task.updatedAt), apmStage: task.stage
    });
  }
  for (const receipt of state.workChangeReceipts ?? []) {
    const project = projects.get(receipt.projectId);
    if (!project) continue;
    const platform = receipt.sessionId.split(":")[0];
    append(project, {
      id: "change:" + receipt.changeId + ":" + receipt.sessionId, kind: "apm_milestone",
      agent: platform, sessionId: receipt.sessionId, title: label(platform) + " · " + receipt.version,
      summary: receipt.label + (receipt.reference ? " · " + receipt.reference : ""),
      status: receipt.label, receiptState: receipt.state,
      time: receipt.at, timestampMs: Date.parse(receipt.at)
    });
  }
  const counts = entries => ({
    sessionCount: entries.filter(entry => entry.kind === "session").length,
    activeSessionCount: entries.filter(entry => entry.kind === "session" && (busy.has(entry.status) || entry.status === "waiting")).length,
    milestoneCount: entries.filter(entry => entry.kind !== "session").length,
  });
  const summary = entries => {
    const platforms = Map.groupBy(entries, entry => entry.agent);
    return { ...counts(entries), byPlatform: Object.fromEntries([...platforms].map(([id, rows]) => [id, counts(rows)])) };
  };
  if (catalogue) return state.projects.filter(project => project.selectable !== false).map(({ id, name, color }) =>
    ({ id, name, color: color ?? projectColor, ...summary(groups.get(id)?.entries ?? []) }));
  const recent = [...groups.values()].flatMap((group) => group.entries).sort(newest).slice(0, limit);
  const visible = new Set(recent.map((entry) => entry.id));
  return [...groups.values()].map(({ entries, ...group }) => {
    const activeCount = entries.filter((entry) => busy.has(entry.status)).length;
    const id = group.id ?? (modern ? null : "general");
    entries.sort(newest);
    return {
      ...group, id, ...(groupBy === "project" && { projectId: group.id }), ...summary(entries),
      status: activeCount ? "active" : "idle", activeCount,
      updatedAt: entries[0].time, timestampMs: Date.parse(entries[0].time),
      entries: entries.filter((entry) => visible.has(entry.id))
    };
  }).filter((group) => group.entries.length).sort((a, b) => newest(
    { id: a.id ?? "", time: a.updatedAt }, { id: b.id ?? "", time: b.updatedAt }));
}

export async function readProjectTimeline({ registry, coordination }, groupBy, filter, limit, { modern = false, catalogue = false, q = "" } = {}) {
  if (groupBy !== "project" && groupBy !== "platform") {
    throw new HttpError(400, "INVALID_GROUP", "请选择按项目或平台查看");
  }
  const fetchLimit = q || limit > 60 ? Math.max(300, limit) : 100;
  const { state, sessions: allSessions } = await coordination.projectDirectory("all", fetchLimit);
  const sessions = q ? allSessions.filter((session) => matchesSessionQuery(session, q)) : allSessions;
  let projectId = filter ?? undefined;
  if (filter === "" || (!modern && filter === "general")) projectId = null;
  const changes = state.sharedChanges ?? state.shared_changes;
  const sharedChanges = !catalogue && Array.isArray(changes) ? changes.filter(change => change &&
    (projectId === undefined || projectId && (change.resource?.projectId ?? change.projectId) === projectId))
    .slice(0, limit).map(change => ({
      id: change.id, projectId: change.resource?.projectId ?? change.projectId ?? "",
      resourceKey: change.resource?.key ?? change.resourceKey, revision: change.resourceRevision ?? change.revision,
      state: change.state, facts: change.facts ?? change.summary, createdAt: change.createdAt,
    })) : undefined;
  return { apmAvailable: state.available, apmStale: Boolean(state.stale), projectRevision: state.projectRevision, partial: true,
    ...(sharedChanges && { sharedChanges }),
    projects: timelineGroups(registry, state, sessions, groupBy, projectId, limit, modern, catalogue) };
}
