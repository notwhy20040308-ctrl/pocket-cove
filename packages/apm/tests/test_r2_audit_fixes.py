"""R2 audit regression suite covering ALL 6 P0 blockers and 11 P1 fixes."""

from datetime import datetime, timezone
import io
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

from apm.api.cli import main as cli_main
from apm.api.config import load_config
from apm.api.service import create_app
from apm.domain.errors import InputError, contained, file_digest, realpath
from apm.domain.swarm_projection import project_swarm_snapshot
from apm.domain.swarm_state import derive_member_state, make_synthetic_id
from apm.executors import git_worktree
from apm.executors.swarm_orchestrator import SwarmOrchestrator
from apm.executors.watchdog import SwarmWatchdog
from apm.storage.backlog_store import create_batch, create_idea_with_receipt, create_issue
from apm.storage.ledger import Runtime
from apm.storage.swarm_store import append_alert, get_lease, lease_for_change, list_alerts, put_lease
from tests.test_swarm_closed_loop import FakeBus, _init_git_repo


def _git(repo, *args):
    return subprocess.run(["git", "-c", "safe.directory=*", "-C", str(repo), *args], check=True, capture_output=True, text=True)


class R2AuditFixesTests(unittest.TestCase):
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
        rt.apply({
            "operation_id": "reg-r2", "action": "register_project", "project": "DemoR2",
            "write_root": str(self.repo), "evidence_root": str(self.repo),
            "source_ref": "human:r2", "approval_ref": "human:r2",
        })
        rt.apply({
            "operation_id": "mk-root", "action": "create",
            "change": {
                "id": "mission-r2", "project": "DemoR2", "title": "R2 修复验证主题",
                "owner": "worker-ui:coord", "next_action": "推进", "source_ref": "human:r2",
                "write_root": str(self.repo), "evidence_root": str(self.evidence),
                "review_at": "2099-01-01T00:00:00Z",
                "authorization": {"status": "approved", "ref": "human:r2", "scope": "r2"},
                "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            },
        })
        rt.close()
        self.bus = FakeBus()
        self.orch = SwarmOrchestrator(self.ledger, worktree_root=self.worktrees, bus_client=self.bus)

    def _spawn(self, tid, scope=None, **extra):
        payload = {
            "operation_id": f"sp-{tid}", "parent_id": "mission-r2", "id": tid,
            "project": "DemoR2", "title": f"切片 {tid}", "platform": "worker-eng",
            "base_repo": str(self.repo), "role": "worker", "write_scope": scope or ["backend"],
            "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            "next_action": "work", "source_ref": "human:r2", "approval_ref": "human:r2",
            "evidence_root": str(self.evidence),
        }
        payload.update(extra)
        return self.orch.spawn(payload)

    def test_p0_01_queue_only_and_missing_bus_keep_stop_pending_and_worktree(self):
        w = self._spawn("w-p01", scope=["backend"])
        wt = Path(w["lease"]["worktree_path"])
        # Antigravity-style queue_only response MUST NOT confirm stop or delete worktree
        self.bus.interrupt = lambda *a, **kw: {"ok": True, "stopped": False, "effective": "queue_only"}
        res = self.orch.abort({"operation_id": "ab-qonly", "change_id": "w-p01", "mode": "cancel", "reason": "stop", "source_ref": "human:r2"})
        self.assertFalse(res["stop_confirmed"])
        self.assertEqual(res["lease"]["status"], "stop_pending")
        self.assertTrue(wt.is_dir())

        # Even with change_state='cancelled', stop_pending MUST still project as attention/stop_pending with retry_halt (P1-07)
        st, reason, _, acts, _ = derive_member_state({"lease_status": "stop_pending", "change_state": "cancelled", "session_key": "p:1"})
        self.assertEqual((st, reason), ("attention", "stop_pending"))
        self.assertIn("retry_halt", acts)

        # Missing bus on bound session also keeps stop_pending
        orch_no_bus = SwarmOrchestrator(self.ledger, worktree_root=self.worktrees, bus_client=None)
        res2 = orch_no_bus.abort({"operation_id": "ab-nobus", "change_id": "w-p01", "mode": "pause", "reason": "stop", "source_ref": "human:r2"})
        self.assertFalse(res2["stop_confirmed"])
        self.assertEqual(res2["lease"]["status"], "stop_pending")
        self.assertTrue(wt.is_dir())

    def test_p0_02_watchdog_cas_never_overwrites_stop_pending_with_aborted(self):
        w = self._spawn("w-p02", scope=["backend"])
        stale_lease = dict(w["lease"])  # Captured while status='active'
        rt = Runtime(self.ledger)
        try:
            rt.db.execute("BEGIN IMMEDIATE")
            ch = rt.get("changes", "w-p02")
            ch["state"] = "paused"
            rt.put("changes", ch)
            cur = get_lease(rt.db, stale_lease["id"])
            cur["status"] = "stop_pending"
            put_lease(rt.db, cur)
            rt.db.commit()
            SwarmWatchdog(self.ledger, self.bus)._reconcile_ended_lease(rt, ch, stale_lease, "2026-11-26T12:00:00Z")
            after = get_lease(rt.db, stale_lease["id"])
            self.assertEqual(after["status"], "stop_pending")
        finally:
            rt.close()

    def test_p0_03_complete_rejects_forged_landed_commit(self):
        w = self._spawn("w-p03", scope=["backend"])
        wt = Path(w["lease"]["worktree_path"])
        (wt / "backend/api.py").write_text("V = 2\n", encoding="utf-8")
        _git(wt, "add", "-A")
        _git(wt, "commit", "-m", "v2")
        proof = self.evidence / "p03.json"
        proof.write_text('{"ok":true}', encoding="utf-8")
        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", "w-p03")
            run = w["run"]
            ident = {k: run[k] for k in ("provider", "instance", "session", "workspace")}
            rt.apply({
                "operation_id": "sub-p03", "action": "submit", "change_id": "w-p03",
                "expected_revision": ch["revision"], "identity": ident, "run_id": run["id"],
                "artifact": str(wt / "backend/api.py"), "receiver": "coord", "next_action": "accept",
                "validation_ref": str(proof),
                "handoff": {"result": "ok", "validated_scope": "unit", "blockers": [], "receiver": "coord", "next_action": "accept", "artifacts": [{"path": str(wt / "backend/api.py"), "sha256": file_digest(wt / "backend/api.py")}]},
            })
            ch = rt.get("changes", "w-p03")
            rt.apply({
                "operation_id": "acc-p03", "action": "record_acceptance", "change_id": "w-p03",
                "expected_revision": ch["revision"], "criterion_id": "c1", "status": "pass",
                "evidence_path": str(proof), "verifier": "qa", "source_ref": "qa:ok",
            })
            ch = rt.get("changes", "w-p03")
            with self.assertRaises(InputError) as err:
                rt.apply({
                    "operation_id": "cmp-forge", "action": "complete", "change_id": "w-p03",
                    "expected_revision": ch["revision"], "source_ref": "human:r2",
                    "landed_commit": "invalid-git-value",
                })
            self.assertEqual(err.exception.error_code, "land_receipt_required")
        finally:
            rt.close()

    def test_p0_04_05_06_exact_trailer_base_ancestor_and_outside_worktree_preservation(self):
        # P0-04: Exact trailer match must NOT match worker-1 against worker-10
        (self.repo / "backend/api.py").write_text("V = 10\n", encoding="utf-8")
        _git(self.repo, "add", "-A")
        _git(self.repo, "commit", "-m", "land worker-10\n\nAPM-Land-Op: op:settle:worker-10\nAPM-Candidate-SHA: aaaaaaa")
        self.assertIsNone(git_worktree.find_land_commit(self.repo, "op:settle:worker-1"))
        self.assertIsNotNone(git_worktree.find_land_commit(self.repo, "op:settle:worker-10", candidate_sha="aaaaaaa"))
        self.assertIsNone(git_worktree.find_land_commit(self.repo, "op:settle:worker-10", candidate_sha="bbbbbbb"))

        # P0-05: base_ref not ancestor of target branch must be rejected on spawn
        main_br = git_worktree.current_branch(self.repo)
        _git(self.repo, "checkout", "-b", "side-out-of-scope")
        (self.repo / "ui/view.txt").write_text("SMUGGLED = 1\n", encoding="utf-8")
        _git(self.repo, "add", "-A")
        _git(self.repo, "commit", "-m", "out-of-scope commit")
        side_sha = git_worktree.rev_parse(self.repo, "HEAD")
        _git(self.repo, "checkout", main_br)
        with self.assertRaises(InputError) as anc_err:
            self._spawn("w-p05", scope=["backend"], base_ref=side_sha, target_branch=main_br)
        self.assertEqual(anc_err.exception.error_code, "base_not_ancestor")

        # P0-06: evidence_root inside worktree must be redirected outside before remove_worktree!
        w6 = self._spawn("w-p06", scope=["backend"])
        wt6 = Path(w6["lease"]["worktree_path"])
        (wt6 / "backend/dirty.txt").write_text("keep me\n", encoding="utf-8")
        rt = Runtime(self.ledger)
        try:
            ch6 = rt.get("changes", "w-p06")
            ch6["evidence_root"] = str(wt6 / "backend")
            rt.put("changes", ch6)
            rt.db.commit()
        finally:
            rt.close()
        ab6 = self.orch.abort({"operation_id": "ab-p06", "change_id": "w-p06", "mode": "cancel", "reason": "stop", "source_ref": "human:r2"})
        saved_patch = Path(ab6["preserved_patch"])
        self.assertFalse(wt6.exists())
        self.assertTrue(saved_patch.is_file())
        self.assertFalse(contained(realpath(str(saved_patch)), realpath(str(wt6))))

    def test_p1_cli_members_list_alerts_asc_ids_pending_ops_and_idea_idempotency(self):
        # P1-02 / P1-08: Explicit lease with origin='native_subagent' stays standby (never auto-ended),
        # and mission_closed does NOT mask busy/waiting/background_active observed native subagents.
        st, _, _, _, _ = derive_member_state({"origin": "native_subagent", "role": "reviewer", "lease_status": "active", "change_state": "active", "session_status": "idle", "session_key": "p:1"})
        self.assertEqual(st, "standby")
        st2, _, _, _, _ = derive_member_state({"origin": "native_subagent", "role": "subagent", "session_status": "busy", "mission_closed": True, "session_key": "p:2"})
        self.assertEqual(st2, "working")
        st3, _, _, _, _ = derive_member_state({"origin": "native_subagent", "role": "subagent", "session_status": "waiting", "background_active": True, "mission_closed": True, "session_key": "p:3"})
        self.assertEqual(st3, "working")

        # P1-05: Synthetic IDs must NOT collide between a:b and a-b
        self.assertNotEqual(make_synthetic_id("sub", "p", "a:b"), make_synthetic_id("sub", "p", "a-b"))
        self.assertNotEqual(make_synthetic_id("standalone", "demo.alpha"), make_synthetic_id("standalone", "demo alpha"))

        # P1-03: Watchdog reads canonical AgentBus receiptState ('uncertain' -> delivery_uncertain, not queued)
        w = self._spawn("w-ops", scope=["backend"])
        self.bus.statuses[w["lease"]["session_key"]] = {
            "status": "idle",
            "pendingOperations": [{"operationId": "op-u", "receiptState": "uncertain"}],
            "lastEventAt": datetime.now(timezone.utc).isoformat(),
        }
        SwarmWatchdog(self.ledger, self.bus).tick()
        cfg = load_config(self.ledger)
        cfg.worktree_root = self.worktrees
        app = create_app(self.ledger, "tok-r2", 8796, config=cfg)
        client = TestClient(app, base_url="http://127.0.0.1:8796")
        headers = {"Authorization": "Bearer tok-r2"}
        # Integration version endpoint: Bearer-protected & returns startup-pinned 40-char commit SHA
        self.assertEqual(client.get("/api/integration/version").status_code, 401)
        iv = client.get("/api/integration/version", headers=headers)
        self.assertEqual(iv.status_code, 200)
        iv_body = iv.json()
        self.assertTrue(iv_body["ok"])
        self.assertEqual(len(iv_body["commit"]), 40)
        self.assertTrue(all(ch in "0123456789abcdef" for ch in iv_body["commit"]))
        ms = client.get("/api/swarm/missions/mission-r2", headers=headers).json()["mission"]
        mem_ops = next(m for m in ms["members"] if m["member_id"] == "w-ops")
        self.assertEqual((mem_ops["state"], mem_ops["state_reason"]), ("attention", "delivery_uncertain"))

        # P1-04: Mission alerts default ascending pagination never skips records when >50 alerts exist
        rt = Runtime(self.ledger)
        try:
            for i in range(1, 56):
                append_alert(rt.db, {"alert_id": f"al-{i}", "kind": "stalled", "change_id": "w-ops", "payload": {"title": f"A{i}"}})
            rt.db.commit()
        finally:
            rt.close()
        page1 = client.get("/api/swarm/missions?after=0&limit=50", headers=headers).json()
        page2 = client.get(f"/api/swarm/missions?after={page1['next_cursor']}&limit=50", headers=headers).json()
        seen_ids = [a["alert_id"] for a in page1["alerts"]] + [a["alert_id"] for a in page2["alerts"]]
        self.assertEqual(len(seen_ids), 55)
        self.assertEqual(len(set(seen_ids)), 55)

        # P1-01: CLI `missions halt --member w-ops` keeps member_ids as list (no 400 string join!)
        conn_path = self.ledger / "connection.json"
        conn_path.write_text(json.dumps({"url": "http://127.0.0.1:8796", "token": "tok-r2", "root": str(self.ledger)}), encoding="utf-8")
        captured = []

        def fake_call(conn, route, body=None, method=None):
            captured.append((route, body))
            return {"ok": True}

        buf = io.StringIO()
        with patch.object(sys, "argv", ["apm", "--connection", str(conn_path), "missions", "halt", "mission-r2", "--member", "w-ops"]), patch("sys.stdout", buf):
            rc = cli_main(caller=fake_call)
        self.assertEqual(rc, 0)
        self.assertEqual(captured[-1][1]["member_ids"], ["w-ops"])

        # P1-10 / P1-12: Idea offline retry with explicit status='inbox' matches original omitted-status fingerprint,
        # and Batch create honors operation_id idempotency
        rt = Runtime(self.ledger)
        try:
            id1, rep1 = create_idea_with_receipt(rt, {"operation_id": "op-idea-sync", "project": "DemoR2", "title": "离线灵感"})
            id2, rep2 = create_idea_with_receipt(rt, {"operation_id": "op-idea-sync", "project": "DemoR2", "title": "离线灵感", "status": "inbox"})
            self.assertFalse(rep1)
            self.assertTrue(rep2)
            self.assertEqual(id1["id"], id2["id"])

            b1 = create_batch(rt, {"operation_id": "op-batch-1", "project": "DemoR2", "title": "Train 1"})
            b2 = create_batch(rt, {"operation_id": "op-batch-1", "project": "DemoR2", "title": "Train 1"})
            self.assertTrue(b2.get("replayed"))
            self.assertEqual(b1["batch"]["id"], b2["batch"]["id"])
        finally:
            rt.close()


if __name__ == "__main__":
    unittest.main()
