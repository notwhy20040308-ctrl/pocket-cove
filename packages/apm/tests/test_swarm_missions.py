"""Regression tests for Swarm Missions v1 covering Carbon review M-01 through M-10."""

from datetime import datetime, timezone
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
import unittest

from fastapi.testclient import TestClient

from apm.api.config import load_config
from apm.api.service import create_app
from apm.domain.errors import file_digest
from apm.domain.swarm_projection import derive_member_state, make_synthetic_id, project_swarm_snapshot
from apm.executors.swarm_orchestrator import SwarmOrchestrator
from apm.executors.watchdog import SwarmWatchdog
from apm.storage.ledger import Runtime
from apm.storage.swarm_store import install_swarm, put_observed_subagent
from tests.test_swarm_closed_loop import FakeBus, _init_git_repo

SAFE_ID_PATTERN = re.compile(r"^[A-Za-z0-9_-]{1,128}$")


class SwarmMissionsTests(unittest.TestCase):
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
            "operation_id": "reg-proj", "action": "register_project", "project": "DemoMission",
            "write_root": str(self.repo), "evidence_root": str(self.repo),
            "source_ref": "human:pm", "approval_ref": "human:pm",
        })
        rt.apply({
            "operation_id": "create-m1", "action": "create",
            "change": {
                "id": "mission-alpha", "project": "DemoMission", "title": "Alpha 架构改造主题",
                "owner": "worker-ui:coord-main", "next_action": "协调推进", "source_ref": "human:pm",
                "write_root": str(self.repo), "evidence_root": str(self.evidence),
                "review_at": "2099-01-01T00:00:00Z",
                "authorization": {"status": "approved", "ref": "human:pm", "scope": "alpha"},
                "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            },
        })
        rt.close()
        self.bus = FakeBus()
        self.orch = SwarmOrchestrator(self.ledger, worktree_root=self.worktrees, bus_client=self.bus)

    def _client(self):
        cfg = load_config(self.ledger)
        cfg.worktree_root = self.worktrees
        token = "tok-mission"
        app = create_app(self.ledger, token, 8798, config=cfg)
        return TestClient(app, base_url="http://127.0.0.1:8798"), {"Authorization": f"Bearer {token}"}

    def _submit_and_accept(self, spawn_res, rel_file, content):
        wt = Path(spawn_res["lease"]["worktree_path"])
        (wt / rel_file).write_text(content, encoding="utf-8")
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(wt), "add", "-A"], check=True, capture_output=True)
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(wt), "commit", "-m", f"edit {rel_file}"], check=True, capture_output=True)
        proof = self.evidence / f"{spawn_res['change']['id']}.json"
        proof.write_text('{"ok": true}', encoding="utf-8")
        art = wt / rel_file
        rt = Runtime(self.ledger)
        try:
            ch = rt.get("changes", spawn_res["change"]["id"])
            run = spawn_res["run"]
            ident = {k: run[k] for k in ("provider", "instance", "session", "workspace")}
            rt.apply({
                "operation_id": f"sub-{ch['id']}", "action": "submit", "change_id": ch["id"],
                "expected_revision": ch["revision"], "identity": ident, "run_id": run["id"],
                "artifact": str(art), "receiver": "coord", "next_action": "accept", "validation_ref": str(proof),
                "handoff": {"result": f"完成 {rel_file} 更新", "validated_scope": "unit", "blockers": [], "receiver": "coord", "next_action": "accept", "artifacts": [{"path": str(art), "sha256": file_digest(art)}]},
            })
            ch = rt.get("changes", ch["id"])
            rt.apply({
                "operation_id": f"acc-{ch['id']}", "action": "record_acceptance", "change_id": ch["id"],
                "expected_revision": ch["revision"], "criterion_id": "c1", "status": "pass",
                "evidence_path": str(proof), "verifier": "qa", "source_ref": "qa:ok",
            })
        finally:
            rt.close()

    def test_m01_m02_m03_m04_four_state_truth_table(self):
        # M-01: freshly spawned session_status=None or unknown -> working (starting_unobserved)
        st, reason, _, acts, ok = derive_member_state({"lease_status": "active", "session_status": None, "change_state": "active", "session_key": "p:1"})
        self.assertEqual((st, reason, ok), ("working", "starting_unobserved", False))
        self.assertNotIn("settle", acts)

        # M-01: background waiting (waiting + background_active) -> working (background_waiting)
        st, reason, _, acts, ok = derive_member_state({"lease_status": "active", "session_status": "waiting", "background_active": True, "session_key": "p:1"})
        self.assertEqual((st, reason, ok), ("working", "background_waiting", False))

        # M-02: pendingOperations queued -> working (queued_input); uncertain delivery -> attention; merge conflict -> attention
        st, reason, _, _, _ = derive_member_state({"lease_status": "active", "session_status": "idle", "pending_queue_count": 1, "session_key": "p:1"})
        self.assertEqual((st, reason), ("working", "queued_input"))
        st, reason, _, _, _ = derive_member_state({"lease_status": "active", "session_status": "idle", "pending_delivery_uncertain": True, "session_key": "p:1"})
        self.assertEqual((st, reason), ("attention", "delivery_uncertain"))
        st, reason, _, acts, _ = derive_member_state({"lease_status": "active", "session_status": "idle", "last_merge_conflicts": ["a.py"], "session_key": "p:1"})
        self.assertEqual((st, reason), ("attention", "merge_conflict"))
        self.assertNotIn("settle", acts)

        # M-03: standby worker NOT accepted -> no settle action; accepted + clean -> settle allowed
        st, reason, _, acts, ok = derive_member_state({"role": "worker", "branch": "swarm/x", "lease_status": "active", "change_state": "active", "session_status": "idle", "acceptance_ready": False, "session_key": "p:1"})
        self.assertEqual((st, reason, ok), ("standby", "idle_ready", False))
        self.assertNotIn("settle", acts)
        st, reason, _, acts, ok = derive_member_state({"role": "worker", "branch": "swarm/x", "lease_status": "active", "change_state": "waiting", "session_status": "idle", "acceptance_ready": True, "worktree_clean": True, "session_key": "p:1"})
        self.assertEqual((st, reason, ok), ("standby", "awaiting_settle", True))
        self.assertIn("settle", acts)

        # ISS-024: Idle native_subagent (no git worktree/land) transitions directly to ended/completed with ['view'],
        # while running stays working and approval/error stays attention.
        st, reason, _, acts, ok = derive_member_state({"origin": "native_subagent", "role": "subagent", "session_status": "idle", "mission_closed": False, "session_key": "p:s1"})
        self.assertEqual((st, reason, ok), ("ended", "completed", False))
        self.assertEqual(acts, ["view"])

        st, reason, _, acts, ok = derive_member_state({
            "origin": "native_subagent", "role": "subagent", "session_status": "idle",
            "spawn_edge_status": "open", "mission_closed": False, "session_key": "p:s2",
        })
        self.assertEqual((st, reason, ok), ("ended", "completed", False))
        self.assertEqual(acts, ["view"])

        st, reason, _, _, _ = derive_member_state({"origin": "native_subagent", "role": "subagent", "session_status": "running", "session_key": "p:s-run"})
        self.assertEqual((st, reason), ("working", "running"))
        st, reason, _, _, _ = derive_member_state({"origin": "native_subagent", "role": "subagent", "session_status": "idle", "wait_reason": "approval", "session_key": "p:s-app"})
        self.assertEqual((st, reason), ("attention", "pending_approval"))
        st, reason, _, _, _ = derive_member_state({"origin": "native_subagent", "role": "subagent", "session_status": "error", "session_key": "p:s-err"})
        self.assertEqual((st, reason), ("attention", "execution_error"))

        # spawn_edge_status='open' / 'pending' only falls into starting_unobserved when session_status is unobserved
        # and within the ISS-032 180s startup grace window
        ref_now = datetime(2026, 11, 27, 4, 57, 0, tzinfo=timezone.utc)
        for edge in ("open", "pending"):
            for sess_st in (None, "", "unknown"):
                st, reason, _, acts, ok = derive_member_state({
                    "origin": "native_subagent", "role": "subagent", "session_status": sess_st,
                    "spawn_edge_status": edge, "mission_closed": False, "session_key": "p:s3",
                    "updated_at": "2026-11-27T04:55:00Z",
                }, now=ref_now)
                self.assertEqual((st, reason, ok), ("working", "starting_unobserved", False))
                self.assertNotIn("settle", acts)

        # ISS-032: Grace boundary (180s still working; >180s or mission_closed/archived converges to ended/completed)
        st, reason, _, _, _ = derive_member_state({
            "origin": "native_subagent", "role": "subagent", "session_status": "unknown",
            "spawn_edge_status": "open", "mission_closed": False, "session_key": "p:poincare",
            "updated_at": "2026-11-27T04:54:00Z",
        }, now=ref_now)
        self.assertEqual((st, reason), ("working", "starting_unobserved"))

        st, reason, _, acts, ok = derive_member_state({
            "origin": "native_subagent", "role": "subagent", "session_status": "unknown",
            "spawn_edge_status": "open", "mission_closed": False, "session_key": "p:poincare",
            "updated_at": "2026-11-27T04:53:59Z",
        }, now=ref_now)
        self.assertEqual((st, reason, ok), ("ended", "completed", False))
        self.assertEqual(acts, ["view"])

        # mission_closed or archived ends immediately even inside 180s grace
        st, reason, _, acts, ok = derive_member_state({
            "origin": "native_subagent", "role": "subagent", "session_status": "unknown",
            "spawn_edge_status": "open", "mission_closed": True, "session_key": "p:s-closed",
            "updated_at": "2026-11-27T04:56:55Z",
        }, now=ref_now)
        self.assertEqual((st, reason, ok), ("ended", "completed", False))
        self.assertEqual(acts, ["view"])

        st, reason, _, acts, ok = derive_member_state({
            "origin": "native_subagent", "role": "subagent", "session_status": "unknown",
            "spawn_edge_status": "open", "archived": True, "session_key": "p:s-arch",
            "updated_at": "2026-11-27T04:56:55Z",
        }, now=ref_now)
        self.assertEqual((st, reason, ok), ("ended", "archived", False))

        # Explicit APM active lease is NEVER auto-ended by the native startup grace window
        st, reason, _, acts, ok = derive_member_state({
            "origin": "agentbus", "role": "worker", "lease_status": "active", "change_state": "active",
            "session_status": "unknown", "spawn_edge_status": "open", "session_key": "p:lease-old",
            "updated_at": "2026-11-27T01:00:00Z",
        }, now=ref_now)
        self.assertEqual((st, reason, ok), ("working", "starting_unobserved", False))

        # End-to-end snapshot projection for stale Poincare native subagent converges mission & member to ended
        snap = project_swarm_snapshot({
            "leases": [], "watchdogs": [], "changes": [], "runs": [], "sync_sessions": [],
            "projects": [], "mission_records": [],
            "observed_subagents": [{
                "session_key": "worker-eng:poincare-stale", "root_session_key": "worker-eng:root-1",
                "parent_session_key": "worker-eng:root-1", "platform": "worker-eng", "title": "Poincare",
                "status": "unknown", "spawn_edge_status": "open", "archived": False,
                "created_at": "2026-11-27T02:20:31.000Z", "updated_at": "2026-11-27T02:20:31.000Z",
            }],
        }, now=ref_now)
        self.assertEqual(snap["summary"]["working_members"], 0)
        self.assertEqual(snap["summary"]["active_missions"], 0)
        self.assertEqual(snap["missions"][0]["state"], "ended")
        self.assertEqual(snap["missions"][0]["members"][0]["state"], "ended")
        self.assertEqual(snap["missions"][0]["members"][0]["state_reason"], "completed")

    def test_m05_m06_synthetic_ids_no_colons_no_send_route_and_mobile_force_blocked(self):
        for sid in (
            make_synthetic_id("standalone", "sample-project"),
            make_synthetic_id("native", "worker-eng", "01a216be-ef36-74e0"),
            make_synthetic_id("sub", "reviewer-ai", "sess:with:colons"),
        ):
            self.assertNotIn(":", sid)
            self.assertRegex(sid, SAFE_ID_PATTERN)

        client, headers = self._client()
        # M-05: APM must NOT expose /send
        resp = client.post("/api/swarm/missions/mission-alpha/members/m1/send", json={"text": "hi"}, headers=headers)
        self.assertIn(resp.status_code, {404, 405})

        # M-06: /halt with member_ids in JSON body & mobile force=True rejected with 403
        w = self.orch.spawn({
            "operation_id": "sp-halt-1", "parent_id": "mission-alpha", "id": "slice-h1",
            "project": "DemoMission", "title": "急停测试工蜂", "platform": "worker-eng",
            "base_repo": str(self.repo), "write_scope": ["backend"],
            "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            "next_action": "work", "source_ref": "human:pm", "approval_ref": "human:pm",
            "evidence_root": str(self.evidence),
        })
        for mobile_hdr in ({"X-Pocket-Mobile": "1"}, {"X-Pocket-Edge": "relay"}):
            resp_forbid = client.post(
                "/api/swarm/missions/mission-alpha/halt",
                json={"member_ids": [w["change"]["id"]], "mode": "pause", "reason": "stop", "force": True},
                headers={**headers, **mobile_hdr},
            )
            self.assertEqual(resp_forbid.status_code, 403)
            self.assertEqual(resp_forbid.headers.get("X-Pocket-Hop"), "apm")
            self.assertEqual(resp_forbid.json()["code"], "mobile_force_forbidden")

        # Mobile halt without force=True succeeds (200)
        resp_halt = client.post(
            "/api/swarm/missions/mission-alpha/halt",
            json={"member_ids": [w["change"]["id"]], "mode": "pause", "reason": "stop", "force": False},
            headers={**headers, "X-Pocket-Mobile": "1"},
        )
        self.assertEqual(resp_halt.status_code, 200)
        self.assertTrue(resp_halt.json()["ok"])

    def test_m07_settle_preflight_and_http200_partial_on_merge_conflict(self):
        w1 = self.orch.spawn({
            "operation_id": "sp-m07-w1", "parent_id": "mission-alpha", "id": "m07-w1",
            "project": "DemoMission", "title": "后端切片1", "platform": "worker-eng",
            "base_repo": str(self.repo), "write_scope": ["backend"],
            "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            "next_action": "work", "source_ref": "human:pm", "approval_ref": "human:pm",
            "evidence_root": str(self.evidence),
        })
        w2 = self.orch.spawn({
            "operation_id": "sp-m07-w2", "parent_id": "mission-alpha", "id": "m07-w2",
            "project": "DemoMission", "title": "前端切片2", "platform": "worker-ui",
            "base_repo": str(self.repo), "write_scope": ["ui"],
            "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            "next_action": "work", "source_ref": "human:pm", "approval_ref": "human:pm",
            "evidence_root": str(self.evidence),
        })
        rev = self.orch.spawn({
            "operation_id": "sp-m07-rev", "parent_id": "mission-alpha", "id": "m07-rev",
            "project": "DemoMission", "title": "只读评审", "platform": "reviewer-ai",
            "base_repo": str(self.repo), "role": "reviewer",
            "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            "next_action": "review", "source_ref": "human:pm", "approval_ref": "human:pm",
            "evidence_root": str(self.evidence),
        })
        # Make all 3 sessions idle in watchdog so they enter standby
        for sk in (w1["lease"]["session_key"], w2["lease"]["session_key"], rev["lease"]["session_key"]):
            self.bus.statuses[sk] = {"status": "idle", "lastEventAt": datetime.now(timezone.utc).isoformat()}
        SwarmWatchdog(self.ledger, self.bus).tick()

        client, headers = self._client()
        # Preflight must reject when w1/w2 have not been accepted yet (409 settle_precheck_failed, zero git changes)
        pre = client.post("/api/swarm/missions/mission-alpha/settle", json={"source_ref": "human:pm"}, headers=headers)
        self.assertEqual(pre.status_code, 409)
        self.assertEqual(pre.json()["code"], "settle_precheck_failed")

        # Submit & accept both workers; introduce conflict on base_repo ui/view.txt ONLY for w2 after preflight check?
        # Even better: w1 edits backend/api.py cleanly; w2 edits ui/view.txt; we also edit ui/view.txt on main before settle?
        # No, base_repo clean check passes if main has a committed conflicting edit on ui/view.txt!
        self._submit_and_accept(w1, "backend/api.py", "VERSION = 2\n")
        self._submit_and_accept(w2, "ui/view.txt", "TITLE = worker2\n")
        (self.repo / "ui/view.txt").write_text("TITLE = main_conflict\n", encoding="utf-8")
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(self.repo), "add", "."], check=True, capture_output=True)
        subprocess.run(["git", "-c", "safe.directory=*", "-C", str(self.repo), "commit", "-m", "main ui edit"], check=True, capture_output=True)

        # Settle whole mission -> w1 lands, rev completes, w2 hits merge_conflict -> HTTP 200 status="partial"
        res = client.post("/api/swarm/missions/mission-alpha/settle", json={"source_ref": "human:pm"}, headers=headers)
        self.assertEqual(res.status_code, 200)
        body = res.json()
        self.assertEqual(body["status"], "partial")
        self.assertTrue(body["partial"])
        self.assertEqual({x["member_id"] for x in body["settled"]}, {"m07-w1", "m07-rev"})
        self.assertEqual(body["failed"][0]["member_id"], "m07-w2")
        self.assertEqual(body["failed"][0]["code"], "merge_conflict")
        # Mission snapshot shows m07-w2 automatically projected as attention/merge_conflict
        w2_mem = next(m for m in body["mission"]["members"] if m["member_id"] == "m07-w2")
        self.assertEqual(w2_mem["state"], "attention")
        self.assertEqual(w2_mem["state_reason"], "merge_conflict")
        self.assertIn("合入冲突", w2_mem["headline"])

    def test_m08_m09_m10_native_subagent_grouping_readonly_watchdog_and_headline_chain(self):
        # Watchdog default auto_stop_on_budget=False must emit alert without calling bus.interrupt
        w = self.orch.spawn({
            "operation_id": "sp-m08-w", "parent_id": "mission-alpha", "id": "m08-w",
            "project": "DemoMission", "title": "预算与遥测观测", "platform": "worker-eng",
            "base_repo": str(self.repo), "write_scope": ["backend"],
            "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            "next_action": "work", "source_ref": "human:pm", "approval_ref": "human:pm",
            "budget": {"max_total_tokens": 5000},
        })
        sk = w["lease"]["session_key"]
        self.bus.statuses[sk] = {"status": "running", "headline": "正在检查依赖边界", "lastEventAt": datetime.now(timezone.utc).isoformat()}
        self.bus.telemetries[sk] = ({"ok": True, "overview": {"totals": {"totalTokens": 9000}}}, '"et-9k"')
        self.bus.list_sessions = lambda **kw: [
            {"sessionKey": "worker-ui:coord-main", "platform": "worker-ui", "title": "主窗口", "status": "idle", "cwd": str(self.repo)},
            {"sessionKey": "worker-ui:sub-1", "platform": "worker-ui", "sessionKind": "subagent", "parentSessionId": "worker-ui:coord-main", "title": "原生子代理1", "status": "idle", "preview": "# 结论\n已完成 [spec.md](file:///workspace/spec.md) 核验。次句忽略", "cwd": str(self.repo)},
            {"sessionKey": "reviewer-ai:pure-root", "platform": "reviewer-ai", "title": "纯原生蜂群主控", "status": "running", "cwd": str(self.repo)},
            {"sessionKey": "reviewer-ai:pure-child", "platform": "reviewer-ai", "sessionKind": "subagent", "parentSessionId": "reviewer-ai:pure-root", "title": "纯原生子代理", "status": "running", "headline": "读取核心模块", "cwd": str(self.repo)},
        ]
        wd_res = SwarmWatchdog(self.ledger, self.bus).tick()
        self.assertEqual(wd_res["observed_subagents"], 2)
        self.assertTrue(wd_res["has_active"])
        self.assertEqual(self.bus.interrupted, [])  # Read-only watchdog does NOT auto emergency_stop!

        cfg_default = load_config(self.ledger)
        self.assertEqual(cfg_default.watchdog_interval_seconds, 5)
        self.assertEqual(cfg_default.watchdog_idle_interval_seconds, 10)

        client, headers = self._client()
        ms = client.get("/api/swarm/missions", headers=headers).json()
        self.assertTrue(ms["ok"])
        by_id = {m["mission_id"]: m for m in ms["missions"]}
        self.assertIn("mission-alpha", by_id)
        # Native subagent under coord-main grouped into mission-alpha
        alpha_mems = {m["member_id"]: m for m in by_id["mission-alpha"]["members"]}
        self.assertEqual(alpha_mems["m08-w"]["state"], "attention")
        self.assertEqual(alpha_mems["m08-w"]["state_reason"], "budget_exceeded")
        sub1 = next(m for m in alpha_mems.values() if m["origin"] == "native_subagent")
        self.assertRegex(sub1["member_id"], SAFE_ID_PATTERN)
        self.assertEqual(sub1["state"], "ended")
        self.assertEqual(sub1["state_reason"], "completed")
        self.assertEqual(sub1["actions"], ["view"])
        self.assertEqual(sub1["headline"], "已完成 spec.md 核验")  # M-10 markdown link stripped & natural sentence extracted!

        # ISS-024: Mission whose explicit leases are ALL ended + idle native subagents must project as ended (is_active=False)
        rev_end = self.orch.spawn({
            "operation_id": "sp-iss024-rev", "parent_id": "mission-alpha", "id": "iss024-rev",
            "project": "DemoMission", "title": "已完结评审", "platform": "reviewer-ai",
            "base_repo": str(self.repo), "role": "reviewer",
            "criteria": [{"id": "c1", "expected": "ok", "required": True}],
            "next_action": "review", "source_ref": "human:pm", "approval_ref": "human:pm",
            "evidence_root": str(self.evidence),
        })
        self.orch.complete({"change_id": rev_end["change"]["id"], "source_ref": "human:done"})
        self.orch.abort({"change_id": "m08-w", "mode": "cancel", "reason": "done", "source_ref": "human:done", "force": True})
        after_end = client.get("/api/swarm/missions/mission-alpha", headers=headers).json()["mission"]
        self.assertEqual(after_end["state"], "ended")
        self.assertFalse(after_end["is_active"])
        self.assertEqual(after_end["counts"]["standby"], 0)

        # Pure native swarm virtual mission created with -- (no colons!)
        pure_mid = make_synthetic_id("native", "reviewer-ai", "pure-root")
        self.assertIn(pure_mid, by_id)
        self.assertEqual(by_id[pure_mid]["project"], "DemoMission")
        self.assertEqual(by_id[pure_mid]["state"], "working")

        # Canonical include_native=false excludes native--* virtual missions & native_subagent members
        no_nat = client.get("/api/swarm/missions?include_ended=true&include_native=false", headers=headers).json()
        self.assertNotIn(pure_mid, {m["mission_id"] for m in no_nat["missions"]})
        alpha_no_nat = next(m for m in no_nat["missions"] if m["mission_id"] == "mission-alpha")
        self.assertFalse(any(mem["origin"] == "native_subagent" for mem in alpha_no_nat["members"]))

        # Single mission detail also honors include_native=false
        detail_no_nat = client.get("/api/swarm/missions/mission-alpha?include_native=false", headers=headers).json()
        self.assertFalse(any(mem["origin"] == "native_subagent" for mem in detail_no_nat["mission"]["members"]))

        # Phase 2/3 breaking cleanup: legacy /api/swarm/* routes are removed (404)
        self.assertEqual(client.get("/api/swarm/leases", headers=headers).status_code, 404)
        for legacy_post in ("/api/swarm/spawn", "/api/swarm/land", "/api/swarm/complete", "/api/swarm/abort"):
            self.assertEqual(client.post(legacy_post, json={}, headers=headers).status_code, 404)


if __name__ == "__main__":
    unittest.main()
