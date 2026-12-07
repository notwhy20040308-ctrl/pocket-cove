"""Project-scoped work and adoption views over the ledger snapshot."""

from copy import deepcopy
import re

from ..errors import contained, realpath
from .presentation import reference


def version_number(value):
    match = re.fullmatch(r"v?(\d+)\.(\d+)\.(\d+)", str(value or ""))
    return tuple(map(int, match.groups())) if match else None


def attach_project_context(snapshot, history_projects, assignments, relations=()):
    projects = {row["id"].casefold(): row.get("current", {}) for row in history_projects}
    for change in snapshot["changes"]:
        linked = [row for row in relations if change["id"] in row["task_ids"]]
        if linked:
            change["related_work"] = linked
        adoption = projects.get(change["project"].casefold(), {}).get("runtime_release") or {}
        if adoption:
            change["project_adoption"] = deepcopy(adoption)
            versions = set(
                re.findall(
                    r"(?<![\d.])v?(\d+\.\d+\.\d+)(?![\d.])",
                    change.get("next_action", "") + " " + change.get("last_progress_summary", ""),
                )
            )
            latest = version_number(adoption.get("version"))
            older = sorted(v for v in versions if latest and version_number(v) < latest)
            if older and change["state"] not in {"done", "cancelled", "paused"}:
                change["continuation_review"] = {
                    "recorded_versions": older,
                    "adopted_version": adoption["version"],
                    "adopted_commit": adoption["commit"],
                    "source_ref": adoption.get("source_ref"),
                    "reason": "原接续引用较早版本，请按当前采用核对剩余工作",
                }
        run = change.get("active_run_id") or (change.get("submitted_candidate") or {}).get("run_id")
        recorded = [row for row in assignments if row["change_id"] == change["id"] and row["run_id"] == run]
        executors = [row for row in recorded if row["enabled"]] or recorded
        if executors or change.get("write_root"):
            change["executor_write_roots"] = sorted({row["write_root"] for row in executors}) or [change["write_root"]]
            change["executor_registration_active"] = any(row["enabled"] for row in recorded)


def task_list(snapshot, query=None, state=None, limit=12):
    rows = snapshot["changes"]
    selected = [
        row
        for row in rows
        if state == "all" or (row["state"] == state if state else row["state"] not in {"done", "cancelled"})
    ]
    if query:
        words = query.casefold().split()
        selected = [
            row
            for row in selected
            if all(
                word
                in " ".join(
                    [
                        row["id"],
                        row["title"],
                        row.get("next_action", ""),
                        row.get("last_progress_summary", ""),
                        str(row.get("handoff", {})),
                        row.get("owner", ""),
                    ]
                ).casefold()
                for word in words
            )
        ]
        related = {key for row in selected for group in row.get("related_work", []) for key in group["task_ids"]}
        selected_ids = {row["id"] for row in selected}
        selected.extend(
            row
            for row in rows
            if row["id"] in related - selected_ids
            and (
                row["state"] == state
                if state and state != "all"
                else row["state"] not in {"done", "cancelled"} or state == "all"
            )
        )
    selected.sort(key=lambda row: (row.get("last_action") or {}).get("at", ""), reverse=True)
    keys = [
        "id", "project", "title", "state", "revision", "owner", "receiver", "next_action",
        "last_progress_summary", "source_ref", "executor_write_roots", "evidence_root", "current_executor",
        "project_adoption", "continuation_review", "executor_registration_active", "related_work",
        "execution_status", "waiting_on", "pause_source", "resume_condition", "readable",
        "parent_id", "depends_on", "blocked_by", "swarm",
    ]
    items = []
    for row in selected[:limit]:
        item = {key: row[key] for key in keys if key in row}
        for key in ("next_action", "last_progress_summary"):
            if key in item:
                item[key] = item[key][:300]
        if item.get("project_adoption"):
            item["project_adoption"] = {
                key: item["project_adoption"].get(key) for key in ("version", "commit", "verified_at", "source_ref")
            }
        if row.get("handoff"):
            item["handoff"] = {key: row["handoff"].get(key) for key in ("receiver", "result", "next_action", "blockers")}
        peers = []
        for other in rows:
            if other["id"] == row["id"] or other["project"].casefold() != row["project"].casefold():
                continue
            if other["state"] in {"done", "cancelled"}:
                continue
            if any(
                contained(realpath(a), realpath(b)) or contained(realpath(b), realpath(a))
                for a in row.get("executor_write_roots", [])
                for b in other.get("executor_write_roots", [])
            ):
                peers.append({"id": other["id"], "owner": other.get("owner"), "state": other["state"]})
        if peers:
            item["overlapping_writes"] = peers[:4]
            item["overlapping_writes_total"] = len(peers)
        item["detail_command"] = "APM.cmd show " + reference(row["id"])
        items.append(item)
    return {
        "items": items,
        "total": len(selected),
        "omitted": max(0, len(selected) - limit),
        "cursor": snapshot["cursor"],
        "project_releases": snapshot.get("project_releases", {}),
    }
