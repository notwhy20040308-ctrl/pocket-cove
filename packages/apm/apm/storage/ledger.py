"""A0 transactional SQLite ledger (SCHEMA=201 / APM2) and durable spool replay."""

import json
import os
from pathlib import Path
import sqlite3
import uuid

from ..domain.dag import is_dependency_satisfied
from ..domain.errors import InputError, canonical, contained, digest, fail, now, realpath, text
from ..domain.handoff import stage_obsolete
from ..domain.write_scopes import check_physical_conflict
from .files import cache_binding, write_json
from .ledger_actions import (
    apply_correlate, apply_create, apply_execution, apply_expand_write_scope,
    apply_lifecycle,
    apply_review,
    apply_set_dependencies,
    apply_start,
)
from .ledger_indexes import LATEST_ACTIVITY, ensure_indexes
from .observation_retention import maintain_retention
from .swarm_store import apply_set_verifier
from .sync_store import (
    acknowledge_delivery, boundary_handoff, check_boundary, enqueue, installed,
    record_release, register_session, registrations, resolve_registered,
)

SCHEMA = 201
APPLICATION_ID = 0x41504D32


def default_evidence_ancestors(ledger_root):
    return _evidence_ancestors(Path(ledger_root).resolve())


def _evidence_ancestors(resolved):
    roots = [os.path.normcase(str(path)) for path in (resolved, resolved.parent)]
    for parent in resolved.parents:
        if parent.name.casefold() == "a0" and parent.parent != parent:
            roots.append(os.path.normcase(str(parent.parent)))
            break
    env_roots = os.environ.get("APM_EVIDENCE_ROOTS", "")
    for item in env_roots.split(os.pathsep):
        if item.strip():
            roots.append(realpath(item.strip()))
    return list(dict.fromkeys(roots))


class Runtime:
    def __init__(self, root, initialize=False, timeout=5.0, *, allowed_evidence_roots=None):
        self.root = Path(root).resolve()
        self.allowed_evidence_roots = (
            [realpath(x) for x in allowed_evidence_roots]
            if allowed_evidence_roots is not None
            else _evidence_ancestors(self.root)
        )
        path = self.root / "a0.sqlite3"
        if initialize:
            self.root.mkdir(parents=True, exist_ok=True)
        elif not path.is_file():
            fail("store_missing", "Initialize the isolated A0 root first")
        self.db = sqlite3.connect(path, timeout=timeout)
        self.db.row_factory = sqlite3.Row
        self.db.execute(f"PRAGMA busy_timeout={max(1000, int(timeout * 1000))}")
        try:
            version = self.db.execute("PRAGMA user_version").fetchone()[0]
            app = self.db.execute("PRAGMA application_id").fetchone()[0]
            if initialize and version == 0 and not self.db.execute("SELECT 1 FROM sqlite_master WHERE type='table' LIMIT 1").fetchone():
                self.db.executescript(
                    f"""
                    PRAGMA journal_mode=WAL;
                    PRAGMA synchronous=FULL;
                    BEGIN IMMEDIATE;
                    CREATE TABLE changes(id TEXT PRIMARY KEY, payload TEXT NOT NULL);
                    CREATE TABLE runs(id TEXT PRIMARY KEY, payload TEXT NOT NULL);
                    CREATE TABLE bindings(provider TEXT, instance TEXT, session TEXT, workspace TEXT,
                        run_id TEXT NOT NULL REFERENCES runs(id),
                        PRIMARY KEY(provider,instance,session,workspace));
                    CREATE TABLE events(sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                        id TEXT UNIQUE NOT NULL, kind TEXT NOT NULL, payload TEXT NOT NULL, created_at TEXT NOT NULL);
                    CREATE TABLE receipts(id TEXT PRIMARY KEY, request_hash TEXT NOT NULL, result TEXT NOT NULL);
                    CREATE TABLE unresolved(id TEXT PRIMARY KEY, payload TEXT NOT NULL);
                    PRAGMA user_version={SCHEMA};
                    PRAGMA application_id={APPLICATION_ID};
                    COMMIT;
                """
                )
                version, app = SCHEMA, APPLICATION_ID
            if (version, app) != (SCHEMA, APPLICATION_ID):
                fail("schema_mismatch", f"Select an A0 root with schema {SCHEMA} / APM2")
            self.db.execute("PRAGMA foreign_keys=ON")
            ensure_indexes(self.db)
        except BaseException:
            self.db.close()
            raise

    def close(self):
        self.db.close()

    def registered_projects(self):
        rows = self.db.execute("SELECT payload FROM events WHERE kind='register_project' ORDER BY sequence")
        scopes = {}
        for row in rows:
            scope = json.loads(row[0])["result"]["project_scope"]
            scopes[(scope["project"].casefold(), scope["write_root"])] = scope
        return list(scopes.values())

    def work_relations(self):
        return [
            json.loads(row[0])["result"]["related_work"]
            for row in self.db.execute("SELECT payload FROM events WHERE kind='relate_work' ORDER BY sequence")
        ]

    def get(self, table, key):
        row = self.db.execute(f"SELECT payload FROM {table} WHERE id=?", (key,)).fetchone()
        if row is None:
            fail("not_found", f"{table}:{key}")
        return json.loads(row[0])

    def put(self, table, data):
        self.db.execute(
            f"INSERT INTO {table}(id,payload) VALUES(?,?) ON CONFLICT(id) DO UPDATE SET payload=excluded.payload",
            (data["id"], canonical(data)),
        )

    def active_changes(self, exclude_id=None):
        rows = self.db.execute(
            """
            SELECT c.payload FROM changes c JOIN runs r ON r.id = json_extract(c.payload, '$.active_run_id')
            WHERE (? IS NULL OR c.id <> ?) AND json_extract(c.payload, '$.state') = 'active'
              AND json_extract(r.payload, '$.state') = 'active'
              AND json_extract(c.payload, '$.generation') = json_extract(r.payload, '$.generation')
        """,
            (exclude_id, exclude_id),
        ).fetchall()
        return [json.loads(row[0]) for row in rows]

    def resolve(self, identity, run_id=None):
        if not isinstance(identity, dict):
            fail("invalid_input", "identity requires an object")
        provider = text(identity.get("provider"), "provider")
        instance = text(identity.get("instance"), "instance")
        workspace = realpath(identity.get("workspace"))
        session = identity.get("session")
        registered = resolve_registered(self, identity, run_id)
        if registered:
            return registered
        if run_id:
            run = self.get("runs", run_id)
            if (run["provider"], run["instance"], run["workspace"]) != (provider, instance, workspace):
                fail("binding_mismatch", "Use a run from this provider, executor instance and workspace")
            if session and run["session"] != session:
                fail("binding_mismatch", "Use the current session's run")
            return run
        if not session:
            fail("binding_ambiguous", "Supply session identity or an explicit --run with executor identity")
        row = self.db.execute(
            "SELECT run_id FROM bindings WHERE provider=? AND instance=? AND session=? AND workspace=?",
            (provider, instance, session, workspace),
        ).fetchone()
        if row is None:
            fail("binding_missing", "Start the change in this session before using its managed tools")
        return self.get("runs", row[0])

    def assert_active(self, run):
        change = self.get("changes", run["change_id"])
        if change["state"] == "paused":
            fail("paused", "Read the pause source; resume with an explicit authorized source")
        if run["generation"] != change["generation"]:
            fail("generation_stale", "Start a new run for the current change generation")
        if run["state"] != "active":
            fail("run_closed", "Start a new run to continue work")
        if change["state"] != "active" or change.get("active_run_id") != run["id"]:
            fail("claim_lost", "Read the current change stage and active work owner")
        if change["authorization"]["status"] != "approved":
            fail("scope_pending", "Confirm the change scope against its original human source")
        return change

    def project_changes(self, project=None):
        where = " WHERE casefold(json_extract(payload,'$.project'))=?" if project else ""
        if project:
            self.db.create_function("casefold", 1, str.casefold, deterministic=True)
        rows = self.db.execute(f"SELECT payload FROM changes{where} ORDER BY id", (project.casefold(),) if project else ())
        return [json.loads(row[0]) for row in rows]

    def snapshot(self, project=None):
        changes = self.project_changes(project)
        ids = (canonical([c["id"] for c in changes]),) if project else ()
        in_ids = " IN (SELECT value FROM json_each(?))"
        run_filter = " WHERE json_extract(payload,'$.change_id')" + in_ids if project else ""
        adopted = {x["change_id"] for x in registrations(self)}
        runs = [json.loads(x[0]) for x in self.db.execute(f"SELECT payload FROM runs{run_filter} ORDER BY id", ids)]
        runs_by_id = {run["id"]: run for run in runs}
        for change in changes:
            if change["id"] in adopted:
                change["sync_registered"] = True
            executor = runs_by_id.get(change.get("active_run_id"))
            if executor:
                change["current_executor"] = {k: executor.get(k) for k in ("session", "started_at", "last_observed_at", "state")}
        activity = self.db.execute(LATEST_ACTIVITY, (
            canonical([c["id"] for c in changes]),
            canonical([{"id": r["id"], "change_id": r.get("change_id")} for r in runs]),
        ))
        latest = {row["task_id"]: row for row in activity}
        for change in changes:
            row = latest.get(change["id"])
            if row:
                payload = json.loads(row["payload"])
                request, result = payload.get("request", {}), payload.get("result", {})
                observation = result.get("observation", {})
                fact = observation.get("tool_fact", {})
                change["last_action"] = {
                    "kind": row["kind"],
                    "at": row["created_at"],
                    "sequence": row["sequence"],
                    "summary": fact.get("summary") or request.get("summary") or (request.get("handoff") or {}).get("result") or request.get("next_action") or request.get("reason") or row["kind"],
                    "session": (request.get("identity") or {}).get("session"),
                    "execution_fact": observation.get("execution_fact", False),
                }
        by_id = {change["id"]: change for change in changes}
        if project and changes:
            # Reverse unblocks edges can originate in a different project.
            rows = self.db.execute("SELECT payload FROM changes WHERE json_extract(payload,'$.unblocks')" + in_ids +
                                   " AND id NOT" + in_ids + " ORDER BY id", ids + ids)
            for (raw,) in rows:
                prerequisite = json.loads(raw)
                by_id[prerequisite["id"]] = prerequisite
        for change in sorted(by_id.values(), key=lambda c: c["id"]):
            downstream = by_id.get(change.get("unblocks"))
            if downstream is not None and not any(x["id"] == change["id"] for x in downstream.get("prerequisites", [])):
                downstream.setdefault("prerequisites", []).append({k: change[k] for k in ("id", "title", "state")})
            for dep_id in change.get("depends_on") or []:
                dep = by_id.get(dep_id)
                if dep is not None and not any(x["id"] == dep_id for x in change.get("prerequisites", [])):
                    change.setdefault("prerequisites", []).append({k: dep[k] for k in ("id", "title", "state")})
        pending = set()
        for change in changes:
            blocked = [p["id"] for p in change.get("prerequisites", []) if p["id"] in by_id and not is_dependency_satisfied(by_id[p["id"]])]
            if blocked:
                pending.add(change["id"])
            if blocked and change["state"] == "ready":
                change["blocked_by"] = blocked
        if installed(self.db) and any(change.get("prerequisites") for change in changes):
            for (payload,) in self.db.execute(
                """SELECT payload FROM sync_outbox
                WHERE json_extract(payload,'$.kind')='unblocked'
                AND json_extract(payload,'$.status') IN ('pending','queued','dispatching','delivery_uncertain','local_recorded')"""
            ):
                item = json.loads(payload)
                change = by_id.get(item["change_id"])
                if change and not stage_obsolete(item, change, change["id"] in pending):
                    change["dependency_ready"] = True
        where = "WHERE json_extract(payload,'$.status')='needs_correlation'"
        if project:
            where += " AND json_extract(payload,'$.request.change_id')" + in_ids
        return {
            "schema": SCHEMA,
            "changes": changes,
            "runs": runs,
            "observations_needing_correlation": [json.loads(row[0]) for row in self.db.execute(f"SELECT payload FROM unresolved {where} ORDER BY id", ids)],
            "event_count": self.db.execute("SELECT count(*) FROM events").fetchone()[0],
        }

    def event_page(self, after=0, limit=50, change_id=None, latest=False):
        if after < 0 or not 1 <= limit <= 200:
            fail("invalid_input", "Use after>=0 and limit=1..200")
        where, params = "e.sequence>?", [after]
        if change_id is not None:
            self.get("changes", change_id)
            where += """ AND e.kind<>'session_observation' AND COALESCE(json_extract(e.payload,'$.result.scope'),'task')<>'session' AND (
                json_extract(e.payload,'$.request.change_id')=? OR json_extract(e.payload,'$.request.change.id')=?
                OR json_extract(e.payload,'$.result.change.id')=? OR json_extract(e.payload,'$.result.run.change_id')=?
                OR EXISTS(SELECT 1 FROM runs r WHERE r.id=COALESCE(json_extract(e.payload,'$.result.run_id'),
                    json_extract(e.payload,'$.request.run_id')) AND json_extract(r.payload,'$.change_id')=?))"""
            params.extend([change_id] * 5)
        order = "DESC" if latest else "ASC"
        rows = self.db.execute(f"SELECT e.* FROM events e WHERE {where} ORDER BY e.sequence {order} LIMIT ?", (*params, limit)).fetchall()
        if latest:
            rows.reverse()
        return {"events": [{**dict(row), "payload": json.loads(row["payload"])} for row in rows], "next_cursor": rows[-1]["sequence"] if rows else after}

    def refresh_binding(self, result):
        registration = result.get("registration")
        if registration:
            current = [entry for entry in registrations(self, registration["identity"]) if entry["enabled"]]
            try:
                if current:
                    write_json(self.root / "sync/session-index" / (digest(registration["identity"]) + ".json"), current[-1])
            except OSError as error:
                result["delivery"] = {"session_cache": "pending", "error": str(error), "retry_operation_id": result["operation_id"]}
        run = result.get("run")
        if run:
            identity = {key: run[key] for key in ("provider", "instance", "session", "workspace")}
            try:
                cache_binding(self.root, self.resolve(identity))
            except OSError as error:
                result["delivery"] = {"binding_cache": "pending", "error": str(error), "retry_operation_id": result["operation_id"]}

    def _claim(self, data, request, stamp):
        identity = request.get("identity")
        if not isinstance(identity, dict):
            fail("invalid_input", "identity requires an object")
        provider = text(identity.get("provider"), "provider")
        instance = text(identity.get("instance"), "instance")
        session = text(identity.get("session"), "session")
        workspace = realpath(identity.get("workspace"))
        if not contained(workspace, data["write_root"]):
            fail("workspace_mismatch", "Start inside the change's adopted workspace")
        check_physical_conflict(data, self.active_changes(exclude_id=data["id"]))
        existing = self.db.execute(
            "SELECT run_id FROM bindings WHERE provider=? AND instance=? AND session=? AND workspace=?",
            (provider, instance, session, workspace),
        ).fetchone()
        result = None
        if existing:
            run = self.get("runs", existing[0])
            if run["state"] == "active" and run["change_id"] != data["id"]:
                original = self.get("changes", run["change_id"])
                if original["state"] == "active" and original.get("active_run_id") == run["id"] and original["generation"] == run["generation"]:
                    fail("binding_in_use", "Submit or pause the current work before switching changes")
            if run["state"] == "active" and run["change_id"] == data["id"] and run["generation"] == data["generation"] and data["state"] == "active" and data.get("active_run_id") == run["id"]:
                result = {"run": run, "resumed": True}
        if result is None:
            if data.get("active_run_id"):
                fail("claim_conflict", "This A0 work has an active run; use a separate change for independent work")
            run = {"id": "run-" + uuid.uuid4().hex, "change_id": data["id"], "generation": data["generation"], "provider": provider, "instance": instance, "session": session, "workspace": workspace, "state": "active", "started_at": stamp, "last_observed_at": None}
            self.put("runs", run)
            self.db.execute("INSERT INTO bindings VALUES(?,?,?,?,?) ON CONFLICT(provider,instance,session,workspace) DO UPDATE SET run_id=excluded.run_id", (provider, instance, session, workspace, run["id"]))
            data.update(state="active", active_run_id=run["id"], revision=data["revision"] + 1)
            self.put("changes", data)
            result = {"run": run, "resumed": False}
        return result

    def apply(self, request, *, release_verifier=None, clock=now):
        if not isinstance(request, dict):
            fail("invalid_input", "request requires an object")
        operation = text(request.get("operation_id"), "operation_id")
        request_hash = digest(request)
        self.db.execute("BEGIN IMMEDIATE")
        try:
            previous = self.db.execute("SELECT request_hash,result FROM receipts WHERE id=?", (operation,)).fetchone()
            if previous:
                if previous[0] != request_hash:
                    fail("idempotency_conflict", "Reuse an operation ID with its original request")
                self.db.rollback()
                result = json.loads(previous[1])
                self.refresh_binding(result)
                return result
            action = request.get("action")
            if action in {"create", "assign", "record_acceptance", "complete", "rework"} and "initiator_session" in request:
                text(request["initiator_session"], "initiator_session")
            stamp = clock()
            result = self._dispatch(action, request, stamp, release_verifier=release_verifier, clock=clock)
            result.update(ok=True, operation_id=operation)
            event = self.db.execute("INSERT INTO events(id,kind,payload,created_at) VALUES(?,?,?,?)", (operation, action, canonical({"request": request, "result": result}), stamp))
            enqueue(self, event.lastrowid, request, result)
            self.db.execute("INSERT INTO receipts VALUES(?,?,?)", (operation, request_hash, canonical(result)))
            if action in {"observe", "session_observation"}:
                maintain_retention(self.db, event.lastrowid)
            self.db.commit()
            self.refresh_binding(result)
            return result
        except BaseException:
            self.db.rollback()
            raise

    def _dispatch(self, action, request, stamp, *, release_verifier=None, clock=now):
        if action in {"register_session", "handoff", "inbox_ack", "record_release", "check_boundary"}:
            if action == "record_release":
                return record_release(self, request, release_verifier=release_verifier)
            if action == "register_session":
                return register_session(self, request, clock=clock)
            return {"handoff": boundary_handoff, "inbox_ack": acknowledge_delivery, "check_boundary": check_boundary}[action](self, request)
        if action == "expand_write_scope":
            return apply_expand_write_scope(self, request)
        if action == "relate_work":
            first = self.get("changes", text(request.get("change_id"), "change_id"))
            related = request.get("related_tasks")
            if not isinstance(related, list) or not related or any(not isinstance(value, str) for value in related):
                fail("invalid_input", "Select related task IDs")
            ids = list(dict.fromkeys([first["id"], *related]))
            if len(ids) < 2 or any(self.get("changes", key)["project"].casefold() != first["project"].casefold() for key in ids):
                fail("project_scope", "Relate distinct tasks in the same project")
            return {"related_work": {"task_ids": ids, "project": first["project"], "source_ref": text(request.get("source_ref"), "source_ref")}}
        if action == "adopt_evidence_root":
            data = self.get("changes", request["change_id"])
            if request.get("expected_revision") != data["revision"]:
                fail("revision_conflict", f"Current revision is {data['revision']}")
            if data["state"] not in {"ready", "active", "waiting", "failed"} or data["authorization"]["status"] != "approved":
                fail("state_conflict", "Register evidence for an open approved task")
            source, approval = text(request.get("source_ref"), "source_ref"), text(request.get("approval_ref"), "approval_ref")
            adopted = realpath(request.get("evidence_root"))
            if not Path(adopted).is_dir():
                fail("evidence_scope", "Select the existing approved evidence directory")
            previous = data.get("evidence_root")
            data.update(evidence_root=adopted, evidence_root_source=source, evidence_root_approval=approval, revision=data["revision"] + 1)
            self.put("changes", data)
            return {"change": data, "previous_evidence_root": previous}
        if action == "register_project":
            project, write_root, evidence_root = text(request.get("project"), "project"), realpath(request.get("write_root")), realpath(request.get("evidence_root"))
            if not Path(write_root).is_dir() or not Path(evidence_root).is_dir() or not contained(evidence_root, write_root):
                fail("project_scope", "Use an existing project directory and its evidence directory")
            return {"project_scope": {"project": project, "write_root": write_root, "evidence_root": evidence_root, "source_ref": text(request.get("source_ref"), "source_ref"), "approval_ref": text(request.get("approval_ref"), "approval_ref")}}
        if action == "create":
            return apply_create(self, request)
        if action == "set_dependencies":
            return apply_set_dependencies(self, request)
        if action == "set_verifier":
            return apply_set_verifier(self, request)
        if action == "start":
            return apply_start(self, request, stamp)
        if action in {"pause", "resume", "authorize_resume", "rework"}:
            return apply_lifecycle(self, action, request, stamp)
        if action in {"progress", "wait", "report_failure", "submit", "observe"}:
            return apply_execution(self, action, request, stamp)
        if action in {"assign", "map_criteria", "record_acceptance", "complete"}:
            return apply_review(self, action, request, stamp)
        if action == "session_observation":
            return {"observation": request["observation"], "scope": "session"}
        if action == "unresolved_observation":
            unresolved = {"id": request["operation_id"], "status": "needs_correlation", "request": request, "next_action": "Use correlate_observation with observation_id, explicit run_id and source_ref"}
            self.put("unresolved", unresolved)
            return {"observation": unresolved}
        if action == "correlate_observation":
            return apply_correlate(self, request)
        fail("invalid_action", "Use create/start/progress/pause/authorize_resume/resume/rework/submit/observe/unresolved_observation/correlate_observation")


def replay(root, limit=None, predicate=None):
    results = []
    runtime = Runtime(root)
    try:
        paths = sorted((Path(root) / "spool").glob("*.json"))
        selected = []
        for path in paths:
            if predicate is None or predicate(json.loads(path.read_text(encoding="utf-8"))):
                selected.append(path)
                if limit is not None and len(selected) >= limit:
                    break
        for path in selected:
            request = json.loads(path.read_text(encoding="utf-8"))
            try:
                result = runtime.apply(request)
            except (InputError, sqlite3.Error, OSError) as error:
                results.append({"file": str(path), "status": "pending", "error": str(error)})
                continue
            archive = Path(root) / "spool-applied"
            archive.mkdir(exist_ok=True)
            receipt = archive / path.name
            if receipt.exists() and receipt.read_bytes() != path.read_bytes():
                fail("idempotency_conflict", "Archived spool receipt differs")
            os.replace(path, receipt)
            observation = result.get("observation", {})
            if request["action"] == "unresolved_observation":
                observation = runtime.get("unresolved", request["operation_id"])
            results.append({"file": str(receipt), "status": observation.get("status", "applied"), "operation_id": result["operation_id"]})
    finally:
        runtime.close()
    return {"results": results}
