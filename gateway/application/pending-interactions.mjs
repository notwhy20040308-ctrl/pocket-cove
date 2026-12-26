import { setTimeout as sleep } from "node:timers/promises";
import { fingerprint, operationSignature, operationPattern, validateAnswer } from "../contracts/pending-interactions.mjs";
import { HttpError } from "../shared/common.mjs";

const problem = (error, extra = {}) => ({ ok: false, error, ...extra });
const doc = row => JSON.parse(row.document);
const confirmPollStepsMs = [40, 80, 120, 180, 240, 300, 350, 400];

export function pendingService({
  store, registry, holdWrites,
  pollMs = 1200,
  reconcileTimeoutMs = 45_000,
  confirmWaitMs = 1800,
  reconcilePollMs = 350,
}) {
  const ports = new Map(registry.values().filter(p => p.pendingInteractions).map(p => [p.id, p.pendingInteractions]));
  const coverage = Object.fromEntries([...ports].map(([id, port]) => [id, { scope: port.scope ?? "active_tail", complete: false, availability: "stale" }]));
  const jobs = new Set();
  const shutdown = new AbortController();
  let generation = 0, scanning, reconciling, reconcileTimer, stopping = false;
  function apply(native, row = store.byKey(native.key), operation, beforeSend = false) {
    if (!row && native.closed) return;
    const prev = row && doc(row);
    if (prev && prev.state !== "pending") return prev;
    if (!native.closed) return store.save(row, native.binding, native.key, { ...native.item, state: "pending",
      canAnswer: native.item.canAnswer && !holdWrites });
    const mobile = native.resolvedBy !== "desktop" && Boolean(native.resultHash && (operation?.acceptedHash === native.resultHash ||
      (operation && native.confirmedOperationId === operation.op && native.resultHash === operation.expectedHash)));
    const different = operation?.expectedHash && native.resultHash && operation.expectedHash !== native.resultHash;
    const desktop = native.desktop && (native.resolvedBy === "desktop" || !operation || beforeSend || different);
    const state = native.superseded ? "superseded" : mobile ? "answered" : desktop ? "dismissed_on_desktop" : "expired";
    const result = store.save(row, native.binding, native.key, { state, resolvedBy: mobile ? "mobile" : desktop ? "desktop" : "unknown",
      availability: "available", terminalReason: native.terminalReason ?? (native.superseded ? "native_replaced" : mobile || desktop ? "native_response" : "closed_origin_unknown") });
    if (operation) {
      if (mobile) store.finish(operation.op, 200, { ok: true, interaction: result, replayed: false });
      else store.finish(operation.op, 409, problem("INTERACTION_RESOLVED", { interaction: result }));
    }
    return result;
  }
  function unavailable(row, availability) {
    return store.save(row, JSON.parse(row.binding), row.identity, { availability, canAnswer: false });
  }
  store.prune();
  const cleanup = setInterval(() => {
    try { store.prune(); }
    catch (error) { console.warn("Pending retention unavailable", error.code ?? error.name); }
  }, 3600_000).unref();
  // Stored capabilities belong to the old process until a fresh owner read.
  store.transaction(() => { for (const row of store.open()) unavailable(row, ports.has(doc(row).platform) ? "stale" : "unavailable"); });
  async function refresh() {
    const start = generation;
    await Promise.all([...ports].map(async ([platform, port]) => {
      const known = store.open().filter(row => doc(row).platform === platform);
      let observation;
      try { observation = await port.observePending(known.map(row => JSON.parse(row.binding))); }
      catch { observation = { rows: [], availability: "unavailable" }; }
      if (start !== generation || stopping) return;
      coverage[platform].availability = observation.availability;
      store.transaction(() => {
        const seen = new Set();
        const stamp = Date.now();
        for (const native of observation.rows) {
          const row = store.byKey(native.key);
          let operation = row && store.active(row.id);
          seen.add(native.key);
          if (operation?.stage === "dispatching") continue;
          if (operation && !native.closed) {
            if (!store.expireReconciling?.(row.id, { stamp, timeoutMs: reconcileTimeoutMs, allowAccepted: true })) continue;
            operation = undefined;
          }
          apply(native, row, operation);
        }
        for (const row of known) {
          if (seen.has(row.identity)) continue;
          store.expireReconciling?.(row.id, { stamp, timeoutMs: reconcileTimeoutMs, allowAccepted: false });
          if (!store.active(row.id))
            unavailable(store.get(row.id), observation.availability === "unavailable" ? "unavailable" : "stale");
        }
      });
    }));
  }
  function stopReconcileLoop() {
    if (reconcileTimer) {
      clearInterval(reconcileTimer);
      reconcileTimer = undefined;
    }
  }
  async function reconcileActive() {
    if (stopping) return;
    const rows = store.reconciling?.() ?? [];
    if (!rows.length) {
      stopReconcileLoop();
      return;
    }
    await Promise.all(rows.map(async row => {
      const platform = doc(row).platform;
      const port = ports.get(platform);
      if (!port || stopping) return;
      const binding = JSON.parse(row.binding);
      const native = await port.readPending(binding, { checkClosedOnly: true }).catch(() => undefined);
      if (stopping || !native?.closed) return;
      store.transaction(() => {
        const currentRow = store.get(row.id);
        const operation = currentRow && store.active(row.id);
        if (!currentRow || !operation || operation.stage !== "reconciling") return;
        apply(native, currentRow, operation);
      });
    }));
    if (!stopping && !(store.reconciling?.().length)) stopReconcileLoop();
  }
  function scheduleReconcile() {
    if (stopping || reconcileTimer || !ports.size || !store.reconciling?.().length) return;
    const interval = Math.max(40, Math.min(pollMs, reconcilePollMs));
    reconcileTimer = setInterval(() => {
      if (!reconciling && !stopping) {
        reconciling = reconcileActive().catch(() => {}).finally(() => { reconciling = undefined; });
      }
    }, interval).unref();
  }
  function poll() {
    if (!scanning && !stopping) scanning = refresh().finally(() => { scanning = undefined; });
    return scanning;
  }
  const timer = ports.size ? setInterval(() => poll()?.catch(() => {}), pollMs).unref() : undefined;
  scheduleReconcile();
  // Existing hub directories may contain offline owners. Return a partial first snapshot within the mobile request deadline.
  let firstPageTimer;
  const initialRead = Promise.race([poll().catch(() => {}), new Promise(resolve => {
    firstPageTimer = setTimeout(resolve, 2200);
  })]).finally(() => clearTimeout(firstPageTimer));

  function find(id) {
    const row = store.get(id);
    if (!row && store.gone(id)) throw new HttpError(410, "INTERACTION_GONE", "待办已过保存期限");
    if (!row) throw new HttpError(404, "INTERACTION_NOT_FOUND", "找不到这条待办");
    return row;
  }
  async function waitForClosed(port, binding) {
    let latest = await port.readPending(binding, { checkClosedOnly: true }).catch(() => undefined);
    if (latest?.closed || confirmWaitMs <= 0 || stopping) return latest;
    const deadline = Date.now() + confirmWaitMs;
    for (let i = 0; !stopping; i++) {
      const remaining = deadline - Date.now();
      if (remaining <= 0) break;
      const waitMs = Math.min(confirmPollStepsMs[Math.min(i, confirmPollStepsMs.length - 1)], remaining);
      try { await sleep(waitMs, undefined, { ref: false, signal: shutdown.signal }); }
      catch { break; }
      if (stopping) break;
      const next = await port.readPending(binding, { checkClosedOnly: true }).catch(() => undefined);
      if (next) latest = next;
      if (latest?.closed) break;
    }
    return latest;
  }
  async function dispatch(port, row, operationId, answer) {
    const binding = JSON.parse(row.binding);
    const current = await port.readPending(binding).catch(() => undefined);
    if (!current) {
      store.transaction(() => {
        unavailable(row, "stale");
        store.finish(operationId, 503, problem("INTERACTION_UNAVAILABLE"));
      });
      return;
    }
    if (current.closed) {
      store.transaction(() => apply(current, row, store.op(operationId), true));
      return;
    }
    const fresh = store.transaction(() => apply(current, row));
    if (fresh.revision !== doc(row).revision) {
      store.finish(operationId, 409, problem("INTERACTION_CHANGED", { interaction: fresh }));
      return;
    }

    if (port.expectedHash) store.expect(operationId, port.expectedHash(current, answer));
    let failure, acceptedHash;
    try { acceptedHash = await port.answerPending(current, answer, operationId); }
    catch (error) { failure = error.code; }
    const rejected = failure === "UPSTREAM_REJECTED", changed = failure === "PENDING_NATIVE_CHANGED";
    if (acceptedHash) store.acknowledge(operationId, acceptedHash);
    const latest = acceptedHash && !failure
      ? await waitForClosed(port, binding)
      : await port.readPending(binding).catch(() => undefined);
    let enteredReconcile = false;
    store.transaction(() => {
      if (latest?.closed) apply(latest, row, store.op(operationId), rejected || changed);
      else if (changed) {
        const interaction = latest ? apply(latest, row) : unavailable(row, "stale");
        store.finish(operationId, 409, problem("INTERACTION_CHANGED", { interaction }));
      }
      else if (failure === "PENDING_OWNER_UNAVAILABLE") {
        unavailable(row, "unavailable");
        store.finish(operationId, 503, problem("INTERACTION_UNAVAILABLE"));
      }
      else if (rejected) store.finish(operationId, 422, problem("NATIVE_REJECTED"));
      else {
        store.reconcile(operationId);
        unavailable(row, "stale");
        enteredReconcile = true;
      }
    });
    if (enteredReconcile) scheduleReconcile();
  }
  async function answer(id, input) {
    const { operationId, expectedRevision, answer } = input ?? {};
    if (typeof operationId !== "string" || !operationPattern.test(operationId) ||
        !Number.isSafeInteger(expectedRevision) || expectedRevision < 1 || !answer || typeof answer !== "object")
      throw new HttpError(400, "INVALID_OPERATION", "请提交 operationId、expectedRevision 和 answer");
    const signature = operationSignature(id, expectedRevision, answer);
    const old = store.op(operationId);
    if (old) {
      if (old.signature !== signature) throw new HttpError(409, "OPERATION_CONFLICT", "操作编号已用于其他内容");
      return store.receipt(old);
    }
    const row = find(id), item = doc(row);
    const port = ports.get(item.platform);
    const reject = (status, code, extra) => store.reject(operationId, id, signature, status, problem(code, extra));
    if (item.state !== "pending") return reject(409, "INTERACTION_RESOLVED", { interaction: item });
    if (item.revision !== expectedRevision) return reject(409, "INTERACTION_CHANGED", { interaction: item });
    store.expireReconciling?.(id, { timeoutMs: reconcileTimeoutMs, allowAccepted: false });
    if (store.active(id)) return reject(409, "INTERACTION_IN_FLIGHT");
    if (holdWrites || !port || !item.canAnswer) return reject(503, "INTERACTION_UNAVAILABLE");
    try { validateAnswer(item, answer); }
    catch (error) {
      if (!(error instanceof HttpError)) throw error;
      return reject(error.status, error.code, { message: error.message });
    }
    store.reserve(operationId, id, signature);
    generation++;
    const task = dispatch(port, row, operationId, answer).finally(() => { generation++; });
    jobs.add(task);
    task.finally(() => jobs.delete(task)).catch(() => {});
    let deadline;
    try { await Promise.race([task, new Promise(resolve => { deadline = setTimeout(resolve, 7500); })]); }
    finally { clearTimeout(deadline); }
    return store.receipt(store.op(operationId));
  }
  function dismiss(id, input) {
    const { operationId, expectedRevision, mode } = input ?? {};
    if (typeof operationId !== "string" || !operationPattern.test(operationId) ||
        !Number.isSafeInteger(expectedRevision) || expectedRevision < 1 || !["skip", "delete"].includes(mode))
      throw new HttpError(400, "INVALID_OPERATION", "请提交操作号、待办版本和清理方式");
    const signature = fingerprint(["dismiss", id, expectedRevision, mode]);
    const old = store.op(operationId);
    if (old) {
      if (old.signature !== signature) throw new HttpError(409, "OPERATION_CONFLICT", "操作编号已用于其他内容");
      return store.receipt(old);
    }
    const row = store.get(id);
    if (!row) {
      const gone = store.gone(id);
      return store.reject(operationId, id, signature, gone ? 410 : 404, problem(gone ? "INTERACTION_GONE" : "INTERACTION_NOT_FOUND"));
    }
    const item = doc(row);
    const reject = (code, extra) => store.reject(operationId, id, signature, 409, problem(code, extra));
    if (item.revision !== expectedRevision) return reject("INTERACTION_CHANGED", { interaction: item });
    store.expireReconciling?.(id, { timeoutMs: reconcileTimeoutMs, allowAccepted: false });
    if (store.active(id)) return reject("INTERACTION_IN_FLIGHT");
    if (mode === "skip" && item.state !== "pending") return reject("INTERACTION_RESOLVED", { interaction: item });
    if (item.kind !== "question" && (item.state === "pending" || mode !== "delete"))
      return reject("DISMISS_NOT_ALLOWED");
    const result = store.transaction(() => {
      store.reserve(operationId, id, signature);
      const interaction = mode === "delete" ? store.erase(row) : store.save(row, JSON.parse(row.binding), row.identity,
        { state: "skipped", resolvedBy: "mobile", terminalReason: "user_skipped" });
      return store.finish(operationId, 200, { ok: true, interaction, replayed: false });
    });
    generation++;
    return result;
  }
  return { store, coverage, initialRead, answer, dismiss, detail: id => doc(find(id)),
    async close() {
      stopping = true; shutdown.abort(); clearInterval(timer); clearInterval(cleanup); stopReconcileLoop();
      await Promise.allSettled([scanning, reconciling, ...jobs]);
      store.close();
    } };
}
