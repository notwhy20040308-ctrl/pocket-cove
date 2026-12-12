import { basename } from "node:path";
import { sha } from "../shared/common.mjs";
import { splitSessionKey } from "../contracts/session-key.mjs";
import { ledgerProjects } from "./apm/ledger-projects.mjs";

const STATE_PRIORITY = { attention: 0, working: 1, standby: 2, ended: 3 };
const SAFE_ID_RE = /[^A-Za-z0-9_-]+/g;
const BOILERPLATE_PHRASES = new Set(["已交付；后续变化按新范围接纳", "已交付", "待命中", "正在努力处理中"]);
const GENERIC_HEADINGS = new Set(["结论", "总结", "摘要", "概述", "现状", "背景", "核心结论", "评审结论"]);

export function safeSegment(value, maxLen = 48) {
  const raw = String(value ?? "").trim();
  const cleaned = raw.replace(SAFE_ID_RE, "-").replace(/^[-_]+|[-_]+$/g, "");
  if (!cleaned) return sha(raw).slice(0, 8);
  if (cleaned !== raw) {
    const digest = sha(raw).slice(0, 6);
    return `${cleaned.slice(0, Math.max(1, maxLen - 7))}-${digest}`;
  }
  return cleaned.slice(0, maxLen);
}

export function makeSyntheticId(...parts) {
  const segments = parts
    .filter(part => part !== null && part !== undefined && String(part).trim() !== "")
    .map(part => safeSegment(part, 36));
  let joined = segments.join("--");
  if (joined.length > 128) {
    joined = `${joined.slice(0, 115)}--${sha(joined).slice(0, 11)}`;
  }
  return joined || "mission--default";
}

function sanitizeSentence(text) {
  if (typeof text !== "string" || !text.trim()) return null;
  const cleaned = text
    .replace(/```[\s\S]*?```/g, " ")
    .replace(/\[([^\]]+)\]\([^)]+\)/g, "$1")
    .replace(/\[([^\]]+)\]\([^)]*$/g, "$1");
  let fallbackHeading = null;
  for (const rawLine of cleaned.split(/\r?\n/)) {
    const isHeading = rawLine.trimStart().startsWith("#");
    const line = rawLine.replace(/^[\s#>*\-•·\d.]+/, "").trim();
    if (!line || BOILERPLATE_PHRASES.has(line)) continue;
    const first = line.split(/[。！？\n]/, 1)[0].trim();
    if (!first || BOILERPLATE_PHRASES.has(first)) continue;
    if (isHeading && (GENERIC_HEADINGS.has(first) || first.length <= 8)) {
      fallbackHeading ??= first.slice(0, 80);
      continue;
    }
    return first.slice(0, 80);
  }
  return fallbackHeading;
}

function parseBoolParam(raw, fallback) {
  if (raw === null || raw === undefined || raw === "") return fallback;
  const low = String(raw).trim().toLowerCase();
  if (low === "false" || low === "0") return false;
  if (low === "true" || low === "1") return true;
  return fallback;
}

function inferProjectFromSession(session) {
  if (!session) return null;
  if (typeof session.projectId === "string" && session.projectId.trim()) return session.projectId.trim();
  if (typeof session.project?.id === "string" && session.project.id.trim()) return session.project.id.trim();
  const rawPath = session.workspace || session.cwd;
  if (typeof rawPath === "string" && rawPath.trim()) {
    const cleaned = rawPath.trim().replace(/[\\/]+$/, "");
    const leaf = basename(cleaned);
    if (leaf) return leaf;
  }
  return null;
}

function extractHeadline(state, stateReason, session) {
  if (state === "attention") {
    if (session.pendingApproval && typeof session.pendingApproval === "object" && session.pendingApproval.title) {
      return String(session.pendingApproval.title).trim().slice(0, 80);
    }
    if (stateReason === "pending_approval") return "等待人工审批确认";
    if (stateReason === "execution_error") return sanitizeSentence(session.headline || session.preview) || "子代理执行异常";
  }
  if (state === "working") {
    const live = sanitizeSentence(session.headline);
    if (live) return live;
    if (stateReason === "background_waiting") return "等待后台定时或子代理返回";
    if (stateReason === "queued_input") return "新指令已入队，等待本轮接续";
    return null;
  }
  return sanitizeSentence(session.headline) || sanitizeSentence(session.preview);
}

export function deriveNativeMemberState(session) {
  const status = String(session?.status ?? "").toLowerCase();
  const viewAct = session?.id ? ["view"] : [];
  if (session?.archived === true) {
    return { state: "ended", stateReason: "archived", outcome: "completed", actions: viewAct };
  }
  if (session?.waitReason === "approval" || session?.pendingApproval != null) {
    return { state: "attention", stateReason: "pending_approval", outcome: "pending", actions: [...viewAct, "send", "halt"] };
  }
  if (status === "error" || status === "failed") {
    return { state: "attention", stateReason: "execution_error", outcome: "pending", actions: [...viewAct, "send", "halt"] };
  }
  if (status === "running" || status === "busy" || status === "streaming" || status === "in_progress") {
    return { state: "working", stateReason: "running", outcome: "pending", actions: [...viewAct, "send", "halt"] };
  }
  if (session?.extensions?.backgroundActive || status === "waiting" || status === "queued") {
    const stateReason = status === "queued" ? "queued_input" : "background_waiting";
    return { state: "working", stateReason, outcome: "pending", actions: [...viewAct, "send", "halt"] };
  }
  return { state: "ended", stateReason: "completed", outcome: "completed", actions: viewAct };
}

function summarizeMissionMembers(members) {
  const counts = { total: members.length, working: 0, standby: 0, attention: 0, ended: 0 };
  let totalTokens = 0;
  let totalCalls = 0;
  let eligibleSettleCount = 0;
  let updatedAt = "";
  for (const member of members) {
    const st = member.state;
    if (Object.hasOwn(counts, st)) counts[st] += 1;
    totalTokens += Number(member.usage?.tokens_used ?? 0) || 0;
    totalCalls += Number(member.usage?.calls_total ?? 0) || 0;
    if (member.settle_eligible === true || (st === "standby" && Array.isArray(member.actions) && member.actions.includes("settle"))) {
      eligibleSettleCount += 1;
    }
    if (typeof member.updated_at === "string" && member.updated_at > updatedAt) {
      updatedAt = member.updated_at;
    }
  }
  let state = "ended";
  if (counts.attention > 0) state = "attention";
  else if (counts.working > 0) state = "working";
  else if (counts.standby > 0) state = "standby";

  const canSettleAll = counts.working === 0 && counts.attention === 0 && eligibleSettleCount > 0 && eligibleSettleCount === counts.standby;
  return { counts, state, isActive: state !== "ended", totalTokens, totalCalls, eligibleSettleCount, canSettleAll, updatedAt };
}

export function computeMissionsSummary(missions) {
  const allMembers = missions.flatMap(mission => Array.isArray(mission.members) ? mission.members : []);
  return {
    total_missions: missions.length,
    active_missions: missions.filter(mission => mission.state !== "ended").length,
    ended_missions: missions.filter(mission => mission.state === "ended").length,
    total_members: allMembers.length,
    working_members: allMembers.filter(member => member.state === "working").length,
    standby_members: allMembers.filter(member => member.state === "standby").length,
    attention_members: allMembers.filter(member => member.state === "attention").length,
    ended_members: allMembers.filter(member => member.state === "ended").length,
    total_tokens: allMembers.reduce((sum, member) => sum + (Number(member.usage?.tokens_used ?? 0) || 0), 0),
    total_calls: allMembers.reduce((sum, member) => sum + (Number(member.usage?.calls_total ?? 0) || 0), 0),
  };
}

function sortMembers(members) {
  return [...members].sort((a, b) =>
    (STATE_PRIORITY[a.state] ?? 9) - (STATE_PRIORITY[b.state] ?? 9) ||
    String(a.member_id ?? "").localeCompare(String(b.member_id ?? ""))
  );
}

function sortMissions(missions) {
  return [...missions].sort((a, b) =>
    (STATE_PRIORITY[a.state] ?? 9) - (STATE_PRIORITY[b.state] ?? 9) ||
    String(b.updated_at ?? "").localeCompare(String(a.updated_at ?? "")) ||
    String(a.mission_id ?? "").localeCompare(String(b.mission_id ?? ""))
  );
}

function resolveRootSessionKey(session, sessionsById) {
  let rootKey = session.parentSessionId || session.id;
  const visited = new Set([session.id]);
  let hops = 0;
  while (rootKey && !visited.has(rootKey) && hops < 8) {
    visited.add(rootKey);
    const parent = sessionsById.get(rootKey);
    if (!parent?.parentSessionId) break;
    rootKey = parent.parentSessionId;
    hops += 1;
  }
  return rootKey || session.id;
}

function projectMatchesFilter(missionProject, filterProject, projectMatcher) {
  if (!filterProject) return true;
  if (typeof missionProject !== "string") return false;
  if (missionProject.toLowerCase() === filterProject.toLowerCase()) return true;
  if (projectMatcher) {
    const filterGroup = projectMatcher.groupFor(filterProject);
    if (filterGroup && projectMatcher.groupFor(missionProject) === filterGroup) return true;
  }
  return false;
}

export function projectNativeMissions(sessions = [], {
  project = null,
  state: stateFilter = null,
  includeEnded = true,
  includeNative = true,
  projectRefs,
} = {}) {
  if (!includeNative) {
    return {
      ok: true,
      source: "gateway_native",
      missions: [],
      summary: computeMissionsSummary([]),
      alerts: [],
      next_cursor: 0,
    };
  }
  const projectMatcher = projectRefs ? ledgerProjects(projectRefs) : null;
  const sessionsById = new Map();
  for (const session of sessions) {
    if (session?.id) sessionsById.set(session.id, session);
  }
  const subagents = sessions.filter(session =>
    session && typeof session.id === "string" && (session.sessionKind === "subagent" || Boolean(session.parentSessionId))
  );

  const grouped = new Map();
  for (const sub of subagents) {
    const rootKey = resolveRootSessionKey(sub, sessionsById);
    const rootSession = sessionsById.get(rootKey);
    const rootSplit = splitSessionKey(rootKey);
    const subSplit = splitSessionKey(sub.id);
    const rootPlatform = rootSession?.agent || rootSplit?.platform || sub.agent || subSplit?.platform || "native";
    const rootNativeId = rootSplit?.id || rootKey;
    const missionId = makeSyntheticId("native", rootPlatform, rootNativeId);
    const subPlatform = sub.agent || subSplit?.platform || "native";
    const subNativeId = subSplit?.id || sub.id;
    const memberId = makeSyntheticId("sub", subPlatform, subNativeId);

    if (!grouped.has(missionId)) {
      const inferredProject = inferProjectFromSession(rootSession) || inferProjectFromSession(sub) || "default";
      grouped.set(missionId, {
        mission_id: missionId,
        parent_id: null,
        title: rootSession?.displayTitle || rootSession?.title || sub.displayTitle || sub.title || `原生子代理编队 (${rootPlatform})`,
        parent_state: null,
        project: inferredProject,
        coordinator_session_key: rootKey,
        source: "gateway_native",
        members: [],
      });
    }

    const { state, stateReason, outcome, actions } = deriveNativeMemberState(sub);
    grouped.get(missionId).members.push({
      member_id: memberId,
      mission_id: missionId,
      title: sub.displayTitle || sub.title || memberId,
      role: "subagent",
      origin: "native_subagent",
      platform: subPlatform,
      session_key: sub.id,
      state,
      state_reason: stateReason,
      outcome,
      settle_eligible: false,
      headline: extractHeadline(state, stateReason, sub),
      artifact_ref: null,
      usage: {
        tokens_used: 0,
        max_tokens: null,
        calls_total: 0,
        model: sub.model ?? sub.modelId ?? null,
        thinking: null,
        occupied_tokens: null,
        context_window_tokens: null,
      },
      actions,
      updated_at: sub.updatedAt ?? "",
      technical: {
        lease_id: null,
        change_id: null,
        lease_status: null,
        change_state: null,
        session_status: sub.status ?? null,
        watchdog_state: null,
        branch: null,
        worktree_path: null,
        write_scope: [],
        parent_session_key: sub.parentSessionId ?? null,
        cwd: sub.cwd ?? sub.workspace ?? null,
        spawn_edge_status: null,
      },
    });
  }

  const missions = [];
  for (const draft of grouped.values()) {
    const members = sortMembers(draft.members);
    const stats = summarizeMissionMembers(members);
    const mission = {
      mission_id: draft.mission_id,
      parent_id: draft.parent_id,
      title: draft.title,
      parent_state: draft.parent_state,
      project: draft.project,
      coordinator_session_key: draft.coordinator_session_key,
      source: draft.source,
      state: stats.state,
      is_active: stats.isActive,
      counts: stats.counts,
      eligible_settle_count: stats.eligibleSettleCount,
      can_settle_all: stats.canSettleAll,
      total_tokens: stats.totalTokens,
      total_calls: stats.totalCalls,
      updated_at: stats.updatedAt,
      members,
    };
    if (!projectMatchesFilter(mission.project, project, projectMatcher)) continue;
    if (stateFilter && mission.state !== stateFilter) continue;
    if (!includeEnded && mission.state === "ended") continue;
    missions.push(mission);
  }

  const sorted = sortMissions(missions);
  return {
    ok: true,
    source: "gateway_native",
    missions: sorted,
    summary: computeMissionsSummary(sorted),
    alerts: [],
    next_cursor: 0,
  };
}

export async function readNativeMissions({ coordination, config, searchParams } = {}) {
  const params = searchParams instanceof URLSearchParams ? searchParams : new URLSearchParams(searchParams ?? "");
  const includeNative = parseBoolParam(params.get("include_native"), true);
  const includeEnded = parseBoolParam(params.get("include_ended"), true);
  const project = params.get("project") || null;
  const state = params.get("state") || null;
  const projectRefs = config?.apmProjectRefs ?? config?.apmIdeaProjectRefs;

  if (!includeNative || !coordination?.projectDirectory) {
    return projectNativeMissions([], { project, state, includeEnded, includeNative: false, projectRefs });
  }
  const { sessions } = await coordination.projectDirectory("all", 300, { includeSubagents: true });
  return projectNativeMissions(sessions, { project, state, includeEnded, includeNative, projectRefs });
}

export function mergeMissionsSnapshots(apmSnapshot, nativeSnapshot, { state: stateFilter = null, includeEnded = true, projectRefs } = {}) {
  const nativeMissions = Array.isArray(nativeSnapshot?.missions) ? nativeSnapshot.missions : [];
  if (!nativeMissions.length) return apmSnapshot;

  const mergedMissions = (apmSnapshot.missions ?? []).map(mission => ({
    ...mission,
    members: Array.isArray(mission.members) ? mission.members.map(member => ({ ...member })) : [],
  }));

  const seenSessionKeys = new Set();
  const byMissionId = new Map();
  const projects = ledgerProjects(projectRefs);
  const byCoordinator = new Map();
  for (const mission of mergedMissions) {
    if (mission.mission_id) byMissionId.set(mission.mission_id, mission);
    const coord = mission.coordinator_session_key;
    if (typeof coord === "string" && coord && mission.state !== "ended" && mission.is_active !== false) {
      if (!byCoordinator.has(coord)) byCoordinator.set(coord, []);
      byCoordinator.get(coord).push(mission);
    }
    for (const member of mission.members) {
      if (typeof member?.session_key === "string" && member.session_key) {
        seenSessionKeys.add(member.session_key);
      }
    }
  }

  let mutated = false;
  for (const nativeMission of nativeMissions) {
    const freshMembers = (nativeMission.members ?? []).filter(member => {
      const key = member?.session_key;
      if (typeof key === "string" && key) {
        if (seenSessionKeys.has(key)) return false;
        seenSessionKeys.add(key);
      }
      return true;
    });
    if (!freshMembers.length) continue;

    const candidates = byCoordinator.get(nativeMission.coordinator_session_key)?.filter(mission =>
      nativeMission.project && projectMatchesFilter(mission.project, nativeMission.project, projects)
    );
    const target = byMissionId.get(nativeMission.mission_id) ?? (candidates?.length === 1 ? candidates[0] : null);

    if (target) {
      const attached = freshMembers.map(member => ({ ...member, mission_id: target.mission_id }));
      target.members = sortMembers([...target.members, ...attached]);
      const stats = summarizeMissionMembers(target.members);
      target.counts = stats.counts;
      target.state = stats.state;
      target.is_active = stats.isActive;
      target.eligible_settle_count = stats.eligibleSettleCount;
      target.can_settle_all = stats.canSettleAll;
      target.total_tokens = stats.totalTokens;
      target.total_calls = stats.totalCalls;
      if (stats.updatedAt > (target.updated_at ?? "")) target.updated_at = stats.updatedAt;
      mutated = true;
    } else {
      const members = sortMembers(freshMembers);
      const stats = summarizeMissionMembers(members);
      const mission = {
        ...nativeMission,
        members,
        counts: stats.counts,
        state: stats.state,
        is_active: stats.isActive,
        eligible_settle_count: stats.eligibleSettleCount,
        can_settle_all: stats.canSettleAll,
        total_tokens: stats.totalTokens,
        total_calls: stats.totalCalls,
        updated_at: stats.updatedAt,
      };
      if (stateFilter && mission.state !== stateFilter) continue;
      if (!includeEnded && mission.state === "ended") continue;
      mergedMissions.push(mission);
      byMissionId.set(mission.mission_id, mission);
      mutated = true;
    }
  }

  if (!mutated) return apmSnapshot;

  const sorted = sortMissions(mergedMissions);
  return {
    ...apmSnapshot,
    missions: sorted,
    summary: computeMissionsSummary(sorted),
  };
}
