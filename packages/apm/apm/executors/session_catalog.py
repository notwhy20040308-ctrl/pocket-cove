"""Platform-agnostic session metadata catalog with optional RuntimeBus and legacy fallback."""

import re

from ..domain.views.presentation import Reader, decorate_tasks

THREAD_ID = re.compile(r"(?<![0-9a-f])([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})(?![0-9a-f])", re.I)


def resolve_catalog(values, *, bus_client=None, fallback_reader=None):
    ids = sorted({m.lower() for value in values for m in THREAD_ID.findall(str(value or ""))})
    if not ids:
        return {}
    catalog = {}
    if bus_client is not None:
        try:
            for item in bus_client.list_sessions(limit=100):
                native = str(item.get("nativeId") or item.get("id") or "").split(":", 1)[-1].lower()
                if native in ids:
                    catalog[native] = {
                        "id": native,
                        "title": item.get("title") or item.get("platformTitle") or native,
                        "url": item.get("url") or f"session://{item.get('platform', 'agent')}/{native}",
                    }
        except Exception:
            pass
    missing = [key for key in ids if key not in catalog]
    if missing and fallback_reader is not None:
        try:
            catalog.update(fallback_reader(missing))
        except Exception:
            pass
    return catalog


def links(fields, catalog):
    reader = Reader(catalog=catalog)
    result = {}
    for role, value in fields:
        for key in THREAD_ID.findall(str(value or "")):
            key = key.lower()
            if key in catalog:
                item = result.setdefault(key, {**catalog[key], "readable_name": reader.person(value), "roles": []})
                if role not in item["roles"]:
                    item["roles"].append(role)
    return list(result.values())


def decorate_changes(changes, runs, *, catalog_resolver=None):
    fields = {}
    for change in changes:
        fields[change["id"]] = [("负责人", change.get("owner")), ("验收接收人", change.get("receiver"))]
        fields[change["id"]] += [
            ("当前执行" if run["id"] == change.get("active_run_id") else "执行记录", run.get("session"))
            for run in runs
            if run.get("change_id") == change["id"]
        ]
    values = [value for entries in fields.values() for _, value in entries]
    catalog = catalog_resolver(values) if catalog_resolver else {}
    for change in changes:
        change["sessions"] = links(fields[change["id"]], catalog)
    decorate_tasks(changes, catalog)


def decorate_history(entities, facts, sources, changes, *, catalog_resolver=None):
    fact_map = {x["id"]: x for x in facts}
    source_map = {x["id"]: x for x in sources}
    fields = {}
    for entity in entities:
        current = entity.get("current", {})
        values = [("来源负责人", current.get("owner")), ("下一责任者", current.get("next_responsible"))]
        for key in entity.get("based_on", []):
            source = source_map.get(fact_map.get(key, {}).get("source_id"), {})
            if source.get("kind") == "thread":
                values.append(("依据来源", source.get("locator")))
        fields[entity["id"]] = values
    all_values = [v for entries in fields.values() for _, v in entries]
    catalog = catalog_resolver(all_values) if catalog_resolver else {}
    task_map = {x["id"]: x for x in changes}
    for entity in entities:
        task = task_map.get(entity.get("current", {}).get("runtime_task_id"), {})
        current_links = task.get("sessions", [])
        source_links = links(fields[entity["id"]], catalog)
        entity["sessions"] = current_links + [x for x in source_links if x["id"] not in {r["id"] for r in current_links}]
