import { relationWriter, writeHistory } from "./history-facts.mjs";
import { edgeId, textRelations } from "../contracts/session-topology.mjs";

// Only derived links and ticket membership survive the read. The operation store owns the connection.
export function topologyStore(db, scheduleMaintenance, history, prefixes = () => undefined) {
  db.exec(`CREATE TABLE IF NOT EXISTS session_relation_edges(
    id TEXT NOT NULL, source TEXT NOT NULL, fromSessionId TEXT NOT NULL, toSessionId TEXT NOT NULL,
    kind TEXT NOT NULL, taskRef TEXT, label TEXT, messageRef TEXT, createdAt TEXT NOT NULL, updatedAt TEXT NOT NULL,
    PRIMARY KEY(id,source));
    CREATE INDEX IF NOT EXISTS session_relation_recent ON session_relation_edges(updatedAt);
    CREATE TABLE IF NOT EXISTS session_relation_tasks(taskRef TEXT NOT NULL, sessionId TEXT NOT NULL, updatedAt TEXT NOT NULL,
      PRIMARY KEY(taskRef,sessionId));
    CREATE INDEX IF NOT EXISTS session_task_recent ON session_relation_tasks(updatedAt);
    CREATE TABLE IF NOT EXISTS session_relation_backfill(id INTEGER PRIMARY KEY, since INTEGER NOT NULL)`);
  const edges = db.prepare(`SELECT e.*, o.outcome AS deliveryOutcome FROM session_relation_edges e
    LEFT JOIN operations o ON o.reference=e.messageRef AND o.session_id=e.toSessionId AND e.source='explicit_header'
    WHERE e.updatedAt>=? ORDER BY e.id,e.source`);
  const tasks = db.prepare("SELECT * FROM session_relation_tasks WHERE updatedAt>=? ORDER BY taskRef,sessionId");

  const durable = relationWriter(db);

  function observe(session, { text = "", at, messageRef, relation, taskRef, link }, sink = durable) {
    if (!at || !Number.isFinite(Date.parse(at))) return;
    at = new Date(at).toISOString();
    function add(from, to, kind, source, task, label) {
      if (!from || !to || from === to) return;
      sink.edge(edgeId(from,to,kind,task),source,from,to,kind,task ?? null,label ?? null,messageRef ?? null,at,at);
    }
    const derived = textRelations(typeof text === "string" ? text : "", prefixes());
    if (taskRef) derived.taskRefs.add(taskRef);
    if (relation) {
      add(relation.fromSessionId, session, relation.kind, "explicit_header", relation.taskRef, relation.label);
      if (relation.taskRef) {
        derived.taskRefs.add(relation.taskRef);
        sink.task(relation.taskRef,relation.fromSessionId,at);
      }
    }
    for (const ticket of derived.taskRefs) sink.task(ticket,session,at);
    const task = relation?.taskRef ?? taskRef ?? derived.assignmentTaskRef ?? (derived.taskRefs.size === 1 ? [...derived.taskRefs][0] : undefined);
    for (const target of derived.targets) add(session,target,derived.kind,"message_link",task);
    if (link?.targetSessionId) {
      const incoming = link.direction === "inbound";
      add(incoming ? link.targetSessionId : session,incoming ? session : link.targetSessionId,"subagent","family");
    }
  }

  function indexRows(session, data) {
    for (const row of data?.messages ?? []) {
      if (!["user","assistant"].includes(row.role) || row.status === "streaming") continue;
      observe(session, { text: row.text, at: row.createdAt, messageRef: row.reference ?? row.id, link: row.subagentLink }, history);
    }
    for (const row of data?.activities ?? []) {
      if (row.subagentLink) observe(session, { link: row.subagentLink, at: row.at ?? data.session?.updatedAt, messageRef: row.id }, history);
    }
  }
  function commit(write) {
    db.exec("BEGIN");
    try {
      write();
      db.exec("COMMIT");
    } catch (error) {
      db.exec("ROLLBACK");
      throw error;
    }
    scheduleMaintenance?.();
  }
  function indexBatch(session, pages) {
    const collect = () => { for (const page of pages) indexRows(session, page); };
    if (!history) return commit(collect);
    collect();
    if (history.size) scheduleMaintenance?.();
  }
  function flush() {
    const batch = history?.snapshot();
    if (!batch) return;
    writeHistory(db, durable, batch);
    history.ack(batch);
    scheduleMaintenance?.();
  }
  function indexPage(session, page) {
    if (page?.messages?.length || page?.activities?.length) indexBatch(session, [page]);
  }
  function indexEvents(session, events) {
    const pages = [];
    for (const event of events ?? []) {
      if (event.message || event.activities?.length) {
        pages.push({ messages: event.message ? [event.message] : [], activities: event.activities });
      }
    }
    if (pages.length) indexBatch(session, pages);
  }
  const watermark = db.prepare("SELECT since FROM session_relation_backfill WHERE id=1");
  const save = db.prepare("INSERT OR REPLACE INTO session_relation_backfill VALUES (1,?)");
  const retained = db.prepare(`SELECT session_id,created,reference,coalesce(input_text,prepared_text) AS text,relation,work
    FROM operations WHERE created>=? AND created<? AND session_id IS NOT NULL`);
  function recent(cutoff) {
    flush();
    // Older gateways already retained the accepted input. Index it once per newly requested time range.
    const since = Date.parse(cutoff);
    if (since < (watermark.get()?.since ?? Infinity)) {
      db.exec("BEGIN IMMEDIATE");
      try {
        const previous = watermark.get()?.since ?? Number.MAX_SAFE_INTEGER;
        if (since < previous) {
          for (const row of retained.iterate(since, previous)) observe(row.session_id, {
            at: new Date(row.created).toISOString(), text: row.text, messageRef: row.reference,
            relation: row.relation && JSON.parse(row.relation), taskRef: row.work && JSON.parse(row.work).taskId,
          });
          save.run(since);
        }
        db.exec("COMMIT");
      } catch (error) {
        db.exec("ROLLBACK");
        throw error;
      }
    }
    return { edges: edges.all(cutoff), tasks: tasks.all(cutoff) };
  }
  return { observe, indexPage, indexEvents, recent, flush };
}
