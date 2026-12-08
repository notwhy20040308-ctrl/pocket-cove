"""Swarm landing (verified serial merge + crash-safe idempotency) and abort (verified preservation)."""

import json
from pathlib import Path
import uuid

from ..domain.dag import newly_unlocked_dependents
from ..domain.errors import canonical, contained, digest, fail, file_digest, now, realpath, text
from ..domain.task_rules import required_criteria
from ..domain.write_scopes import scope_paths
from ..storage.ledger import Runtime
from ..storage.swarm_store import ACTIVE_LEASE_STATUSES, get_lease, install_swarm, lease_for_change, list_leases, put_lease
from .slice_verifier import run_slice_verifier

UNCONFIRMED_STOP_EFFECTIVES = {"queue_only", "none", "unconfirmed", "pending", "rejected"}
CONFIRMED_STOP_EFFECTIVES = {"native_interrupt", "emergency_stop", "already_idle", "session_closed", "terminated"}


def is_stop_confirmed(interrupt_res) -> bool:
    """P0-01: Single RB-6 stop confirmation predicate; queue_only / ok=False / stopped=False are NEVER confirmed."""
    if not isinstance(interrupt_res, dict):
        return False
    if interrupt_res.get("ok") is False or interrupt_res.get("stopped") is False:
        return False
    eff = interrupt_res.get("effective")
    if eff in UNCONFIRMED_STOP_EFFECTIVES:
        return False
    if interrupt_res.get("stopped") is True or eff in CONFIRMED_STOP_EFFECTIVES:
        return True
    return interrupt_res.get("ok") is True and eff is None and interrupt_res.get("stopped") is None


def short_slug(value):
    cleaned = "".join(ch if ch.isalnum() or ch in "-_" else "-" for ch in str(value)).strip("-_")
    return (cleaned[:24] or "slice") + "-" + digest(value)[:8]


def assert_acceptance_ready(change, *, current_head_sha=None):
    required = required_criteria(change)
    submitted = change.get("submitted_candidate") or {}
    candidate = submitted.get("artifact")
    if not candidate:
        fail("candidate_required", "Submit a fixed candidate before landing")
    if file_digest(candidate["path"]) != candidate["sha256"]:
        fail("candidate_changed", "Candidate artifact changed since submission")
    frozen_sha = submitted.get("candidate_sha")
    if frozen_sha and current_head_sha and current_head_sha != frozen_sha:
        fail("candidate_sha_mismatch", f"Worktree HEAD {current_head_sha[:12]} differs from submitted candidate_sha {frozen_sha[:12]}")
    for criterion in required:
        ev = change.get("acceptance", {}).get(criterion["id"], {})
        if (
            ev.get("status") != "pass"
            or ev.get("candidate_sha256") != candidate["sha256"]
            or ev.get("criteria_revision") != change.get("criteria_revision", 1)
            or ev.get("candidate_round") != change.get("candidate_round", 0)
        ):
            fail("acceptance_incomplete", f"Criterion {criterion['id']} has not passed for current candidate")
        if frozen_sha and ev.get("candidate_git_sha") and ev["candidate_git_sha"] != frozen_sha:
            fail("candidate_sha_mismatch", f"Acceptance for {criterion['id']} targets different candidate_sha")
        if file_digest(ev["path"]) != ev["sha256"]:
            fail("evidence_changed", f"Evidence changed for criterion {criterion['id']}")


def assert_files_in_scope(base_repo, write_scope, modified_files):
    allowed = scope_paths(base_repo, write_scope)
    violations = []
    for rel in modified_files:
        resolved = realpath(str(Path(base_repo) / rel))
        if not any(contained(resolved, root) for root in allowed):
            violations.append(rel)
    if violations:
        fail("write_scope_violation", f"Modified files outside claimed write_scope: {', '.join(violations)}")


def land_slice(ledger_root, req, *, vcs, bus=None):
    task_id = text(req.get("change_id") or req.get("id"), "change_id")
    strategy = req.get("strategy", "no-ff")
    if strategy not in {"no-ff", "squash"}:
        fail("invalid_input", "strategy must be no-ff or squash")
    source_ref = text(req.get("source_ref") or req.get("source"), "source_ref")
    operation_id = text(req.get("operation_id") or ("swarm-land-" + uuid.uuid4().hex[:12]), "operation_id")
    keep_branch = bool(req.get("keep_branch", False))
    archive_session = bool(req.get("archive_session", False))
    expected_target_head = req.get("expected_target_head")

    runtime = Runtime(ledger_root)
    try:
        install_swarm(runtime)
        # P1-06: Idempotent replay of completed land operation
        prior_ev = runtime.db.execute("SELECT payload FROM events WHERE id=? AND kind='swarm_land'", (operation_id,)).fetchone()
        if prior_ev is not None:
            saved = json.loads(prior_ev[0]).get("result") or {}
            change = runtime.get("changes", task_id)
            lease = lease_for_change(runtime.db, task_id, statuses=("landed",))
            res = {
                "ok": True, "replayed": True, "operation_id": operation_id, "change": change, "lease": lease,
                "landed_commit": saved.get("landed_commit"), "changed_files": saved.get("changed_files") or [],
                "unlocked_tasks": saved.get("unlocked_tasks") or [],
            }
            if saved.get("verifier") is not None:
                res["verifier"] = saved["verifier"]
            return res

        change = runtime.get("changes", task_id)
        lease = lease_for_change(runtime.db, task_id, statuses=("active", "landing"))
        if lease is None:
            fail("lease_missing", f"No active swarm lease found for {task_id}")
        if lease["role"] == "reviewer":
            fail("reviewer_not_landable", "Read-only reviewer leases do not merge code; use complete + cleanup")
        if change["state"] not in {"waiting", "done"}:
            fail("state_conflict", "Submit and verify acceptance criteria before landing")

        base_repo, wt_path, branch = lease["base_repo"], lease["worktree_path"], lease["branch"]
        base_commit, target_branch = lease["base_commit"], lease.get("target_branch")
        submitted = change.get("submitted_candidate") or {}
        if submitted.get("base_sha") and submitted["base_sha"] != base_commit:
            fail("candidate_sha_mismatch", "Submitted base_sha differs from lease base_commit")

        # P1-07: Reject detached HEAD, wrong branch, dirty target repo, or target HEAD drift
        if not vcs.is_clean(base_repo):
            fail("base_repo_dirty", f"Target repository {base_repo} has uncommitted changes")
        actual_branch = vcs.current_branch(base_repo)
        if not actual_branch:
            fail("detached_head", f"Target repository {base_repo} is in detached HEAD state; checkout {target_branch or 'target branch'} before landing")
        if target_branch and actual_branch != target_branch:
            fail("target_branch_mismatch", f"Target repo is on {actual_branch}, expected {target_branch}")
        target_head_before = vcs.rev_parse(base_repo, "HEAD")
        if expected_target_head and target_head_before != expected_target_head:
            fail("target_head_drift", f"Target HEAD drifted: expected {expected_target_head[:12]}, actual {target_head_before[:12]}")

        # P0-04 / P1-06: Crash recovery ONLY allowed for a persisted landing reservation matching op_id & target_branch
        landing_meta = lease.get("landing_meta") or {}
        recovered_commit = None
        if (
            lease.get("status") == "landing"
            and landing_meta.get("operation_id") == operation_id
            and landing_meta.get("target_branch") == actual_branch
            and hasattr(vcs, "find_land_commit")
        ):
            recovered_commit = vcs.find_land_commit(
                base_repo, operation_id, candidate_sha=landing_meta.get("candidate_sha")
            )
        modified = list(landing_meta.get("changed_files") or [])
        verifier_result = landing_meta.get("verifier")

        if recovered_commit is None:
            if not vcs.is_clean(wt_path):
                fail("worktree_dirty", f"Worktree {wt_path} has uncommitted changes; commit before landing")
            wt_head = vcs.rev_parse(wt_path, "HEAD")
            candidate_sha = submitted.get("candidate_sha")
            if not candidate_sha:
                fail("candidate_sha_missing", "Submitted candidate is missing frozen candidate_sha; re-submit before landing")
            if change["state"] == "waiting":
                assert_acceptance_ready(change, current_head_sha=wt_head)
            if wt_head != candidate_sha:
                fail("candidate_sha_mismatch", f"Worktree HEAD {wt_head[:12]} differs from frozen candidate {candidate_sha[:12]}")
            if submitted.get("target_ref") and submitted["target_ref"] != actual_branch:
                fail("target_branch_mismatch", f"Submitted target_ref {submitted['target_ref']} differs from target branch {actual_branch}")
            modified = vcs.changed_files(wt_path, base_commit, candidate_sha)
            # P0-05: Also check full diff against target_head_before so --base-ref cannot smuggle out-of-scope edits
            target_modified = vcs.changed_files_for_target(base_repo, target_head_before, candidate_sha) if hasattr(vcs, "changed_files_for_target") else modified
            assert_files_in_scope(base_repo, lease.get("write_scope") or ["."], list(dict.fromkeys([*modified, *target_modified])))
            verifier_result = run_slice_verifier(wt_path, change.get("verifier"))

            runtime.db.execute("BEGIN IMMEDIATE")
            try:
                fresh_lease = get_lease(runtime.db, lease["id"])
                if fresh_lease is None or fresh_lease["status"] not in {"active", "landing"}:
                    fail("lease_state_changed", f"Lease {lease['id']} changed state before landing")
                if fresh_lease["status"] == "landing" and (fresh_lease.get("landing_meta") or {}).get("operation_id") != operation_id:
                    fail("landing_in_progress", f"Lease {lease['id']} is already landing under another operation")
                landing_peers = [row for row in list_leases(runtime.db, base_repo=base_repo, statuses=("landing",)) if row["id"] != lease["id"]]
                if landing_peers:
                    fail("landing_in_progress", f"Another slice {landing_peers[0]['change_id']} is currently landing on {base_repo}")
                lease = fresh_lease
                lease.update(
                    status="landing",
                    landing_meta={
                        "operation_id": operation_id,
                        "candidate_sha": candidate_sha,
                        "target_branch": actual_branch,
                        "target_head_before": target_head_before,
                        "changed_files": modified,
                        "strategy": strategy,
                        **({"verifier": verifier_result} if verifier_result is not None else {}),
                    },
                    updated_at=now(),
                )
                put_lease(runtime.db, lease)
                runtime.db.commit()
            except BaseException:
                runtime.db.rollback()
                raise

            merge_msg = f"feat({change['project']}): land {task_id} - {change['title']}\n\nAPM-Land-Op: {operation_id}\nAPM-Candidate-SHA: {candidate_sha}"
            merged = vcs.merge_branch(base_repo, candidate_sha, strategy=strategy, message=merge_msg)
            if not merged["ok"]:
                runtime.db.execute("BEGIN IMMEDIATE")
                lease.update(status="active", last_merge_conflicts=merged["conflicts"], updated_at=now())
                put_lease(runtime.db, lease)
                change = runtime.get("changes", task_id)
                change["execution_status"] = {
                    "kind": "wait",
                    "summary": "Merge conflict during swarm-land: " + ", ".join(merged["conflicts"] or [merged["detail"]]),
                    "waiting_on": "merge_conflict",
                    "next_owner": change.get("owner") or "coordinator",
                    "source_ref": source_ref,
                    "at": now(),
                }
                change["revision"] += 1
                runtime.put("changes", change)
                runtime.db.commit()
                fail("merge_conflict", "Merge conflict on files: " + ", ".join(merged["conflicts"] or [merged["detail"]]))

            landed_commit = merged["commit"]
            # P1-07: Confirm refs/heads/<actual_branch> actually points at landed_commit
            post_branch = vcs.current_branch(base_repo)
            ref_sha = vcs.rev_parse(base_repo, f"refs/heads/{actual_branch}")
            if post_branch != actual_branch or ref_sha != landed_commit:
                fail("target_head_drift", f"Post-merge target ref refs/heads/{actual_branch} ({ref_sha[:12]}) does not match {landed_commit[:12]}")
        else:
            landed_commit = recovered_commit

        unlocked = []
        if change["state"] == "waiting":
            done_res = runtime.apply(
                {
                    "operation_id": operation_id + ":complete",
                    "action": "complete",
                    "change_id": task_id,
                    "expected_revision": change["revision"],
                    "source_ref": source_ref,
                    "landed_commit": landed_commit,
                    "land_operation_id": operation_id,
                }
            )
            change = done_res["change"]
            unlocked = done_res.get("unlocked_tasks", [])

        stamp = now()
        runtime.db.execute("BEGIN IMMEDIATE")
        change = runtime.get("changes", task_id)
        if change.setdefault("swarm", {}).get("landed_commit") != landed_commit or (verifier_result is not None and change["swarm"].get("verifier_result") != verifier_result):
            change["swarm"]["landed_commit"] = landed_commit
            if verifier_result is not None:
                change["swarm"]["verifier_result"] = verifier_result
            change["revision"] += 1
            runtime.put("changes", change)
        lease.update(status="landed", landed_commit=landed_commit, changed_files=modified, land_op_id=operation_id, updated_at=stamp, **({"verifier_result": verifier_result} if verifier_result is not None else {}))
        put_lease(runtime.db, lease)
        ev_res = {"landed_commit": landed_commit, "unlocked_tasks": unlocked, "changed_files": modified, **({"verifier": verifier_result} if verifier_result is not None else {})}
        runtime.db.execute(
            "INSERT OR IGNORE INTO events(id,kind,payload,created_at) VALUES(?,?,?,?)",
            (operation_id, "swarm_land", canonical({"request": {"action": "swarm_land", "change_id": task_id, "strategy": strategy}, "result": ev_res}), stamp),
        )
        runtime.db.commit()

        if Path(wt_path).is_dir():
            vcs.remove_worktree(base_repo, wt_path, force=True)
        if not keep_branch:
            vcs.delete_branch(base_repo, branch, force=True)
        if archive_session and bus is not None and lease.get("session_key"):
            try:
                bus.archive_session(lease["session_key"])
            except Exception:
                pass
        return {"ok": True, "operation_id": operation_id, "change": change, "lease": lease, "landed_commit": landed_commit, "changed_files": modified, "unlocked_tasks": unlocked, **({"verifier": verifier_result} if verifier_result is not None else {})}
    finally:
        runtime.close()


def complete_slice(ledger_root, req, *, vcs, bus=None):
    """Cleanly complete a read-only reviewer (or non-branch) swarm slice and release its detached worktree."""
    task_id = text(req.get("change_id") or req.get("id"), "change_id")
    source_ref = text(req.get("source_ref") or req.get("source") or "api:swarm-complete", "source_ref")
    operation_id = text(req.get("operation_id") or ("swarm-complete-" + uuid.uuid4().hex[:12]), "operation_id")
    archive_session = bool(req.get("archive_session", False))

    runtime = Runtime(ledger_root)
    try:
        install_swarm(runtime)
        change = runtime.get("changes", task_id)
        lease = lease_for_change(runtime.db, task_id, statuses=ACTIVE_LEASE_STATUSES)
        if lease is None:
            fail("lease_missing", f"No active swarm lease found for {task_id}")
        if lease["role"] == "worker" and lease.get("branch"):
            fail("swarm_land_required", "Writable worker slices with a git branch must finish via swarm-land")

        unlocked = []
        if change["state"] == "waiting":
            done_res = runtime.apply(
                {
                    "operation_id": operation_id + ":complete",
                    "action": "complete",
                    "change_id": task_id,
                    "expected_revision": change["revision"],
                    "source_ref": source_ref,
                }
            )
            change = done_res["change"]
            unlocked = done_res.get("unlocked_tasks", [])
        elif change["state"] not in {"done", "ready", "active"}:
            fail("state_conflict", f"Cannot complete reviewer slice in state {change['state']}")

        stamp = now()
        runtime.db.execute("BEGIN IMMEDIATE")
        try:
            change = runtime.get("changes", task_id)
            if change["state"] != "done":
                change.update(
                    state="done",
                    completed_at=stamp,
                    completion_source=source_ref,
                    active_run_id=None,
                    next_action="已交付；后续变化按新范围接纳",
                    revision=change["revision"] + 1,
                )
                runtime.put("changes", change)
                all_c = {row["id"]: row for row in (json.loads(r[0]) for r in runtime.db.execute("SELECT payload FROM changes"))}
                for dep_item in newly_unlocked_dependents(task_id, all_c):
                    unlocked.append(dep_item["id"])
                    runtime.db.execute(
                        "INSERT OR IGNORE INTO events(id,kind,payload,created_at) VALUES(?,?,?,?)",
                        (f"unlock-{operation_id}-{dep_item['id']}", "dependency_unlocked", canonical({"request": {"change_id": dep_item["id"], "unlocked_by": task_id}, "result": {"change_id": dep_item["id"], "unlocked_by": task_id, "auto_wake": bool(dep_item.get("auto_wake"))}}), stamp),
                    )
            lease.update(status="completed", completed_at=stamp, completion_source=source_ref, updated_at=stamp)
            put_lease(runtime.db, lease)
            runtime.db.execute(
                "INSERT OR IGNORE INTO events(id,kind,payload,created_at) VALUES(?,?,?,?)",
                (operation_id, "swarm_complete", canonical({"request": {"action": "swarm_complete", "change_id": task_id}, "result": {"change": change, "lease": lease, "unlocked_tasks": unlocked}}), stamp),
            )
            runtime.db.commit()
        except BaseException:
            runtime.db.rollback()
            raise

        if lease.get("worktree_path") and Path(lease["worktree_path"]).is_dir():
            vcs.remove_worktree(lease["base_repo"], lease["worktree_path"], force=True)
        if archive_session and bus is not None and lease.get("session_key"):
            try:
                bus.archive_session(lease["session_key"])
            except Exception:
                pass
        return {"ok": True, "operation_id": operation_id, "change": change, "lease": lease, "unlocked_tasks": unlocked}
    finally:
        runtime.close()


def abort_slice(ledger_root, req, *, vcs, bus=None):
    task_id = text(req.get("change_id") or req.get("id"), "change_id")
    mode = req.get("mode", "pause")
    if mode not in {"pause", "cancel"}:
        fail("invalid_input", "mode must be pause or cancel")
    reason = text(req.get("reason"), "reason")
    source_ref = text(req.get("source_ref") or req.get("source"), "source_ref")
    operation_id = text(req.get("operation_id") or ("swarm-abort-" + uuid.uuid4().hex[:12]), "operation_id")
    force_abort = bool(req.get("force", False))

    runtime = Runtime(ledger_root)
    try:
        install_swarm(runtime)
        change = runtime.get("changes", task_id)
        lease = lease_for_change(runtime.db, task_id, statuses=ACTIVE_LEASE_STATUSES)

        has_session = bool(lease and lease.get("session_key"))
        needs_interrupt = bool(bus is not None and has_session)
        stamp = now()
        runtime.db.execute("BEGIN IMMEDIATE")
        try:
            if change["state"] not in {"done", "cancelled"}:
                if mode == "pause" and change["state"] != "paused":
                    change.update(
                        resume_state=change["state"],
                        state="paused",
                        pause_source=source_ref,
                        resume_condition=reason,
                        active_run_id=None,
                        generation=change["generation"] + 1,
                        revision=change["revision"] + 1,
                    )
                elif mode == "cancel":
                    change.update(
                        state="cancelled",
                        cancel_reason=reason,
                        active_run_id=None,
                        generation=change["generation"] + 1,
                        revision=change["revision"] + 1,
                    )
                runtime.put("changes", change)
            if lease is not None:
                lease.update(status="stop_pending", abort_mode=mode, abort_reason=reason, updated_at=stamp)
                put_lease(runtime.db, lease)
            runtime.db.execute(
                "INSERT OR IGNORE INTO events(id,kind,payload,created_at) VALUES(?,?,?,?)",
                (operation_id, "swarm_abort", canonical({"request": {"action": "swarm_abort", "change_id": task_id, "mode": mode, "reason": reason}, "result": {"change": change, "lease": lease}}), stamp),
            )
            runtime.db.commit()
        except BaseException:
            runtime.db.rollback()
            raise

        interrupt_result = None
        # P0-01: Missing bus on a bound session is NEVER confirmed stopped
        stop_confirmed = not has_session
        if needs_interrupt:
            try:
                interrupt_result = bus.interrupt(lease["session_key"], operation_id=f"{operation_id}:stop", mode="emergency_stop", clear_queue=True, reason=reason)
                stop_confirmed = is_stop_confirmed(interrupt_result)
            except Exception as error:
                interrupt_result = {"ok": False, "error": str(error)}
                stop_confirmed = False
        elif has_session:
            interrupt_result = {"ok": False, "error": "runtime_bus_unavailable"}

        # P0-06 / P1-03: Preserve staged/unstaged/untracked bundle OUTSIDE worktree BEFORE deleting worktree or releasing lock!
        patch_saved = None
        if (stop_confirmed or force_abort) and lease and lease.get("worktree_path") and Path(lease["worktree_path"]).is_dir():
            wt_real = realpath(lease["worktree_path"])
            candidate_ev_dir = Path(change.get("evidence_root") or ledger_root).resolve()
            if contained(realpath(str(candidate_ev_dir)), wt_real):
                candidate_ev_dir = Path(ledger_root).resolve()
            patch_path = candidate_ev_dir / "abort-patches" / f"{short_slug(task_id)}-{digest(operation_id)[:8]}.patch"
            try:
                saved = vcs.export_dirty_patch(lease["worktree_path"], patch_path)
                patch_saved = str(saved) if saved else None
            except Exception as err:
                runtime.db.execute("BEGIN IMMEDIATE")
                lease.update(status="stop_pending", stop_confirmed=stop_confirmed, last_preservation_error=str(err), updated_at=now())
                put_lease(runtime.db, lease)
                runtime.db.commit()
                fail("preservation_failed", f"Failed to preserve dirty worktree; worktree and lock retained: {err}")
            vcs.remove_worktree(lease["base_repo"], lease["worktree_path"], force=True)
            if mode == "cancel" and lease.get("branch"):
                vcs.delete_branch(lease["base_repo"], lease["branch"], force=True)

        if lease is not None:
            runtime.db.execute("BEGIN IMMEDIATE")
            try:
                if stop_confirmed or force_abort:
                    lease.update(status="aborted", stop_confirmed=stop_confirmed, preserved_patch=patch_saved, updated_at=now())
                else:
                    lease.update(status="stop_pending", stop_confirmed=False, last_interrupt_error=(interrupt_result or {}).get("error"), updated_at=now())
                put_lease(runtime.db, lease)
                runtime.db.commit()
            except BaseException:
                runtime.db.rollback()
                raise

        return {
            "ok": True,
            "operation_id": operation_id,
            "change": change,
            "lease": lease,
            "stop_confirmed": stop_confirmed,
            "interrupt": interrupt_result,
            "preserved_patch": patch_saved,
        }
    finally:
        runtime.close()
