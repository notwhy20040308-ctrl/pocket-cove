"""Per-project active coordinator registry and atomic handoff over SQLite."""

from contextlib import contextmanager
import json
import uuid

from ..domain.backlog import normalize_issue_record
from ..domain.errors import canonical, fail, now, text
from .backlog_store import backlog_installed

COORDINATOR_SCHEMA = 1


def _optional_text(value):
    if value is None:
        return None
    if not isinstance(value, str):
        fail("invalid_input", "Expected a string value")
    cleaned = value.strip()
    return cleaned or None


def _normalize_aliases(project, aliases):
    if aliases is None:
        return []
    if not isinstance(aliases, list) or any(not isinstance(item, str) for item in aliases):
        fail("invalid_input", "aliases must be a list of strings")
    result = []
    seen = {project.casefold()}
    for item in aliases:
        cleaned = item.strip()
        key = cleaned.casefold()
        if cleaned and key not in seen:
            seen.add(key)
            result.append(cleaned)
    return result


def coordinator_installed(db):
    return db.execute("SELECT 1 FROM sqlite_master WHERE name='project_coordinators'").fetchone() is not None


def ensure_coordinator_tables(db):
    if coordinator_installed(db):
        return
    db.executescript(
        f"""BEGIN IMMEDIATE;
        CREATE TABLE IF NOT EXISTS project_coordinators(
            project_key TEXT PRIMARY KEY,
            project TEXT NOT NULL,
            session_id TEXT NOT NULL,
            label TEXT,
            aliases_json TEXT NOT NULL DEFAULT '[]',
            note TEXT,
            updated_at TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS coordinator_handoffs(
            id TEXT PRIMARY KEY,
            project TEXT NOT NULL,
            from_session_id TEXT,
            to_session_id TEXT NOT NULL,
            payload TEXT NOT NULL,
            created_at TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_coord_handoffs_project
            ON coordinator_handoffs(project, created_at DESC);
        COMMIT;"""
    )


@contextmanager
def _tx(runtime):
    ensure_coordinator_tables(runtime.db)
    runtime.db.execute("BEGIN IMMEDIATE")
    try:
        yield runtime.db
        runtime.db.commit()
    except Exception:
        runtime.db.rollback()
        raise


def _row_to_record(row):
    aliases = json.loads(row["aliases_json"]) if row["aliases_json"] else []
    return {
        "project": row["project"],
        "session_id": row["session_id"],
        "label": row["label"],
        "aliases": aliases,
        "note": row["note"],
        "updated_at": row["updated_at"],
    }


def _project_names_for(record, fallback_project):
    if record:
        return [record["project"], *(record.get("aliases") or [])]
    return [fallback_project]


def _count_open_issues(db, names):
    if not backlog_installed(db):
        return {"open": 0, "pending_acceptance": 0, "total_unresolved": 0}
    keys = {name.casefold() for name in names if name}
    counts = {"open": 0, "pending_acceptance": 0, "total_unresolved": 0}
    for proj, status in db.execute("SELECT project, status FROM issues WHERE status NOT IN ('closed', 'wontfix')"):
        if proj and proj.casefold() in keys:
            counts["total_unresolved"] += 1
            if status == "open":
                counts["open"] += 1
            elif status == "pending_acceptance":
                counts["pending_acceptance"] += 1
    return counts


def resolve_project_coordinator(db, project):
    """Resolve active coordinator by canonical project name or alias (case-insensitive)."""
    if not isinstance(project, str) or not project.strip() or not coordinator_installed(db):
        return None
    key = project.strip().casefold()
    row = db.execute("SELECT * FROM project_coordinators WHERE project_key=?", (key,)).fetchone()
    if row is not None:
        return _row_to_record(row)
    for candidate in db.execute("SELECT * FROM project_coordinators ORDER BY project_key"):
        aliases = json.loads(candidate["aliases_json"]) if candidate["aliases_json"] else []
        if any(alias.casefold() == key for alias in aliases):
            return _row_to_record(candidate)
    return None


def list_project_coordinators(db, *, include_counts=True):
    if not coordinator_installed(db):
        return []
    rows = db.execute("SELECT * FROM project_coordinators ORDER BY project_key").fetchall()
    items = []
    for row in rows:
        rec = _row_to_record(row)
        if include_counts:
            rec["issue_counts"] = _count_open_issues(db, _project_names_for(rec, rec["project"]))
        items.append(rec)
    return items


def _check_alias_conflicts(db, target_key, aliases):
    if not aliases:
        return
    wanted = {alias.casefold() for alias in aliases}
    for row in db.execute("SELECT project_key, project, aliases_json FROM project_coordinators WHERE project_key<>?", (target_key,)):
        existing = {row["project_key"], *(a.casefold() for a in json.loads(row["aliases_json"] or "[]"))}
        overlap = wanted & existing
        if overlap:
            fail("alias_conflict", f"Alias {sorted(overlap)[0]} is already bound to project {row['project']}")


def set_project_coordinator(runtime, project, session_id, *, label=None, aliases=None, note=None, stamp=None):
    proj = text(project, "project")
    sid = text(session_id, "session_id")
    lbl = _optional_text(label)
    nt = _optional_text(note)
    ts = stamp or now()
    with _tx(runtime) as db:
        existing = resolve_project_coordinator(db, proj)
        canonical_project = existing["project"] if existing else proj
        key = canonical_project.casefold()
        if aliases is None:
            merged_aliases = existing["aliases"] if existing else []
        else:
            merged_aliases = _normalize_aliases(canonical_project, aliases)
        _check_alias_conflicts(db, key, merged_aliases)
        db.execute(
            """INSERT INTO project_coordinators(project_key, project, session_id, label, aliases_json, note, updated_at)
               VALUES(?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT(project_key) DO UPDATE SET
                   project=excluded.project,
                   session_id=excluded.session_id,
                   label=excluded.label,
                   aliases_json=excluded.aliases_json,
                   note=excluded.note,
                   updated_at=excluded.updated_at""",
            (key, canonical_project, sid, lbl, canonical(merged_aliases), nt, ts),
        )
        record = _row_to_record(db.execute("SELECT * FROM project_coordinators WHERE project_key=?", (key,)).fetchone())
        record["issue_counts"] = _count_open_issues(db, _project_names_for(record, canonical_project))
        return record, existing


def delete_project_coordinator(runtime, project):
    proj = text(project, "project")
    with _tx(runtime) as db:
        existing = resolve_project_coordinator(db, proj)
        if existing is None:
            fail("coordinator_not_found", f"No coordinator bound for project: {proj}")
        db.execute("DELETE FROM project_coordinators WHERE project_key=?", (existing["project"].casefold(),))
        return existing


def _build_handoff_text(project, previous_sid, to_sid, to_label, reassigned_issues, open_issues, pending_issues, active_changes, note):
    lines = [
        f"[APM 主统筹交接] 项目: {project}",
        f"接班会话: {to_sid}" + (f" ({to_label})" if to_label else ""),
        f"原主统筹: {previous_sid or '未绑定'}",
    ]
    if note:
        lines.append(f"交接说明: {note}")
    lines.append(
        f"未结 Issue: {len(open_issues)} open / {len(pending_issues)} pending_acceptance"
        f"（本次自动改挂 {len(reassigned_issues)} 条）"
    )
    for item in open_issues[:12]:
        assignee = item.get("assignee_label") or item.get("assignee_session_id") or "未认领"
        lines.append(f"  - {item['id']} [{item['severity']}/{item['dispatch_state']}] {item['title']}（负责人: {assignee}）")
    if len(open_issues) > 12:
        lines.append(f"  ... 其余 {len(open_issues) - 12} 条可用 APM.cmd issue list --project {project} --open --table 查看")
    if pending_issues:
        ids = ", ".join(item["id"] for item in pending_issues[:10])
        lines.append(f"待验收 Issue: {ids}" + (f" 等 {len(pending_issues)} 条" if len(pending_issues) > 10 else ""))
    if active_changes:
        lines.append(f"在办/待续任务 ({len(active_changes)}):")
        for ch in active_changes[:8]:
            lines.append(f"  - {ch['id']} [{ch['state']}] {ch['title']} -> {ch.get('next_action') or ''}")
    return "\n".join(lines)


def handoff_project_coordinator(
    runtime,
    project,
    to_session_id,
    *,
    to_label=None,
    from_session_id=None,
    include_assigned=False,
    include_unassigned_issues=True,
    aliases=None,
    note=None,
    stamp=None,
):
    """Atomically switch a project's coordinator, rebind unresolved issues, and produce a compact brief."""
    proj = text(project, "project")
    to_sid = text(to_session_id, "to_session_id")
    to_lbl = _optional_text(to_label)
    explicit_from = _optional_text(from_session_id)
    nt = _optional_text(note)
    ts = stamp or now()

    with _tx(runtime) as db:
        previous = resolve_project_coordinator(db, proj)
        canonical_project = previous["project"] if previous else proj
        key = canonical_project.casefold()
        old_sid = explicit_from or (previous["session_id"] if previous else None)

        merged_aliases = list(previous["aliases"]) if previous else []
        if aliases:
            merged_aliases = _normalize_aliases(canonical_project, [*merged_aliases, *aliases])
        _check_alias_conflicts(db, key, merged_aliases)

        db.execute(
            """INSERT INTO project_coordinators(project_key, project, session_id, label, aliases_json, note, updated_at)
               VALUES(?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT(project_key) DO UPDATE SET
                   project=excluded.project,
                   session_id=excluded.session_id,
                   label=excluded.label,
                   aliases_json=excluded.aliases_json,
                   note=excluded.note,
                   updated_at=excluded.updated_at""",
            (key, canonical_project, to_sid, to_lbl, canonical(merged_aliases), nt, ts),
        )
        current = _row_to_record(db.execute("SELECT * FROM project_coordinators WHERE project_key=?", (key,)).fetchone())
        project_keys = {name.casefold() for name in _project_names_for(current, canonical_project)}

        reassigned_issues = []
        reassigned_assignees = []
        open_issues = []
        pending_issues = []
        if backlog_installed(db):
            rows = db.execute(
                "SELECT id, project, status, severity, batch_id, payload FROM issues WHERE status NOT IN ('closed', 'wontfix') ORDER BY id"
            ).fetchall()
            for row in rows:
                if not row["project"] or row["project"].casefold() not in project_keys:
                    continue
                issue = normalize_issue_record(json.loads(row["payload"]))
                cur_coord = issue.get("coordinator_session_id")
                should_rebind_coord = (
                    (old_sid is not None and cur_coord == old_sid)
                    or (include_unassigned_issues and not cur_coord)
                )
                should_rebind_assignee = bool(
                    include_assigned and old_sid is not None and issue.get("assignee_session_id") == old_sid
                )
                changed = False
                if should_rebind_coord and (cur_coord != to_sid or (to_lbl and issue.get("coordinator_label") != to_lbl)):
                    issue["coordinator_session_id"] = to_sid
                    if to_lbl is not None:
                        issue["coordinator_label"] = to_lbl
                    reassigned_issues.append(issue["id"])
                    changed = True
                if should_rebind_assignee and issue.get("assignee_session_id") != to_sid:
                    issue["assignee_session_id"] = to_sid
                    if to_lbl is not None:
                        issue["assignee_label"] = to_lbl
                    reassigned_assignees.append(issue["id"])
                    changed = True
                if changed:
                    issue["updated_at"] = ts
                    db.execute(
                        "UPDATE issues SET payload=?, updated_at=? WHERE id=?",
                        (canonical(issue), ts, issue["id"]),
                    )
                summary_item = {
                    "id": issue["id"],
                    "severity": issue["severity"],
                    "status": issue["status"],
                    "dispatch_state": issue["dispatch_state"],
                    "title": issue["title"],
                    "coordinator_session_id": issue.get("coordinator_session_id"),
                    "assignee_session_id": issue.get("assignee_session_id"),
                    "assignee_label": issue.get("assignee_label"),
                }
                if issue["status"] == "pending_acceptance":
                    pending_issues.append(summary_item)
                else:
                    open_issues.append(summary_item)

        active_changes = []
        for (raw,) in db.execute("SELECT payload FROM changes ORDER BY id"):
            ch = json.loads(raw)
            if (ch.get("project") or "").casefold() not in project_keys:
                continue
            if ch.get("state") in {"done", "cancelled"}:
                continue
            active_changes.append(
                {
                    "id": ch["id"],
                    "title": ch["title"],
                    "state": ch["state"],
                    "owner": ch.get("owner"),
                    "next_action": ch.get("next_action"),
                    "write_root": ch.get("write_root"),
                }
            )

        handoff_text = _build_handoff_text(
            canonical_project, old_sid, to_sid, to_lbl,
            reassigned_issues, open_issues, pending_issues, active_changes, nt,
        )
        handoff_id = "ch-" + uuid.uuid4().hex[:12]
        record = {
            "id": handoff_id,
            "project": canonical_project,
            "from_session_id": old_sid,
            "to_session_id": to_sid,
            "to_label": to_lbl,
            "note": nt,
            "reassigned_issues": reassigned_issues,
            "reassigned_assignees": reassigned_assignees,
            "open_issue_count": len(open_issues),
            "pending_acceptance_count": len(pending_issues),
            "active_change_count": len(active_changes),
            "created_at": ts,
        }
        db.execute(
            "INSERT INTO coordinator_handoffs(id, project, from_session_id, to_session_id, payload, created_at) VALUES(?,?,?,?,?,?)",
            (handoff_id, canonical_project, old_sid, to_sid, canonical(record), ts),
        )
        current["issue_counts"] = {
            "open": sum(1 for x in open_issues if x["status"] == "open"),
            "pending_acceptance": len(pending_issues),
            "total_unresolved": len(open_issues) + len(pending_issues),
        }
        return {
            "handoff_id": handoff_id,
            "project": canonical_project,
            "previous": previous,
            "coordinator": current,
            "reassigned_issues": reassigned_issues,
            "reassigned_assignees": reassigned_assignees,
            "open_issues": open_issues,
            "pending_acceptance_issues": pending_issues,
            "active_changes": active_changes,
            "handoff_text": handoff_text,
        }
