"""Real behavioral tests for independent swarm_land slice verifier and watchdog circuit breakers."""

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

from apm.api.cli import main as cli_main
from apm.domain.errors import InputError, file_digest
from apm.executors import git_worktree
from apm.executors.slice_verifier import snapshot_protected_files
from apm.executors.swarm_orchestrator import SwarmOrchestrator
from apm.executors.watchdog import SwarmWatchdog
from apm.storage.ledger import Runtime
from apm.storage.swarm_store import get_lease, list_alerts
from tests.test_swarm_closed_loop import FakeBus, _init_git_repo


def _git(repo, *args):
    return subprocess.run(
        ["git", "-c", "safe.directory=*", "-C", str(repo), *args],
        check=True,
        capture_output=True,
        text=True,
    )


class AntiDriftGatesTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory(dir=os.environ.get("APM_TEST_TEMP"))
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.repo = self.root / "demo-repo"
        _init_git_repo(self.repo)
        # Add a baseline test/spec file that verifiers can protect against tampering
        (self.repo / "backend/test_contract.py").write_text(
            "import api\nassert api.VERSION == 2, f'expected 2 got {api.VERSION}'\nprint('CONTRACT_OK')\n",
            encoding="utf-8",
        )
        _git(self.repo, "add", ".")
        _git(self.repo, "commit", "-m", "add contract test")

        self.ledger = self.root / "ledger"
        self.worktrees = self.root / "worktrees"
        self.evidence = self.root / "evidence"
        self.evidence.mkdir()

        rt = Runtime(self.ledger, initialize=True)
        rt.apply({
            "operation_id": "reg-ad",
            "action": "register_project",
            "project": "DemoAntiDrift",
            "write_root": str(self.repo),
            "evidence_root": str(self.repo),
            "source_ref": "human:ad",
            "approval_ref": "human:ad",
        })
        rt.apply({
            "operation_id": "create-parent-ad",
            "action": "create",
            "change": {
                "id": "mission-ad",
                "project": "DemoAntiDrift",
                "title": "Anti-drift gate verification",
                "owner": "worker-ui:coord",
                "next_action": "coordinate",
                "source_ref": "human:ad",
                "write_root": str(self.repo),
                "evidence_root": str(self.evidence),
                "review_at": "2099-01-01T00:00:00Z",
                "authorization": {"status": "approved", "ref": "human:ad", "scope": "anti-drift"},
                "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            },
        })
        rt.close()
        self.bus = FakeBus()
        self.orch = SwarmOrchestrator(self.ledger, worktree_root=self.worktrees, bus_client=self.bus)

    def _spawn(self, task_id, *, scope=None, **extra):
        req = {
            "operation_id": f"sp-{task_id}",
            "parent_id": "mission-ad",
            "id": task_id,
            "project": "DemoAntiDrift",
            "title": f"Slice {task_id}",
            "platform": "worker-eng",
            "base_repo": str(self.repo),
            "role": "worker",
            "write_scope": scope or ["backend"],
            "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            "next_action": "work",
            "source_ref": "human:ad",
            "approval_ref": "human:ad",
            "evidence_root": str(self.evidence),
        }
        req.update(extra)
        return self.orch.spawn(req)

    def _commit_submit_accept(self, spawn_res, rel_file, content, *, suffix="v1"):
        wt = Path(spawn_res["lease"]["worktree_path"])
        (wt / rel_file).write_text(content, encoding="utf-8")
        _git(wt, "add", "-A")
        _git(wt, "commit", "-m", f"edit {rel_file} {suffix}")
        self._submit_accept_current(spawn_res, rel_file, suffix=suffix)

    def _submit_accept_current(self, spawn_res, rel_file, *, suffix="v1"):
        wt = Path(spawn_res["lease"]["worktree_path"])
        proof = self.evidence / f"{spawn_res['change']['id']}-{suffix}.json"
        proof.write_text('{"passed": true}', encoding="utf-8")
        art = wt / rel_file
        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", spawn_res["change"]["id"])
            run = spawn_res["run"]
            ident = {k: run[k] for k in ("provider", "instance", "session", "workspace")}
            rt.apply({
                "operation_id": f"sub-{ch['id']}-{suffix}",
                "action": "submit",
                "change_id": ch["id"],
                "expected_revision": ch["revision"],
                "identity": ident,
                "run_id": run["id"],
                "artifact": str(art),
                "receiver": "coord",
                "next_action": "accept",
                "validation_ref": str(proof),
                "handoff": {
                    "result": f"{ch['id']} {suffix}",
                    "validated_scope": "unit",
                    "blockers": [],
                    "receiver": "coord",
                    "next_action": "accept",
                    "artifacts": [{"path": str(art), "sha256": file_digest(art)}],
                },
            })
            ch = rt.get("changes", ch["id"])
            rt.apply({
                "operation_id": f"acc-{ch['id']}-{suffix}",
                "action": "record_acceptance",
                "change_id": ch["id"],
                "expected_revision": ch["revision"],
                "criterion_id": "c1",
                "status": "pass",
                "evidence_path": str(proof),
                "verifier": "qa",
                "source_ref": f"qa:{suffix}",
            })
        finally:
            rt.close()

    def test_swarm_land_verifier_pass_records_metadata_and_replay(self):
        cmd = [
            sys.executable,
            "-c",
            (
                "import os, sys; sys.path.insert(0, 'backend'); "
                "assert os.environ.get('APM_VERIFIER_READONLY') == '1'; "
                "import test_contract"
            ),
        ]
        w = self._spawn(
            "slice-v-pass",
            verifier={"command": cmd, "protected_files": ["backend/test_contract.py"], "timeout_seconds": 30},
        )
        expected_sha = file_digest(self.repo / "backend/test_contract.py")
        self.assertEqual(w["change"]["verifier"]["protected_files"], {"backend/test_contract.py": expected_sha})

        self._commit_submit_accept(w, "backend/api.py", "VERSION = 2\n")
        landed = self.orch.land({"operation_id": "op-land-vpass", "change_id": "slice-v-pass", "source_ref": "land:ok"})
        self.assertTrue(landed["ok"])
        self.assertEqual(landed["verifier"]["status"], "passed")
        self.assertEqual(landed["verifier"]["exit_code"], 0)
        self.assertEqual(landed["verifier"]["protected_files_checked"], 1)
        self.assertIn("CONTRACT_OK", landed["verifier"]["stdout_tail"])
        self.assertEqual(landed["lease"]["verifier_result"]["status"], "passed")
        self.assertEqual(landed["change"]["swarm"]["verifier_result"]["status"], "passed")
        self.assertEqual((self.repo / "backend/api.py").read_text(encoding="utf-8"), "VERSION = 2\n")

        # Event payload and idempotent replay both preserve verifier receipt
        rt = Runtime(self.ledger)
        try:
            row = rt.db.execute("SELECT payload FROM events WHERE id=? AND kind='swarm_land'", ("op-land-vpass",)).fetchone()
            self.assertIsNotNone(row)
            ev_payload = json.loads(row[0])
            self.assertEqual(ev_payload["result"]["verifier"]["status"], "passed")
        finally:
            rt.close()

        replayed = self.orch.land({"operation_id": "op-land-vpass", "change_id": "slice-v-pass", "source_ref": "land:ok"})
        self.assertTrue(replayed["replayed"])
        self.assertEqual(replayed["verifier"]["status"], "passed")

    def test_swarm_land_verifier_failure_blocks_merge_and_allows_retry_after_fix(self):
        cmd = f'"{sys.executable}" -c "import sys; sys.path.insert(0, \'backend\'); import test_contract"'
        w = self._spawn(
            "slice-v-fail",
            verifier={"command": cmd, "protected_files": ["backend/test_contract.py"], "timeout_seconds": 30},
        )
        head_before = git_worktree.rev_parse(self.repo, "HEAD")
        # Fake-pass candidate: VERSION = 999 fails independent contract verifier
        self._commit_submit_accept(w, "backend/api.py", "VERSION = 999\n", suffix="bad")

        with self.assertRaises(InputError) as err:
            self.orch.land({"operation_id": "op-land-vfail", "change_id": "slice-v-fail", "source_ref": "land:bad"})
        self.assertEqual(err.exception.error_code, "verifier_failed")
        self.assertIn("expected 2 got 999", str(err.exception))
        # Target repo untouched and lease stays active (not stuck in landing)
        self.assertEqual(git_worktree.rev_parse(self.repo, "HEAD"), head_before)
        wt = Path(w["lease"]["worktree_path"])
        self.assertTrue(wt.is_dir())
        rt = Runtime(self.ledger)
        try:
            lease = get_lease(rt.db, w["lease"]["id"])
            self.assertEqual(lease["status"], "active")
            # Rework, fix code, re-submit and re-accept
            ch = rt.get("changes", "slice-v-fail")
            reworked = rt.apply({
                "operation_id": "rework-vfail",
                "action": "rework",
                "change_id": "slice-v-fail",
                "expected_revision": ch["revision"],
                "source_ref": "qa:rework",
                "next_action": "fix VERSION to 2",
            })["change"]
            ident = {k: w["run"][k] for k in ("provider", "instance", "session", "workspace")}
            w["run"] = rt.apply({
                "operation_id": "restart-vfail",
                "action": "start",
                "change_id": "slice-v-fail",
                "expected_revision": reworked["revision"],
                "identity": ident,
            })["run"]
        finally:
            rt.close()

        self._commit_submit_accept(w, "backend/api.py", "VERSION = 2\n", suffix="fixed")
        landed = self.orch.land({"operation_id": "op-land-vfixed", "change_id": "slice-v-fail", "source_ref": "land:ok"})
        self.assertTrue(landed["ok"])
        self.assertEqual(landed["verifier"]["status"], "passed")
        self.assertEqual((self.repo / "backend/api.py").read_text(encoding="utf-8"), "VERSION = 2\n")

    def test_swarm_land_verifier_tampered_and_missing_protected_file_blocks_before_exec(self):
        marker = self.root / "verifier-should-not-run.txt"
        cmd = [sys.executable, "-c", f"from pathlib import Path; Path({str(marker)!r}).write_text('ran')"]
        w = self._spawn(
            "slice-v-tamper",
            verifier={"command": cmd, "protected_files": ["backend/test_contract.py"], "timeout_seconds": 30},
        )
        head_before = git_worktree.rev_parse(self.repo, "HEAD")
        wt = Path(w["lease"]["worktree_path"])
        # Worker tampers with the protected test file to fake a pass!
        (wt / "backend/test_contract.py").write_text("print('FAKE_PASS')\n", encoding="utf-8")
        self._commit_submit_accept(w, "backend/api.py", "VERSION = 999\n", suffix="tamper")

        with self.assertRaises(InputError) as err:
            self.orch.land({"operation_id": "op-tamper", "change_id": "slice-v-tamper", "source_ref": "land:tamper"})
        self.assertEqual(err.exception.error_code, "verifier_tampered")
        self.assertFalse(marker.exists(), "Verifier command must NOT execute when protected_files is tampered")
        self.assertEqual(git_worktree.rev_parse(self.repo, "HEAD"), head_before)

        # Deleting a protected file also trips verifier_tampered
        (wt / "backend/test_contract.py").unlink()
        _git(wt, "add", "-A")
        _git(wt, "commit", "-m", "delete protected file")
        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", "slice-v-tamper")
            reworked = rt.apply({
                "operation_id": "rework-del",
                "action": "rework",
                "change_id": "slice-v-tamper",
                "expected_revision": ch["revision"],
                "source_ref": "qa:rework",
                "next_action": "check",
            })["change"]
            ident = {k: w["run"][k] for k in ("provider", "instance", "session", "workspace")}
            w["run"] = rt.apply({
                "operation_id": "restart-del",
                "action": "start",
                "change_id": "slice-v-tamper",
                "expected_revision": reworked["revision"],
                "identity": ident,
            })["run"]
        finally:
            rt.close()
        self._submit_accept_current(w, "backend/api.py", suffix="deleted")
        with self.assertRaises(InputError) as del_err:
            self.orch.land({"operation_id": "op-tamper-del", "change_id": "slice-v-tamper", "source_ref": "land:del"})
        self.assertEqual(del_err.exception.error_code, "verifier_tampered")
        self.assertFalse(marker.exists())

    def test_swarm_land_verifier_timeout_blocks_merge(self):
        cmd = [sys.executable, "-c", "import sys, time; print('hanging-now', flush=True); time.sleep(5)"]
        w = self._spawn(
            "slice-v-timeout",
            verifier={"command": cmd, "timeout_seconds": 0.4},
        )
        head_before = git_worktree.rev_parse(self.repo, "HEAD")
        self._commit_submit_accept(w, "backend/api.py", "VERSION = 2\n")

        with self.assertRaises(InputError) as err:
            self.orch.land({"operation_id": "op-timeout", "change_id": "slice-v-timeout", "source_ref": "land:timeout"})
        self.assertEqual(err.exception.error_code, "verifier_timeout")
        self.assertIn("hanging-now", str(err.exception))
        self.assertEqual(git_worktree.rev_parse(self.repo, "HEAD"), head_before)

    def test_swarm_land_without_verifier_remains_unchanged(self):
        w = self._spawn("slice-no-verifier")
        self.assertNotIn("verifier", w["change"])
        self._commit_submit_accept(w, "backend/api.py", "VERSION = 2\n")
        landed = self.orch.land({"operation_id": "op-plain", "change_id": "slice-no-verifier", "source_ref": "land:plain"})
        self.assertTrue(landed["ok"])
        self.assertNotIn("verifier", landed)
        self.assertNotIn("verifier_result", landed["lease"])
        self.assertEqual((self.repo / "backend/api.py").read_text(encoding="utf-8"), "VERSION = 2\n")

    def test_store_create_set_verifier_and_cli_entries(self):
        rt = Runtime(self.ledger)
        try:
            # Create with protected_files list computes SHA-256 automatically
            created = rt.apply({
                "operation_id": "op-create-v",
                "action": "create",
                "change": {
                    "id": "ch-with-v",
                    "project": "DemoAntiDrift",
                    "title": "Store verifier test",
                    "owner": "worker-eng:1",
                    "next_action": "work",
                    "source_ref": "human:ad",
                    "write_root": str(self.repo),
                    "review_at": "2099-01-01T00:00:00Z",
                    "authorization": {"status": "approved", "ref": "human:ad", "scope": "v"},
                    "criteria": [{"id": "c1", "expected": "ok", "required": True}],
                    "verifier": {"command": "echo ok", "protected_files": ["backend/test_contract.py"], "timeout_seconds": 60},
                },
            })["change"]
            expected_map = snapshot_protected_files(self.repo, ["backend/test_contract.py"])
            self.assertEqual(created["verifier"]["protected_files"], expected_map)

            # set_verifier updates and clears verifier cleanly
            updated = rt.apply({
                "operation_id": "op-set-v",
                "action": "set_verifier",
                "change_id": "ch-with-v",
                "expected_revision": created["revision"],
                "verifier": {"command": "echo v2", "protected_files": expected_map, "timeout_seconds": 45},
            })["change"]
            self.assertEqual(updated["verifier"]["command"], "echo v2")
            self.assertEqual(updated["verifier"]["timeout_seconds"], 45)

            cleared = rt.apply({
                "operation_id": "op-clear-v",
                "action": "set_verifier",
                "change_id": "ch-with-v",
                "expected_revision": updated["revision"],
                "verifier": None,
            })["change"]
            self.assertNotIn("verifier", cleared)

            # Invalid verifier inputs fail cleanly
            with self.assertRaises(InputError) as bad_v:
                rt.apply({
                    "operation_id": "op-bad-v",
                    "action": "set_verifier",
                    "change_id": "ch-with-v",
                    "expected_revision": cleared["revision"],
                    "verifier": {"command": ""},
                })
            self.assertEqual(bad_v.exception.error_code, "invalid_verifier")

            with self.assertRaises(InputError) as miss_v:
                rt.apply({
                    "operation_id": "op-miss-v",
                    "action": "set_verifier",
                    "change_id": "ch-with-v",
                    "expected_revision": cleared["revision"],
                    "verifier": {"command": "echo ok", "protected_files": ["backend/nonexistent.py"]},
                })
            self.assertEqual(miss_v.exception.error_code, "verifier_protected_missing")
        finally:
            rt.close()

        # CLI swarm-spawn forwards verifier + budget circuit breaker flags
        conn_path = self.ledger / "connection.json"
        conn_path.write_text(json.dumps({"url": "http://127.0.0.1:18799", "token": "tok", "root": str(self.ledger)}), encoding="utf-8")
        captured = []

        def fake_call(conn, route, body=None, method=None):
            captured.append((route, body))
            return {"ok": True}

        buf = io.StringIO()
        argv = [
            "apm", "--connection", str(conn_path), "swarm-spawn",
            "--parent", "mission-ad", "--id", "cli-slice-1", "--project", "DemoAntiDrift",
            "--title", "CLI Verifier Slice", "--platform", "worker-eng",
            "--base-repo", str(self.repo), "--write-scope", "backend",
            "--criterion", "passes contract", "--next", "implement",
            "--source", "human:ad", "--approval", "human:ad",
            "--max-tokens", "5000", "--budget-auto-stop", "--max-consecutive-failures", "3",
            "--verifier-cmd", "python -m unittest", "--verifier-protect", "backend/test_contract.py",
            "--verifier-timeout", "90",
        ]
        with patch.object(sys, "argv", argv), patch("sys.stdout", buf):
            rc = cli_main(caller=fake_call)
        self.assertEqual(rc, 0)
        sent_body = captured[-1][1]
        self.assertEqual(sent_body["budget"], {"max_total_tokens": 5000, "auto_stop": True, "max_consecutive_failures": 3})
        self.assertEqual(
            sent_body["verifier"],
            {"command": "python -m unittest", "protected_files": ["backend/test_contract.py"], "timeout_seconds": 90},
        )

        # CLI `create` also forwards verifier flags cleanly
        create_captured = []

        def fake_create_call(conn, route, body=None, method=None):
            if route == "/api/overview":
                return {"project_root": str(self.repo), "changes": [], "runs": [], "observations_needing_correlation": []}
            create_captured.append((route, body))
            return {"ok": True, "change": body.get("change")}

        buf2 = io.StringIO()
        argv_create = [
            "apm", "--connection", str(conn_path), "create",
            "--id", "cli-create-v1", "--project", "DemoAntiDrift",
            "--title", "CLI Create Verifier", "--next", "work",
            "--source", "human:ad", "--approval", "human:ad",
            "--criterion", "passes verifier",
            "--verifier-cmd", "python -m unittest",
            "--verifier-protect", "backend/test_contract.py",
            "--verifier-timeout", "75",
        ]
        with patch.object(sys, "argv", argv_create), patch("sys.stdout", buf2):
            rc2 = cli_main(caller=fake_create_call)
        self.assertEqual(rc2, 0)
        self.assertEqual(
            create_captured[-1][1]["change"]["verifier"],
            {"command": "python -m unittest", "protected_files": ["backend/test_contract.py"], "timeout_seconds": 75},
        )

    def test_watchdog_per_task_budget_auto_stop_and_legacy_default(self):
        t0 = datetime(2026, 12, 8, 10, 0, 0, tzinfo=timezone.utc)
        # Worker A: explicit budget.auto_stop=True under default auto_stop_on_budget=False -> MUST stop!
        wa = self._spawn("wd-auto-on", scope=["backend"], budget={"max_total_tokens": 5000, "auto_stop": True})
        # Worker B: no budget.auto_stop under default auto_stop_on_budget=False -> read-only alert only!
        wb = self._spawn("wd-auto-default", scope=["ui"], budget={"max_total_tokens": 5000})

        wt_a = Path(wa["lease"]["worktree_path"])
        dirty_file = wt_a / "backend/wip_forensics.txt"
        dirty_file.write_text("KEEP_THIS_FOR_FORENSICS\n", encoding="utf-8")

        for w in (wa, wb):
            sk = w["lease"]["session_key"]
            self.bus.statuses[sk] = {"status": "running", "lastEventAt": t0.isoformat()}
            self.bus.telemetries[sk] = ({"ok": True, "overview": {"totals": {"totalTokens": 6000}}}, '"et-6k"')

        wd = SwarmWatchdog(self.ledger, self.bus, clock=lambda: t0)  # auto_stop_on_budget defaults to False
        res = wd.tick()
        self.assertEqual(len([a for a in res["alerts"] if a["kind"] == "budget_exceeded"]), 2)

        interrupted_keys = [x["sessionKey"] for x in self.bus.interrupted if x["mode"] == "emergency_stop"]
        self.assertIn(wa["lease"]["session_key"], interrupted_keys)
        self.assertNotIn(wb["lease"]["session_key"], interrupted_keys)

        rt = Runtime(self.ledger)
        try:
            ch_a = rt.get("changes", "wd-auto-on")
            ch_b = rt.get("changes", "wd-auto-default")
            self.assertEqual(ch_a["state"], "paused")
            self.assertEqual(ch_a["pause_source"], "watchdog:budget_exceeded")
            self.assertEqual(ch_b["state"], "active")
            self.assertEqual(get_lease(rt.db, wa["lease"]["id"])["abort_mode"], "budget_exceeded")
        finally:
            rt.close()

        # HARD SAFETY RULE: worktree and dirty forensics file MUST remain untouched!
        self.assertTrue(wt_a.is_dir())
        self.assertEqual(dirty_file.read_text(encoding="utf-8"), "KEEP_THIS_FOR_FORENSICS\n")

        # Worker B with explicit auto_stop=False stays read-only even when global auto_stop_on_budget=True
        rt = Runtime(self.ledger)
        try:
            ch_b = rt.get("changes", "wd-auto-default")
            ch_b["budget"]["auto_stop"] = False
            rt.put("changes", ch_b)
            rt.db.commit()
        finally:
            rt.close()
        wd_global = SwarmWatchdog(self.ledger, self.bus, clock=lambda: t0, auto_stop_on_budget=True)
        wd_global.tick()
        self.assertNotIn(wb["lease"]["session_key"], [x["sessionKey"] for x in self.bus.interrupted])

    def test_watchdog_consecutive_failure_breaker_pauses_stops_and_preserves_worktree(self):
        t0 = datetime(2026, 12, 8, 11, 0, 0, tzinfo=timezone.utc)
        # Validate invalid budget values are rejected cleanly
        with self.assertRaises(InputError) as bad_f:
            self._spawn("wd-bad-fail", scope=["backend"], budget={"max_consecutive_failures": 0})
        self.assertEqual(bad_f.exception.error_code, "invalid_budget")
        with self.assertRaises(InputError) as bad_a:
            self._spawn("wd-bad-auto", scope=["backend"], budget={"auto_stop": "yes"})
        self.assertEqual(bad_a.exception.error_code, "invalid_budget")

        w = self._spawn("wd-fail-brk", scope=["backend"], budget={"max_consecutive_failures": 3})
        sk = w["lease"]["session_key"]
        wt = Path(w["lease"]["worktree_path"])
        # Create both modified tracked file and untracked forensics file in worktree
        (wt / "backend/api.py").write_text("VERSION = 'wip-debug'\n", encoding="utf-8")
        untracked = wt / "backend/forensics.log"
        untracked.write_text("stack trace line 1\n", encoding="utf-8")

        self.bus.statuses[sk] = {"status": "running", "lastEventAt": t0.isoformat()}
        wd = SwarmWatchdog(self.ledger, self.bus, clock=lambda: t0)

        ident = {k: w["run"][k] for k in ("provider", "instance", "session", "workspace")}

        def record_fail(idx):
            rt = Runtime(self.ledger)
            try:
                ch = rt.get("changes", "wd-fail-brk")
                rt.apply({
                    "operation_id": f"fail-{idx}",
                    "action": "report_failure",
                    "change_id": "wd-fail-brk",
                    "expected_revision": ch["revision"],
                    "identity": ident,
                    "run_id": w["run"]["id"],
                    "summary": f"attempt {idx} failed",
                    "next_action": "retry",
                    "waiting_on": "debug",
                    "next_owner": sk,
                    "source_ref": f"run:fail-{idx}",
                    "failure_layer": "execution",
                })
            finally:
                rt.close()

        # 2 failures + 1 progress resets streak; then 2 more failures still below threshold 3
        record_fail(1)
        record_fail(2)
        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", "wd-fail-brk")
            rt.apply({
                "operation_id": "prog-reset",
                "action": "progress",
                "change_id": "wd-fail-brk",
                "expected_revision": ch["revision"],
                "identity": ident,
                "run_id": w["run"]["id"],
                "summary": "recovered once",
                "next_action": "continue",
            })
        finally:
            rt.close()
        record_fail(3)
        record_fail(4)
        wd.tick()
        self.assertEqual(self.bus.interrupted, [])

        # 3rd consecutive failure trips failure_breaker!
        record_fail(5)
        res = wd.tick()
        breaker_alerts = [a for a in res["alerts"] if a["kind"] == "failure_breaker"]
        self.assertEqual(len(breaker_alerts), 1)
        self.assertEqual(breaker_alerts[0]["severity"], "critical")

        self.assertTrue(
            any(
                x["sessionKey"] == sk and x["mode"] == "emergency_stop" and x["reason"] == "consecutive_failures_exceeded"
                for x in self.bus.interrupted
            )
        )

        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", "wd-fail-brk")
            self.assertEqual(ch["state"], "paused")
            self.assertEqual(ch["pause_source"], "watchdog:failure_breaker")
            self.assertIn("3/3", ch["resume_condition"])
            self.assertGreater(ch["generation"], 1)
            lease = get_lease(rt.db, w["lease"]["id"])
            self.assertEqual(lease["abort_mode"], "failure_breaker")
            self.assertEqual(lease["status"], "aborted")
            self.assertTrue(lease["stop_confirmed"])
            all_alerts = list_alerts(rt.db)["alerts"]
            self.assertTrue(any(a["kind"] == "failure_breaker" and a["severity"] == "critical" for a in all_alerts))
        finally:
            rt.close()

        # HARD SAFETY RULE: Watchdog MUST NEVER git checkout / git clean / delete worktree!
        self.assertTrue(wt.is_dir())
        self.assertEqual((wt / "backend/api.py").read_text(encoding="utf-8"), "VERSION = 'wip-debug'\n")
        self.assertTrue(untracked.is_file())
        self.assertEqual(untracked.read_text(encoding="utf-8"), "stack trace line 1\n")

    def test_watchdog_failure_breaker_unconfirmed_stop_keeps_stop_pending_and_worktree(self):
        t0 = datetime(2026, 12, 8, 12, 0, 0, tzinfo=timezone.utc)
        w = self._spawn("wd-fail-qonly", scope=["ui"], budget={"max_consecutive_failures": 2})
        sk = w["lease"]["session_key"]
        wt = Path(w["lease"]["worktree_path"])
        (wt / "ui/view.txt").write_text("KEEP_DIRTY\n", encoding="utf-8")
        self.bus.statuses[sk] = {"status": "running", "lastEventAt": t0.isoformat()}
        self.bus.telemetries[sk] = ({"ok": True, "alerts": [{"code": "turn_aborted"}]}, '"et-ab1"')
        self.bus.interrupt = lambda *a, **kw: {"ok": True, "stopped": False, "effective": "queue_only"}

        wd = SwarmWatchdog(self.ledger, self.bus, clock=lambda: t0)
        wd.tick()  # turn_aborted_count = 1
        self.bus.telemetries[sk] = ({"ok": True, "alerts": [{"code": "turn_aborted"}]}, '"et-ab2"')
        res = wd.tick()  # turn_aborted_count = 2 -> trips failure_breaker

        self.assertTrue(any(a["kind"] == "failure_breaker" and a["severity"] == "critical" for a in res["alerts"]))
        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", "wd-fail-qonly")
            self.assertEqual(ch["state"], "paused")
            self.assertEqual(ch["pause_source"], "watchdog:failure_breaker")
            lease = get_lease(rt.db, w["lease"]["id"])
            self.assertEqual(lease["status"], "stop_pending")
            self.assertEqual(lease["abort_mode"], "failure_breaker")
        finally:
            rt.close()
        self.assertEqual((wt / "ui/view.txt").read_text(encoding="utf-8"), "KEEP_DIRTY\n")


if __name__ == "__main__":
    unittest.main()
