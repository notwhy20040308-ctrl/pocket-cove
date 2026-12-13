import { Worker } from "node:worker_threads";

// One pending pass per store. No idle polling and no message queue proportional
// to the number of edits. A write during a pass schedules just one more pass.
export function backgroundCheckpoint(db, path, label, history) {
  function finish(flush) {
    try { flush?.(); } finally { db.close(); }
  }
  if (!path || path === ":memory:") return { schedule() {}, close: finish };
  // The issuing connection keeps its durability setting. Reuse this idle
  // pass for optional projection work before the passive checkpoint.
  db.exec("PRAGMA wal_autocheckpoint=0");
  let worker, timer, running = false, dirty = false, closing = false;
  let active, settled;
  function schedule() {
    dirty = true;
    if (timer || running || closing) return;
    timer = setTimeout(() => {
      timer = undefined;
      if (!worker) {
        try {
          worker = new Worker(new URL("./wal-checkpoint-worker.mjs", import.meta.url), {
            workerData: { path, label },
          });
        } catch (error) {
          console.warn("WAL checkpoint worker unavailable", error.code ?? error.name);
          schedule();
          return;
        }
        worker.on("message", ({ retry, stored }) => {
          if (stored && active) history.ack(active);
          active = undefined;
          settled?.();
          running = false;
          if (dirty || retry) schedule();
        });
        worker.on("error", error => console.warn("WAL checkpoint worker", error.message));
        worker.once("exit", () => {
          active = undefined;
          settled?.();
          worker = undefined;
          running = false;
          if (!closing) schedule();
        });
        worker.unref();
      }
      running = true;
      dirty = false;
      active = history?.snapshot();
      worker.postMessage(active ? { history: active } : "checkpoint");
    }, 3000).unref();
  }
  async function close(flush) {
    closing = true;
    clearTimeout(timer);
    if (active) {
      worker.ref();
      await new Promise(resolve => { settled = resolve; });
    }
    // SQLite still performs its normal last-connection cleanup at shutdown.
    try { finish(flush); } finally {
      if (worker) {
        const exited = new Promise(resolve => worker.once("exit", resolve));
        worker.ref();
        worker.postMessage("close");
        await exited;
      }
    }
  }
  return { schedule, close };
}
