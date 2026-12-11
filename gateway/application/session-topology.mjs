import { edgeId, topologyNode } from "../contracts/session-topology.mjs";

function edgeStatus(kind, status, outcome) {
  if (outcome === "rejected" || outcome === "uncertain") return "blocked";
  if (outcome === "accepted" || outcome === "queued") return "queued";
  if (outcome === "completed") return "done";
  if (kind === "receipt") return "done";
  if (["error","failed","blocked"].includes(status)) return "blocked";
  if (["queued","waiting"].includes(status)) return "queued";
  return ["running","streaming","active"].includes(status) ? "active" : "done";
}

export function projectTopology(rows, facts, { focusSessionId, projectId, includeSubagents, cutoff, now }) {
  const members = new Map(rows.filter(row => !row.archived && (!projectId || row.projectId === projectId) &&
    (includeSubagents || row.sessionKind !== "subagent")).map(row => [row.id, row]));
  const edges = new Map();
  const recent = new Set();
  const ranks = { explicit_header: 4, family: 3, message_link: 2, apm_ticket: 1 };
  function add({ deliveryOutcome, ...edge }) {
    if (edge.updatedAt < cutoff || !members.has(edge.fromSessionId) || !members.has(edge.toSessionId) ||
        edge.fromSessionId === edge.toSessionId) return;
    const existing = edges.get(edge.id);
    if (!existing || ranks[edge.source] > ranks[existing.source] ||
        (edge.source === existing.source && edge.updatedAt > existing.updatedAt)) {
      edges.set(edge.id, { ...edge, status: edgeStatus(edge.kind, members.get(edge.toSessionId).status, deliveryOutcome) });
    }
    recent.add(edge.fromSessionId);
    recent.add(edge.toSessionId);
  }
  function derived(from, to, kind, source, at, taskRef = null) {
    if (!at) return;
    add({ id: edgeId(from,to,kind,taskRef ?? undefined), fromSessionId: from, toSessionId: to, kind, source,
      taskRef, label: null, messageRef: null, createdAt: at, updatedAt: at });
  }
  for (const edge of facts.edges) add(edge);
  for (const receipt of edges.values()) {
    if (receipt.kind !== "receipt" || !receipt.taskRef || receipt.status !== "done") continue;
    const dispatch = edges.get(edgeId(receipt.toSessionId, receipt.fromSessionId, "dispatch", receipt.taskRef));
    if (dispatch && dispatch.updatedAt <= receipt.updatedAt) dispatch.status = "done";
  }
  for (const row of members.values()) {
    if (row.updatedAt >= cutoff || row.id === focusSessionId) recent.add(row.id);
    if (row.parentSessionId) derived(row.parentSessionId,row.id,"subagent","family",row.updatedAt);
    const link = row.subagentLink;
    if (link?.targetSessionId) {
      const incoming = link.direction === "inbound";
      derived(incoming ? link.targetSessionId : row.id, incoming ? row.id : link.targetSessionId,
        "subagent", "family", row.updatedAt);
    }
  }
  // Ticket membership has no native direction. A deterministic star connects the cluster in at most two hops.
  const tickets = new Map();
  for (const { taskRef, sessionId, updatedAt } of facts.tasks) {
    if (!members.has(sessionId) || updatedAt < cutoff) continue;
    if (!tickets.has(taskRef)) tickets.set(taskRef, new Map());
    const group = tickets.get(taskRef);
    if (!group.has(sessionId) || updatedAt > group.get(sessionId)) group.set(sessionId, updatedAt);
  }
  for (const [taskRef, group] of tickets) {
    const [first, ...others] = [...group.keys()].sort();
    for (const id of others) derived(first, id, "reference", "apm_ticket",
      group.get(first) > group.get(id) ? group.get(first) : group.get(id), taskRef);
  }
  let visible = recent;
  if (focusSessionId) {
    visible = new Set(members.has(focusSessionId) ? [focusSessionId] : []);
    for (let hop = 0; hop < 2; hop++) {
      const frontier = new Set(visible);
      for (const { fromSessionId: from, toSessionId: to } of edges.values()) {
        if (frontier.has(from)) visible.add(to);
        if (frontier.has(to)) visible.add(from);
      }
    }
  }
  return { version: 1, generatedAt: now, nodes: [...visible].sort().map(key => topologyNode(members.get(key))),
    edges: [...edges.values()].filter(edge => visible.has(edge.fromSessionId) && visible.has(edge.toSessionId))
      .sort((a,b) => a.id.localeCompare(b.id)) };
}

export async function readTopology(coordination, topology, options) {
  const { cutoff, focusSessionId, includeSubagents } = options;
  const facts = topology.recent(cutoff);
  const related = new Set(facts.tasks.map(task => task.sessionId));
  if (focusSessionId) related.add(focusSessionId);
  for (const edge of facts.edges) {
    related.add(edge.fromSessionId);
    related.add(edge.toSessionId);
  }
  const { sessions, state } = await coordination.projectDirectory("all", 300, { includeSubagents }, undefined, related);
  const tasks = new Map((state?.tasks ?? []).map(task => [task.id, task]));
  for (const binding of state?.bindings ?? []) {
    const task = tasks.get(binding.taskId);
    if (task?.updatedAt >= cutoff && (binding.generation == null || task.generation == null || task.generation === binding.generation)) {
      facts.tasks.push({ taskRef: task.id, sessionId: binding.sessionId, updatedAt: task.updatedAt });
    }
  }
  return projectTopology(sessions, facts, options);
}
