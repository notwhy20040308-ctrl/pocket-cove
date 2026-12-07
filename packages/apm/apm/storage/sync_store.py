"""SQLite persistence for session registrations, handoff boundaries, and release receipts."""

import json
import sqlite3

from ..domain.errors import InputError, contained, digest, fail, file_digest, normalized_identity, now, realpath, text
from ..domain.handoff import validate_handoff
from ..domain.views.presentation import resolve_reference, stage_view
from .ledger_indexes import ensure_indexes
from .files import read_json
from .outbox_store import (
    allocate_delivery_reference,
    enqueue,
    has_pending_prerequisites,
    inbox_items,
    notify_ready_dependency,
    register_work_receipt,
    save_delivery,
    stage_record,
)


def installed(db):
    return db.execute("SELECT 1 FROM sqlite_master WHERE name='sync_meta'").fetchone() is not None


def install(runtime):
    if installed(runtime.db):
        return
    folder = runtime.root / "sync/backups"
    folder.mkdir(parents=True, exist_ok=True)
    backup = sqlite3.connect(folder / (digest(now()) + ".sqlite3"))
    runtime.db.backup(backup)
    backup.close()
    runtime.db.executescript(
        """BEGIN IMMEDIATE;
        CREATE TABLE sync_meta(version INTEGER NOT NULL);
        INSERT INTO sync_meta VALUES(1);
        CREATE TABLE sync_sessions(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
        CREATE TABLE sync_outbox(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
        CREATE TABLE sync_cursors(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
        COMMIT;"""
    )
    ensure_indexes(runtime.db)


def registrations(runtime, identity=None):
    if not installed(runtime.db):
        return []
    rows = [json.loads(x[0]) for x in runtime.db.execute("SELECT payload FROM sync_sessions ORDER BY rowid")]
    return [x for x in rows if identity is None or x["identity"] == normalized_identity(identity)]


def resolve_registered(runtime, identity, run_id=None):
    rows = registrations(runtime, identity)
    if run_id:
        rows = [x for x in rows if x["run_id"] == run_id]
    else:
        rows = [x for x in rows if x.get("enabled")]
    return runtime.get("runs", rows[-1]["run_id"]) if rows else None


def adopted_project_scope(runtime, change):
    return any(
        scope["project"].casefold() == change["project"].casefold() and scope["write_root"] == change["write_root"]
        for scope in runtime.registered_projects()
    )


def has_history_project(runtime, project_name):
    if runtime.db.execute("SELECT 1 FROM sqlite_master WHERE name='history_projects'").fetchone() is None:
        return False
    target = project_name.casefold()
    return any(
        json.loads(row[0])["id"].casefold() == target
        for row in runtime.db.execute("SELECT payload FROM history_projects")
    )


def sync_policy(runtime):
    return read_json(runtime.root / "sync/policy.json") or {}


def project_in_sync_scope(runtime, change):
    policy = sync_policy(runtime)
    restricted = policy.get("allowed_sync_projects")
    if isinstance(restricted, list) and restricted:
        return change["project"].casefold() in {str(p).casefold() for p in restricted if p}
    if adopted_project_scope(runtime, change) or has_history_project(runtime, change["project"]):
        return True
    if change.get("authorization", {}).get("status") == "approved" and change.get("write_root"):
        return True
    projects = {str(p).casefold() for p in policy.get("projects", []) if p}
    if policy.get("project"):
        projects.add(str(policy["project"]).casefold())
    return change["project"].casefold() in projects


def bind_claimed_project(runtime, run, change):
    if run["provider"] != "apm-managed" or run["instance"] != "gui-cli-1" or change["owner"] != run["session"]:
        return {}
    previous = [
        entry
        for entry in registrations(runtime)
        if entry["enabled"]
        and entry["capture_scope"] == "task"
        and entry["identity"].get("provider") not in {"", None, "apm-managed"}
        and entry["identity"]["session"] == run["session"]
    ]
    if len(previous) != 1:
        return {}
    old = runtime.get("runs", previous[0]["run_id"])
    old_change = runtime.get("changes", old["change_id"])
    if old_change["project"].casefold() == change["project"].casefold():
        return {}
    if old["state"] != "submitted" or old_change["state"] not in {"waiting", "done"}:
        return {}
    if not adopted_project_scope(runtime, change):
        return {}
    return register_session(
        runtime,
        {"run_id": run["id"], "identity": previous[0]["identity"], "role": "owner", "source_ref": change["source_ref"]},
    )


def register_session(runtime, request, *, allowed_providers=None, clock=now):
    if not installed(runtime.db):
        fail("sync_not_installed", "Install the opted-in synchronization extension")
    run = runtime.get("runs", request["run_id"])
    change = runtime.get("changes", run["change_id"])
    adopted = adopted_project_scope(runtime, change)
    in_history = has_history_project(runtime, change["project"])
    if not adopted and not project_in_sync_scope(runtime, change):
        fail("sync_project_scope", f"Register {change['project']} at {change['write_root']} in APM")
    if change["state"] == "waiting" and run["state"] == "submitted":
        if run["generation"] != change["generation"] or change["authorization"]["status"] != "approved":
            fail("generation_stale", "Register the current adopted waiting candidate")
    else:
        runtime.assert_active(run)
    identity = normalized_identity(request["identity"])
    for field in ("provider", "instance", "session"):
        text(identity.get(field), field)
    policy = sync_policy(runtime)
    providers = allowed_providers if allowed_providers is not None else policy.get("allowed_providers")
    if identity["provider"] == "apm-managed" or (providers and identity["provider"] not in providers):
        fail("sync_identity", "Register an actual executor identity from an enabled platform")
    role = request.get("role")
    if role not in {"owner", "delegate", "worker", "reviewer"}:
        fail("sync_role", "Select owner, delegate, worker, or reviewer")
    if role == "owner" and identity["session"] != run["session"]:
        fail("sync_identity", "Owner registration uses the existing owner session")
    capture_scope = request.get("capture_scope", "task")
    if capture_scope not in {"task", "session"}:
        fail("sync_capture_scope", "Select explicit task assignment or session-level observation")
    source = text(request.get("source_ref"), "source_ref")
    write_root = realpath(request.get("executor_write_root") or change["write_root"])
    if write_root != change["write_root"]:
        policy_roots = [realpath(x) for x in policy.get("write_roots", [])]
        swarm_worktree = (change.get("swarm") or {}).get("worktree_path")
        if swarm_worktree and write_root == realpath(swarm_worktree):
            pass
        elif not in_history and not policy_roots:
            fail("sync_write_root", f"Use the adopted task directory {change['write_root']}")
        elif write_root not in policy_roots:
            fail("sync_write_root", "Adopt the exact delegated worktree in the synchronization policy")
    entities = request.get("entity_ids", [])
    if not isinstance(entities, list) or any(not isinstance(x, str) for x in entities):
        fail("sync_entities", "Select explicit historical capability IDs")
    if entities and not in_history:
        fail("sync_entities", "History capabilities belong to projects with imported history records")
    for entity_id in entities:
        row = runtime.db.execute("SELECT payload FROM history_entities WHERE id=?", (entity_id,)).fetchone()
        if not row or json.loads(row[0])["project_id"].casefold() != change["project"].casefold():
            fail("sync_entities", "Select an existing capability belonging to this project")
    registered_at = clock()
    registration_id = digest({"identity": identity, "run_id": run["id"]})
    existing = runtime.db.execute("SELECT payload FROM sync_sessions WHERE id=?", (registration_id,)).fetchone()
    original_start = json.loads(existing[0])["registered_at"] if existing else registered_at
    for prior in registrations(runtime, identity):
        if prior["enabled"] and prior["run_id"] != run["id"]:
            old = runtime.get("runs", prior["run_id"])
            try:
                runtime.assert_active(old)
            except InputError:
                pass
            else:
                fail("binding_in_use", "Close the existing executor assignment before switching")
            prior["enabled"] = False
            prior["disabled_at"] = registered_at
            runtime.put("sync_sessions", prior)
    value = {
        "id": registration_id,
        "identity": identity,
        "run_id": run["id"],
        "change_id": run["change_id"],
        "generation": run["generation"],
        "role": role,
        "source_ref": source,
        "write_root": write_root,
        "entity_ids": entities,
        "enabled": True,
        "registered_at": original_start,
        "updated_at": registered_at,
        "capture_scope": capture_scope,
        "boundary_required": bool(request.get("boundary_required", False)),
    }
    runtime.put("sync_sessions", value)
    return {"registration": value}


def artifact_roots(runtime, run, identity):
    change = runtime.get("changes", run["change_id"])
    roots = [change["write_root"]]
    if change.get("evidence_root"):
        roots.append(change["evidence_root"])
    related = [x for x in registrations(runtime) if x["run_id"] == run["id"]]
    roots += [x["write_root"] for x in related]
    policy = sync_policy(runtime)
    if policy and related:
        roots += policy.get("receipt_roots", [])
    return [realpath(x) for x in roots]


def boundary_handoff(runtime, request):
    run = runtime.resolve(request["identity"], request.get("run_id"))
    change = runtime.assert_active(run)
    if change["revision"] != request.get("expected_revision"):
        fail("revision_conflict", "Read the latest task revision")
    handoff = validate_handoff(request.get("handoff"))
    roots = artifact_roots(runtime, run, request["identity"])
    if any(not any(contained(x["path"], root) for root in roots) for x in handoff["artifacts"]):
        fail("artifact_scope", "Select handoff artifacts inside the adopted work or evidence roots")
    handoff = {**handoff, "executor_identity": normalized_identity(request["identity"]), "recorded_at": now()}
    change.update(
        handoff=handoff,
        next_action=handoff["next_action"],
        receiver=handoff["receiver"],
        last_progress_summary=handoff["result"],
        last_progress_at=now(),
        revision=change["revision"] + 1,
    )
    runtime.put("changes", change)
    return {"change": change, "run_id": run["id"], "handoff": handoff}


def check_boundary(runtime, request):
    rows = registrations(runtime, request["identity"])
    if not rows:
        fail("binding_missing", "Read the registered executor assignment")
    assignment = rows[-1]
    run = runtime.get("runs", assignment["run_id"])
    change = runtime.get("changes", run["change_id"])
    handoff = change.get("handoff", {})
    pending = bool(
        assignment.get("boundary_required")
        and run["state"] == "active"
        and change["state"] == "active"
        and run["generation"] == change["generation"]
        and (handoff.get("executor_identity") != assignment["identity"] or handoff.get("recorded_at", "") < assignment["registered_at"])
    )
    return {
        "change": change,
        "run_id": run["id"],
        "boundary_pending": pending,
        "executor_identity": assignment["identity"],
        "source_ref": assignment["source_ref"],
    }


def acknowledge_delivery(runtime, request):
    rows = [json.loads(row[0]) for row in runtime.db.execute("SELECT payload FROM sync_outbox")]
    value = resolve_reference(request["delivery_id"], rows, "E")
    if value.get("recipient") != request.get("recipient"):
        fail("delivery_recipient", "Acknowledge the named recipient inbox")
    if value["status"] == "acknowledged":
        return {"delivery": value, "readable": stage_view(value, runtime.get("changes", value["change_id"]))}
    value.update(status="acknowledged", acknowledged_at=now(), receipt_ref=text(request.get("receipt_ref"), "receipt_ref"))
    runtime.put("sync_outbox", value)
    return {"delivery": value, "readable": stage_view(value, runtime.get("changes", value["change_id"]))}


def record_release(runtime, request, *, release_verifier=None):
    run = runtime.resolve(request["identity"], request.get("run_id"))
    change = runtime.get("changes", run["change_id"])
    regs = [r for r in registrations(runtime, request["identity"]) if r["run_id"] == run["id"]]
    if not regs or regs[-1]["role"] != "owner":
        fail("release_owner", "The registered project owner records the adopted release")
    if change["state"] == "paused" or run["generation"] != change["generation"]:
        fail("paused", "Read the current pause and generation before release projection")
    policy = sync_policy(runtime)
    paths = {}
    source_only = "adoption" in request
    for key in (["adoption"] if source_only else ["deployment", "outcome"]):
        item = request.get(key, {})
        path = realpath(item.get("path"))
        roots = artifact_roots(runtime, run, request["identity"]) if source_only else policy.get("receipt_roots", [])
        if not any(contained(path, realpath(root)) for root in roots):
            fail("release_scope", "Select a receipt inside the adopted release evidence roots")
        if file_digest(path) != item.get("sha256"):
            fail("release_changed", key + " SHA differs")
        paths[key] = path
    if release_verifier is None:
        fail("release_verifier_missing", "Configure a release verifier to validate release receipts")
    release = release_verifier(
        policy["release_repo"],
        paths["adoption"] if source_only else paths["deployment"],
        None if source_only else paths["outcome"],
        expected_app=policy.get("expected_app"),
    )
    text(request.get("source_ref"), "source_ref")
    release.update(
        **({"adoption": request["adoption"]} if source_only else {"deployment": request["deployment"], "outcome": request["outcome"]}),
        source_ref=request["source_ref"],
    )
    return {"run_id": run["id"], "release": release, "change": change}


__all__ = [
    "acknowledge_delivery", "adopted_project_scope", "allocate_delivery_reference", "artifact_roots",
    "bind_claimed_project", "boundary_handoff", "check_boundary", "enqueue", "has_history_project",
    "has_pending_prerequisites", "inbox_items", "install", "installed", "notify_ready_dependency",
    "project_in_sync_scope", "record_release", "register_session", "register_work_receipt",
    "registrations", "resolve_registered", "save_delivery", "stage_record", "sync_policy",
]
