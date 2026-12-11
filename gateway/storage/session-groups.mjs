import { DatabaseSync } from "node:sqlite";
import { createHash, randomUUID } from "node:crypto";
import { HttpError } from "../shared/common.mjs";
import { validRuntimeOperationId } from "../contracts/operation-key.mjs";

import { buildSmartTargets, COLOR_ROTATION } from "../groups/session-classification.mjs";
export { classifySessionOperator, cleanPreviewText, resolveSessionProject } from "../groups/session-classification.mjs";

const invalid = message => { throw new HttpError(400, "INVALID_GROUP_INPUT", message); };
const conflict = () => { throw new HttpError(409, "GROUP_REVISION_CONFLICT", "分组已改变，请刷新后重试"); };
const initial = { revision: 0, updatedAt: null, groups: [], assignments: {} };
const validId = id => typeof id === "string" && /^[\w.-]{1,32}:[\w.-]{1,160}$/.test(id);

function label(value, max) {
  if (typeof value !== "string" || !value.trim() || value.length > max || /[\x00-\x1f]/.test(value)) invalid("请填写有效的分组属性");
  return value.trim();
}
function updateGroup(group, input, revision, updatedAt) {
  for (const [field, max] of [["name", 80], ["colorToken", 32], ["icon", 32]]) {
    if (field in input) group[field] = label(input[field], max);
  }
  if ("audience" in input) {
    if (!["human", "ai"].includes(input.audience)) invalid("分组受众类型无效");
    group.audience = input.audience;
  }
  if ("pinned" in input) {
    if (typeof input.pinned !== "boolean") invalid("置顶状态无效");
    group.pinned = input.pinned;
  }
  if ("sortOrder" in input) {
    if (!Number.isSafeInteger(input.sortOrder)) invalid("排序值无效");
    group.sortOrder = input.sortOrder;
  }
  return Object.assign(group, { revision, updatedAt });
}
function inferGroupAudience(name, explicit) {
  if (explicit === "human" || explicit === "ai") return explicit;
  return /^(?:AI\s*后台|AI\s*工蜂|AI\s*测试|测试与探针)/i.test(String(name ?? "").trim()) ? "ai" : "human";
}
function newGroup(name, sortOrder, colorToken = "accent", audience) {
  const cleanName = label(name, 80);
  return {
    groupId: randomUUID(),
    name: cleanName,
    colorToken: label(colorToken, 32),
    audience: inferGroupAudience(cleanName, audience),
    icon: "folder",
    pinned: false,
    sortOrder,
  };
}

export function sessionGroups(file) {
  const db = new DatabaseSync(file);
  db.exec(`PRAGMA journal_mode=WAL; PRAGMA busy_timeout=2000;
    CREATE TABLE IF NOT EXISTS directory (id INTEGER PRIMARY KEY, value TEXT NOT NULL, undo TEXT);
    CREATE TABLE IF NOT EXISTS plans (id TEXT PRIMARY KEY, value TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS receipts (id TEXT PRIMARY KEY, signature TEXT NOT NULL, value TEXT NOT NULL);`);
  db.prepare("INSERT OR IGNORE INTO directory VALUES (1, ?, NULL)").run(JSON.stringify(initial));
  const select = db.prepare("SELECT value, undo IS NOT NULL AS canUndo FROM directory WHERE id=1");
  function snapshot() {
    const row = select.get();
    return { ...JSON.parse(row.value), canUndo: Boolean(row.canUndo) };
  }
  function transaction(work) {
    db.exec("BEGIN IMMEDIATE");
    try {
      const result = work();
      db.exec("COMMIT");
      return result;
    } catch (e) { db.exec("ROLLBACK"); throw e; }
  }
  function priorOperation(id, signature) {
    if (!validRuntimeOperationId(id)) invalid("请提供操作编号");
    const prior = db.prepare("SELECT signature,value FROM receipts WHERE id=?").get(id);
    if (!prior) return;
    const oldUndo = signature === "undo" && prior.signature.startsWith('["undo",null,');
    if (signature !== prior.signature && !oldUndo) throw new HttpError(409, "OP_CONFLICT", "操作编号已用于其他请求");
    return { ...JSON.parse(prior.value), replayed: true };
  }
  function preview(rows, suggestions, expectedRevision, operationId) {
    return transaction(() => {
      const signature = JSON.stringify(["ai-plan", suggestions ?? null, expectedRevision ?? null]);
      if (operationId !== undefined) {
        const previous = priorOperation(operationId, signature);
        if (previous) return previous;
      }
      const { revision, groups, assignments } = snapshot();
      if (expectedRevision !== undefined && expectedRevision !== revision) conflict();
      const names = new Map(groups.map(g => [g.name, g]));
      const additions = [], diff = [];
      const candidates = new Map(rows.map(r => [r.id, r]));
      if (suggestions !== undefined && !Array.isArray(suggestions)) invalid("建议列表无效");
      const isAiPlan = suggestions !== undefined;
      const targets = isAiPlan ? suggestions : buildSmartTargets(rows.filter(r => !assignments[r.id]));
      const seen = new Set();
      for (const target of targets) {
        const row = candidates.get(target?.sessionId);
        if (!row || seen.has(row.id)) invalid("建议包含未知或重复的会话");
        seen.add(row.id);
        const name = label(target.name, 80);
        let group = names.get(name);
        if (!group) {
          const fallbackColor = COLOR_ROTATION[(groups.length + additions.length) % COLOR_ROTATION.length];
          group = newGroup(name, groups.length + additions.length, target.colorToken || fallbackColor, target.audience);
          names.set(name, group);
          additions.push(group);
        }
        const from = assignments[row.id] ?? null;
        if (from !== group.groupId) diff.push({ sessionId: row.id, title: row.title || row.id, from, to: group.groupId, groupName: name, audience: group.audience });
      }
      const plan = {
        planId: randomUUID(),
        revision,
        source: isAiPlan ? "ai" : "heuristic",
        algorithmVersion: 3,
        generatedAt: new Date().toISOString(),
        additions,
        diff,
      };
      db.prepare("INSERT INTO plans VALUES (?,?)").run(plan.planId, JSON.stringify(plan));
      db.exec("DELETE FROM plans WHERE rowid NOT IN (SELECT rowid FROM plans ORDER BY rowid DESC LIMIT 100)");
      if (operationId !== undefined) db.prepare("INSERT INTO receipts VALUES (?,?,?)").run(operationId, signature, JSON.stringify(plan));
      return plan;
    });
  }
  function mutate(action, input) {
    return transaction(() => {
      const planWrite = action === "ai-apply" || action === "undo";
      const tracked = planWrite || input.operationId !== undefined;
      const signature = action === "undo" ? "undo" : planWrite
        ? JSON.stringify([action, input.planId ?? null, input.expectedRevision ?? null, input.expectedUpdatedAt ?? null])
        : createHash("sha256").update(JSON.stringify([action, Object.entries(input)
          .filter(([k]) => !["operationId", "expectedRevision", "expectedUpdatedAt"].includes(k)).sort(([a],[b]) => a.localeCompare(b))])).digest("hex");
      if (tracked) {
        const previous = priorOperation(input.operationId, signature);
        if (previous) return previous;
      }
      const { canUndo, ...state } = snapshot();
      const beforeAssign = action === "batch-assign" ? JSON.stringify([state.groups, state.assignments]) : null;
      const previousAssignments = { ...state.assignments };
      let undo = null;
      const revision = state.revision + 1;
      const updatedAt = new Date(Math.max(Date.now(), state.updatedAt ? Date.parse(state.updatedAt) + 1 : 0)).toISOString();
      if (action !== "ai-apply") {
        if (!Object.hasOwn(input, "expectedRevision") && !Object.hasOwn(input, "expectedUpdatedAt")) conflict();
        if (Object.hasOwn(input, "expectedRevision") && input.expectedRevision !== state.revision) conflict();
        if (Object.hasOwn(input, "expectedUpdatedAt") && input.expectedUpdatedAt !== state.updatedAt) conflict();
      }
      let group = state.groups.find(g => g.groupId === input.groupId);
      switch (action) {
        case "create":
          group = updateGroup(newGroup(input.name, state.groups.length), input, revision, updatedAt);
          state.groups.push(group);
          break;
        case "edit":
        case "delete":
          if (!group) throw new HttpError(404, "GROUP_MISSING", "找不到分组");
          if (action === "edit") updateGroup(group, input, revision, updatedAt);
          else {
            state.groups = state.groups.filter(g => g !== group);
            for (const [key, id] of Object.entries(state.assignments)) if (id === group.groupId) delete state.assignments[key];
          }
          break;
        case "batch-assign":
          if (input.groupId !== null && !group) invalid("目标分组无效");
          if (!Array.isArray(input.sessionIds) || !input.sessionIds.length || !input.sessionIds.every(validId)) invalid("会话编号无效");
          if (input.role !== undefined && !["lead", "worker"].includes(input.role)) invalid("请选择 lead 或 worker");
          if (input.role === "lead" && !input.leadSessionId && input.sessionIds.length !== 1) invalid("请指定一位领衔会话");
          if (!group && (input.role || input.leadSessionId)) invalid("请先选择分组");
          for (const id of input.sessionIds) {
            if (group) state.assignments[id] = group.groupId;
            else delete state.assignments[id];
          }
          if (group) {
            if (input.role === "worker" || input.leadSessionId) group.workerSessionIds = [...new Set([...(group.workerSessionIds ?? []), ...input.sessionIds])];
            const lead = input.leadSessionId ?? (input.role === "lead" ? input.sessionIds[0] : null);
            if (lead !== null) {
              if (!validId(lead) || state.assignments[lead] !== group.groupId) invalid("领衔会话必须属于本组");
              group.leadSessionId = lead;
            } else if (input.role === "worker" && input.sessionIds.includes(group.leadSessionId)) group.leadSessionId = null;
          }
          break;
        case "ai-apply": {
          if (typeof input.planId !== "string") invalid("缺少计划编号");
          const row = db.prepare("SELECT value FROM plans WHERE id=?").get(input.planId);
          if (!row) throw new HttpError(404, "PLAN_MISSING", "找不到分组计划");
          const plan = JSON.parse(row.value);
          if (plan.revision !== state.revision) conflict();
          undo = JSON.stringify(state);
          for (const g of plan.additions) state.groups.push({ ...g, revision, updatedAt });
          for (const change of plan.diff) state.assignments[change.sessionId] = change.to;
          break;
        }
        case "undo":
          if (!canUndo) conflict();
          Object.assign(state, JSON.parse(db.prepare("SELECT undo FROM directory WHERE id=1").get().undo));
          break;
        default: invalid("未知分组操作");
      }
      for (const g of state.groups) {
        if (g.leadSessionId && state.assignments[g.leadSessionId] !== g.groupId) g.leadSessionId = null;
        if (g.workerSessionIds) g.workerSessionIds = g.workerSessionIds.filter(id => id !== g.leadSessionId && state.assignments[id] === g.groupId);
      }
      if (beforeAssign !== null && beforeAssign === JSON.stringify([state.groups, state.assignments])) {
        const result = { revision: state.revision, updatedAt: state.updatedAt, changed: false };
        if (tracked) db.prepare("INSERT INTO receipts VALUES (?,?,?)").run(input.operationId, signature, JSON.stringify(result));
        return result;
      }
      const affected = new Set();
      for (const id of new Set([...Object.keys(previousAssignments), ...Object.keys(state.assignments)])) {
        if (previousAssignments[id] !== state.assignments[id]) {
          affected.add(previousAssignments[id]);
          affected.add(state.assignments[id]);
        }
      }
      if (action === "batch-assign" && group) affected.add(group.groupId);
      for (const g of state.groups) if (affected.has(g.groupId)) Object.assign(g, { revision, updatedAt });
      Object.assign(state, { revision, updatedAt });
      db.prepare("UPDATE directory SET value=?, undo=? WHERE id=1").run(JSON.stringify(state), undo);
      const result = { revision, updatedAt, ...(group && { groupId: group.groupId }) };
      if (tracked) db.prepare("INSERT INTO receipts VALUES (?,?,?)").run(input.operationId, signature, JSON.stringify(result));
      return result;
    });
  }
  function latestPlan() {
    const row = db.prepare("SELECT value FROM plans ORDER BY rowid DESC LIMIT 1").get();
    const plan = row && JSON.parse(row.value);
    if (!plan || plan.revision !== snapshot().revision) return null;
    if (plan.source !== "ai" && plan.algorithmVersion !== 3) return null;
    return plan;
  }
  return { snapshot, preview, latestPlan, mutate, close: () => db.close() };
}
