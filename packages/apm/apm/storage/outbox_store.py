"""Outbox stage recording, work receipts, dependency unlock queueing, and inbox queries."""

import json

from ..domain.dag import is_dependency_satisfied
from ..domain.errors import digest, now
from ..domain.handoff import OPEN_DELIVERY, WORK_RECEIPT_KINDS, stage_obsolete
from ..domain.views.presentation import allocate_delivery_reference_from, stage_view


def allocate_delivery_reference(runtime, key):
    existing = runtime.db.execute("SELECT id,json_extract(payload,'$.reference') FROM sync_outbox").fetchall()
    return allocate_delivery_reference_from(existing, key)


def has_pending_prerequisites(runtime, change):
    for (raw,) in runtime.db.execute(
        "SELECT payload FROM changes WHERE json_extract(payload,'$.unblocks')=?",
        (change["id"],),
    ).fetchall():
        if not is_dependency_satisfied(json.loads(raw)):
            return True
    for dep_id in change.get("depends_on") or []:
        row = runtime.db.execute("SELECT payload FROM changes WHERE id=?", (dep_id,)).fetchone()
        if row and not is_dependency_satisfied(json.loads(row[0])):
            return True
    return False


def stage_record(runtime, sequence, request, change, action, recipient, *, project=False, prerequisite=None, release=None):
    initiator = (request.get("identity") or {}).get("session") or request.get("initiator_session")
    local = recipient and (
        action in {"record_release", "complete"}
        or (initiator == recipient and action in {"create", "assign", "handoff", "submit", "rework", "unblocked"})
    )
    stage = {key: change.get(key) for key in ("title", "next_action", "state", "receiver", "owner", "candidate_round")}
    if action in {"handoff", "submit"}:
        stage["handoff"] = change.get("handoff")
    if action == "submit" and change.get("submitted_candidate", {}).get("release_ref"):
        stage["release_ref"] = change["submitted_candidate"]["release_ref"]
    if release:
        stage["release"] = release
    if prerequisite:
        stage["prerequisite"] = {key: prerequisite[key] for key in ("id", "title")}
        if (prerequisite.get("submitted_candidate") or {}).get("artifact"):
            stage["prerequisite"]["artifact"] = prerequisite["submitted_candidate"]["artifact"]
    delivery_id = (
        "sync-" + str(sequence)
        if not recipient
        else "stage-"
        + digest(
            {
                "change": change["id"],
                "revision": change["revision"],
                "generation": change["generation"],
                "kind": action,
                "recipient": recipient,
                "release": release,
                **({"prerequisite": prerequisite["id"]} if prerequisite else {}),
            }
        )
    )
    if runtime.db.execute("SELECT 1 FROM sync_outbox WHERE id=?", (delivery_id,)).fetchone():
        return None
    item = {
        "id": delivery_id,
        "sequence": sequence,
        "change_id": change["id"],
        "revision": change["revision"],
        "generation": change["generation"],
        "kind": action,
        "recipient": recipient,
        "initiator_session": initiator,
        "status": "local_recorded" if local else "pending",
        "projection": "pending" if project else "applied",
        "source_operation": request["operation_id"],
        "created_at": now(),
        "stage": stage,
    }
    if recipient:
        item["reference"] = allocate_delivery_reference(runtime, delivery_id)
    if recipient and not local:
        rows = runtime.db.execute(
            """SELECT payload FROM sync_outbox WHERE json_extract(payload,'$.recipient')=?
            AND (json_extract(payload,'$.change_id')=? OR
                 (json_extract(payload,'$.change_id')=? AND json_extract(payload,'$.kind') IN ('submit','handoff')))
            AND json_extract(payload,'$.status') IN ('pending','dispatching','delivery_uncertain','queued')""",
            (recipient, change["id"], prerequisite["id"] if prerequisite else None),
        ).fetchall()
        for (payload,) in rows:
            prior = json.loads(payload)
            prior["superseded_by"] = delivery_id
            if prior["status"] == "pending":
                prior.update(status="superseded", withdrawal="never_dispatched")
            runtime.put("sync_outbox", prior)
    runtime.put("sync_outbox", item)
    return item


def register_work_receipt(runtime, change, request, action):
    actor = (request.get("identity") or {}).get("session") or request.get("initiator_session")
    if not actor or action not in WORK_RECEIPT_KINDS:
        return
    rows = runtime.db.execute(
        """SELECT payload FROM sync_outbox
        WHERE json_extract(payload,'$.change_id')=? AND json_extract(payload,'$.recipient')=?
        AND (json_extract(payload,'$.status') IN ('pending','queued','dispatching','delivery_uncertain')
             OR (json_extract(payload,'$.kind')='unblocked' AND json_extract(payload,'$.status')='local_recorded'))""",
        (change["id"], actor),
    ).fetchall()
    for (payload,) in rows:
        item = json.loads(payload)
        if item["kind"] in WORK_RECEIPT_KINDS[action] and not item.get("superseded_by") and not item.get("work_receipt"):
            item["work_receipt"] = request["operation_id"]
            if item["status"] in {"pending", "local_recorded"}:
                item.update(status="acknowledged", acknowledged_at=now(), receipt_ref=request["operation_id"])
            runtime.put("sync_outbox", item)


def notify_ready_dependency(runtime, sequence, request, downstream):
    if downstream["state"] not in {"ready", "active", "waiting"} or not downstream.get("owner"):
        return False
    prerequisites = [
        json.loads(row[0])
        for row in runtime.db.execute("SELECT payload FROM changes WHERE json_extract(payload,'$.unblocks')=?", (downstream["id"],))
    ]
    seen = {p["id"] for p in prerequisites}
    for dep_id in downstream.get("depends_on") or []:
        if dep_id not in seen:
            row = runtime.db.execute("SELECT payload FROM changes WHERE id=?", (dep_id,)).fetchone()
            if row:
                prerequisites.append(json.loads(row[0]))
                seen.add(dep_id)
    if prerequisites and all(is_dependency_satisfied(task) for task in prerequisites):
        latest = max(prerequisites, key=lambda task: task.get("completed_at") or "")
        stage_record(runtime, sequence, request, downstream, "unblocked", downstream["owner"], prerequisite=latest)
        parent_id = downstream.get("parent_id")
        if parent_id:
            parent_row = runtime.db.execute("SELECT payload FROM changes WHERE id=?", (parent_id,)).fetchone()
            if parent_row:
                parent_owner = json.loads(parent_row[0]).get("owner")
                if parent_owner and parent_owner != downstream["owner"]:
                    stage_record(runtime, sequence, request, downstream, "unblocked", parent_owner, prerequisite=latest)
        return True
    return False


def enqueue(runtime, sequence, request, result):
    from .sync_store import has_history_project, installed, registrations

    if not installed(runtime.db):
        return
    change = result.get("change")
    action = request["action"]
    if action in {"start", "resume"} and result.get("run"):
        change = runtime.get("changes", result["run"]["change_id"])
        register_work_receipt(runtime, change, request, "start")
        if action == "start":
            return
    if not change and result.get("run_id"):
        change = runtime.get("changes", runtime.get("runs", result["run_id"])["change_id"])
    if not change:
        return
    if action in {"register_session", "inbox_ack"}:
        return
    if action != "resume":
        register_work_receipt(runtime, change, request, action)
    regs = [r for r in registrations(runtime) if r["change_id"] == change["id"]]
    owner = next((r["identity"]["session"] for r in regs if r["role"] == "owner" and r["enabled"]), None)
    if action in {"create", "assign"} and request.get("initiator_session") and change["state"] == "ready":
        if change.get("owner") == (result.get("previous_owner") or request["initiator_session"]):
            if not regs:
                return
        else:
            stage_record(runtime, sequence, request, change, action, change.get("owner"), project=bool(regs))
            return
    if action == "complete":
        if change.get("unblocks"):
            notify_ready_dependency(runtime, sequence, request, runtime.get("changes", change["unblocks"]))
        for (raw,) in runtime.db.execute("SELECT payload FROM changes WHERE json_extract(payload,'$.depends_on') IS NOT NULL"):
            downstream = json.loads(raw)
            if change["id"] in (downstream.get("depends_on") or []):
                notify_ready_dependency(runtime, sequence, request, downstream)
    if action == "resume" and not result.get("run"):
        notify_ready_dependency(runtime, sequence, request, change)
    if not regs and action in {"submit", "handoff"} and change.get("receiver"):
        stage_record(runtime, sequence, request, change, action, change["receiver"])
        return
    if not regs:
        return
    observation = result.get("observation", {})
    if observation.get("execution_fact") and observation.get("tool_name") == "Bash" and observation.get("tool_fact", {}).get("status") in {"recorded", "running"}:
        executor = observation.get("executor_identity")
        if executor and request.get("run_id") and observation.get("turn_id") and observation.get("tool_use_id"):
            runtime.put(
                "sync_cursors",
                {
                    "id": "native-" + digest({"identity": executor, "tool": observation["tool_use_id"]}),
                    "kind": "native_tool",
                    "status": "pending",
                    "identity": executor,
                    "run_id": request["run_id"],
                    "turn_id": observation["turn_id"],
                    "tool_use_id": observation["tool_use_id"],
                    "raw_hook_ref": observation["raw_ref"],
                    "created_at": now(),
                },
            )
    recipient = None
    if action in {"submit", "handoff"}:
        recipient = change.get("receiver")
    elif action in {"rework", "pause", "complete", "record_release"}:
        recipient = owner
    elif action == "check_boundary" and result.get("boundary_pending"):
        recipient = owner
    stage_record(runtime, sequence, request, change, action, recipient, project=True, release=result.get("release"))


def save_delivery(runtime, value):
    runtime.db.execute("BEGIN IMMEDIATE")
    current = runtime.get("sync_outbox", value["id"])
    for key in ("superseded_by", "work_receipt"):
        if key in current:
            value[key] = current[key]
    if current["status"] in {"acknowledged", "superseded"}:
        transport = value.get("transport")
        value = {**value, **current}
        if transport is not None:
            value["transport"] = transport
    runtime.put("sync_outbox", value)
    runtime.db.commit()
    return value


def inbox_items(runtime, recipient, actionable=False, *, catalog=None):
    from .sync_store import installed

    if not installed(runtime.db):
        return []
    tasks = [json.loads(row[0]) for row in runtime.db.execute("SELECT payload FROM changes")]
    catalog = {} if catalog is None else catalog
    result = []
    for row in runtime.db.execute(
        "SELECT payload FROM sync_outbox WHERE json_extract(payload,'$.recipient')=? ORDER BY rowid",
        (recipient,),
    ):
        item = json.loads(row[0])
        change = runtime.get("changes", item["change_id"])
        if actionable and (item["status"] not in OPEN_DELIVERY or stage_obsolete(item, change, has_pending_prerequisites(runtime, change))):
            continue
        item["current"] = {k: change.get(k) for k in ("id", "revision", "generation", "state", "next_action", "handoff")}
        item["readable"] = stage_view(item, change, catalog, tasks, actionable=actionable)
        result.append(item)
    return result
