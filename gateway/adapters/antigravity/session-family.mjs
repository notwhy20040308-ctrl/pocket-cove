import { nativeId } from "../shared/desktop.mjs";

export function readAntigravityFamilies(db) {
  const columns = new Set(db.prepare("PRAGMA table_info(conversation_summaries)").all().map(column => column.name));
  const names = ["parent_conversation_id", "nesting_depth", "agent_name", "status", "killed", "last_modified_time"].filter(name => columns.has(name));
  if (!columns.has("conversation_id")) return new Map();
  const children = columns.has("parent_conversation_id") || columns.has("nesting_depth");
  const named = names.length ? "," + names.join(",") : "";
  const hasParents = db.prepare("PRAGMA table_info(conversation_parents)").all().some(column => column.name === "parent_id");
  const links = new Map();
  if (hasParents) {
    for (const { conversation_id: id, parent_id: parent } of db.prepare("SELECT conversation_id,parent_id FROM conversation_parents").iterate()) {
      if (typeof parent !== "string" || !nativeId.test(parent) || id === parent) continue;
      const values = links.get(id) ?? new Set();
      values.add(parent);
      links.set(id, values);
    }
  }
  if (!children && !links.size) return new Map();
  const families = new Map();
  for (const row of db.prepare("SELECT conversation_id" + named + " FROM conversation_summaries").iterate()) {
    const id = row.conversation_id;
    const alternatives = links.get(id);
    const direct = row.parent_conversation_id;
    const parent = typeof direct === "string" && direct !== id && nativeId.test(direct) ? direct
      : alternatives?.size === 1 ? alternatives.values().next().value : undefined;
    const depth = Number.isSafeInteger(row.nesting_depth) && row.nesting_depth > 0 ? row.nesting_depth : undefined;
    if (!parent && !depth && !alternatives?.size) continue;
    const nickname = typeof row.agent_name === "string" ? row.agent_name.trim().slice(0, 96) : "";
    const family = { sessionKind: "subagent", ...(parent ? { parentSessionId: "antigravity:" + parent } : {}),
      subagentMeta: { ...(nickname ? { nickname } : {}), ...(depth ? { depth } : {}) } };
    families.set(id, { family, status: row.status, killed: row.killed === 1, lastActiveAt: row.last_modified_time });
  }
  return families;
}
