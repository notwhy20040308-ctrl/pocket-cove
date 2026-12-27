import { createHash } from "node:crypto";
import { mkdirSync } from "node:fs";
import { dirname } from "node:path";
import { DatabaseSync } from "node:sqlite";

function canonicalKey(filePath, platform = process.platform) {
  const normalized = String(filePath ?? "").trim();
  return platform === "win32" ? normalized.replaceAll("/", "\\").toLowerCase() : normalized;
}

export function deriveBoardId(filePath, platform = process.platform) {
  const digest = createHash("sha256").update(canonicalKey(filePath, platform)).digest("hex").slice(0, 16);
  return `brd_${digest}`;
}

function rowToBoard(row) {
  if (!row) return null;
  return {
    boardId: row.id,
    projectId: row.project_id,
    projectName: row.project_name,
    workspace: row.workspace,
    authorizedRoot: row.authorized_root,
    filePath: row.file_path,
    title: row.title,
    pinned: row.pinned === 1,
    sourceSessionId: row.source_session_id,
    feedbackSessionId: row.feedback_session_id,
    bindingGeneration: row.binding_generation,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function openProjectBoards(dbPath, { clock = Date.now, platform = process.platform } = {}) {
  if (dbPath !== ":memory:") {
    mkdirSync(dirname(dbPath), { recursive: true });
  }
  const db = new DatabaseSync(dbPath);
  db.exec(`
    PRAGMA journal_mode = WAL;
    PRAGMA busy_timeout = 1000;
    CREATE TABLE IF NOT EXISTS project_boards (
      id TEXT PRIMARY KEY,
      project_id TEXT NOT NULL DEFAULT '',
      project_name TEXT NOT NULL DEFAULT '',
      workspace TEXT NOT NULL,
      authorized_root TEXT NOT NULL,
      file_path TEXT NOT NULL UNIQUE,
      canonical_file TEXT NOT NULL UNIQUE,
      title TEXT NOT NULL DEFAULT '',
      pinned INTEGER NOT NULL DEFAULT 1,
      source_session_id TEXT NOT NULL DEFAULT '',
      feedback_session_id TEXT NOT NULL DEFAULT '',
      binding_generation INTEGER NOT NULL DEFAULT 1,
      created_at TEXT NOT NULL,
      updated_at TEXT NOT NULL
    );
  `);

  const selectAll = db.prepare(
    "SELECT * FROM project_boards ORDER BY pinned DESC, updated_at DESC, id ASC"
  );
  const selectById = db.prepare("SELECT * FROM project_boards WHERE id = ?");
  const selectByCanonical = db.prepare("SELECT * FROM project_boards WHERE canonical_file = ?");
  const insertRow = db.prepare(`
    INSERT INTO project_boards (
      id, project_id, project_name, workspace, authorized_root, file_path, canonical_file,
      title, pinned, source_session_id, feedback_session_id, binding_generation, created_at, updated_at
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
  `);
  const updateRebind = db.prepare(`
    UPDATE project_boards
    SET project_id = ?, project_name = ?, workspace = ?, authorized_root = ?, file_path = ?,
        title = ?, pinned = ?, source_session_id = ?, binding_generation = binding_generation + 1, updated_at = ?
    WHERE id = ?
  `);
  const updateMeta = db.prepare(`
    UPDATE project_boards
    SET title = ?, pinned = ?, feedback_session_id = ?, updated_at = ?
    WHERE id = ?
  `);
  const deleteById = db.prepare("DELETE FROM project_boards WHERE id = ?");

  let closed = false;

  return {
    list() {
      return selectAll.all().map(rowToBoard);
    },
    get(boardId) {
      if (typeof boardId !== "string" || !/^brd_[a-f0-9]{16}$/.test(boardId)) return null;
      return rowToBoard(selectById.get(boardId));
    },
    findByFile(filePath) {
      const key = canonicalKey(filePath, platform);
      if (!key) return null;
      return rowToBoard(selectByCanonical.get(key));
    },
    upsertFromAuthorized({
      projectId = "",
      projectName = "",
      workspace,
      authorizedRoot,
      filePath,
      title = "",
      pinned = true,
      sourceSessionId = "",
    }) {
      const key = canonicalKey(filePath, platform);
      const nowIso = new Date(clock()).toISOString();
      const existing = selectByCanonical.get(key);
      if (existing) {
        const nextTitle = title.trim() || existing.title;
        const nextProjectId = projectId.trim() || existing.project_id;
        const nextProjectName = projectName.trim() || existing.project_name;
        const nextSource = sourceSessionId.trim() || existing.source_session_id;
        updateRebind.run(
          nextProjectId,
          nextProjectName,
          workspace,
          authorizedRoot,
          filePath,
          nextTitle,
          pinned ? 1 : 0,
          nextSource,
          nowIso,
          existing.id
        );
        return { board: rowToBoard(selectById.get(existing.id)), created: false };
      }
      const id = deriveBoardId(filePath, platform);
      insertRow.run(
        id,
        projectId.trim(),
        projectName.trim(),
        workspace,
        authorizedRoot,
        filePath,
        key,
        title.trim(),
        pinned ? 1 : 0,
        sourceSessionId.trim(),
        "",
        nowIso,
        nowIso
      );
      return { board: rowToBoard(selectById.get(id)), created: true };
    },
    patch(boardId, { title, pinned, feedbackSessionId }) {
      const existing = selectById.get(boardId);
      if (!existing) return null;
      const nextTitle = title !== undefined ? String(title).trim() : existing.title;
      const nextPinned = pinned !== undefined ? (pinned ? 1 : 0) : existing.pinned;
      const nextFeedback = feedbackSessionId !== undefined
        ? String(feedbackSessionId).trim()
        : existing.feedback_session_id;
      const nowIso = new Date(clock()).toISOString();
      updateMeta.run(nextTitle, nextPinned, nextFeedback, nowIso, boardId);
      return rowToBoard(selectById.get(boardId));
    },
    remove(boardId) {
      if (typeof boardId !== "string" || !/^brd_[a-f0-9]{16}$/.test(boardId)) return false;
      return deleteById.run(boardId).changes > 0;
    },
    close() {
      if (!closed) {
        closed = true;
        db.close();
      }
    },
  };
}
