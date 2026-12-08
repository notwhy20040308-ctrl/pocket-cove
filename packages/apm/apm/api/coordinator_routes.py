"""HTTP endpoints for per-project coordinator bindings and atomic handoff."""

import logging
import uuid

from fastapi import Depends, Request
from fastapi.responses import JSONResponse

from ..domain.errors import fail
from ..storage.coordinator_store import (
    delete_project_coordinator,
    handoff_project_coordinator,
    list_project_coordinators,
    resolve_project_coordinator,
    set_project_coordinator,
)
from ..storage.ledger import Runtime

LOGGER = logging.getLogger("apm.coordinator")


async def _json_body(request: Request):
    raw = await request.body()
    if not raw.strip():
        return JSONResponse({"ok": False, "error": "json_required"}, status_code=400)
    try:
        body = await request.json()
    except ValueError:
        return JSONResponse({"ok": False, "error": "json_required"}, status_code=400)
    if not isinstance(body, dict):
        return JSONResponse({"ok": False, "error": "json_object_required"}, status_code=400)
    return body


def _deliver_handoff_notice(cfg, result):
    target = result["coordinator"]["session_id"]
    try:
        bus = cfg.build_bus_client(timeout=3.0)
    except Exception as exc:
        LOGGER.warning("coordinator handoff notify skipped (bus init failed): %s", exc)
        return {"attempted": True, "delivered": False, "error": str(exc)}
    if bus is None:
        return {"attempted": False, "delivered": False, "reason": "runtime_bus_not_configured"}
    op_id = f"apm-coord-handoff-{result['handoff_id']}-{uuid.uuid4().hex[:8]}"
    try:
        receipt = bus.send_message(target, operation_id=op_id, text=result["handoff_text"], mode="queue")
        return {"attempted": True, "delivered": True, "operation_id": op_id, "receipt": receipt}
    except Exception as exc:
        LOGGER.warning("coordinator handoff notify failed for %s: %s", result["project"], exc)
        return {"attempted": True, "delivered": False, "operation_id": op_id, "error": str(exc)}


def mount_coordinator_routes(app, cfg):
    @app.get("/api/projects/coordinators")
    def api_list_coordinators():
        runtime = Runtime(cfg.ledger_root)
        try:
            items = list_project_coordinators(runtime.db, include_counts=True)
            return {
                "ok": True,
                "items": items,
                "total": len(items),
                "fallback_coordinator_session_id": cfg.coordinator_session_id,
            }
        finally:
            runtime.close()

    @app.get("/api/projects/{project}/coordinator")
    def api_get_coordinator(project: str):
        runtime = Runtime(cfg.ledger_root)
        try:
            record = resolve_project_coordinator(runtime.db, project)
            if record is not None:
                return {"ok": True, "coordinator": record, "source": "project_registry"}
            if cfg.coordinator_session_id:
                return {
                    "ok": True,
                    "coordinator": {
                        "project": project,
                        "session_id": cfg.coordinator_session_id,
                        "label": None,
                        "aliases": [],
                        "note": None,
                        "updated_at": None,
                    },
                    "source": "global_fallback",
                }
            fail("coordinator_not_found", f"No coordinator bound for project: {project}")
        finally:
            runtime.close()

    @app.put("/api/projects/{project}/coordinator")
    def api_set_coordinator(project: str, body=Depends(_json_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            record, previous = set_project_coordinator(
                runtime,
                project,
                body.get("session_id"),
                label=body.get("label"),
                aliases=body.get("aliases"),
                note=body.get("note"),
            )
            return {"ok": True, "coordinator": record, "previous": previous}
        finally:
            runtime.close()

    @app.delete("/api/projects/{project}/coordinator")
    def api_delete_coordinator(project: str):
        runtime = Runtime(cfg.ledger_root)
        try:
            removed = delete_project_coordinator(runtime, project)
            return {"ok": True, "removed": removed}
        finally:
            runtime.close()

    @app.post("/api/projects/{project}/coordinator/handoff")
    def api_handoff_coordinator(project: str, body=Depends(_json_body)):
        if isinstance(body, JSONResponse):
            return body
        runtime = Runtime(cfg.ledger_root)
        try:
            result = handoff_project_coordinator(
                runtime,
                project,
                body.get("to_session_id") or body.get("session_id"),
                to_label=body.get("to_label") if "to_label" in body else body.get("label"),
                from_session_id=body.get("from_session_id"),
                include_assigned=bool(body.get("include_assigned", False)),
                include_unassigned_issues=bool(body.get("include_unassigned_issues", True)),
                aliases=body.get("aliases"),
                note=body.get("note"),
            )
        finally:
            runtime.close()
        if body.get("notify_target") is True:
            result["notification"] = _deliver_handoff_notice(cfg, result)
        return {"ok": True, **result}
