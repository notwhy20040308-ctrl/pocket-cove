"""Pure domain models and state machines for Issue, Idea, and Batch (L1/L2/L3 test decoupling)."""

from .errors import digest, fail, now, text

ISSUE_SEVERITIES = ("p0", "p1", "p2")
ISSUE_STATUSES = ("open", "in_batch", "fixed_unverified", "verified", "pending_acceptance", "closed", "wontfix")
ISSUE_DISPATCH_STATES = ("unassigned", "pending_pickup", "assigned", "in_progress")
IDEA_STATUSES = ("inbox", "exploring", "planned", "pending_acceptance", "shipped", "parked")
BATCH_STATUSES = ("collecting", "developing", "frozen", "verifying", "released", "failed")
NEGATIVE_VERDICTS = {"reject", "rejected", "fail", "failed", "changes_requested"}


def _optional_text(value):
    if value is None:
        return None
    if not isinstance(value, str):
        fail("invalid_input", "Expected a string value")
    cleaned = value.strip()
    return cleaned or None


def _string_or_empty(value):
    if value is None:
        return ""
    if not isinstance(value, str):
        fail("invalid_input", "Expected a string value")
    return value.strip()


def normalize_severity(value):
    raw = (value or "p1").strip().lower() if isinstance(value, str) else ""
    if raw not in ISSUE_SEVERITIES:
        fail("invalid_input", f"severity must be one of {', '.join(ISSUE_SEVERITIES)}")
    return raw


def normalize_dispatch_state(value, *, assignee_session_id=None):
    if value is None or (isinstance(value, str) and not value.strip()):
        return "assigned" if assignee_session_id else "unassigned"
    if not isinstance(value, str):
        fail("invalid_input", f"dispatch_state must be one of {', '.join(ISSUE_DISPATCH_STATES)}")
    raw = value.strip().lower()
    if raw not in ISSUE_DISPATCH_STATES:
        fail("invalid_input", f"dispatch_state must be one of {', '.join(ISSUE_DISPATCH_STATES)}")
    return raw


def normalize_issue_record(issue):
    out = dict(issue)
    assignee = out.get("assignee_session_id")
    out.setdefault("coordinator_session_id", None)
    out.setdefault("coordinator_label", None)
    out.setdefault("assignee_session_id", None)
    out.setdefault("assignee_label", None)
    if not out.get("dispatch_state") or out["dispatch_state"] not in ISSUE_DISPATCH_STATES:
        out["dispatch_state"] = "assigned" if assignee else "unassigned"
    return out


def normalize_tags(tags):
    if tags is None:
        return []
    if not isinstance(tags, list) or any(not isinstance(item, str) for item in tags):
        fail("invalid_input", "tags must be a list of strings")
    result = []
    seen = set()
    for item in tags:
        cleaned = item.strip()
        key = cleaned.casefold()
        if cleaned and key not in seen:
            seen.add(key)
            result.append(cleaned)
    return result


def new_issue(issue_id, payload, *, stamp=None):
    if not isinstance(payload, dict):
        fail("invalid_input", "Issue payload must be an object")
    ts = stamp or now()
    assignee_session_id = _optional_text(payload.get("assignee_session_id"))
    dispatch_state = normalize_dispatch_state(payload.get("dispatch_state"), assignee_session_id=assignee_session_id)
    return {
        "id": issue_id,
        "project": text(payload.get("project"), "project"),
        "title": text(payload.get("title"), "title"),
        "description": _string_or_empty(payload.get("description")),
        "severity": normalize_severity(payload.get("severity", "p1")),
        "module": _string_or_empty(payload.get("module")),
        "status": "open",
        "batch_id": None,
        "evidence_ref": _optional_text(payload.get("evidence_ref")),
        "source_ref": _optional_text(payload.get("source_ref")) or "manual",
        "fixed_commit": _optional_text(payload.get("fixed_commit")),
        "reopen_count": 0,
        "coordinator_session_id": _optional_text(payload.get("coordinator_session_id")),
        "coordinator_label": _optional_text(payload.get("coordinator_label")),
        "assignee_session_id": assignee_session_id,
        "assignee_label": _optional_text(payload.get("assignee_label")),
        "dispatch_state": dispatch_state,
        "created_at": ts,
        "updated_at": ts,
    }


def apply_issue_patch(issue, patch, *, stamp=None):
    if not isinstance(patch, dict):
        fail("invalid_input", "Patch payload must be an object")
    updated = normalize_issue_record(issue)
    detached_batch_id = None
    if "title" in patch:
        updated["title"] = text(patch["title"], "title")
    if "description" in patch:
        updated["description"] = _string_or_empty(patch["description"])
    if "severity" in patch:
        updated["severity"] = normalize_severity(patch["severity"])
    if "module" in patch:
        updated["module"] = _string_or_empty(patch["module"])
    if "evidence_ref" in patch:
        updated["evidence_ref"] = _optional_text(patch["evidence_ref"])
    if "source_ref" in patch:
        updated["source_ref"] = text(patch["source_ref"], "source_ref")
    if "fixed_commit" in patch:
        updated["fixed_commit"] = _optional_text(patch["fixed_commit"])
    if "coordinator_session_id" in patch:
        updated["coordinator_session_id"] = _optional_text(patch["coordinator_session_id"])
    if "coordinator_label" in patch:
        updated["coordinator_label"] = _optional_text(patch["coordinator_label"])
    if "assignee_session_id" in patch:
        prev_assignee = updated.get("assignee_session_id")
        new_assignee = _optional_text(patch["assignee_session_id"])
        updated["assignee_session_id"] = new_assignee
        if "dispatch_state" not in patch:
            if new_assignee and not prev_assignee and updated["dispatch_state"] == "unassigned":
                updated["dispatch_state"] = "assigned"
            elif not new_assignee:
                updated["dispatch_state"] = "unassigned"
    if "assignee_label" in patch:
        updated["assignee_label"] = _optional_text(patch["assignee_label"])
    if "dispatch_state" in patch:
        updated["dispatch_state"] = normalize_dispatch_state(
            patch["dispatch_state"], assignee_session_id=updated.get("assignee_session_id")
        )
    if "status" in patch and patch["status"] != issue["status"]:
        target = patch["status"]
        if target not in ISSUE_STATUSES:
            fail("invalid_input", f"status must be one of {', '.join(ISSUE_STATUSES)}")
        if target in {"in_batch", "fixed_unverified", "verified"} or (target == "closed" and issue["status"] != "pending_acceptance"):
            fail(
                "batch_gate_required",
                f"Transition to '{target}' must go through the Batch train (attach / L1 / L2 verify / L3 release)",
            )
        if target == "open":
            if issue["status"] in {"fixed_unverified", "verified", "pending_acceptance", "closed", "wontfix"}:
                updated["reopen_count"] = int(updated.get("reopen_count", 0)) + 1
            if updated.get("batch_id"):
                detached_batch_id = updated["batch_id"]
                updated["batch_id"] = None
            updated["status"] = "open"
        elif target == "pending_acceptance":
            if issue["status"] == "closed":
                fail("state_conflict", "Reopen a closed issue before marking pending_acceptance")
            if updated.get("batch_id") and issue["status"] in {"in_batch", "fixed_unverified", "verified"}:
                detached_batch_id = updated["batch_id"]
                updated["batch_id"] = None
            updated["status"] = "pending_acceptance"
        elif target == "closed":
            updated["status"] = "closed"
        elif target == "wontfix":
            if issue["status"] == "closed":
                fail("state_conflict", "Reopen a closed issue before marking wontfix")
            if updated.get("batch_id"):
                detached_batch_id = updated["batch_id"]
                updated["batch_id"] = None
            updated["status"] = "wontfix"
    updated["updated_at"] = stamp or now()
    return updated, detached_batch_id


def new_idea(idea_id, payload, *, stamp=None):
    if not isinstance(payload, dict):
        fail("invalid_input", "Idea payload must be an object")
    status = payload.get("status", "inbox")
    if status not in IDEA_STATUSES:
        fail("invalid_input", f"status must be one of {', '.join(IDEA_STATUSES)}")
    ts = stamp or now()
    return {
        "id": idea_id,
        "project": text(payload.get("project"), "project"),
        "title": text(payload.get("title"), "title"),
        "notes": _string_or_empty(payload.get("notes")),
        "tags": normalize_tags(payload.get("tags")),
        "status": status,
        "promoted_to": None,
        "source_ref": _optional_text(payload.get("source_ref")) or "manual",
        "created_at": ts,
        "updated_at": ts,
    }


def apply_idea_patch(idea, patch, *, stamp=None):
    if not isinstance(patch, dict):
        fail("invalid_input", "Patch payload must be an object")
    updated = dict(idea)
    if "title" in patch:
        updated["title"] = text(patch["title"], "title")
    if "notes" in patch:
        updated["notes"] = _string_or_empty(patch["notes"])
    if "append_note" in patch:
        extra = text(patch["append_note"], "append_note")
        updated["notes"] = f"{updated['notes']}\n{extra}".strip() if updated.get("notes") else extra
    if "tags" in patch:
        updated["tags"] = normalize_tags(patch["tags"])
    if "source_ref" in patch:
        updated["source_ref"] = text(patch["source_ref"], "source_ref")
    if "status" in patch:
        target = patch["status"]
        if target not in IDEA_STATUSES:
            fail("invalid_input", f"status must be one of {', '.join(IDEA_STATUSES)}")
        updated["status"] = target
    updated["updated_at"] = stamp or now()
    return updated


def build_promoted_issue_payload(idea, request):
    req = request if isinstance(request, dict) else {}
    tags = idea.get("tags") or []
    out = {
        "project": idea["project"],
        "title": _optional_text(req.get("title")) or idea["title"],
        "description": _string_or_empty(req.get("description")) if "description" in req else idea.get("notes", ""),
        "severity": req.get("severity", "p1"),
        "module": _string_or_empty(req.get("module")) if "module" in req else (tags[0] if tags else ""),
        "evidence_ref": _optional_text(req.get("evidence_ref")),
        "source_ref": _optional_text(req.get("source_ref")) or f"idea:{idea['id']}",
    }
    for key in ("coordinator_session_id", "coordinator_label", "assignee_session_id", "assignee_label", "dispatch_state"):
        if key in req:
            out[key] = req[key]
    return out


def new_batch(batch_id, payload, *, stamp=None):
    if not isinstance(payload, dict):
        fail("invalid_input", "Batch payload must be an object")
    ts = stamp or now()
    return {
        "id": batch_id,
        "project": text(payload.get("project"), "project"),
        "title": text(payload.get("title"), "title"),
        "status": "collecting",
        "issue_ids": [],
        "l1_checks": {},
        "l2_gate": {
            "status": "pending",
            "command": None,
            "evidence_ref": None,
            "review_verdict": None,
            "at": None,
        },
        "l3_smoke": {
            "status": "pending",
            "release_version": None,
            "at": None,
        },
        "created_at": ts,
        "updated_at": ts,
    }


def ensure_batch_mutable(batch):
    if batch["status"] in {"frozen", "verifying", "released"}:
        fail("batch_frozen", f"Batch {batch['id']} is {batch['status']}; cannot modify issues or L1 checks")


def validate_attach_issue(batch, issue):
    if issue["project"].casefold() != batch["project"].casefold():
        fail("project_scope", f"Issue {issue['id']} belongs to project {issue['project']}, not {batch['project']}")
    if issue.get("batch_id") and issue["batch_id"] != batch["id"]:
        fail("issue_in_other_batch", f"Issue {issue['id']} is already assigned to batch {issue['batch_id']}")
    if issue["status"] != "open":
        fail("state_conflict", f"Issue {issue['id']} must be open to join a batch (current: {issue['status']})")


def validate_l1_request(batch, request, *, stamp=None):
    ensure_batch_mutable(batch)
    if not isinstance(request, dict):
        fail("invalid_input", "L1 check payload must be an object")
    issue_id = text(request.get("issue_id"), "issue_id")
    if issue_id not in batch["issue_ids"]:
        fail("state_conflict", f"Issue {issue_id} is not attached to batch {batch['id']}")
    passed = request.get("passed", True)
    if not isinstance(passed, bool):
        fail("invalid_input", "passed must be a boolean")
    summary = text(request.get("summary"), "summary")
    commit = _optional_text(request.get("commit"))
    return issue_id, {"passed": passed, "summary": summary, "commit": commit, "at": stamp or now()}


def validate_freeze(batch, issues_by_id, *, stamp=None):
    if batch["status"] not in {"developing", "failed"}:
        fail("state_conflict", f"Batch {batch['id']} cannot be frozen from state '{batch['status']}'")
    if not batch["issue_ids"]:
        fail("state_conflict", f"Batch {batch['id']} has no issues to freeze")
    incomplete, snapshot_items = [], []
    for iid in sorted(batch["issue_ids"]):
        check = (batch.get("l1_checks") or {}).get(iid)
        issue = issues_by_id.get(iid)
        if not check or check.get("passed") is not True or not issue or issue["status"] not in {"fixed_unverified", "verified"}:
            incomplete.append(iid)
        else:
            snapshot_items.append({"id": iid, "commit": check.get("commit"), "at": check.get("at"), "summary": check.get("summary")})
    if incomplete:
        fail("l1_incomplete", f"All batch issues must pass L1 fast check before freeze: {', '.join(incomplete)}")
    prev_round = int((batch.get("frozen_candidate") or {}).get("round") or 0)
    return {
        "round": prev_round + 1,
        "digest": digest({"batch_id": batch["id"], "items": snapshot_items}),
        "issue_ids": list(batch["issue_ids"]),
        "frozen_at": stamp or now(),
    }


def validate_l2_verify(batch, request, *, stamp=None):
    if batch["status"] not in {"frozen", "verifying"}:
        fail("batch_not_frozen", f"Batch {batch['id']} must be frozen before L2 verification (current: {batch['status']})")
    if not isinstance(request, dict) or not isinstance(request.get("passed"), bool):
        fail("invalid_input", "L2 verify requires boolean field 'passed'")
    passed = request["passed"]
    verdict = _optional_text(request.get("review_verdict"))
    evidence_ref = _optional_text(request.get("evidence_ref"))
    failed_ids = request.get("failed_issue_ids") or []
    if not isinstance(failed_ids, list) or any(not isinstance(x, str) or not x.strip() for x in failed_ids):
        fail("invalid_input", "failed_issue_ids must be a list of issue IDs")
    failed_ids = list(dict.fromkeys(x.strip() for x in failed_ids))
    unknown = [iid for iid in failed_ids if iid not in batch["issue_ids"]]
    if unknown:
        fail("invalid_input", f"failed_issue_ids not in batch {batch['id']}: {', '.join(unknown)}")
    frozen = batch.get("frozen_candidate") or {}
    req_digest = _optional_text(request.get("candidate_digest"))
    req_round = request.get("freeze_round")
    if req_digest and frozen.get("digest") and req_digest != frozen["digest"]:
        fail("candidate_mismatch", "L2 evidence candidate_digest does not match frozen batch candidate")
    if req_round is not None and frozen.get("round") and req_round != frozen["round"]:
        fail("candidate_mismatch", "L2 evidence freeze_round does not match current frozen round")
    if passed:
        if failed_ids:
            fail("l2_failed_issues_present", "Cannot pass L2 verification with non-empty failed_issue_ids")
        if not verdict or verdict.casefold() != "approved":
            fail("review_not_approved", f"L2 verification pass requires explicit review_verdict='approved' (got: {verdict or 'missing'})")
        if not evidence_ref:
            fail("review_evidence_required", "L2 verification pass requires independent review evidence_ref")
        if frozen.get("digest") and not req_digest:
            fail("candidate_mismatch", "L2 verification pass requires explicit candidate_digest matching frozen batch")
        if frozen.get("round") and req_round is None:
            fail("candidate_mismatch", "L2 verification pass requires explicit freeze_round matching frozen batch")
    gate = {
        "status": "passed" if passed else "failed",
        "command": _optional_text(request.get("command")),
        "evidence_ref": evidence_ref,
        "review_verdict": "approved" if passed else (verdict or "rejected"),
        "candidate_digest": frozen.get("digest"),
        "freeze_round": frozen.get("round"),
        "at": stamp or now(),
    }
    if not passed and failed_ids:
        gate["failed_issue_ids"] = failed_ids
    return passed, gate, failed_ids


def validate_l3_release(batch, request, *, stamp=None):
    l2 = batch.get("l2_gate") or {}
    frozen = batch.get("frozen_candidate") or {}
    l2_ok = (
        batch["status"] == "verifying"
        and l2.get("status") == "passed"
        and (l2.get("review_verdict") or "").casefold() == "approved"
        and bool(l2.get("evidence_ref"))
        and not (l2.get("failed_issue_ids") or [])
        and (not frozen.get("digest") or l2.get("candidate_digest") == frozen["digest"])
        and (not frozen.get("round") or l2.get("freeze_round") == frozen["round"])
    )
    if not l2_ok:
        fail("l2_gate_required", f"Batch {batch['id']} requires persisted approved L2 verification on the same frozen candidate before L3 release")
    if not isinstance(request, dict):
        fail("invalid_input", "L3 release payload must be an object")
    if not isinstance(request.get("passed"), bool):
        fail("invalid_input", "L3 release requires explicit boolean field 'passed'")
    passed = request["passed"]
    await_acceptance = request.get("await_acceptance", False)
    if not isinstance(await_acceptance, bool):
        fail("invalid_input", "L3 release field 'await_acceptance' must be a boolean")
    req_digest = _optional_text(request.get("candidate_digest"))
    req_round = request.get("freeze_round")
    if req_digest and frozen.get("digest") and req_digest != frozen["digest"]:
        fail("candidate_mismatch", "L3 release candidate_digest does not match frozen batch candidate")
    if req_round is not None and frozen.get("round") and req_round != frozen["round"]:
        fail("candidate_mismatch", "L3 release freeze_round does not match current frozen batch")
    release_version = text(request.get("release_version"), "release_version")
    evidence_ref = _optional_text(request.get("evidence_ref"))
    failed_ids = request.get("failed_issue_ids") or []
    if not isinstance(failed_ids, list) or any(not isinstance(x, str) or not x.strip() for x in failed_ids):
        fail("invalid_input", "failed_issue_ids must be a list of issue IDs")
    failed_ids = list(dict.fromkeys(x.strip() for x in failed_ids))
    unknown = [iid for iid in failed_ids if iid not in batch["issue_ids"]]
    if unknown:
        fail("invalid_input", f"failed_issue_ids not in batch {batch['id']}: {', '.join(unknown)}")
    if passed:
        if failed_ids:
            fail("l3_failed_issues_present", "Cannot pass L3 release with non-empty failed_issue_ids")
        if not evidence_ref:
            fail("review_evidence_required", "L3 release pass requires smoke evidence_ref")
        if frozen.get("digest") and not req_digest:
            fail("candidate_mismatch", "L3 release pass requires explicit candidate_digest matching frozen batch")
        if frozen.get("round") and req_round is None:
            fail("candidate_mismatch", "L3 release pass requires explicit freeze_round matching frozen batch")
    smoke = {
        "status": "passed" if passed else "failed",
        "release_version": release_version,
        "candidate_digest": frozen.get("digest"),
        "freeze_round": frozen.get("round"),
        "at": stamp or now(),
    }
    if passed and await_acceptance:
        smoke["await_acceptance"] = True
    if evidence_ref:
        smoke["evidence_ref"] = evidence_ref
    return passed, smoke, failed_ids
