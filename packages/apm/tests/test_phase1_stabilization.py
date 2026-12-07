"""Phase 1 stabilization regression tests: ISS-018/019, stop_pending, write-scope locks, idempotency, and error envelope."""

from datetime import datetime, timezone
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest

from fastapi.testclient import TestClient

from apm.api.config import load_config
from apm.api.service import create_app
from apm.domain.errors import InputError, file_digest
from apm.executors.swarm_orchestrator import SwarmOrchestrator
from apm.executors.watchdog import SwarmWatchdog
from apm.storage.backlog_store import create_idea_with_receipt, create_issue_with_receipt
from apm.storage.ledger import Runtime
from apm.storage.swarm_store import append_alert, list_alerts, list_leases
from tests.test_swarm_closed_loop import FakeBus, _init_git_repo


class Phase1StabilizationTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory(dir=os.environ.get("APM_TEST_TEMP"))
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.repo = self.root / "demo-repo"
        _init_git_repo(self.repo)
        self.ledger = self.root / "ledger"
        self.worktrees = self.root / "worktrees"
        self.evidence = self.root / "evidence"
        self.evidence.mkdir()
        rt = Runtime(self.ledger, initialize=True)
        rt.apply(
            {
                "operation_id": "reg-proj",
                "action": "register_project",
                "project": "DemoP1",
                "write_root": str(self.repo),
                "evidence_root": str(self.repo),
                "source_ref": "human:p1",
                "approval_ref": "human:p1",
            }
        )
        rt.apply(
            {
                "operation_id": "create-parent",
                "action": "create",
                "change": {
                    "id": "theme-audit-1",
                    "project": "DemoP1",
                    "title": "主题一：全面架构审计",
                    "owner": "worker-ui:coord-1",
                    "next_action": "协调评审",
                    "source_ref": "human:p1",
                    "write_root": str(self.repo),
                    "evidence_root": str(self.evidence),
                    "review_at": "2099-01-01T00:00:00Z",
                    "authorization": {"status": "approved", "ref": "human:p1", "scope": "audit"},
                    "criteria": [{"id": "c1", "expected": "done", "required": True}],
                },
            }
        )
        rt.close()
        self.bus = FakeBus()
        self.orch = SwarmOrchestrator(self.ledger, worktree_root=self.worktrees, bus_client=self.bus)

    def _spawn_reviewer(self, task_id="rev-1", op_id="op-rev-1"):
        return self.orch.spawn(
            {
                "operation_id": op_id,
                "parent_id": "theme-audit-1",
                "id": task_id,
                "project": "DemoP1",
                "title": "只读评审切片",
                "platform": "reviewer-ai",
                "base_repo": str(self.repo),
                "role": "reviewer",
                "criteria": [{"id": "c1", "expected": "报告落盘", "required": True}],
                "next_action": "产出报告",
                "source_ref": "human:p1",
                "approval_ref": "human:p1",
                "evidence_root": str(self.evidence),
            }
        )

    def _spawn_worker(self, task_id="w-1", op_id="op-w-1", scope=None):
        return self.orch.spawn(
            {
                "operation_id": op_id,
                "parent_id": "theme-audit-1",
                "id": task_id,
                "project": "DemoP1",
                "title": "后端写切片",
                "platform": "worker-eng",
                "base_repo": str(self.repo),
                "role": "worker",
                "write_scope": scope or ["backend"],
                "criteria": [{"id": "c1", "expected": "ok", "required": True}],
                "next_action": "实现",
                "source_ref": "human:p1",
                "approval_ref": "human:p1",
                "evidence_root": str(self.evidence),
            }
        )

    def test_iss018_reviewer_complete_and_iss019_theme_groups(self):
        rev = self._spawn_reviewer("rev-a", "op-rev-a")
        w = self._spawn_worker("w-a", "op-w-a")
        wt_rev = Path(rev["lease"]["worktree_path"])
        self.assertTrue(wt_rev.is_dir())

        done = self.orch.complete({"change_id": "rev-a", "source_ref": "human:done"})
        self.assertEqual(done["lease"]["status"], "completed")
        self.assertEqual(done["change"]["state"], "done")
        self.assertFalse(wt_rev.exists())

        cfg = load_config(self.ledger)
        cfg.worktree_root = self.worktrees
        token = "tok-p1"
        app = create_app(self.ledger, token, 8799, config=cfg)
        client = TestClient(app, base_url="http://127.0.0.1:8799")
        headers = {"Authorization": f"Bearer {token}"}

        self.assertEqual(client.get("/api/swarm/leases", headers=headers).status_code, 404)
        resp = client.get("/api/swarm/missions?include_native=false", headers=headers)
        self.assertEqual(resp.status_code, 200)
        body = resp.json()
        self.assertEqual(body["summary"]["working_members"], 1)
        self.assertEqual(body["summary"]["ended_members"], 1)
        self.assertEqual(body["summary"]["active_missions"], 1)
        self.assertEqual(len(body["missions"]), 1)
        mission = body["missions"][0]
        self.assertEqual(mission["mission_id"], "theme-audit-1")
        self.assertEqual(mission["title"], "主题一：全面架构审计")
        self.assertEqual(mission["state"], "working")
        self.assertEqual([m["member_id"] for m in mission["members"]], [w["change"]["id"], "rev-a"])
        self.assertEqual(mission["members"][1]["state"], "ended")

        active_only = client.get("/api/swarm/missions?include_ended=false&include_native=false", headers=headers).json()
        self.assertEqual(len(active_only["missions"]), 1)
        self.assertEqual(active_only["missions"][0]["mission_id"], "theme-audit-1")

    def test_abort_stop_pending_when_interrupt_fails_keeps_lock_and_worktree(self):
        w = self._spawn_worker("w-stop", "op-w-stop")
        wt = Path(w["lease"]["worktree_path"])
        self.assertTrue(wt.is_dir())

        orig_interrupt = self.bus.interrupt
        self.bus.interrupt = lambda *a, **kw: (_ for _ in ()).throw(TimeoutError("interrupt timeout"))
        res = self.orch.abort({"change_id": "w-stop", "mode": "pause", "reason": "test stop", "source_ref": "human:p1"})
        self.assertFalse(res["stop_confirmed"])
        self.assertEqual(res["lease"]["status"], "stop_pending")
        self.assertTrue(wt.is_dir())

        # stop_pending must still hold write_scope lock against another worker
        with self.assertRaises(InputError) as conflict:
            self._spawn_worker("w-overlap", "op-w-overlap", scope=["backend"])
        self.assertEqual(conflict.exception.error_code, "write_scope_conflict")

        # Retrying abort once interrupt succeeds transitions to aborted and cleans worktree
        self.bus.interrupt = orig_interrupt
        retry = self.orch.abort({"change_id": "w-stop", "mode": "pause", "reason": "retry stop", "source_ref": "human:p1"})
        self.assertTrue(retry["stop_confirmed"])
        self.assertEqual(retry["lease"]["status"], "aborted")
        self.assertFalse(wt.exists())

    def test_duplicate_spawn_uncertain_lock_and_rejected_reuse(self):
        w = self._spawn_worker("w-dup", "op-w-dup-1")
        wt = Path(w["lease"]["worktree_path"])
        with self.assertRaises(InputError) as dup_err:
            self._spawn_worker("w-dup", "op-w-dup-2")
        self.assertEqual(dup_err.exception.error_code, "lease_already_active")
        self.assertTrue(wt.is_dir())

        # Uncertain lease still holds write-scope lock
        self.bus.timeout_create = True
        with self.assertRaises(InputError) as t_err:
            self._spawn_worker("w-unc", "op-w-unc", scope=["ui"])
        self.assertEqual(t_err.exception.error_code, "spawn_uncertain")
        self.bus.timeout_create = False
        with self.assertRaises(InputError) as lock_err:
            self._spawn_worker("w-unc-2", "op-w-unc-2", scope=["ui"])
        self.assertEqual(lock_err.exception.error_code, "write_scope_conflict")

        # Reuse session with rejected receipt must fail cleanly
        self.bus.send_message = lambda *a, **kw: {"ok": False, "receiptState": "rejected", "error": "TURN_LOCKED"}
        with self.assertRaises(InputError) as rej_err:
            self.orch.spawn(
                {
                    "operation_id": "op-rej",
                    "parent_id": "theme-audit-1",
                    "id": "rev-rej",
                    "project": "DemoP1",
                    "title": "拒绝复测",
                    "platform": "reviewer-ai",
                    "base_repo": str(self.repo),
                    "role": "reviewer",
                    "reuse_session": "reviewer-ai:existing",
                    "criteria": [{"id": "c1", "expected": "ok", "required": True}],
                    "next_action": "go",
                    "source_ref": "human:p1",
                    "approval_ref": "human:p1",
                }
            )
        self.assertEqual(rej_err.exception.error_code, "bus_handoff_rejected")

    def test_direct_complete_blocked_for_unlanded_worker_and_rename_scope_checked(self):
        w = self._spawn_worker("w-guard", "op-w-guard", scope=["backend"])
        wt = Path(w["lease"]["worktree_path"])
        # Rename a file from backend/ to ui/ (outside write_scope)
        (wt / "backend/api.py").rename(wt / "ui/moved.py")
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(wt), "add", "-A"], check=True, capture_output=True)
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(wt), "commit", "-m", "rename escape"], check=True, capture_output=True)
        proof = self.evidence / "proof.json"
        proof.write_text('{"ok":true}', encoding="utf-8")
        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", "w-guard")
            run = w["run"]
            ident = {k: run[k] for k in ("provider", "instance", "session", "workspace")}
            rt.apply(
                {
                    "operation_id": "sub-guard",
                    "action": "submit",
                    "change_id": "w-guard",
                    "expected_revision": ch["revision"],
                    "identity": ident,
                    "run_id": run["id"],
                    "artifact": str(proof),
                    "receiver": "coord",
                    "next_action": "check",
                    "validation_ref": str(proof),
                    "handoff": {
                        "result": "done",
                        "validated_scope": "unit",
                        "blockers": [],
                        "receiver": "coord",
                        "next_action": "check",
                        "artifacts": [{"path": str(proof), "sha256": file_digest(proof)}],
                    },
                }
            )
            ch = rt.get("changes", "w-guard")
            rt.apply(
                {
                    "operation_id": "acc-guard",
                    "action": "record_acceptance",
                    "change_id": "w-guard",
                    "expected_revision": ch["revision"],
                    "criterion_id": "c1",
                    "status": "pass",
                    "evidence_path": str(proof),
                    "verifier": "qa",
                    "source_ref": "qa:ok",
                }
            )
            ch = rt.get("changes", "w-guard")
            # Direct complete without swarm-land must be blocked
            with self.assertRaises(InputError) as unlanded:
                rt.apply(
                    {
                        "operation_id": "cmp-guard",
                        "action": "complete",
                        "change_id": "w-guard",
                        "expected_revision": ch["revision"],
                        "source_ref": "human:p1",
                    }
                )
            self.assertEqual(unlanded.exception.error_code, "swarm_land_required")
        finally:
            rt.close()

        # Landing must reject the out-of-scope rename destination
        with self.assertRaises(InputError) as scope_err:
            self.orch.land({"change_id": "w-guard", "source_ref": "human:p1"})
        self.assertEqual(scope_err.exception.error_code, "write_scope_violation")

    def test_backlog_operation_id_idempotency_alerts_order_and_hop_error_envelope(self):
        rt = Runtime(self.ledger)
        try:
            iss1, rep1 = create_issue_with_receipt(rt, {"operation_id": "mob-iss-1", "project": "DemoP1", "title": "重复测试"})
            iss2, rep2 = create_issue_with_receipt(rt, {"operation_id": "mob-iss-1", "project": "DemoP1", "title": "重复测试"})
            self.assertFalse(rep1)
            self.assertTrue(rep2)
            self.assertEqual(iss1["id"], iss2["id"])
            with self.assertRaises(InputError) as conflict:
                create_issue_with_receipt(rt, {"operation_id": "mob-iss-1", "project": "DemoP1", "title": "改了标题"})
            self.assertEqual(conflict.exception.error_code, "idempotency_conflict")

            id1, irep1 = create_idea_with_receipt(rt, {"operation_id": "mob-idea-1", "project": "DemoP1", "title": "点子1"})
            id2, irep2 = create_idea_with_receipt(rt, {"operation_id": "mob-idea-1", "project": "DemoP1", "title": "点子1"})
            self.assertFalse(irep1)
            self.assertTrue(irep2)
            self.assertEqual(id1["id"], id2["id"])
        finally:
            rt.close()

        # Error envelope + alerts order=desc
        self._spawn_reviewer("rev-alert", "op-rev-alert")
        rt = Runtime(self.ledger)
        try:
            for idx in range(3):
                append_alert(rt.db, {"alert_id": f"a-{idx}", "kind": "stalled", "change_id": "rev-alert", "payload": {"title": f"t{idx}"}})
            rt.db.commit()
            desc = list_alerts(rt.db, after=0, limit=2, order="desc")
            self.assertEqual([a["alert_id"] for a in desc["alerts"]], ["a-2", "a-1"])
            self.assertEqual(desc["next_cursor"], desc["alerts"][0]["sequence"])
        finally:
            rt.close()

        cfg = load_config(self.ledger)
        cfg.worktree_root = self.worktrees
        token = "tok-p1"
        app = create_app(self.ledger, token, 8799, config=cfg)
        client = TestClient(app, base_url="http://127.0.0.1:8799")
        unauth = client.get("/api/issues")
        self.assertEqual(unauth.status_code, 401)
        self.assertEqual(unauth.headers.get("X-Pocket-Hop"), "apm")
        self.assertEqual(unauth.json()["hop"], "apm")
        self.assertEqual(unauth.json()["code"], "session_required")

        not_found = client.get("/api/issues/ISS-999", headers={"Authorization": f"Bearer {token}"})
        self.assertEqual(not_found.status_code, 404)
        self.assertEqual(not_found.json()["hop"], "apm")
        self.assertEqual(not_found.json()["code"], "issue_not_found")

    def test_watchdog_resilient_malformed_budget_and_self_heals_done_reviewer(self):
        self._spawn_reviewer("rev-wd", "op-rev-wd")
        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", "rev-wd")
            ch["budget"] = {"max_total_tokens": 10000, "warn_ratio": "bad-number", "stall_timeout_seconds": "bad-int"}
            rt.put("changes", ch)
            rt.db.commit()
        finally:
            rt.close()

        wd = SwarmWatchdog(self.ledger, self.bus, clock=lambda: datetime(2026, 11, 26, 8, 0, tzinfo=timezone.utc))
        tick1 = wd.tick()
        self.assertEqual(tick1["checked"], 1)

        # Mark change done externally -> watchdog must self-heal lease to completed
        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", "rev-wd")
            ch["state"] = "done"
            rt.put("changes", ch)
            rt.db.commit()
        finally:
            rt.close()
        wd.tick()
        rt = Runtime(self.ledger)
        try:
            leases = list_leases(rt.db, parent_id="theme-audit-1")
            self.assertEqual(leases[0]["status"], "completed")
        finally:
            rt.close()


if __name__ == "__main__":
    unittest.main()
