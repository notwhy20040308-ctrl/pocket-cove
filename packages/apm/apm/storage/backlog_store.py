"""SQLite persistence for Issue / Idea separation and Batch train (L1/L2/L3 gates)."""

from contextlib import contextmanager
import json
import sqlite3

from ..domain.backlog import (
    apply_idea_patch, apply_issue_patch, build_promoted_issue_payload, ensure_batch_mutable,
    new_batch, new_idea, new_issue, normalize_issue_record, validate_attach_issue,
    validate_freeze, validate_l1_request, validate_l2_verify, validate_l3_release,
)
from ..domain.errors import canonical, digest, fail, now, text

BACKLOG_SCHEMA = 1


def backlog_installed(db):
    return db.execute("SELECT 1 FROM sqlite_master WHERE name='backlog_meta'").fetchone() is not None


def install_backlog(runtime):
    if backlog_installed(runtime.db):
        return
    folder = runtime.root / "backlog/backups"
    folder.mkdir(parents=True, exist_ok=True)
    backup = sqlite3.connect(folder / (digest(now()) + ".sqlite3"), timeout=5.0)
    runtime.db.backup(backup)
    backup.close()
    runtime.db.executescript(
        f"""BEGIN IMMEDIATE;
        CREATE TABLE IF NOT EXISTS backlog_meta(version INTEGER NOT NULL); INSERT INTO backlog_meta SELECT {BACKLOG_SCHEMA} WHERE NOT EXISTS (SELECT 1 FROM backlog_meta);
        CREATE TABLE IF NOT EXISTS backlog_counters(kind TEXT PRIMARY KEY, seq INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS issues(id TEXT PRIMARY KEY, project TEXT NOT NULL, status TEXT NOT NULL, severity TEXT NOT NULL, batch_id TEXT, payload TEXT NOT NULL, updated_at TEXT NOT NULL);
        CREATE INDEX IF NOT EXISTS issues_project_status ON issues(project, status); CREATE INDEX IF NOT EXISTS issues_batch ON issues(batch_id);
        CREATE TABLE IF NOT EXISTS ideas(id TEXT PRIMARY KEY, project TEXT NOT NULL, status TEXT NOT NULL, payload TEXT NOT NULL, updated_at TEXT NOT NULL);
        CREATE INDEX IF NOT EXISTS ideas_project_status ON ideas(project, status);
        CREATE TABLE IF NOT EXISTS batches(id TEXT PRIMARY KEY, project TEXT NOT NULL, status TEXT NOT NULL, payload TEXT NOT NULL, updated_at TEXT NOT NULL);
        CREATE INDEX IF NOT EXISTS batches_project_status ON batches(project, status);
        COMMIT;"""
    )


@contextmanager
def _tx(runtime):
    install_backlog(runtime)
    runtime.db.execute("BEGIN IMMEDIATE")
    try:
        yield runtime.db
        runtime.db.commit()
    except Exception:
        runtime.db.rollback()
        raise


def _next_id(db, kind, prefix):
    row = db.execute("SELECT seq FROM backlog_counters WHERE kind=?", (kind,)).fetchone()
    seq = (row["seq"] + 1) if row else 1
    db.execute(
        "INSERT INTO backlog_counters(kind, seq) VALUES(?, ?) ON CONFLICT(kind) DO UPDATE SET seq=excluded.seq",
        (kind, seq),
    )
    return f"{prefix}-{seq:03d}"


def _put(db, table, item):
    columns = ["id", "project", "status", "updated_at"]
    if table == "issues":
        columns.extend(("severity", "batch_id"))
    columns.append("payload")
    updates = ", ".join(f"{key}=excluded.{key}" for key in columns[1:])
    values = [item.get(key) for key in columns[:-1]] + [canonical(item)]
    db.execute(f"INSERT INTO {table} ({', '.join(columns)}) VALUES ({', '.join('?' for _ in columns)}) "
               f"ON CONFLICT(id) DO UPDATE SET {updates}", values)


def _load_row(db, table, item_id, err_code):
    if not backlog_installed(db):
        fail(err_code, f"{table} record not found: {item_id}")
    row = db.execute(f"SELECT payload FROM {table} WHERE id=?", (item_id,)).fetchone()
    if row is None:
        fail(err_code, f"{table} record not found: {item_id}")
    return json.loads(row[0])


def _matches_query(payload, query, fields):
    needle = (query or "").strip().casefold()
    if not needle:
        return True
    return needle in " ".join(str(payload.get(k) or "") for k in fields).casefold()


def _filtered_rows(db, table, project, **filters):
    if not backlog_installed(db):
        return
    clauses, values = [], []
    if project:
        # Fold distinct indexed names, then seek payloads by their stored spelling.
        db.create_function("casefold", 1, str.casefold, deterministic=True)
        clauses.append(f"""project IN (
            WITH RECURSIVE names(name) AS (
                SELECT min(project) FROM {table}
                UNION ALL SELECT (SELECT min(project) FROM {table} WHERE project > names.name)
                FROM names WHERE name IS NOT NULL
            ) SELECT name FROM names WHERE name IS NOT NULL AND casefold(name)=?
        )""")
        values.append(project.casefold())
    for column, value in filters.items():
        if value:
            clauses.append(f"{column}=?")
            values.append(value)
    where = " WHERE " + " AND ".join(clauses) if clauses else ""
    for (raw,) in db.execute(f"SELECT payload FROM {table}{where} ORDER BY id", values):
        yield json.loads(raw)


def list_issues(db, *, project=None, status=None, severity=None, batch_id=None, dispatch_state=None, assignee_session_id=None, query=None):
    rows = _filtered_rows(db, "issues", project, status=status, severity=severity and severity.casefold(), batch_id=batch_id)
    return [
        item for item in map(normalize_issue_record, rows)
        if (not dispatch_state or item.get("dispatch_state") == dispatch_state.casefold())
        and (not assignee_session_id or item.get("assignee_session_id") == assignee_session_id)
        and _matches_query(item, query, ("id", "title", "description", "module", "source_ref", "assignee_label", "coordinator_label"))
    ]


def get_issue(db, issue_id):
    return normalize_issue_record(_load_row(db, "issues", issue_id, "issue_not_found"))


def _ensure_ops_table(db):
    db.execute(
        """CREATE TABLE IF NOT EXISTS backlog_ops(
            operation_id TEXT PRIMARY KEY, kind TEXT NOT NULL,
            item_id TEXT NOT NULL, payload_hash TEXT NOT NULL, created_at TEXT NOT NULL
        )"""
    )


def _op_fingerprint(kind, payload):
    if kind == "issue":
        return digest({
            "project": payload.get("project"), "title": payload.get("title"),
            "description": payload.get("description") or "", "severity": (payload.get("severity") or "p1").strip().lower() if isinstance(payload.get("severity"), str) else payload.get("severity"),
            "module": payload.get("module") or "", "evidence_ref": payload.get("evidence_ref"),
            "source_ref": payload.get("source_ref") or "manual",
            "assignee_session_id": payload.get("assignee_session_id"), "assignee_label": payload.get("assignee_label"),
            "coordinator_session_id": payload.get("coordinator_session_id"), "coordinator_label": payload.get("coordinator_label"),
        })
    if kind == "idea":
        return digest({
            "project": payload.get("project"), "title": payload.get("title"),
            "notes": payload.get("notes") or "", "status": payload.get("status") or "inbox",
            "tags": sorted(t.strip().casefold() for t in (payload.get("tags") or []) if isinstance(t, str) and t.strip()),
            "source_ref": payload.get("source_ref") or "manual",
        })
    return digest({"project": payload.get("project"), "title": payload.get("title"), "issue_ids": sorted(payload.get("issue_ids") or [])})


def _idempotent_lookup(db, kind, payload, table, err_code):
    raw_op = payload.get("operation_id")
    if not isinstance(raw_op, str) or not raw_op.strip():
        return None, None, None
    op_id = raw_op.strip()
    fp = _op_fingerprint(kind, payload)
    _ensure_ops_table(db)
    row = db.execute("SELECT kind, item_id, payload_hash FROM backlog_ops WHERE operation_id=?", (op_id,)).fetchone()
    if row is None:
        return op_id, fp, None
    if row["kind"] != kind or row["payload_hash"] != fp:
        fail("idempotency_conflict", f"operation_id {op_id} was already used with a different payload")
    return op_id, fp, _load_row(db, table, row["item_id"], err_code)


def create_issue_with_receipt(runtime, payload):
    with _tx(runtime) as db:
        op_id, fp, existing = _idempotent_lookup(db, "issue", payload, "issues", "issue_not_found")
        if existing is not None:
            return normalize_issue_record(existing), True
        issue = new_issue(_next_id(db, "issue", "ISS"), payload)
        _put(db, "issues", issue)
        if op_id:
            db.execute("INSERT INTO backlog_ops(operation_id,kind,item_id,payload_hash,created_at) VALUES(?,?,?,?,?)", (op_id, "issue", issue["id"], fp, issue["created_at"]))
        return issue, False


def create_issue(runtime, payload):
    issue, _ = create_issue_with_receipt(runtime, payload)
    return issue


def update_issue(runtime, issue_id, patch):
    issue, _ = update_issue_with_previous_status(runtime, issue_id, patch)
    return issue


def update_issue_with_previous_status(runtime, issue_id, patch):
    with _tx(runtime) as db:
        current = _load_row(db, "issues", issue_id, "issue_not_found")
        stamp = now()
        updated, detached_batch_id = apply_issue_patch(current, patch, stamp=stamp)
        if detached_batch_id:
            batch = _load_row(db, "batches", detached_batch_id, "batch_not_found")
            if batch["status"] in {"frozen", "verifying"}:
                fail("batch_frozen", f"Issue {issue_id} is locked in {batch['status']} batch {batch['id']}")
            if batch["status"] != "released" and issue_id in batch["issue_ids"]:
                batch["issue_ids"] = [iid for iid in batch["issue_ids"] if iid != issue_id]
                batch.get("l1_checks", {}).pop(issue_id, None)
                batch["updated_at"] = stamp
                _put(db, "batches", batch)
        _put(db, "issues", updated)
        return updated, current["status"]


def list_ideas(db, *, project=None, status=None, tag=None, query=None):
    rows = _filtered_rows(db, "ideas", project, status=status)
    tag_key = tag.strip().casefold() if tag else None
    return [
        item for item in rows
        if (not tag_key or any(t.casefold() == tag_key for t in item.get("tags") or []))
        and _matches_query(item, query, ("id", "title", "notes", "source_ref"))
    ]


def get_idea(db, idea_id):
    return _load_row(db, "ideas", idea_id, "idea_not_found")


def create_idea_with_receipt(runtime, payload):
    with _tx(runtime) as db:
        op_id, fp, existing = _idempotent_lookup(db, "idea", payload, "ideas", "idea_not_found")
        if existing is not None:
            return existing, True
        idea = new_idea(_next_id(db, "idea", "IDEA"), payload)
        _put(db, "ideas", idea)
        if op_id:
            db.execute("INSERT INTO backlog_ops(operation_id,kind,item_id,payload_hash,created_at) VALUES(?,?,?,?,?)", (op_id, "idea", idea["id"], fp, idea["created_at"]))
        return idea, False


def create_idea(runtime, payload):
    idea, _ = create_idea_with_receipt(runtime, payload)
    return idea


def update_idea(runtime, idea_id, patch):
    with _tx(runtime) as db:
        current = _load_row(db, "ideas", idea_id, "idea_not_found")
        updated = apply_idea_patch(current, patch)
        _put(db, "ideas", updated)
        return updated


def promote_idea(runtime, idea_id, request=None):
    req = request if isinstance(request, dict) else {}
    target = (req.get("target") or "issue").strip().lower()
    if target not in {"issue", "change"}:
        fail("invalid_input", "promote target must be 'issue' or 'change'")
    with _tx(runtime) as db:
        idea = _load_row(db, "ideas", idea_id, "idea_not_found")
        if idea.get("promoted_to"):
            fail("already_promoted", f"Idea {idea_id} is already promoted to {idea['promoted_to']}")
        stamp = now()
        result = {}
        if target == "issue":
            issue = new_issue(_next_id(db, "issue", "ISS"), build_promoted_issue_payload(idea, req), stamp=stamp)
            _put(db, "issues", issue)
            idea["promoted_to"] = issue["id"]
            result["issue"] = issue
        else:
            change_id = text(req.get("change_id"), "change_id")
            if db.execute("SELECT 1 FROM changes WHERE id=?", (change_id,)).fetchone() is None:
                fail("not_found", f"Target change not found: {change_id}")
            idea["promoted_to"] = change_id
            result["change_id"] = change_id
        if idea["status"] in {"inbox", "exploring", "parked"}:
            idea["status"] = "planned"
        idea["updated_at"] = stamp
        _put(db, "ideas", idea)
        result["idea"] = idea
        return result


def list_batches(db, *, project=None, status=None):
    return list(_filtered_rows(db, "batches", project, status=status))


def get_batch(db, batch_id):
    return _load_row(db, "batches", batch_id, "batch_not_found")


def get_issues(db, ids):
    if not ids:
        return []
    rows = db.execute("SELECT id,payload FROM issues WHERE id IN (SELECT value FROM json_each(?))", (canonical(ids),))
    items = {key: normalize_issue_record(json.loads(raw)) for key, raw in rows}
    try:
        return [items[key] for key in ids]
    except KeyError as error:
        fail("issue_not_found", f"issues record not found: {error.args[0]}")


def _attach_issues_in_tx(db, batch, add_ids, stamp):
    existing = set(batch["issue_ids"])
    for issue in get_issues(db, [key for key in dict.fromkeys(add_ids) if key not in existing]):
        iid = issue["id"]
        validate_attach_issue(batch, issue)
        issue.update(status="in_batch", batch_id=batch["id"], updated_at=stamp)
        _put(db, "issues", issue)
        batch["issue_ids"].append(iid)


def create_batch(runtime, payload):
    with _tx(runtime) as db:
        op_id, fp, existing = _idempotent_lookup(db, "batch", payload, "batches", "batch_not_found")
        if existing is not None:
            return {"batch": existing, "issues": get_issues(db, existing["issue_ids"]), "replayed": True}
        stamp = now()
        batch = new_batch(_next_id(db, "batch", "BATCH"), payload, stamp=stamp)
        initial_ids = payload.get("issue_ids") or []
        if not isinstance(initial_ids, list) or any(not isinstance(x, str) or not x.strip() for x in initial_ids):
            fail("invalid_input", "issue_ids must be a list of issue IDs")
        if initial_ids:
            _attach_issues_in_tx(db, batch, [x.strip() for x in initial_ids], stamp)
            batch["status"] = "developing"
        _put(db, "batches", batch)
        if op_id:
            db.execute("INSERT INTO backlog_ops(operation_id,kind,item_id,payload_hash,created_at) VALUES(?,?,?,?,?)", (op_id, "batch", batch["id"], fp, stamp))
        return {"batch": batch, "issues": get_issues(db, batch["issue_ids"])}


def update_batch_issues(runtime, batch_id, request):
    if not isinstance(request, dict):
        fail("invalid_input", "Batch issues payload must be an object")
    add_ids = request.get("add") if "add" in request else request.get("issue_ids", [])
    remove_ids = request.get("remove") or []
    for label, vals in (("add", add_ids), ("remove", remove_ids)):
        if not isinstance(vals, list) or any(not isinstance(x, str) or not x.strip() for x in vals):
            fail("invalid_input", f"{label} must be a list of issue IDs")
    with _tx(runtime) as db:
        stamp = now()
        batch = _load_row(db, "batches", batch_id, "batch_not_found")
        ensure_batch_mutable(batch)
        _attach_issues_in_tx(db, batch, [x.strip() for x in add_ids], stamp)
        remove_ids = [x.strip() for x in remove_ids]
        members = set(batch["issue_ids"])
        for iid in remove_ids:
            if iid not in members:
                fail("state_conflict", f"Issue {iid} is not in batch {batch_id}")
            members.remove(iid)
        batch["issue_ids"] = [key for key in batch["issue_ids"] if key in members]
        for issue in get_issues(db, remove_ids):
            iid = issue["id"]
            batch["l1_checks"].pop(iid, None)
            issue.update(status="open", batch_id=None, updated_at=stamp)
            _put(db, "issues", issue)
        if batch["issue_ids"] and batch["status"] in {"collecting", "failed"}:
            batch["status"] = "developing"
            batch["l2_gate"]["status"] = "pending"
        elif not batch["issue_ids"]:
            batch["status"] = "collecting"
        batch["updated_at"] = stamp
        _put(db, "batches", batch)
        return {"batch": batch, "issues": get_issues(db, batch["issue_ids"])}


def record_batch_l1(runtime, batch_id, request):
    with _tx(runtime) as db:
        stamp = now()
        batch = _load_row(db, "batches", batch_id, "batch_not_found")
        issue_id, check = validate_l1_request(batch, request, stamp=stamp)
        issue = _load_row(db, "issues", issue_id, "issue_not_found")
        batch["l1_checks"][issue_id] = check
        if check["passed"]:
            issue["status"] = "fixed_unverified"
            if check.get("commit"):
                issue["fixed_commit"] = check["commit"]
        else:
            issue["status"] = "in_batch"
        issue["updated_at"] = stamp
        if batch["status"] in {"collecting", "failed"}:
            batch["status"] = "developing"
            batch["l2_gate"]["status"] = "pending"
        batch["updated_at"] = stamp
        _put(db, "issues", issue)
        _put(db, "batches", batch)
        return {"batch": batch, "issue": issue}


def freeze_batch(runtime, batch_id):
    with _tx(runtime) as db:
        stamp = now()
        batch = _load_row(db, "batches", batch_id, "batch_not_found")
        issues_by_id = {issue["id"]: issue for issue in get_issues(db, batch["issue_ids"])}
        batch["frozen_candidate"] = validate_freeze(batch, issues_by_id, stamp=stamp)
        batch["status"] = "frozen"
        batch["l2_gate"] = {"status": "pending", "command": None, "evidence_ref": None, "review_verdict": None, "candidate_digest": None, "freeze_round": None, "at": None}
        batch["l3_smoke"]["status"] = "pending"
        batch["updated_at"] = stamp
        _put(db, "batches", batch)
        return {"batch": batch, "issues": [issues_by_id[iid] for iid in batch["issue_ids"]]}


def _reopen_failed_issues(db, batch, failed_ids, stamp):
    reopened = []
    for issue in get_issues(db, failed_ids):
        iid = issue["id"]
        issue.update(status="open", batch_id=None, reopen_count=int(issue.get("reopen_count", 0)) + 1, updated_at=stamp)
        _put(db, "issues", issue)
        batch["l1_checks"].pop(iid, None)
        reopened.append(issue)
    failed = set(failed_ids)
    batch["issue_ids"] = [key for key in batch["issue_ids"] if key not in failed]
    return reopened


def _bulk_set_issue_status(db, batch, target_status, stamp):
    ids = batch["issue_ids"]
    updated = db.execute("""UPDATE issues SET status=?, updated_at=?,
                         payload=json_set(payload, '$.status', ?, '$.updated_at', ?)
                         WHERE id IN (SELECT value FROM json_each(?))""",
                         (target_status, stamp, target_status, stamp, canonical(ids)))
    if updated.rowcount != len(set(ids)):
        get_issues(db, ids)  # Report the missing member and roll back the batch.


def verify_batch_l2(runtime, batch_id, request):
    with _tx(runtime) as db:
        stamp = now()
        batch = _load_row(db, "batches", batch_id, "batch_not_found")
        passed, gate, failed_ids = validate_l2_verify(batch, request, stamp=stamp)
        batch["l2_gate"] = gate
        reopened = []
        if passed:
            batch["status"] = "verifying"
            _bulk_set_issue_status(db, batch, "verified", stamp)
        else:
            batch["status"] = "failed"
            reopened = _reopen_failed_issues(db, batch, failed_ids, stamp)
        batch["updated_at"] = stamp
        _put(db, "batches", batch)
        return {"batch": batch, "issues": get_issues(db, batch["issue_ids"]), "reopened_issues": reopened}


def release_batch_l3(runtime, batch_id, request):
    with _tx(runtime) as db:
        stamp = now()
        batch = _load_row(db, "batches", batch_id, "batch_not_found")
        passed, smoke, failed_ids = validate_l3_release(batch, request, stamp=stamp)
        batch["l3_smoke"] = smoke
        reopened = []
        if passed:
            batch["status"] = "released"
            target_status = "pending_acceptance" if smoke.get("await_acceptance") else "closed"
            _bulk_set_issue_status(db, batch, target_status, stamp)
        else:
            batch["status"] = "failed"
            reopened = _reopen_failed_issues(db, batch, failed_ids, stamp)
        batch["updated_at"] = stamp
        _put(db, "batches", batch)
        return {"batch": batch, "issues": get_issues(db, batch["issue_ids"]), "reopened_issues": reopened}
