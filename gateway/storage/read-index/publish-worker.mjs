import { DatabaseSync } from "node:sqlite";
import { parentPort, workerData } from "node:worker_threads";
import { createPublisher, interrupted } from "./publish.mjs";

const { path, priority } = workerData;
const db = new DatabaseSync(path);
db.exec("PRAGMA busy_timeout=1000; PRAGMA synchronous=NORMAL; PRAGMA wal_autocheckpoint=0");
db.exec("CREATE TEMP TABLE pending (ordinal INTEGER PRIMARY KEY, edit TEXT NOT NULL)");
const stage = db.prepare("INSERT INTO pending(edit) VALUES (?)");
const pending = db.prepare("SELECT edit FROM pending ORDER BY ordinal");
const publish = createPublisher(db);

parentPort.on("message", message => {
  if (message === null) {
    db.close();
    parentPort.close();
    return;
  }
  // Finish receiving edits before locking the main database. markStale can
  // acquire that lock synchronously without waiting on another JS message.
  if (!db.isTransaction) db.exec("BEGIN");
  const batch = message.batch ?? message;
  for (const edit of batch) stage.run(edit);
  if (!message.job) {
    parentPort.postMessage(null);
    return;
  }
  db.exec("COMMIT");
  let result;
  do {
    Atomics.wait(priority, 0, 1);
    if (Atomics.load(priority, 1)) { result = false; break; }
    result = publish(message.job, pending.iterate(), priority);
  } while (result === interrupted);
  db.exec("DELETE FROM pending");
  parentPort.postMessage(result);
});
