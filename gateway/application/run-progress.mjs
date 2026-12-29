import { compactionHeadline, mergeCompaction, trimCompactionOptionalFields } from "../contracts/compaction-progress.mjs";
import { boundedWireObject } from "../shared/common.mjs";
import { dateStamp, words } from "../shared/text-and-date.mjs";
import { normalizeWaitTimers, primaryWaitTimer } from "../contracts/wait-timers.mjs";

export const running = session => session?.status === "running" || Boolean(session?.currentTurnId);
const openStates = new Set(["running", "scheduled", "waiting"]);
const validStates = new Set([...openStates, "returned", "failed"]);
const limitBytes = 8192 - 64;

export function shortSubagentRole(...candidates) {
  const role = candidates.find(value => typeof value === "string" &&
    /^[\p{L}\p{N} _.-]{1,48}$/u.test(value.trim()) &&
    !/[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}|[a-f\d]{24,}/i.test(value));
  return role ? [...role.trim()].slice(0, 20).join("") : null;
}

export function activityOwner(session) {
  const isSubagent = session?.sessionKind === "subagent" || Boolean(session?.parentSessionId);
  const meta = session?.subagentMeta;
  return { isSubagent, subagentRole: isSubagent ? shortSubagentRole(meta?.role, meta?.nickname) : null };
}

export function activityValue(row, owner) {
  if (!row?.id || !validStates.has(row.state)) return undefined;
  return { id: words(row.id, 115), kind: "tool", ...owner, name: words(row.name, 48),
    ...(Number.isSafeInteger(row.activityOrdinal) && row.activityOrdinal > 0 && { activityOrdinal: row.activityOrdinal }),
    ...(row.subagentLink && { subagentLink: row.subagentLink }),
    title: words(row.title, 64), state: row.state, summary: words(row.summary, 48),
    detailSummary: words(row.detailSummary, 80), toolKind: words(row.toolKind, 12), target: words(row.target, 48),
    exitCode: Number.isSafeInteger(row.exitCode) ? row.exitCode : undefined,
    detailAvailable: row.detailAvailable === true || undefined,
    durationMs: Number.isFinite(row.durationMs) && row.durationMs >= 0 ? row.durationMs : undefined,
    at: dateStamp(row.at), turnId: words(row.turnId, 128) };
}

export function progressFrame(data, extension) {
  const frame = {
    ...data,
    waitTimers: normalizeWaitTimers(data.waitTimers),
    activities: data.activities?.slice(-40),
    steps: data.steps?.slice(0, 20),
    subagents: data.subagents?.slice(0, 12),
    ...(Array.isArray(data.pastGoals) && data.pastGoals.length ? { pastGoals: data.pastGoals.slice(0, 5) } : {}),
  };
  if (!Array.isArray(data.pastGoals) || !data.pastGoals.length) delete frame.pastGoals;
  const extensions = boundedWireObject(data.extensions, 1024);
  if (extensions && Object.keys(extensions).length) frame.extensions = extensions;
  else delete frame.extensions;

  const trimmedCompaction = trimCompactionOptionalFields(frame.compaction);
  const legacy = extension?.key && boundedWireObject(data[extension.key], limitBytes);
  if (extension?.key) {
    if (legacy) {
      for (const [name, max] of Object.entries(extension.limits ?? {})) {
        if (Number.isSafeInteger(max) && Array.isArray(legacy[name])) legacy[name] = legacy[name].slice(0, max);
      }
      frame[extension.key] = legacy;
    } else delete frame[extension.key];
  }
  if (frame.changes) frame.changes = { files: frame.changes.files?.slice(-20), commits: frame.changes.commits?.slice(-5), docs: frame.changes.docs?.slice(-5) };
  const bytes = () => Buffer.byteLength(JSON.stringify(frame));
  const fieldLists = () => [frame.activities, frame.changes?.files, frame.changes?.commits, frame.changes?.docs,
    frame.subagents, ...Object.values(frame[extension?.key] ?? {}).filter(Array.isArray)];
  while (bytes() > limitBytes) {
    const list = fieldLists().find(rows => rows?.length > 2);
    if (list) list.shift();
    else if (frame.pastGoals?.length) frame.pastGoals.pop();
    else if (frame.changes) delete frame.changes;
    else if (frame.subagents) delete frame.subagents;
    else if (extension?.key && Object.hasOwn(frame, extension.key)) delete frame[extension.key];
    else if (frame.extensions) delete frame.extensions;
    else if (frame.waitTimers.length > 1) frame.waitTimers.pop();
    else if (trimmedCompaction && frame.compaction !== trimmedCompaction) frame.compaction = trimmedCompaction;
    else if (frame.goal?.detail) frame.goal = { ...frame.goal, detail: undefined };
    else if (frame.activities?.length) frame.activities.shift();
    else if (frame.steps?.length) {
      const removable = frame.steps.findLastIndex(step => step.status !== "in_progress");
      frame.steps.splice(removable, 1);
    } else if (frame.compaction) delete frame.compaction;
    else break;
  }
  for (const key of ["activities", "steps", "subagents", "pastGoals", "waitTimers"]) if (!frame[key]?.length) delete frame[key];
  return frame;
}

export function buildProgress(session, source, live, policy = {}) {
  const status = running(session) ? "running" : session?.status;
  if (!source && !live && !["running", "waiting", "queued"].includes(status)) return undefined;
  const { id: sessionId, agent: platform } = session;
  const nativeTurn = session.currentTurnId || live?.activeTurnId;
  const local = source && (!nativeTurn || !source.nativeTurn || source.nativeTurn === nativeTurn) ? source : undefined;
  const turnId = nativeTurn || local?.turnId;
  const plan = live?.activeTurnId === turnId ? live?.progress : undefined;
  if (!local && !turnId && !live?.compaction && status === "running" && !policy.allowRunningWithoutTurnId) return undefined;
  const started = dateStamp(local?.turnStartedAt ?? plan?.turnStartedAt);
  const tools = new Map((local?.activities ?? []).map(item => [item.id, item]));
  if (status === "running") for (const row of live?.tools ?? []) {
    if (row.turnId && turnId && row.turnId !== turnId) continue;
    const old = tools.get(row.id);
    tools.set(row.id, { ...old, ...row, at: old?.at ?? row.at, subagentLink: row.subagentLink ?? old?.subagentLink });
  }
  const owner = activityOwner(session);
  const activities = [...tools.values()].map(row => activityValue(row, owner)).filter(Boolean);
  const activeTool = activities.findLast(item => item.state === "running" || item.state === "waiting");
  const task = activeTool ?? activities.findLast(item => item.state === "scheduled");
  const localApproval = local?.pendingApproval;
  const pendingApproval = status === "running" ? plan?.pendingApproval ??
    (plan?.approvalResolvedAt && localApproval?.at && plan.approvalResolvedAt >= localApproval.at ? undefined : localApproval) : undefined;
  const steps = plan?.steps ?? local?.steps;
  const currentStep = steps?.find(item => item.status === "in_progress");
  const waitTimers = normalizeWaitTimers(local?.waitTimers);
  const timer = primaryWaitTimer(waitTimers);
  const timerReason = timer?.kind === "wait_agent" ? "subagent" : timer?.kind === "wait_command" ? "tool" : "timer";
  const compaction = mergeCompaction(!live?.activeTurnId || live.activeTurnId === turnId ? live?.compaction : undefined, local?.compaction);
  const compacting = compactionHeadline(compaction);
  const waitReason = pendingApproval ? "approval" : compacting ? "compacting" : timer ? timerReason
    : status === "waiting" || status === "queued" ? "queued" : status === "running"
    ? local?.waitingForAgent ? "subagent" : task || local?.waitReason === "tool" ? "tool" : "thinking" : undefined;
  const event = [local?.lastEventAt, plan?.lastEventAt,
    ...activities.map(row => row.at)].filter(Boolean).sort().at(-1);
  const liveNote = policy.commentaryInProgress && status === "running" && live?.activeTurnId === turnId
    ? live?.messages?.findLast(message => message.meta?.phase === "commentary")?.text : undefined;
  const focus = words(liveNote, 96) ?? local?.focus;
  const backgroundTaskCount = Number.isSafeInteger(local?.backgroundTaskCount) && local.backgroundTaskCount > 0
    ? local.backgroundTaskCount
    : Number.isSafeInteger(session?.extensions?.backgroundTaskCount) && session.extensions.backgroundTaskCount > 0
      ? session.extensions.backgroundTaskCount
      : undefined;
  const backgroundHeadline = status !== "running" && backgroundTaskCount ? local?.headline : undefined;
  const headline = words((pendingApproval ? undefined : compacting) ?? backgroundHeadline ?? focus ?? currentStep?.title ?? task?.title ??
    activities.at(-1)?.title ?? local?.goal?.title ?? (status === "running" ? policy.defaultRunningHeadline : undefined), 40);
  const extension = policy.progressExtension;
  const legacy = extension?.key && local?.[extension.key];
  const pastGoals = Array.isArray(local?.pastGoals) && local.pastGoals.length
    ? local.pastGoals
    : Array.isArray(session?.pastGoals) && session.pastGoals.length
      ? session.pastGoals
      : undefined;
  return progressFrame({ schemaVersion: 2, sessionId, platform, turnId: words(turnId, 128), status,
    turnStartedAt: started, ...(compaction && { compaction }),
    activeStepStartedAt: dateStamp((compacting && compaction.startedAt) ?? local?.activeStepStartedAt ?? activeTool?.at ?? currentStep?.startedAt),
    lastEventAt: event, updatedAt: event ?? started,
    waitTimers, waitReason, waitDetail: words(pendingApproval?.title ?? compacting ?? timer?.label ?? (waitReason === "subagent" ? "等待子代理返回"
      : waitReason === "queued" ? "等待当前队列" : task?.title ?? local?.focus), 72),
    headline, phase: compacting && !pendingApproval ? "compacting" : local?.phase, goal: local?.goal, ...(pastGoals ? { pastGoals } : {}), focus, pendingApproval,
    ...(backgroundTaskCount ? { backgroundTaskCount } : {}),
    ...(local?.observedActivityCount !== undefined && activities.every(row => row.activityOrdinal !== undefined) &&
      { observedActivityCount: local.observedActivityCount }),
    steps, subagents: local?.subagents, activities, changes: local?.changes, extensions: { ...session.extensions, ...local?.extensions },
    ...(legacy ? { [extension.key]: legacy } : {}) }, extension);
}

export function progressPulse(snapshot) {
  const link = snapshot?.activities?.findLast(tool => tool.subagentLink)?.subagentLink;
  return { ...(snapshot?.headline ? { runHeadline: snapshot.headline } : {}),
    ...(link && { subagentLink: link }),
    ...(snapshot?.turnStartedAt ? { turnStartedAt: snapshot.turnStartedAt } : {}) };
}

export function normalizeSteps(raw, at) {
  let list = raw;
  if (typeof list === "string") {
    try { list = JSON.parse(list); }
    catch {
      list = list.split("\n").map(line => {
        const m = /^\s*(?:[-*]\s*)?\[([ xX/])\]\s*(.+)$/.exec(line);
        return m && { title: m[2], status: /x/i.test(m[1]) ? "done" : m[1] === "/" ? "in_progress" : "pending" };
      }).filter(Boolean);
    }
  }
  if (!Array.isArray(list)) return undefined;
  const map = { pending: "pending", todo: "pending", not_started: "pending", inProgress: "in_progress",
    in_progress: "in_progress", running: "in_progress", active: "in_progress",
    done: "done", completed: "done", complete: "done", skipped: "skipped", canceled: "canceled", cancelled: "canceled", failed: "failed" };
  return list.slice(0, 20).flatMap((row, i) => {
    const title = words(row?.title ?? row?.step ?? row?.content ?? row?.name, 80);
    const status = map[row?.status ?? row?.state];
    return title && status ? [{ id: words(row.id, 64) ?? "step-" + (i + 1), title, status,
      note: words(row.note, 64), ...(status === "in_progress" ? { startedAt: at } : {}) }] : [];
  });
}

export function approvalHint(kind, title, summary, at) {
  return { kind, title: words(title, 56) ?? (kind === "permission" ? "等待权限确认" : "等待你的回答"),
    summary: words(summary, 96), at: dateStamp(at) };
}
