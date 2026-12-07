"""Backward-compatible shim for human-readable presentation views."""

from .domain.views.presentation import (
    HASH,
    PATH,
    STATES,
    UUID,
    Reader as _Reader,
    current_blockers,
    decorate_tasks as _decorate_tasks,
    delivery_reference,
    event_view as _event_view,
    notification_in_input,
    notification_matches,
    reference,
    resolve_reference,
    result_text,
    stage_view as _stage_view,
    task_view as _task_view,
)
from .sessions import registered_threads
from .storage.sync_store import allocate_delivery_reference


class Reader(_Reader):
    def __init__(self, values=(), catalog=None, tasks=()):
        super().__init__(values, registered_threads(values) if catalog is None else catalog, tasks)


def task_view(change, catalog=None, tasks=()):
    if catalog is None:
        execution = change.get("execution_status") or {}
        values = [change.get("owner"), change.get("receiver"), execution.get("next_owner"), (change.get("current_executor") or {}).get("session")]
        catalog = registered_threads(values)
    return _task_view(change, catalog, tasks)


def stage_view(item, change, catalog=None, tasks=(), *, actionable=False):
    if catalog is None:
        stage = item.get("stage", {})
        catalog = registered_threads([change.get("owner"), item.get("recipient"), stage.get("owner")])
    return _stage_view(item, change, catalog, tasks, actionable=actionable)


def decorate_tasks(changes, catalog=None):
    if catalog is None:
        values = [
            v
            for row in changes
            for v in (row.get("owner"), row.get("receiver"), (row.get("execution_status") or {}).get("next_owner"), (row.get("current_executor") or {}).get("session"))
        ]
        catalog = registered_threads(values)
    return _decorate_tasks(changes, catalog)


def event_view(event, tasks=(), catalog=None):
    if catalog is None:
        request = event["payload"].get("request", {})
        catalog = registered_threads([request.get("initiator_session"), (request.get("identity") or {}).get("session")])
    return _event_view(event, tasks, catalog)


__all__ = [
    "HASH", "PATH", "Reader", "STATES", "UUID", "allocate_delivery_reference",
    "current_blockers", "decorate_tasks", "delivery_reference", "event_view",
    "notification_in_input", "notification_matches", "reference", "resolve_reference",
    "result_text", "stage_view", "task_view",
]
