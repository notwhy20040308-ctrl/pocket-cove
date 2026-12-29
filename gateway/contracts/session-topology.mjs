import { platformIdentities } from "./platform-identities.mjs";
import { createHash } from "node:crypto";
import { HttpError } from "../shared/common.mjs";
import { conversationLinkSessionKey, splitSessionKey } from "./session-key.mjs";

const kinds = new Set(["dispatch", "receipt", "handoff", "reference", "subagent"]);
const uuid = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
const bareLinks = platformIdentities.filter(identity => identity.bareSessionReference)
  .map(({ id, bareSessionReference }) => id + ":" + bareSessionReference);
const links = new RegExp("(?<![\\w:/.-])(?:" +
  ["(?:session|conversation)://(?:[a-z][\\w-]*:[\\w.-]+|" + uuid + ")", ...bareLinks].join("|") + ")", "gi");

export function relationHeader(value) {
  if (value === undefined) return;
  if (!splitSessionKey(value?.fromSessionId) || !kinds.has(value.kind) ||
      ["label", "taskRef"].some(k => value[k] !== undefined && (typeof value[k] !== "string" ||
        !value[k].trim() || value[k].length > (k === "label" ? 160 : 128)))) {
    throw new HttpError(422, "INVALID_SESSION_RELATION", "请提供来源会话、关系类型及有效的任务信息");
  }
  return { fromSessionId: value.fromSessionId, kind: value.kind, taskRef: value.taskRef?.trim(), label: value.label?.trim() };
}

const reserved = new Set("ISS IDEA BATCH PROJ LOCAL WORK CHG RUN TOP PR OP PI BRD ERR HTTP UTF SHA ISO RFC".split(" "));

export function projectPrefixes(values) {
  return new Set(Array.from(values ?? []).filter(value =>
    typeof value === "string" && /^[A-Z]{2,6}[0-9]?$/.test(value) && !reserved.has(value)));
}

export function textRelations(text, { knownPrefixes } = {}) {
  const targets = new Set();
  for (const [link] of text.matchAll(links)) {
    const raw = link.replace(/^(?:conversation|session):\/\//i, "").replace(/\.+$/, "");
    const key = conversationLinkSessionKey("conversation://" + raw);
    if (key) targets.add(key);
  }
  const allowed = projectPrefixes(knownPrefixes);
  const taskRefs = new Set();
  for (const [key, prefix] of text.matchAll(/\b([A-Z]{2,6}[0-9]?)-\d+\b/gi)) {
    if (/^(ISS|IDEA|BATCH)$/i.test(prefix) || allowed.has(prefix.toUpperCase())) taskRefs.add(key.toUpperCase());
  }
  const assignment = /<subtask_assignment(?:\s[^<>]*)?>/i.exec(text);
  let assignmentTaskRef;
  if (assignment) {
    assignmentTaskRef = /\btask_id=["']([\w.:-]{1,128})["']/.exec(assignment[0])?.[1] ??
      /<id>\s*([\w.:-]{1,128})\s*<\/id>/i.exec(text.slice(assignment.index))?.[1];
    if (assignmentTaskRef) taskRefs.add(assignmentTaskRef);
  }
  return { targets, taskRefs, assignmentTaskRef, kind: assignment ? "dispatch" : "reference" };
}

export function edgeId(from, to, kind, taskRef = "") {
  return "rel:" + createHash("sha256").update(JSON.stringify([from, to, kind, taskRef])).digest("hex").slice(0, 32);
}

export function topologyNode(row) {
  return { sessionId: row.id, agent: row.agent ?? splitSessionKey(row.id)?.platform, title: row.title || row.id,
    roleLabel: row.roleLabel ?? row.subagentRole ?? row.subagentMeta?.role ?? null,
    sessionKind: row.sessionKind ?? "primary", status: row.status ?? "unknown", projectId: row.projectId ?? null,
    subagentCount: row.subagentCount ?? 0, activeSubagentCount: row.activeSubagentCount ?? 0,
    contextPct: row.contextPct ?? null, updatedAt: row.updatedAt };
}
