"""Observation retention shared by the offline backup tool and the write path."""

KINDS = "kind IN ('session_observation','observe')"
INTERVAL = 128


def cutoff(db, keep):
    # Merge two descending index ranges. No payload reads or historical sort.
    row = db.execute("""
        SELECT sequence FROM events WHERE kind='observe'
        UNION ALL SELECT sequence FROM events WHERE kind='session_observation'
        ORDER BY sequence DESC LIMIT 1 OFFSET ?
    """, (keep,)).fetchone()
    return row[0] if row else 0


def eligible(db):
    where = f"{KINDS} AND sequence<=?"
    # The dispatcher reads the original event until its history projection lands.
    if db.execute("SELECT 1 FROM sqlite_schema WHERE name='sync_outbox'").fetchone():
        where += """ AND sequence NOT IN (
            SELECT json_extract(payload,'$.sequence') FROM sync_outbox
            WHERE json_extract(payload,'$.projection')='pending'
              AND json_extract(payload,'$.sequence') IS NOT NULL)"""
    return where


def prune(db, through):
    if through:
        where = eligible(db)
        db.execute(f"DELETE FROM receipts WHERE id IN (SELECT id FROM events WHERE {where})", (through,))
        db.execute(f"DELETE FROM events WHERE {where}", (through,))


def configure_retention(db, keep):
    db.execute("""CREATE TABLE IF NOT EXISTS observation_retention(
        id INTEGER PRIMARY KEY CHECK(id=1), keep INTEGER NOT NULL CHECK(keep>=0), next_sequence INTEGER NOT NULL)""")
    db.execute("""INSERT OR REPLACE INTO observation_retention
        SELECT 1, ?, coalesce(max(sequence),0)+? FROM events""", (keep, INTERVAL))


def maintain_retention(db, sequence):
    # A successful backed-up compaction opts this ledger into ongoing retention.
    if not db.execute("SELECT 1 FROM sqlite_schema WHERE name='observation_retention'").fetchone():
        return
    policy = db.execute("SELECT keep FROM observation_retention WHERE id=1 AND next_sequence<=?", (sequence,)).fetchone()
    if policy:
        prune(db, cutoff(db, policy[0]))
        db.execute("UPDATE observation_retention SET next_sequence=? WHERE id=1", (sequence + INTERVAL,))
