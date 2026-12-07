"""Phase 2 tests: Issue/Idea separation, Idea promotion, Batch train L1/L2/L3 decoupling, CLI, and mobile contract."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import io
import json
from pathlib import Path
import sys
import tempfile
from threading import Event, Thread
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

from apm.api.cli import main as cli_main
from apm.api.config import load_config
from apm.api.service import create_app
from apm.storage.ledger import Runtime


class BacklogAndBatchTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name) / "ledger"
        self.root.mkdir(parents=True)
        rt = Runtime(self.root, initialize=True)
        rt.close()
        self.token = "phase2-test-token"
        self.app = create_app(self.root, self.token, port=8766)
        self.client = TestClient(self.app, base_url="http://127.0.0.1:8766")
        self.headers = {"Authorization": f"Bearer {self.token}"}

    def tearDown(self):
        self.tmp.cleanup()

    def _create_issue(self, *, project="demo-app", title="Crash on launch", severity="p1", module="core", evidence_ref=None):
        resp = self.client.post(
            "/api/issues",
            headers=self.headers,
            json={
                "project": project,
                "title": title,
                "description": "detailed repro",
                "severity": severity,
                "module": module,
                "evidence_ref": evidence_ref,
                "source_ref": "P-97",
            },
        )
        self.assertEqual(resp.status_code, 200, resp.text)
        data = resp.json()
        self.assertTrue(data["ok"])
        return data["issue"]

    def test_issue_idea_separation_backup_and_promotion(self):
        # First write lazily creates a pre-migration SQLite backup without touching existing ledger tables
        iss1 = self._create_issue(title="Subagent ghost entries", severity="p1", module="gateway/session")
        self.assertEqual(iss1["id"], "ISS-001")
        self.assertEqual(iss1["status"], "open")
        self.assertEqual(iss1["reopen_count"], 0)
        backups = list((self.root / "backlog/backups").glob("*.sqlite3"))
        self.assertEqual(len(backups), 1)

        # Manual PATCH cannot skip Batch L1/L2/L3 gates
        for forbidden in ("in_batch", "fixed_unverified", "verified", "closed"):
            bad = self.client.patch(f"/api/issues/{iss1['id']}", headers=self.headers, json={"status": forbidden})
            self.assertEqual(bad.status_code, 409, bad.text)
            self.assertEqual(bad.json()["error"], "batch_gate_required")

        # Manual wontfix & reopen works and increments reopen_count
        wontfix = self.client.patch(f"/api/issues/{iss1['id']}", headers=self.headers, json={"status": "wontfix"})
        self.assertEqual(wontfix.status_code, 200)
        self.assertEqual(wontfix.json()["issue"]["status"], "wontfix")
        reopened = self.client.patch(f"/api/issues/{iss1['id']}", headers=self.headers, json={"status": "open"})
        self.assertEqual(reopened.status_code, 200)
        self.assertEqual(reopened.json()["issue"]["reopen_count"], 1)

        # Idea pool is completely separate and lightweight
        idea_resp = self.client.post(
            "/api/ideas",
            headers=self.headers,
            json={
                "project": "demo-app",
                "title": "Collapse long tool outputs in chat stream",
                "notes": "Better readability on small screens",
                "tags": ["UX", "Reading", "ux"],
                "source_ref": "mobile",
            },
        )
        self.assertEqual(idea_resp.status_code, 200, idea_resp.text)
        idea = idea_resp.json()["idea"]
        self.assertEqual(idea["id"], "IDEA-001")
        self.assertEqual(idea["status"], "inbox")
        self.assertEqual(idea["tags"], ["UX", "Reading"])

        # Update idea notes & status freely
        patched = self.client.patch(
            f"/api/ideas/{idea['id']}",
            headers=self.headers,
            json={"status": "exploring", "append_note": "Highlight summary line first"},
        )
        self.assertEqual(patched.status_code, 200)
        self.assertEqual(patched.json()["idea"]["status"], "exploring")
        self.assertIn("Highlight summary line first", patched.json()["idea"]["notes"])

        # Ideas never leak into /api/issues and vice versa
        issues_list = self.client.get("/api/issues?project=demo-app", headers=self.headers).json()
        ideas_list = self.client.get("/api/ideas?tag=UX", headers=self.headers).json()
        self.assertEqual([x["id"] for x in issues_list["items"]], ["ISS-001"])
        self.assertEqual([x["id"] for x in ideas_list["items"]], ["IDEA-001"])

        # Promote idea -> creates ISS-002 and marks idea planned + promoted_to
        promoted = self.client.post(
            f"/api/ideas/{idea['id']}/promote",
            headers=self.headers,
            json={"severity": "p2", "module": "ui/chat"},
        )
        self.assertEqual(promoted.status_code, 200, promoted.text)
        pdata = promoted.json()
        self.assertEqual(pdata["issue"]["id"], "ISS-002")
        self.assertEqual(pdata["issue"]["severity"], "p2")
        self.assertEqual(pdata["issue"]["source_ref"], "idea:IDEA-001")
        self.assertEqual(pdata["idea"]["promoted_to"], "ISS-002")
        self.assertEqual(pdata["idea"]["status"], "planned")

        # Duplicate promotion rejected with 409
        dup = self.client.post(f"/api/ideas/{idea['id']}/promote", headers=self.headers, json={})
        self.assertEqual(dup.status_code, 409)
        self.assertEqual(dup.json()["error"], "already_promoted")

        # Promote second idea to an existing A0 Change
        rt = Runtime(self.root)
        try:
            rt.apply(
                {
                    "operation_id": "op-change-1",
                    "action": "create",
                    "change": {
                        "id": "work-idea-target",
                        "project": "demo-app",
                        "title": "Target change",
                        "owner": "s1",
                        "next_action": "implement",
                        "source_ref": "P-9A",
                        "write_root": str(self.root),
                        "review_at": "2026-11-27T00:00:00+00:00",
                        "authorization": {"status": "approved", "ref": "P-9A", "scope": "demo"},
                    },
                }
            )
        finally:
            rt.close()
        idea2 = self.client.post(
            "/api/ideas",
            headers=self.headers,
            json={"project": "demo-app", "title": "Direct change idea"},
        ).json()["idea"]
        prom_chg = self.client.post(
            f"/api/ideas/{idea2['id']}/promote",
            headers=self.headers,
            json={"target": "change", "change_id": "work-idea-target"},
        )
        self.assertEqual(prom_chg.status_code, 200, prom_chg.text)
        self.assertEqual(prom_chg.json()["idea"]["promoted_to"], "work-idea-target")

    def test_batch_train_l1_freeze_l2_targeted_reopen_and_l3_atomic_close(self):
        iss1 = self._create_issue(title="Fix filter list", severity="p1")
        iss2 = self._create_issue(title="Fix reconnect race", severity="p0")
        iss3 = self._create_issue(title="Other project issue", project="other-proj")

        # Create batch with ISS-001
        b_resp = self.client.post(
            "/api/batches",
            headers=self.headers,
            json={"project": "demo-app", "title": "Release Train #1", "issue_ids": [iss1["id"]]},
        )
        self.assertEqual(b_resp.status_code, 200, b_resp.text)
        batch = b_resp.json()["batch"]
        self.assertEqual(batch["id"], "BATCH-001")
        self.assertEqual(batch["status"], "developing")

        # Cross-project attach rejected
        cross = self.client.post(f"/api/batches/{batch['id']}/issues", headers=self.headers, json={"add": [iss3["id"]]})
        self.assertEqual(cross.status_code, 400)
        self.assertEqual(cross.json()["error"], "project_scope")

        # Attach ISS-002
        add2 = self.client.post(f"/api/batches/{batch['id']}/issues", headers=self.headers, json={"add": [iss2["id"]]})
        self.assertEqual(add2.status_code, 200)
        self.assertEqual(add2.json()["batch"]["issue_ids"], ["ISS-001", "ISS-002"])
        self.assertEqual(self.client.get("/api/issues/ISS-002", headers=self.headers).json()["issue"]["status"], "in_batch")

        # Freeze blocked until all issues pass L1
        no_l1 = self.client.post(f"/api/batches/{batch['id']}/freeze", headers=self.headers)
        self.assertEqual(no_l1.status_code, 409)
        self.assertEqual(no_l1.json()["error"], "l1_incomplete")

        # Record L1 for ISS-001 and ISS-002
        l1_1 = self.client.post(
            f"/api/batches/{batch['id']}/l1",
            headers=self.headers,
            json={"issue_id": "ISS-001", "passed": True, "summary": "unit test 1.8s pass", "commit": "aaa1111"},
        )
        self.assertEqual(l1_1.status_code, 200)
        self.assertEqual(l1_1.json()["issue"]["status"], "fixed_unverified")
        self.assertEqual(l1_1.json()["issue"]["fixed_commit"], "aaa1111")

        l1_2 = self.client.post(
            f"/api/batches/{batch['id']}/l1",
            headers=self.headers,
            json={"issue_id": "ISS-002", "passed": True, "summary": "race test 2.3s pass", "commit": "bbb2222"},
        )
        self.assertEqual(l1_2.status_code, 200)

        # L2 verify blocked before freeze
        early_l2 = self.client.post(f"/api/batches/{batch['id']}/verify", headers=self.headers, json={"passed": True})
        self.assertEqual(early_l2.status_code, 409)
        self.assertEqual(early_l2.json()["error"], "batch_not_frozen")

        # Freeze succeeds
        frozen = self.client.post(f"/api/batches/{batch['id']}/freeze", headers=self.headers)
        self.assertEqual(frozen.status_code, 200)
        self.assertEqual(frozen.json()["batch"]["status"], "frozen")

        # Frozen batch rejects adding issues or recording L1
        mut_blocked = self.client.post(f"/api/batches/{batch['id']}/l1", headers=self.headers, json={"issue_id": "ISS-001", "summary": "late"})
        self.assertEqual(mut_blocked.status_code, 409)
        self.assertEqual(mut_blocked.json()["error"], "batch_frozen")

        # P1-14 + R2 P1-12: L2 verify rejects missing verdict, pending verdict, missing evidence, missing/mismatched candidate_digest/freeze_round, or non-empty failed_issue_ids
        fc1 = frozen.json()["batch"]["frozen_candidate"]
        for bad_payload, exp_err in (
            ({"passed": True, "review_verdict": "changes_requested", "evidence_ref": "ev.json", "candidate_digest": fc1["digest"], "freeze_round": fc1["round"]}, "review_not_approved"),
            ({"passed": True, "review_verdict": "pending", "evidence_ref": "ev.json", "candidate_digest": fc1["digest"], "freeze_round": fc1["round"]}, "review_not_approved"),
            ({"passed": True, "evidence_ref": "ev.json", "candidate_digest": fc1["digest"], "freeze_round": fc1["round"]}, "review_not_approved"),
            ({"passed": True, "review_verdict": "approved", "candidate_digest": fc1["digest"], "freeze_round": fc1["round"]}, "review_evidence_required"),
            ({"passed": True, "review_verdict": "approved", "evidence_ref": "ev.json"}, "candidate_mismatch"),
            ({"passed": True, "review_verdict": "approved", "evidence_ref": "ev.json", "failed_issue_ids": ["ISS-002"], "candidate_digest": fc1["digest"], "freeze_round": fc1["round"]}, "l2_failed_issues_present"),
            ({"passed": True, "review_verdict": "approved", "evidence_ref": "ev.json", "candidate_digest": "stale-digest", "freeze_round": fc1["round"]}, "candidate_mismatch"),
        ):
            bad_res = self.client.post(f"/api/batches/{batch['id']}/verify", headers=self.headers, json=bad_payload)
            self.assertEqual(bad_res.status_code, 409, (bad_payload, bad_res.text))
            self.assertEqual(bad_res.json()["error"], exp_err)

        # L2 fails -> targeted reopen ONLY ISS-002; ISS-001 remains fixed_unverified in batch!
        l2_fail = self.client.post(
            f"/api/batches/{batch['id']}/verify",
            headers=self.headers,
            json={
                "passed": False,
                "command": "pytest -q",
                "evidence_ref": "logs/l2-fail.json",
                "review_verdict": "changes_requested",
                "failed_issue_ids": ["ISS-002"],
            },
        )
        self.assertEqual(l2_fail.status_code, 200, l2_fail.text)
        f_data = l2_fail.json()
        self.assertEqual(f_data["batch"]["status"], "failed")
        self.assertEqual(f_data["batch"]["issue_ids"], ["ISS-001"])
        self.assertEqual([x["id"] for x in f_data["reopened_issues"]], ["ISS-002"])
        iss2_after = self.client.get("/api/issues/ISS-002", headers=self.headers).json()["issue"]
        iss1_after = self.client.get("/api/issues/ISS-001", headers=self.headers).json()["issue"]
        self.assertEqual(iss2_after["status"], "open")
        self.assertIsNone(iss2_after["batch_id"])
        self.assertEqual(iss2_after["reopen_count"], 1)
        self.assertEqual(iss1_after["status"], "fixed_unverified")
        self.assertEqual(iss1_after["batch_id"], "BATCH-001")

        # L3 release blocked before L2 pass
        early_l3 = self.client.post(f"/api/batches/{batch['id']}/release", headers=self.headers, json={"release_version": "1.0.70"})
        self.assertEqual(early_l3.status_code, 409)
        self.assertEqual(early_l3.json()["error"], "l2_gate_required")

        # Re-attach ISS-002, pass L1, re-freeze, pass L2, pass L3 -> atomic close of ISS-001 & ISS-002
        self.assertEqual(self.client.post(f"/api/batches/{batch['id']}/issues", headers=self.headers, json={"add": ["ISS-002"]}).status_code, 200)
        self.assertEqual(
            self.client.post(
                f"/api/batches/{batch['id']}/l1",
                headers=self.headers,
                json={"issue_id": "ISS-002", "passed": True, "summary": "race test fixed", "commit": "ccc3333"},
            ).status_code,
            200,
        )
        refrozen = self.client.post(f"/api/batches/{batch['id']}/freeze", headers=self.headers)
        self.assertEqual(refrozen.status_code, 200)
        fc2 = refrozen.json()["batch"]["frozen_candidate"]

        l2_pass = self.client.post(
            f"/api/batches/{batch['id']}/verify",
            headers=self.headers,
            json={"passed": True, "command": "pytest -q", "evidence_ref": "logs/l2-pass.json", "review_verdict": "approved", "candidate_digest": fc2["digest"], "freeze_round": fc2["round"]},
        )
        self.assertEqual(l2_pass.status_code, 200, l2_pass.text)
        self.assertEqual(l2_pass.json()["batch"]["status"], "verifying")
        self.assertEqual({x["status"] for x in l2_pass.json()["issues"]}, {"verified"})

        l3_pass = self.client.post(
            f"/api/batches/{batch['id']}/release",
            headers=self.headers,
            json={"release_version": "1.0.70", "passed": True, "evidence_ref": "logs/l3-smoke.json", "candidate_digest": fc2["digest"], "freeze_round": fc2["round"]},
        )
        self.assertEqual(l3_pass.status_code, 200, l3_pass.text)
        self.assertEqual(l3_pass.json()["batch"]["status"], "released")
        self.assertEqual(l3_pass.json()["batch"]["l3_smoke"]["release_version"], "1.0.70")
        self.assertEqual({x["status"] for x in l3_pass.json()["issues"]}, {"closed"})
        self.assertEqual(self.client.get("/api/issues/ISS-001", headers=self.headers).json()["issue"]["status"], "closed")
        self.assertEqual(self.client.get("/api/issues/ISS-002", headers=self.headers).json()["issue"]["status"], "closed")

    def test_mobile_swarm_envelope_cli_subcommands_and_iss001_seed_script(self):
        # Verify canonical /api/swarm/missions & /api/alerts envelopes, and removed legacy /api/swarm/leases -> 404
        self.assertEqual(self.client.get("/api/swarm/leases", headers=self.headers).status_code, 404)
        missions = self.client.get("/api/swarm/missions", headers=self.headers)
        self.assertEqual(missions.status_code, 200)
        self.assertTrue(missions.json()["ok"])
        self.assertIsInstance(missions.json()["missions"], list)

        alerts = self.client.get("/api/alerts", headers=self.headers)
        self.assertEqual(alerts.status_code, 200)
        self.assertTrue(alerts.json()["ok"])
        self.assertIsInstance(alerts.json()["items"], list)
        self.assertIsInstance(alerts.json()["alerts"], list)

        # CLI subcommands (issue / idea / batch) routed through TestClient
        conn_path = self.root / "connection.json"
        conn_path.write_text(json.dumps({"url": "http://127.0.0.1:8766", "token": self.token, "root": str(self.root)}), encoding="utf-8")

        def test_caller(connection, route, body=None, method=None):
            m = method or ("POST" if body is not None else "GET")
            resp = self.client.request(m, route, headers=self.headers, json=body)
            self.assertEqual(resp.status_code, 200, resp.text)
            return resp.json()

        def run_cli(*argv):
            buf = io.StringIO()
            with patch.object(sys, "argv", ["apm", "--connection", str(conn_path), *argv]), patch("sys.stdout", buf):
                code = cli_main(caller=test_caller)
            self.assertEqual(code, 0, buf.getvalue())
            return json.loads(buf.getvalue())

        c_iss = run_cli("issue", "create", "--project", "demo-app", "--title", "CLI bug", "--severity", "p0", "--module", "cli")
        self.assertEqual(c_iss["issue"]["id"], "ISS-001")
        c_idea = run_cli("idea", "create", "--project", "demo-app", "--title", "CLI idea", "--tag", "UX", "--tag", "Fast")
        self.assertEqual(c_idea["idea"]["id"], "IDEA-001")
        self.assertEqual(c_idea["idea"]["tags"], ["UX", "Fast"])
        c_upd = run_cli("idea", "update", "IDEA-001", "--status", "exploring", "--append-note", "step 1")
        self.assertEqual(c_upd["idea"]["status"], "exploring")
        c_prom = run_cli("idea", "promote", "IDEA-001", "--severity", "p1")
        self.assertEqual(c_prom["issue"]["id"], "ISS-002")

        c_batch = run_cli("batch", "create", "--project", "demo-app", "--title", "CLI Train", "--issue", "ISS-001", "--issue", "ISS-002")
        self.assertEqual(c_batch["batch"]["id"], "BATCH-001")
        run_cli("batch", "l1", "BATCH-001", "--issue", "ISS-001", "--summary", "ok 1", "--commit", "111aaaa")
        run_cli("batch", "l1", "BATCH-001", "--issue", "ISS-002", "--summary", "ok 2", "--commit", "222bbbb")
        c_frz = run_cli("batch", "freeze", "BATCH-001")
        fc_cli = c_frz["batch"]["frozen_candidate"]
        run_cli("batch", "verify", "BATCH-001", "--status", "pass", "--command", "unittest", "--evidence", "logs/l2-cli.json", "--verdict", "approved", "--candidate-digest", fc_cli["digest"], "--freeze-round", str(fc_cli["round"]))
        c_rel = run_cli("batch", "release", "BATCH-001", "--version", "1.0.70", "--evidence", "logs/l3-cli.json", "--candidate-digest", fc_cli["digest"], "--freeze-round", str(fc_cli["round"]))
        self.assertEqual(c_rel["batch"]["status"], "released")
        self.assertEqual({x["status"] for x in c_rel["issues"]}, {"closed"})

        # Verify scripts/register_iss_001.py builds & idempotently registers ISS-001 on a fresh ledger
        scripts_dir = Path(__file__).resolve().parents[1] / "scripts"
        sys.path.insert(0, str(scripts_dir))
        try:
            import register_iss_001 as seeder

            sample_ev = self.root / "repro-evidence.json"
            sample_ev.write_text(
                json.dumps({"sourceRef": "P-97", "totalCodexSessions": 25, "ghostSubagentCount": 13}),
                encoding="utf-8",
            )

            class _Resp:
                def __init__(self, payload):
                    self._payload = payload

                def read(self):
                    return json.dumps(self._payload).encode("utf-8")

                def __enter__(self):
                    return self

                def __exit__(self, *a):
                    return False

            def fake_open(req, timeout=10):
                body = json.loads(req.data.decode("utf-8")) if req.data else None
                path = req.full_url.removeprefix("http://127.0.0.1:8766")
                resp = self.client.request(req.get_method(), path, headers=self.headers, json=body)
                self.assertEqual(resp.status_code, 200, resp.text)
                return _Resp(resp.json())

            conn = {"url": "http://127.0.0.1:8766", "token": self.token}
            r1 = seeder.register_iss_001(conn, sample_ev, opener=fake_open)
            self.assertTrue(r1["created"])
            self.assertEqual(r1["issue"]["project"], "sample-project")
            r2 = seeder.register_iss_001(conn, sample_ev, opener=fake_open)
            self.assertFalse(r2["created"])
            self.assertEqual(r2["issue"]["id"], r1["issue"]["id"])
        finally:
            if str(scripts_dir) in sys.path:
                sys.path.remove(str(scripts_dir))

    def test_issue_session_binding_defaults_and_legacy_compat(self):
        # 1) No assignee -> dispatch_state defaults to "unassigned" and session fields are null
        iss1 = self._create_issue(title="Unassigned bug")
        self.assertIsNone(iss1["coordinator_session_id"])
        self.assertIsNone(iss1["coordinator_label"])
        self.assertIsNone(iss1["assignee_session_id"])
        self.assertIsNone(iss1["assignee_label"])
        self.assertEqual(iss1["dispatch_state"], "unassigned")

        # 2) With assignee_session_id & no dispatch_state -> defaults to "assigned"
        resp2 = self.client.post(
            "/api/issues",
            headers=self.headers,
            json={
                "project": "demo-app",
                "title": "Assigned bug",
                "coordinator_session_id": "alpha:coord-1",
                "coordinator_label": "统筹·主窗口",
                "assignee_session_id": "beta:worker-1",
                "assignee_label": "网关窗口",
            },
        )
        self.assertEqual(resp2.status_code, 200, resp2.text)
        iss2 = resp2.json()["issue"]
        self.assertEqual(iss2["coordinator_session_id"], "alpha:coord-1")
        self.assertEqual(iss2["coordinator_label"], "统筹·主窗口")
        self.assertEqual(iss2["assignee_session_id"], "beta:worker-1")
        self.assertEqual(iss2["assignee_label"], "网关窗口")
        self.assertEqual(iss2["dispatch_state"], "assigned")

        # 3) Explicit dispatch_state="pending_pickup" and PATCH -> "in_progress", then clear assignee -> "unassigned"
        p1 = self.client.patch(
            f"/api/issues/{iss1['id']}",
            headers=self.headers,
            json={"assignee_session_id": "beta:worker-2", "assignee_label": "端侧窗口"},
        )
        self.assertEqual(p1.status_code, 200)
        self.assertEqual(p1.json()["issue"]["dispatch_state"], "assigned")
        p2 = self.client.patch(f"/api/issues/{iss1['id']}", headers=self.headers, json={"dispatch_state": "in_progress"})
        self.assertEqual(p2.status_code, 200)
        self.assertEqual(p2.json()["issue"]["dispatch_state"], "in_progress")
        p3 = self.client.patch(f"/api/issues/{iss1['id']}", headers=self.headers, json={"assignee_session_id": None})
        self.assertEqual(p3.status_code, 200)
        self.assertEqual(p3.json()["issue"]["dispatch_state"], "unassigned")

        # 4) Invalid dispatch_state rejected
        bad = self.client.patch(f"/api/issues/{iss1['id']}", headers=self.headers, json={"dispatch_state": "invalid"})
        self.assertEqual(bad.status_code, 400)

        # 5) Legacy SQLite record lacking the 5 new keys returns null / "unassigned" on GET list & detail
        rt = Runtime(self.root)
        try:
            legacy_payload = {
                "id": "ISS-999",
                "project": "demo-app",
                "title": "Legacy issue row",
                "description": "",
                "severity": "p2",
                "module": "legacy",
                "status": "open",
                "batch_id": None,
                "evidence_ref": None,
                "source_ref": "legacy",
                "fixed_commit": None,
                "reopen_count": 0,
                "created_at": "2026-11-25T00:00:00Z",
                "updated_at": "2026-11-25T00:00:00Z",
            }
            rt.db.execute(
                "INSERT INTO issues(id, project, status, severity, batch_id, payload, updated_at) VALUES(?,?,?,?,?,?,?)",
                ("ISS-999", "demo-app", "open", "p2", None, json.dumps(legacy_payload), legacy_payload["updated_at"]),
            )
            rt.db.commit()
        finally:
            rt.close()

        legacy_detail = self.client.get("/api/issues/ISS-999", headers=self.headers).json()["issue"]
        self.assertIsNone(legacy_detail["coordinator_session_id"])
        self.assertIsNone(legacy_detail["assignee_session_id"])
        self.assertEqual(legacy_detail["dispatch_state"], "unassigned")
        listed = {x["id"]: x for x in self.client.get("/api/issues", headers=self.headers).json()["items"]}
        self.assertEqual(listed["ISS-999"]["dispatch_state"], "unassigned")
        self.assertIn("assignee_label", listed["ISS-999"])

        # 6) CLI issue create/update supports session binding flags and --no-notify
        conn_path = self.root / "connection.json"
        conn_path.write_text(json.dumps({"url": "http://127.0.0.1:8766", "token": self.token, "root": str(self.root)}), encoding="utf-8")

        def test_caller(connection, route, body=None, method=None):
            m = method or ("POST" if body is not None else "GET")
            resp = self.client.request(m, route, headers=self.headers, json=body)
            self.assertEqual(resp.status_code, 200, resp.text)
            return resp.json()

        def run_cli(*argv):
            buf = io.StringIO()
            with patch.object(sys, "argv", ["apm", "--connection", str(conn_path), *argv]), patch("sys.stdout", buf):
                code = cli_main(caller=test_caller)
            self.assertEqual(code, 0, buf.getvalue())
            return json.loads(buf.getvalue())

        cli_created = run_cli(
            "issue",
            "create",
            "--project",
            "demo-app",
            "--title",
            "CLI bound issue",
            "--coordinator-session",
            "alpha:coord-1",
            "--coordinator-label",
            "统筹",
            "--assignee-session",
            "beta:w-1",
            "--assignee-label",
            "工蜂",
            "--dispatch-state",
            "pending_pickup",
            "--no-notify",
        )
        self.assertEqual(cli_created["issue"]["dispatch_state"], "pending_pickup")
        self.assertEqual(cli_created["issue"]["assignee_session_id"], "beta:w-1")

    def test_issue_create_and_reopen_async_coordinator_notification(self):
        received = []
        arrived = Event()

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_POST(self):
                length = int(self.headers.get("Content-Length", "0"))
                body = json.loads(self.rfile.read(length)) if length else {}
                received.append((self.path, self.headers.get("Authorization"), body))
                arrived.set()
                raw = json.dumps({"ok": True, "receiptState": "queued"}).encode("utf-8")
                self.send_response(202)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(server.server_close)
        self.addCleanup(thread.join, 5)
        self.addCleanup(server.shutdown)

        cfg = load_config(self.root)
        cfg.runtime_bus = {"base_url": f"http://127.0.0.1:{server.server_port}", "token": "notify-tok"}
        cfg.coordinator_session_id = "alpha:coord-main"
        app = create_app(self.root, self.token, port=8766, config=cfg)
        client = TestClient(app, base_url="http://127.0.0.1:8766")

        # 1) Create issue notifies coordinator asynchronously
        r1 = client.post("/api/issues", headers=self.headers, json={"project": "demo-app", "title": "Notify me", "severity": "p0"})
        self.assertEqual(r1.status_code, 200)
        iss_id = r1.json()["issue"]["id"]
        self.assertTrue(arrived.wait(timeout=3.0), "Expected async notification on issue create")
        self.assertEqual(len(received), 1)
        path, auth, body = received[0]
        self.assertIn("alpha%3Acoord-main/messages", path)
        self.assertEqual(auth, "Bearer notify-tok")
        self.assertEqual(body["mode"], "queue")
        self.assertTrue(body["operationId"].startswith(f"apm-issue-notify-{iss_id}-"))
        self.assertEqual(body["text"], f"[APM 监听] 新建 Issue {iss_id} (p0): Notify me｜当前状态: unassigned")

        # 2) notify_coordinator=False suppresses echo notification
        arrived.clear()
        r2 = client.post(
            "/api/issues",
            headers=self.headers,
            json={"project": "demo-app", "title": "Silent create", "notify_coordinator": False},
        )
        self.assertEqual(r2.status_code, 200)
        self.assertFalse(arrived.wait(timeout=0.25))
        self.assertEqual(len(received), 1)

        # 2b) Already-assigned, non-unassigned, or coordinator-originated creates never echo back to coordinator
        arrived.clear()
        for payload in (
            {"project": "demo-app", "title": "Pre-assigned", "assignee_session_id": "codex:worker-1"},
            {"project": "demo-app", "title": "In-progress", "dispatch_state": "in_progress"},
            {"project": "demo-app", "title": "Coordinator self create", "source_ref": "coordinator"},
            {"project": "demo-app", "title": "Actor self create", "actor_session_id": "alpha:coord-main"},
        ):
            res = client.post("/api/issues", headers=self.headers, json=payload)
            self.assertEqual(res.status_code, 200, res.text)
        self.assertFalse(arrived.wait(timeout=0.25))
        self.assertEqual(len(received), 1)

        # 3) Mark wontfix (no notify), then reopen -> triggers "重开" notification
        self.assertEqual(client.patch(f"/api/issues/{iss_id}", headers=self.headers, json={"status": "wontfix"}).status_code, 200)
        self.assertFalse(arrived.wait(timeout=0.2))
        self.assertEqual(client.patch(f"/api/issues/{iss_id}", headers=self.headers, json={"status": "open"}).status_code, 200)
        self.assertTrue(arrived.wait(timeout=3.0), "Expected async notification on issue reopen")
        self.assertEqual(len(received), 2)
        self.assertIn(f"[APM 监听] 重开 Issue {iss_id} (p0): Notify me｜当前状态: unassigned", received[1][2]["text"])

        # 4) Reopen with notify_coordinator=False skips notification
        arrived.clear()
        self.assertEqual(client.patch(f"/api/issues/{iss_id}", headers=self.headers, json={"status": "wontfix"}).status_code, 200)
        self.assertEqual(
            client.patch(f"/api/issues/{iss_id}", headers=self.headers, json={"status": "open", "notify_coordinator": False}).status_code,
            200,
        )
        self.assertFalse(arrived.wait(timeout=0.25))
        self.assertEqual(len(received), 2)

        # 5) Gateway unreachable never fails or blocks POST /api/issues
        dead_cfg = load_config(self.root)
        dead_cfg.runtime_bus = {"base_url": "http://127.0.0.1:1", "token": "bad"}
        dead_cfg.coordinator_session_id = "alpha:coord-main"
        dead_client = TestClient(create_app(self.root, self.token, port=8766, config=dead_cfg), base_url="http://127.0.0.1:8766")
        r_dead = dead_client.post("/api/issues", headers=self.headers, json={"project": "demo-app", "title": "Gateway down"})
        self.assertEqual(r_dead.status_code, 200)

    def test_pending_acceptance_for_issues_ideas_and_batch_release(self):
        # 1) Standalone issue: open -> pending_acceptance -> closed (human accept) and reject -> open (reopen_count++)
        iss_a = self._create_issue(title="UI sidebar polish", severity="p1", module="android")
        iss_b = self._create_issue(title="Turn fold polish", severity="p1", module="android")

        # Direct open -> closed still blocked by batch gate
        blocked = self.client.patch(f"/api/issues/{iss_a['id']}", headers=self.headers, json={"status": "closed"})
        self.assertEqual(blocked.status_code, 409)
        self.assertEqual(blocked.json()["error"], "batch_gate_required")

        # Move open -> pending_acceptance works
        pa = self.client.patch(f"/api/issues/{iss_a['id']}", headers=self.headers, json={"status": "pending_acceptance"})
        self.assertEqual(pa.status_code, 200, pa.text)
        self.assertEqual(pa.json()["issue"]["status"], "pending_acceptance")

        # Human reject: pending_acceptance -> open increments reopen_count
        rej = self.client.patch(f"/api/issues/{iss_a['id']}", headers=self.headers, json={"status": "open"})
        self.assertEqual(rej.status_code, 200, rej.text)
        self.assertEqual(rej.json()["issue"]["status"], "open")
        self.assertEqual(rej.json()["issue"]["reopen_count"], 1)

        # 2) Batch L3 release with await_acceptance=True transitions issues to pending_acceptance instead of closed
        batch = self.client.post(
            "/api/batches",
            headers=self.headers,
            json={"project": "demo-app", "title": "Nightly Acceptance Batch", "issue_ids": [iss_a["id"], iss_b["id"]]},
        ).json()["batch"]
        for iid in (iss_a["id"], iss_b["id"]):
            r_l1 = self.client.post(
                f"/api/batches/{batch['id']}/l1",
                headers=self.headers,
                json={"issue_id": iid, "passed": True, "summary": "unit tests green", "commit": "abc1234"},
            )
            self.assertEqual(r_l1.status_code, 200, r_l1.text)
        fc = self.client.post(f"/api/batches/{batch['id']}/freeze", headers=self.headers).json()["batch"]["frozen_candidate"]
        r_l2 = self.client.post(
            f"/api/batches/{batch['id']}/verify",
            headers=self.headers,
            json={
                "passed": True,
                "review_verdict": "approved",
                "evidence_ref": "ev-l2.json",
                "candidate_digest": fc["digest"],
                "freeze_round": fc["round"],
            },
        )
        self.assertEqual(r_l2.status_code, 200, r_l2.text)
        r_l3 = self.client.post(
            f"/api/batches/{batch['id']}/release",
            headers=self.headers,
            json={
                "passed": True,
                "release_version": "v1.0.175",
                "evidence_ref": "ev-l3.json",
                "candidate_digest": fc["digest"],
                "freeze_round": fc["round"],
                "await_acceptance": True,
            },
        )
        self.assertEqual(r_l3.status_code, 200, r_l3.text)
        self.assertEqual(r_l3.json()["batch"]["status"], "released")
        self.assertTrue(r_l3.json()["batch"]["l3_smoke"]["await_acceptance"])
        self.assertEqual([x["status"] for x in r_l3.json()["issues"]], ["pending_acceptance", "pending_acceptance"])

        # Human accepts iss_a -> closed; human rejects iss_b -> open (reopen_count=1, released batch history preserved)
        acc = self.client.patch(f"/api/issues/{iss_a['id']}", headers=self.headers, json={"status": "closed"})
        self.assertEqual(acc.status_code, 200, acc.text)
        self.assertEqual(acc.json()["issue"]["status"], "closed")
        # Closed cannot jump back directly to pending_acceptance
        bad_back = self.client.patch(f"/api/issues/{iss_a['id']}", headers=self.headers, json={"status": "pending_acceptance"})
        self.assertEqual(bad_back.status_code, 400)
        self.assertEqual(bad_back.json()["error"], "state_conflict")

        rej_b = self.client.patch(f"/api/issues/{iss_b['id']}", headers=self.headers, json={"status": "open"})
        self.assertEqual(rej_b.status_code, 200, rej_b.text)
        self.assertEqual(rej_b.json()["issue"]["status"], "open")
        self.assertEqual(rej_b.json()["issue"]["reopen_count"], 1)
        batch_after = self.client.get(f"/api/batches/{batch['id']}", headers=self.headers).json()["batch"]
        self.assertEqual(batch_after["issue_ids"], [iss_a["id"], iss_b["id"]])

        # 3) Ideas also support pending_acceptance -> shipped / planned
        idea = self.client.post(
            "/api/ideas",
            headers=self.headers,
            json={"project": "demo-app", "title": "Rich media preview", "status": "planned"},
        ).json()["idea"]
        idea_pa = self.client.patch(f"/api/ideas/{idea['id']}", headers=self.headers, json={"status": "pending_acceptance"})
        self.assertEqual(idea_pa.status_code, 200, idea_pa.text)
        self.assertEqual(idea_pa.json()["idea"]["status"], "pending_acceptance")
        idea_shipped = self.client.patch(f"/api/ideas/{idea['id']}", headers=self.headers, json={"status": "shipped"})
        self.assertEqual(idea_shipped.status_code, 200, idea_shipped.text)
        self.assertEqual(idea_shipped.json()["idea"]["status"], "shipped")


if __name__ == "__main__":
    unittest.main()
