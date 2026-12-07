"""Backward-compatible shim for synchronization, outbox dispatch, and legacy Codex sync."""

import subprocess
import time

from .domain.errors import now
from .domain.handoff import OPEN_DELIVERY, action_prompt, stage_obsolete as _stage_obsolete, tool_capture_scope, validate_handoff
from .domain.views.presentation import stage_view
from .executors.dispatcher import bus_stage_delivery, deliver as _deliver, drain as _drain, drain_lock, project_event
from .executors.legacy_codex import cli_queue as _legacy
from .executors.release_verifier import verify_release
from .sessions import registered_threads
from .storage.sync_store import (
    acknowledge_delivery as acknowledge,
    adopted_project_scope,
    artifact_roots,
    bind_claimed_project,
    boundary_handoff as boundary,
    check_boundary,
    enqueue,
    has_pending_prerequisites,
    inbox_items,
    install,
    installed,
    notify_ready_dependency,
    record_release as _record_release,
    register_session as _register_session,
    register_work_receipt,
    registrations,
    resolve_registered,
    save_delivery,
    stage_record,
)


def register(runtime, request):
    return _register_session(runtime, request, clock=now)


def record_release(runtime, request):
    return _record_release(runtime, request, release_verifier=verify_release)


def stage_message(item, change):
    return stage_view(item, change)["text"]


def stage_obsolete(item, change, runtime=None):
    pending = has_pending_prerequisites(runtime, change) if runtime is not None else False
    return _stage_obsolete(item, change, pending)


def inbox(runtime, recipient, actionable=False):
    tasks = [__import__("json").loads(row[0]) for row in runtime.db.execute("SELECT payload FROM changes")]
    catalog = registered_threads([v for task in tasks for v in (task.get("owner"), task.get("receiver"))])
    return inbox_items(runtime, recipient, actionable, catalog=catalog)


def consume_native(runtime, pending, item, timing=None):
    return _legacy.consume_native(runtime, pending, item, timing)


def scan_registered(root, reader, limit=50):
    return _legacy.scan_registered(root, reader, limit, monotonic=time.monotonic)


def scan_turn(runtime, reader, assignments, turn, remaining):
    return _legacy.scan_turn(runtime, reader, assignments, turn, remaining)


def read_native(root, reader, limit=20):
    return _legacy.read_native(root, reader, limit, monotonic=time.monotonic)


def withdraw_obsolete(runtime, item, policy):
    return _legacy.withdraw_obsolete(runtime, item, policy, monotonic=time.monotonic)


def reconcile_delivery(runtime, item, policy):
    return _legacy.reconcile_delivery(runtime, item, policy, monotonic=time.monotonic)


def drain(root, limit=20, deliver_stage=True):
    ops = _legacy.LegacyCodexOps(reconcile_fn=reconcile_delivery, run_fn=subprocess.run)
    return _drain(root, limit, deliver_stage, legacy_ops=ops, monotonic=time.monotonic)


def deliver(runtime, limit):
    ops = _legacy.LegacyCodexOps(reconcile_fn=reconcile_delivery, run_fn=subprocess.run)
    return _deliver(runtime, limit, legacy_ops=ops, monotonic=time.monotonic)


def pocket_stage(runtime, item, settings):
    return bus_stage_delivery(runtime, item, settings, is_legacy=True)
