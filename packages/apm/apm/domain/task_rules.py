"""Task state machine, criteria validation, and lifecycle transition rules."""

from pathlib import Path

from .errors import contained, fail, file_digest, realpath, require_text, text, text_list, timestamp

STATES = {"ready", "active", "waiting", "failed", "paused", "done", "cancelled"}
WAITS = {"decision", "validation", "review", "return", "adoption", "other"}
TERMINAL = {"done", "cancelled"}
TRANSITIONS = {
    "ready": {"active", "waiting", "paused", "cancelled"},
    "active": {"waiting", "failed", "paused", "done", "cancelled"},
    "waiting": {"ready", "active", "failed", "paused", "done", "cancelled"},
    "failed": {"ready", "active", "waiting", "paused", "cancelled"},
    "paused": {"cancelled"},
    "done": set(),
    "cancelled": set(),
}
FIELDS = {
    "id", "project", "title", "state", "owner", "next_action", "source", "authorization",
    "waiting_on", "wait_kind", "pinned", "evidence", "due_at", "remind_at", "note",
    "pause_reason", "resume_condition", "failure_evidence", "completion_evidence", "result",
    "cancel_reason", "resume_state",
}
EDITABLE = {
    "title", "next_action", "source", "authorization", "waiting_on", "wait_kind",
    "pinned", "evidence", "due_at", "remind_at", "note", "resume_condition",
}
ATTENTION = {
    "title", "state", "owner", "next_action", "waiting_on", "wait_kind", "pinned",
    "due_at", "remind_at", "pause_reason", "resume_condition",
}
WORKFLOW = {
    "ready": "待开始", "active": "推进中", "waiting": "待验收", "paused": "已暂停",
    "done": "已交付", "failed": "需处理", "cancelled": "已取消",
}


def validate_r1_task(task):
    for field in ("id", "project", "title", "next_action", "source"):
        require_text(task.get(field), field)
    if not isinstance(task.get("state"), str) or task["state"] not in STATES:
        fail("invalid_input", "state 须为约定状态")
    if task.get("owner") is not None:
        require_text(task["owner"], "owner")
    for field in ("due_at", "remind_at"):
        if task.get(field) is not None:
            task[field] = timestamp(task[field])
    for field in ("evidence", "failure_evidence", "completion_evidence"):
        if field in task:
            if field == "evidence" and task[field] == []:
                continue
            text_list(task[field], field)
    auth = task.get("authorization", {"status": "unknown", "basis": "unknown"})
    if not isinstance(auth, dict) or not isinstance(auth.get("status"), str) or auth["status"] not in {"approved", "pending", "unknown"}:
        fail("invalid_input", "authorization.status 须为 approved/pending/unknown")
    if not isinstance(auth.get("basis"), str) or auth["basis"] not in {"human_record", "handoff", "unknown"}:
        fail("invalid_input", "authorization.basis 须为 human_record/handoff/unknown")
    if auth["status"] == "approved":
        require_text(auth.get("scope"), "authorization.scope")
        require_text(auth.get("ref"), "authorization.ref")
        if auth["basis"] == "unknown":
            fail("invalid_input", "批准须附人类原件或明确交接依据")
    task["authorization"] = auth
    if "pinned" in task and not isinstance(task["pinned"], dict):
        fail("invalid_input", "pinned 须为版本键值对象")
    if task["state"] == "waiting":
        if not isinstance(task.get("wait_kind"), str) or task["wait_kind"] not in WAITS:
            fail("invalid_input", "waiting 须附 wait_kind")
        require_text(task.get("waiting_on"), "waiting_on")
    if task["state"] == "paused":
        require_text(task.get("pause_reason"), "pause_reason")
        require_text(task.get("resume_condition"), "resume_condition")
        if task.get("resume_state") not in ("ready", "active", "waiting", "failed"):
            fail("invalid_input", "paused 须保存 resume_state：ready/active/waiting/failed")
        if task["resume_state"] == "waiting":
            if not isinstance(task.get("wait_kind"), str) or task["wait_kind"] not in WAITS:
                fail("invalid_input", "暂停前 waiting 的类型须保留")
            require_text(task.get("waiting_on"), "waiting_on")
        if task["resume_state"] == "failed":
            text_list(task.get("failure_evidence"), "failure_evidence")
    if task["state"] == "failed":
        text_list(task.get("failure_evidence"), "failure_evidence")
    if task["state"] == "done":
        text_list(task.get("completion_evidence"), "completion_evidence")
        require_text(task.get("result"), "result")
    if task["state"] == "cancelled":
        require_text(task.get("cancel_reason"), "cancel_reason")


def r1_gaps(task):
    result = []
    if not task.get("owner"):
        result.append("owner：由统筹补齐负责人")
    auth = task["authorization"]
    if auth["status"] != "approved":
        result.append(f"authorization：{auth['status']}，执行前核对原授权")
    elif auth["basis"] == "handoff":
        result.append("authorization：交接事实，执行方回查人类批准原件")
    if not task.get("evidence"):
        result.append("evidence：补齐当前阶段证据入口")
    return result


def required_criteria(change):
    criteria = change.get("criteria", [])
    if (
        not isinstance(criteria, list)
        or not criteria
        or any(
            not isinstance(x, dict)
            or not isinstance(x.get("required", True), bool)
            or not isinstance(x.get("id"), str)
            or not x["id"].strip()
            or not isinstance(x.get("expected"), str)
            or not x["expected"].strip()
            for x in criteria
        )
        or len({x["id"] for x in criteria}) != len(criteria)
    ):
        fail("acceptance_unmapped", "Map the original goal to unique criteria and expected behavior")
    required = [x for x in criteria if x.get("required", True)]
    if not required:
        fail("acceptance_unmapped", "Adopt at least one required acceptance criterion")
    return required


def resume_authorization(data, request, source):
    if data["state"] != "paused" or request.get("pause_generation") != data["generation"]:
        fail("pause_changed", "Register the source against the current pause generation")
    if request.get("source_kind") != "human_record":
        fail("human_source_required", "Supply the original human decision via the authorized source importer")
    return {
        "ref": source,
        "pause_generation": data["generation"],
        "evidence_ref": text(request.get("evidence_ref"), "evidence_ref"),
        "verified_by": text(request.get("verified_by"), "verified_by"),
    }


def reopen_candidate(data, source, next_action):
    data.update(state="ready", active_run_id=None, rework_source=source, next_action=next_action)
    if data.get("submitted_candidate"):
        data.setdefault("candidate_history", []).append(data.pop("submitted_candidate"))
    for field in ("waiting_on", "receiver", "validation_ref"):
        data.pop(field, None)


def validate_budget(budget):
    """P1-13: Strict ingress validation for budget object and numeric thresholds."""
    if budget is None:
        return None
    if not isinstance(budget, dict):
        fail("invalid_budget", "budget must be an object")
    allowed = {
        "max_total_tokens",
        "warn_ratio",
        "stall_timeout_seconds",
        "max_calls",
        "auto_stop",
        "max_consecutive_failures",
    }
    unknown = set(budget) - allowed
    if unknown:
        fail("invalid_budget", f"Unsupported budget fields: {', '.join(sorted(unknown))}")
    cleaned = {}
    for int_key, min_val in (
        ("max_total_tokens", 1),
        ("stall_timeout_seconds", 10),
        ("max_calls", 1),
        ("max_consecutive_failures", 1),
    ):
        if int_key in budget and budget[int_key] is not None:
            val = budget[int_key]
            if isinstance(val, bool) or not isinstance(val, int) or val < min_val:
                fail("invalid_budget", f"budget.{int_key} must be an integer >= {min_val}")
            cleaned[int_key] = val
    if "warn_ratio" in budget and budget["warn_ratio"] is not None:
        val = budget["warn_ratio"]
        if isinstance(val, bool) or not isinstance(val, (int, float)) or not (0 < float(val) <= 1.0):
            fail("invalid_budget", "budget.warn_ratio must be a number in (0, 1]")
        cleaned["warn_ratio"] = float(val)
    if "auto_stop" in budget and budget["auto_stop"] is not None:
        val = budget["auto_stop"]
        if not isinstance(val, bool):
            fail("invalid_budget", "budget.auto_stop must be a boolean")
        cleaned["auto_stop"] = val
    return cleaned


def _normalize_verifier_rel_path(raw):
    if not isinstance(raw, str) or not raw.strip():
        fail("invalid_verifier", "protected_files entries must be non-empty relative paths")
    cleaned = raw.strip().replace("\\", "/")
    path = Path(cleaned)
    if path.is_absolute() or ".." in path.parts or cleaned.startswith("/"):
        fail("invalid_verifier", f"protected_files path must stay relative inside worktree: {raw}")
    norm = path.as_posix()
    if norm in {"", "."}:
        fail("invalid_verifier", f"protected_files path must reference a file: {raw}")
    return norm


def _is_sha256_hex(value):
    return isinstance(value, str) and len(value) == 64 and all(ch in "0123456789abcdefABCDEF" for ch in value)


def validate_verifier(verifier, *, root_dir=None):
    """Validate optional independent read-only verifier spec and lock protected_files SHA-256 baselines."""
    if verifier is None:
        return None
    if not isinstance(verifier, dict):
        fail("invalid_verifier", "verifier must be an object")
    allowed = {"command", "protected_files", "timeout_seconds"}
    unknown = set(verifier) - allowed
    if unknown:
        fail("invalid_verifier", f"Unsupported verifier fields: {', '.join(sorted(unknown))}")

    raw_cmd = verifier.get("command")
    if isinstance(raw_cmd, str):
        cmd = raw_cmd.strip()
        if not cmd:
            fail("invalid_verifier", "verifier.command must be a non-empty string or argv list")
    elif isinstance(raw_cmd, list) and raw_cmd and all(isinstance(x, str) and x.strip() for x in raw_cmd):
        cmd = [x for x in raw_cmd]
    else:
        fail("invalid_verifier", "verifier.command must be a non-empty string or argv list")

    timeout_raw = verifier.get("timeout_seconds", 120)
    if timeout_raw is None:
        timeout_val = 120
    elif isinstance(timeout_raw, bool) or not isinstance(timeout_raw, (int, float)) or not (0 < float(timeout_raw) <= 3600):
        fail("invalid_verifier", "verifier.timeout_seconds must be a number in (0, 3600]")
    else:
        timeout_val = timeout_raw

    protected_raw = verifier.get("protected_files")
    protected_map = {}
    if protected_raw is None:
        pass
    elif isinstance(protected_raw, dict):
        for raw_rel, expected_sha in protected_raw.items():
            norm_rel = _normalize_verifier_rel_path(raw_rel)
            if not _is_sha256_hex(expected_sha):
                fail("invalid_verifier", f"verifier.protected_files[{norm_rel}] must be a 64-char sha256 hex digest")
            protected_map[norm_rel] = expected_sha.lower()
    elif isinstance(protected_raw, list):
        if protected_raw:
            if not root_dir or not Path(root_dir).is_dir():
                fail("invalid_verifier", "root_dir is required to snapshot verifier.protected_files list")
            root_real = realpath(str(root_dir))
            for raw_rel in protected_raw:
                norm_rel = _normalize_verifier_rel_path(raw_rel)
                target = Path(root_dir) / norm_rel
                if not contained(realpath(str(target)), root_real):
                    fail("invalid_verifier", f"Protected verifier file escapes root: {norm_rel}")
                if not target.is_file():
                    fail("verifier_protected_missing", f"Protected verifier file not found: {norm_rel}")
                protected_map[norm_rel] = file_digest(target)
    else:
        fail("invalid_verifier", "verifier.protected_files must be a list of paths or {path: sha256} map")

    cleaned = {"command": cmd, "timeout_seconds": timeout_val}
    if protected_map:
        cleaned["protected_files"] = protected_map
    return cleaned


def assert_claimable(change, all_changes, *, allow_paused=False):
    """P1-10: Shared claim eligibility gate for start, resume --start, and swarm dispatch."""
    from .dag import unresolved_dependencies

    if not allow_paused and change.get("state") == "paused":
        fail("paused", "Use the recorded resume source before starting")
    if (change.get("authorization") or {}).get("status") != "approved":
        fail("scope_pending", "Confirm the scope first")
    if change.get("state") in TERMINAL:
        fail("state_conflict", f"Cannot claim terminal task in state '{change.get('state')}'")
    blocked = unresolved_dependencies(change, all_changes)
    if blocked:
        fail("dependency_blocked", f"Waiting for prerequisite tasks to complete: {', '.join(blocked)}")
