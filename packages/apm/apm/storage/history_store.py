"""Source snapshots, immutable historical assertions, and explicit current judgments."""

from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import sqlite3

from ..domain.errors import canonical, digest, fail, file_digest, now, timestamp
from .files import read_json
from .history_reconcile import collect_sync, observation_time, older_observation, reconcile_issues, select, validate_dependencies
from .ledger import Runtime

HISTORY_SCHEMA = 1


def _default_source_roots(ledger_root, runtime):
    resolved = Path(ledger_root).resolve()
    roots = [resolved, resolved.parent]
    for parent in resolved.parents:
        if parent.name.casefold() in {"a0", "history-sync-1", "project-manager-r1"} and parent.parent != parent:
            roots.append(parent.parent)
    config = read_json(resolved / "config.json") or {}
    for item in config.get("source_roots", []):
        roots.append(Path(item))
    env_roots = os.environ.get("APM_SOURCE_ROOTS", "")
    for item in env_roots.split(os.pathsep):
        if item.strip():
            roots.append(Path(item.strip()))
    for scope in runtime.registered_projects():
        roots.append(Path(scope["write_root"]))
        roots.append(Path(scope["evidence_root"]))
    for (raw,) in runtime.db.execute("SELECT payload FROM changes"):
        change = json.loads(raw)
        if change.get("write_root"):
            roots.append(Path(change["write_root"]))
        if change.get("evidence_root"):
            roots.append(Path(change["evidence_root"]))
    return list(dict.fromkeys(p.resolve() for p in roots))


class History:
    def __init__(self, root, initialize=False, *, allowed_source_roots=None, allowed_http_sources=None, allowed_thread_schemes=None, http_fetcher=None):
        self.runtime = Runtime(root)
        self.db = self.runtime.db
        self.root = Path(root).resolve()
        cfg = read_json(self.root / "config.json") or {}
        self.allowed_source_roots = (
            [Path(p).resolve() for p in allowed_source_roots]
            if allowed_source_roots is not None
            else _default_source_roots(self.root, self.runtime)
        )
        self.allowed_http_sources = set(allowed_http_sources if allowed_http_sources is not None else cfg.get("allowed_http_sources", []))
        self.allowed_thread_schemes = tuple(allowed_thread_schemes if allowed_thread_schemes is not None else cfg.get("allowed_thread_schemes", ["threads://", "session://"]))
        self.http_fetcher = http_fetcher
        if initialize:
            present = self.db.execute("SELECT 1 FROM sqlite_master WHERE name='history_meta'").fetchone()
            if not present:
                folder = self.root / "history/backups"
                folder.mkdir(parents=True, exist_ok=True)
                backup = sqlite3.connect(folder / (datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%f") + ".sqlite3"))
                self.db.backup(backup)
                backup.close()
                self.db.executescript(
                    """BEGIN IMMEDIATE;
                    CREATE TABLE history_meta(version INTEGER NOT NULL);
                    INSERT INTO history_meta VALUES(1);
                    CREATE TABLE history_sources(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
                    CREATE TABLE history_versions(source_id TEXT,digest TEXT,payload TEXT NOT NULL,PRIMARY KEY(source_id,digest));
                    CREATE TABLE history_facts(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
                    CREATE TABLE history_projects(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
                    CREATE TABLE history_entities(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
                    CREATE TABLE history_revisions(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
                    CREATE TABLE history_issues(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
                    CREATE TABLE history_sync_runs(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
                    CREATE TABLE history_batches(id TEXT PRIMARY KEY,payload TEXT NOT NULL);
                    COMMIT;"""
                )
        installed = self.db.execute("SELECT 1 FROM sqlite_master WHERE name='history_meta'").fetchone()
        if not installed or self.db.execute("SELECT version FROM history_meta").fetchone()[0] != HISTORY_SCHEMA:
            self.close()
            fail("history_schema_missing", "Install the history extension after backing up the target ledger")

    def close(self):
        self.runtime.close()

    def safe_source(self, path):
        resolved = Path(path).resolve()
        if not any(resolved.is_relative_to(root) for root in self.allowed_source_roots):
            fail("source_scope", "Select a registered project or evidence source path")
        return resolved

    def rows(self, table):
        return [json.loads(x[0]) for x in self.db.execute("SELECT payload FROM " + table + " ORDER BY id")]

    def get(self, table, key):
        row = self.db.execute("SELECT payload FROM " + table + " WHERE id=?", (key,)).fetchone()
        return json.loads(row[0]) if row else None

    def put(self, table, key, value):
        self.db.execute("INSERT INTO " + table + " VALUES(?,?) ON CONFLICT(id) DO UPDATE SET payload=excluded.payload", (key, canonical(value)))

    def scope(self):
        if getattr(self, "_scope_loaded", False):
            return self._scope_value
        records = [x for x in self.rows("history_batches") if x.get("kind") == "scope"]
        self._scope_value = max(records, key=lambda x: x["adopted_at"]) if records else None
        self._scope_loaded = True
        return self._scope_value

    def in_scope(self, project_id):
        scope = self.scope()
        return not scope or project_id in {x["id"] for x in scope["projects"]}

    def issue_project(self, issue):
        key = issue["entity_id"]
        source = self.get("history_sources", key)
        entity = self.get("history_entities", key)
        return source["project_id"] if source else entity["project_id"] if entity else key

    def blob(self, source_id, version):
        row = self.db.execute("SELECT payload FROM history_versions WHERE source_id=? AND digest=?", (source_id, version)).fetchone()
        if not row:
            fail("source_version_missing", source_id + ":" + version)
        path = self.root / json.loads(row[0])["blob"]
        raw = path.read_bytes()
        if hashlib.sha256(raw).hexdigest() != version:
            fail("source_blob_changed", str(path))
        return raw

    def prepare_source(self, source):
        if not isinstance(source.get("id"), str) or not source["id"].strip():
            fail("source_invalid", "Source requires a stable ID")
        if source.get("kind") not in {"file", "http", "thread"}:
            fail("source_kind", "Use file, local health or connector snapshot")
        if source.get("kind") == "file":
            self.safe_source(source["locator"])
        if source.get("kind") == "http":
            if self.allowed_http_sources and source.get("locator") not in self.allowed_http_sources:
                fail("source_scope", "Use a registered local read-only health endpoint")
            if not self.allowed_http_sources and not str(source.get("locator", "")).startswith("http://127.0.0.1:"):
                fail("source_scope", "Use a registered local read-only health endpoint")
        if source.get("kind") == "thread":
            locator = str(source.get("locator", ""))
            if "://" not in locator or not locator.split("://", 1)[1]:
                fail("source_scope", "Use an explicit thread or session URI reference")
        if source.get("collection_status") in {"unavailable", "deferred"}:
            return {**source, "observed_at": timestamp(source["observed_at"])}, None
        path = self.safe_source(source["snapshot_path"])
        if path.stat().st_size > 2 * 1024 * 1024:
            fail("source_too_large", str(path))
        raw = path.read_bytes()
        actual = hashlib.sha256(raw).hexdigest()
        if actual != source["sha256"]:
            fail("source_changed", str(path))
        source = {**source, "observed_at": timestamp(source["observed_at"])}
        blob = Path("history/snapshots") / (actual + ".blob")
        target = self.root / blob
        target.parent.mkdir(parents=True, exist_ok=True)
        if target.exists():
            if file_digest(target) != actual:
                fail("source_blob_changed", str(target))
        else:
            with target.open("xb") as stream:
                stream.write(raw)
        source["blob"] = blob.as_posix()
        return source, raw

    def project(self, table, value, facts, stats):
        value = dict(value)
        if not value.get("id") or not value.get("title"):
            fail("projection_invalid", "Projection requires ID and title")
        value["assessed_at"] = timestamp(value["assessed_at"])
        value["based_on"] = [facts.get(x, x) for x in value.get("based_on", [])]
        if not value["based_on"] or any(not self.get("history_facts", x) for x in value["based_on"]):
            fail("basis_missing", value["id"])
        for control in value.get("current", {}).get("scope_controls", []):
            basis = facts.get(control.get("basis"), control.get("basis"))
            if not self.get("history_facts", basis):
                fail("basis_missing", "Pause scope requires a persistent fact reference")
            control["basis"] = basis
        prior = self.get(table, value["id"])
        for ref in value["based_on"]:
            fact = self.get("history_facts", ref)
            source = self.get("history_sources", fact["source_id"])
            if source["project_id"] != value.get("project_id", value["id"]) and not value.get("basis_scope_reason"):
                fail("basis_scope", "Explain cross-project basis for " + value["id"])
        semantic = {k: v for k, v in value.items() if k not in {"assessed_at", "expected_revision", "revision", "semantic_digest"}}
        signature = digest(semantic)
        if prior and prior["semantic_digest"] == signature:
            stats["projections_unchanged"] += 1
            return
        revision_id = "judgment-" + digest({"table": table, "value": value})
        if prior and value["assessed_at"] < prior["assessed_at"]:
            self.put("history_revisions", revision_id, {"id": revision_id, "target": value["id"], "applied": False, "reason": "older_judgment", "value": value})
            stats["older_judgments_retained"] += 1
            return
        if prior and value.get("expected_revision") != prior["revision"]:
            fail("revision_conflict", value["id"] + ": current judgment revision " + str(prior["revision"]))
        value.pop("expected_revision", None)
        value.update(revision=(prior["revision"] + 1 if prior else 1), semantic_digest=signature)
        self.put("history_revisions", revision_id, {"id": revision_id, "target": value["id"], "applied": True, "value": value})
        self.put(table, value["id"], value)
        stats["projections_applied"] += 1

    def reconcile_issues(self):
        return reconcile_issues(self)

    def validate_dependencies(self):
        return validate_dependencies(self)

    def collect_sync(self, source_ids=None):
        return collect_sync(self, source_ids)

    def apply(self, request):
        operation = request.get("operation_id")
        if not isinstance(operation, str) or not operation.startswith("history:"):
            fail("operation_invalid", "Use a namespaced history: operation ID")
        signature = digest(request)
        self.db.execute("BEGIN IMMEDIATE")
        self._scope_loaded = False
        try:
            prior = self.db.execute("SELECT request_hash,result FROM receipts WHERE id=?", (operation,)).fetchone()
            if prior:
                if prior[0] != signature:
                    fail("idempotency_conflict", "Use the original history request with this operation ID")
                self.db.rollback()
                return json.loads(prior[1])
            stats = {"sources_added": 0, "source_versions_added": 0, "facts_added": 0, "facts_reused": 0, "projections_applied": 0, "projections_unchanged": 0, "older_judgments_retained": 0}
            if request["action"] == "import":
                self._apply_import(operation, request["manifest"], stats)
            elif request["action"] == "sync":
                self._apply_sync(operation, request, stats)
            elif request["action"] == "scope":
                self._apply_scope(operation, request)
            else:
                fail("action_invalid", "Use history import or sync")
            self.validate_dependencies()
            stats.update(self.reconcile_issues())
            result = {"ok": True, "operation_id": operation, **stats}
            self.db.execute("INSERT INTO events(id,kind,payload,created_at) VALUES(?,?,?,?)", (operation, "history." + request["action"], canonical({"request": {"action": request["action"], "batch_id": request.get("manifest", {}).get("batch_id")}, "result": result}), now()))
            self.db.execute("INSERT INTO receipts VALUES(?,?,?)", (operation, signature, canonical(result)))
            self.db.commit()
            return result
        except BaseException:
            self.db.rollback()
            raise

    def _apply_import(self, operation, manifest, stats):
        if manifest.get("schema") != 1:
            fail("manifest_schema", "Select history manifest schema 1")
        for source in manifest.get("sources", []):
            if not self.in_scope(source["project_id"]):
                fail("project_scope", "Source retained outside this migration scope: " + source["id"])
        for value in manifest.get("projects", []) + manifest.get("entities", []):
            if not self.in_scope(value.get("project_id", value["id"])):
                fail("project_scope", "Project retained outside this migration scope")
        for fact in manifest.get("facts", []):
            source = next((x for x in manifest.get("sources", []) if x["id"] == fact["source_id"]), None) or self.get("history_sources", fact["source_id"])
            if source and not self.in_scope(source["project_id"]):
                fail("project_scope", "Historical basis is outside this active migration scope")
        self.put("history_batches", operation, {"id": operation, "manifest": manifest, "at": now()})
        for raw_source in manifest.get("sources", []):
            source, raw = self.prepare_source(raw_source)
            old = self.get("history_sources", source["id"])
            if old and any(old[k] != source[k] for k in ("locator", "kind", "project_id")):
                fail("source_identity_conflict", source["id"])
            if raw is None:
                if older_observation(source, old):
                    continue
                if old and old.get("head_digest"):
                    old.update(availability=source["collection_status"], coverage=source["coverage"], checked_at=observation_time(source))
                    if source.get("error"):
                        old["error"] = source["error"]
                    else:
                        old.pop("error", None)
                    self.put("history_sources", old["id"], old)
                else:
                    self.put("history_sources", source["id"], {**source, "head_digest": None, "availability": source["collection_status"]})
                if not old:
                    stats["sources_added"] += 1
                continue
            if not self.db.execute("SELECT 1 FROM history_versions WHERE source_id=? AND digest=?", (source["id"], source["sha256"])).fetchone():
                self.db.execute("INSERT INTO history_versions VALUES(?,?,?)", (source["id"], source["sha256"], canonical(source)))
                stats["source_versions_added"] += 1
            if not old:
                stats["sources_added"] += 1
            if older_observation(source, old):
                continue
            self.put("history_sources", source["id"], {**source, "head_digest": source["sha256"], "availability": "available"})
        aliases = {}
        for raw_fact in manifest.get("facts", []):
            if raw_fact["id"] in aliases:
                fail("fact_alias_conflict", raw_fact["id"])
            fact = {k: v for k, v in raw_fact.items() if k != "id"}
            source = self.get("history_sources", fact["source_id"])
            if not source:
                fail("source_missing", fact["source_id"])
            if canonical(select(self.blob(source["id"], fact["source_sha256"]), fact["selector"])) != canonical(fact["original_value"]):
                fail("selector_mismatch", raw_fact["id"])
            if fact.get("temporal_role") not in {"historical", "current"}:
                fail("fact_invalid", "Declare historical or current assertion")
            if fact.get("occurred_at"):
                fact["occurred_at"] = timestamp(fact["occurred_at"])
            key = "fact-" + digest(fact)
            aliases[raw_fact["id"]] = key
            if self.get("history_facts", key):
                stats["facts_reused"] += 1
            else:
                self.put("history_facts", key, {"id": key, **fact})
                stats["facts_added"] += 1
        for project in manifest.get("projects", []):
            self.project("history_projects", project, aliases, stats)
        for entity in manifest.get("entities", []):
            self.project("history_entities", entity, aliases, stats)

    def _apply_sync(self, operation, request, stats):
        observations = request["observations"] if "observations" in request else self.collect_sync(request.get("source_ids"))
        self.put("history_sync_runs", operation, {"id": operation, "request": request, "observations": observations, "at": now()})
        for item in observations:
            old = self.get("history_sources", item["source_id"])
            if not old:
                fail("source_missing", item["source_id"])
            if not self.in_scope(old["project_id"]):
                fail("project_scope", "Source is retained outside the active migration scope")
            if item.get("error"):
                if older_observation(item, old):
                    continue
                old.update(availability="unavailable", error=item["error"], checked_at=timestamp(item["checked_at"]))
                self.put("history_sources", old["id"], old)
                continue
            source, _ = self.prepare_source({**old, **item, "id": old["id"]})
            if not self.db.execute("SELECT 1 FROM history_versions WHERE source_id=? AND digest=?", (old["id"], source["sha256"])).fetchone():
                self.db.execute("INSERT INTO history_versions VALUES(?,?,?)", (old["id"], source["sha256"], canonical(source)))
                stats["source_versions_added"] += 1
            if older_observation(item, old):
                continue
            if old["head_digest"] != source["sha256"]:
                source["coverage"] = {**source.get("coverage", {}), "status": "needs_extraction", "reason": "新增来源版本待核对与提取；历史事实保留"}
            source.update(head_digest=source["sha256"], availability="available")
            source.pop("error", None)
            self.put("history_sources", old["id"], source)

    def _apply_scope(self, operation, request):
        projects = request.get("projects", [])
        if not projects or len({x["id"] for x in projects}) != len(projects):
            fail("scope_invalid", "Declare unique active project identities")
        for project in projects:
            if not self.safe_source(project["root"]).is_dir():
                fail("scope_root_missing", project["id"])
        if not request.get("source_ref"):
            fail("scope_basis_missing", "Preserve the human scope decision")
        previous = self.scope()
        if previous and request.get("expected_scope_id") != previous["id"]:
            fail("revision_conflict", "Read the current migration scope first")
        record = {"id": operation, "kind": "scope", "projects": projects, "source_ref": request["source_ref"], "adopted_at": now(), "previous_scope": previous["id"] if previous else None}
        self.put("history_batches", operation, record)
        self._scope_loaded = False

    def overview(self, include_out_of_scope=False):
        self.db.execute("BEGIN")
        self._scope_loaded = False
        try:
            result = {
                "schema": HISTORY_SCHEMA,
                "projects": self.rows("history_projects"),
                "entities": self.rows("history_entities"),
                "sources": self.rows("history_sources"),
                "issues": self.rows("history_issues"),
                "facts_count": self.db.execute("SELECT count(*) FROM history_facts").fetchone()[0],
                "cursor": self.db.execute("SELECT coalesce(max(sequence),0) FROM events").fetchone()[0],
            }
            result["scope"] = self.scope()
            roots = {x["id"]: x for x in (result["scope"] or {}).get("projects", [])}
            outside = {}
            for table in ("projects", "entities", "sources"):
                for x in result[table]:
                    x["scope_status"] = "active" if self.in_scope(x.get("project_id", x["id"])) else "out_of_scope_retained"
                outside[table] = sum(x["scope_status"] != "active" for x in result[table])
                if not include_out_of_scope:
                    result[table] = [x for x in result[table] if x["scope_status"] == "active"]
            for project in result["projects"]:
                if project["id"] in roots:
                    project.update(root=roots[project["id"]]["root"], authority_entry=roots[project["id"]].get("authority"), coordinator=roots[project["id"]].get("coordinator"))
            for issue in result["issues"]:
                issue["project_id"] = self.issue_project(issue)
                issue["scope_status"] = "active" if self.in_scope(issue["project_id"]) else "out_of_scope_retained"
            if not include_out_of_scope:
                result["issues"] = [x for x in result["issues"] if x["scope_status"] == "active"]
            all_facts = self.rows("history_facts")
            result["facts_count"] = sum(include_out_of_scope or self.in_scope(self.get("history_sources", x["source_id"])["project_id"]) for x in all_facts)
            result["retained_out_of_scope"] = outside
            result["coverage"] = {
                "inventory_sources": len(result["sources"]),
                "global_denominator": "unknown",
                "by_status": {s: sum(x.get("coverage", {}).get("status") == s for x in result["sources"]) for s in ("complete", "partial", "deferred", "needs_extraction")},
                "description": "本批登记来源的提取覆盖；项目全历史继续盘点",
            }
            for entity in result["entities"] + result["projects"]:
                issues = [x for x in result["issues"] if x["state"] == "open" and x["entity_id"] == entity["id"]]
                entity["review_issues"] = [x["id"] for x in issues]
                entity["freshness"] = "needs_review" if any(x.get("category") == "trust" for x in issues) else "basis_checked_at_last_sync"
                entity["responsibility_status"] = "needs_assignment" if any(x.get("category") == "responsibility" for x in issues) else "recorded"
            self.db.commit()
            return result
        except BaseException:
            self.db.rollback()
            raise

    def detail(self, key):
        self._scope_loaded = False
        entity = self.get("history_entities", key) or self.get("history_projects", key)
        if not entity:
            fail("not_found", key)
        entity["scope_status"] = "active" if self.in_scope(entity.get("project_id", entity["id"])) else "out_of_scope_retained"
        facts = [self.get("history_facts", x) for x in entity["based_on"]]
        related = [x for x in self.rows("history_facts") if x.get("entity_id") == key]
        return {"entity": entity, "basis": facts, "history": related, "judgment_revisions": [x for x in self.rows("history_revisions") if x["target"] == key], "issues": [x for x in self.rows("history_issues") if x["entity_id"] == key and x["state"] == "open"]}

    def source_detail(self, key, version=None, fact_id=None):
        self._scope_loaded = False
        source = self.get("history_sources", key)
        if not source:
            fail("not_found", key)
        source["scope_status"] = "active" if self.in_scope(source["project_id"]) else "out_of_scope_retained"
        versions = [json.loads(x[0]) for x in self.db.execute("SELECT payload FROM history_versions WHERE source_id=?", (key,))]
        fact = self.get("history_facts", fact_id) if fact_id else None
        if fact_id and (not fact or fact["source_id"] != key):
            fail("basis_scope", "Select a fact from this source")
        if fact and version and version != fact["source_sha256"]:
            fail("basis_scope", "Use the exact snapshot referenced by this fact")
        version = fact["source_sha256"] if fact else version or source.get("head_digest")
        raw = self.blob(key, version) if version else b""
        preview = raw.decode("utf-8-sig")
        if fact:
            preview = select(raw, fact["selector"])
            preview = preview if isinstance(preview, str) else json.dumps(preview, ensure_ascii=False, indent=2)
        cursor = None
        if source["kind"] == "thread" and raw:
            data = json.loads(raw)
            cursor = data.get("coverage") or {"turn_id": data.get("turn_id"), "range": "固定原始turn切片"}
        return {"source": source, "versions": versions, "selected_version": version, "selected_fact": fact_id, "selector": fact.get("selector") if fact else None, "preview_mode": "exact_selector" if fact else "source_start", "preview": preview[:4096], "preview_truncated": len(preview) > 4096, "connector_cursor": cursor, "facts": [x for x in self.rows("history_facts") if x["source_id"] == key]}
