"""Task state machine, criteria validation, and lifecycle transition rules."""

from .errors import fail, require_text, text, text_list, timestamp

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
    allowed = {"max_total_tokens", "warn_ratio", "stall_timeout_seconds", "max_calls"}
    unknown = set(budget) - allowed
    if unknown:
        fail("invalid_budget", f"Unsupported budget fields: {', '.join(sorted(unknown))}")
    cleaned = {}
    for int_key, min_val in (("max_total_tokens", 1), ("stall_timeout_seconds", 10), ("max_calls", 1)):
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
