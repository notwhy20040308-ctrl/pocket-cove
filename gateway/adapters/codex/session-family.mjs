import { join } from "node:path";
import { stat } from "node:fs/promises";
import { versionedRead } from "../shared/versioned-read.mjs";
import { DatabaseSync } from "node:sqlite";
import { nativeId, staleRunning } from "../shared/desktop.mjs";
import { logPage } from "../history/log-feed.mjs";

export const familyColumns = ["source", "attached_thread_parent_id", "agent_nickname", "agent_role", "agent_path"];

function latestTurns(file, children) {
  let history;
  try {
    history = new DatabaseSync(file, { readOnly: true });
    // One indexed lookup per direct child of the requested parent.
    const rows = history.prepare(`SELECT c.value AS id,
      (SELECT status FROM thread_turns WHERE thread_id=c.value ORDER BY rollout_ordinal DESC LIMIT 1) AS status
      FROM json_each(?) c`).all(JSON.stringify(children.map(row => row.id)));
    return new Map(rows.map(row => [row.id, row.status]));
  } catch (error) {
    if (error.code !== "ERR_SQLITE_ERROR") throw error;
    return new Map();
  } finally {
    history?.close();
  }
}

export function codexActiveCounter(home, rows, families, data, boundaryRecord, activityAt, caches) {
  const candidates = new Map(), explicit = new Map();
  const readTurns = caches?.readTurns ?? versionedRead(256);
  const readTail = caches?.readTail ?? versionedRead();
  const file = join(home, "thread_history_1.sqlite");
  const stamp = async path => stat(path, { bigint: true })
    .then(info => [info.ino, info.size, info.mtimeNs, info.ctimeNs].join(":"))
    .catch(error => { if (error.code === "ENOENT") return ""; throw error; });
  for (const row of rows) {
    const family = families.get(row.id);
    const parent = family?.parentSessionId;
    if (!parent) continue;
    const status = family.spawnEdgeStatus;
    if (status === "running" || status === "active") explicit.set(parent, (explicit.get(parent) ?? 0) + 1);
    else if (!status || status === "open") {
      if (!candidates.has(parent)) candidates.set(parent, []);
      candidates.get(parent).push(row);
    }
  }
  return async parent => {
    let count = explicit.get(parent) ?? 0;
    const children = candidates.get(parent);
    if (!children) return count;
    const [db, wal] = await Promise.all([stamp(file), stamp(file + "-wal")]);
    const turns = db ? await readTurns(parent, db + "/" + wal, () => latestTurns(file, children)) : new Map();
    for (const row of children) {
      const status = turns.get(row.id);
      const recent = !staleRunning(row.updated_at * 1000);
      if (status === "inProgress" && recent) { count++; continue; }
      if (status && status !== "inProgress" || !status && !recent) continue;
      try {
        const file = await data.rollout(row.rollout_path, false);
        if (!file) continue;
        const reader = data.rolloutReader(file);
        if (status === "inProgress") {
          // A long turn can keep writing after its thread timestamp stops advancing.
          const version = await reader.inspect();
          const last = await readTail(row.id + ":activity", version.stamp + ":" + version.info.ctimeMs, () => activityAt(reader));
          if (Number.isFinite(last) && !staleRunning(last)) count++;
        } else {
          // Legacy homes may expose only a rollout. Read one bounded tail.
          const version = await reader.inspect();
          const running = await readTail(row.id, version.stamp + ":" + version.info.ctimeMs, async () =>
            (await logPage(reader, "codex-family:" + row.id, boundaryRecord, null, 1, 128 * 1024)).messages[0]?.running);
          if (running) count++;
        }
      } catch { /* The child may have been archived since this snapshot. */ }
    }
    return count;
  };
}

// A child's own telemetry and archived trace can be read without listing its parent.
export function codexThreadFamily(db, row, descendant = false) {
  const declared = codexFamily(row);
  if (declared) return declared;
  if (descendant) return { sessionKind: "subagent", subagentMeta: { role: row.agent_role, nickname: row.agent_nickname } };
  try {
    const edge = db.prepare("SELECT parent_thread_id FROM thread_spawn_edges WHERE child_thread_id=? LIMIT 1").get(row.id);
    return codexFamily(row, edge);
  } catch (error) {
    if (!/^no such (table|column): /.test(error.message)) throw error;
  }
}

export function codexFamily(row, edge) {
  let source;
  if (typeof row.source === "string" && row.source.trimStart().startsWith("{")) {
    try { source = JSON.parse(row.source)?.subagent; } catch { /* Legacy or partially restored values. */ }
  }
  const spawn = source?.thread_spawn;
  const validParent = id => typeof id === "string" && id !== row.id && nativeId.test(id);
  const edgeParent = validParent(edge?.parent_thread_id) ? edge.parent_thread_id : undefined;
  const parent = edgeParent ?? [spawn?.parent_thread_id, row.attached_thread_parent_id].find(validParent);
  if (!parent && !source && row.source !== "subagent") return;
  const nickname = row.agent_nickname || spawn?.agent_nickname;
  const role = row.agent_role || spawn?.agent_role;
  const agentPath = row.agent_path || spawn?.agent_path;
  const depth = spawn?.depth;
  return { sessionKind: "subagent", ...(parent ? { parentSessionId: "codex:" + parent } : {}),
    ...(edgeParent && typeof edge.status === "string" ? { spawnEdgeStatus: edge.status } : {}),
    subagentMeta: {
      ...(typeof nickname === "string" && nickname.trim() ? { nickname: nickname.trim().slice(0, 96) } : {}),
      ...(typeof role === "string" && role.trim() ? { role: role.trim().slice(0, 96) } : {}),
      ...(typeof agentPath === "string" && agentPath.trim() ? { agentPath: agentPath.trim().slice(0, 256) } : {}),
      ...(Number.isSafeInteger(depth) && depth > 0 ? { depth } : {}),
    } };
}
