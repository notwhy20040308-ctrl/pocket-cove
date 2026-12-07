"""Pure handoff validation, stage obsolescence, and delivery prompt rules."""

from pathlib import Path

from .errors import contained, fail, file_digest, realpath, text
from .views.presentation import Reader, delivery_reference, reference

OPEN_DELIVERY = ("pending", "dispatching", "delivery_uncertain", "queued")

WORK_RECEIPT_KINDS = {
    "start": {"create", "assign", "rework", "unblocked"},
    "progress": {"unblocked", "handoff"},
    "record_release": {"unblocked", "handoff"},
    "submit": {"check_boundary"},
    "handoff": {"check_boundary"},
    "record_acceptance": {"submit", "handoff", "unblocked"},
    "rework": {"submit", "handoff", "unblocked"},
    "complete": {"submit", "handoff", "unblocked"},
}


def validate_handoff(value):
    if not isinstance(value, dict):
        fail("handoff_required", "Supply the structured stage handoff")
    for field in ("result", "validated_scope", "next_action", "receiver"):
        text(value.get(field), "handoff." + field)
    for field in ("artifacts", "blockers"):
        if not isinstance(value.get(field), list):
            fail("handoff_required", "Supply handoff." + field + " as a list")
    if not value["artifacts"]:
        fail("handoff_required", "Include at least one existing result reference")
    artifacts = []
    for item in value["artifacts"]:
        path = realpath(item.get("path"))
        actual = file_digest(path)
        if item.get("sha256") != actual:
            fail("handoff_artifact_changed", path)
        artifacts.append({"path": path, "sha256": actual})
    if any(not isinstance(x, str) or not x.strip() for x in value["blockers"]):
        fail("handoff_required", "Use explicit blocker descriptions or an empty list")
    return {**value, "artifacts": artifacts}


def tool_capture_scope(assignment, item):
    if assignment.get("capture_scope", "task") == "session":
        return "session"
    cwd = item.get("cwd")
    if isinstance(cwd, str) and cwd.strip():
        return "task" if contained(realpath(cwd), assignment["write_root"]) else "session"
    paths = [x.get("path") for x in item.get("changes", [])]
    return (
        "task"
        if paths and all(isinstance(p, str) and Path(p).is_absolute() and contained(realpath(p), assignment["write_root"]) for p in paths)
        else "session"
    )


def action_prompt(item, change):
    title = Reader(catalog={}).text(change["title"])
    labels = {
        "create": "领取任务",
        "assign": "领取任务",
        "submit": "验收候选",
        "handoff": "接续任务",
        "rework": "领取返工",
        "unblocked": "前置已完成，可接续",
        "pause": "查看暂停决定",
        "check_boundary": "回传当前阶段结果",
        "swarm_alert": "蜂群异常告警",
    }
    return "\n".join(
        (
            f"APM交接〔{delivery_reference(item)}〕",
            f"{labels.get(item['kind'], '查看待办')} · {title}〔{reference(change['id'])}〕",
            "处理前以 APM.cmd inbox --text 的当前待办为准。",
        )
    )


def stage_obsolete(item, change, has_pending_prerequisites=False):
    if (
        item.get("superseded_by")
        or item.get("work_receipt")
        or item["generation"] != change["generation"]
        or change["state"] in {"done", "cancelled", "paused"}
    ):
        return True
    kind = item["kind"]
    stage = item.get("stage", {})
    state = change["state"]
    if kind in {"record_release", "complete"}:
        return True
    if kind == "check_boundary":
        return state != "active"
    if kind in {"create", "assign", "rework"}:
        return state != "ready" or (kind in {"create", "assign"} and change.get("owner") != item["recipient"])
    if kind == "unblocked":
        if change.get("owner") != item["recipient"]:
            return True
        if has_pending_prerequisites:
            return True
    if kind in {"submit", "handoff"} and item.get("initiator_session") == item.get("recipient"):
        return True
    if kind == "submit":
        return (
            state != "waiting"
            or change.get("receiver") != item["recipient"]
            or change.get("candidate_round") != stage.get("candidate_round")
        )
    if kind == "handoff":
        return (
            state not in {"active", "waiting"}
            or change.get("receiver") != item["recipient"]
            or change.get("handoff") != stage.get("handoff")
        )
    return False
