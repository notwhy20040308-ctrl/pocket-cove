"""Behavioral tests for per-project coordinators, hot notifications, atomic handoff, and runtime hardening."""

import io
import json
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

from apm.api import cli
from apm.api.config import load_config
from apm.api.service import create_app
from apm.executors.legacy_codex.native_reader import open_legacy_reader
from apm.storage.ledger import Runtime


class _FakeBus:
    def __init__(self):
        self.sent = []
        self.event = threading.Event()

    def send_message(self, target, *, operation_id, text, mode="queue"):
        self.sent.append({"target": target, "operation_id": operation_id, "text": text, "mode": mode})
        self.event.set()
        return {"ok": True, "operation_id": operation_id}


class CoordinatorHandoffTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name) / "ledger"
        rt = Runtime(self.root, initialize=True)
        rt.close()
        self.token = "test-coord-token"
        self.headers = {"Authorization": f"Bearer {self.token}", "Host": "127.0.0.1:8766"}
        self.fake_bus = _FakeBus()
        self.cfg = load_config(self.root)
        self.cfg.coordinator_session_id = "fallback:global-coord"
        self.cfg.build_bus_client = lambda timeout=5.0: self.fake_bus
        self.app = create_app(self.root, self.token, 8766, config=self.cfg)
        self.client = TestClient(self.app, base_url="http://127.0.0.1:8766")

    def tearDown(self):
        self.client.close()
        self._tmp.cleanup()

    def _run_cli(self, argv, session="session:operator"):
        conn_path = self.root / "connection.json"
        conn_path.write_text(json.dumps({"url": "http://127.0.0.1:8766", "token": self.token, "root": str(self.root)}), encoding="utf-8")

        def caller(_connection, route, body=None, method=None):
            verb = (method or ("POST" if body is not None else "GET")).upper()
            resp = self.client.request(verb, route, json=body, headers=self.headers)
            if resp.status_code >= 400:
                raise RuntimeError(f"HTTP {resp.status_code}: {resp.text}")
            return resp.json()

        buf = io.StringIO()
        with patch("sys.argv", ["apm.manage", "--connection", str(conn_path), "--session", session, *argv]):
            with patch("sys.stdout", buf):
                code = cli.main(caller=caller)
        self.assertEqual(code, 0, buf.getvalue())
        return buf.getvalue()

    def test_per_project_hot_routing_isolation_and_auto_fill(self):
        # Bind two distinct projects without restarting the app
        r1 = self.client.put(
            "/api/projects/alpha-app/coordinator",
            json={"session_id": "sess:alpha-lead", "label": "AlphaLead", "aliases": ["AlphaApp", "PROJ-A"]},
            headers=self.headers,
        )
        self.assertEqual(r1.status_code, 200, r1.text)
        r2 = self.client.put(
            "/api/projects/beta-studio/coordinator",
            json={"session_id": "sess:beta-lead", "label": "BetaLead"},
            headers=self.headers,
        )
        self.assertEqual(r2.status_code, 200, r2.text)

        # Alias conflict across projects must return 409 alias_conflict
        conflict = self.client.put(
            "/api/projects/beta-studio/coordinator",
            json={"session_id": "sess:beta-lead", "aliases": ["AlphaApp"]},
            headers=self.headers,
        )
        self.assertEqual(conflict.status_code, 409)
        self.assertEqual(conflict.json()["code"], "alias_conflict")

        # Creating an issue using an alias auto-fills canonical coordinator + notifies AlphaLead (not global fallback)
        self.fake_bus.event.clear()
        created = self.client.post(
            "/api/issues",
            json={"project": "AlphaApp", "title": "Glass bar solid white", "severity": "p2", "source_ref": "mobile"},
            headers=self.headers,
        )
        self.assertEqual(created.status_code, 200, created.text)
        issue = created.json()["issue"]
        self.assertEqual(issue["coordinator_session_id"], "sess:alpha-lead")
        self.assertEqual(issue["coordinator_label"], "AlphaLead")
        self.assertTrue(self.fake_bus.event.wait(2.0))
        self.assertEqual(self.fake_bus.sent[-1]["target"], "sess:alpha-lead")

        # Creating an issue in beta-studio routes exclusively to BetaLead
        self.fake_bus.event.clear()
        created_b = self.client.post(
            "/api/issues",
            json={"project": "beta-studio", "title": "Contest feed stale", "severity": "p1", "source_ref": "mobile"},
            headers=self.headers,
        )
        self.assertEqual(created_b.status_code, 200)
        self.assertTrue(self.fake_bus.event.wait(2.0))
        self.assertEqual(self.fake_bus.sent[-1]["target"], "sess:beta-lead")

        # Coordinator creating via CLI passes actor_session_id and suppresses echo without --no-notify
        count_before = len(self.fake_bus.sent)
        out = self._run_cli(
            ["issue", "create", "--project", "alpha-app", "--title", "Self-created ticket"],
            session="sess:alpha-lead",
        )
        self.assertTrue(json.loads(out)["ok"])
        self.assertEqual(len(self.fake_bus.sent), count_before)

    def test_atomic_handoff_rebinds_open_issues_and_notifies_successor(self):
        # Seed initial coordinator & issues (one bound to old, one legacy None, one closed)
        self.client.put(
            "/api/projects/alpha-app/coordinator",
            json={"session_id": "sess:old-lead", "label": "OldLead", "aliases": ["PROJ-A"]},
            headers=self.headers,
        )
        iss1 = self.client.post(
            "/api/issues",
            json={"project": "alpha-app", "title": "Open bound to old", "notify_coordinator": False},
            headers=self.headers,
        ).json()["issue"]
        # Simulate historical issue with no coordinator_session_id (stored directly via PATCH clearing it)
        iss2 = self.client.post(
            "/api/issues",
            json={"project": "PROJ-A", "title": "Historical alias issue", "notify_coordinator": False},
            headers=self.headers,
        ).json()["issue"]
        self.client.patch(f"/api/issues/{iss2['id']}", json={"coordinator_session_id": None}, headers=self.headers)
        iss3 = self.client.post(
            "/api/issues",
            json={"project": "alpha-app", "title": "Already closed", "notify_coordinator": False},
            headers=self.headers,
        ).json()["issue"]
        self.client.patch(f"/api/issues/{iss3['id']}", json={"status": "wontfix"}, headers=self.headers)

        # Perform one-command atomic handoff via CLI with --notify and --text
        self.fake_bus.sent.clear()
        text_out = self._run_cli(
            [
                "coordinator", "handoff",
                "--project", "alpha-app",
                "--to", "sess:new-lead",
                "--label", "NewLead",
                "--note", "Shift change",
                "--notify",
                "--text",
            ]
        )
        self.assertIn("接班会话: sess:new-lead (NewLead)", text_out)
        self.assertIn("原主统筹: sess:old-lead", text_out)
        self.assertIn(iss1["id"], text_out)
        self.assertIn(iss2["id"], text_out)
        self.assertNotIn(iss3["id"], text_out)

        # Verify DB state: both open issues rebound, closed untouched, notification delivered to new lead
        got1 = self.client.get(f"/api/issues/{iss1['id']}", headers=self.headers).json()["issue"]
        got2 = self.client.get(f"/api/issues/{iss2['id']}", headers=self.headers).json()["issue"]
        got3 = self.client.get(f"/api/issues/{iss3['id']}", headers=self.headers).json()["issue"]
        self.assertEqual(got1["coordinator_session_id"], "sess:new-lead")
        self.assertEqual(got2["coordinator_session_id"], "sess:new-lead")
        self.assertEqual(got3["coordinator_session_id"], "sess:old-lead")
        self.assertEqual(len(self.fake_bus.sent), 1)
        self.assertEqual(self.fake_bus.sent[0]["target"], "sess:new-lead")

        # Subsequent external issue immediately notifies NewLead with zero restart
        self.fake_bus.event.clear()
        self.client.post(
            "/api/issues",
            json={"project": "alpha-app", "title": "After handoff", "source_ref": "mobile"},
            headers=self.headers,
        )
        self.assertTrue(self.fake_bus.event.wait(2.0))
        self.assertEqual(self.fake_bus.sent[-1]["target"], "sess:new-lead")

    def test_missing_legacy_reader_returns_none_without_raising(self):
        reader = open_legacy_reader(
            {"native_reader": True, "codex_cli": str(self.root / "nonexistent-cli.exe")},
            self.root / "sync",
        )
        self.assertIsNone(reader)

    def test_projects_endpoint_includes_coordinators_and_busy_timeout_is_set(self):
        self.client.put(
            "/api/projects/alpha-app/coordinator",
            json={"session_id": "sess:alpha-lead", "label": "AlphaLead"},
            headers=self.headers,
        )
        resp = self.client.get("/api/projects", headers=self.headers)
        self.assertEqual(resp.status_code, 200)
        coords = resp.json()["coordinators"]
        self.assertEqual(len(coords), 1)
        self.assertEqual(coords[0]["session_id"], "sess:alpha-lead")

        rt = Runtime(self.root, timeout=3.0)
        try:
            self.assertEqual(rt.db.execute("PRAGMA busy_timeout").fetchone()[0], 3000)
        finally:
            rt.close()


if __name__ == "__main__":
    unittest.main()
