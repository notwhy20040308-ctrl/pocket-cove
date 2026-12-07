import json
from contextlib import closing
from pathlib import Path
import sqlite3
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

from apm.storage.backlog_store import create_batch, create_idea, create_issue
from apm.storage.ledger import Runtime
from apm.storage.ledger_indexes import LATEST_ACTIVITY
from apm.storage.observation_retention import INTERVAL
from apm.storage.swarm_store import install_swarm, load_swarm_projection_inputs
from apm.storage.sync_store import install
from scripts.compact_apm_ledger import compact


class LedgerPerformanceTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.rt = Runtime(self.root, initialize=True)
        self.addCleanup(self.rt.close)
        self.db = self.rt.db

    def event(self, key, kind, result, request=None):
        self.db.execute("INSERT INTO events(id,kind,payload,created_at) VALUES(?,?,?,'now')",
                        (key, kind, json.dumps(dict(result=result, request=request or {}))))
        self.db.execute("INSERT INTO receipts VALUES(?, 'hash', ?)", (key, json.dumps(result)))

    def plan(self, sql, params=()):
        return "\n".join(r[3] for r in self.db.execute("EXPLAIN QUERY PLAN " + sql, params))

    def test_indexes_on_install_and_existing_ledger_reopen(self):
        install(self.rt)
        install_swarm(self.rt)
        plans = {
            "idx_cursors_kind_status": """SELECT payload FROM sync_cursors WHERE json_extract(payload,'$.kind')='native_tool'
                AND json_extract(payload,'$.status')='pending' AND rowid>1 ORDER BY rowid LIMIT 10""",
            "idx_outbox_status_kind": """SELECT payload FROM sync_outbox WHERE json_extract(payload,'$.kind')='unblocked'
                AND json_extract(payload,'$.status')='pending'""",
            "idx_swarm_missions_updated": "SELECT * FROM swarm_missions ORDER BY updated_at DESC",
        }
        for index, sql in plans.items():
            self.assertIn(index, self.plan(sql))
            self.db.execute(f"DROP INDEX {index}")
        self.db.execute("DROP INDEX idx_events_kind_seq")
        with closing(Runtime(self.root)) as reopened:
            self.assertEqual(reopened.db.execute("PRAGMA user_version").fetchone()[0], 201)
        for index, sql in plans.items():
            self.assertIn(index, self.plan(sql))
        statements = []
        self.db.set_trace_callback(statements.append)
        self.rt.registered_projects()
        self.rt.work_relations()
        load_swarm_projection_inputs(self.db)
        self.db.set_trace_callback(None)
        queries = [s for s in statements if "FROM events " in s]
        self.assertEqual(len(queries), 3)
        for query in queries:
            self.assertIn("SEARCH events USING INDEX idx_events_kind_seq", self.plan(query))

    def test_latest_activity_resolves_direct_then_run_and_excludes_session(self):
        for task, project in (("a", "One"), ("b", "Two"), ("c", "One")):
            self.rt.put("changes", dict(id=task, project=project, state="ready", title=task))
        self.rt.put("runs", dict(id="r", change_id="a"))
        self.rt.put("runs", dict(id="old", change_id="a"))
        self.event("1", "observe", {"run_id": "old"})
        self.event("2", "observe", {}, {"run_id": "r"})
        self.event("3", "progress", {"change": {"id": "b"}, "run_id": "r"}, {"change_id": "a"})
        self.event("4", "observe", {"scope": "session", "run_id": "r"})
        self.event("5", "session_observation", {}, {"change_id": "a"})
        for project, expected in [(None, {"a": 2, "b": 3, "c": None}), ("One", {"a": 2, "c": None})]:
            actual = self.rt.snapshot(project)
            self.assertEqual({c["id"]: c.get("last_action", {}).get("sequence") for c in actual["changes"]}, expected)
            self.assertEqual(actual["event_count"], 5)
        plan = self.plan(LATEST_ACTIVITY, ("[]", "[]"))
        self.assertNotIn("SCAN events", plan)
        self.assertIn("SEARCH events USING INDEX idx_events_task_seq", plan)
        self.assertIn("SEARCH events USING INDEX idx_events_run_seq", plan)
        self.assertIn("SEARCH e USING INTEGER PRIMARY KEY", plan)

    def test_pending_projection_keeps_its_source_event_until_applied(self):
        install(self.rt)
        self.event("old", "observe", {"run_id": "r"})
        sequence = self.db.execute("SELECT sequence FROM events WHERE id='old'").fetchone()[0]
        self.rt.put("sync_outbox", dict(id="delivery", projection="pending", sequence=sequence))
        self.event("new", "session_observation", {})
        self.db.commit()
        report = compact(self.root, 1, self.root / "first.db")
        self.assertEqual(report["prune_events"], 0)
        self.assertIsNotNone(self.db.execute("SELECT 1 FROM receipts WHERE id='old'").fetchone())
        self.rt.put("sync_outbox", dict(id="delivery", projection="applied", sequence=sequence))
        self.db.commit()
        report = compact(self.root, 1, self.root / "second.db")
        self.assertEqual((report["prune_events"], report["prune_receipts"]), (1, 1))
        self.assertEqual(self.rt.get("sync_outbox", "delivery")["sequence"], sequence)

    def test_cli_backup_and_compaction_preserve_business_rows(self):
        self.rt.put("changes", {"id": "a", "project": "One"})
        self.db.commit()
        install(self.rt)
        create_issue(self.rt, dict(project="One", title="issue"))
        create_idea(self.rt, dict(project="One", title="idea"))
        create_batch(self.rt, dict(project="One", title="batch"))
        self.rt.put("runs", dict(id="r", change_id="a"))
        self.db.execute("INSERT INTO bindings VALUES('provider','instance','session','workspace','r')")
        kinds = ("register_project", "create", "start", "submit", "complete", "record_release", "handoff",
                 "unresolved_observation", "correlate_observation")
        for i in range(80):
            self.event(str(i), "observe" if i % 3 else "session_observation", {"padding": "x"*8192})
            if i < len(kinds):
                self.event(kinds[i], kinds[i], {"business": i})
        self.db.execute("INSERT INTO receipts VALUES('standalone','hash','{}')")
        self.db.execute("DELETE FROM receipts WHERE id='45'")
        self.rt.put("sync_cursors", dict(id="native", sequence=17))
        self.db.commit()
        self.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        backup = self.root / "backup.sqlite3"
        args = [sys.executable, "-B", "-X", "utf8", str(Path(__file__).resolve().parents[1]/"scripts/compact_apm_ledger.py"),
                "--root", str(self.root), "--keep-observations", "2", "--backup", str(backup)]
        dry = json.loads(subprocess.check_output([*args, "--dry-run"]))
        self.assertFalse(backup.exists())
        self.assertEqual((dry["prune_events"], dry["prune_receipts"]), (78, 77))
        report = json.loads(subprocess.check_output(args))
        self.assertEqual(report["integrity_check"], "ok")
        self.assertLess(sum(report["bytes_after"].values()), sum(report["bytes_before"].values()) / 2)
        self.assertEqual(report["rows_after"]["changes"], 1)
        self.assertEqual(self.rt.get("sync_cursors", "native")["sequence"], 17)
        with closing(sqlite3.connect(backup)) as original:
            self.assertEqual(original.execute("SELECT count(*) FROM events").fetchone()[0], 80 + len(kinds))
            removed = {str(i) for i in range(78)}
            for table in ("events", "receipts", "changes", "runs", "bindings", "sync_cursors", "issues", "ideas", "batches"):
                query = f"SELECT * FROM {table} ORDER BY rowid"
                expected = list(original.execute(query))
                if table in {"events", "receipts"}:
                    key = 1 if table == "events" else 0
                    expected = [row for row in expected if row[key] not in removed]
                self.assertEqual([tuple(row) for row in self.db.execute(query)], expected)
        with self.assertRaises(FileExistsError):
            compact(self.root, 0, backup)
        self.assertEqual(self.db.execute("SELECT keep FROM observation_retention").fetchone()[0], 2)
        for i in range(INTERVAL):
            self.rt.apply(dict(action="session_observation", operation_id=f"new-{i}", observation={}))
        self.assertEqual(self.db.execute("SELECT count(*) FROM events").fetchone()[0], len(kinds) + 2)
        self.assertEqual(self.db.execute("SELECT count(*) FROM receipts").fetchone()[0], len(kinds) + 3)
