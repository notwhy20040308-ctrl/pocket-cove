import { randomUUID } from "node:crypto";
import { fingerprint, validateAnswer } from "../../contracts/pending-interactions.mjs";
import { approvalMethods, nativeResult, projectRequest } from "./pending-mapping.mjs";

const nativeId = id => typeof id === "string" || Number.isSafeInteger(id);
const tuple = (p, itemId = p.itemId) => JSON.stringify([p.threadId, p.turnId, itemId]);
const retention = 7 * 86400_000;

// One lifetime per connected native stdin/stdout pair. Only that pair can consume its callbacks.
export function pendingOwner({ lane, sessionKey, write, permitted = () => true }) {
  const owner = randomUUID(), rows = new Map(), byRequest = new Map(), patches = new Map();
  let disconnected = false, nextSweep = 0;
  function sweep() {
    const now = Date.now();
    if (now < nextSweep) return;
    nextSweep = now + 3600_000;
    for (const [key,row] of rows) if (row.closed && now - row.finishedAt > retention) {
      rows.delete(key);
      if (byRequest.get(row.id) === row) byRequest.delete(row.id);
    }
  }
  function finish(row, resolved) {
    if (!row || row.closed) return;
    row.closed = true;
    row.finishedAt = Date.now();
    row.desktop = resolved && row.winner === "desktop";
    if (resolved && row.winner === "mobile") {
      row.resultHash = row.sentHash;
      row.confirmedOperationId = row.operationId;
    }
    delete row.params; delete row.view;
  }
  function rowFor(binding) {
    return binding?.owner === owner && rows.get(fingerprint(binding));
  }
  function project(row) {
    const { key, binding } = row;
    if (row.closed) return { key, binding, closed: true, desktop: row.desktop, resultHash: row.resultHash,
      confirmedOperationId: row.confirmedOperationId, resolvedBy: row.desktop ? "desktop" : undefined };
    if (!row.view) return;
    const { choices, ...detail } = row.view;
    return { key, binding, nativeRevision: fingerprint(row.view), item: { platform: "codex", sessionId: sessionKey(binding.threadId),
      turnId: binding.turnId, ...detail, availability: row.winner ? "stale" : "available", canAnswer: !row.winner } };
  }
  function packet(value) {
    sweep();
    const p = value?.params;
    if (typeof value?.method === "string" && nativeId(value.id)) {
      // Reuse is legal across completed requests, including requests this integration does not handle.
      const prior = byRequest.get(value.id);
      if (prior && !prior.closed && prior.method === value.method && prior.binding.threadId === p?.threadId &&
          prior.binding.turnId === p?.turnId && prior.binding.itemId === p?.itemId && prior.binding.approvalId === (p?.approvalId || undefined)) return;
      if (prior) { finish(prior, false); byRequest.delete(value.id); }
    }
    if (!p || typeof p.threadId !== "string" || !permitted(p.threadId)) return;
    const method = value.method;
    if (method === "serverRequest/resolved") {
      const row = byRequest.get(p.requestId);
      if (row?.binding.threadId === p.threadId) finish(row, true);
      return;
    }
    const turnId = p.turnId ?? p.turn?.id;
    if (!turnId) return;
    if (method === "item/fileChange/patchUpdated" || (method === "item/started" && p.item?.type === "fileChange")) {
      const changeKey = tuple(p, p.itemId ?? p.item?.id);
      const changes = p.changes ?? p.item?.changes;
      const preview = Array.isArray(changes) && Buffer.byteLength(JSON.stringify(changes)) <= 42 * 1024 ? changes : undefined;
      patches.set(changeKey, preview);
      for (const row of byRequest.values()) if (!row.closed && row.method === "item/fileChange/requestApproval" &&
          tuple(row.binding) === changeKey) row.view = projectRequest(row.method, row.params, preview);
      return;
    }
    if (method === "turn/completed" || method === "item/completed") {
      for (const row of byRequest.values()) if (row.binding.threadId === p.threadId && row.binding.turnId === turnId &&
          (method === "turn/completed" || row.binding.itemId === p.item?.id)) finish(row, false);
      if (method === "item/completed") patches.delete(tuple(p, p.item?.id));
      else for (const key of patches.keys()) {
        const [thread, turn] = JSON.parse(key);
        if (thread === p.threadId && turn === turnId) patches.delete(key);
      }
      return;
    }
    if (!approvalMethods.has(method) || !nativeId(value.id) || typeof p.itemId !== "string") return;
    if (![p.threadId,p.turnId,p.itemId].every(id => typeof id === "string" && id.length > 0)) return;
    const view = projectRequest(method, p, patches.get(tuple(p)));
    if (!view) return;
    const binding = { lane, owner, callback: randomUUID(), sessionId: sessionKey(p.threadId), threadId: p.threadId, turnId: p.turnId, itemId: p.itemId,
      ...(p.approvalId ? { approvalId: p.approvalId } : {}) };
    const key = fingerprint(binding);
    const row = { key, binding, id: value.id, params: p, view, method };
    rows.set(key,row); byRequest.set(value.id,row);
  }
  return {
    packet,
    desktopReply(packet) {
      if (!packet || !nativeId(packet.id) || (!Object.hasOwn(packet,"result") && !Object.hasOwn(packet,"error"))) return false;
      const row = byRequest.get(packet.id);
      if (!row) return false;
      if (row.winner) return true;
      if (!row.closed) row.winner = Object.hasOwn(packet, "error") ? "desktop-error" : "desktop";
      return false;
    },
    observePending(known = []) {
      const wanted = new Set(known.map(fingerprint));
      const result = [];
      sweep();
      for (const [key,row] of rows) {
        if (!row.closed || wanted.has(key)) {
          const view = project(row);
          if (view) result.push(view);
        }
      }
      return { rows: result, owner, availability: disconnected ? "unavailable" : "available" };
    },
    readPending(binding) { const row = rowFor(binding); return row && project(row); },
    answer(binding, revision, answer, operationId) {
      const row = rowFor(binding);
      if (!row || row.closed || disconnected || !row.view || row.winner || fingerprint(row.view) !== revision) return { changed: true };
      validateAnswer(row.view, answer);
      const result = nativeResult(row.view, answer);
      row.winner = "mobile"; row.operationId = operationId;
      row.sentHash = fingerprint(answer);
      write({ id: row.id, result });
      return { acceptedHash: row.sentHash };
    },
    disconnect() {
      disconnected = true;
      for (const row of rows.values()) finish(row,false);
      patches.clear();
      return [...rows.values()].map(project);
    },
    hasPending: () => [...byRequest.values()].some(row => !row.closed),
  };
}
