import { randomUUID } from "node:crypto";
import { HttpError } from "../shared/common.mjs";
import { validRuntimeOperationId } from "../contracts/operation-key.mjs";
import { archiveEligible } from "./session-group-overview.mjs";

export function groupArchive({ store, coordination, lifecycle, pendingSessions, directory }) {
  const previews = new Map();
  const archiving = new Set();
  return async (groupId, input) => {
    const snapshot = store.snapshot();
    const group = snapshot.groups.find(g => g.groupId === groupId);
    if (!group) throw new HttpError(404, "GROUP_MISSING", "找不到分组");
    for (const [id, preview] of previews) if (preview.expiresAt <= Date.now()) previews.delete(id);
    if (input.confirm !== true) {
      const rows = await directory(snapshot);
      const pending = pendingSessions();
      if (!pending) throw new HttpError(503, "PENDING_UNAVAILABLE", "暂时无法核对待审批会话");
      const candidates = rows.filter(row => snapshot.assignments[row.id] === groupId && archiveEligible(row, group, pending))
        .map(row => ({ sessionId: row.id, title: row.title, updatedAt: row.updatedAt }));
      const preview = { groupId, revision: snapshot.revision, candidates, confirmationId: randomUUID(), expiresAt: Date.now() + 120000 };
      if (previews.size >= 100) previews.delete(previews.keys().next().value);
      previews.set(preview.confirmationId, preview);
      return preview;
    }
    if (!validRuntimeOperationId(input.operationId) || typeof input.confirmationId !== "string")
      throw new HttpError(400, "CONFIRMATION_REQUIRED", "请确认候选清单");
    return lifecycle.run("group-archive:" + groupId, input, async () => {
      const preview = previews.get(input.confirmationId);
      if (!preview || preview.groupId !== groupId || preview.revision !== store.snapshot().revision)
        throw new HttpError(409, "GROUP_PREVIEW_STALE", "分组或确认清单已改变，请重新预览");
      previews.delete(input.confirmationId);
      const archived = [], skipped = [];
      for (const item of preview.candidates) {
        const id = item.sessionId;
        try {
          const peer = coordination.peer(id);
          const [row, status] = await Promise.all([peer.describe({ fresh: true }), peer.status()]);
          const pin = await coordination.readPin(id, true);
          const pending = pendingSessions();
          const current = store.snapshot();
          if (!pending || current.revision !== preview.revision || current.assignments[id] !== groupId ||
              row.updatedAt !== item.updatedAt || !archiveEligible({ ...row, pinned: pin.pinned }, group, pending) ||
              !archiveEligible({ ...row, ...status, pinned: pin.pinned }, group, pending)) {
            skipped.push({ sessionId: id, reason: "changed" });
            continue;
          }
          if (archiving.has(id)) { skipped.push({ sessionId: id, reason: "in_progress" }); continue; }
          archiving.add(id);
          try {
            const result = await peer.archive();
            if (result?.archived === true) archived.push(id);
            else skipped.push({ sessionId: id, reason: "unconfirmed" });
          } finally { archiving.delete(id); }
        } catch (e) { skipped.push({ sessionId: id, reason: e.code ?? "unavailable" }); }
      }
      return { archived, skipped };
    });
  };
}
