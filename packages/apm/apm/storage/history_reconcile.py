"""History selectors, dependency cycle checks, issue reconciliation, and sync collection."""

import hashlib
import json

from ..domain.errors import InputError, canonical, digest, fail, file_digest, now, timestamp


def observation_time(value):
    return max(timestamp(value[k]) for k in ("observed_at", "checked_at") if value.get(k))


def older_observation(incoming, existing):
    if not existing:
        return False
    return observation_time(incoming) < observation_time(existing) or bool(
        incoming.get("observed_at")
        and existing.get("observed_at")
        and timestamp(incoming["observed_at"]) < timestamp(existing["observed_at"])
    )


def select(raw, selector):
    text = raw.decode("utf-8-sig")
    kind = selector.get("kind")
    if kind == "quote":
        quote = selector.get("text")
        if not isinstance(quote, str) or not quote or quote not in text:
            fail("selector_mismatch", "Original quoted text is absent from the source snapshot")
        return quote
    if kind == "json":
        value = json.loads(text)
        pointer = selector.get("pointer", "")
        if pointer and not pointer.startswith("/"):
            fail("selector_invalid", "Use an absolute JSON pointer")
        for part in pointer.split("/")[1:]:
            part = part.replace("~1", "/").replace("~0", "~")
            value = value[int(part)] if isinstance(value, list) else value[part]
        return value
    fail("selector_invalid", "Use an exact quote or JSON pointer")


def reconcile_issues(store):
    sources = {x["id"]: x for x in store.rows("history_sources")}
    desired = {}

    def issue(kind, entity, message, refs):
        key = "history-issue-" + digest({"kind": kind, "entity": entity, "refs": sorted(refs)})
        desired[key] = {
            "id": key,
            "kind": kind,
            "entity_id": entity,
            "message": message,
            "source_refs": refs,
            "category": "source_coverage" if kind in {"coverage_gap", "source_unavailable"} else "responsibility" if kind.startswith("missing_") else "trust",
            "owner": "本项目迁移统筹",
            "next_action": "按原来源核对并提交有依据的当前判断修订",
            "trigger": "source_refresh_or_review",
            "state": "open",
        }

    for s in sources.values():
        if not store.in_scope(s["project_id"]):
            continue
        if s.get("availability") != "available":
            issue("source_unavailable", s["id"], s.get("error", "原来源待回读"), [s["id"]])
        if s.get("coverage", {}).get("status") in {"partial", "deferred", "needs_extraction"}:
            issue("coverage_gap", s["id"], s.get("coverage", {}).get("reason", "来源剩余范围待提取"), [s["id"]])
    for entity in store.rows("history_entities") + store.rows("history_projects"):
        if not store.in_scope(entity.get("project_id", entity["id"])):
            continue
        current = entity.get("current", {})
        for key in ("owner", "next_action", "trigger"):
            if not current.get(key):
                issue("missing_" + key, entity["id"], "当前记录的" + {"owner": "负责人", "next_action": "下一动作", "trigger": "重看触发"}[key] + "待核对", entity["based_on"])
        values = {}
        for ref in entity["based_on"]:
            fact = store.get("history_facts", ref)
            source = sources[fact["source_id"]]
            try:
                original = select(store.blob(source["id"], source["head_digest"]), fact["selector"])
                matches = canonical(original) == canonical(fact["original_value"])
            except (InputError, KeyError, IndexError, ValueError, OSError):
                matches = False
            if not matches:
                issue("stale_basis", entity["id"], "当前来源内容已变化，保留上次判断待核对", [ref, source["id"]])
            if fact.get("temporal_role") == "current":
                values.setdefault(fact["field"], {}).setdefault(canonical(fact["value"]), []).append(ref)
            for evidence in fact.get("evidence", []):
                path = evidence.get("path")
                if path:
                    try:
                        p = store.safe_source(path)
                        if not p.is_file() or (evidence.get("sha256") and file_digest(p) != evidence["sha256"]):
                            issue("evidence_unavailable", entity["id"], "证据缺失或字节变化，原历史结论保留", [ref, path])
                    except (OSError, InputError):
                        issue("evidence_unavailable", entity["id"], "证据路径需核对", [ref, path])
        for field, candidates in values.items():
            if len(candidates) > 1:
                issue("conflicting_basis", entity["id"], "当前依据对" + field + "有不同断言", [x for refs in candidates.values() for x in refs])
    prior = {x["id"]: x for x in store.rows("history_issues")}
    changes = {"issues_opened": 0, "issues_resolved": 0, "issues_updated": 0}
    for key, item in desired.items():
        old = prior.get(key)
        if old and old.get("state") == "open":
            if any(old.get(k) != v for k, v in item.items()):
                previous = old.get("message")
                old.update(item)
                old.setdefault("transitions", []).append({"state": "open", "at": now(), "kind": "details_updated", "previous_message": previous})
                store.put("history_issues", key, old)
                changes["issues_updated"] += 1
            continue
        item["first_seen_at"] = old.get("first_seen_at", now()) if old else now()
        item["transitions"] = (old.get("transitions", []) if old else []) + [{"state": "open", "at": now()}]
        store.put("history_issues", key, item)
        changes["issues_opened"] += 1
    for key, item in prior.items():
        if not store.in_scope(store.issue_project(item)):
            continue
        if key not in desired and item["state"] == "open":
            item["state"] = "resolved"
            item.setdefault("transitions", []).append({"state": "resolved", "at": now()})
            store.put("history_issues", key, item)
            changes["issues_resolved"] += 1
    return changes


def validate_dependencies(store):
    entities = {x["id"]: x for x in store.rows("history_entities")}
    graph = {key: [] for key in entities}
    for item in entities.values():
        if item.get("parent_id"):
            parent = entities.get(item["parent_id"])
            if not parent or parent["project_id"] != item["project_id"]:
                fail("parent_scope", "Use a parent within the same imported project")
        for edge in item.get("dependencies", []):
            target = edge.get("producer")
            if target not in entities:
                fail("dependency_missing", str(target))
            if edge.get("gate") not in {"submitted", "review_passed", "criterion_passed", "adoption_verified", "decision"}:
                fail("dependency_gate", "Declare the required producer gate")
            if not edge.get("source_refs") or any(not store.get("history_sources", x) for x in edge["source_refs"]):
                fail("dependency_basis", "Reference the source of each dependency")
            graph[item["id"]].append(target)
    seen, active = set(), []

    def walk(key):
        if key in active:
            fail("dependency_cycle", " -> ".join(active + [key]))
        if key in seen:
            return
        active.append(key)
        for target in graph[key]:
            walk(target)
        active.pop()
        seen.add(key)

    for key in graph:
        walk(key)
    for key in entities:
        trail, current = [], key
        while current:
            if current in trail:
                fail("parent_cycle", " -> ".join(trail + [current]))
            trail.append(current)
            current = entities[current].get("parent_id")


def collect_sync(store, source_ids=None):
    store._scope_loaded = False
    folder = store.root / "history/incoming"
    folder.mkdir(parents=True, exist_ok=True)
    observations = []
    for source in store.rows("history_sources"):
        if source_ids and source["id"] not in source_ids:
            continue
        if not store.in_scope(source["project_id"]):
            if source_ids:
                fail("project_scope", "Requested source is retained outside this migration scope")
            continue
        stamp = now()
        try:
            if source["kind"] == "file":
                p = store.safe_source(source["locator"])
                before = p.stat()
                if before.st_size > 2 * 1024 * 1024:
                    fail("source_too_large", str(p))
                raw = p.read_bytes()
                after = p.stat()
                if (before.st_size, before.st_mtime_ns) != (after.st_size, after.st_mtime_ns):
                    fail("source_changed", "Retry a stable source read")
            elif source["kind"] == "http":
                if store.http_fetcher is None:
                    fail("source_scope", "Configure an HTTP source fetcher for local health polling")
                if store.allowed_http_sources and source["locator"] not in store.allowed_http_sources:
                    fail("source_scope", "Registered local health only")
                raw = store.http_fetcher(source["locator"], max_bytes=2 * 1024 * 1024)
            else:
                fail("connector_refresh", "Refresh this selected thread range through the connected thread tool")
            version = hashlib.sha256(raw).hexdigest()
            path = folder / (version + ".blob")
            if not path.exists():
                with path.open("xb") as stream:
                    stream.write(raw)
            observations.append({"source_id": source["id"], "snapshot_path": str(path), "sha256": version, "observed_at": stamp, "checked_at": stamp, "collection_status": "available"})
        except (OSError, ValueError, InputError) as error:
            observations.append({"source_id": source["id"], "error": getattr(error, "error_code", type(error).__name__) + ": " + str(error), "checked_at": stamp})
    return observations
