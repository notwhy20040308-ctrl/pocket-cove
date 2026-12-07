"""Legacy Codex CLI queue delivery, reconciliation, and native item scanning."""

from datetime import datetime, timezone
import json
import os
import queue
import re
import subprocess
import time

from ...domain.errors import digest, fail, now
from ...domain.handoff import action_prompt, stage_obsolete, tool_capture_scope
from ...domain.views.presentation import notification_in_input, notification_matches
from ...storage.files import write_json
from ...storage.ledger import Runtime
from ...storage.sync_store import allocate_delivery_reference, has_pending_prerequisites, installed, registrations, save_delivery


def _reader_factory():
    from ... import native_reader as shim

    return shim.NativeReader


def consume_native(runtime, pending, item, timing=None):
    if item.get("id") != pending["tool_use_id"] or item.get("type") not in {"commandExecution", "fileChange", "mcpToolCall"}:
        fail("native_item_scope", "Use the exact registered command item")
    status = item.get("status")
    if status not in {"completed", "failed", "declined", "inProgress"}:
        fail("native_item_status", "Read the native command lifecycle status")
    code = item.get("exitCode")
    tool = "Bash" if item["type"] == "commandExecution" else "apply_patch" if item["type"] == "fileChange" else f"mcp__{item['server']}__{item['tool']}"
    result = item.get("result") or {}
    failed = status in {"failed", "declined"} or (isinstance(code, int) and code != 0) or bool(item.get("error")) or (isinstance(result, dict) and result.get("isError"))
    fact_status = "running" if status == "inProgress" else "failed" if failed else "recorded" if tool == "Bash" and code is None else "completed"
    fact = {
        "status": fact_status,
        "exit_code": code,
        "process_session_id": item.get("processId"),
        "tool": tool,
        "summary": tool + " " + fact_status + (f" (exit {code})" if code is not None else ""),
    }
    native = {"thread_id": pending["identity"]["session"], "turn_id": pending["turn_id"], "item": item}
    if timing is not None:
        native["timing"] = {k: timing.get(k) for k in ("startedAtMs", "completedAtMs")}
    path = write_json(runtime.root / "sync/native" / (digest(native) + ".json"), native, immutable=True)
    occurred_ms = (timing or {}).get("completedAtMs") or (timing or {}).get("startedAtMs") or item.get("completedAtMs") or item.get("startedAtMs")
    runtime.apply(
        {
            "operation_id": "native-" + digest(native),
            "action": "session_observation" if pending.get("capture_scope") == "session" else "observe",
            "identity": pending["identity"],
            "run_id": pending["run_id"],
            "observation": {
                "event": "NativeToolCompletion",
                "execution_fact": True,
                "tool_name": tool,
                "tool_use_id": item["id"],
                "turn_id": pending["turn_id"],
                "executor_identity": pending["identity"],
                "tool_fact": fact,
                "raw_ref": str(path),
                "payload_sha256": digest(native),
                "source_kind": "native_persisted_item",
                "business_scope": pending.get("capture_scope", "task"),
                "execution_workspace": item.get("cwd"),
                "occurred_at": datetime.fromtimestamp(occurred_ms / 1000, timezone.utc).isoformat() if occurred_ms else None,
            },
        }
    )
    pending.update(kind="native_tool", status="pending" if status == "inProgress" else "completed", completed_at=now() if status != "inProgress" else None, native_ref=str(path))
    pending.pop("last_error", None)
    runtime.db.execute("BEGIN IMMEDIATE")
    runtime.put("sync_cursors", pending)
    runtime.db.commit()
    return fact


def scan_registered(root, reader, limit=50, *, monotonic=time.monotonic):
    runtime = Runtime(root)
    captured = []
    deadline = monotonic() + 5
    try:
        rows = registrations(runtime)
        sessions = sorted({x["identity"]["session"] for x in rows if x["enabled"]})
        rotation = runtime.db.execute("SELECT payload FROM sync_cursors WHERE id='native-rotation'").fetchone()
        after = json.loads(rotation[0]).get("after") if rotation else None
        if after in sessions:
            index = sessions.index(after) + 1
            sessions = sessions[index:] + sessions[:index]
        for session in sessions:
            if monotonic() >= deadline:
                break
            assignments = sorted([x for x in rows if x["identity"]["session"] == session], key=lambda x: x["registered_at"])
            head_id = "native-head-" + digest(session)
            state_row = runtime.db.execute("SELECT payload FROM sync_cursors WHERE id=?", (head_id,)).fetchone()
            state = json.loads(state_row[0]) if state_row else {"id": head_id, "kind": "native_head", "cursor": None}
            try:
                turns = reader.request("thread/turns/list", {"threadId": session, "limit": 5, "sortDirection": "desc", "itemsView": "notLoaded", "cursor": state.get("cursor")})
                reached, complete = False, False
                for turn in turns["data"]:
                    if monotonic() >= deadline or len(captured) >= limit:
                        complete = False
                        break
                    ended = turn.get("completedAt")
                    earliest = datetime.fromisoformat(assignments[0]["registered_at"].replace("Z", "+00:00")).timestamp()
                    if isinstance(ended, (int, float)) and ended < earliest:
                        complete = True
                        reached = True
                        break
                    complete, count = scan_turn(runtime, reader, assignments, turn, limit - len(captured))
                    captured.extend(count)
                    if not complete:
                        break
                    if turn["id"] == state.get("last_head"):
                        reached = True
                        break
                else:
                    complete = True
                if turns["data"] and state.get("cursor") is None:
                    state.setdefault("new_head", turns["data"][0]["id"])
                if complete:
                    state["cursor"] = None if reached else turns.get("nextCursor")
                    if state["cursor"] is None:
                        state["last_head"] = state.pop("new_head", state.get("last_head"))
                state.pop("last_error", None)
            except (OSError, ValueError, queue.Empty) as error:
                state["last_error"] = str(error)
            runtime.db.execute("BEGIN IMMEDIATE")
            runtime.put("sync_cursors", state)
            runtime.put("sync_cursors", {"id": "native-rotation", "after": session})
            runtime.db.commit()
            if len(captured) >= limit:
                break
        return captured
    finally:
        runtime.close()


def scan_turn(runtime, reader, assignments, turn, remaining):
    if remaining <= 0:
        return False, []
    session = assignments[-1]["identity"]["session"]
    key = "native-scan-" + digest({"session": session, "turn": turn["id"]})
    existing = runtime.db.execute("SELECT payload FROM sync_cursors WHERE id=?", (key,)).fetchone()
    state = json.loads(existing[0]) if existing else {"id": key, "kind": "native_scan", "cursor": None, "last_item": None}
    page = reader.request("thread/items/list", {"threadId": session, "turnId": turn["id"], "limit": min(50, remaining), "sortDirection": "desc", "cursor": state.get("cursor")})
    if page["data"] and state.get("cursor") is None:
        state["new_head"] = page["data"][0]["item"]["id"]
    captured, finished = [], False
    for entry in page["data"]:
        item = entry["item"]
        if item["id"] == state.get("last_item"):
            finished = True
            break
        if item["type"] not in {"commandExecution", "fileChange", "mcpToolCall"}:
            continue
        started = entry.get("startedAtMs") or item.get("startedAtMs")
        if not isinstance(started, (int, float)):
            continue
        matching = [
            x
            for x in assignments
            if datetime.fromisoformat(x["registered_at"].replace("Z", "+00:00")).timestamp() * 1000 <= started
            and (not x.get("disabled_at") or started < datetime.fromisoformat(x["disabled_at"].replace("Z", "+00:00")).timestamp() * 1000)
        ]
        if not matching:
            if started < datetime.fromisoformat(assignments[0]["registered_at"].replace("Z", "+00:00")).timestamp() * 1000:
                finished = True
                break
            continue
        assignment = matching[-1]
        capture_scope = tool_capture_scope(assignment, item)
        pending = {
            "id": "native-" + digest({"identity": assignment["identity"], "tool": item["id"]}),
            "identity": assignment["identity"],
            "run_id": assignment["run_id"] if capture_scope == "task" else None,
            "capture_scope": capture_scope,
            "turn_id": turn["id"],
            "tool_use_id": item["id"],
            "raw_hook_ref": None,
            "created_at": now(),
        }
        current = runtime.db.execute("SELECT payload FROM sync_cursors WHERE id=?", (pending["id"],)).fetchone()
        if not current or json.loads(current[0]).get("status") != "completed":
            if current:
                pending = json.loads(current[0])
            captured.append(consume_native(runtime, pending, item, entry))
    finished = finished or not page.get("nextCursor")
    state["cursor"] = None if finished else page["nextCursor"]
    if finished:
        state["last_item"] = state.pop("new_head", state.get("last_item"))
    runtime.db.execute("BEGIN IMMEDIATE")
    runtime.put("sync_cursors", state)
    runtime.db.commit()
    return finished, captured


def read_native(root, reader, limit=20, *, monotonic=time.monotonic):
    runtime = Runtime(root)
    try:
        if not installed(runtime.db):
            return []
        rotation = runtime.db.execute("SELECT payload FROM sync_cursors WHERE id='native-read-rotation'").fetchone()
        position = json.loads(rotation[0]) if rotation else {}
        after = position.get("after_rowid", 0)
        end = position.get("cycle_end_rowid", 0)
        query = """SELECT rowid,payload FROM sync_cursors
            WHERE json_extract(payload,'$.kind')='native_tool' AND json_extract(payload,'$.status')='pending'
            AND rowid>? AND rowid<=? ORDER BY rowid LIMIT ?"""
        rows = runtime.db.execute(query, (after, end, limit)).fetchall()
        if not rows:
            end = runtime.db.execute(
                "SELECT COALESCE(MAX(rowid),0) FROM sync_cursors WHERE json_extract(payload,'$.kind')='native_tool' AND json_extract(payload,'$.status')='pending'"
            ).fetchone()[0]
            rows = runtime.db.execute(query, (0, end, limit)).fetchall()
        result = []
        deadline = monotonic() + 5
        for rowid, payload in rows:
            if monotonic() >= deadline:
                break
            pending = json.loads(payload)
            try:
                response = reader.request("thread/items/read", {"threadId": pending["identity"]["session"], "turnId": pending["turn_id"], "itemIds": [pending["tool_use_id"]]})
                for entry in response["data"]:
                    if entry["turnId"] != pending["turn_id"]:
                        fail("native_turn_scope", "Read the registered execution turn")
                    result.append(consume_native(runtime, pending, entry["item"], entry))
            except (ValueError, OSError, queue.Empty) as error:
                pending["last_error"] = str(error)
                runtime.db.execute("BEGIN IMMEDIATE")
                runtime.put("sync_cursors", pending)
                runtime.db.commit()
            runtime.db.execute("BEGIN IMMEDIATE")
            runtime.put("sync_cursors", {"id": "native-read-rotation", "after_rowid": rowid, "cycle_end_rowid": end})
            runtime.db.commit()
        return result
    finally:
        runtime.close()


def withdraw_obsolete(runtime, item, policy, *, monotonic=time.monotonic):
    if item["status"] == "pending":
        item.update(status="superseded", withdrawal="never_dispatched")
        return save_delivery(runtime, item)
    reader = None
    transport = item.get("transport", {})
    queued_id = re.search(r"^Queued message (\S+) for thread ", transport.get("stdout", ""), re.MULTILINE)
    item["withdraw_attempted_at"] = now()
    try:
        reader = _reader_factory()(policy["codex_cli"], runtime.root / "sync")
        deadline = monotonic() + 5
        cursor = item.get("withdraw_cursor")
        while monotonic() < deadline:
            page = reader.request("thread/queue/list", {"threadId": item["recipient"], "limit": 100, "cursor": cursor})
            match = next(
                (
                    queued
                    for queued in page["data"]
                    if (queued_id is None or queued["id"] == queued_id[1])
                    and any(b.get("type") == "text" and notification_matches(b.get("text", ""), item) for b in queued.get("input", []))
                ),
                None,
            )
            if match:
                current = runtime.get("sync_outbox", item["id"])
                if current["status"] == "acknowledged":
                    return current
                result = reader.request("thread/queue/delete", {"threadId": item["recipient"], "queuedSubmissionId": match["id"]})
                item.update(status="superseded", withdrawal="removed" if result["deleted"] else "not_pending")
                item.pop("withdraw_cursor", None)
                item.pop("withdrawal_error", None)
                break
            cursor = page.get("nextCursor")
            if not cursor:
                item.update(status="superseded", withdrawal="not_pending")
                item.pop("withdraw_cursor", None)
                item.pop("withdrawal_error", None)
                break
            item["withdraw_cursor"] = cursor
    except (OSError, ValueError, queue.Empty) as error:
        item["withdrawal"] = "lookup_pending"
        item["withdrawal_error"] = str(error)
        item.pop("withdraw_cursor", None)
    finally:
        if reader:
            reader.close()
    if item.get("work_receipt") and item["status"] == "superseded":
        item.update(status="acknowledged", acknowledged_at=now(), receipt_ref=item["work_receipt"])
    return save_delivery(runtime, item)


def reconcile_delivery(runtime, item, policy, *, monotonic=time.monotonic):
    reader = None
    try:
        reader = _reader_factory()(policy["codex_cli"], runtime.root / "sync")
        deadline = monotonic() + 5
        cursor = item.get("reconcile_queue_cursor")
        for _ in range(10):
            if monotonic() >= deadline:
                return "queue_scan_pending"
            queue_page = reader.request("thread/queue/list", {"threadId": item["recipient"], "limit": 100, "cursor": cursor})
            if any(notification_in_input(x.get("input", []), item) for x in queue_page["data"]):
                return "found"
            cursor = queue_page.get("nextCursor")
            item["reconcile_queue_cursor"] = cursor
            if not cursor:
                break
        else:
            return "queue_scan_pending"
        cursor = item.get("reconcile_turn_cursor")
        for _ in range(10):
            if monotonic() >= deadline:
                return "history_scan_pending"
            page = reader.request("thread/turns/list", {"threadId": item["recipient"], "limit": 5, "sortDirection": "desc", "itemsView": "full", "cursor": cursor})
            for turn in page["data"]:
                if any(x.get("type") == "userMessage" and notification_in_input(x.get("content", []), item) for x in turn.get("items", [])):
                    return "found"
                started = turn.get("startedAt")
                if isinstance(started, (int, float)) and started <= datetime.fromisoformat(item["created_at"].replace("Z", "+00:00")).timestamp():
                    return "absent"
            cursor = page.get("nextCursor")
            item["reconcile_turn_cursor"] = cursor
            if not cursor:
                return "absent"
        return "history_scan_pending"
    except (OSError, ValueError, queue.Empty) as error:
        return "unavailable: " + str(error)
    finally:
        if reader:
            reader.close()


class LegacyCodexOps:
    def __init__(self, *, reconcile_fn=None, run_fn=None):
        self._reconcile = reconcile_fn or reconcile_delivery
        self._run = run_fn

    def withdraw_obsolete(self, runtime, item, policy):
        return withdraw_obsolete(runtime, item, policy)

    def deliver_legacy_item(self, runtime, item, policy):
        if item["status"] in {"dispatching", "delivery_uncertain"}:
            disposition = self._reconcile(runtime, item, policy)
            if disposition != "absent":
                item.update(status="queued" if disposition == "found" else "delivery_uncertain", reconciliation=disposition)
                item = save_delivery(runtime, item)
                return {"id": item["id"], "status": item["status"]}
        item["status"] = "dispatching"
        item = save_delivery(runtime, item)
        if item["status"] == "acknowledged":
            return None
        change = runtime.get("changes", item["change_id"])
        if stage_obsolete(item, change, has_pending_prerequisites(runtime, change)):
            return None
        if not item.get("reference"):
            item["reference"] = allocate_delivery_reference(runtime, item["id"])
            item = save_delivery(runtime, item)
        message = action_prompt(item, change)
        runner = self._run or subprocess.run
        try:
            completed = runner(
                [policy["codex_cli"], "queue", "--thread", item["recipient"], "--message", message, "--resume"],
                capture_output=True,
                encoding="utf-8",
                timeout=25,
                creationflags=0x08000000 if os.name == "nt" else 0,
            )
            item["transport"] = {
                "exit_code": completed.returncode,
                "stdout": completed.stdout[-2000:],
                "stderr": completed.stderr[-2000:],
                "at": now(),
            }
            item["status"] = "queued" if completed.returncode == 0 else "pending"
        except (OSError, subprocess.TimeoutExpired) as error:
            item.update(status="delivery_uncertain", transport={"error": str(error), "at": now()})
        item = save_delivery(runtime, item)
        return {"id": item["id"], "status": item["status"]}
