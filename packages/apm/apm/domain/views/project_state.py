"""Platform-agnostic read model for local clients consuming APM project and swarm state."""

import re

from ..dag import is_dependency_satisfied, prerequisites_for
from ..errors import realpath
from ..swarm_state import make_synthetic_id

STAGE = {"active": "in_progress", "done": "verified"}
SESSION_KEY = re.compile(r"[a-z][a-z0-9_-]{0,31}:[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}")


def _project_catalog(history_projects, registered_projects, local_scope, changes):
    projects = {}

    def project(name):
        key = name.casefold()
        return projects.setdefault(key, {"id": key, "name": name, "registered": False,
                                         "selectable": False, "workspaceRoots": []})

    roots = {}
    for row in history_projects:
        entry = project(row["id"])
        entry.update(name=row.get("title") or row["id"], selectable=True, workspace=row.get("root"))
        if row.get("root"):
            roots.setdefault(entry["id"], set()).add(realpath(row["root"]))

    registered_roots = {}
    for scope in registered_projects:
        entry = project(scope["project"])
        entry.update(registered=True, selectable=True)
        locations = registered_roots.setdefault(entry["id"], {})
        locations.setdefault(realpath(scope["write_root"]), scope["write_root"])
    for key, registered in registered_roots.items():
        roots.setdefault(key, set()).update(registered)
        if len(registered) == 1:
            projects[key]["workspace"] = next(iter(registered.values()))
    if local_scope:
        entry = project(local_scope["project"])
        entry["selectable"] = True
        if not entry.get("workspace"):
            entry["workspace"] = local_scope["write_root"]
        roots.setdefault(entry["id"], set()).add(realpath(local_scope["write_root"]))
    for key, paths in roots.items():
        projects[key]["workspaceRoots"] = sorted(paths)
    for change in changes:
        project(change["project"])
    return projects


def build_project_state(history_projects, registered_projects, changes, runs_list, registrations, *,
                        leases=(), watchdogs=(), issues=(), missions=(), local_scope=None):
    projects = _project_catalog(history_projects, registered_projects, local_scope, changes)

    runs = {run["id"]: run for run in runs_list}
    lease_by_change = {row["change_id"]: row for row in leases if row.get("status") in {"provisioning", "active", "landing"}}
    watchdog_by_change = {row["change_id"]: row for row in watchdogs}
    by_id = {c["id"]: c for c in changes}
    current = {}
    live_runs = {}
    tasks = []
    for change in changes:
        key = change["project"].casefold()
        submitted = change.get("submitted_candidate") or {}
        run = runs.get(change.get("active_run_id") or submitted.get("run_id"))
        if run and run["change_id"] == change["id"] and run["generation"] == change["generation"]:
            current[change["id"]] = run
            if ((change["state"] == "active" and run.get("state") == "active"
                 and run["id"] == change.get("active_run_id"))
                or (change["state"] == "waiting" and run.get("state") == "submitted"
                    and run["id"] == submitted.get("run_id"))):
                live_runs[change["id"]] = run["id"]
        else:
            run = {}
        stage = change["state"]
        prereqs = prerequisites_for(change, by_id)
        deps = [p["id"] for p in prereqs]
        blocked_by = [p["id"] for p in prereqs if not is_dependency_satisfied(p)]
        mapped_stage = "blocked" if stage == "ready" and blocked_by else STAGE.get(stage, stage)
        stamp = (
            change.get("completed_at")
            or change.get("last_progress_at")
            or change.get("review_at")
            or run.get("last_observed_at")
            or run.get("started_at")
        )
        entry = {
            "id": change["id"],
            "projectId": key,
            "title": change["title"],
            "revision": change["revision"],
            "generation": change["generation"],
            "stage": mapped_stage,
            "summary": change.get("last_progress_summary") or change.get("next_action") or "",
            "updatedAt": stamp or "1970-01-01T00:00:00.000Z",
        }
        if change.get("parent_id"):
            entry["parentId"] = change["parent_id"]
        if deps:
            entry["dependsOn"] = deps
        if blocked_by:
            entry["blockedBy"] = blocked_by
        lease = lease_by_change.get(change["id"])
        if lease or change.get("swarm"):
            swarm_meta = change.get("swarm") or {}
            entry["swarm"] = {
                "role": (lease or {}).get("role") or swarm_meta.get("role"),
                "status": (lease or {}).get("status") or ("landed" if swarm_meta.get("landed_commit") else None),
                "sessionKey": (lease or {}).get("session_key") or swarm_meta.get("session_key"),
                "branch": (lease or {}).get("branch") or swarm_meta.get("branch"),
            }
        wd = watchdog_by_change.get(change["id"])
        if wd:
            entry["watchdog"] = {
                "state": wd.get("state"),
                "updatedAt": wd.get("updated_at"),
                "tokensUsed": (wd.get("payload") or {}).get("tokens_used"),
            }
        tasks.append(entry)

    bindings = []
    seen_bindings = set()
    explicit = set()

    def bind(sid, project, kind, ref, role):
        if (isinstance(sid, str) and SESSION_KEY.fullmatch(sid) and not sid.startswith("apm-managed:")
                and ref and project in projects):
            explicit.add((sid, project, kind, ref, role))

    for row in registrations:
        run = current.get(row["change_id"])
        identity = row.get("identity") or {}
        provider = identity.get("provider")
        session = identity.get("session")
        if (
            row.get("enabled")
            and row.get("capture_scope") == "task"
            and run
            and row["run_id"] == run["id"]
            and row["generation"] == run["generation"]
            and isinstance(provider, str)
            and provider
            and provider != "apm-managed"
            and isinstance(session, str)
            and session
        ):
            sid = provider + ":" + session
            if row["run_id"] == live_runs.get(row["change_id"]):
                bind(sid, by_id[row["change_id"]]["project"].casefold(), "task_binding",
                     row["change_id"], row.get("role") or "executor")
            pair = (row["change_id"], sid)
            if pair not in seen_bindings:
                seen_bindings.add(pair)
                bindings.append({"taskId": row["change_id"], "sessionId": sid, "generation": run["generation"]})
    for change_id, lease in lease_by_change.items():
        sid = lease.get("session_key")
        run = current.get(change_id)
        if sid and run and (change_id, sid) not in seen_bindings:
            seen_bindings.add((change_id, sid))
            bindings.append({"taskId": change_id, "sessionId": sid, "generation": run["generation"]})

    mission_by_id = {m["mission_id"]: m for m in missions}
    for lease in leases:
        cid = lease["change_id"]
        change = by_id.get(cid)
        if not change or change["state"] not in {"active", "waiting", "ready"} or lease.get("status") not in {"active", "landing"}:
            continue
        project = change["project"].casefold()
        if (lease.get("project") or "").casefold() != project:
            continue
        run_id = lease.get("run_id")
        if run_id and run_id != live_runs.get(cid):
            continue
        sid, role = lease.get("session_key"), lease.get("role") or "member"
        if run_id:
            bind(sid, project, "task_binding", cid, role)

        parent_id = lease.get("parent_id")
        mission_id = parent_id or make_synthetic_id("standalone", lease["project"])
        mission = mission_by_id.get(mission_id, {})
        if by_id.get(parent_id, {}).get("state") in {"done", "cancelled", "paused"} or mission.get("status") == "settled":
            continue
        settled = mission.get("settled_member_ids") or ()
        if sid not in settled and cid not in settled:
            bind(sid, project, "mission_lease", lease.get("id"), role)
    for issue in issues:
        if issue.get("status") == "open":
            for role in ("coordinator", "assignee"):
                bind(issue.get(f"{role}_session_id"), issue["project"].casefold(), "issue_assignment", issue["id"], role)
    return {
        "schemaVersion": 1,
        "available": True,
        "projects": list(projects.values()),
        "tasks": tasks,
        "bindings": bindings,
        "sessionProjectBindings": [
            {"sessionId": sid, "projectId": project, "kind": kind, "ref": ref, "role": role, "active": True}
            for sid, project, kind, ref, role in sorted(explicit)
        ],
    }
