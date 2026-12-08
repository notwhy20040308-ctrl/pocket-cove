"""Pure domain truth table (P1..P8), synthetic ID rules, and 6-level headline extraction (M-01..M-10)."""

from datetime import datetime, timezone
from pathlib import Path
import re

from .errors import digest
from .task_rules import required_criteria

NATIVE_START_GRACE_SECONDS = 180
_SAFE_ID_RE = re.compile(r"[^A-Za-z0-9_-]+")
_BOILERPLATE_PHRASES = {"已交付；后续变化按新范围接纳", "已交付", "待命中", "正在努力处理中"}
_GENERIC_HEADINGS = {"结论", "总结", "摘要", "概述", "现状", "背景", "核心结论", "评审结论"}
_MD_LINK_RE = re.compile(r"\[([^\]]+)\]\([^)]+\)")
_MD_TRUNC_LINK_RE = re.compile(r"\[([^\]]+)\]\([^)]*$")
_CODE_FENCE_RE = re.compile(r"```.*?```", re.S)


def safe_segment(value, *, max_len=48):
    raw = str(value or "").strip()
    cleaned = _SAFE_ID_RE.sub("-", raw).strip("-_")
    if not cleaned:
        return digest(raw)[:8]
    if cleaned != raw:
        # P1-10: Prevent collisions like "a:b" vs "a-b" or "demo.alpha" vs "demo alpha"
        h = digest(raw)[:6]
        return f"{cleaned[: max_len - 7]}-{h}"
    return cleaned[:max_len]


def make_synthetic_id(*parts):
    joined = "--".join(safe_segment(p, max_len=36) for p in parts if p is not None and str(p).strip())
    if len(joined) > 128:
        joined = joined[:115] + "--" + digest(joined)[:11]
    return joined or "mission--default"


def is_acceptance_ready(change):
    if not change:
        return False
    candidate = (change.get("submitted_candidate") or {}).get("artifact")
    if not candidate or not candidate.get("sha256"):
        return False
    try:
        required = required_criteria(change)
    except Exception:
        return False
    acc = change.get("acceptance") or {}
    for crit in required:
        ev = acc.get(crit["id"]) or {}
        if (
            ev.get("status") != "pass"
            or ev.get("candidate_sha256") != candidate["sha256"]
            or ev.get("criteria_revision") != change.get("criteria_revision", 1)
            or ev.get("candidate_round") != change.get("candidate_round", 0)
        ):
            return False
    return True


def sanitize_sentence(text_val):
    if not isinstance(text_val, str) or not text_val.strip():
        return None
    cleaned = _CODE_FENCE_RE.sub(" ", text_val)
    cleaned = _MD_LINK_RE.sub(r"\1", cleaned)
    cleaned = _MD_TRUNC_LINK_RE.sub(r"\1", cleaned)
    fallback_heading = None
    for raw_line in cleaned.splitlines():
        is_heading = raw_line.lstrip().startswith("#")
        line = re.sub(r"^[\s#>*\-•·\d.]+", "", raw_line).strip()
        if not line or line in _BOILERPLATE_PHRASES:
            continue
        first = re.split(r"[。！？\n]", line, maxsplit=1)[0].strip()
        if not first or first in _BOILERPLATE_PHRASES:
            continue
        if is_heading and (first in _GENERIC_HEADINGS or len(first) <= 8):
            fallback_heading = fallback_heading or first[:80]
            continue
        return first[:80]
    return fallback_heading


def extract_headline(state, state_reason, outcome, facts):
    """6-level truthful headline extraction chain (M-10), returning string <= 80 chars or None."""
    if state == "attention":
        pa = facts.get("pending_approval")
        if isinstance(pa, dict) and pa.get("title"):
            return str(pa["title"]).strip()[:80]
        conflicts = facts.get("last_merge_conflicts") or []
        if conflicts:
            return ("合入冲突：" + ", ".join(str(c) for c in conflicts[:2]))[:80]
        exec_summary = (facts.get("execution_status") or {}).get("summary")
        if exec_summary:
            return str(exec_summary).strip()[:80]
        return {
            "stop_pending": "已发急停，等待平台确认停止",
            "budget_exceeded": "Token 消耗已超预算上限",
            "failure_breaker": "连续失败触发熔断，已急停并保留现场",
            "session_lost": "工蜂会话失联，请检查存活状态",
            "stalled": "工蜂长时间无进展，请核对进度",
        }.get(state_reason)

    if outcome == "landed":
        commit = facts.get("landed_commit") or ""
        changed = facts.get("changed_files") or []
        if commit:
            return f"已合入 {str(commit)[:7]}（变更 {len(changed)} 个文件）"[:80]

    candidate = facts.get("candidate_path")
    if candidate:
        name = Path(str(candidate)).name
        handoff_res = sanitize_sentence(facts.get("handoff_result"))
        return (f"已提交 {name} · {handoff_res}" if handoff_res else f"已提交 {name}")[:80]

    if state == "working":
        live = sanitize_sentence(facts.get("live_headline"))
        if live:
            return live
        if state_reason == "background_waiting":
            return "等待后台定时或子代理返回"
        if state_reason == "queued_input":
            return "新指令已入队，等待本轮接续"
        return None

    if state == "standby":
        return sanitize_sentence(facts.get("last_progress_summary")) or sanitize_sentence(facts.get("preview"))

    return sanitize_sentence(facts.get("last_progress_summary")) or sanitize_sentence(facts.get("preview"))


def _parse_iso_utc(value):
    if value is None or value == "":
        return None
    if isinstance(value, datetime):
        return value if value.tzinfo else value.replace(tzinfo=timezone.utc)
    try:
        dt = datetime.fromisoformat(str(value).replace("Z", "+00:00"))
        return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)
    except ValueError:
        return None


def _is_native_start_within_grace(facts, *, now=None, grace_seconds=NATIVE_START_GRACE_SECONDS):
    """ISS-032: Bound starting_unobserved for observed native subagents so stale open edges converge to ended."""
    if facts.get("archived") or facts.get("mission_closed") or facts.get("parent_leases_ended"):
        return False
    raw_ts = facts.get("updated_at") or facts.get("created_at")
    if raw_ts is None or raw_ts == "":
        return True
    ts = _parse_iso_utc(raw_ts)
    if ts is None:
        return False
    now_dt = _parse_iso_utc(now if now is not None else facts.get("now")) or datetime.now(timezone.utc)
    return (now_dt - ts).total_seconds() <= grace_seconds


def derive_member_state(facts, *, now=None):
    """Strict P1->P8 short-circuit 4-state truth table (Carbon M-01..M-04)."""
    origin = facts.get("origin") or "agentbus"
    role = facts.get("role") or "worker"
    lease_status = facts.get("lease_status")
    change_state = facts.get("change_state")
    session_status = facts.get("session_status")
    watchdog_state = facts.get("watchdog_state")
    wait_reason = facts.get("wait_reason")
    pending_approval = facts.get("pending_approval")
    background_active = bool(facts.get("background_active"))
    pending_queue = int(facts.get("pending_queue_count") or 0)
    pending_uncertain = bool(facts.get("pending_delivery_uncertain"))
    merge_conflicts = facts.get("last_merge_conflicts") or []
    exec_kind = (facts.get("execution_status") or {}).get("kind")
    spawn_edge = facts.get("spawn_edge_status")
    mission_closed = bool(facts.get("mission_closed"))
    session_key = facts.get("session_key")
    has_branch = bool(facts.get("branch"))
    acceptance_ready = bool(facts.get("acceptance_ready"))
    worktree_clean = facts.get("worktree_clean")
    has_candidate = bool(facts.get("candidate_path"))

    has_lease = lease_status is not None
    is_observed_native = origin == "native_subagent" and not has_lease
    view_act = ["view"] if session_key else []

    # P1-07: stop_pending / uncertain ALWAYS outranks cancelled so retry_halt is never hidden!
    if lease_status in {"stop_pending", "uncertain"}:
        reason = "stop_pending" if lease_status == "stop_pending" else "spawn_uncertain"
        return "attention", reason, "pending", [*view_act, "retry_halt"], False

    member_settled = (
        lease_status in {"landed", "completed", "aborted"}
        or change_state in {"done", "cancelled"}
        or (is_observed_native and (bool(facts.get("archived")) or spawn_edge == "canceled" or facts.get("member_settlement") == "completed"))
    )

    if member_settled:
        if lease_status == "landed":
            return "ended", "landed", "landed", view_act, False
        if lease_status == "aborted" or change_state == "cancelled" or spawn_edge == "canceled":
            return "ended", "aborted", "aborted", view_act, False
        if facts.get("archived"):
            return "ended", "archived", "completed", view_act, False
        return "ended", "completed", "completed", view_act, False

    if wait_reason == "approval" or pending_approval is not None or watchdog_state == "pending_approval":
        return "attention", "pending_approval", "pending", [*view_act, "send", "halt"], False

    p4_reason = None
    if pending_uncertain:
        p4_reason = "delivery_uncertain"
    elif merge_conflicts:
        p4_reason = "merge_conflict"
    elif exec_kind in {"report_failure", "wait"}:
        p4_reason = "task_blocked"
    elif change_state == "paused":
        p4_reason = "paused"
    elif watchdog_state in {"budget_exceeded", "failure_breaker", "session_lost", "stalled"}:
        p4_reason = watchdog_state
    elif session_status == "error" or spawn_edge == "failed":
        p4_reason = "execution_error"
    if p4_reason:
        outcome = "delivered" if has_candidate else "pending"
        if p4_reason in {"budget_exceeded", "failure_breaker"}:
            acts = [*view_act, "retry_halt"]
        elif p4_reason in {"paused", "merge_conflict", "delivery_uncertain"}:
            acts = [*view_act, "send"]
        else:
            acts = [*view_act, "send", "halt"]
        return "attention", p4_reason, outcome, acts, False

    if (
        lease_status in {"provisioning", "landing"}
        or session_status in {"running", "busy", "streaming"}
        or spawn_edge in {"running", "active"}
    ):
        reason = lease_status if lease_status in {"provisioning", "landing"} else "running"
        acts = view_act if lease_status in {"provisioning", "landing"} else [*view_act, "send", "halt"]
        return "working", reason, "pending", acts, False

    if background_active or session_status == "waiting" or pending_queue > 0:
        reason = "queued_input" if pending_queue > 0 else "background_waiting"
        return "working", reason, "pending", [*view_act, "send", "halt"], False

    if session_status in {None, "", "unknown"}:
        if lease_status == "active" and change_state != "waiting":
            return "working", "starting_unobserved", "pending", [*view_act, "halt"], False
        if spawn_edge in {"open", "pending"} and (not is_observed_native or _is_native_start_within_grace(facts, now=now)):
            return "working", "starting_unobserved", "pending", [*view_act, "halt"], False

    # ISS-024 + R2 P1-08: Auto-ended ONLY for pure observed native subagents (never explicit APM leases!)
    # and strictly AFTER ruling out busy/streaming/waiting/background/approval/error above.
    if is_observed_native:
        if (
            session_status in {"idle", "unknown", None, ""}
            or bool(facts.get("archived"))
            or mission_closed
            or bool(facts.get("parent_leases_ended"))
        ):
            return "ended", "completed", "completed", view_act, False

    if has_branch and role == "worker":
        settle_ok = (change_state in {"waiting", "done"}) and acceptance_ready and (worktree_clean is not False) and not merge_conflicts
    elif role == "reviewer":
        settle_ok = (change_state != "waiting") or acceptance_ready
    else:
        settle_ok = session_status == "idle"

    reason = "awaiting_settle" if settle_ok else ("awaiting_acceptance" if change_state == "waiting" else "idle_ready")
    outcome = "delivered" if (has_candidate or (role == "reviewer" and session_status == "idle")) else "pending"
    acts = [*view_act, "send", "settle"] if settle_ok else [*view_act, "send"]
    return "standby", reason, outcome, acts, settle_ok
