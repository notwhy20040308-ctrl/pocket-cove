import { permissionMode as displayPermission, permissionValues } from "./permission-values.mjs";
import { DatabaseSync } from "node:sqlite";
import { open } from "node:fs/promises";
import { isAbsolute, join, resolve } from "node:path";
import { dateStamp, words } from "../history/turn-changes.mjs";
import { codexTrace } from "../history/run-trace.mjs";

const goalStates = { active: "active", paused: "paused", blocked: "blocked", usage_limited: "blocked",
  budget_limited: "blocked", complete: "completed" };
const edgeStates = { open: "waiting", running: "running", active: "running", pending: "waiting",
  closed: "done", completed: "done", failed: "failed", canceled: "canceled" };

export function codexProgressMetadata(home, database) {
  let goals, retry = 0;
  const branches = new Map();
  async function branch(id) {
    const now = Date.now();
    const previous = branches.get(id);
    if (previous && previous.expires > now) return previous.value;
    const source = database();
    let recorded;
    try { recorded = words(source.prepare("SELECT git_branch FROM threads WHERE id=?").get(id)?.git_branch, 80); }
    catch { /* Older thread indices omit the branch column. */ }
    const value = recorded ?? await worktreeBranch(codexWorktree(source, id)?.root);
    branches.delete(id);
    if (branches.size >= 64) branches.delete(branches.keys().next().value);
    branches.set(id, { expires: now + 1000, value });
    return value;
  }
  function readGoal(id) {
    if (!goals && Date.now() < retry) return undefined;
    try {
      goals ??= new DatabaseSync(join(home, "goals_1.sqlite"), { readOnly: true });
      goals.exec("PRAGMA busy_timeout=20");
      const r = goals.prepare("SELECT objective,status,updated_at_ms FROM thread_goals WHERE thread_id=?").get(id);
      if (!r || !Object.hasOwn(goalStates, r.status)) return undefined;
      const main = typeof r.objective === "string" ? r.objective.trim().split(/\r?\n/, 1)[0] : "";
      return { title: words(main, 96), detail: words(r.objective, 144), status: goalStates[r.status], mode: "long_goal",
        at: dateStamp(r.updated_at_ms) };
    } catch {
      goals?.close();
      goals = undefined;
      retry = Date.now() + 5000;
    }
  }
  function subagents(id, trace) {
    const selected = new Map((trace?.subagents ?? []).map(item => [item.id, item]));
    const requested = new Set(trace?.agentIds ?? []);
    if (!trace?.turnStartedAt && !selected.size && !requested.size) return undefined;
    try {
      const rows = database().prepare(`SELECT e.child_thread_id id,e.status,t.agent_nickname label,
        t.agent_role role,t.created_at_ms started,t.updated_at_ms updated
        FROM thread_spawn_edges e LEFT JOIN threads t ON t.id=e.child_thread_id WHERE e.parent_thread_id=?
        ORDER BY t.created_at_ms DESC LIMIT 40`).all(id);
      for (const row of rows) {
        const start = dateStamp(row.started);
        const prior = selected.get(row.id);
        if (!prior && !requested.has(row.id) && (!start || !trace.turnStartedAt || start < trace.turnStartedAt)) continue;
        const updated = dateStamp(row.updated);
        const hasNewerEvent = prior?.updatedAt && (!updated || prior.updatedAt >= updated);
        // Codex 0.180+ keeps thread_spawn_edges.status="open" throughout an active subagent's lifetime;
        // do not downgrade a running child back to "waiting" simply because its thread timestamp advanced.
        const keepRunning = prior?.status === "running" && row.status === "open";
        const status = keepRunning ? "running"
          : prior?.status && (prior.status !== "running" || hasNewerEvent) ? prior.status
          : edgeStates[row.status] ?? prior?.status;
        selected.set(row.id, { id: row.id, label: words(row.label ?? row.role, 56) ?? prior?.label ?? "子代理",
          status, startedAt: prior?.startedAt ?? start,
          updatedAt: hasNewerEvent ? prior.updatedAt : updated, summary: prior?.summary });
      }
    } catch { /* Rollout-linked subagents remain usable with old database schemas. */ }
    return [...selected.values()].slice(-12);
  }
  return { readGoal, branch, subagents, close() { goals?.close(); goals = undefined; } };
}

async function shortFile(file) {
  const handle = await open(file, "r");
  try {
    const buf = Buffer.alloc(512);
    const { bytesRead } = await handle.read(buf, 0, buf.length, 0);
    return buf.toString("utf8", 0, bytesRead).trim();
  } finally { await handle.close(); }
}

export async function worktreeBranch(root) {
  if (typeof root !== "string" || !isAbsolute(root)) return undefined;
  try {
    const marker = join(root, ".git");
    const head = async () => {
      try { return await shortFile(join(marker, "HEAD")); }
      catch {
        const pointer = /^gitdir:\s*([^\r\n]+)$/i.exec(await shortFile(marker))?.[1];
        return pointer ? shortFile(join(resolve(root, pointer), "HEAD")) : undefined;
      }
    };
    return words(/^ref:\s*refs\/heads\/([^\r\n]+)$/.exec(await head())?.[1], 80);
  } catch { return undefined; }
}

export function permissionMode(sandbox, approval) {
  const values = permissionValues(sandbox, approval);
  return displayPermission(values.sandbox, values.approvalPolicy) ?? undefined;
}

export function codexProgressRecord(record, offset, threadId) {
  if (record?.type !== "turn_context") return codexTrace(record, offset, threadId);
  const context = record.payload;
  if (!context || typeof context !== "object") return;
  const { sandbox, approvalPolicy } = permissionValues(context.sandbox_policy, context.approval_policy);
  return { at: dateStamp(record.timestamp), nativeTurn: words(context.turn_id, 128),
    extensions: { sandbox: sandbox ?? undefined, approvalPolicy: approvalPolicy ?? undefined } };
}

export function codexWorktree(source, id) {
  let attachment;
  try {
    attachment = source.prepare("SELECT payload FROM thread_attachments WHERE thread_id=? AND attachment_type='worktree' LIMIT 1").get(id);
  } catch {
    try { attachment = source.prepare("SELECT 1 FROM thread_attachments WHERE thread_id=? AND attachment_type='worktree' LIMIT 1").get(id); }
    catch { /* Older thread indices omit worktree provenance. */ }
  }
  if (!attachment) return;
  try { return { root: JSON.parse(attachment.payload)?.root }; }
  catch { return {}; }
}
