"""Ledger action handlers separated from Runtime connection/snapshot plumbing."""

import json
from pathlib import Path

from ..domain.dag import newly_unlocked_dependents, validate_depends_on, validate_parent
from ..domain.errors import canonical, contained, fail, file_digest, normalized_identity, realpath, text, timestamp
from ..domain.handoff import validate_handoff
from ..domain.task_rules import assert_claimable, reopen_candidate, required_criteria, resume_authorization, validate_budget, validate_verifier
from ..domain.write_scopes import check_physical_conflict, normalize as normalize_write_scope
from .swarm_store import lease_for_change, put_lease, swarm_installed
from .sync_store import artifact_roots, bind_claimed_project, registrations


def _git_head_sha(repo_path):
    """Pure-filesystem HEAD SHA reader for git repos and linked worktrees (no subprocess in storage layer)."""
    try:
        dot_git = Path(repo_path) / ".git"
        if dot_git.is_file():
            first = dot_git.read_text(encoding="utf-8", errors="replace").strip()
            if not first.startswith("gitdir:"):
                return None
            git_dir = Path(first.split(":", 1)[1].strip())
            if not git_dir.is_absolute():
                git_dir = (Path(repo_path) / git_dir).resolve()
        elif dot_git.is_dir():
            git_dir = dot_git
        else:
            return None
        head_val = (git_dir / "HEAD").read_text(encoding="utf-8", errors="replace").strip()
        if not head_val.startswith("ref:"):
            return head_val if len(head_val) >= 40 else None
        ref_rel = head_val.split(":", 1)[1].strip()
        common_file = git_dir / "commondir"
        common_dir = (git_dir / common_file.read_text(encoding="utf-8").strip()).resolve() if common_file.is_file() else git_dir
        for base in (git_dir, common_dir):
            ref_path = base / ref_rel
            if ref_path.is_file():
                return ref_path.read_text(encoding="utf-8", errors="replace").strip()
            packed = base / "packed-refs"
            if packed.is_file():
                for line in packed.read_text(encoding="utf-8", errors="replace").splitlines():
                    if not line or line.startswith(("#", "^")):
                        continue
                    parts = line.split(" ", 1)
                    if len(parts) == 2 and parts[1].strip() == ref_rel:
                        return parts[0].strip()
        return None
    except OSError:
        return None


def apply_create(runtime, request):
    if not isinstance(request.get("change"), dict):
        fail("invalid_input", "change requires an object")
    data = dict(request["change"])
    for field in ("id", "project", "title", "source_ref", "next_action", "review_at"):
        text(data.get(field), field)
    auth = data.get("authorization", {})
    if not isinstance(auth, dict) or auth.get("status") != "approved":
        fail("scope_pending", "A0 creation requires the verified source and explicit adopted scope")
    for field in ("ref", "scope"):
        text(auth.get(field), "authorization." + field)
    data["review_at"] = timestamp(data["review_at"])
    resume_refs = data.get("resume_authorizations", [])
    if not isinstance(resume_refs, list) or any(not isinstance(x, str) or not x.strip() for x in resume_refs):
        fail("invalid_input", "resume_authorizations requires a list of exact source references")
    data["write_root"] = realpath(data.get("write_root"))
    if "write_scope" in data:
        data["write_scope"] = normalize_write_scope(data["write_root"], data["write_scope"])
    if "budget" in data and data["budget"] is not None:
        data["budget"] = validate_budget(data["budget"])
    if "verifier" in data and data["verifier"] is not None:
        data["verifier"] = validate_verifier(data["verifier"], root_dir=data["write_root"])
    if runtime.db.execute("SELECT 1 FROM changes WHERE id=?", (data["id"],)).fetchone():
        fail("already_exists", data["id"])
    unblocks_id = None
    if "unblocks" in data:
        unblocks_id = text(data["unblocks"], "unblocks")
        downstream = runtime.get("changes", unblocks_id)
        if downstream["state"] not in {"ready", "active", "waiting", "paused"}:
            fail("state_conflict", "Link the prerequisite to an open downstream task")
    if "parent_id" in data or "depends_on" in data or unblocks_id is not None:
        all_changes = {row["id"]: row for row in (json.loads(r[0]) for r in runtime.db.execute("SELECT payload FROM changes"))}
        if "parent_id" in data:
            data["parent_id"] = validate_parent(data["id"], data["project"], data.get("parent_id"), all_changes)
        if "depends_on" in data or unblocks_id is not None:
            deps = validate_depends_on(data["id"], data["project"], data.get("parent_id"), data.get("depends_on"), all_changes, unblocks=unblocks_id)
            if "depends_on" in data:
                data["depends_on"] = deps
    data.update(state="ready", generation=1, revision=1, last_progress_at=None, resume_authorizations=[], active_run_id=None)
    runtime.put("changes", data)
    return {"change": data}


def apply_lifecycle(runtime, action, request, stamp):
    data = runtime.get("changes", request["change_id"])
    if request.get("expected_revision") != data["revision"]:
        fail("revision_conflict", f"Current revision is {data['revision']}")
    source = text(request.get("source_ref"), "source_ref")
    if action == "pause":
        if data["state"] in {"done", "cancelled"}:
            fail("state_conflict", "The delivered result retains its completed scope")
        if data["state"] == "paused":
            fail("paused", "Read the current pause record")
        data.update(resume_state=data["state"], state="paused", pause_source=source, resume_condition=text(request.get("resume_condition"), "resume_condition"))
        if swarm_installed(runtime.db):
            active_lease = lease_for_change(runtime.db, data["id"], statuses=("active",))
            if active_lease is not None:
                # P0-01: Keep write-scope locked in stop_pending until native stop is confirmed
                next_st = "stop_pending" if active_lease.get("session_key") else "aborted"
                active_lease.update(status=next_st, abort_mode="pause", abort_reason=data["resume_condition"], updated_at=stamp)
                put_lease(runtime.db, active_lease)
    elif action == "authorize_resume":
        data["resume_authorizations"].append(resume_authorization(data, request, source))
    elif action == "rework":
        if data["state"] != "waiting":
            fail("state_conflict", "Rework applies to a submitted candidate awaiting validation")
        reopen_candidate(data, source, text(request.get("next_action"), "next_action"))
    else:
        if data["state"] != "paused":
            fail("state_conflict", "Resume applies to the recorded paused state")
        if request.get("claim") is True or "pause_generation" in request:
            authorization = resume_authorization(data, request, source)
            for prior in data["resume_authorizations"]:
                if (prior["ref"], prior["pause_generation"]) == (source, data["generation"]):
                    if prior != authorization:
                        fail("resume_source_conflict", "Use the recorded evidence and verifier for this source")
                    break
            else:
                data["resume_authorizations"].append(authorization)
        if request.get("claim") is True:
            all_changes = {row["id"]: row for row in (json.loads(r[0]) for r in runtime.db.execute("SELECT payload FROM changes"))}
            assert_claimable(data, all_changes, allow_paused=True)
            restored = data["resume_state"]
            next_action = request.get("next_action")
            if restored == "waiting":
                reopen_candidate(data, source, text(next_action, "next_action"))
            elif restored in {"ready", "active"}:
                if next_action is not None:
                    data["next_action"] = text(next_action, "next_action")
            else:
                fail("state_conflict", "Resume and start applies to paused work")
            data.update(generation=data["generation"] + 1, state="ready", resume_source=source, active_run_id=None)
            return {**runtime._claim(data, request, stamp), "change": data}
        if not any(x["ref"] == source and x["pause_generation"] == data["generation"] for x in data["resume_authorizations"]):
            fail("resume_authorization_missing", "Use authorize_resume with the original source, current pause_generation and revision")
        data.update(state=data["resume_state"], resume_source=source, active_run_id=None)
    data.update(generation=data["generation"] + (0 if action == "authorize_resume" else 1), revision=data["revision"] + 1)
    runtime.put("changes", data)
    return {"change": data}


def apply_execution(runtime, action, request, stamp):
    run = runtime.resolve(request["identity"], request.get("run_id"))
    if action == "observe":
        observation = request["observation"]
        run["last_observed_at"] = stamp
        result = {"run_id": run["id"], "observation": observation}
    else:
        data = runtime.assert_active(run)
        if request.get("expected_revision") != data["revision"]:
            fail("revision_conflict", f"Current revision is {data['revision']}")
        if action in {"progress", "wait", "report_failure"}:
            data["next_action"] = text(request.get("next_action"), "next_action")
            data["last_progress_at"] = stamp
            result = {"run_id": run["id"], "summary": text(request.get("summary"), "summary")}
            data["last_progress_summary"] = result["summary"]
            if action == "progress":
                data.pop("execution_status", None)
            else:
                data["execution_status"] = {
                    "kind": action,
                    "summary": result["summary"],
                    "waiting_on": text(request.get("waiting_on"), "waiting_on"),
                    "next_owner": text(request.get("next_owner"), "next_owner"),
                    "source_ref": text(request.get("source_ref"), "source_ref"),
                    "at": stamp,
                }
                if action == "report_failure":
                    layer = request.get("failure_layer")
                    if layer not in {"tool_before_process", "apm_business", "execution"}:
                        fail("failure_layer", "Select the observed failure layer")
                    data["execution_status"]["failure_layer"] = layer
        else:
            roots = artifact_roots(runtime, run, request["identity"])
            if request.get("handoff") is not None or any(x["change_id"] == data["id"] for x in registrations(runtime)):
                handoff_input = request.get("handoff")
                if isinstance(handoff_input, dict) and "artifacts" not in handoff_input:
                    candidate_path = realpath(request.get("artifact"))
                    if not any(contained(candidate_path, root) for root in roots):
                        fail("artifact_scope", "Select the candidate inside the adopted roots")
                    handoff_input = {**handoff_input, "artifacts": [{"path": candidate_path, "sha256": file_digest(candidate_path)}]}
                handoff = validate_handoff(handoff_input)
                if handoff["receiver"] != request.get("receiver") or handoff["next_action"] != request.get("next_action"):
                    fail("handoff_conflict", "Use the same receiver and next action in the submitted handoff")
                data["handoff"] = {**handoff, "executor_identity": normalized_identity(request["identity"]), "recorded_at": stamp}
            path = Path(realpath(request.get("artifact")))
            if not any(contained(str(path), root) for root in roots):
                fail("artifact_scope", "Submit an artifact inside the adopted write root")
            if data.get("handoff") and any(not any(contained(x["path"], root) for root in roots) for x in data["handoff"]["artifacts"]):
                fail("artifact_scope", "Select handoff artifacts inside the adopted roots")
            artifact_sha = file_digest(path)
            run.update(state="submitted", artifact={"path": str(path), "sha256": artifact_sha})
            submitted = {"run_id": run["id"], "artifact": run["artifact"], "scope_revision": data.get("revision", 1)}
            swarm_info = data.get("swarm") or {}
            cand_sha = request.get("candidate_sha") or (_git_head_sha(data["write_root"]) if swarm_info.get("branch") else None)
            base_sha = request.get("base_sha") or swarm_info.get("base_commit")
            target_ref = request.get("target_ref") or swarm_info.get("target_branch")
            if cand_sha:
                submitted["candidate_sha"] = text(cand_sha, "candidate_sha")
            if base_sha:
                submitted["base_sha"] = text(base_sha, "base_sha")
            if target_ref:
                submitted["target_ref"] = text(target_ref, "target_ref")
            if "release_ref" in request:
                submitted["release_ref"] = text(request["release_ref"], "release_ref")
            data.update(
                state="waiting",
                waiting_on="validation",
                active_run_id=None,
                candidate_round=data.get("candidate_round", 0) + 1,
                receiver=text(request.get("receiver"), "receiver"),
                next_action=text(request.get("next_action"), "next_action"),
                validation_ref=text(request.get("validation_ref"), "validation_ref"),
                submitted_candidate=submitted,
            )
            data.pop("execution_status", None)
            result = {"run_id": run["id"], "artifact": run["artifact"]}
        data["revision"] += 1
        runtime.put("changes", data)
        result["change"] = data
    runtime.put("runs", run)
    return result


def apply_review(runtime, action, request, stamp):
    data = runtime.get("changes", request["change_id"])
    if request.get("expected_revision") != data["revision"]:
        fail("revision_conflict", f"Current revision is {data['revision']}")
    previous_owner = None
    if action == "map_criteria":
        if data["state"] in {"done", "cancelled", "paused"}:
            fail("state_conflict", "Map criteria for an open adopted scope")
        updated = {**data, "criteria": request.get("criteria")}
        required_criteria(updated)
        data.setdefault("criteria_history", []).append({"criteria": data.get("criteria", []), "revision": data.get("criteria_revision", 1)})
        data.update(criteria=updated["criteria"], criteria_revision=data.get("criteria_revision", 1) + 1, criteria_source=text(request.get("source_ref"), "source_ref"))
        if request.get("evidence_root"):
            adopted = realpath(request["evidence_root"])
            allowed = list(runtime.allowed_evidence_roots) + [realpath(data["write_root"])]
            if data.get("evidence_root"):
                allowed.append(realpath(data["evidence_root"]))
            if not any(contained(adopted, root) for root in allowed):
                fail("evidence_scope", "Adopt this manager project test root with its source reference")
            data["evidence_root"] = adopted
    elif action == "assign":
        if data["state"] in {"done", "cancelled"}:
            fail("state_conflict", "Assign an open change")
        previous_owner = data.get("owner")
        data["owner"] = text(request.get("owner"), "owner")
        data["next_action"] = text(request.get("next_action"), "next_action")
    else:
        if data["state"] != "waiting" or not data.get("submitted_candidate"):
            fail("candidate_required", "Submit a fixed candidate for acceptance")
        required = required_criteria(data)
        candidate = data["submitted_candidate"]["artifact"]
        if file_digest(candidate["path"]) != candidate["sha256"]:
            fail("candidate_changed", "Submit the changed artifact as a new candidate")
        if action == "record_acceptance":
            if request.get("status") not in {"pass", "fail"}:
                fail("invalid_input", "Acceptance status is pass or fail")
            checks = request.get("checks", [request])
            if not isinstance(checks, list) or not checks or any(not isinstance(row, dict) for row in checks):
                fail("invalid_input", "Provide a non-empty list of acceptance checks")
            if "checks" in request and ("criterion_id" in request or "evidence_path" in request):
                fail("invalid_input", "Use one acceptance request format")
            criterion_ids = {x["id"] for x in data["criteria"]}
            roots = [realpath(root) for root in (data["write_root"], data.get("evidence_root")) if root]
            common = {
                "status": request["status"],
                "verifier": text(request.get("verifier"), "verifier"),
                "source_ref": text(request.get("source_ref"), "source_ref"),
                "candidate_sha256": candidate["sha256"],
                "candidate_git_sha": data["submitted_candidate"].get("candidate_sha"),
                "criteria_revision": data.get("criteria_revision", 1),
                "candidate_round": data.get("candidate_round", 0),
                "recorded_at": stamp,
            }
            receipts, hashes = {}, {}
            for check in checks:
                criterion = check.get("criterion_id")
                if not isinstance(criterion, str) or criterion not in criterion_ids:
                    fail("criterion_missing", "Select a criterion from this goal")
                if criterion in receipts:
                    fail("invalid_input", "Record each criterion once per request")
                path = realpath(check.get("evidence_path"))
                if not any(contained(path, root) for root in roots):
                    fail("evidence_scope", "Read evidence within the adopted project or test root")
                if path not in hashes:
                    hashes[path] = file_digest(path)
                receipts[criterion] = {**common, "criterion_id": criterion, "path": path, "sha256": hashes[path]}
            data.setdefault("acceptance_history", []).extend(receipts.values())
            data.setdefault("acceptance", {}).update(receipts)
        else:
            for criterion in required:
                evidence = data.get("acceptance", {}).get(criterion["id"], {})
                if (
                    evidence.get("status") != "pass"
                    or evidence.get("candidate_sha256") != candidate["sha256"]
                    or evidence.get("criteria_revision") != data.get("criteria_revision", 1)
                    or evidence.get("candidate_round") != data.get("candidate_round", 0)
                ):
                    fail("acceptance_incomplete", f"Verify current candidate criterion {criterion['id']}")
                if file_digest(evidence["path"]) != evidence["sha256"]:
                    fail("evidence_changed", f"Revalidate criterion {criterion['id']}")
            text(request.get("source_ref"), "source_ref")
            if request.get("landed_commit"):
                # P0-03: landed_commit MUST match an active verified landing reservation (no forged strings)
                lcommit, lop = text(request["landed_commit"], "landed_commit"), request.get("land_operation_id")
                landing = lease_for_change(runtime.db, data["id"], statuses=("landing",)) if swarm_installed(runtime.db) else None
                valid_hex = len(lcommit) >= 7 and all(ch in "0123456789abcdefABCDEF" for ch in lcommit)
                if not landing or not lop or (landing.get("landing_meta") or {}).get("operation_id") != lop or not valid_hex:
                    fail("land_receipt_required", "landed_commit must come from a verified swarm landing transaction")
                data.setdefault("swarm", {})["landed_commit"] = lcommit
            swarm_meta = data.get("swarm") or {}
            if swarm_meta.get("role") == "worker" and swarm_meta.get("branch") and not swarm_meta.get("landed_commit"):
                fail("swarm_land_required", "Land writable worker slice via swarm-land before completing")
            if swarm_installed(runtime.db):
                active_lease = lease_for_change(runtime.db, data["id"])
                if active_lease is not None:
                    if active_lease["role"] == "worker" and not (data.get("swarm") or {}).get("landed_commit"):
                        fail("swarm_land_required", "Land writable worker slice via swarm-land before completing")
                    if active_lease["role"] == "reviewer":
                        active_lease.update(status="completed", completed_at=stamp, completion_source=request["source_ref"], updated_at=stamp)
                        put_lease(runtime.db, active_lease)
            data.update(state="done", completed_at=stamp, completion_source=request["source_ref"], next_action="已交付；后续变化按新范围接纳")
            for field in ("waiting_on", "receiver"):
                data.pop(field, None)
    data["revision"] += 1
    runtime.put("changes", data)
    result = {"change": data}
    if action == "assign":
        result["previous_owner"] = previous_owner
    if action == "complete":
        all_changes = {row["id"]: row for row in (json.loads(r[0]) for r in runtime.db.execute("SELECT payload FROM changes"))}
        unlocked = newly_unlocked_dependents(data["id"], all_changes)
        if unlocked:
            result["unlocked_tasks"] = [item["id"] for item in unlocked]
            for item in unlocked:
                ev_id = f"unlock-{request['operation_id']}-{item['id']}"
                runtime.db.execute(
                    "INSERT OR IGNORE INTO events(id,kind,payload,created_at) VALUES(?,?,?,?)",
                    (
                        ev_id,
                        "dependency_unlocked",
                        canonical({"request": {"change_id": item["id"], "unlocked_by": data["id"]}, "result": {"change_id": item["id"], "unlocked_by": data["id"], "auto_wake": bool(item.get("auto_wake"))}}),
                        stamp,
                    ),
                )
    return result


def apply_correlate(runtime, request):
    unresolved = runtime.get("unresolved", request["observation_id"])
    original = unresolved["request"]
    source = text(request.get("source_ref"), "source_ref")
    text(request.get("reason"), "reason")
    scope = request.get("scope", "task")
    if scope == "session":
        event = runtime.db.execute("SELECT sequence FROM events WHERE id=?", (unresolved["id"],)).fetchone()
        identity = normalized_identity(original["identity"])
        adopted = runtime.db.execute(
            """SELECT payload FROM events WHERE kind='register_session' AND sequence<?
            AND json_extract(payload,'$.result.registration.identity.provider')=?
            AND json_extract(payload,'$.result.registration.identity.instance')=?
            AND json_extract(payload,'$.result.registration.identity.session')=?
            AND json_extract(payload,'$.result.registration.identity.workspace')=? ORDER BY sequence DESC LIMIT 1""",
            (event[0] if event else 0, *(identity[k] for k in ("provider", "instance", "session", "workspace"))),
        ).fetchone()
        registration = json.loads(adopted[0])["result"]["registration"] if adopted else {}
        if registration.get("capture_scope") != "session":
            fail("session_scope_unconfirmed", "Confirm the registered session scope at observation time")
        if unresolved["status"] == "correlated" and unresolved.get("scope") != "session":
            fail("correlation_scope_conflict", "Read the existing task correlation before changing scope")
        if unresolved["status"] != "correlated":
            unresolved.update(status="correlated", scope="session", correlation_source=source, correlation_reason=request["reason"])
        result = {"observation": original["observation"], "scope": "session", "resolved_observation": unresolved["id"]}
    elif scope == "task":
        if unresolved.get("scope") == "session":
            fail("correlation_scope_conflict", "Retain the confirmed session observation")
        run = runtime.resolve(original["identity"], request["run_id"])
        if original.get("change_id") and original["change_id"] != run["change_id"]:
            fail("binding_mismatch", "Correlate with the originally requested change")
        unresolved.update(status="correlated", run_id=run["id"], correlation_source=source, correlation_reason=request["reason"])
        result = {"observation": unresolved}
    else:
        fail("invalid_scope", "Choose task or confirmed session scope")
    runtime.put("unresolved", unresolved)
    return result


def apply_set_dependencies(runtime, request):
    data = runtime.get("changes", request["change_id"])
    if request.get("expected_revision") != data["revision"]:
        fail("revision_conflict", f"Current revision is {data['revision']}")
    if data["state"] in {"done", "cancelled"}:
        fail("state_conflict", "Update dependencies on an open task")
    all_changes = {row["id"]: row for row in (json.loads(r[0]) for r in runtime.db.execute("SELECT payload FROM changes"))}
    if "parent_id" in request:
        data["parent_id"] = validate_parent(data["id"], data["project"], request["parent_id"], all_changes)
    if "unblocks" in request:
        unblocks_val = text(request["unblocks"], "unblocks") if request["unblocks"] is not None else None
        if unblocks_val is not None:
            downstream = runtime.get("changes", unblocks_val)
            if downstream["state"] not in {"ready", "active", "waiting", "paused"}:
                fail("state_conflict", "Link the prerequisite to an open downstream task")
        data["unblocks"] = unblocks_val
    if "depends_on" in request or "unblocks" in request:
        deps_in = request["depends_on"] if "depends_on" in request else data.get("depends_on")
        data["depends_on"] = validate_depends_on(data["id"], data["project"], data.get("parent_id"), deps_in, all_changes, unblocks=data.get("unblocks"))
    data["revision"] += 1
    runtime.put("changes", data)
    return {"change": data}


def apply_start(runtime, request, stamp):
    data = runtime.get("changes", request["change_id"])
    if data["state"] == "paused":
        fail("paused", "Use the recorded resume source before starting")
    if data["authorization"]["status"] != "approved":
        fail("scope_pending", "Confirm the scope first")
    if request.get("expected_revision") != data["revision"]:
        fail("revision_conflict", f"Current revision is {data['revision']}")
    if data["state"] == "waiting":
        fail("candidate_waiting", "Read the submitted candidate; use explicit rework for a new work round")
    if data["state"] not in {"ready", "active"}:
        fail("state_conflict", "Start ready work or resume its current active run")
    all_changes = {row["id"]: row for row in (json.loads(r[0]) for r in runtime.db.execute("SELECT payload FROM changes"))}
    assert_claimable(data, all_changes)
    result = runtime._claim(data, request, stamp)
    result.update(bind_claimed_project(runtime, result["run"], data))
    return result


def apply_expand_write_scope(runtime, request):
    run = runtime.resolve(request["identity"], request.get("run_id"))
    data = runtime.assert_active(run)
    if request.get("expected_revision") != data["revision"]:
        fail("revision_conflict", f"Current revision is {data['revision']}")
    if "write_scope" not in data:
        fail("write_scope_missing", "Start an explicitly scoped task to expand its write scope")
    added = normalize_write_scope(data["write_root"], request.get("write_scope"))
    scope = normalize_write_scope(data["write_root"], data["write_scope"] + added)
    check_physical_conflict({**data, "write_scope": scope}, runtime.active_changes(exclude_id=data["id"]))
    if scope != data["write_scope"]:
        data.update(write_scope=scope, revision=data["revision"] + 1)
        runtime.put("changes", data)
    return {"change": data, "run_id": run["id"]}
