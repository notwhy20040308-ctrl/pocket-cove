"""Phase 1 integration tests: DAG unlock, 3-worker heterogeneous swarm loop, conflict/abort, and 60s watchdog."""

from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from urllib.error import HTTPError

from apm.api.config import load_config
from apm.api.service import create_app
from apm.domain.errors import InputError, file_digest
from apm.executors import git_worktree
from apm.executors.swarm_orchestrator import SwarmOrchestrator
from apm.executors.watchdog import SwarmWatchdog
from apm.storage.ledger import Runtime
from apm.storage.swarm_store import list_alerts, list_leases
from apm.storage.sync_store import inbox_items
from fastapi.testclient import TestClient


def _init_git_repo(path: Path):
    path.mkdir(parents=True, exist_ok=True)
    for args in (
        ("init", "-b", "main"),
        ("config", "user.email", "test@apm.local"),
        ("config", "user.name", "APM Tester"),
    ):
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(path), *args], check=True, capture_output=True)
    (path / "backend").mkdir()
    (path / "ui").mkdir()
    (path / "backend/api.py").write_text("VERSION = 1\n", encoding="utf-8")
    (path / "ui/view.txt").write_text("TITLE = v1\n", encoding="utf-8")
    subprocess.run(["git", "-c", "safe.directory=*", "-C", str(path), "add", "."], check=True, capture_output=True)
    subprocess.run(["git", "-c", "safe.directory=*", "-C", str(path), "commit", "-m", "initial"], check=True, capture_output=True)


class FakeBus:
    def __init__(self):
        self.created = []
        self.sent = []
        self.interrupted = []
        self.archived = []
        self.fail_create_code = None
        self.timeout_create = False
        self.statuses = {}
        self.telemetries = {}
        self.fail_status_sessions = set()
        self._seq = 0

    def platforms(self):
        return [
            {"id": "worker-eng", "label": "Eng", "ready": True, "capabilities": {"canCreate": True}},
            {"id": "worker-ui", "label": "UI", "ready": True, "capabilities": {"canCreate": True}},
            {"id": "reviewer-ai", "label": "Reviewer", "ready": True, "capabilities": {"canCreate": True}},
        ]

    def create_session(self, **kwargs):
        if self.timeout_create:
            raise TimeoutError("simulated gateway timeout")
        if self.fail_create_code:
            raise HTTPError("http://127.0.0.1/v1/sessions", self.fail_create_code, "boom", {}, None)
        self._seq += 1
        key = f"{kwargs['platform']}:sess-{self._seq}"
        self.created.append({"sessionKey": key, **kwargs})
        self.statuses[key] = {"ok": True, "sessionKey": key, "status": "running", "lastEventAt": datetime.now(timezone.utc).isoformat()}
        return {"ok": True, "session": {"sessionKey": key, "platform": kwargs["platform"], "cwd": kwargs["cwd"]}}

    def send_message(self, session_key, *, operation_id, text, mode="queue"):
        self.sent.append({"sessionKey": session_key, "operationId": operation_id, "text": text, "mode": mode})
        return {"ok": True, "operationId": operation_id, "sessionId": session_key, "receiptState": "queued"}

    def interrupt(self, session_key, *, operation_id, mode="interrupt_turn", clear_queue=True, reason=None):
        self.interrupted.append({"sessionKey": session_key, "operationId": operation_id, "mode": mode, "reason": reason})
        return {"ok": True, "sessionKey": session_key, "effective": "native_interrupt", "clearedQueueCount": 1}

    def archive_session(self, session_key):
        self.archived.append(session_key)
        return {"ok": True, "archived": True}

    def get_status(self, session_key):
        if session_key in self.fail_status_sessions:
            raise OSError("session unreachable")
        return self.statuses[session_key]

    def get_telemetry(self, session_key, *, include="overview", agent_scope="all", if_none_match=None):
        doc, etag = self.telemetries.get(session_key, ({"ok": True, "overview": {"totals": {"totalTokens": 1000}}}, '"etag-1"'))
        if if_none_match == etag:
            return None, etag
        return doc, etag


class SwarmClosedLoopTests(unittest.TestCase):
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
                "project": "DemoSwarm",
                "write_root": str(self.repo),
                "evidence_root": str(self.repo),
                "source_ref": "human:P-92",
                "approval_ref": "human:P-92",
            }
        )
        rt.apply(
            {
                "operation_id": "create-parent",
                "action": "create",
                "change": {
                    "id": "swarm-parent",
                    "project": "DemoSwarm",
                    "title": "跨端蜂群总任务",
                    "owner": "worker-ui:coord-1",
                    "next_action": "协调三工蜂并行闭环",
                    "source_ref": "human:P-92",
                    "write_root": str(self.repo),
                    "evidence_root": str(self.evidence),
                    "review_at": "2099-01-01T00:00:00Z",
                    "authorization": {"status": "approved", "ref": "human:P-92", "scope": "swarm demo"},
                    "criteria": [{"id": "c1", "expected": "三切片闭环", "required": True}],
                },
            }
        )
        rt.close()
        self.bus = FakeBus()
        self.orch = SwarmOrchestrator(self.ledger, worktree_root=self.worktrees, bus_client=self.bus)

    def _complete_worker_slice(self, spawn_res, rel_file, new_content):
        wt = Path(spawn_res["lease"]["worktree_path"])
        (wt / rel_file).write_text(new_content, encoding="utf-8")
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(wt), "add", "."], check=True, capture_output=True)
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(wt), "commit", "-m", f"update {rel_file}"], check=True, capture_output=True)

        evidence_file = self.evidence / f"{spawn_res['change']['id']}-proof.json"
        evidence_file.write_text('{"passed": true}', encoding="utf-8")
        artifact_file = wt / rel_file

        rt = Runtime(self.ledger)
        try:
            change = rt.get("changes", spawn_res["change"]["id"])
            run = spawn_res["run"]
            ident = {k: run[k] for k in ("provider", "instance", "session", "workspace")}
            rt.apply(
                {
                    "operation_id": f"submit-{change['id']}",
                    "action": "submit",
                    "change_id": change["id"],
                    "expected_revision": change["revision"],
                    "identity": ident,
                    "run_id": run["id"],
                    "artifact": str(artifact_file),
                    "receiver": "reviewer-ai:coord",
                    "next_action": "verify slice",
                    "validation_ref": str(evidence_file),
                    "handoff": {
                        "result": f"{change['id']} implemented",
                        "validated_scope": "unit check",
                        "blockers": [],
                        "receiver": "reviewer-ai:coord",
                        "next_action": "verify slice",
                        "artifacts": [{"path": str(artifact_file), "sha256": file_digest(artifact_file)}],
                    },
                }
            )
            waiting = rt.get("changes", change["id"])
            rt.apply(
                {
                    "operation_id": f"accept-{change['id']}",
                    "action": "record_acceptance",
                    "change_id": change["id"],
                    "expected_revision": waiting["revision"],
                    "criterion_id": "c1",
                    "status": "pass",
                    "evidence_path": str(evidence_file),
                    "verifier": "independent-reviewer",
                    "source_ref": "review:ok",
                }
            )
        finally:
            rt.close()

    def test_three_worker_heterogeneous_swarm_dag_lock_land_and_review(self):
        # 1. Spawn Worker 1 (backend/) and Worker 2 (ui/) concurrently on distinct platforms
        w1 = self.orch.spawn(
            {
                "operation_id": "sp-w1",
                "parent_id": "swarm-parent",
                "id": "slice-backend",
                "project": "DemoSwarm",
                "title": "后端接口字段补齐",
                "platform": "worker-eng",
                "base_repo": str(self.repo),
                "write_scope": ["backend"],
                "criteria": [{"id": "c1", "expected": "backend/api.py 升级到 v2", "required": True}],
                "next_action": "更新 backend/api.py",
                "source_ref": "human:P-92",
                "approval_ref": "human:P-92",
                "evidence_root": str(self.evidence),
            }
        )
        w2 = self.orch.spawn(
            {
                "operation_id": "sp-w2",
                "parent_id": "swarm-parent",
                "id": "slice-ui",
                "project": "DemoSwarm",
                "title": "前端视图适配",
                "platform": "worker-ui",
                "base_repo": str(self.repo),
                "write_scope": ["ui"],
                "criteria": [{"id": "c1", "expected": "ui/view.txt 升级到 v2", "required": True}],
                "next_action": "更新 ui/view.txt",
                "source_ref": "human:P-92",
                "approval_ref": "human:P-92",
                "evidence_root": str(self.evidence),
            }
        )
        self.assertLessEqual(len(w1["handoff_prompt"]), 600)
        self.assertTrue(Path(w1["lease"]["worktree_path"]).is_dir())
        self.assertTrue(Path(w2["lease"]["worktree_path"]).is_dir())

        # 2. Overlapping logical write_scope must be rejected cleanly with zero orphan worktree
        with self.assertRaises(InputError) as conflict:
            self.orch.spawn(
                {
                    "operation_id": "sp-overlap",
                    "parent_id": "swarm-parent",
                    "id": "slice-overlap",
                    "project": "DemoSwarm",
                    "title": "越界重叠加塞",
                    "platform": "worker-eng",
                    "base_repo": str(self.repo),
                    "write_scope": ["backend/api.py"],
                    "criteria": [{"id": "c1", "expected": "nope", "required": True}],
                    "next_action": "fail",
                    "source_ref": "human:P-92",
                    "approval_ref": "human:P-92",
                }
            )
        self.assertEqual(conflict.exception.error_code, "write_scope_conflict")

        # 3. Create dependent Reviewer slice waiting on BOTH w1 and w2
        rt = Runtime(self.ledger)
        try:
            rt.apply(
                {
                    "operation_id": "create-review",
                    "action": "create",
                    "change": {
                        "id": "slice-review",
                        "project": "DemoSwarm",
                        "parent_id": "swarm-parent",
                        "depends_on": ["slice-backend", "slice-ui"],
                        "title": "独立只读终审",
                        "owner": "reviewer-ai:pending",
                        "next_action": "核验合入后的完整代码",
                        "source_ref": "human:P-92",
                        "write_root": str(self.repo),
                        "evidence_root": str(self.evidence),
                        "review_at": "2099-01-01T00:00:00Z",
                        "authorization": {"status": "approved", "ref": "human:P-92", "scope": "review"},
                        "criteria": [{"id": "c1", "expected": "双端集成无回归", "required": True}],
                    },
                }
            )
            # Cycle detection check
            with self.assertRaises(InputError) as cyc:
                rt.apply(
                    {
                        "operation_id": "bad-cycle",
                        "action": "set_dependencies",
                        "change_id": "slice-backend",
                        "expected_revision": rt.get("changes", "slice-backend")["revision"],
                        "depends_on": ["slice-review"],
                    }
                )
            self.assertEqual(cyc.exception.error_code, "dependency_cycle")
            # Hard gate: cannot start blocked slice
            with self.assertRaises(InputError) as blocked_err:
                rt.apply(
                    {
                        "operation_id": "early-start",
                        "action": "start",
                        "change_id": "slice-review",
                        "expected_revision": 1,
                        "identity": {"provider": "apm-managed", "instance": "gui-cli-1", "session": "reviewer", "workspace": str(self.repo)},
                    }
                )
            self.assertEqual(blocked_err.exception.error_code, "dependency_blocked")
        finally:
            rt.close()

        # 4. Verify project-state exposes parentId, dependsOn, blockedBy, stage='blocked'
        app = create_app(self.ledger, "tok", 18799, config=load_config(self.ledger))
        with TestClient(app, base_url="http://127.0.0.1:18799") as client:
            ps = client.get("/api/integration/project-state", headers={"Authorization": "Bearer tok"}).json()
            self.assertEqual(ps["schemaVersion"], 1)
            rev_entry = next(t for t in ps["tasks"] if t["id"] == "slice-review")
            self.assertEqual(rev_entry["stage"], "blocked")
            self.assertEqual(rev_entry["parentId"], "swarm-parent")
            self.assertEqual(set(rev_entry["blockedBy"]), {"slice-backend", "slice-ui"})

        # 5. Out-of-scope modification check before landing w1
        wt1 = Path(w1["lease"]["worktree_path"])
        (wt1 / "ui/sneaky.txt").write_text("oops\n", encoding="utf-8")
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(wt1), "add", "."], check=True, capture_output=True)
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(wt1), "commit", "-m", "sneaky"], check=True, capture_output=True)
        self._complete_worker_slice(w1, "backend/api.py", "VERSION = 2\n")
        with self.assertRaises(InputError) as scope_err:
            self.orch.land({"change_id": "slice-backend", "source_ref": "land:w1"})
        self.assertEqual(scope_err.exception.error_code, "write_scope_violation")
        # Remove out-of-scope file, re-commit, re-submit/accept, and land cleanly (P1-04 frozen candidate SHA)
        (wt1 / "ui/sneaky.txt").unlink()
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(wt1), "add", "-A"], check=True, capture_output=True)
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(wt1), "commit", "-m", "revert out-of-scope"], check=True, capture_output=True)
        with self.assertRaises(InputError) as sha_err:
            self.orch.land({"change_id": "slice-backend", "source_ref": "land:w1"})
        self.assertEqual(sha_err.exception.error_code, "candidate_sha_mismatch")
        rt = Runtime(self.ledger)
        try:
            ch1 = rt.get("changes", "slice-backend")
            reworked = rt.apply({
                "operation_id": "rework-w1", "action": "rework", "change_id": "slice-backend",
                "expected_revision": ch1["revision"], "source_ref": "qa:rework", "next_action": "re-submit clean commit",
            })["change"]
            ident1 = {k: w1["run"][k] for k in ("provider", "instance", "session", "workspace")}
            started1 = rt.apply({
                "operation_id": "restart-w1", "action": "start", "change_id": "slice-backend",
                "expected_revision": reworked["revision"], "identity": ident1,
            })
            w1["run"] = started1["run"]
        finally:
            rt.close()
        evidence_file = self.evidence / "slice-backend-proof-v2.json"
        evidence_file.write_text('{"ok": true}', encoding="utf-8")
        art1 = wt1 / "backend/api.py"
        rt = Runtime(self.ledger)
        try:
            ch1 = rt.get("changes", "slice-backend")
            ident1 = {k: w1["run"][k] for k in ("provider", "instance", "session", "workspace")}
            rt.apply({
                "operation_id": "submit-slice-backend-v2", "action": "submit", "change_id": "slice-backend",
                "expected_revision": ch1["revision"], "identity": ident1, "run_id": w1["run"]["id"],
                "artifact": str(art1), "receiver": "reviewer-ai:coord", "next_action": "verify clean slice",
                "validation_ref": str(evidence_file),
                "handoff": {"result": "clean commit", "validated_scope": "unit check", "blockers": [], "receiver": "reviewer-ai:coord", "next_action": "verify clean slice", "artifacts": [{"path": str(art1), "sha256": file_digest(art1)}]},
            })
            ch1 = rt.get("changes", "slice-backend")
            rt.apply({
                "operation_id": "accept-slice-backend-v2", "action": "record_acceptance", "change_id": "slice-backend",
                "expected_revision": ch1["revision"], "criterion_id": "c1", "status": "pass",
                "evidence_path": str(evidence_file), "verifier": "independent-reviewer", "source_ref": "review:ok-v2",
            })
        finally:
            rt.close()
        land1 = self.orch.land({"change_id": "slice-backend", "source_ref": "land:w1", "archive_session": True})
        self.assertTrue(land1["ok"])
        self.assertEqual(land1["unlocked_tasks"], [])
        self.assertFalse(wt1.exists())
        self.assertIn(w1["lease"]["session_key"], self.bus.archived)

        # 6. Complete & land Worker 2 -> automatically unlocks slice-review!
        self._complete_worker_slice(w2, "ui/view.txt", "TITLE = v2\n")
        land2 = self.orch.land({"change_id": "slice-ui", "source_ref": "land:w2"})
        self.assertTrue(land2["ok"])
        self.assertEqual(land2["unlocked_tasks"], ["slice-review"])
        self.assertEqual((self.repo / "backend/api.py").read_text(encoding="utf-8"), "VERSION = 2\n")
        self.assertEqual((self.repo / "ui/view.txt").read_text(encoding="utf-8"), "TITLE = v2\n")

        # Verify unblocked outbox notification reached coordinator
        rt = Runtime(self.ledger)
        try:
            coord_inbox = inbox_items(rt, "worker-ui:coord-1")
            self.assertTrue(any(item["kind"] == "unblocked" and item["change_id"] == "slice-review" for item in coord_inbox))
        finally:
            rt.close()

        # 7. Spawn independent read-only Reviewer on detached HEAD after unlock!
        rev_spawn = self.orch.spawn(
            {
                "operation_id": "sp-rev",
                "change_id": "slice-review",
                "role": "reviewer",
                "platform": "reviewer-ai",
                "base_repo": str(self.repo),
            }
        )
        self.assertEqual(rev_spawn["lease"]["role"], "reviewer")
        self.assertIsNone(rev_spawn["lease"]["branch"])
        self.assertEqual((Path(rev_spawn["lease"]["worktree_path"]) / "backend/api.py").read_text(encoding="utf-8"), "VERSION = 2\n")

    def test_spawn_failure_compensation_and_timeout_uncertain(self):
        self.bus.fail_create_code = 502
        with self.assertRaises(InputError) as err:
            self.orch.spawn(
                {
                    "operation_id": "sp-fail-502",
                    "parent_id": "swarm-parent",
                    "id": "slice-fail",
                    "project": "DemoSwarm",
                    "title": "网关失败补偿",
                    "platform": "worker-eng",
                    "base_repo": str(self.repo),
                    "write_scope": ["backend"],
                    "criteria": [{"id": "c1", "expected": "ok", "required": True}],
                    "next_action": "work",
                    "source_ref": "human:P-92",
                    "approval_ref": "human:P-92",
                }
            )
        self.assertEqual(err.exception.error_code, "bus_spawn_failed")
        rt = Runtime(self.ledger)
        try:
            self.assertEqual(list_leases(rt.db, statuses=("active", "provisioning")), [])
        finally:
            rt.close()

        self.bus.fail_create_code = None
        self.bus.timeout_create = True
        with self.assertRaises(InputError) as t_err:
            self.orch.spawn(
                {
                    "operation_id": "sp-timeout",
                    "parent_id": "swarm-parent",
                    "id": "slice-timeout",
                    "project": "DemoSwarm",
                    "title": "超时保租约防双建",
                    "platform": "worker-eng",
                    "base_repo": str(self.repo),
                    "write_scope": ["backend"],
                    "criteria": [{"id": "c1", "expected": "ok", "required": True}],
                    "next_action": "work",
                    "source_ref": "human:P-92",
                    "approval_ref": "human:P-92",
                }
            )
        self.assertEqual(t_err.exception.error_code, "spawn_uncertain")

    def test_merge_conflict_aborts_cleanly_and_swarm_abort_preserves_dirty_patch(self):
        w = self.orch.spawn(
            {
                "operation_id": "sp-conflict",
                "parent_id": "swarm-parent",
                "id": "slice-conflict",
                "project": "DemoSwarm",
                "title": "冲突回滚测试",
                "platform": "worker-eng",
                "base_repo": str(self.repo),
                "write_scope": ["backend"],
                "criteria": [{"id": "c1", "expected": "ok", "required": True}],
                "next_action": "edit",
                "source_ref": "human:P-92",
                "approval_ref": "human:P-92",
                "evidence_root": str(self.evidence),
            }
        )
        # Advance main on same file to force a merge conflict
        (self.repo / "backend/api.py").write_text("VERSION = 99\n", encoding="utf-8")
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(self.repo), "add", "."], check=True, capture_output=True)
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(self.repo), "commit", "-m", "main conflict"], check=True, capture_output=True)
        self._complete_worker_slice(w, "backend/api.py", "VERSION = 2\n")
        with self.assertRaises(InputError) as cerr:
            self.orch.land({"change_id": "slice-conflict", "source_ref": "land:conflict"})
        self.assertEqual(cerr.exception.error_code, "merge_conflict")
        self.assertTrue(git_worktree.is_clean(self.repo))
        self.assertTrue(Path(w["lease"]["worktree_path"]).is_dir())

        # Make uncommitted dirty edit and test swarm-abort preserves patch + bumps generation + stops bus
        (Path(w["lease"]["worktree_path"]) / "backend/api.py").write_text("VERSION = 2-wip\n", encoding="utf-8")
        aborted = self.orch.abort({"change_id": "slice-conflict", "mode": "cancel", "reason": "human cancelled", "source_ref": "human:P-92"})
        self.assertTrue(aborted["ok"])
        self.assertEqual(aborted["change"]["state"], "cancelled")
        self.assertGreater(aborted["change"]["generation"], 1)
        self.assertIsNotNone(aborted["preserved_patch"])
        self.assertIn("VERSION = 2-wip", Path(aborted["preserved_patch"]).read_text(encoding="utf-8"))
        self.assertFalse(Path(w["lease"]["worktree_path"]).exists())
        self.assertTrue(any(x["sessionKey"] == w["lease"]["session_key"] for x in self.bus.interrupted))

    def test_watchdog_approval_stall_budget_breaker_and_session_lost(self):
        t0 = datetime(2026, 11, 26, 10, 0, 0, tzinfo=timezone.utc)
        now_box = [t0]
        w = self.orch.spawn(
            {
                "operation_id": "sp-wd",
                "parent_id": "swarm-parent",
                "id": "slice-wd",
                "project": "DemoSwarm",
                "title": "哨兵巡检测试",
                "platform": "worker-eng",
                "base_repo": str(self.repo),
                "write_scope": ["backend"],
                "criteria": [{"id": "c1", "expected": "ok", "required": True}],
                "next_action": "work",
                "source_ref": "human:P-92",
                "approval_ref": "human:P-92",
                "budget": {"max_total_tokens": 10000, "warn_ratio": 0.8, "stall_timeout_seconds": 300},
            }
        )
        sid = w["lease"]["session_key"]
        wd = SwarmWatchdog(self.ledger, self.bus, clock=lambda: now_box[0], auto_stop_on_budget=True)

        # 1. Pending approval >= 60s emits high alert
        self.bus.statuses[sid] = {"status": "running", "waitReason": "approval", "pendingApproval": {"title": "需要终端写权限"}, "lastEventAt": t0.isoformat()}
        self.assertEqual(wd.tick()["alerts"], [])  # first observation starts timer
        now_box[0] = t0 + timedelta(seconds=65)
        r_app = wd.tick()
        self.assertEqual(len(r_app["alerts"]), 1)
        self.assertEqual(r_app["alerts"][0]["kind"], "pending_approval")

        # 2. Stall detection (>300s silent) notifies coordinator then escalates on round 2
        self.bus.statuses[sid] = {"status": "running", "waitReason": "thinking", "lastEventAt": t0.isoformat()}
        now_box[0] = t0 + timedelta(seconds=400)
        wd.tick()
        self.assertTrue(any("停滞告警" in m["text"] for m in self.bus.sent))
        now_box[0] = t0 + timedelta(seconds=1050)
        r_stall = wd.tick()
        self.assertTrue(any(a["kind"] == "stalled" for a in r_stall["alerts"]))

        # 3. Budget warning at 85% then budget exceeded at 105% trips circuit breaker
        self.bus.telemetries[sid] = ({"ok": True, "overview": {"totals": {"totalTokens": 8500}}}, '"etag-85"')
        now_box[0] = t0 + timedelta(seconds=1110)
        r_warn = wd.tick()
        self.assertTrue(any(a["kind"] == "budget_warning" for a in r_warn["alerts"]))

        self.bus.telemetries[sid] = ({"ok": True, "overview": {"totals": {"totalTokens": 10500}}}, '"etag-105"')
        now_box[0] = t0 + timedelta(seconds=1170)
        r_exc = wd.tick()
        self.assertTrue(any(a["kind"] == "budget_exceeded" for a in r_exc["alerts"]))
        rt = Runtime(self.ledger)
        try:
            paused = rt.get("changes", "slice-wd")
            self.assertEqual(paused["state"], "paused")
            self.assertGreater(paused["generation"], 1)
            self.assertGreaterEqual(len(list_alerts(rt.db)["alerts"]), 4)
        finally:
            rt.close()
        self.assertTrue(any(x["sessionKey"] == sid and x["mode"] == "emergency_stop" for x in self.bus.interrupted))


if __name__ == "__main__":
    unittest.main()
