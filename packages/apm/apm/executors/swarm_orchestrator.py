"""Saga orchestrator for heterogeneous swarm-spawn, delegating land/abort to swarm_land."""

from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
from urllib.error import HTTPError
import uuid

from ..domain.dag import build_swarm_handoff_prompt, unresolved_dependencies, validate_depends_on, validate_parent
from ..domain.errors import InputError, canonical, digest, fail, now, realpath, text
from ..domain.task_rules import assert_claimable, required_criteria, validate_budget, validate_verifier
from ..domain.write_scopes import check_logical_conflict, normalize as normalize_write_scope
from ..storage.ledger import Runtime
from ..storage.swarm_store import ACTIVE_LEASE_STATUSES, get_lease, install_swarm, lease_for_change, list_leases, put_lease
from ..storage.sync_store import install as install_sync, register_session
from . import git_worktree as default_vcs
from .swarm_land import abort_slice, complete_slice, land_slice, short_slug


class SwarmOrchestrator:
    def __init__(self, ledger_root, *, worktree_root, bus_client=None, vcs=None):
        self.ledger_root = Path(ledger_root).resolve()
        self.worktree_root = Path(worktree_root).resolve()
        self.bus = bus_client
        self.vcs = vcs or default_vcs

    def spawn(self, req):
        operation_id = text(req.get("operation_id") or ("swarm-spawn-" + uuid.uuid4().hex[:12]), "operation_id")
        role = req.get("role", "worker")
        if role not in {"worker", "reviewer"}:
            fail("invalid_input", "role must be worker or reviewer")
        platform = text(req.get("agent") or req.get("platform"), "platform")
        base_repo = realpath(req.get("base_repo"))
        if not self.vcs.is_git_repo(base_repo):
            fail("git_repo_required", f"Not a valid git repository: {base_repo}")
        base_commit = self.vcs.rev_parse(base_repo, req.get("base_ref") or "HEAD")
        target_branch = req.get("target_branch") or self.vcs.current_branch(base_repo) or "main"
        if role == "worker" and target_branch and hasattr(self.vcs, "is_ancestor"):
            if not self.vcs.is_ancestor(base_repo, base_commit, target_branch):
                fail("base_not_ancestor", f"base_ref ({base_commit[:12]}) is not an ancestor of target branch {target_branch}")

        if self.bus is not None and not req.get("skip_platform_check"):
            matched = next((p for p in self.bus.platforms() if p.get("id") == platform), None)
            if matched is not None and not matched.get("ready"):
                fail("platform_unavailable", f"Target platform {platform} is not ready: {matched.get('detail') or 'unavailable'}")

        runtime = Runtime(self.ledger_root)
        try:
            install_swarm(runtime)
            install_sync(runtime)
            all_changes = {r["id"]: r for r in (json.loads(x[0]) for x in runtime.db.execute("SELECT payload FROM changes"))}
            task_id = req.get("change_id") or req.get("id") or ("swarm-" + digest(operation_id)[:12])
            existing_change = all_changes.get(task_id)

            parent_id = req.get("parent_id") or (existing_change.get("parent_id") if existing_change else None)
            project = req.get("project") or (existing_change["project"] if existing_change else None)
            if parent_id and not project and parent_id in all_changes:
                project = all_changes[parent_id]["project"]
            project = text(project, "project")
            parent_change = all_changes.get(parent_id) if parent_id else None
            if parent_id:
                validate_parent(task_id, project, parent_id, all_changes)
            unblocks_id = req.get("unblocks") if "unblocks" in req else (existing_change.get("unblocks") if existing_change else None)
            depends_on = validate_depends_on(
                task_id,
                project,
                parent_id,
                req.get("depends_on") if "depends_on" in req else (existing_change.get("depends_on") if existing_change else []),
                all_changes,
                unblocks=unblocks_id,
            )
            validated_budget = validate_budget(req.get("budget")) if "budget" in req and req.get("budget") is not None else None
            validated_verifier = validate_verifier(req.get("verifier"), root_dir=base_repo) if "verifier" in req and req.get("verifier") is not None else None

            logical_scope = [] if role == "reviewer" else normalize_write_scope(
                base_repo, req.get("write_scope") or (existing_change.get("write_scope") if existing_change else None) or ["."]
            )
            slug = short_slug(task_id)
            wt_path = realpath(str(self.worktree_root / short_slug(project) / slug))
            session_cwd = str(Path(req["session_cwd"]).resolve()) if req.get("session_cwd") else wt_path
            branch = None if role == "reviewer" else f"swarm/{slug}"
            lease_id = "lease-" + digest({"change": task_id, "op": operation_id})[:16]

            # Step 1: SQLite atomic reservation (re-read live changes inside lock per P1-03)
            runtime.db.execute("BEGIN IMMEDIATE")
            try:
                all_changes = {r["id"]: r for r in (json.loads(x[0]) for x in runtime.db.execute("SELECT payload FROM changes"))}
                existing_change = all_changes.get(task_id)
                prior_lease = get_lease(runtime.db, lease_id)
                if prior_lease and prior_lease["status"] == "active":
                    runtime.db.rollback()
                    return {"ok": True, "replayed": True, "lease": prior_lease, "change": runtime.get("changes", task_id)}
                if prior_lease and prior_lease["status"] == "provisioning":
                    runtime.db.rollback()
                    fail("spawn_in_progress", f"Spawn {lease_id} is currently provisioning; wait or inspect before retrying")
                if prior_lease and prior_lease["status"] in {"uncertain", "stop_pending"}:
                    runtime.db.rollback()
                    fail("spawn_uncertain", f"Prior spawn {lease_id} is {prior_lease['status']}; inspect session or run halt before retrying")

                existing_active = lease_for_change(runtime.db, task_id, statuses=ACTIVE_LEASE_STATUSES)
                if existing_active and existing_active["id"] != lease_id:
                    runtime.db.rollback()
                    fail("lease_already_active", f"Change {task_id} already has active lease {existing_active['id']} ({existing_active['status']})")

                active = list_leases(runtime.db, base_repo=base_repo, statuses=ACTIVE_LEASE_STATUSES)
                if role == "worker":
                    check_logical_conflict(base_repo, logical_scope, active, exclude_change_id=task_id)

                if existing_change is None:
                    title = text(req.get("title"), "title")
                    next_action = text(req.get("next_action") or req.get("next"), "next_action")
                    source_ref = text(req.get("source_ref") or req.get("source"), "source_ref")
                    approval_ref = text(req.get("approval_ref") or req.get("approval"), "approval_ref")
                    criteria = req.get("criteria")
                    if not criteria:
                        fail("acceptance_unmapped", "Provide at least one acceptance criterion")
                    change = {
                        "id": task_id,
                        "project": project,
                        "title": title,
                        "owner": req.get("owner") or f"{platform}:pending",
                        "next_action": next_action,
                        "source_ref": source_ref,
                        "write_root": wt_path,
                        "evidence_root": realpath(req.get("evidence_root") or str(self.ledger_root)),
                        "review_at": (datetime.now(timezone.utc) + timedelta(days=1)).isoformat(),
                        "authorization": {"status": "approved", "ref": approval_ref, "scope": title},
                        "criteria": criteria,
                        "mode": "real_feature",
                        "state": "ready",
                        "generation": 1,
                        "revision": 1,
                        "last_progress_at": None,
                        "resume_authorizations": [],
                        "active_run_id": None,
                    }
                    if logical_scope:
                        change["write_scope"] = logical_scope
                    if parent_id:
                        change["parent_id"] = parent_id
                    if depends_on:
                        change["depends_on"] = depends_on
                    if unblocks_id:
                        change["unblocks"] = unblocks_id
                    if req.get("auto_wake"):
                        change["auto_wake"] = True
                    if validated_budget is not None:
                        change["budget"] = validated_budget
                    if validated_verifier is not None:
                        change["verifier"] = validated_verifier
                    required_criteria(change)
                else:
                    change = dict(existing_change)
                    change["write_root"] = wt_path
                    if logical_scope:
                        change["write_scope"] = logical_scope
                    if parent_id:
                        change["parent_id"] = parent_id
                    if depends_on:
                        change["depends_on"] = depends_on
                    if validated_budget is not None:
                        change["budget"] = validated_budget
                    if validated_verifier is not None:
                        change["verifier"] = validated_verifier
                    assert_claimable(change, {**all_changes, task_id: change})

                blocked = unresolved_dependencies(change, {**all_changes, task_id: change})
                if blocked:
                    fail("dependency_blocked", f"Waiting for prerequisite tasks to complete: {', '.join(blocked)}")

                change["swarm"] = {
                    "role": role,
                    "base_repo": base_repo,
                    "base_commit": base_commit,
                    "target_branch": target_branch,
                    "worktree_path": wt_path,
                    "session_cwd": session_cwd,
                    "branch": branch,
                    "agent_platform": platform,
                    "model": req.get("model"),
                    "thinking": req.get("thinking"),
                    "approval_policy": req.get("approval_policy"),
                    "sandbox": req.get("sandbox"),
                    "session_key": None,
                    "lease_id": lease_id,
                    "landed_commit": None,
                }
                runtime.put("changes", change)
                lease = {
                    "id": lease_id,
                    "change_id": task_id,
                    "parent_id": parent_id,
                    "project": project,
                    "base_repo": base_repo,
                    "role": role,
                    "status": "provisioning",
                    "session_key": None,
                    "worktree_path": wt_path,
                    "session_cwd": session_cwd,
                    "branch": branch,
                    "base_commit": base_commit,
                    "target_branch": target_branch,
                    "write_scope": logical_scope,
                    "agent_platform": platform,
                    "spawn_op_id": operation_id,
                    "updated_at": now(),
                }
                put_lease(runtime.db, lease)
                runtime.db.commit()
            except BaseException:
                runtime.db.rollback()
                raise

            # Step 2: Create isolated git worktree
            wt_created = False
            try:
                self.vcs.add_worktree(base_repo, wt_path, branch=branch, base_ref=base_commit, detach=(role == "reviewer"))
                wt_created = True
            except Exception:
                self._compensate_lease(runtime, lease, remove_wt=wt_created, remove_branch=(wt_created and bool(branch)))
                raise

            # Step 3: Spawn or wake session via RuntimeBus (RB-2 / RB-4)
            handoff_text = req.get("initial_message") or build_swarm_handoff_prompt(
                change, parent_change, base_commit=base_commit, worktree_path=wt_path, role=role
            )
            reuse_session = req.get("reuse_session")
            session_key, native_session_id = None, None
            try:
                if self.bus is None:
                    native_session_id = req.get("session_id") or ("local-" + digest(operation_id)[:12])
                    session_key = f"{platform}:{native_session_id}"
                elif reuse_session:
                    session_key = reuse_session
                    native_session_id = session_key.split(":", 1)[-1]
                    send_res = self.bus.send_message(session_key, operation_id=f"{operation_id}:handoff", text=handoff_text, mode="queue")
                    if isinstance(send_res, dict) and (
                        send_res.get("ok") is False
                        or send_res.get("receiptState") == "rejected"
                        or send_res.get("state") == "rejected"
                    ):
                        fail("bus_handoff_rejected", f"RuntimeBus rejected handoff to {session_key}: {send_res.get('error') or send_res.get('message') or 'rejected'}")
                else:
                    created = self.bus.create_session(
                        operation_id=operation_id,
                        platform=platform,
                        cwd=session_cwd,
                        title=f"[Swarm] {change['title'][:80]}",
                        model=req.get("model"),
                        thinking=req.get("thinking"),
                        initial_message=handoff_text,
                        approval_policy=req.get("approval_policy"),
                        sandbox=req.get("sandbox"),
                    )
                    sess = created.get("session") or created
                    session_key = sess.get("sessionKey") or sess.get("id")
                    if not session_key:
                        fail("bus_create_invalid", "RuntimeBus did not return a sessionKey")
                    if ":" not in session_key:
                        session_key = f"{platform}:{session_key}"
                    native_session_id = session_key.split(":", 1)[-1]
            except HTTPError as error:
                error.close()
                self._compensate_lease(runtime, lease, remove_wt=wt_created, remove_branch=(wt_created and bool(branch)))
                fail("bus_spawn_failed", f"RuntimeBus rejected session creation (HTTP {error.code})")
            except InputError:
                self._compensate_lease(runtime, lease, remove_wt=wt_created, remove_branch=(wt_created and bool(branch)))
                raise
            except (OSError, TimeoutError) as error:
                runtime.db.execute("BEGIN IMMEDIATE")
                fresh_l = get_lease(runtime.db, lease_id)
                if fresh_l and fresh_l.get("status") == "provisioning":
                    fresh_l.update(status="uncertain", spawn_error=str(error), updated_at=now())
                    put_lease(runtime.db, fresh_l)
                runtime.db.commit()
                fail("spawn_uncertain", f"RuntimeBus timed out during session spawn ({lease_id}): {error}")

            # Step 4: Finalize claim, sync registration, and active lease
            stamp = now()
            runtime.db.execute("BEGIN IMMEDIATE")
            try:
                fresh_lease = get_lease(runtime.db, lease_id)
                if fresh_lease is None or fresh_lease["status"] != "provisioning":
                    fail("lease_state_changed", f"Lease {lease_id} changed state to {fresh_lease['status'] if fresh_lease else 'missing'} before activation")
                change = runtime.get("changes", task_id)
                change["owner"] = session_key
                change["swarm"]["session_key"] = session_key
                identity = {"provider": platform, "instance": "runtime-bus", "session": native_session_id, "workspace": wt_path}
                run = runtime._claim(change, {"identity": identity}, stamp)["run"]
                register_session(
                    runtime,
                    {
                        "run_id": run["id"],
                        "identity": identity,
                        "role": role,
                        "capture_scope": "task",
                        "executor_write_root": wt_path,
                        "source_ref": change["source_ref"],
                    },
                )
                lease.update(status="active", session_key=session_key, run_id=run["id"], updated_at=stamp)
                put_lease(runtime.db, lease)
                ev_payload = {
                    "request": {"action": "swarm_spawn", "change_id": task_id, "role": role, "platform": platform},
                    "result": {"lease": lease, "run_id": run["id"], "change": change},
                }
                runtime.db.execute(
                    "INSERT OR IGNORE INTO events(id,kind,payload,created_at) VALUES(?,?,?,?)",
                    (operation_id, "swarm_spawn", canonical(ev_payload), stamp),
                )
                runtime.db.commit()
                runtime.refresh_binding({"run": run, "operation_id": operation_id})
                return {"ok": True, "operation_id": operation_id, "change": change, "run": run, "lease": lease, "handoff_prompt": handoff_text}
            except BaseException:
                runtime.db.rollback()
                if self.bus is not None and session_key and not reuse_session:
                    try:
                        self.bus.interrupt(session_key, operation_id=f"{operation_id}:rollback", mode="emergency_stop")
                    except Exception:
                        pass
                self._compensate_lease(runtime, lease, remove_wt=wt_created, remove_branch=(wt_created and bool(branch)))
                raise
        finally:
            runtime.close()

    def land(self, req):
        return land_slice(self.ledger_root, req, vcs=self.vcs, bus=self.bus)

    def complete(self, req):
        return complete_slice(self.ledger_root, req, vcs=self.vcs, bus=self.bus)

    def abort(self, req):
        return abort_slice(self.ledger_root, req, vcs=self.vcs, bus=self.bus)

    def _compensate_lease(self, runtime, lease, *, remove_wt=False, remove_branch=False):
        if remove_wt and lease.get("worktree_path"):
            self.vcs.remove_worktree(lease["base_repo"], lease["worktree_path"], force=True)
        if remove_branch and lease.get("branch"):
            self.vcs.delete_branch(lease["base_repo"], lease["branch"], force=True)
        runtime.db.execute("BEGIN IMMEDIATE")
        lease.update(status="aborted", updated_at=now())
        put_lease(runtime.db, lease)
        runtime.db.commit()
