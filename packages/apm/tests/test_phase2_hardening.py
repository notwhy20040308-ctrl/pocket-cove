"""Phase 2/3 P1 hardening regression suite (P1-03..P1-15)."""

from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import threading
import time
import unittest
from unittest.mock import patch

from fastapi.testclient import TestClient

from apm.api.config import load_config
from apm.api.service import create_app
from apm.domain.errors import InputError, file_digest
from apm.executors import git_worktree
from apm.executors.swarm_orchestrator import SwarmOrchestrator
from apm.executors.watchdog import SwarmWatchdog
from apm.storage.backlog_store import create_batch, create_issue, freeze_batch, record_batch_l1, release_batch_l3, verify_batch_l2
from apm.storage.ledger import Runtime
from apm.storage.swarm_store import lease_for_change
from tests.test_swarm_closed_loop import FakeBus, _init_git_repo


def _git(repo, *args):
    return subprocess.run(["git", "-c", "safe.directory=*", "-C", str(repo), *args], check=True, capture_output=True, text=True)


class Phase2HardeningTests(unittest.TestCase):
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
            "operation_id": "reg-p2", "action": "register_project", "project": "DemoHarden",
            "write_root": str(self.repo), "evidence_root": str(self.repo),
            "source_ref": "human:p2", "approval_ref": "human:p2",
        })
        rt.apply({
            "operation_id": "create-root", "action": "create",
            "change": {
                "id": "mission-harden", "project": "DemoHarden", "title": "P1 加固专项",
                "owner": "worker-ui:coord", "next_action": "推进", "source_ref": "human:p2",
                "write_root": str(self.repo), "evidence_root": str(self.evidence),
                "review_at": "2099-01-01T00:00:00Z",
                "authorization": {"status": "approved", "ref": "human:p2", "scope": "harden"},
                "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            },
        })
        rt.close()
        self.bus = FakeBus()
        self.orch = SwarmOrchestrator(self.ledger, worktree_root=self.worktrees, bus_client=self.bus)

    def _spawn_worker(self, task_id, scope=None, **extra):
        payload = {
            "operation_id": f"sp-{task_id}", "parent_id": "mission-harden", "id": task_id,
            "project": "DemoHarden", "title": f"工蜂 {task_id}", "platform": "worker-eng",
            "base_repo": str(self.repo), "role": "worker", "write_scope": scope or ["backend"],
            "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            "next_action": "work", "source_ref": "human:p2", "approval_ref": "human:p2",
            "evidence_root": str(self.evidence),
        }
        payload.update(extra)
        return self.orch.spawn(payload)

    def _submit_and_accept(self, w, rel_file, content):
        wt = Path(w["lease"]["worktree_path"])
        (wt / rel_file).write_text(content, encoding="utf-8")
        _git(wt, "add", "-A")
        _git(wt, "commit", "-m", f"update {rel_file}")
        proof = self.evidence / f"{w['change']['id']}-proof.json"
        proof.write_text('{"ok":true}', encoding="utf-8")
        art = wt / rel_file
        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", w["change"]["id"])
            run = w["run"]
            ident = {k: run[k] for k in ("provider", "instance", "session", "workspace")}
            rt.apply({
                "operation_id": f"sub-{ch['id']}", "action": "submit", "change_id": ch["id"],
                "expected_revision": ch["revision"], "identity": ident, "run_id": run["id"],
                "artifact": str(art), "receiver": "coord", "next_action": "accept", "validation_ref": str(proof),
                "handoff": {"result": "ok", "validated_scope": "unit", "blockers": [], "receiver": "coord", "next_action": "accept", "artifacts": [{"path": str(art), "sha256": file_digest(art)}]},
            })
            ch = rt.get("changes", ch["id"])
            rt.apply({
                "operation_id": f"acc-{ch['id']}", "action": "record_acceptance", "change_id": ch["id"],
                "expected_revision": ch["revision"], "criterion_id": "c1", "status": "pass",
                "evidence_path": str(proof), "verifier": "qa", "source_ref": "qa:ok",
            })
        finally:
            rt.close()

    def test_p1_03_abort_preserves_staged_unstaged_binary_untracked_and_keeps_lock_on_failure(self):
        w = self._spawn_worker("w-p03", scope=["backend"])
        wt = Path(w["lease"]["worktree_path"])
        # Staged change + unstaged binary change + untracked binary file
        (wt / "backend/api.py").write_text("VERSION = 99\n", encoding="utf-8")
        _git(wt, "add", "backend/api.py")
        (wt / "backend/api.py").write_text("VERSION = 100\n", encoding="utf-8")
        raw_bin = b"\x89PNG\r\n\x1a\n\x00\x01\x02binary-payload"
        (wt / "backend/untracked_bin.png").write_bytes(raw_bin)
        expected_sha = hashlib.sha256(raw_bin).hexdigest()

        # Inject preservation failure -> worktree AND write-scope lock must be retained!
        with patch.object(git_worktree, "export_dirty_patch", side_effect=OSError("disk full")):
            with self.assertRaises(InputError) as err:
                self.orch.abort({"operation_id": "ab-fail", "change_id": "w-p03", "mode": "pause", "reason": "stop", "source_ref": "human:p2"})
            self.assertEqual(err.exception.error_code, "preservation_failed")
        self.assertTrue(wt.is_dir())
        with self.assertRaises(InputError) as lock_err:
            self._spawn_worker("w-p03-clash", scope=["backend"])
        self.assertEqual(lock_err.exception.error_code, "write_scope_conflict")

        # Real abort succeeds -> manifest verified with staged, unstaged, and untracked binary SHA-256
        res = self.orch.abort({"operation_id": "ab-ok", "change_id": "w-p03", "mode": "cancel", "reason": "stop", "source_ref": "human:p2"})
        self.assertFalse(wt.exists())
        patch_path = Path(res["preserved_patch"])
        manifest_path = patch_path.parent / (patch_path.stem + ".bundle") / "manifest.json"
        self.assertTrue(manifest_path.is_file())
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        self.assertTrue(manifest["verified"])
        self.assertIsNotNone(manifest["staged_patch"])
        self.assertIsNotNone(manifest["unstaged_patch"])
        self.assertEqual(manifest["untracked_files"][0]["relative_path"], "backend/untracked_bin.png")
        self.assertEqual(manifest["untracked_files"][0]["sha256"], expected_sha)
        self.assertEqual(Path(manifest["untracked_files"][0]["path"]).read_bytes(), raw_bin)

    def test_p1_04_06_07_frozen_candidate_sha_detached_head_drift_and_crash_recovery(self):
        w = self._spawn_worker("w-p04", scope=["backend"])
        self._submit_and_accept(w, "backend/api.py", "VERSION = 2\n")
        wt = Path(w["lease"]["worktree_path"])

        # P1-04: Adding an extra commit after acceptance must fail with candidate_sha_mismatch
        (wt / "backend/extra.py").write_text("SNEAK = 1\n", encoding="utf-8")
        _git(wt, "add", "-A")
        _git(wt, "commit", "-m", "post-acceptance sneak")
        with self.assertRaises(InputError) as sha_err:
            self.orch.land({"operation_id": "land-sneak", "change_id": "w-p04", "source_ref": "human:p2"})
        self.assertEqual(sha_err.exception.error_code, "candidate_sha_mismatch")
        # Reset worktree back to the accepted frozen commit
        _git(wt, "reset", "--hard", "HEAD~1")

        # P1-07: Detached HEAD on target repo rejected
        orig_branch = git_worktree.current_branch(self.repo)
        orig_head = git_worktree.rev_parse(self.repo, "HEAD")
        _git(self.repo, "checkout", "--detach", "HEAD")
        with self.assertRaises(InputError) as det_err:
            self.orch.land({"operation_id": "land-det", "change_id": "w-p04", "source_ref": "human:p2"})
        self.assertEqual(det_err.exception.error_code, "detached_head")
        _git(self.repo, "checkout", orig_branch)

        # P1-07: Expected target HEAD drift rejected
        with self.assertRaises(InputError) as drift_err:
            self.orch.land({"operation_id": "land-drift", "change_id": "w-p04", "source_ref": "human:p2", "expected_target_head": "0" * 40})
        self.assertEqual(drift_err.exception.error_code, "target_head_drift")

        # P1-06: Normal land + idempotent replay returns identical commit without double merge
        landed1 = self.orch.land({"operation_id": "land-op-1", "change_id": "w-p04", "source_ref": "human:p2", "expected_target_head": orig_head})
        landed2 = self.orch.land({"operation_id": "land-op-1", "change_id": "w-p04", "source_ref": "human:p2", "expected_target_head": orig_head})
        self.assertTrue(landed2["replayed"])
        self.assertEqual(landed1["landed_commit"], landed2["landed_commit"])
        self.assertEqual(git_worktree.rev_parse(self.repo, "HEAD"), landed1["landed_commit"])

        # P0-04 / P1-06: Simulated crash after persisted landing reservation + Git merge (with exact trailers) recovers cleanly
        w2 = self._spawn_worker("w-p06", scope=["ui"])
        self._submit_and_accept(w2, "ui/view.txt", "TITLE = recovered\n")
        cand_sha = git_worktree.rev_parse(w2["lease"]["worktree_path"], "HEAD")
        rt_rec = Runtime(self.ledger)
        try:
            rt_rec.db.execute("BEGIN IMMEDIATE")
            l2 = lease_for_change(rt_rec.db, "w-p06")
            l2.update(status="landing", landing_meta={"operation_id": "land-recover-op", "candidate_sha": cand_sha, "target_branch": orig_branch, "changed_files": ["ui/view.txt"]})
            from apm.storage.swarm_store import put_lease
            put_lease(rt_rec.db, l2)
            rt_rec.db.commit()
        finally:
            rt_rec.close()
        pre_merge = git_worktree.merge_branch(self.repo, cand_sha, strategy="no-ff", message=f"feat: land w-p06\n\nAPM-Land-Op: land-recover-op\nAPM-Candidate-SHA: {cand_sha}")
        self.assertTrue(pre_merge["ok"])
        recovered = self.orch.land({"operation_id": "land-recover-op", "change_id": "w-p06", "source_ref": "human:p2"})
        self.assertEqual(recovered["landed_commit"], pre_merge["commit"])
        self.assertEqual(git_worktree.rev_parse(self.repo, "HEAD"), pre_merge["commit"])

    def test_p1_08_09_10_unified_cycle_reverse_unblocks_and_claim_gates(self):
        rt = Runtime(self.ledger)
        try:
            def mk(cid, **extra):
                ch = {
                    "id": cid, "project": "DemoHarden", "title": cid, "owner": "s1",
                    "next_action": "do", "source_ref": "human:p2", "write_root": str(self.repo),
                    "review_at": "2099-01-01T00:00:00Z",
                    "authorization": {"status": "approved", "ref": "human:p2", "scope": cid},
                    "criteria": [{"id": "c1", "expected": "ok", "required": True}],
                }
                ch.update(extra)
                return rt.apply({"operation_id": f"mk-{cid}", "action": "create", "change": ch})["change"]

            # Order intentionally puts downstream 'a-down' before prerequisite 'z-pre' to test P1-10 order independence
            down = mk("a-down")
            pre = mk("z-pre", unblocks="a-down")

            # P1-09: Creating task with both depends_on=['a-down'] and unblocks='a-down' must fail with dependency_cycle
            with self.assertRaises(InputError) as cyc:
                mk("cyc-node", depends_on=["a-down"], unblocks="a-down")
            self.assertEqual(cyc.exception.error_code, "dependency_cycle")

            # P1-10: snapshot() must report blocked_by=['z-pre'] on 'a-down' even though 'a-down' sorts before 'z-pre'
            snap = rt.snapshot()
            down_snap = next(c for c in snap["changes"] if c["id"] == "a-down")
            self.assertEqual(down_snap.get("blocked_by"), ["z-pre"])

            # P1-10: start blocked by reverse unblocks prerequisite!
            ident = {"provider": "p", "instance": "i", "session": "s1", "workspace": str(self.repo)}
            with self.assertRaises(InputError) as blk_start:
                rt.apply({"operation_id": "st-down", "action": "start", "change_id": "a-down", "expected_revision": down["revision"], "identity": ident})
            self.assertEqual(blk_start.exception.error_code, "dependency_blocked")

            # P1-10: pause -> resume --start also blocked by reverse unblocks prerequisite!
            paused = rt.apply({"operation_id": "p-down", "action": "pause", "change_id": "a-down", "expected_revision": down["revision"], "source_ref": "human:p2", "resume_condition": "wait"})["change"]
            with self.assertRaises(InputError) as blk_res:
                rt.apply({
                    "operation_id": "res-down", "action": "resume", "change_id": "a-down",
                    "expected_revision": paused["revision"], "source_ref": "human:p2", "source_kind": "human_record",
                    "pause_generation": paused["generation"], "evidence_ref": "ev", "verified_by": "qa",
                    "claim": True, "identity": ident,
                })
            self.assertEqual(blk_res.exception.error_code, "dependency_blocked")
        finally:
            rt.close()

        # P1-10: swarm spawn onto a paused existing change must be rejected with 'paused'
        with self.assertRaises(InputError) as blk_spawn:
            self.orch.spawn({"operation_id": "sp-paused", "change_id": "a-down", "platform": "worker-eng", "base_repo": str(self.repo), "write_scope": ["ui"]})
        self.assertEqual(blk_spawn.exception.error_code, "paused")

    def test_p1_13_budget_validation_and_watchdog_per_lease_isolation(self):
        # Invalid budget rejected on spawn
        with self.assertRaises(InputError) as bad_b:
            self._spawn_worker("w-bad-b", scope=["backend"], budget={"max_total_tokens": -5})
        self.assertEqual(bad_b.exception.error_code, "invalid_budget")
        with self.assertRaises(InputError) as bad_b2:
            self._spawn_worker("w-bad-b2", scope=["backend"], budget={"warn_ratio": 1.5})
        self.assertEqual(bad_b2.exception.error_code, "invalid_budget")

        # Two active leases: first raises unexpected error on get_status, second still scans cleanly!
        w1 = self._spawn_worker("w-iso-1", scope=["backend"])
        w2 = self._spawn_worker("w-iso-2", scope=["ui"])
        orig_get_status = self.bus.get_status

        def flaky_status(sk):
            if sk == w1["lease"]["session_key"]:
                raise RuntimeError("corrupt adapter payload")
            return orig_get_status(sk)

        self.bus.get_status = flaky_status
        tick = SwarmWatchdog(self.ledger, self.bus, clock=lambda: datetime(2026, 11, 26, 9, 0, tzinfo=timezone.utc)).tick()
        self.assertEqual(tick["checked"], 2)
        self.assertEqual(len(tick["diagnostics"]), 1)
        self.assertEqual(tick["diagnostics"][0]["change_id"], "w-iso-1")

    def test_p1_14_l3_rejects_stale_l2_after_refreeze(self):
        rt = Runtime(self.ledger)
        try:
            iss = create_issue(rt, {"project": "DemoHarden", "title": "bug 1"})
            b = create_batch(rt, {"project": "DemoHarden", "title": "Train", "issue_ids": [iss["id"]]})["batch"]
            record_batch_l1(rt, b["id"], {"issue_id": iss["id"], "passed": True, "summary": "ok", "commit": "c1"})
            frz = freeze_batch(rt, b["id"])["batch"]["frozen_candidate"]
            verify_batch_l2(rt, b["id"], {"passed": True, "review_verdict": "approved", "evidence_ref": "ev-r1.json", "candidate_digest": frz["digest"], "freeze_round": frz["round"]})
            # Tamper frozen_candidate.digest in DB to simulate stale L2 approval against new candidate
            row = json.loads(rt.db.execute("SELECT payload FROM batches WHERE id=?", (b["id"],)).fetchone()[0])
            row["frozen_candidate"]["digest"] = "different-digest"
            rt.db.execute("UPDATE batches SET payload=? WHERE id=?", (json.dumps(row), b["id"]))
            rt.db.commit()
            with self.assertRaises(InputError) as stale:
                release_batch_l3(rt, b["id"], {"release_version": "1.0.99", "passed": True, "evidence_ref": "smoke.json", "candidate_digest": "different-digest", "freeze_round": frz["round"]})
            self.assertEqual(stale.exception.error_code, "l2_gate_required")
        finally:
            rt.close()

    def test_p1_15_nonblocking_http_missions_read_during_slow_halt(self):
        cfg = load_config(self.ledger)
        cfg.worktree_root = self.worktrees
        token = "tok-p15"
        app = create_app(self.ledger, token, 8797, config=cfg)
        client = TestClient(app, base_url="http://127.0.0.1:8797")
        headers = {"Authorization": f"Bearer {token}"}

        def slow_halt(*a, **kw):
            time.sleep(0.35)
            return 200, {"ok": True, "stop_confirmed": True, "results": []}

        read_elapsed = []
        with patch("apm.api.swarm_routes.halt_mission", side_effect=slow_halt):
            t_halt = threading.Thread(target=lambda: client.post("/api/swarm/missions/mission-harden/halt", json={}, headers=headers))
            t_halt.start()
            time.sleep(0.05)
            t0 = time.monotonic()
            r = client.get("/api/swarm/missions", headers=headers)
            read_elapsed.append(time.monotonic() - t0)
            t_halt.join()
        self.assertEqual(r.status_code, 200)
        self.assertLess(read_elapsed[0], 0.25)


if __name__ == "__main__":
    unittest.main()
