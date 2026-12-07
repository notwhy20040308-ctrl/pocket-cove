"""Project-level state graph and dated evidence timeline derived from snapshots."""

from .briefing import build_brief, project_key
from .presentation import Reader, task_view


def build_panorama(snapshot, history, facts, events, project=None, *, catalog=None):
    brief = build_brief(snapshot, history, project=project)
    groups = brief["projects"]
    nodes, edges, timeline = [], [], []
    all_entities = {x["id"]: x for x in history.get("entities", [])}
    task_map = {x["id"]: x for x in snapshot.get("changes", [])}
    included = {project_key(x["id"]) for x in groups}
    for group in groups:
        key = group["id"]
        nodes.append(
            {
                "id": "project:" + key,
                "kind": "project",
                "title": group["title"],
                "project": key,
                "goal": group.get("goal"),
                "state": group.get("lifecycle") or "ongoing",
            }
        )
        linked_ids = set()
        for capability in group["capabilities"]:
            source = all_entities[capability["id"]]
            current = source.get("current", {})
            task = task_map.get(current.get("runtime_task_id"))
            if task:
                linked_ids.add(task["id"])
            effective = task or current
            deferred = current.get("phase") == "deferred" or current.get("disposition") == "deferred"
            node = {
                "id": source["id"],
                "kind": "history",
                "title": source["title"],
                "project": key,
                "state": effective.get("state", "unknown"),
                "phase": current.get("phase"),
                "deferred": deferred and task is None,
                "owner": effective.get("owner"),
                "next_action": effective.get("next_action"),
                "resume_condition": effective.get("resume_condition"),
                "result": effective.get("last_progress_summary") or current.get("adopted_version") or current.get("technical"),
                "assessed_at": source.get("assessed_at"),
                "sessions": source.get("sessions", []),
                "linked_work": capability.get("linked_work"),
                "source_current": current,
                "coverage": source.get("freshness"),
                "task_id": task["id"] if task else None,
            }
            nodes.append(node)
            edges.append({"id": "parent:" + source["id"], "source": source.get("parent_id") or "project:" + key, "target": source["id"], "kind": "contains"})
            for index, dependency in enumerate(source.get("dependencies", [])):
                target = dependency.get("producer") if isinstance(dependency, dict) else dependency
                if target:
                    edges.append(
                        {
                            "id": f"dep:{source['id']}:{index}",
                            "source": target,
                            "target": source["id"],
                            "kind": "dependency",
                            "gate": dependency.get("gate") if isinstance(dependency, dict) else None,
                        }
                    )
        for task in group["tasks"]:
            if task["id"] in linked_ids:
                continue
            nodes.append({**task, "kind": "work", "result": task.get("last_progress_summary"), "sessions": task.get("sessions", [])})
            parent_source = task.get("parent_id") or ("project:" + key)
            edges.append({"id": "work:" + task["id"], "source": parent_source, "target": task["id"], "kind": "contains"})
            for index, dep in enumerate(task.get("depends_on") or []):
                edges.append({"id": f"workdep:{task['id']}:{index}", "source": dep, "target": task["id"], "kind": "dependency"})
    node_ids = {x["id"] for x in nodes}
    edges = [x for x in edges if x["source"] in node_ids and x["target"] in node_ids]
    undated = 0
    for fact in facts:
        entity = all_entities.get(fact.get("entity_id"))
        entity_project = entity.get("project_id") if entity else fact.get("entity_id")
        if project_key(entity_project) not in included:
            continue
        if not fact.get("occurred_at"):
            undated += 1
            continue
        timeline.append(
            {
                "id": fact["id"],
                "at": fact["occurred_at"],
                "kind": "source",
                "entity_id": fact["entity_id"],
                "project": entity_project,
                "title": (entity or {}).get("title", entity_project),
                "summary": str(fact.get("value", "")),
                "field": fact.get("field"),
                "grade": fact.get("grade"),
                "source_id": fact["source_id"],
                "sha256": fact["source_sha256"],
                "selector": fact.get("selector"),
            }
        )
    meaningful = {
        "create", "progress", "submit", "rework", "record_acceptance", "complete",
        "pause", "resume", "assign", "observe", "handoff", "record_release",
        "swarm_spawn", "swarm_land", "swarm_abort", "dependency_unlocked",
    }
    group_ids = {project_key(x["id"]): x["id"] for x in groups}
    for event in events:
        if event["kind"] not in meaningful:
            continue
        payload = event["payload"]
        request, result = payload.get("request", {}), payload.get("result", {})
        if event["kind"] == "observe" and not result.get("observation", {}).get("execution_fact"):
            continue
        task_id = request.get("change_id") or request.get("change", {}).get("id") or result.get("change", {}).get("id")
        if not task_id and result.get("run_id"):
            task_id = next((r["change_id"] for r in snapshot.get("runs", []) if r["id"] == result["run_id"]), None)
        task = task_map.get(task_id)
        if not task or project_key(task["project"]) not in included:
            continue
        linked_node = next((n for n in nodes if n.get("task_id") == task_id), {})
        at = result.get("observation", {}).get("occurred_at") or event["created_at"]
        timeline.append(
            {
                "id": "event:" + str(event["sequence"]),
                "at": at,
                "kind": event["kind"],
                "task_id": task_id,
                "entity_id": linked_node.get("id"),
                "project": group_ids[project_key(task["project"])],
                "title": task["title"],
                "summary": result.get("observation", {}).get("tool_fact", {}).get("summary")
                or request.get("summary")
                or request.get("next_action")
                or request.get("source_ref")
                or task["title"],
                "sequence": event["sequence"],
                "criterion": request.get("criterion_id"),
                "status": request.get("status"),
            }
        )
    timeline.sort(key=lambda x: (x["at"], x["id"]), reverse=True)
    catalog = {} if catalog is None else catalog
    reader = Reader(catalog=catalog, tasks=snapshot.get("changes", []))
    for node in nodes:
        if node["kind"] != "project":
            node["readable"] = task_view(node, catalog, snapshot.get("changes", []))
    for item in timeline:
        item["readable_summary"] = reader.text(item["summary"])
    return {
        "nodes": nodes,
        "edges": edges,
        "timeline": timeline,
        "undated_facts": undated,
        "coverage": brief["coverage"],
        "runtime_cursor": brief["runtime_cursor"],
        "generated_at": brief["generated_at"],
    }
