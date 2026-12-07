"""Pure DAG validation, cycle detection, dependency blocking, and compact handoff formatting."""

from .errors import fail, text
from .views.presentation import reference


def validate_parent(change_id, project, parent_id, all_changes):
    if parent_id is None:
        return None
    pid = text(parent_id, "parent_id")
    if pid == change_id:
        fail("parent_cycle", "Task cannot be its own parent")
    parent = all_changes.get(pid)
    if parent is None:
        fail("not_found", f"parent:{pid}")
    if parent["project"].casefold() != project.casefold():
        fail("project_scope", "Parent task must belong to the same project")
    if parent["state"] in {"done", "cancelled"}:
        fail("state_conflict", "Parent task is already terminal")
    trail = {change_id}
    cursor = pid
    while cursor:
        if cursor in trail:
            fail("parent_cycle", f"Parent cycle detected at {cursor}")
        trail.add(cursor)
        cursor = (all_changes.get(cursor) or {}).get("parent_id")
    return pid


def _dependency_graph(all_changes, override_id=None, override_deps=None, override_unblocks=None):
    graph = {}
    for cid, item in all_changes.items():
        graph[cid] = list(item.get("depends_on") or [])
    if override_id is not None:
        graph[override_id] = list(override_deps or [])
    for cid, item in all_changes.items():
        downstream = override_unblocks if cid == override_id else item.get("unblocks")
        if downstream and downstream in graph and cid not in graph[downstream]:
            graph[downstream].append(cid)
    if override_id is not None and override_id not in all_changes and override_unblocks:
        if override_unblocks in graph and override_id not in graph[override_unblocks]:
            graph[override_unblocks].append(override_id)
    return graph


def validate_depends_on(change_id, project, parent_id, depends_on, all_changes, *, unblocks=None):
    if unblocks is not None and unblocks == change_id:
        fail("dependency_cycle", f"Task {change_id} cannot unblock itself")
    if depends_on is None:
        normalized = []
    else:
        if not isinstance(depends_on, list):
            fail("invalid_input", "depends_on must be a list of task IDs")
        normalized = []
        for raw in depends_on:
            dep_id = text(raw, "depends_on")
            if dep_id == change_id:
                fail("dependency_cycle", f"Task {change_id} cannot depend on itself")
            if parent_id and dep_id == parent_id:
                fail("dependency_cycle", f"Task {change_id} cannot depend on its parent {parent_id}")
            dep = all_changes.get(dep_id)
            if dep is None:
                fail("not_found", f"dependency:{dep_id}")
            if dep["project"].casefold() != project.casefold():
                fail("project_scope", "Dependencies must belong to the same project")
            if dep_id not in normalized:
                normalized.append(dep_id)
    graph = _dependency_graph(all_changes, override_id=change_id, override_deps=normalized, override_unblocks=unblocks)
    visited, active = set(), []

    def dfs(node):
        if node in active:
            fail("dependency_cycle", " -> ".join(active + [node]))
        if node in visited:
            return
        active.append(node)
        for nxt in graph.get(node, []):
            if nxt in graph:
                dfs(nxt)
        active.pop()
        visited.add(node)

    for node in list(graph):
        dfs(node)
    return normalized


def is_dependency_satisfied(dep):
    """P1-08: Code-adoption worker slices require a landed_commit receipt; non-branch/review tasks unlock on done."""
    if dep.get("state") != "done":
        return False
    swarm = dep.get("swarm") or {}
    requires_land = bool(dep.get("requires_land")) or (swarm.get("role") == "worker" and bool(swarm.get("branch")))
    if requires_land and not swarm.get("landed_commit"):
        return False
    return True


def prerequisites_for(change, all_changes):
    ids = list(change.get("depends_on") or [])
    seen = set(ids)
    for other in all_changes.values():
        if other.get("unblocks") == change["id"] and other["id"] not in seen:
            ids.append(other["id"])
            seen.add(other["id"])
    return [all_changes[i] for i in ids if i in all_changes]


def unresolved_dependencies(change, all_changes):
    return [dep["id"] for dep in prerequisites_for(change, all_changes) if not is_dependency_satisfied(dep)]


def newly_unlocked_dependents(completed_id, all_changes):
    completed = all_changes.get(completed_id)
    if completed is None or not is_dependency_satisfied(completed):
        return []
    unlocked = []
    for item in all_changes.values():
        if item["id"] == completed_id or item["state"] not in {"ready", "active", "waiting"}:
            continue
        prereqs = prerequisites_for(item, all_changes)
        if not any(p["id"] == completed_id for p in prereqs):
            continue
        if all(is_dependency_satisfied(p) for p in prereqs):
            unlocked.append(item)
    return unlocked


def build_swarm_handoff_prompt(change, parent_change=None, *, base_commit="", worktree_path="", role="worker"):
    ref = reference(change["id"])
    lines = [
        f"【APM 蜂群任务 {ref}】{change['title']}",
        f"角色：{role} ｜ 项目：{change['project']} ｜ 基线：{base_commit[:12] or 'HEAD'}",
    ]
    if parent_change:
        lines.append(f"总目标：{parent_change['title']}〔{reference(parent_change['id'])}〕")
    if role == "reviewer":
        lines.append("约束：独立只读评审，禁止修改业务源码，仅基于冻结提交核验并回传验收证据。")
    else:
        scopes = ", ".join(change.get("write_scope") or ["."])
        lines.append(f"独占写域：{scopes}（严禁修改写域外文件；工作树：{worktree_path}）")
    criteria = [c.get("expected", "") for c in change.get("criteria", []) if c.get("required", True)]
    if criteria:
        lines.append("验收：" + "；".join(criteria[:3]))
    lines.append(f"下一步：{change.get('next_action', '按范围实施并提交')}")
    lines.append(f"回传：完成后在工作树提交更改并执行 APM.cmd show {ref} / submit 回传。")
    text_out = "\n".join(lines)
    return text_out[:597] + "..." if len(text_out) > 600 else text_out
