"""Mission-level dispatch, two-phase settle (partial receipt M-07), and bounded halt executors."""

from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import uuid

from ..domain.dag import prerequisites_for, validate_depends_on, validate_parent
from ..domain.errors import InputError, digest, fail, now, realpath, text
from ..domain.swarm_projection import project_swarm_snapshot
from ..domain.task_rules import assert_claimable, required_criteria, validate_budget, validate_verifier
from ..domain.write_scopes import check_logical_conflict, normalize as normalize_write_scope
from ..storage.ledger import Runtime
from ..storage.swarm_store import (
    ACTIVE_LEASE_STATUSES,
    get_mission_record,
    install_swarm,
    lease_for_change,
    list_leases,
    load_swarm_projection_inputs,
    put_lease,
    put_mission_record,
)
from . import git_worktree as default_vcs
from .swarm_land import abort_slice, assert_acceptance_ready, assert_files_in_scope, complete_slice, is_stop_confirmed, land_slice
from .swarm_orchestrator import SwarmOrchestrator


def _load_mission_view(db, mission_id, *, include_native=True):
    inputs = load_swarm_projection_inputs(db)
    snap = project_swarm_snapshot(inputs, mission_id=mission_id, include_ended=True, include_native=include_native)
    return snap["missions"][0] if snap["missions"] else None


def _topo_sort_workers(workers, changes_by_id):
    """Topological sort honoring BOTH depends_on and reverse unblocks edges (P1-06)."""
    by_id = {w["member_id"]: w for w in workers}
    ordered, visited = [], set()

    def _visit(mid):
        if mid in visited or mid not in by_id:
            return
        visited.add(mid)
        ch = changes_by_id.get(mid)
        for dep in (prerequisites_for(ch, changes_by_id) if ch else []):
            if dep["id"] in by_id:
                _visit(dep["id"])
        ordered.append(by_id[mid])

    for w in sorted(workers, key=lambda x: (x.get("updated_at") or "", x["member_id"])):
        _visit(w["member_id"])
    return ordered


def dispatch_mission_member(ledger_root, mission_id, req, *, worktree_root, vcs=None, bus=None):
    """Unified mission member dispatch: passive SQLite registration for native_subagent or AgentBus spawn."""
    raw_mode = req.get("execution_mode", "agentbus")
    if not isinstance(raw_mode, str) or raw_mode.strip().lower() not in {"native_subagent", "agentbus"}:
        fail("invalid_input", "execution_mode must be native_subagent or agentbus")
    mode = raw_mode.strip().lower()
    is_standalone = str(mission_id).startswith("standalone--")

    if mode == "agentbus":
        orch = SwarmOrchestrator(ledger_root, worktree_root=worktree_root, bus_client=bus, vcs=vcs or default_vcs)
        body = dict(req)
        if is_standalone:
            body.pop("parent_id", None)
        else:
            body["parent_id"] = mission_id
        if req.get("target_session_key") and not body.get("reuse_session"):
            body["reuse_session"] = req["target_session_key"]
        if req.get("prompt") and not body.get("initial_message"):
            body["initial_message"] = req["prompt"]
        return orch.spawn(body)

    # Passive native_subagent registration: zero outbound bus calls (<10ms) with full parent/criteria/DAG checks
    operation_id = text(req.get("operation_id") or ("mission-dispatch-" + uuid.uuid4().hex[:12]), "operation_id")
    role = req.get("role") or "reviewer"
    if role not in {"worker", "reviewer", "subagent"}:
        fail("invalid_input", "role must be worker, reviewer, or subagent")
    platform = text(req.get("platform") or req.get("agent") or "native", "platform")
    session_key = req.get("target_session_key") or req.get("session_key")
    base_repo = realpath(req.get("base_repo")) if req.get("base_repo") else realpath(str(Path(ledger_root).resolve()))
    task_id = req.get("member_id") or req.get("change_id") or req.get("id") or ("sub-" + digest(operation_id)[:12])
    source_ref = text(req.get("source_ref") or req.get("source") or "api:mission-dispatch", "source_ref")
    approval_ref = text(req.get("approval_ref") or req.get("approval") or source_ref, "approval_ref")
    lease_id = "lease-" + digest({"change": task_id, "op": operation_id})[:16]

    runtime = Runtime(ledger_root)
    try:
        install_swarm(runtime)
        runtime.db.execute("BEGIN IMMEDIATE")
        try:
            existing_lease = lease_for_change(runtime.db, task_id, statuses=ACTIVE_LEASE_STATUSES)
            if existing_lease:
                if existing_lease["id"] == lease_id:
                    runtime.db.rollback()
                    return {"ok": True, "replayed": True, "lease": existing_lease, "mission": _load_mission_view(runtime.db, mission_id)}
                runtime.db.rollback()
                fail("lease_already_active", f"Member {task_id} already has active lease {existing_lease['id']}")

            all_changes = {r["id"]: r for r in (json.loads(x[0]) for x in runtime.db.execute("SELECT payload FROM changes"))}
            parent = None if is_standalone else all_changes.get(mission_id)
            project = text(req.get("project") or (parent or {}).get("project"), "project")
            parent_id = None
            if not is_standalone and parent is not None:
                parent_id = validate_parent(task_id, project, mission_id, all_changes)
            elif not is_standalone and get_mission_record(runtime.db, mission_id) is None:
                fail("mission_not_found", f"Mission not found: {mission_id}")

            depends_on = validate_depends_on(task_id, project, parent_id, req.get("depends_on"), all_changes)
            logical_scope = [] if role != "worker" else normalize_write_scope(base_repo, req.get("write_scope") or ["."])
            if role == "worker" and logical_scope:
                active = list_leases(runtime.db, base_repo=base_repo, statuses=ACTIVE_LEASE_STATUSES)
                check_logical_conflict(base_repo, logical_scope, active, exclude_change_id=task_id)

            stamp = now()
            validated_budget = validate_budget(req.get("budget")) if "budget" in req and req.get("budget") is not None else None
            validated_verifier = validate_verifier(req.get("verifier"), root_dir=base_repo) if "verifier" in req and req.get("verifier") is not None else None
            existing_ch = all_changes.get(task_id)
            if existing_ch is None:
                title = text(req.get("title"), "title")
                criteria = req.get("criteria") or [{"id": "c1", "expected": title, "required": True}]
                change = {
                    "id": task_id, "project": project, "parent_id": parent_id, "title": title,
                    "owner": session_key or f"{platform}:native", "next_action": req.get("next_action") or title,
                    "source_ref": source_ref, "write_root": base_repo,
                    "evidence_root": realpath(req.get("evidence_root") or str(ledger_root)),
                    "review_at": (datetime.now(timezone.utc) + timedelta(days=1)).isoformat(),
                    "authorization": {"status": "approved", "ref": approval_ref, "scope": title},
                    "criteria": criteria, "mode": "real_feature", "state": "active",
                    "generation": 1, "revision": 1, "last_progress_at": stamp,
                    "resume_authorizations": [], "active_run_id": None,
                }
                required_criteria(change)
                if logical_scope:
                    change["write_scope"] = logical_scope
                if depends_on:
                    change["depends_on"] = depends_on
                if validated_budget is not None:
                    change["budget"] = validated_budget
                if validated_verifier is not None:
                    change["verifier"] = validated_verifier
                assert_claimable(change, {**all_changes, task_id: change})
                runtime.put("changes", change)
            else:
                change = dict(existing_ch)
                if depends_on:
                    change["depends_on"] = depends_on
                assert_claimable(change, {**all_changes, task_id: change})
                if validated_budget is not None:
                    change["budget"] = validated_budget
                if validated_verifier is not None:
                    change["verifier"] = validated_verifier
                runtime.put("changes", change)

            resolved_mid = parent_id or (mission_id if not is_standalone else f"standalone--{project}")
            lease = {
                "id": lease_id, "change_id": task_id, "parent_id": parent_id, "project": project,
                "base_repo": base_repo, "role": "reviewer" if role == "subagent" else role,
                "origin": "native_subagent", "status": "active", "session_key": session_key,
                "worktree_path": None, "branch": None, "write_scope": logical_scope,
                "agent_platform": platform, "spawn_op_id": operation_id, "updated_at": stamp,
            }
            put_lease(runtime.db, lease)
            runtime.db.commit()
        except BaseException:
            runtime.db.rollback()
            raise
        return {"ok": True, "replayed": False, "operation_id": operation_id, "change": change, "lease": lease, "mission": _load_mission_view(runtime.db, resolved_mid)}
    finally:
        runtime.close()


def settle_mission(ledger_root, mission_id, req, *, vcs=None, bus=None):
    """Two-phase preflight + deterministic serial settle with HTTP 200 partial receipt (Carbon M-07)."""
    vcs = vcs or default_vcs
    operation_id = text(req.get("operation_id") or ("mission-settle-" + uuid.uuid4().hex[:12]), "operation_id")
    source_ref = text(req.get("source_ref") or req.get("source") or "api:mission-settle", "source_ref")
    strategy = req.get("strategy", "no-ff")
    if strategy not in {"no-ff", "squash"}:
        fail("invalid_input", "strategy must be no-ff or squash")
    archive_session = bool(req.get("archive_session", False))
    keep_branch = bool(req.get("keep_branch", False))
    expected_target_head = req.get("expected_target_head")
    requested_ids = req.get("member_ids")
    if requested_ids is not None and (not isinstance(requested_ids, list) or any(not isinstance(x, str) for x in requested_ids)):
        fail("invalid_input", "member_ids must be a list of strings")

    runtime = Runtime(ledger_root)
    try:
        install_swarm(runtime)
        mission = _load_mission_view(runtime.db, mission_id)
        if mission is None:
            fail("mission_not_found", f"Mission not found: {mission_id}")

        members_by_id = {m["member_id"]: m for m in mission["members"]}
        if requested_ids is not None:
            missing = [mid for mid in requested_ids if mid not in members_by_id]
            if missing:
                fail("invalid_input", f"Unknown member_ids in mission {mission_id}: {', '.join(missing)}")
            targets = [members_by_id[mid] for mid in requested_ids]
        else:
            targets = [m for m in mission["members"] if m["state"] != "ended"]

        if not targets:
            return 200, {"ok": True, "operation_id": operation_id, "mission_id": mission_id, "status": "already_settled", "partial": False, "settled": [], "failed": [], "skipped": [], "mission": mission}

        skipped, actionable = [], []
        for mem in targets:
            if mem["state"] == "ended":
                skipped.append({"member_id": mem["member_id"], "title": mem["title"], "reason": "already_settled"})
            else:
                actionable.append(mem)
        if not actionable:
            return 200, {"ok": True, "operation_id": operation_id, "mission_id": mission_id, "status": "already_settled", "partial": False, "settled": [], "failed": [], "skipped": skipped, "mission": mission}

        # P1-05: Allow persisted landing reservation matching same operation_id to enter crash recovery
        def _is_recoverable_landing(mem):
            t = mem["technical"]
            if t.get("lease_status") != "landing":
                return False
            lrow = lease_for_change(runtime.db, mem["member_id"], statuses=("landing",))
            return bool(lrow and (lrow.get("landing_meta") or {}).get("operation_id") == f"{operation_id}:settle:{mem['member_id']}")

        working = [m["member_id"] for m in actionable if m["state"] == "working" and not _is_recoverable_landing(m)]
        if working:
            fail("member_still_working", f"Cannot settle while members are working: {', '.join(working)}")
        attention = [m["member_id"] for m in actionable if m["state"] == "attention"]
        if attention:
            fail("member_needs_attention", f"Resolve attention members before settling: {', '.join(attention)}")

        changes_by_id = {c["id"]: c for c in (json.loads(r[0]) for r in runtime.db.execute("SELECT payload FROM changes").fetchall())}
        precheck_errors, checked_repos = [], set()
        for mem in actionable:
            t = mem["technical"]
            ch = changes_by_id.get(mem["member_id"]) or {}
            if mem["role"] == "worker" and t.get("branch"):
                if _is_recoverable_landing(mem):
                    continue
                base_repo = t.get("base_repo")
                if base_repo not in checked_repos:
                    checked_repos.add(base_repo)
                    if not vcs.is_clean(base_repo):
                        precheck_errors.append(f"{mem['member_id']}: base_repo_dirty")
                    actual_br = vcs.current_branch(base_repo)
                    if not actual_br:
                        precheck_errors.append(f"{mem['member_id']}: detached_head")
                    elif t.get("target_branch") and actual_br != t.get("target_branch"):
                        precheck_errors.append(f"{mem['member_id']}: target_branch_mismatch")
                    if list_leases(runtime.db, base_repo=base_repo, statuses=("landing",)):
                        precheck_errors.append(f"{mem['member_id']}: landing_in_progress")
                if ch.get("state") not in {"waiting", "done"}:
                    precheck_errors.append(f"{mem['member_id']}: state_conflict({ch.get('state')})")
                else:
                    try:
                        wt_head = vcs.rev_parse(t["worktree_path"], "HEAD")
                        if ch.get("state") == "waiting":
                            assert_acceptance_ready(ch, current_head_sha=wt_head)
                        if not vcs.is_clean(t["worktree_path"]):
                            precheck_errors.append(f"{mem['member_id']}: worktree_dirty")
                        else:
                            cand_sha = (ch.get("submitted_candidate") or {}).get("candidate_sha") or wt_head
                            mod = vcs.changed_files(t["worktree_path"], t["base_commit"], cand_sha)
                            assert_files_in_scope(base_repo, t.get("write_scope") or ["."], mod)
                    except (InputError, OSError) as err:
                        precheck_errors.append(f"{mem['member_id']}: {getattr(err, 'error_code', 'io_error')}")
            elif t.get("lease_id") and ch.get("state") == "waiting":
                # P1-06: Preflight non-branch reviewers in waiting state before mutating any git repo
                try:
                    assert_acceptance_ready(ch)
                except (InputError, OSError) as err:
                    precheck_errors.append(f"{mem['member_id']}: {getattr(err, 'error_code', 'io_error')}")
        if precheck_errors:
            fail("settle_precheck_failed", "; ".join(precheck_errors))
    finally:
        runtime.close()

    workers = _topo_sort_workers([m for m in actionable if m["role"] == "worker" and m["technical"].get("branch")], changes_by_id)
    non_branch = [m for m in actionable if not (m["role"] == "worker" and m["technical"].get("branch"))]

    settled, failed, failed_ids = [], [], set()
    for w in workers:
        mid = w["member_id"]
        ch_w = changes_by_id.get(mid)
        prereq_ids = [p["id"] for p in prerequisites_for(ch_w, changes_by_id)] if ch_w else []
        if any(d in failed_ids for d in prereq_ids):
            failed_ids.add(mid)  # P1-06: Propagate skipped dependency downstream
            skipped.append({"member_id": mid, "title": w["title"], "reason": "skipped_dependency"})
            continue
        try:
            land_req = {"operation_id": f"{operation_id}:settle:{mid}", "change_id": mid, "strategy": strategy, "source_ref": source_ref, "keep_branch": keep_branch, "archive_session": archive_session}
            if expected_target_head:
                land_req["expected_target_head"] = expected_target_head
            res = land_slice(ledger_root, land_req, vcs=vcs, bus=bus)
            settled.append({"member_id": mid, "title": w["title"], "outcome": "landed", "landed_commit": res["landed_commit"], "changed_files_count": len(res.get("changed_files") or [])})
        except (InputError, OSError) as err:
            failed_ids.add(mid)
            failed.append({"member_id": mid, "title": w["title"], "code": getattr(err, "error_code", "io_error"), "message": str(err)})

    native_settled_ids = []
    for mem in non_branch:
        mid, t = mem["member_id"], mem["technical"]
        if t.get("lease_id"):
            try:
                complete_slice(ledger_root, {"operation_id": f"{operation_id}:settle:{mid}", "change_id": mid, "source_ref": source_ref, "archive_session": archive_session}, vcs=vcs, bus=bus)
                settled.append({"member_id": mid, "title": mem["title"], "outcome": "completed"})
            except (InputError, OSError) as err:
                failed.append({"member_id": mid, "title": mem["title"], "code": getattr(err, "error_code", "io_error"), "message": str(err)})
        else:
            native_settled_ids.extend([mid, *([mem["session_key"]] if mem.get("session_key") else [])])
            if archive_session and bus is not None and mem.get("session_key"):
                try:
                    bus.archive_session(mem["session_key"])
                except Exception:
                    pass
            settled.append({"member_id": mid, "title": mem["title"], "outcome": "completed"})

    runtime = Runtime(ledger_root)
    try:
        stamp = now()
        runtime.db.execute("BEGIN IMMEDIATE")
        try:
            rec = get_mission_record(runtime.db, mission_id) or {"mission_id": mission_id, "status": "open", "settled_member_ids": []}
            rec["settled_member_ids"] = sorted(set(rec.get("settled_member_ids") or []) | set(native_settled_ids))
            rec["updated_at"] = stamp
            put_mission_record(runtime.db, rec)
            runtime.db.commit()
        except BaseException:
            runtime.db.rollback()
            raise

        fresh = _load_mission_view(runtime.db, mission_id)
        all_ended = bool(fresh and not failed and all(x["state"] == "ended" for x in fresh["members"]))
        if all_ended:
            runtime.db.execute("BEGIN IMMEDIATE")
            try:
                rec = get_mission_record(runtime.db, mission_id) or {"mission_id": mission_id}
                rec.update(status="settled", settled_at=stamp, updated_at=stamp)
                put_mission_record(runtime.db, rec)
                runtime.db.commit()
            except BaseException:
                runtime.db.rollback()
                raise
            fresh = _load_mission_view(runtime.db, mission_id)
    finally:
        runtime.close()

    if failed and settled:
        http_code, status_label, partial = 200, "partial", True
    elif failed and not settled:
        http_code, status_label, partial = 409, "failed", False
    else:
        http_code, status_label, partial = 200, ("settled" if all_ended else "partial_subset"), False

    body = {
        "ok": http_code == 200, "operation_id": operation_id, "mission_id": mission_id,
        "status": status_label, "mission_settled": all_ended, "partial": partial,
        "settled": settled, "failed": failed, "skipped": skipped, "mission": fresh,
    }
    if http_code != 200 and failed:
        body.update(code=failed[0]["code"], error=failed[0]["code"], message=failed[0]["message"])
    return http_code, body


def halt_mission(ledger_root, mission_id, req, *, vcs=None, bus=None, from_mobile=False):
    """Symmetric 3-segment mission halt with member_ids in JSON body & unified RB-6 stop confirmation."""
    vcs = vcs or default_vcs
    operation_id = text(req.get("operation_id") or ("mission-halt-" + uuid.uuid4().hex[:12]), "operation_id")
    mode = req.get("mode", "pause")
    if mode not in {"pause", "cancel"}:
        fail("invalid_input", "mode must be pause or cancel")
    reason = text(req.get("reason") or "operator_halt", "reason")
    source_ref = text(req.get("source_ref") or req.get("source") or "api:mission-halt", "source_ref")
    force = bool(req.get("force", False))
    if from_mobile and force:
        msg = "Mobile requests cannot pass force=true on halt"
        return 403, {"ok": False, "hop": "apm", "code": "mobile_force_forbidden", "error": "mobile_force_forbidden", "detail": msg, "message": msg, "retryable": False}

    raw_ids = req.get("member_ids")
    if raw_ids is None and req.get("member_id"):
        raw_ids = [req["member_id"]]
    if raw_ids is not None and (not isinstance(raw_ids, list) or any(not isinstance(x, str) for x in raw_ids)):
        fail("invalid_input", "member_ids must be a list of strings")

    runtime = Runtime(ledger_root)
    try:
        install_swarm(runtime)
        mission = _load_mission_view(runtime.db, mission_id)
        if mission is None:
            fail("mission_not_found", f"Mission not found: {mission_id}")
        members_by_id = {m["member_id"]: m for m in mission["members"]}
        if raw_ids is not None:
            missing = [mid for mid in raw_ids if mid not in members_by_id]
            if missing:
                fail("invalid_input", f"Unknown member_ids in mission {mission_id}: {', '.join(missing)}")
            targets = [members_by_id[mid] for mid in raw_ids]
        else:
            targets = [m for m in mission["members"] if m["state"] in {"working", "attention"}]
    finally:
        runtime.close()

    results, all_confirmed = [], True
    for mem in targets:
        mid, t = mem["member_id"], mem["technical"]
        if t.get("lease_id"):
            try:
                res = abort_slice(
                    ledger_root,
                    {"operation_id": f"{operation_id}:halt:{mid}", "change_id": mid, "mode": mode, "reason": reason, "source_ref": source_ref, "force": force},
                    vcs=vcs, bus=bus,
                )
                confirmed = bool(res.get("stop_confirmed", False))
                if not confirmed:
                    all_confirmed = False
                results.append({"member_id": mid, "title": mem["title"], "stop_confirmed": confirmed, "lease_status": (res.get("lease") or {}).get("status"), "interrupt": res.get("interrupt"), "preserved_patch": res.get("preserved_patch")})
            except (InputError, OSError) as err:
                all_confirmed = False
                results.append({"member_id": mid, "title": mem["title"], "stop_confirmed": False, "code": getattr(err, "error_code", "halt_error"), "message": str(err)})
        else:
            interrupt_res, confirmed = None, False
            if bus is not None and mem.get("session_key"):
                try:
                    interrupt_res = bus.interrupt(mem["session_key"], operation_id=f"{operation_id}:halt:{mid}", mode="emergency_stop", clear_queue=True, reason=reason)
                    confirmed = is_stop_confirmed(interrupt_res)
                except Exception as err:
                    interrupt_res = {"ok": False, "error": str(err)}
                    confirmed = False
            if not confirmed:
                all_confirmed = False
            results.append({"member_id": mid, "title": mem["title"], "stop_confirmed": confirmed, "interrupt": interrupt_res})

    runtime = Runtime(ledger_root)
    try:
        fresh = _load_mission_view(runtime.db, mission_id)
    finally:
        runtime.close()

    return 200, {"ok": True, "operation_id": operation_id, "mission_id": mission_id, "stop_confirmed": all_confirmed, "results": results, "mission": fresh}
