"""Backward-compatible shim for project briefings."""

from .domain.views.briefing import (
    ACTION_NAMES,
    DELIVERY_REVIEW,
    HISTORY_STATE_NAMES,
    STATE_NAMES,
    acceptance,
    build_brief,
    continuation_text,
    criteria_view,
    link_history,
    project_key,
    short_brief as _short_brief,
    task_brief,
    task_next,
    task_stage,
)
from .sessions import registered_threads


def short_brief(brief, task_id=None, limit=6):
    all_tasks = [t for p in brief["projects"] for t in p["continuations"]]
    catalog = registered_threads([v for t in all_tasks for v in (t.get("owner"), t.get("receiver"), t.get("next_owner"))])
    return _short_brief(brief, task_id, limit, catalog=catalog)


__all__ = [
    "ACTION_NAMES", "DELIVERY_REVIEW", "HISTORY_STATE_NAMES", "STATE_NAMES",
    "acceptance", "build_brief", "continuation_text", "criteria_view",
    "link_history", "project_key", "short_brief", "task_brief", "task_next", "task_stage",
]
