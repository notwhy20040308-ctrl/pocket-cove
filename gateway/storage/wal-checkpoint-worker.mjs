import { relationWriter, writeHistory } from "./history-facts.mjs";
import { parentPort, workerData } from "node:worker_threads";
import { DatabaseSync } from "node:sqlite";

// Use a separate connection. PASSIVE never waits for a long-lived reader to
// release its snapshot. The remaining frames are picked up on the next pass.
const db = new DatabaseSync(workerData.path);
db.exec("PRAGMA busy_timeout=0; PRAGMA synchronous=FULL; PRAGMA wal_autocheckpoint=0");
const counters = db.prepare("PRAGMA wal_checkpoint(NOOP)");
const checkpoint = db.prepare("PRAGMA wal_checkpoint(PASSIVE)");
let relations;
parentPort.on("message", command => {
  if (command === "close") {
    db.close();
    parentPort.close();
    return;
  }
  // Use the existing idle pass. Never queue behind a foreground writer:
  // leave the batch unacknowledged and retry on the next pass instead.
  let stored = false;
  if (command.history) {
    try {
      relations ??= relationWriter(db);
      writeHistory(db, relations, command.history);
      stored = true;
    } catch (error) {
      if (error.errcode !== 5) console.warn("History projection", error.code ?? error.name);
    }
  }
  const reply = retry => parentPort.postMessage({ stored, retry: retry || Boolean(command.history && !stored) });
  const start = performance.now();
  try {
    // Older SQLite releases treat an unknown mode as PASSIVE. That work
    // also stays here, and a completed pass should not be repeated.
    const state = counters.get();
    if (!state.busy && state.log - state.checkpointed < 1000) {
      reply(false);
      return;
    }
    const { busy, log, checkpointed } = checkpoint.get();
    const ms = Math.round(performance.now() - start);
    if (ms >= 1000) console.warn("WAL checkpoint", workerData.label, { ms, log, checkpointed });
    reply(Boolean(busy) || checkpointed < log);
  } catch (error) {
    console.warn("WAL checkpoint", workerData.label, error.code ?? error.name);
    reply(true);
  }
});
