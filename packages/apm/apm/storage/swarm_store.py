"""SQLite persistence for swarm leases, watchdog state, missions, observed subagents, and alerts."""

import json
import sqlite3

from ..domain.errors import canonical, digest, fail, now
from ..domain.task_rules import validate_verifier
from .ledger_indexes import ensure_indexes

SWARM_SCHEMA = 3
ACTIVE_LEASE_STATUSES = ("provisioning", "active", "landing", "uncertain", "stop_pending")
TERMINAL_LEASE_STATUSES = ("landed", "completed", "aborted")

_MISSIONS_DDL = """
CREATE TABLE IF NOT EXISTS swarm_missions(
    mission_id TEXT PRIMARY KEY,
    status TEXT NOT NULL,
    settled_at TEXT,
    payload TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS swarm_observed_subagents(
    session_key TEXT PRIMARY KEY,
    root_session_key TEXT,
    parent_session_key TEXT,
    platform TEXT NOT NULL,
    cwd TEXT,
    title TEXT,
    status TEXT,
    wait_reason TEXT,
    pending_approval_json TEXT,
    background_active INTEGER NOT NULL DEFAULT 0,
    pending_queue_count INTEGER NOT NULL DEFAULT 0,
    pending_delivery_uncertain INTEGER NOT NULL DEFAULT 0,
    headline TEXT,
    preview TEXT,
    tokens_used INTEGER,
    calls_total INTEGER,
    model TEXT,
    archived INTEGER NOT NULL DEFAULT 0,
    spawn_edge_status TEXT,
    created_at TEXT,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS swarm_obs_parent ON swarm_observed_subagents(parent_session_key);
CREATE INDEX IF NOT EXISTS swarm_obs_root ON swarm_observed_subagents(root_session_key);
"""


def swarm_installed(db):
    return db.execute("SELECT 1 FROM sqlite_master WHERE name='swarm_meta'").fetchone() is not None


def _migrate_swarm(runtime):
    row = runtime.db.execute("SELECT version FROM swarm_meta LIMIT 1").fetchone()
    ver = int(row[0]) if row is not None else 1
    if ver >= SWARM_SCHEMA:
        return
    stamp = now()
    runtime.db.execute("BEGIN IMMEDIATE")
    try:
        if ver < 2:
            active_rows = runtime.db.execute("SELECT * FROM swarm_leases WHERE status='active'").fetchall()
            for raw in active_rows:
                lease = _deserialize_lease(raw)
                ch_row = runtime.db.execute("SELECT payload FROM changes WHERE id=?", (lease["change_id"],)).fetchone()
                if ch_row is None:
                    continue
                ch = json.loads(ch_row[0])
                st = ch.get("state")
                if st == "done":
                    if lease["role"] == "reviewer":
                        lease.update(status="completed", completed_at=ch.get("completed_at") or stamp, updated_at=stamp)
                        put_lease(runtime.db, lease)
                    elif (ch.get("swarm") or {}).get("landed_commit"):
                        lease.update(status="landed", landed_commit=ch["swarm"]["landed_commit"], updated_at=stamp)
                        put_lease(runtime.db, lease)
                elif st in {"cancelled", "paused"}:
                    lease.update(status="aborted", abort_mode=st, updated_at=stamp)
                    put_lease(runtime.db, lease)
        if ver < 3:
            for stmt in _MISSIONS_DDL.strip().split(";"):
                if stmt.strip():
                    runtime.db.execute(stmt)
        runtime.db.execute("UPDATE swarm_meta SET version=?", (SWARM_SCHEMA,))
        runtime.db.commit()
    except BaseException:
        runtime.db.rollback()
        raise


def install_swarm(runtime):
    if swarm_installed(runtime.db):
        _migrate_swarm(runtime)
        ensure_indexes(runtime.db)
        return
    folder = runtime.root / "swarm/backups"
    folder.mkdir(parents=True, exist_ok=True)
    backup = sqlite3.connect(folder / (digest(now()) + ".sqlite3"))
    runtime.db.backup(backup)
    backup.close()
    runtime.db.executescript(
        f"""BEGIN IMMEDIATE;
        CREATE TABLE swarm_meta(version INTEGER NOT NULL);
        INSERT INTO swarm_meta VALUES({SWARM_SCHEMA});
        CREATE TABLE swarm_leases(
            id TEXT PRIMARY KEY,
            change_id TEXT NOT NULL,
            parent_id TEXT,
            project TEXT NOT NULL,
            base_repo TEXT NOT NULL,
            role TEXT NOT NULL,
            status TEXT NOT NULL,
            session_key TEXT,
            worktree_path TEXT,
            branch TEXT,
            payload TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );
        CREATE INDEX swarm_leases_active_repo ON swarm_leases(base_repo, status);
        CREATE INDEX swarm_leases_parent ON swarm_leases(parent_id, status);
        CREATE INDEX swarm_leases_change ON swarm_leases(change_id, status);
        CREATE TABLE swarm_watchdog(
            change_id TEXT PRIMARY KEY,
            session_key TEXT NOT NULL,
            state TEXT NOT NULL,
            telemetry_etag TEXT,
            payload TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );
        CREATE TABLE swarm_alerts(
            sequence INTEGER PRIMARY KEY AUTOINCREMENT,
            alert_id TEXT UNIQUE NOT NULL,
            kind TEXT NOT NULL,
            change_id TEXT NOT NULL,
            session_key TEXT,
            severity TEXT NOT NULL,
            payload TEXT NOT NULL,
            created_at TEXT NOT NULL
        );
        {_MISSIONS_DDL}
        COMMIT;"""
    )
    ensure_indexes(runtime.db)


def _table_exists(db, name):
    return db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (name,)).fetchone() is not None


def _deserialize_lease(row):
    if row is None:
        return None
    extra = json.loads(row["payload"]) if row["payload"] else {}
    return {
        **extra,
        "id": row["id"],
        "change_id": row["change_id"],
        "parent_id": row["parent_id"],
        "project": row["project"],
        "base_repo": row["base_repo"],
        "role": row["role"],
        "status": row["status"],
        "session_key": row["session_key"],
        "worktree_path": row["worktree_path"],
        "branch": row["branch"],
        "updated_at": row["updated_at"],
    }


def put_lease(db, lease):
    stamp = lease.get("updated_at") or now()
    fixed = {"id", "change_id", "parent_id", "project", "base_repo", "role", "status", "session_key", "worktree_path", "branch", "updated_at"}
    extra = {k: v for k, v in lease.items() if k not in fixed}
    db.execute(
        """INSERT INTO swarm_leases(id,change_id,parent_id,project,base_repo,role,status,session_key,worktree_path,branch,payload,updated_at)
        VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
        ON CONFLICT(id) DO UPDATE SET
          status=excluded.status, session_key=excluded.session_key,
          worktree_path=excluded.worktree_path, branch=excluded.branch,
          payload=excluded.payload, updated_at=excluded.updated_at""",
        (
            lease["id"], lease["change_id"], lease.get("parent_id"), lease["project"],
            lease["base_repo"], lease["role"], lease["status"], lease.get("session_key"),
            lease.get("worktree_path"), lease.get("branch"), canonical(extra), stamp,
        ),
    )


def get_lease(db, lease_id):
    if not swarm_installed(db):
        return None
    return _deserialize_lease(db.execute("SELECT * FROM swarm_leases WHERE id=?", (lease_id,)).fetchone())


def lease_for_change(db, change_id, *, statuses=ACTIVE_LEASE_STATUSES):
    if not swarm_installed(db):
        return None
    placeholders = ",".join("?" for _ in statuses)
    row = db.execute(
        f"SELECT * FROM swarm_leases WHERE change_id=? AND status IN ({placeholders}) ORDER BY updated_at DESC LIMIT 1",
        (change_id, *statuses),
    ).fetchone()
    return _deserialize_lease(row)


def list_leases(db, *, base_repo=None, parent_id=None, statuses=None):
    if not swarm_installed(db):
        return []
    clauses, params = [], []
    if base_repo is not None:
        clauses.append("base_repo=?")
        params.append(base_repo)
    if parent_id is not None:
        clauses.append("parent_id=?")
        params.append(parent_id)
    if statuses:
        clauses.append("status IN (" + ",".join("?" for _ in statuses) + ")")
        params.extend(statuses)
    where = (" WHERE " + " AND ".join(clauses)) if clauses else ""
    rows = db.execute("SELECT * FROM swarm_leases" + where + " ORDER BY updated_at DESC", params).fetchall()
    return [_deserialize_lease(row) for row in rows]


def get_mission_record(db, mission_id):
    if not _table_exists(db, "swarm_missions"):
        return None
    row = db.execute("SELECT * FROM swarm_missions WHERE mission_id=?", (mission_id,)).fetchone()
    if row is None:
        return None
    return {**(json.loads(row["payload"]) if row["payload"] else {}), "mission_id": row["mission_id"], "status": row["status"], "settled_at": row["settled_at"], "updated_at": row["updated_at"]}


def put_mission_record(db, record):
    stamp = record.get("updated_at") or now()
    fixed = {"mission_id", "status", "settled_at", "updated_at"}
    extra = {k: v for k, v in record.items() if k not in fixed}
    db.execute(
        """INSERT INTO swarm_missions(mission_id,status,settled_at,payload,updated_at)
        VALUES(?,?,?,?,?)
        ON CONFLICT(mission_id) DO UPDATE SET
          status=excluded.status, settled_at=excluded.settled_at,
          payload=excluded.payload, updated_at=excluded.updated_at""",
        (record["mission_id"], record["status"], record.get("settled_at"), canonical(extra), stamp),
    )


def list_mission_records(db):
    if not _table_exists(db, "swarm_missions"):
        return []
    return [
        {**(json.loads(r["payload"]) if r["payload"] else {}), "mission_id": r["mission_id"], "status": r["status"], "settled_at": r["settled_at"], "updated_at": r["updated_at"]}
        for r in db.execute("SELECT * FROM swarm_missions ORDER BY updated_at DESC").fetchall()
    ]


def put_observed_subagent(db, record):
    stamp = record.get("updated_at") or now()
    pa = record.get("pending_approval")
    db.execute(
        """INSERT INTO swarm_observed_subagents(
            session_key,root_session_key,parent_session_key,platform,cwd,title,status,wait_reason,
            pending_approval_json,background_active,pending_queue_count,pending_delivery_uncertain,
            headline,preview,tokens_used,calls_total,model,archived,spawn_edge_status,created_at,updated_at
        ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        ON CONFLICT(session_key) DO UPDATE SET
            root_session_key=excluded.root_session_key, parent_session_key=excluded.parent_session_key,
            platform=excluded.platform, cwd=excluded.cwd, title=excluded.title, status=excluded.status,
            wait_reason=excluded.wait_reason, pending_approval_json=excluded.pending_approval_json,
            background_active=excluded.background_active, pending_queue_count=excluded.pending_queue_count,
            pending_delivery_uncertain=excluded.pending_delivery_uncertain, headline=excluded.headline,
            preview=excluded.preview, tokens_used=COALESCE(excluded.tokens_used, swarm_observed_subagents.tokens_used),
            calls_total=COALESCE(excluded.calls_total, swarm_observed_subagents.calls_total),
            model=COALESCE(excluded.model, swarm_observed_subagents.model),
            archived=excluded.archived, spawn_edge_status=excluded.spawn_edge_status,
            created_at=COALESCE(swarm_observed_subagents.created_at, excluded.created_at),
            updated_at=excluded.updated_at""",
        (
            record["session_key"], record.get("root_session_key"), record.get("parent_session_key"),
            record["platform"], record.get("cwd"), record.get("title"), record.get("status"),
            record.get("wait_reason"), canonical(pa) if pa is not None else None,
            1 if record.get("background_active") else 0,
            int(record.get("pending_queue_count") or 0),
            1 if record.get("pending_delivery_uncertain") else 0,
            record.get("headline"), record.get("preview"),
            record.get("tokens_used"), record.get("calls_total"), record.get("model"),
            1 if record.get("archived") else 0, record.get("spawn_edge_status"),
            record.get("created_at") or stamp, stamp,
        ),
    )


def list_observed_subagents(db):
    if not _table_exists(db, "swarm_observed_subagents"):
        return []
    out = []
    for r in db.execute("SELECT * FROM swarm_observed_subagents ORDER BY updated_at DESC").fetchall():
        d = dict(r)
        d["pending_approval"] = json.loads(d.pop("pending_approval_json")) if d.get("pending_approval_json") else None
        d["background_active"] = bool(d.get("background_active"))
        d["pending_delivery_uncertain"] = bool(d.get("pending_delivery_uncertain"))
        d["archived"] = bool(d.get("archived"))
        out.append(d)
    return out


def get_watchdog(db, change_id):
    if not swarm_installed(db):
        return None
    row = db.execute("SELECT * FROM swarm_watchdog WHERE change_id=?", (change_id,)).fetchone()
    if row is None:
        return None
    return {"change_id": row["change_id"], "session_key": row["session_key"], "state": row["state"], "telemetry_etag": row["telemetry_etag"], "payload": json.loads(row["payload"]), "updated_at": row["updated_at"]}


def put_watchdog(db, record):
    db.execute(
        """INSERT INTO swarm_watchdog(change_id,session_key,state,telemetry_etag,payload,updated_at)
        VALUES(?,?,?,?,?,?)
        ON CONFLICT(change_id) DO UPDATE SET
          session_key=excluded.session_key, state=excluded.state,
          telemetry_etag=excluded.telemetry_etag, payload=excluded.payload,
          updated_at=excluded.updated_at""",
        (record["change_id"], record["session_key"], record["state"], record.get("telemetry_etag"), canonical(record.get("payload") or {}), record.get("updated_at") or now()),
    )


def list_watchdogs(db):
    if not swarm_installed(db):
        return []
    return [
        {"change_id": r["change_id"], "session_key": r["session_key"], "state": r["state"], "telemetry_etag": r["telemetry_etag"], "payload": json.loads(r["payload"]), "updated_at": r["updated_at"]}
        for r in db.execute("SELECT * FROM swarm_watchdog ORDER BY updated_at DESC").fetchall()
    ]


def append_alert(db, alert):
    existing = db.execute("SELECT * FROM swarm_alerts WHERE alert_id=?", (alert["alert_id"],)).fetchone()
    if existing:
        return {**dict(existing), "payload": json.loads(existing["payload"]), "replayed": True}
    stamp = alert.get("created_at") or now()
    cursor = db.execute(
        "INSERT INTO swarm_alerts(alert_id,kind,change_id,session_key,severity,payload,created_at) VALUES(?,?,?,?,?,?,?)",
        (alert["alert_id"], alert["kind"], alert["change_id"], alert.get("session_key"), alert.get("severity", "warn"), canonical(alert.get("payload") or {}), stamp),
    )
    return {"sequence": cursor.lastrowid, "alert_id": alert["alert_id"], "kind": alert["kind"], "change_id": alert["change_id"], "session_key": alert.get("session_key"), "severity": alert.get("severity", "warn"), "payload": alert.get("payload") or {}, "created_at": stamp, "replayed": False}


def list_alerts(db, *, after=0, limit=50, order="asc"):
    if not swarm_installed(db):
        return {"alerts": [], "next_cursor": after}
    if after < 0 or not 1 <= limit <= 200 or order not in {"asc", "desc"}:
        fail("invalid_input", "Use after>=0, limit=1..200, and order=asc|desc")
    sql = "SELECT * FROM swarm_alerts WHERE sequence>? ORDER BY sequence DESC LIMIT ?" if order == "desc" else "SELECT * FROM swarm_alerts WHERE sequence>? ORDER BY sequence ASC LIMIT ?"
    rows = db.execute(sql, (after, limit)).fetchall()
    alerts = [{**dict(row), "payload": json.loads(row["payload"])} for row in rows]
    return {"alerts": alerts, "next_cursor": max((a["sequence"] for a in alerts), default=after)}


def load_swarm_projection_inputs(db, *, alerts_after=0, alerts_limit=50, alerts_order="asc"):
    """Load all swarm projection tables in one consistent SQLite read snapshot."""
    started_tx = not db.in_transaction
    if started_tx:
        db.execute("BEGIN")
    try:
        leases = list_leases(db)
        watchdogs = list_watchdogs(db)
        observed = list_observed_subagents(db)
        mission_records = list_mission_records(db)
        alerts_page = list_alerts(db, after=alerts_after, limit=alerts_limit, order=alerts_order)
        changes = [json.loads(r[0]) for r in db.execute("SELECT payload FROM changes").fetchall()] if _table_exists(db, "changes") else []
        runs = [json.loads(r[0]) for r in db.execute("SELECT payload FROM runs").fetchall()] if _table_exists(db, "runs") else []
        projects = [json.loads(r[0]) for r in db.execute("SELECT payload FROM projects").fetchall()] if _table_exists(db, "projects") else []
        if _table_exists(db, "events"):
            for (raw,) in db.execute("SELECT payload FROM events WHERE kind='register_project'").fetchall():
                ev = json.loads(raw)
                rec = (ev.get("result") or {}).get("project") or ev.get("request") or {}
                if isinstance(rec, dict) and rec.get("project") and rec.get("write_root"):
                    projects.append(rec)
        for ch in changes:
            if ch.get("project") and ch.get("write_root"):
                projects.append({"project": ch["project"], "write_root": ch["write_root"]})
        sync_sessions = [json.loads(r[0]) for r in db.execute("SELECT payload FROM sync_sessions").fetchall()] if _table_exists(db, "sync_sessions") else []
        return {
            "leases": leases, "watchdogs": watchdogs, "observed_subagents": observed,
            "mission_records": mission_records, "alerts_page": alerts_page,
            "changes": changes, "runs": runs, "projects": projects, "sync_sessions": sync_sessions,
        }
    finally:
        if started_tx:
            db.rollback()


def apply_set_verifier(runtime, request):
    data = runtime.get("changes", request["change_id"])
    if request.get("expected_revision") != data["revision"]:
        fail("revision_conflict", f"Current revision is {data['revision']}")
    if data["state"] in {"done", "cancelled"}:
        fail("state_conflict", "Update verifier on an open task")
    root_dir = request.get("root_dir") or (data.get("swarm") or {}).get("base_repo") or data.get("write_root")
    validated = validate_verifier(request.get("verifier"), root_dir=root_dir)
    if validated is None:
        data.pop("verifier", None)
    else:
        data["verifier"] = validated
    data["revision"] += 1
    runtime.put("changes", data)
    return {"change": data}
