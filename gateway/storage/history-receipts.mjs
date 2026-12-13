import { transaction } from "./transaction.mjs";

// A page proves the native input exists, even if the ledger has another
// writer. Queue only evidence, never the input or an instruction to resend.
export function historyReceipts({ db, byReference, clock, busy, nonblocking, heal, wake, inFlight, schedule }) {
  const deferred = new Map();
  const mark = db.prepare(`UPDATE operations SET history_visible_at=?1
    WHERE session_id=?2 AND history_visible_at IS NULL
      AND (key=?3 OR coalesced_batch_id=?4)`);

  function canHeal(row) {
    const interrupted = row.phase === "dispatching" && row.receipt == null;
    return (row.outcome === "uncertain" || interrupted) && row.next_check == null &&
      row.late_check == null && !inFlight(row);
  }

  function persist(observations) {
    transaction(db, () => {
      for (const { session, reference, key, at } of observations.values()) {
        const row = byReference.get(reference);
        if (row?.session_id !== session || row.key !== key || row.submitted_at == null) continue;
        if (row.history_visible_at == null) mark.run(at, session, key, row.coalesced_batch_id);
        if (canHeal(row) && heal.run(session, key, row.coalesced_batch_id, at).changes) wake(row, at);
      }
    });
    schedule();
  }

  function tryPersist(observations) {
    if (!observations.size) return;
    try {
      nonblocking(db, () => persist(observations));
      for (const ref of observations.keys()) deferred.delete(ref);
    } catch (error) {
      if (!busy(error)) throw error;
      for (const [ref, fact] of observations) deferred.set(ref, fact);
    }
  }

  function confirm(session, messages) {
    const references = [], batches = [], operationIds = new Map(), updates = new Map();
    for (const message of messages) {
      if (message.role !== "user" || !message.reference) continue;
      const row = byReference.get(message.reference);
      if (row?.session_id !== session || row.submitted_at == null) continue;
      const { reference, coalesced_batch_id: batch, key } = row;
      references.push(reference);
      if (batch) batches.push(batch);
      else if (row.operation_id) operationIds.set(reference, row.operation_id);
      if (row.history_visible_at == null || canHeal(row))
        updates.set(reference, deferred.get(reference) ?? { session, reference, batch, key, at:clock() });
    }
    tryPersist(updates);
    return { references, batches, operationIds };
  }

  function visible(session, page, startedAt) {
    if (!deferred.size) return page;
    const references = [...(page?.references ?? [])], batches = [...(page?.batches ?? [])];
    for (const fact of deferred.values()) {
      if (fact.session !== session || startedAt != null && fact.at >= startedAt) continue;
      references.push(fact.reference);
      if (fact.batch) batches.push(fact.batch);
    }
    return { references, batches };
  }

  return {
    confirm, visible, get pending() { return deferred.size > 0; },
    retry: () => tryPersist(deferred),
    close() { if (deferred.size) persist(deferred); },
  };
}
