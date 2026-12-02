import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { approvalPolicies, sandboxes } from "../../contracts/session-permissions.mjs";
import { HttpError } from "../../shared/common.mjs";
import { logRecentRecords, statLog } from "../history/log-feed.mjs";
import { permissionMode, permissionValues } from "./permission-values.mjs";

const lastContextBytes = 8 * 1024 * 1024;
const contextMarker = Buffer.from('"turn_context"');
const options = { sandbox: sandboxes, approvalPolicy: approvalPolicies };
const upgraded = () => new HttpError(409, "PERMISSIONS_OWNER_UPGRADE_REQUIRED", "原 Codex 桌面桥需要更新才能切换会话权限");

export function codexPermissionRecord(record) {
  if (record?.type !== "turn_context" || !record.payload) return;
  const { sandbox_policy, approval_policy, turn_id } = record.payload;
  const values = permissionValues(sandbox_policy, approval_policy);
  return { ...values, permissionMode: permissionMode(values.sandbox, values.approvalPolicy),
    turnId: turn_id ?? null, observedAt: record.timestamp ?? record.at ?? null };
}

export function codexPermissions(config, get, desktop) {
  let storage;
  const contexts = new Map();

  function db() {
    if (!storage) {
      storage = new DatabaseSync(join(config.stateDir, "codex-permission-creations.sqlite"));
      storage.exec("PRAGMA journal_mode=WAL; PRAGMA busy_timeout=500");
      storage.exec(`CREATE TABLE IF NOT EXISTS creations
        (id TEXT PRIMARY KEY, sandbox TEXT NOT NULL, approval TEXT NOT NULL)`);
    }
    return storage;
  }

  function created(id, result) {
    const { sandbox, approvalPolicy } = permissionValues(result?.sandbox, result?.approvalPolicy);
    if (!sandbox || !approvalPolicy) return;
    db().prepare("INSERT OR IGNORE INTO creations VALUES(?,?,?)").run(id, sandbox, approvalPolicy);
  }

  async function history(row) {
    if (!row.file) return {};
    const stat = await statLog(row.file);
    const key = [stat.ino, stat.size, stat.mtimeMs].join(":");
    if (contexts.get(row.id)?.key === key) return contexts.get(row.id).value;
    const value = logRecentRecords(row.file, row.scope, codexPermissionRecord, () => true,
      { budget: lastContextBytes, accept: line => line.includes(contextMarker) })
      .then(snapshot => ({ lastTurn: snapshot.records.at(-1) ?? null, reachedStart: stat.size <= lastContextBytes }));
    if (contexts.size >= 96) contexts.delete(contexts.keys().next().value);
    contexts.set(row.id, { key, value });
    return value;
  }

  function view(row, live, recorded) {
    const lastTurn = recorded.lastTurn ?? null;
    const creation = recorded.reachedStart && !lastTurn && db().prepare("SELECT sandbox,approval AS approvalPolicy FROM creations WHERE id=?").get(row.id);
    const current = live?.permission ?? lastTurn ?? creation;
    const source = live?.permission ? "owner" : lastTurn ? "rollout" : creation ? "creation" : "unknown";
    const effective = source === "owner" ? "next_turn" : lastTurn ? "last_turn" : creation ? "at_creation" : "unknown";
    const { sandbox = null, approvalPolicy = null, revision = null, namedProfile = null } = current || {};
    const reason = row.archived ? "SESSION_ARCHIVED" : config.holdSessionWrites ? "SESSION_WRITES_HELD" :
      live?.permission ? null : live?.reason ?? "PERMISSIONS_OWNER_UNAVAILABLE";
    return { scope: "session", sandbox, approvalPolicy, permissionMode: permissionMode(sandbox, approvalPolicy),
      options, effective, revision, writable: reason === null, source, reason, namedProfile, lastTurn };
  }

  async function read(id) {
    const row = await get(id);
    const [live, recorded] = await Promise.all([
      row.archived ? undefined : desktop?.permissions.read(id),
      history(row).catch(() => ({})),
    ]);
    return view(row, live, recorded);
  }

  async function write(id, patch) {
    const row = await get(id);
    if (row.archived) throw new HttpError(409, "SESSION_ARCHIVED", "会话已归档");
    if (!desktop) throw new HttpError(409, "PERMISSIONS_OWNER_UNAVAILABLE", "需要接入此会话的 Codex 桌面所有者");
    const updated = await desktop.permissions.write(id, patch);
    if (updated?.reason === "PERMISSIONS_OWNER_UPGRADE_REQUIRED") throw upgraded();
    return view(row, updated, await history(row).catch(() => ({})));
  }

  return { created, read, write, close: () => storage?.close() };
}
