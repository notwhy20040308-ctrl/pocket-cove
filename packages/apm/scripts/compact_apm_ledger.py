"""Back up a schema-201 ledger, prune observation history, and set its retention window."""

import argparse
from contextlib import closing
import json
from pathlib import Path
import sqlite3
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from apm.storage.ledger import APPLICATION_ID, SCHEMA
from apm.storage.observation_retention import configure_retention, cutoff, eligible, prune


def sizes(path):
    files = [path, Path(str(path) + "-wal")]
    return {p.name: p.stat().st_size if p.exists() else 0 for p in files}


def counts(db):
    tables = db.execute("""SELECT name FROM sqlite_schema WHERE type='table'
                           AND name NOT GLOB 'sqlite_*' AND name<>'observation_retention' ORDER BY name""")
    result = {}
    for (name,) in tables:
        quoted = '"' + name.replace('"', '""') + '"'
        result[name] = db.execute(f"SELECT count(*) FROM {quoted}").fetchone()[0]
    return result


def check_integrity(db):
    result = [row[0] for row in db.execute("PRAGMA integrity_check")]
    if result != ["ok"]:
        raise ValueError(f"integrity_check failed: {result}")


def checkpoint(db):
    busy, _, _ = db.execute("PRAGMA wal_checkpoint(TRUNCATE)").fetchone()
    if busy:
        raise RuntimeError("WAL checkpoint is busy; retry maintenance after active readers finish")


def compact(root, keep, backup=None, *, dry_run=False):
    if keep < 0:
        raise ValueError("keep-observations must be nonnegative")
    path = (Path(root) / "a0.sqlite3").resolve(strict=True)
    uri = path.as_uri()
    if not dry_run:
        if backup is None:
            raise ValueError("--backup is required to apply retention")
        backup = Path(backup).resolve()
        if backup in {Path(str(path) + suffix) for suffix in ("", "-wal", "-shm", "-journal")}:
            raise ValueError("backup path is part of the source database")
    with closing(sqlite3.connect(uri + ("?mode=ro" if dry_run else "?mode=rw"), uri=True)) as db:
        db.execute("PRAGMA foreign_keys=ON")
        # Reserve the writer before backing up. A second read connection copies
        # the committed image while this connection holds off concurrent writers.
        db.execute("BEGIN" if dry_run else "BEGIN IMMEDIATE")
        if (db.execute("PRAGMA user_version").fetchone()[0], db.execute("PRAGMA application_id").fetchone()[0]) != (SCHEMA, APPLICATION_ID):
            raise ValueError("expected a schema-201 APM2 ledger")
        before = counts(db)
        through = cutoff(db, keep)
        where = eligible(db)
        removed = db.execute(f"SELECT count(*) FROM events WHERE {where}", (through,)).fetchone()[0]
        receipts = db.execute(f"SELECT count(*) FROM receipts JOIN events USING(id) WHERE {where}", (through,)).fetchone()[0]
        report = dict(dry_run=dry_run, keep_observations=keep, bytes_before=sizes(path), rows_before=before,
                      prune_events=removed, prune_receipts=receipts)
        if dry_run:
            return report

        # Exclusive creation protects both previous backups and the source.
        backup.touch(exist_ok=False)
        with closing(sqlite3.connect(uri + "?mode=ro", uri=True)) as source, closing(sqlite3.connect(backup)) as dest:
            source.backup(dest)
            check_integrity(dest)
        prune(db, through)
        configure_retention(db, keep)
        expected = dict(before)
        expected["events"] -= removed
        expected["receipts"] -= receipts
        after = counts(db)
        if after != expected:
            raise ValueError(f"row counts changed unexpectedly: expected {expected}, found {after}")
        db.commit()
        try:
            checkpoint(db)
            db.execute("VACUUM")
            checkpoint(db)
            check_integrity(db)
        except (sqlite3.Error, RuntimeError, ValueError) as error:
            raise RuntimeError(f"retention committed; backup at {backup}; final maintenance failed: {error}") from error
        return dict(report, backup=str(backup), rows_after=after, bytes_after=sizes(path), integrity_check="ok")


def main():
    parser = argparse.ArgumentParser(description=__doc__, epilog=(
        "Applying also enables periodic pruning on observation writes (128 event sequences). "
        "Observations needed by pending history projections survive until projection completes. "
        "Pruned observation operation IDs lose their replay receipts. Choose a quiet maintenance window for VACUUM."
    ))
    parser.add_argument("--root", type=Path, required=True, help="directory containing a0.sqlite3")
    parser.add_argument("--keep-observations", type=int, default=2000,
                        help="combined recent observe and session_observation events (default 2000)")
    parser.add_argument("--backup", type=Path, help="new SQLite backup file, required when applying")
    parser.add_argument("--dry-run", action="store_true", help="report candidate rows without enabling retention")
    args = parser.parse_args()
    try:
        report = compact(args.root, args.keep_observations, args.backup, dry_run=args.dry_run)
    except (OSError, ValueError, sqlite3.Error, RuntimeError) as error:
        parser.exit(1, f"compaction failed: {error}\n")
    print(json.dumps(report, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
