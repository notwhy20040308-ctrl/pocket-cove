"""APM v1 project catalog and explicit session assignment contract."""

from contextlib import closing

import pytest
from fastapi.testclient import TestClient

from apm.api.config import load_config
from apm.api.service import create_app
from apm.domain.errors import realpath
from apm.domain.views.project_state import build_project_state
from apm.storage.ledger import Runtime
from apm.storage.swarm_store import install_swarm, put_lease, put_mission_record, put_observed_subagent


def change(cid, project="Demo", **fields):
    return {"id": cid, "project": project, "state": "active", "title": cid,
            "revision": 3, "generation": 2, **fields}


def binding(sid, project, kind, ref, role):
    return {"sessionId": sid, "projectId": project, "kind": kind,
            "ref": ref, "role": role, "active": True}


def test_catalog_keeps_all_roots_and_legacy_workspace(tmp_path):
    main = str(tmp_path / "main")
    paths = [str(tmp_path / f"checkout-{i}") for i in range(8)]
    registered = [{"project": "SampleApp", "write_root": p} for p in paths]
    registered += [{"project": "SAMPLEAPP", "write_root": paths[0] + "/."},
                   {"project": "Empty", "write_root": main}]
    history = [{"id": "sampleapp", "title": "SampleApp Core", "root": main},
               {"id": "history", "title": "Archive", "root": main}]
    state = build_project_state(history, registered, [change("scratch", "AdHoc", write_root=main)], [], [])
    projects = {p["id"]: p for p in state["projects"]}
    assert projects["sampleapp"] == {
        "id": "sampleapp", "name": "SampleApp Core", "registered": True, "selectable": True,
        "workspace": main, "workspaceRoots": sorted(map(realpath, [main, *paths])),
    }
    assert projects["empty"] == {"id": "empty", "name": "Empty", "registered": True, "selectable": True,
                                 "workspace": main, "workspaceRoots": [realpath(main)]}
    assert projects["history"] == {"id": "history", "name": "Archive", "registered": False, "selectable": True,
                                   "workspace": main, "workspaceRoots": [realpath(main)]}
    assert projects["adhoc"] == {"id": "adhoc", "name": "AdHoc", "registered": False,
                                 "selectable": False, "workspaceRoots": []}
    multi = build_project_state([], registered, [], [], [])["projects"][0]
    assert "workspace" not in multi
    assert multi["workspaceRoots"] == sorted(map(realpath, paths))


def test_task_registrations_and_run_leases_keep_v1_generation_and_roles():
    task = change("one", active_run_id="r")
    run = {"id": "r", "change_id": "one", "generation": 2, "state": "active"}
    reg = {"change_id": "one", "run_id": "r", "generation": 2, "enabled": True, "role": "owner",
           "capture_scope": "task", "identity": {"provider": "tool", "session": "MixedCase"}}
    registrations = [reg, reg]
    for update in [{"enabled": False}, {"run_id": "old"}, {"capture_scope": "session"}, {"generation": 1}]:
        registrations.append({**reg, "identity": {"provider": "tool", "session": "invalid"}, **update})
    lease = {"id": "ls", "project": "Demo", "change_id": "one", "role": "worker",
             "status": "landing", "session_key": "tool:lease", "run_id": "r"}
    state = build_project_state([], [], [task], [run], registrations, leases=[lease])
    assert state["schemaVersion"] == 1 and state["available"] is True
    assert state["tasks"] == [{
        "id": "one", "projectId": "demo", "title": "one", "revision": 3, "generation": 2,
        "stage": "in_progress", "summary": "", "updatedAt": "1970-01-01T00:00:00.000Z",
        "swarm": {"role": "worker", "status": "landing", "sessionKey": "tool:lease", "branch": None},
    }]
    assert state["bindings"] == [{"taskId": "one", "sessionId": sid, "generation": 2}
                                 for sid in ("tool:MixedCase", "tool:lease")]
    assert state["sessionProjectBindings"] == [
        binding("tool:MixedCase", "demo", "task_binding", "one", "owner"),
        binding("tool:lease", "demo", "mission_lease", "ls", "worker"),
        binding("tool:lease", "demo", "task_binding", "one", "worker"),
    ]
    waiting = {**task, "state": "waiting", "active_run_id": None, "submitted_candidate": {"run_id": "r"}}
    for stage, expected in [("waiting", 1), ("done", 0), ("paused", 0), ("cancelled", 0)]:
        state = build_project_state([], [], [{**waiting, "state": stage}], [{**run, "state": "submitted"}], [reg])
        assert len(state["bindings"]) == 1
        assert len(state["sessionProjectBindings"]) == expected
    stale = build_project_state([], [], [task], [run], [], leases=[{**lease, "run_id": "older"}])
    assert stale["sessionProjectBindings"] == []


@pytest.mark.parametrize("status", ["landed", "completed", "aborted", "uncertain", "stop_pending", "provisioning"])
def test_only_live_mission_leases_count(status):
    task = change("member", owner="tool:owner", swarm={"session_key": "tool:inferred"})
    lease = {"id": "ls", "project": "Demo", "change_id": "member", "status": status,
             "session_key": "tool:explicit", "role": "reviewer"}
    assert build_project_state([], [], [task], [], [], leases=[lease])["sessionProjectBindings"] == []


def test_http_project_state_tracks_lease_settlement_issue_close_and_conflicts(tmp_path):
    root = tmp_path / "ledger"
    cfg = load_config(root, project_root=tmp_path)
    app = create_app(root, "test", port=18991, config=cfg)
    client = TestClient(app, base_url="http://127.0.0.1:18991", headers={"Authorization": "Bearer test"})

    def state():
        res = client.get("/api/integration/project-state")
        res.raise_for_status()
        return res.json()

    with closing(Runtime(root, initialize=True)) as rt:
        assert state()["sessionProjectBindings"] == []
        assert state()["projects"][0]["workspaceRoots"] == [realpath(str(tmp_path))]
        assert state()["projects"][0]["selectable"]
        for project in ("Alpha", "Beta"):
            rt.apply({"action": "register_project", "operation_id": project, "project": project,
                      "write_root": str(tmp_path), "evidence_root": str(tmp_path),
                      "source_ref": "fixture", "approval_ref": "fixture"})
        install_swarm(rt)
        rt.put("changes", change("parent", "Alpha"))
        rt.put("changes", change("member", "Alpha", parent_id="parent"))
        put_lease(rt.db, {"id": "lease1", "change_id": "member", "parent_id": "parent", "project": "Alpha",
                          "session_key": "tool:Mixed", "role": "reviewer", "status": "active", "base_repo": str(tmp_path)})
        put_observed_subagent(rt.db, {"platform": "tool", "session_key": "tool:inferred", "parent_session_key": "tool:Mixed",
                                      "cwd": str(tmp_path / "Beta")})
        rt.db.commit()
        issue = client.post("/api/issues", json={"project": "BETA", "title": "Probe", "coordinator_session_id": "tool:lead",
                                                 "assignee_session_id": "tool:Mixed", "notify_coordinator": False})
        issue.raise_for_status()
        iid = issue.json()["issue"]["id"]
        member = binding("tool:Mixed", "alpha", "mission_lease", "lease1", "reviewer")
        assert state()["sessionProjectBindings"] == [
            member, binding("tool:Mixed", "beta", "issue_assignment", iid, "assignee"),
            binding("tool:lead", "beta", "issue_assignment", iid, "coordinator"),
        ]
        for status in ("in_batch", "fixed_unverified", "verified", "closed", "wontfix"):
            rt.db.execute("UPDATE issues SET status=?, payload=json_set(payload,'$.status',?) WHERE id=?", (status, status, iid))
            rt.db.commit()
            assert state()["sessionProjectBindings"] == [member]
        put_mission_record(rt.db, {"mission_id": "parent", "status": "settled"})
        rt.db.commit()
        assert state()["sessionProjectBindings"] == []


def test_issue_assignments_require_known_project_and_full_session_key():
    history = [{"id": "Demo"}]
    issues = [{"id": "ISS-1", "project": "Unknown", "status": "open", "assignee_session_id": "tool:valid"}]
    for key in (None, "", "bare-id", ":native", "platform:", "tool:a:b", "tool://path", "apm-managed:internal"):
        issues.append({"id": "ISS-2", "project": "Demo", "status": "open", "assignee_session_id": key})
    assert build_project_state(history, [], [], [], [], issues=issues)["sessionProjectBindings"] == []


def test_same_project_keeps_independent_task_refs_and_generations():
    tasks, runs, registrations = [], [], []
    for cid, generation in [("first", 2), ("second", 4)]:
        rid = f"run-{cid}"
        tasks.append(change(cid, active_run_id=rid, generation=generation))
        runs.append({"id": rid, "change_id": cid, "generation": generation, "state": "active"})
        registrations.append({"enabled": True, "capture_scope": "task", "run_id": rid, "change_id": cid,
                              "role": "owner", "generation": generation, "identity": {"provider": "tool", "session": "shared"}})
    state = build_project_state([], [], tasks, runs, registrations)
    assert state["sessionProjectBindings"] == [binding("tool:shared", "demo", "task_binding", cid, "owner")
                                               for cid in ("first", "second")]
    assert [row["generation"] for row in state["bindings"]] == [2, 4]
