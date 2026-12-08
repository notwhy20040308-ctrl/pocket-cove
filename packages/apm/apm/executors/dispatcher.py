"""Receipt-driven stage delivery dispatcher and history projection over the sync outbox."""

from contextlib import contextmanager
import json
import os
from pathlib import Path
import re
import sqlite3
import time

from ..domain.errors import InputError, canonical, digest, fail, file_digest, now
from ..domain.handoff import action_prompt, stage_obsolete
from ..storage.files import read_json, write_json
from ..storage.history_store import History
from ..storage.ledger import Runtime, replay
from ..storage.sync_store import (
    allocate_delivery_reference,
    has_pending_prerequisites,
    installed,
    project_in_sync_scope,
    registrations,
    save_delivery,
)
from .runtime_bus_client import RuntimeBusClient


@contextmanager
def drain_lock(root):
    folder = Path(root) / "sync"
    folder.mkdir(exist_ok=True)
    stream = (folder / "drain.lock").open("a+b")
    try:
        if os.name == "nt":
            import msvcrt

            stream.seek(0)
            if stream.read(1) == b"":
                stream.write(b"0")
                stream.flush()
            stream.seek(0)
            try:
                msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
            except OSError:
                yield False
                return
        else:
            import fcntl

            try:
                fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                yield False
                return
        yield True
    finally:
        stream.close()


def _load_bus_routes(runtime, policy):
    """Merge configured bus routes with active swarm lease session routes."""
    settings = policy.get("runtime_bus") or {}
    legacy_key = "_".join(("agent", "pocket"))
    is_legacy = False
    if not settings and policy.get(legacy_key):
        settings = policy[legacy_key]
        is_legacy = True
    routes = dict(settings.get("recipients", {})) if (settings.get("config") or settings.get("base_url")) else {}
    if runtime.db.execute("SELECT 1 FROM sqlite_master WHERE name='swarm_leases'").fetchone():
        for row in runtime.db.execute(
            "SELECT change_id, session_key FROM swarm_leases WHERE status IN ('active', 'provisioning') AND session_key IS NOT NULL"
        ):
            change_row = runtime.db.execute("SELECT payload FROM changes WHERE id=?", (row[0],)).fetchone()
            if change_row:
                owner = json.loads(change_row[0]).get("owner")
                if owner and owner not in routes:
                    routes[owner] = row[1]
            if row[1] not in routes:
                routes[row[1]] = row[1]
    return settings, routes, is_legacy


def _build_bus_client(settings, *, is_legacy=False):
    label = "-".join(("agent", "pocket")) if is_legacy else settings.get("transport_label", "runtime-bus")
    if settings.get("base_url"):
        return RuntimeBusClient(
            base_url=settings["base_url"],
            auth_token=settings.get("token", ""),
            auth_header=settings.get("auth_header", "Authorization"),
            auth_prefix=settings.get("auth_prefix", "Bearer "),
            route_prefix=settings.get("route_prefix", "/api/runtime/v1"),
            transport_label=label,
        )
    if not settings.get("config"):
        return None
    return RuntimeBusClient.from_config_file(
        settings["config"],
        transport_label=label,
    )


def bus_stage_delivery(runtime, item, settings, *, is_legacy=False, bus_client=None):
    client = bus_client or _build_bus_client(settings, is_legacy=is_legacy)
    if client is None:
        item["last_transport_error"] = "RuntimeBusNotConfigured"
        return save_delivery(runtime, item)
    dispatch_key = "pocket_dispatch" if is_legacy and "pocket_dispatch" in item else "bus_dispatch"
    if dispatch_key not in item and "pocket_dispatch" in item:
        dispatch_key = "pocket_dispatch"
    try:
        client.reconcile_stage_delivery(item, dispatch_key=dispatch_key, allow_send=item["status"] != "queued")
    except (OSError, ValueError, KeyError) as error:
        item["last_transport_error"] = type(error).__name__
        if item["status"] != "queued":
            item["status"] = "delivery_uncertain"
    else:
        item.pop("last_transport_error", None)
    return save_delivery(runtime, item)


def drain(root, limit=20, deliver_stage=True, *, legacy_ops=None, bus_client=None, monotonic=time.monotonic):
    with drain_lock(root) as acquired:
        if not acquired:
            return {"busy": True}
        return _drain(root, limit, deliver_stage, legacy_ops=legacy_ops, bus_client=bus_client, monotonic=monotonic)


def _drain(root, limit, deliver_stage, *, legacy_ops=None, bus_client=None, monotonic=time.monotonic):
    runtime = Runtime(root)
    projected = []
    try:
        if not installed(runtime.db):
            return {"replay": {"results": []}, "projected": []}
        adopted = {r["change_id"] for r in registrations(runtime)}

        def opted_in(request):
            if request.get("action") == "session_observation":
                if not isinstance(request.get("identity"), dict):
                    return False
                return any(r["enabled"] for r in registrations(runtime, request.get("identity")))
            change_id = request.get("change_id")
            if request.get("run_id"):
                try:
                    change_id = runtime.get("runs", request["run_id"])["change_id"]
                except ValueError:
                    return False
            if change_id not in adopted:
                return False
            try:
                change = runtime.get("changes", change_id)
            except ValueError:
                return False
            return project_in_sync_scope(runtime, change)

        replayed = replay(root, limit=limit, predicate=opted_in)
        rows = [
            json.loads(x[0])
            for x in runtime.db.execute(
                """SELECT payload FROM sync_outbox
                WHERE json_extract(payload,'$.projection')='pending'
                ORDER BY json_extract(payload,'$.sequence'), rowid LIMIT ?""",
                (limit,),
            )
        ]
        for value in rows:
            try:
                project_event(runtime, value)
                projected.append(value["id"])
            except (OSError, ValueError, sqlite3.Error) as error:
                value["last_error"] = str(error)
                runtime.db.rollback()
                runtime.db.execute("BEGIN IMMEDIATE")
                value = {**value, **runtime.get("sync_outbox", value["id"]), "last_error": str(error)}
                runtime.put("sync_outbox", value)
                runtime.db.commit()
        delivered = deliver(runtime, limit, legacy_ops=legacy_ops, bus_client=bus_client, monotonic=monotonic) if deliver_stage else []
        return {"replay": replayed, "projected": projected, "deliveries": delivered}
    finally:
        runtime.close()


def _item_dispatch(item):
    return item.get("bus_dispatch") or item.get("pocket_dispatch")


def deliver(runtime, limit, *, legacy_ops=None, bus_client=None, monotonic=time.monotonic):
    policy_path = runtime.root / "sync/policy.json"
    if not policy_path.exists():
        return []
    policy = read_json(policy_path) or {}
    settings, routes, is_legacy = _load_bus_routes(runtime, policy)
    legacy = policy.get("recipients", [])
    allowed = list(dict.fromkeys([*legacy, *routes]))
    result = []
    deadline = monotonic() + 10

    runtime.db.execute("BEGIN IMMEDIATE")
    try:
        pending = runtime.db.execute(
            """SELECT o.payload,c.payload FROM sync_outbox o JOIN changes c
            ON c.id=json_extract(o.payload,'$.change_id')
            WHERE json_extract(o.payload,'$.status')='pending'
            AND json_extract(o.payload,'$.recipient') IS NOT NULL"""
        ).fetchall()
        for payload, change_payload in pending:
            item = json.loads(payload)
            change = json.loads(change_payload)
            if stage_obsolete(item, change, has_pending_prerequisites(runtime, change)):
                item.update(status="superseded", withdrawal="never_dispatched")
                runtime.put("sync_outbox", item)
        runtime.db.commit()
    except BaseException:
        runtime.db.rollback()
        raise

    rows = runtime.db.execute(
        """SELECT payload FROM sync_outbox
        WHERE json_extract(payload,'$.status') IN ('queued','dispatching','delivery_uncertain')
        AND json_extract(payload,'$.recipient') IN (SELECT value FROM json_each(?))
        ORDER BY json_extract(payload,'$.withdraw_attempted_at'), rowid""",
        (canonical(allowed),),
    ).fetchall()
    for (payload,) in rows:
        item = json.loads(payload)
        if monotonic() >= deadline or len(result) >= limit:
            return result
        change = runtime.get("changes", item["change_id"])
        dispatch = _item_dispatch(item)
        if stage_obsolete(item, change, has_pending_prerequisites(runtime, change)):
            if dispatch:
                item.update(status="superseded", withdrawal="gateway_instruction_stale")
                item = save_delivery(runtime, item)
            elif item["recipient"] in legacy and legacy_ops is not None:
                item = legacy_ops.withdraw_obsolete(runtime, item, policy)
            else:
                continue
            result.append({"id": item["id"], "status": item["status"]})
        elif dispatch and item["status"] == "queued" and routes.get(item["recipient"]) == dispatch["sessionId"]:
            status = item["status"]
            item = bus_stage_delivery(runtime, item, settings, is_legacy=is_legacy, bus_client=bus_client)
            if item["status"] != status:
                result.append({"id": item["id"], "status": item["status"]})

    bus_kinds = ("submit", "handoff", "unblocked", "swarm_alert")
    rows = runtime.db.execute(
        """SELECT o.payload FROM sync_outbox o JOIN changes c
        ON json_extract(o.payload,'$.change_id')=c.id
        WHERE json_extract(o.payload,'$.status') IN ('pending','dispatching','delivery_uncertain')
        AND json_extract(o.payload,'$.projection')='applied'
        AND (
            json_extract(o.payload,'$.recipient') IN (SELECT value FROM json_each(?))
            OR (json_extract(o.payload,'$.recipient') IN (SELECT value FROM json_each(?))
                AND json_extract(o.payload,'$.kind') IN ('submit','handoff','unblocked','swarm_alert'))
        )
        AND json_extract(c.payload,'$.state')<>'paused'
        AND json_extract(c.payload,'$.generation')=json_extract(o.payload,'$.generation')
        ORDER BY o.rowid LIMIT ?""",
        (canonical(legacy), canonical(list(routes)), limit),
    ).fetchall()

    for item in [json.loads(x[0]) for x in rows]:
        if len(result) >= limit or monotonic() >= deadline:
            break
        if item.get("recipient") not in allowed:
            continue
        predecessor = runtime.db.execute(
            """SELECT 1 FROM sync_outbox
            WHERE json_extract(payload,'$.superseded_by')=?
            AND json_extract(payload,'$.status') IN ('queued','dispatching','delivery_uncertain') LIMIT 1""",
            (item["id"],),
        ).fetchone()
        if predecessor:
            continue
        change = runtime.get("changes", item["change_id"])
        if change["state"] == "paused" or change["generation"] != item["generation"]:
            continue
        if stage_obsolete(item, change, has_pending_prerequisites(runtime, change)):
            if item["status"] == "pending":
                item.update(status="superseded", withdrawal="never_dispatched")
                save_delivery(runtime, item)
            continue
        route = routes.get(item["recipient"])
        dispatch = _item_dispatch(item)
        eligible = (
            route
            and item["kind"] in bus_kinds
            and item["status"] == "pending"
            and not item.get("transport")
            and item["created_at"] >= settings.get("enabled_after", "")
        )
        if dispatch or eligible:
            if not dispatch:
                item["reference"] = item.get("reference") or allocate_delivery_reference(runtime, item["id"])
                payload_key = "pocket_dispatch" if is_legacy else "bus_dispatch"
                item[payload_key] = {
                    "sessionId": route,
                    "operationId": "apm-" + digest(item["id"]),
                    "startedAt": now(),
                    "text": action_prompt(item, change),
                }
                item["status"] = "dispatching"
                item = save_delivery(runtime, item)
                dispatch = item[payload_key]
            latest_change = runtime.get("changes", item["change_id"])
            if (
                route == dispatch["sessionId"]
                and item["status"] in {"dispatching", "delivery_uncertain"}
                and not stage_obsolete(item, latest_change, has_pending_prerequisites(runtime, latest_change))
            ):
                item = bus_stage_delivery(runtime, item, settings, is_legacy=is_legacy, bus_client=bus_client)
                result.append({"id": item["id"], "status": item["status"]})
            continue
        if item["recipient"] not in legacy or legacy_ops is None:
            continue
        dispatched = legacy_ops.deliver_legacy_item(runtime, item, policy)
        if dispatched is not None:
            result.append(dispatched)
    return result


def project_event(runtime, value):
    event = runtime.db.execute("SELECT * FROM events WHERE sequence=?", (value["sequence"],)).fetchone()
    event = {**dict(event), "payload": json.loads(event["payload"])}
    change = event["payload"]["result"].get("change")
    release = event["payload"]["result"].get("release")
    regs = [r for r in registrations(runtime) if r["change_id"] == value["change_id"]]
    entity_ids = sorted({e for r in regs for e in r["entity_ids"]})
    if change and (entity_ids or release):
        project_id = change["project"].casefold()
        source_path = write_json(runtime.root / "sync/sources" / (value["id"] + ".json"), event, immutable=True)
        store = History(runtime.root)
        try:
            entities, projects = [], []
            project = store.get("history_projects", project_id)
            if project is None:
                project = next((p for p in store.rows("history_projects") if p["id"].casefold() == project_id), None)
            if release and project is not None:
                release_key = "source_adoption" if release.get("kind") == "source_adoption" else "runtime_release"
                previous = project["current"].get(release_key, {})
                current_version = re.fullmatch(r"v?(\d+)\.(\d+)\.(\d+)", str(previous.get("version", "")))
                incoming_version = re.fullmatch(r"v?(\d+)\.(\d+)\.(\d+)", release["version"])
                older_version = (
                    current_version
                    and incoming_version
                    and tuple(map(int, incoming_version.groups())) < tuple(map(int, current_version.groups()))
                )
                if older_version or (previous and release["verified_at"] < previous["verified_at"]):
                    release = None
                    value["release_disposition"] = "older_receipt_retained"
                elif previous and release["verified_at"] == previous["verified_at"] and release["commit"] != previous["commit"]:
                    fail("release_conflict", "Equal deployment timestamps refer to different commits")
            aliases = ["runtime-revision"] + (["release-version"] if release and project else [])
            for key in entity_ids:
                existing = store.get("history_entities", key)
                if not existing:
                    fail("sync_entity_missing", key)
                linked = existing["current"].get("runtime_task_id")
                if linked and linked != change["id"]:
                    fail("sync_entity_conflict", key)
                entities.append(
                    {
                        **existing,
                        "expected_revision": existing["revision"],
                        "assessed_at": event["created_at"],
                        "based_on": existing["based_on"] + aliases,
                        "current": {
                            **existing["current"],
                            "runtime_task_id": change["id"],
                            "runtime_task_revision": change["revision"],
                            **({release_key: release, "adopted_version": release["version"]} if release and project else {}),
                        },
                    }
                )
            hist_project_id = project["id"] if project else project_id
            source = {
                "id": value["id"],
                "kind": "file",
                "project_id": hist_project_id,
                "locator": str(source_path),
                "snapshot_path": str(source_path),
                "sha256": file_digest(source_path),
                "observed_at": event["created_at"],
                "coverage": {"status": "complete", "scope": "Runtime exact event"},
            }
            manifest = {
                "schema": 1,
                "sources": [source],
                "facts": [
                    {
                        "id": "runtime-revision",
                        "source_id": value["id"],
                        "source_sha256": source["sha256"],
                        "entity_id": change["id"],
                        "field": "runtime_revision",
                        "value": change["revision"],
                        "original_value": change["revision"],
                        "selector": {"kind": "json", "pointer": "/payload/result/change/revision"},
                        "occurred_at": event["created_at"],
                        "grade": "machine_receipt",
                        "temporal_role": "historical",
                    }
                ],
                "entities": entities,
                "projects": [],
            }
            if release and project is not None:
                manifest["facts"].append(
                    {
                        "id": "release-version",
                        "source_id": value["id"],
                        "source_sha256": source["sha256"],
                        "entity_id": hist_project_id,
                        "field": "source_adoption_version" if release_key == "source_adoption" else "formal_version",
                        "value": release["version"],
                        "original_value": release["version"],
                        "selector": {"kind": "json", "pointer": "/payload/result/release/version"},
                        "occurred_at": release["verified_at"],
                        "grade": "machine_receipt",
                        "temporal_role": "historical",
                    }
                )
                fields = {release_key: release}
                if release_key == "runtime_release":
                    fields.update(formal_version=release["version"], formal_source=release["commit"], formal_recorded_at=release["verified_at"])
                projects.append(
                    {
                        **project,
                        "expected_revision": project["revision"],
                        "assessed_at": event["created_at"],
                        "based_on": project["based_on"] + ["release-version"],
                        "current": {**project["current"], **fields},
                    }
                )
                manifest["projects"] = projects
            request_path = runtime.root / "sync/requests" / (value["id"] + ".json")
            if request_path.exists():
                request = json.loads(request_path.read_text(encoding="utf-8"))
            else:
                request = {"operation_id": "history:projection-" + value["id"], "action": "import", "manifest": manifest}
                write_json(request_path, request, immutable=True)
            store.apply(request)
        finally:
            store.close()
    runtime.db.execute("BEGIN IMMEDIATE")
    current = runtime.get("sync_outbox", value["id"])
    value = {**value, **current, "projection": "applied", "projected_at": now()}
    runtime.put("sync_outbox", value)
    runtime.put("sync_cursors", {"id": "history", "sequence": value["sequence"], "updated_at": now()})
    runtime.db.commit()
