"""Loopback HTTP service and SSE stream composing domain, storage, and executor layers."""

import argparse
import asyncio
from contextlib import asynccontextmanager
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import secrets
import sqlite3
import subprocess

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles

from ..domain.errors import InputError, canonical, contained, digest, fail, file_digest, realpath
from ..domain.task_rules import WORKFLOW, required_criteria
from ..domain.views.briefing import build_brief, criteria_view, link_history, short_brief
from ..domain.views.panorama import build_panorama
from ..domain.views.presentation import event_view
from ..domain.views.project_state import build_project_state
from ..domain.views.workflow import attach_project_context, task_list
from ..executors.dispatcher import drain
from ..executors.legacy_codex.cli_queue import LegacyCodexOps, read_native, scan_registered
from ..executors.legacy_codex.native_reader import open_legacy_reader
from ..executors.legacy_codex.sqlite_titles import registered_threads as legacy_codex_threads
from ..executors.release_verifier import verify_release
from ..executors.session_catalog import decorate_changes, decorate_history, resolve_catalog
from ..executors.watchdog import SwarmWatchdog
from ..storage.backlog_store import list_issues
from ..storage.coordinator_store import list_project_coordinators
from ..storage.files import read_json, write_json
from ..storage.history_store import History
from ..storage.ledger import Runtime
from ..storage.swarm_store import list_mission_records
from ..storage.sync_store import inbox_items, registrations
from .backlog_routes import mount_backlog_routes
from .config import fetch_local_http, load_config, local_project_scope, project_scopes
from .coordinator_routes import mount_coordinator_routes
from .swarm_routes import mount_swarm_routes


def _open_history(cfg, initialize=False):
    return History(
        cfg.ledger_root,
        initialize=initialize,
        allowed_source_roots=cfg.allowed_source_roots or None,
        allowed_http_sources=cfg.allowed_http_sources or None,
        http_fetcher=fetch_local_http,
    )


def _open_runtime(cfg, initialize=False):
    return Runtime(cfg.ledger_root, initialize=initialize)


def _catalog_resolver(cfg):
    bus_client = cfg.build_bus_client()
    return lambda values: resolve_catalog(values, bus_client=bus_client, fallback_reader=legacy_codex_threads)


def _collect_project_state(runtime, local_scope):
    db = runtime.db
    db.execute("BEGIN")
    try:
        def rows(table):
            if db.execute("SELECT 1 FROM sqlite_master WHERE name=?", (table,)).fetchone() is None:
                return []
            return [json.loads(row[0]) for row in db.execute(f"SELECT payload FROM {table}")]

        leases = []
        if db.execute("SELECT 1 FROM sqlite_master WHERE name='swarm_leases'").fetchone():
            leases = [
                {**dict(row), **(json.loads(row["payload"]) if row["payload"] else {})}
                for row in db.execute("SELECT id,change_id,parent_id,project,base_repo,role,status,session_key,worktree_path,branch,payload,updated_at FROM swarm_leases")
            ]
        watchdogs = []
        if db.execute("SELECT 1 FROM sqlite_master WHERE name='swarm_watchdog'").fetchone():
            watchdogs = [
                {"change_id": row["change_id"], "session_key": row["session_key"], "state": row["state"], "payload": json.loads(row["payload"]), "updated_at": row["updated_at"]}
                for row in db.execute("SELECT change_id,session_key,state,payload,updated_at FROM swarm_watchdog")
            ]
        return build_project_state(
            rows("history_projects"),
            runtime.registered_projects(),
            rows("changes"),
            rows("runs"),
            registrations(runtime),
            leases=leases,
            watchdogs=watchdogs,
            local_scope=local_scope,
            issues=list_issues(db, status="open"),
            missions=list_mission_records(db),
        )
    finally:
        db.rollback()


def create_app(root, token, port=8766, *, config=None, startfile_fn=None):
    cfg = config or load_config(root)
    root = cfg.ledger_root
    project = cfg.project_root
    evidence_root = cfg.default_evidence_root
    origin = f"http://127.0.0.1:{port}"
    cookie_name = f"apm_session_{port}"

    source_hash = hashlib.sha256()
    for path in sorted((project / "apm").rglob("*.py")):
        source_hash.update(path.relative_to(project / "apm").as_posix().encode() + path.read_bytes())
    revision = subprocess.run(
        ["git", "-c", f"safe.directory={project.as_posix()}", "rev-parse", "HEAD"],
        cwd=project,
        capture_output=True,
        text=True,
        creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
    )
    build = {
        "source_commit": revision.stdout.strip() if revision.returncode == 0 else None,
        "source_sha256": source_hash.hexdigest(),
        "process_id": os.getpid(),
        "started_at": datetime.now(timezone.utc).isoformat(),
    }

    @asynccontextmanager
    async def lifespan(app):
        stop = asyncio.Event()

        async def recover():
            reader = None
            legacy_ops = LegacyCodexOps()
            last_worker_error = None
            try:
                while not stop.is_set():
                    try:
                        policy_file = root / "sync/policy.json"
                        policy = await asyncio.to_thread(read_json, policy_file)
                        if policy is not None:
                            try:
                                if reader and reader.process.poll() is not None:
                                    await asyncio.to_thread(reader.close)
                                    reader = None
                                if reader is None:
                                    reader = await asyncio.to_thread(open_legacy_reader, policy, root / "sync")
                                if reader:
                                    if policy.get("native_item_scan"):
                                        await asyncio.to_thread(scan_registered, root, reader, 50)
                                    await asyncio.to_thread(read_native, root, reader, 20)
                            except (OSError, ValueError, KeyError, sqlite3.Error, __import__("queue").Empty):
                                if reader:
                                    await asyncio.to_thread(reader.close)
                                    reader = None
                            bus = await asyncio.to_thread(cfg.build_bus_client)
                            await asyncio.to_thread(drain, root, 20, True, legacy_ops=legacy_ops, bus_client=bus)
                        last_worker_error = None
                    except (OSError, ValueError, KeyError, sqlite3.Error, __import__("queue").Empty) as error:
                        detail = str(error)
                        if detail != last_worker_error:
                            await asyncio.to_thread(write_json, root / "sync/worker-error.json", {"detail": detail})
                            last_worker_error = detail
                    try:
                        await asyncio.wait_for(stop.wait(), timeout=2)
                    except TimeoutError:
                        pass
            finally:
                if reader:
                    await asyncio.to_thread(reader.close)

        async def watchdog_loop():
            wd = SwarmWatchdog(root, None, alert_webhook=cfg.alert_webhook, auto_stop_on_budget=False)
            active_interval = max(2, int(cfg.watchdog_interval_seconds))
            idle_interval = max(active_interval, int(cfg.watchdog_idle_interval_seconds))
            while not stop.is_set():
                sleep_s = idle_interval
                try:
                    bus = await asyncio.to_thread(cfg.build_bus_client)
                    if bus is not None:
                        wd.bus = bus
                        tick_res = await asyncio.to_thread(wd.tick)
                        if (tick_res or {}).get("has_active"):
                            sleep_s = active_interval
                except (OSError, ValueError, sqlite3.Error) as error:
                    await asyncio.to_thread(write_json, root / "swarm/watchdog-error.json", {"detail": str(error)})
                try:
                    await asyncio.wait_for(stop.wait(), timeout=sleep_s)
                except TimeoutError:
                    pass

        worker = asyncio.create_task(recover())
        watcher = asyncio.create_task(watchdog_loop())
        yield
        stop.set()
        await asyncio.gather(worker, watcher)

    app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)
    mount_swarm_routes(app, cfg)
    mount_backlog_routes(app, cfg)
    mount_coordinator_routes(app, cfg)

    def _apm_error(status: int, code: str, detail: str | None = None, *, retryable: bool = False):
        msg = detail or code
        return JSONResponse(
            {"ok": False, "hop": "apm", "code": code, "error": code, "detail": msg, "message": msg, "retryable": retryable},
            status_code=status,
            headers={"X-Pocket-Hop": "apm", "X-Pocket-Error-Code": code},
        )

    @app.middleware("http")
    async def boundary(request: Request, call_next):
        if request.headers.get("host") != f"127.0.0.1:{port}":
            return _apm_error(403, "host_rejected", "Request host is not allowed")
        supplied_origin = request.headers.get("origin")
        if supplied_origin and supplied_origin != origin:
            return _apm_error(403, "origin_rejected", "Request origin is not allowed")
        if request.url.path.startswith("/api/"):
            supplied = request.headers.get("authorization", "").removeprefix("Bearer ")
            supplied = supplied or request.cookies.get(cookie_name, request.cookies.get("apm_session", ""))
            if not secrets.compare_digest(supplied, token):
                return _apm_error(401, "session_required", "Valid APM session token required")
        response = await call_next(request)
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["Content-Security-Policy"] = (
            "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
            "img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'"
        )
        if request.url.path.startswith("/api/"):
            response.headers["Cache-Control"] = "no-store"
        return response

    @app.exception_handler(InputError)
    async def domain_error(request, error):
        code = getattr(error, "error_code", "invalid_input")
        not_found_codes = {"issue_not_found", "idea_not_found", "batch_not_found", "mission_not_found", "coordinator_not_found"}
        conflict_codes = {
            "revision_conflict", "claim_conflict", "idempotency_conflict", "alias_conflict",
            "binding_in_use", "write_scope_conflict", "dependency_blocked",
            "dependency_cycle", "merge_conflict", "landing_in_progress",
            "write_scope_violation", "spawn_uncertain", "lease_already_active",
            "lease_state_changed", "swarm_land_required", "target_branch_mismatch",
            "detached_head", "target_head_drift", "candidate_sha_mismatch",
            "candidate_sha_missing", "land_receipt_required", "base_not_ancestor", "spawn_in_progress",
            "preservation_failed", "member_still_working", "member_needs_attention",
            "settle_precheck_failed", "batch_frozen", "batch_not_frozen",
            "l1_incomplete", "l2_gate_required", "l2_failed_issues_present",
            "l3_failed_issues_present", "review_not_approved", "review_evidence_required",
            "candidate_mismatch", "already_promoted", "batch_gate_required",
            "issue_in_other_batch",
        }
        status = 404 if code in not_found_codes else (409 if code in conflict_codes else 400)
        return _apm_error(status, code, str(error))

    @app.exception_handler(OSError)
    async def file_error(request, error):
        return _apm_error(400, "evidence_unavailable", str(error))

    @app.exception_handler(Exception)
    async def unhandled_error(request, error):
        return _apm_error(500, "APM_INTERNAL_ERROR", "APM service internal error", retryable=True)

    @app.get("/health")
    async def health():
        return {"service": "AIProjectManager", "status": "ready", **build}

    @app.get("/api/integration/version")
    async def integration_version():
        return {"ok": True, "commit": build["source_commit"], **build}

    @app.post("/session")
    async def session(request: Request):
        try:
            body = await request.json()
        except ValueError:
            return JSONResponse({"error": "json_required"}, status_code=400)
        if not isinstance(body, dict):
            return JSONResponse({"error": "json_object_required"}, status_code=400)
        if not secrets.compare_digest(str(body.get("token", "")), token):
            return JSONResponse({"error": "session_required"}, status_code=401)
        response = JSONResponse({"ok": True})
        response.set_cookie(cookie_name, token, httponly=True, samesite="strict")
        return response

    @app.get("/api/sync/sessions")
    def sync_sessions(session: str):
        runtime = _open_runtime(cfg)
        try:
            if not runtime.db.execute("SELECT 1 FROM sqlite_master WHERE name='sync_sessions'").fetchone():
                return []
            rows = runtime.db.execute("SELECT payload FROM sync_sessions WHERE json_extract(payload,'$.identity.session')=? ORDER BY rowid", (session,))
            return [json.loads(row[0]) for row in rows]
        finally:
            runtime.close()

    @app.get("/api/inbox")
    def sync_inbox(recipient: str, actionable: bool = False):
        runtime = _open_runtime(cfg)
        try:
            resolver = _catalog_resolver(cfg)
            tasks = [json.loads(row[0]) for row in runtime.db.execute("SELECT payload FROM changes")]
            catalog = resolver([v for task in tasks for v in (task.get("owner"), task.get("receiver"))])
            return inbox_items(runtime, recipient, actionable, catalog=catalog)
        finally:
            runtime.close()

    @app.get("/api/observation/{sequence}")
    def observation_source(sequence: int):
        runtime = _open_runtime(cfg)
        try:
            row = runtime.db.execute(
                "SELECT payload FROM events WHERE sequence=? AND kind IN ('observe','session_observation','correlate_observation')",
                (sequence,),
            ).fetchone()
            if not row:
                fail("not_found", "Select a recorded tool event")
            payload = json.loads(row[0])
            observation = payload["request"].get("observation") or (
                payload["result"].get("observation") if payload["result"].get("scope") == "session" else None
            )
            if not observation:
                fail("not_found", "Select a recorded observation source")
            path = realpath(observation.get("raw_ref"))
            if not contained(path, realpath(str(root))):
                fail("source_scope", "Read the original event inside this ledger")
            actual = file_digest(path)
            if actual != observation.get("payload_sha256"):
                fail("source_changed", "Original event SHA differs")
            with Path(path).open("rb") as stream:
                raw = stream.read(4097)
            return {
                "path": path,
                "sha256": actual,
                "preview": raw[:4096].decode("utf-8", errors="replace"),
                "preview_truncated": len(raw) > 4096,
                "executor": observation.get("executor_identity"),
            }
        finally:
            runtime.close()

    @app.get("/api/overview")
    def overview(project: str | None = None):
        runtime = _open_runtime(cfg)
        try:
            runtime.db.execute("BEGIN")
            result = runtime.snapshot(project)
            for change in result["changes"]:
                if "criteria" in change:
                    change["criteria"] = criteria_view(change["criteria"])
            registered = runtime.registered_projects()
            result["project_scopes"] = project_scopes(result["changes"], cfg.project_root, evidence_root, registered)
            result.update(
                cursor=runtime.db.execute("SELECT coalesce(max(sequence),0) FROM events").fetchone()[0],
                workflow=WORKFLOW,
                root=str(root),
                project_root=str(cfg.project_root),
                project_lifecycle="ongoing",
                coverage={"kind": "explicit_isolated_scope", "included": len(result["changes"]), "description": "已接纳项目的当前事项与真实进展"},
            )
            runtime.db.commit()
            decorate_changes(result["changes"], result["runs"], catalog_resolver=_catalog_resolver(cfg))
            try:
                store = _open_history(cfg)
            except InputError as error:
                if error.error_code != "history_schema_missing":
                    raise
                projects_rows = []
            else:
                try:
                    projects_rows = store.rows("history_projects")
                finally:
                    store.close()
            attach_project_context(result, projects_rows, registrations(runtime), runtime.work_relations())
            if project:
                scopes = [row for row in result["project_scopes"] if row["project"].casefold() == project.casefold()]
                if not scopes:
                    return JSONResponse(
                        {"error": "project_missing", "detail": "项目尚待接纳。先运行 APM.cmd projects；首次接入使用 project-register。"},
                        status_code=400,
                    )
                result["project_scopes"] = scopes
            selected = {row["project"].casefold() for row in result["project_scopes"]}
            result["project_releases"] = {
                row["id"]: (row.get("current") or {}).get("runtime_release")
                for row in projects_rows
                if row["id"].casefold() in selected and (row.get("current") or {}).get("runtime_release")
            }
            return result
        finally:
            runtime.close()

    @app.get("/api/integration/project-state")
    def integration_project_state():
        runtime = _open_runtime(cfg)
        try:
            return _collect_project_state(runtime, local_project_scope(project, evidence_root))
        finally:
            runtime.close()

    @app.get("/api/projects")
    def projects():
        runtime = _open_runtime(cfg)
        try:
            changes = runtime.project_changes()
            return {
                "projects": project_scopes(changes, cfg.project_root, evidence_root, runtime.registered_projects()),
                "coordinators": list_project_coordinators(runtime.db, include_counts=True),
            }
        finally:
            runtime.close()

    @app.get("/api/work")
    def work(project: str | None = None, query: str | None = None, state: str | None = None, limit: int = 12):
        if not 1 <= limit <= 50 or state not in {None, "all", *WORKFLOW}:
            return JSONResponse({"error": "work_selection_invalid"}, status_code=400)
        snapshot = overview(project)
        if isinstance(snapshot, JSONResponse):
            return snapshot
        return task_list(snapshot, query, state, limit)

    @app.get("/api/events")
    def events(after: int = 0, task: str | None = None, latest: bool = False, limit: int = 200):
        runtime = _open_runtime(cfg)
        try:
            result = runtime.event_page(after, limit, change_id=task, latest=latest)
            tasks = [json.loads(row[0]) for row in runtime.db.execute("SELECT payload FROM changes")]
            resolver = _catalog_resolver(cfg)
            values = [
                v
                for ev in result["events"]
                for v in (ev["payload"].get("request", {}).get("initiator_session"), (ev["payload"].get("request", {}).get("identity") or {}).get("session"))
            ]
            catalog = resolver(values)
            for event in result["events"]:
                event["readable"] = event_view(event, tasks, catalog)
            return result
        finally:
            runtime.close()

    @app.get("/api/brief")
    def brief(project: str | None = None, task: str | None = None, compact: bool = False):
        snapshot = overview()
        store = _open_history(cfg)
        resolver = _catalog_resolver(cfg)
        try:
            history = store.overview()
            decorate_history(history["entities"], store.rows("history_facts"), history["sources"], snapshot["changes"], catalog_resolver=resolver)
        finally:
            store.close()
        try:
            result = build_brief(snapshot, history, project, task)
            if compact:
                all_tasks = [t for p in result["projects"] for t in p["continuations"]]
                catalog = resolver([v for t in all_tasks for v in (t.get("owner"), t.get("receiver"), t.get("next_owner"))])
                return short_brief(result, task, catalog=catalog)
            return result
        except ValueError as error:
            return JSONResponse(
                {
                    "error": "brief_selection_invalid",
                    "detail": str(error),
                    "recovery": "先运行 APM.cmd projects 查询项目；首次接入使用 project-register，再运行 brief --project <项目>。",
                },
                status_code=400,
            )

    @app.get("/api/history/overview")
    def history_overview(include_out_of_scope: bool = False):
        store = _open_history(cfg)
        try:
            result = store.overview(include_out_of_scope)
            changes = overview()["changes"]
            decorate_history(result["entities"], store.rows("history_facts"), result["sources"], changes, catalog_resolver=_catalog_resolver(cfg))
            for entity in result["entities"]:
                entity["linked_work"] = link_history(entity, changes)
            return result
        finally:
            store.close()

    @app.get("/api/history/entity/{key}")
    def history_detail(key: str):
        store = _open_history(cfg)
        try:
            result = store.detail(key)
            changes = overview()["changes"]
            decorate_history([result["entity"]], result["basis"], store.rows("history_sources"), changes, catalog_resolver=_catalog_resolver(cfg))
            result["entity"]["linked_work"] = link_history(result["entity"], changes)
            return result
        finally:
            store.close()

    @app.get("/api/panorama")
    def panorama(project: str | None = None):
        snapshot = overview()
        store = _open_history(cfg)
        runtime = _open_runtime(cfg)
        resolver = _catalog_resolver(cfg)
        try:
            history = store.overview()
            facts = store.rows("history_facts")
            decorate_history(history["entities"], facts, history["sources"], snapshot["changes"], catalog_resolver=resolver)
            rows = runtime.db.execute("SELECT * FROM events WHERE sequence<=? ORDER BY sequence", (snapshot["cursor"],)).fetchall()
            event_rows = [{**dict(row), "payload": json.loads(row["payload"])} for row in rows]
            catalog = resolver([row.get("owner") for row in snapshot.get("changes", [])])
            return build_panorama(snapshot, history, facts, event_rows, project, catalog=catalog)
        except ValueError as error:
            return JSONResponse({"error": "panorama_selection_invalid", "detail": str(error)}, status_code=400)
        finally:
            store.close()
            runtime.close()

    @app.post("/api/session/open")
    async def open_session(request: Request):
        try:
            body = await request.json()
        except ValueError:
            return JSONResponse({"error": "json_required"}, status_code=400)
        return await asyncio.to_thread(_open_session, body)

    def _open_session(body):
        thread_id = body.get("thread_id") if isinstance(body, dict) else None
        snapshot = overview()
        store = _open_history(cfg)
        try:
            history = store.overview()
            decorate_history(history["entities"], store.rows("history_facts"), history["sources"], snapshot["changes"], catalog_resolver=_catalog_resolver(cfg))
        finally:
            store.close()
        registered = {link["id"]: link for row in snapshot["changes"] + history["entities"] for link in row.get("sessions", [])}
        if not isinstance(thread_id, str) or thread_id not in registered:
            return JSONResponse({"error": "session_link_required", "detail": "选择事项中已登记的 Agent 会话。"}, status_code=400)
        opener = startfile_fn or getattr(os, "startfile", None)
        if opener is None:
            return JSONResponse({"error": "session_open_platform", "detail": "请使用会话原生链接打开。"}, status_code=501)
        opener(registered[thread_id]["url"])
        return {"accepted": True, "thread_id": thread_id}

    @app.get("/api/history/source/{key}")
    def history_source(key: str, version: str | None = None, fact: str | None = None):
        store = _open_history(cfg)
        try:
            return store.source_detail(key, version, fact)
        finally:
            store.close()

    @app.post("/api/history/command")
    async def history_command(request: Request):
        if len(await request.body()) > 4 * 1024 * 1024:
            return JSONResponse({"error": "request_too_large"}, status_code=413)
        try:
            body = await request.json()
        except ValueError:
            return JSONResponse({"error": "json_required"}, status_code=400)
        if not isinstance(body, dict) or body.get("action") not in {"import", "sync", "scope"}:
            return JSONResponse({"error": "history_action_required"}, status_code=400)
        return await asyncio.to_thread(_history_command, body)

    def _history_command(body):
        store = _open_history(cfg)
        try:
            return store.apply(body)
        except (KeyError, TypeError, ValueError) as error:
            if isinstance(error, InputError):
                raise
            return JSONResponse({"error": "manifest_invalid", "detail": str(error)}, status_code=400)
        finally:
            store.close()

    @app.post("/api/command")
    async def command(request: Request):
        if len(await request.body()) > 65536:
            return JSONResponse({"error": "request_too_large"}, status_code=413)
        try:
            body = await request.json()
        except ValueError:
            return JSONResponse({"error": "json_required"}, status_code=400)
        return await asyncio.to_thread(_command, body)

    def _command(body):
        allowed = {
            "create", "start", "progress", "wait", "report_failure", "submit", "rework", "assign",
            "map_criteria", "record_acceptance", "complete", "pause", "authorize_resume", "resume",
            "register_session", "handoff", "inbox_ack", "record_release", "register_project",
            "relate_work", "adopt_evidence_root", "expand_write_scope", "set_dependencies",
        }
        if not isinstance(body, dict) or body.get("action") not in allowed:
            return JSONResponse({"error": "action_rejected"}, status_code=400)
        if body["action"] == "complete" and ("landed_commit" in body or "land_operation_id" in body):
            return _apm_error(409, "land_receipt_required", "External complete cannot forge landed_commit; land via swarm settle")
        if body["action"] == "create":
            change = body.get("change", {})
            if not isinstance(change, dict):
                return JSONResponse({"error": "change_required"}, status_code=400)
            registration = _open_runtime(cfg)
            try:
                project_name = change.get("project")
                if not isinstance(project_name, str) or not project_name:
                    return JSONResponse({"error": "project_scope"}, status_code=400)
                existing = registration.project_changes(project_name)
                scopes = project_scopes(existing, cfg.project_root, evidence_root, registration.registered_projects(), task_defaults=True)
            finally:
                registration.close()
            target_root = realpath(change.get("write_root"))
            adopted = next((x for x in scopes if x["project"] == change.get("project") and x["write_root"] == target_root), None)
            if not adopted and contained(target_root, realpath(str(cfg.worktree_root))):
                adopted = next((x for x in scopes if x["project"] == change.get("project")), None)
            if not adopted:
                return JSONResponse({"error": "project_scope"}, status_code=400)
            required_criteria(change)
            if not str(change.get("owner", "")).strip():
                return JSONResponse({"error": "owner_required"}, status_code=400)
            if change.get("evidence_root"):
                selected = realpath(change["evidence_root"])
                approved = [adopted["evidence_root"], adopted["write_root"]] + [
                    row["evidence_root"]
                    for row in existing
                    if row.get("authorization", {}).get("status") == "approved"
                    and row.get("evidence_root")
                    and row["project"].casefold() == change.get("project", "").casefold()
                    and realpath(row["write_root"]) == target_root
                ]
                if not Path(selected).is_dir() or not any(contained(selected, realpath(path)) for path in approved):
                    return JSONResponse(
                        {"error": "evidence_scope", "detail": "Select an approved project evidence directory; evidence-root records a new task directory with its approval."},
                        status_code=400,
                    )
                change["evidence_root"] = selected
            else:
                change["evidence_root"] = adopted["evidence_root"]
        runtime = _open_runtime(cfg)
        try:
            return runtime.apply(body, release_verifier=verify_release)
        except (KeyError, TypeError, ValueError) as error:
            if body.get("action") in {"submit", "handoff", "record_release", "register_session"}:
                write_json(
                    root / "sync/failures" / (digest(body) + ".json"),
                    {"request": body, "error_code": getattr(error, "error_code", "invalid_input"), "detail": str(error)},
                )
            if isinstance(error, InputError):
                raise
            return JSONResponse({"error": "invalid_input", "detail": str(error)}, status_code=400)
        finally:
            runtime.close()

    @app.get("/api/stream")
    async def stream(request: Request, after: int = 0):
        if after < 0:
            return JSONResponse({"error": "cursor_invalid"}, status_code=400)
        try:
            after = max(after, int(request.headers.get("last-event-id", "0")))
        except ValueError:
            return JSONResponse({"error": "cursor_invalid"}, status_code=400)

        def read_page(cursor):
            runtime = _open_runtime(cfg)
            try:
                maximum = runtime.db.execute("SELECT coalesce(max(sequence),0) FROM events").fetchone()[0]
                return maximum, runtime.event_page(cursor, 200)
            finally:
                runtime.close()

        async def generate():
            cursor = after
            while not await request.is_disconnected():
                maximum, page = await asyncio.to_thread(read_page, cursor)
                if cursor > maximum:
                    yield "event: resync\ndata: {}\n\n"
                    return
                if page["events"]:
                    cursor = page["next_cursor"]
                    yield f"id: {cursor}\nevent: changed\ndata: {canonical({'cursor': cursor})}\n\n"
                else:
                    yield ": connected\n\n"
                await asyncio.sleep(0.3)

        return StreamingResponse(generate(), media_type="text/event-stream", headers={"Cache-Control": "no-store"})

    @app.api_route("/api/{path:path}", methods=["GET", "POST", "PUT", "PATCH", "DELETE"])
    async def api_not_found(path: str):
        return _apm_error(404, "not_found", f"Unknown API endpoint: /api/{path}")

    dist = project / "web/dist"
    if dist.is_dir():
        app.mount("/", StaticFiles(directory=dist, html=True), name="workbench")
    return app


def main():
    import uvicorn

    parser = argparse.ArgumentParser(description="AI项目管理本机隔离工作台")
    parser.add_argument("--root", required=True)
    parser.add_argument("--port", type=int, default=8766)
    parser.add_argument("--evidence-root")
    args = parser.parse_args()
    cfg = load_config(args.root, evidence_root=args.evidence_root)
    runtime = _open_runtime(cfg, initialize=True)
    runtime.close()
    history = _open_history(cfg, initialize=True)
    history.close()
    path = cfg.ledger_root / "connection.json"
    existing = json.loads(path.read_text()) if path.exists() else {}
    token = existing.get("token") or secrets.token_urlsafe(32)
    path.write_text(json.dumps({"url": f"http://127.0.0.1:{args.port}", "token": token, "root": str(path.parent)}, indent=2), encoding="utf-8")
    path.chmod(0o600)
    uvicorn.run(create_app(cfg.ledger_root, token, args.port, config=cfg), host="127.0.0.1", port=args.port, access_log=False)
