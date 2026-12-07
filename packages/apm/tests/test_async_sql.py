import asyncio
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Barrier, Event
import unittest
from unittest.mock import Mock, patch

from httpx import ASGITransport, AsyncClient

from apm.api.config import load_config, project_scopes
from apm.api.service import create_app
from apm.executors.watchdog import SwarmWatchdog
from apm.storage.backlog_store import (
    create_batch, create_idea, create_issue, create_issue_with_receipt, get_issues, list_batches, list_ideas, list_issues,
)
from apm.storage.ledger import Runtime


class QueryTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.rt = Runtime(self.root, initialize=True)
        self.addCleanup(self.rt.close)

    def test_indexed_filters_preserve_unicode_and_decode_only_matches(self):
        db = self.rt.db
        self.assertEqual(db.execute("PRAGMA busy_timeout").fetchone()[0], 5000)
        self.assertEqual(db.execute("PRAGMA journal_mode").fetchone()[0], "wal")
        source = {"project": "Straße", "title": "target"}
        a, b = (create_issue(self.rt, source)["id"] for _ in range(2))
        batch = create_batch(self.rt, {**source, "issue_ids": [b, a]})["batch"]
        idea = create_idea(self.rt, source)
        for table, create in (("issues", create_issue), ("ideas", create_idea), ("batches", create_batch)):
            create(self.rt, {"project": "Other", "title": "unrelated"})
            db.execute(f"UPDATE {table} SET payload='unreadable' WHERE project='Other'")
            db.commit()

        statements = []
        db.set_trace_callback(statements.append)
        issues = list_issues(db, project="STRASSE", status="in_batch", batch_id=batch["id"])
        self.assertEqual([row["id"] for row in issues], [a, b])
        self.assertEqual(list_ideas(db, project="STRASSE", status="inbox"), [idea])
        self.assertEqual(list_batches(db, project="STRASSE", status="developing"), [batch])
        for table in ("issues", "ideas", "batches"):
            sql = next(q for q in statements if q.startswith(f"SELECT payload FROM {table}"))
            self.assertIn("status=", sql)
            if table == "issues":
                self.assertIn("batch_id=", sql)
            plan = [r[3] for r in db.execute("EXPLAIN QUERY PLAN " + sql)]
            self.assertTrue(any(f"SEARCH {table} USING INDEX" in step for step in plan), plan)
        statements.clear()
        self.assertEqual([row["id"] for row in get_issues(db, [b, a])], [b, a])
        self.assertEqual(len(statements), 1)
        self.assertIn("id IN", statements[0])

    def test_parallel_first_writes_share_schema_and_operation_receipt(self):
        start = Barrier(4)
        def write():
            with closing(Runtime(self.root)) as rt:
                start.wait(timeout=5)
                return create_issue_with_receipt(rt, {"operation_id": "shared", "project": "demo", "title": "first"})
        with ThreadPoolExecutor(max_workers=4) as pool:
            futures = [pool.submit(write) for _ in range(4)]
            results = [f.result(timeout=10) for f in futures]
        self.assertEqual({issue["id"] for issue, _ in results}, {"ISS-001"})
        self.assertEqual(sum(replayed for _, replayed in results), 3)
        self.assertEqual(self.rt.db.execute("SELECT count(*) FROM backlog_meta").fetchone()[0], 1)

    def test_scoped_snapshot_keeps_reverse_dependencies_from_other_projects(self):
        self.rt.put("changes", {"id": "target", "project": "Straße", "state": "ready", "title": "target"})
        self.rt.put("changes", {"id": "dep", "project": "Other", "state": "ready", "title": "dep", "unblocks": "target"})
        self.rt.put("runs", {"id": "run-1", "change_id": "target"})
        self.rt.put("runs", {"id": "run-2", "change_id": "dep"})
        snapshot = self.rt.snapshot("STRASSE")
        self.assertEqual([c["id"] for c in snapshot["changes"]], ["target"])
        self.assertEqual(snapshot["changes"][0]["blocked_by"], ["dep"])
        self.assertEqual([run["id"] for run in snapshot["runs"]], ["run-1"])

    def test_scopes_resolve_shared_paths_once_and_keep_evidence(self):
        work, proof = (str(self.root / name) for name in ("source", "proof"))
        change = {"project": "external", "authorization": {"status": "approved"}, "write_root": work, "evidence_root": proof}
        with patch("apm.api.config.realpath", side_effect=lambda p: p) as resolve:
            scopes = project_scopes([change, change], work, proof)
        self.assertEqual(resolve.call_count, 2)
        self.assertEqual(next(s for s in scopes if s["project"] == "external")["evidence_root"], proof)

    def test_config_cache_observes_replacement_and_isolates_mutations(self):
        path = self.root / "config.json"
        path.write_text(json.dumps({"runtime_bus": {"token": "first"}}))
        cfg = load_config(self.root)
        cfg.runtime_bus["token"] = "changed"
        self.assertEqual(load_config(self.root).runtime_bus["token"], "first")
        path.write_text(json.dumps({"runtime_bus": {"token": "replacement"}}))
        self.assertEqual(load_config(self.root).runtime_bus["token"], "replacement")

    def test_watchdog_refreshes_siblings_together_when_catalog_is_full(self):
        bus = Mock()
        children = [{"id": f"worker:{i}", "parentSessionId": "worker:root", "status": "running"} for i in range(24)]
        bus.list_sessions.side_effect = [
            children, [{"id": f"other:{i}"} for i in range(100)], [dict(s, status="idle") for s in children],
        ]
        wd = SwarmWatchdog(self.root, bus)
        self.assertTrue(wd.tick()["has_active"])
        self.assertFalse(wd.tick()["has_active"])
        self.assertEqual([call.kwargs["limit"] for call in bus.list_sessions.call_args_list], [100] * 3)
        self.assertEqual(bus.list_sessions.call_args.kwargs["parent_session_id"], "worker:root")
        bus.get_status.assert_not_called()


class RouteConcurrencyTests(unittest.IsolatedAsyncioTestCase):
    async def test_health_progresses_during_backlog_write_and_overview_read(self):
        with TemporaryDirectory() as tmp:
            with closing(Runtime(tmp, initialize=True)):
                app = create_app(tmp, "token", port=18472)
            async with AsyncClient(transport=ASGITransport(app=app), base_url="http://127.0.0.1:18472",
                                   headers={"Authorization": "Bearer token"}) as client:
                for method, path, kwargs, target in [
                    ("POST", "/api/issues", {"json": {"title": "slow", "project": "demo"}}, "apm.api.backlog_routes.Runtime"),
                    ("GET", "/api/overview", {}, "apm.api.service.Runtime"),
                ]:
                    entered, release = Event(), Event()

                    def slow_open(*args, **options):
                        entered.set()
                        if not release.wait(5):
                            raise TimeoutError("health request could not release worker")
                        return Runtime(*args, **options)

                    with self.subTest(path=path), patch(target, slow_open):
                        pending = asyncio.create_task(client.request(method, path, **kwargs))
                        try:
                            self.assertTrue(await asyncio.to_thread(entered.wait, 3))
                            health = await client.get("/health")
                            self.assertEqual(health.status_code, 200)
                            self.assertFalse(pending.done())
                        finally:
                            release.set()
                            result = await pending
                        self.assertEqual(result.status_code, 200, result.text)
