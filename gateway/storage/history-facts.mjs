import { transaction } from "./transaction.mjs";

// Keep only the inputs to the two relation upserts, never transcripts, result
// bodies or delivery decisions. Preserve both ends of an edge time range.
export function historyFacts() {
  const tasks = new Map();
  const edges = new Map();

  return {
    task(task, session, at) {
      const key = JSON.stringify([task, session]);
      const old = tasks.get(key);
      if (!old || at > old.at) tasks.set(key, { task, session, at });
    },
    edge(id, source, from, to, kind, task, label, ref, at) {
      const key = id + ":" + source;
      const old = edges.get(key);
      if (!old) {
        edges.set(key, { id, source, from, to, kind, task, label, ref, first: at, last: at });
        return;
      }
      if (at < old.first) edges.set(key, { ...old, first: at });
      if (at > old.last) edges.set(key, { ...old, last: at, ref });
    },
    get size() {
      return tasks.size + edges.size;
    },
    snapshot() {
      if (this.size) return { tasks: new Map(tasks), edges: new Map(edges) };
    },
    ack(batch) {
      // A page or an SSE may supersede a fact while a batch is in flight.
      for (const [key, row] of batch.tasks) if (tasks.get(key) === row) tasks.delete(key);
      for (const [key, row] of batch.edges) if (edges.get(key) === row) edges.delete(key);
    },
  };
}

export function relationWriter(db) {
  // A merged batch may extend only the oldest end. Preserve the original
  // message reference when the newest timestamps are equal.
  const put = db.prepare(`INSERT INTO session_relation_edges VALUES (?,?,?,?,?,?,?,?,?,?)
    ON CONFLICT(id,source) DO UPDATE SET createdAt=min(createdAt,excluded.createdAt),
    label=CASE WHEN excluded.updatedAt>updatedAt THEN coalesce(excluded.label,label) ELSE label END,
    messageRef=CASE WHEN excluded.updatedAt>updatedAt THEN excluded.messageRef ELSE messageRef END,
    updatedAt=max(updatedAt,excluded.updatedAt)
    WHERE excluded.createdAt<createdAt OR excluded.updatedAt>updatedAt`);
  const membership = db.prepare(`INSERT INTO session_relation_tasks VALUES(?,?,?)
    ON CONFLICT(taskRef,sessionId) DO UPDATE SET updatedAt=excluded.updatedAt WHERE excluded.updatedAt>updatedAt`);
  return {
    edge: (...args) => put.run(...args),
    task: (...args) => membership.run(...args),
  };
}

export function writeHistory(db, sink, {tasks, edges}) {
  transaction(db, () => {
    for (const {task, session, at} of tasks.values()) sink.task(task, session, at);
    for (const {id, source, from, to, kind, task, label, ref, first, last} of edges.values())
      sink.edge(id, source, from, to, kind, task, label, ref, first, last);
  });
}
