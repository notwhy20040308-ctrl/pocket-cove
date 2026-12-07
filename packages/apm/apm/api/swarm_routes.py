"""HTTP endpoints for Swarm Missions (4 canonical endpoints) and sentinel alerts."""

import asyncio

from fastapi import Request
from fastapi.responses import JSONResponse

from ..domain.errors import fail
from ..domain.swarm_projection import project_swarm_snapshot
from ..executors.swarm_missions import dispatch_mission_member, halt_mission, settle_mission
from ..storage.ledger import Runtime
from ..storage.swarm_store import list_alerts, load_swarm_projection_inputs


async def _parse_json_obj(request: Request, *, allow_empty=False):
    raw = await request.body()
    if not raw.strip() and allow_empty:
        return {}
    try:
        body = await request.json()
    except ValueError:
        return JSONResponse({"ok": False, "hop": "apm", "code": "json_required", "error": "json_required"}, status_code=400)
    if not isinstance(body, dict):
        return JSONResponse({"ok": False, "hop": "apm", "code": "json_object_required", "error": "json_object_required"}, status_code=400)
    return body


def _is_mobile_request(request: Request) -> bool:
    for header in ("x-pocket-mobile", "x-pocket-edge"):
        val = str(request.headers.get(header) or "").strip().lower()
        if val not in {"", "0", "false"}:
            return True
    return False


def _read_missions(ledger_root, **kwargs):
    runtime = Runtime(ledger_root)
    try:
        inputs = load_swarm_projection_inputs(
            runtime.db,
            alerts_after=kwargs["after"],
            alerts_limit=kwargs["limit"],
            alerts_order=kwargs["order"],
        )
        return project_swarm_snapshot(
            inputs,
            project=kwargs.get("project"),
            mission_id=kwargs.get("mission_id"),
            state_filter=kwargs.get("state"),
            include_ended=kwargs.get("include_ended", True),
            include_native=kwargs.get("include_native", True),
        )
    finally:
        runtime.close()


def _read_alerts(ledger_root, after, limit, order):
    runtime = Runtime(ledger_root)
    try:
        return list_alerts(runtime.db, after=after, limit=limit, order=order)
    finally:
        runtime.close()


def mount_swarm_routes(app, cfg):
    # --- 4 Canonical Mission Endpoints (P1-15: all heavy I/O off event loop) ---
    @app.get("/api/swarm/missions")
    async def swarm_missions_list(
        project: str | None = None,
        state: str | None = None,
        include_ended: bool = True,
        include_native: bool = True,
        after: int = 0,
        limit: int = 50,
        order: str = "asc",
    ):
        snap = await asyncio.to_thread(
            _read_missions,
            cfg.ledger_root,
            project=project,
            state=state,
            include_ended=include_ended,
            include_native=include_native,
            after=after,
            limit=limit,
            order=order,
        )
        return {"ok": True, **snap}

    @app.get("/api/swarm/missions/{mission_id}")
    async def swarm_mission_get(
        mission_id: str,
        include_native: bool = True,
        after: int = 0,
        limit: int = 50,
        order: str = "asc",
    ):
        snap = await asyncio.to_thread(
            _read_missions,
            cfg.ledger_root,
            mission_id=mission_id,
            include_ended=True,
            include_native=include_native,
            after=after,
            limit=limit,
            order=order,
        )
        if not snap["missions"]:
            fail("mission_not_found", f"Mission not found: {mission_id}")
        return {"ok": True, "mission": snap["missions"][0], "alerts": snap["alerts"], "next_cursor": snap["next_cursor"]}

    @app.post("/api/swarm/missions/{mission_id}/dispatch")
    async def swarm_mission_dispatch(mission_id: str, request: Request):
        body = await _parse_json_obj(request)
        if isinstance(body, JSONResponse):
            return body
        result = await asyncio.to_thread(
            dispatch_mission_member,
            cfg.ledger_root,
            mission_id,
            body,
            worktree_root=cfg.worktree_root,
            bus=cfg.build_bus_client(),
        )
        return {"ok": True, **result}

    @app.post("/api/swarm/missions/{mission_id}/settle")
    async def swarm_mission_settle(mission_id: str, request: Request):
        body = await _parse_json_obj(request, allow_empty=True)
        if isinstance(body, JSONResponse):
            return body
        status_code, payload = await asyncio.to_thread(
            settle_mission,
            cfg.ledger_root,
            mission_id,
            body,
            bus=cfg.build_bus_client(timeout=3.0),
        )
        if status_code != 200:
            err_headers = {"X-Pocket-Hop": "apm"}
            if isinstance(payload, dict) and payload.get("code"):
                err_headers["X-Pocket-Error-Code"] = str(payload["code"])
            return JSONResponse(payload, status_code=status_code, headers=err_headers)
        return payload

    @app.post("/api/swarm/missions/{mission_id}/halt")
    async def swarm_mission_halt(mission_id: str, request: Request):
        body = await _parse_json_obj(request, allow_empty=True)
        if isinstance(body, JSONResponse):
            return body
        from_mobile = _is_mobile_request(request)
        status_code, payload = await asyncio.to_thread(
            halt_mission,
            cfg.ledger_root,
            mission_id,
            body,
            bus=cfg.build_bus_client(timeout=2.5),
            from_mobile=from_mobile,
        )
        if status_code != 200:
            err_headers = {"X-Pocket-Hop": "apm"}
            if isinstance(payload, dict) and payload.get("code"):
                err_headers["X-Pocket-Error-Code"] = str(payload["code"])
            return JSONResponse(payload, status_code=status_code, headers=err_headers)
        return payload

    @app.get("/api/alerts")
    async def alerts(after: int = 0, limit: int = 50, order: str = "asc"):
        data = await asyncio.to_thread(_read_alerts, cfg.ledger_root, after, limit, order)
        return {"ok": True, "items": data["alerts"], **data}
