"""Lookup keys shared by schema-201 databases and their activity queries."""

TASK = """coalesce(json_extract(payload,'$.result.change.id'),json_extract(payload,'$.request.change_id'),
                  json_extract(payload,'$.request.change.id'),json_extract(payload,'$.result.run.change_id'))"""
RUN = "coalesce(json_extract(payload,'$.result.run_id'),json_extract(payload,'$.request.run_id'))"
ACTIVITY = "kind<>'session_observation' AND coalesce(json_extract(payload,'$.result.scope'),'task')<>'session'"

# Each probe returns at most one sequence per change or run. An explicit task
# in an old event takes precedence over the change currently owning its run.
LATEST_ACTIVITY = f"""
WITH candidates(task_id, sequence) AS (
    SELECT value, (SELECT sequence FROM events WHERE {ACTIVITY} AND {TASK}=value
                   ORDER BY sequence DESC LIMIT 1) FROM json_each(?)
    UNION ALL
    SELECT json_extract(value,'$.change_id'),
           (SELECT sequence FROM events WHERE {ACTIVITY} AND {TASK} IS NULL
            AND {RUN}=json_extract(value,'$.id') ORDER BY sequence DESC LIMIT 1)
    FROM json_each(?)
), latest AS (
    SELECT task_id, max(sequence) AS sequence FROM candidates GROUP BY task_id
)
SELECT task_id, e.sequence, e.kind, e.created_at, e.payload
FROM latest JOIN events e ON e.sequence=latest.sequence
"""

INDEXES = {
    "events": {
        "idx_events_kind_seq": "(kind, sequence)",
        "idx_events_task_seq": f"({TASK}, sequence) WHERE {ACTIVITY}",
        "idx_events_run_seq": f"({RUN}, sequence) WHERE {ACTIVITY} AND {TASK} IS NULL",
    },
    "sync_outbox": {
        "idx_outbox_status_kind": "(json_extract(payload,'$.status'), json_extract(payload,'$.kind'))",
        "idx_outbox_pending_sequence": "(json_extract(payload,'$.sequence')) WHERE json_extract(payload,'$.projection')='pending'",
        "idx_outbox_recipient": "(json_extract(payload,'$.recipient'))",
        "idx_outbox_superseded": "(json_extract(payload,'$.superseded_by')) WHERE json_extract(payload,'$.superseded_by') IS NOT NULL",
    },
    "sync_cursors": {
        "idx_cursors_kind_status": "(json_extract(payload,'$.kind'), json_extract(payload,'$.status'))",
    },
    **{table: {f"idx_{table}_updated": "(updated_at DESC)"} for table in (
        "swarm_leases", "swarm_watchdog", "swarm_missions", "swarm_observed_subagents",
    )},
}


def ensure_indexes(db):
    # The common open path is read-only even while another connection writes.
    objects = {r[0] for r in db.execute("SELECT name FROM sqlite_schema WHERE type IN ('table','index')")}
    for table, indexes in INDEXES.items():
        if table in objects:
            for name, keys in indexes.items():
                if name not in objects:
                    db.execute(f"CREATE INDEX IF NOT EXISTS {name} ON {table}{keys}")
