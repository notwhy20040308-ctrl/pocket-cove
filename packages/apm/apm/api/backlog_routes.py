"""HTTP endpoints for Issue / Idea separation and Batch train (L1/L2/L3 gates)."""

import logging
import threading
import uuid

from fastapi import Depends, Request
from fastapi.responses import JSONResponse

from ..storage.backlog_store import (
    create_batch,
    create_idea_with_receipt,
    create_issue_with_receipt,
    freeze_batch,
    get_batch,
    get_idea,
    get_issue,
    get_issues,
    list_batches,
    list_ideas,
    list_issues,
    promote_idea,
    record_batch_l1,
    release_batch_l3,
    update_batch_issues,
    update_idea,
    update_issue_with_previous_status,
    verify_batch_l2,
)
from ..storage.coordinator_store import resolve_project_coordinator
from ..storage.ledger import Runtime

LOGGER = logging.getLogger("apm.backlog")


def _resolve_notify_target(db, cfg, issue: dict) -> str | None:
    record = resolve_project_coordinator(db, issue.get("project")) if db is not None else None
    if record and record.get("session_id"):
        return record["session_id"]
    return issue.get("coordinator_session_id") or cfg.coordinator_session_id


def _should_notify_coordinator(target: str | None, body: dict, issue: dict, *, is_create: bool) -> bool:
    explicit = body.get("notify_coordinator")
    if explicit is False:
        return False
    if explicit is True:
        return bool(target)
    if not target:
        return False
    if body.get("created_by") == target or body.get("actor_session_id") == target:
        return False
    if is_create:
        if issue.get("assignee_session_id") or issue.get("dispatch_state") != "unassigned":
            return False
        source_ref = (issue.get("source_ref") or "").strip().casefold()
        if source_ref in {"coordinator", "self"}:
            return False
    return True


def _notify_coordinator_async(cfg, event_label: str, issue: dict, target: str | None) -> None:
    if not target:
        return
    try:
        bus = cfg.build_bus_client(timeout=3.0)
    except Exception as exc:
        LOGGER.warning("coordinator notify skipped (bus init failed): %s", exc)
        return
    if bus is None:
        return
    message = f"[APM 监听] {event_label} Issue {issue['id']} ({issue['severity']}): {issue['title']}｜当前状态: {issue['dispatch_state']}"
    op_id = f"apm-issue-notify-{issue['id']}-{uuid.uuid4().hex[:10]}"

    def _deliver():
        try:
            bus.send_message(target, operation_id=op_id, text=message, mode="queue")
        except Exception as exc:
            LOGGER.warning("coordinator notify failed for %s (%s): %s", issue["id"], event_label, exc)

    threading.Thread(target=_deliver, name=f"apm-notify-{issue['id']}", daemon=True).start()


async def _json_body(request: Request, *, allow_empty=False):
    raw = await request.body()
    if not raw.strip():
        if allow_empty:
            return {}
        return JSONResponse({"ok": False, "error": "json_required"}, status_code=400)
    try:
        body = await request.json()
    except ValueError:
        return JSONResponse({"ok": False, "error": "json_required"}, status_code=400)
    if not isinstance(body, dict):
        return JSONResponse({"ok": False, "error": "json_object_required"}, status_code=400)
    return body


async def _required_body(request: Request):
    return await _json_body(request)


async def _optional_body(request: Request):
    return await _json_body(request, allow_empty=True)


def mount_backlog_routes(app, cfg):
    # --- Issues ---
    @app.get("/api/issues")
    def api_list_issues(
        project: str | None = None,
        status: str | None = None,
        severity: str | None = None,
        batch_id: str | None = None,
        dispatch_state: str | None = None,
        assignee_session_id: str | None = None,
        query: str | None = None,
    ):
        runtime = Runtime(cfg.ledger_root)
        try:
            items = list_issues(
                runtime.db,
                project=project,
                status=status,
                severity=severity,
                batch_id=batch_id,
                dispatch_state=dispatch_state,
                assignee_session_id=assignee_session_id,
                query=query,
            )
            return {"ok": True, "items": items, "total": len(items)}
        finally:
            runtime.close()

    @app.get("/api/issues/{issue_id}")
    def api_get_issue(issue_id: str):
        runtime = Runtime(cfg.ledger_root)
        try:
            return {"ok": True, "issue": get_issue(runtime.db, issue_id)}
        finally:
            runtime.close()

    @app.post("/api/issues")
    def api_create_issue(body=Depends(_required_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            payload = dict(body)
            proj_coord = resolve_project_coordinator(runtime.db, payload.get("project"))
            if proj_coord and not payload.get("coordinator_session_id"):
                payload["coordinator_session_id"] = proj_coord["session_id"]
                if proj_coord.get("label") and not payload.get("coordinator_label"):
                    payload["coordinator_label"] = proj_coord["label"]
            issue, replayed = create_issue_with_receipt(runtime, payload)
            target = (proj_coord["session_id"] if proj_coord else None) or issue.get("coordinator_session_id") or cfg.coordinator_session_id
        finally:
            runtime.close()
        if not replayed and _should_notify_coordinator(target, body, issue, is_create=True):
            _notify_coordinator_async(cfg, "新建", issue, target)
        return {"ok": True, "issue": issue, "replayed": replayed}

    @app.patch("/api/issues/{issue_id}")
    def api_patch_issue(issue_id: str, body=Depends(_required_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            issue, prev_status = update_issue_with_previous_status(runtime, issue_id, body)
            target = _resolve_notify_target(runtime.db, cfg, issue)
        finally:
            runtime.close()
        if prev_status != "open" and issue["status"] == "open" and _should_notify_coordinator(target, body, issue, is_create=False):
            _notify_coordinator_async(cfg, "重开", issue, target)
        return {"ok": True, "issue": issue}

    # --- Ideas ---
    @app.get("/api/ideas")
    def api_list_ideas(
        project: str | None = None,
        status: str | None = None,
        tag: str | None = None,
        query: str | None = None,
    ):
        runtime = Runtime(cfg.ledger_root)
        try:
            items = list_ideas(runtime.db, project=project, status=status, tag=tag, query=query)
            return {"ok": True, "items": items, "total": len(items)}
        finally:
            runtime.close()

    @app.get("/api/ideas/{idea_id}")
    def api_get_idea(idea_id: str):
        runtime = Runtime(cfg.ledger_root)
        try:
            return {"ok": True, "idea": get_idea(runtime.db, idea_id)}
        finally:
            runtime.close()

    @app.post("/api/ideas")
    def api_create_idea(body=Depends(_required_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            idea, replayed = create_idea_with_receipt(runtime, body)
            return {"ok": True, "idea": idea, "replayed": replayed}
        finally:
            runtime.close()

    @app.patch("/api/ideas/{idea_id}")
    def api_patch_idea(idea_id: str, body=Depends(_required_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            return {"ok": True, "idea": update_idea(runtime, idea_id, body)}
        finally:
            runtime.close()

    @app.post("/api/ideas/{idea_id}/promote")
    def api_promote_idea(idea_id: str, body=Depends(_optional_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            return {"ok": True, **promote_idea(runtime, idea_id, body)}
        finally:
            runtime.close()

    # --- Batches ---
    @app.get("/api/batches")
    def api_list_batches(project: str | None = None, status: str | None = None):
        runtime = Runtime(cfg.ledger_root)
        try:
            items = list_batches(runtime.db, project=project, status=status)
            return {"ok": True, "items": items, "total": len(items)}
        finally:
            runtime.close()

    @app.get("/api/batches/{batch_id}")
    def api_get_batch(batch_id: str):
        runtime = Runtime(cfg.ledger_root)
        try:
            runtime.db.execute("BEGIN")
            batch = get_batch(runtime.db, batch_id)
            issues = get_issues(runtime.db, batch["issue_ids"])
            return {"ok": True, "batch": batch, "issues": issues}
        finally:
            runtime.close()

    @app.post("/api/batches")
    def api_create_batch(body=Depends(_required_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            return {"ok": True, **create_batch(runtime, body)}
        finally:
            runtime.close()

    @app.post("/api/batches/{batch_id}/issues")
    def api_batch_issues(batch_id: str, body=Depends(_required_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            return {"ok": True, **update_batch_issues(runtime, batch_id, body)}
        finally:
            runtime.close()

    @app.post("/api/batches/{batch_id}/l1")
    def api_batch_l1(batch_id: str, body=Depends(_required_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            return {"ok": True, **record_batch_l1(runtime, batch_id, body)}
        finally:
            runtime.close()

    @app.post("/api/batches/{batch_id}/freeze")
    def api_batch_freeze(batch_id: str):
        runtime = Runtime(cfg.ledger_root)
        try:
            return {"ok": True, **freeze_batch(runtime, batch_id)}
        finally:
            runtime.close()

    @app.post("/api/batches/{batch_id}/verify")
    def api_batch_verify(batch_id: str, body=Depends(_required_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            return {"ok": True, **verify_batch_l2(runtime, batch_id, body)}
        finally:
            runtime.close()

    @app.post("/api/batches/{batch_id}/release")
    def api_batch_release(batch_id: str, body=Depends(_required_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            return {"ok": True, **release_batch_l3(runtime, batch_id, body)}
        finally:
            runtime.close()
