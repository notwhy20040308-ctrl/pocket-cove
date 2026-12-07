"""Platform-agnostic execution hook engine: stable envelopes, write gates, and observation correlation."""

import json
from pathlib import Path
import re
import sqlite3
import uuid

from ..domain.errors import InputError, canonical, contained, digest, realpath
from ..domain.handoff import tool_capture_scope
from ..domain.views.briefing import acceptance
from ..domain.write_scopes import scope_paths
from ..storage.files import cache_binding, read_json, spool, write_json
from ..storage.ledger import Runtime
from ..storage.sync_store import registrations


def tool_fact(payload):
    response = payload.get("tool_response")
    raw = canonical(response)
    parsed = response if isinstance(response, dict) else {}
    code = parsed.get("exit_code")
    session = parsed.get("session_id")
    if code is None:
        match = re.search(r'(?:Process exited with code|[Ee]xit code:|exit_code["\s:]+)\s*(-?\d+)', raw)
        if match:
            code = int(match[1])
    if session is None:
        match = re.search(r'(?:session ID|session_id["\s:]+)\s*([\w-]+)', raw)
        if match:
            session = match[1]
    status = (
        "failed"
        if parsed.get("isError") or (isinstance(code, int) and code != 0)
        else ("completed" if code == 0 or parsed.get("isError") is False else "running" if session is not None else "recorded")
    )
    return {
        "status": status,
        "exit_code": code,
        "process_session_id": session,
        "tool": payload.get("tool_name"),
        "response_sha256": digest(response),
        "summary": f"{payload.get('tool_name')}: {status}" + (f" (exit {code})" if code is not None else ""),
    }


def binding_path(root, identity):
    return Path(root) / "sessions" / (digest(identity) + ".json")


def operation_id(payload, identity):
    if payload.get("tool_use_id"):
        return "hook-" + digest(
            {"identity": identity, "event": payload.get("hook_event_name"), "turn": payload.get("turn_id"), "tool": payload["tool_use_id"]}
        )
    source = {"identity": identity, "event": payload.get("hook_event_name"), "turn": payload.get("turn_id")}
    if payload.get("event_id") is not None:
        source["native_event_id"] = payload["event_id"]
    else:
        source["payload_sha256"] = digest(payload)
    return "hook-" + digest(source)


def denial(reason):
    return {"hookSpecificOutput": {"hookEventName": "PreToolUse", "permissionDecision": "deny", "permissionDecisionReason": reason}}


def patch_paths(payload, workspace):
    tool_input = payload.get("tool_input")
    patch = tool_input.get("command") if isinstance(tool_input, dict) else None
    if not isinstance(patch, str):
        raise InputError("A0 patch gate requires a structured patch command")
    paths = []
    for line in patch.splitlines():
        for prefix in ("*** Add File: ", "*** Update File: ", "*** Delete File: ", "*** Move to: "):
            if line.startswith(prefix):
                raw = Path(line[len(prefix) :].strip())
                paths.append(realpath(str(raw if raw.is_absolute() else Path(workspace) / raw)))
    if not paths:
        raise InputError("A0 patch gate requires explicit file paths")
    return paths


def tool_path(root, identity, tool_id):
    return Path(root) / "tool-bindings" / (digest({"identity": identity, "tool_id": tool_id}) + ".json")


def envelope_path(root, payload, identity):
    return Path(root) / "hook-envelopes" / (digest(operation_id(payload, identity)) + ".json")


def conflict_result(root, payload, identity, error):
    path = write_json(
        Path(root) / "source-conflicts" / (uuid.uuid4().hex + ".json"),
        {
            "payload_sha256": digest(payload),
            "raw_ref": str(Path(root) / "observations" / (digest(payload) + ".json")),
            "error": str(error),
            "identity": identity,
        },
    )
    return {"systemMessage": f"A0 source event identity conflict preserved at {path}; inspect original references"}


def alignment_context(change):
    return {
        "source_ref": change.get("source_ref"),
        "authorization": change.get("authorization"),
        "write_root": change.get("write_root"),
        "pause_source": change.get("pause_source"),
        "resume_condition": change.get("resume_condition"),
        "acceptance": acceptance(change),
    }


def context(runtime, run, identity):
    change = runtime.get("changes", run["change_id"])
    assignments = [x for x in registrations(runtime, identity) if x["run_id"] == run["id"]]
    return {
        **alignment_context(change),
        "apm_run": run["id"],
        "identity": identity,
        "change": change["id"],
        "title": change["title"],
        "executor_assignment": assignments[-1] if assignments else None,
        "state": change["state"],
        "run_state": run["state"],
        "next_action": change["next_action"],
        "revision": change["revision"],
        "candidate": change.get("submitted_candidate"),
        "receiver": change.get("receiver"),
        "last_progress_summary": change.get("last_progress_summary"),
        "validation_ref": change.get("validation_ref"),
        "resume": True,
        "detail_command": f'python -m apm.runtime --root "{runtime.root}" show {change["id"]}',
    }


def prepare_observation(root, payload, identity, change_id, capture_scope="task"):
    operation = operation_id(payload, identity)
    target = envelope_path(root, payload, identity)
    existing = read_json(target)
    payload_sha = digest(payload)
    if existing:
        if existing["observation"]["payload_sha256"] != payload_sha:
            error = InputError("Hook event ID reused with different source content")
            error.error_code = "idempotency_conflict"
            raise error
        return existing
    raw_ref = write_json(Path(root) / "observations" / (payload_sha + ".json"), payload, immutable=True)
    event = payload.get("hook_event_name")
    if event == "PostToolUse":
        binding = read_json(tool_path(root, identity, payload.get("tool_use_id")))
    elif payload.get("turn_id"):
        binding = read_json(Path(root) / "turn-bindings" / (digest({"identity": identity, "turn_id": payload["turn_id"]}) + ".json"))
    else:
        binding = None
    if capture_scope == "session":
        binding = None
    observation = {
        "event": event,
        "source": payload.get("source"),
        "tool_name": payload.get("tool_name"),
        "tool_use_id": payload.get("tool_use_id"),
        "turn_id": payload.get("turn_id"),
        "payload_sha256": payload_sha,
        "raw_ref": str(raw_ref),
        "execution_fact": event == "PostToolUse",
        "executor_identity": identity,
    }
    if event == "PostToolUse":
        observation["tool_fact"] = tool_fact(payload)
        process_id = observation["tool_fact"]["process_session_id"]
        if binding and process_id is not None:
            write_json(Path(root) / "process-bindings" / (digest({"identity": identity, "process": str(process_id)}) + ".json"), binding)
    action = "observe" if binding else "unresolved_observation"
    if capture_scope == "session":
        action = "session_observation"
    if not binding and not payload.get("turn_id") and event in {"SessionEnd", "Interrupt", "Stop"}:
        action = "session_observation"
    request = {
        "operation_id": operation,
        "action": action,
        "identity": identity,
        "run_id": binding.get("run_id") if binding else None,
        "change_id": change_id,
        "observation": observation,
    }
    write_json(target, request, immutable=True)
    return request


def registered_capture_scope(root, payload, identity, assignment):
    scope = assignment.get("capture_scope", "task")
    if scope == "session" or payload.get("hook_event_name") not in {"PreToolUse", "PostToolUse"}:
        return scope
    tool_input = payload.get("tool_input") or {}
    tool_input = tool_input if isinstance(tool_input, dict) else {}
    actual = {"cwd": tool_input.get("workdir") or tool_input.get("cwd") or payload.get("cwd")}
    if payload.get("tool_name") == "apply_patch":
        actual = {"changes": [{"path": p} for p in patch_paths(payload, identity["workspace"])]}
    scope = tool_capture_scope(assignment, actual)
    process_id = tool_input.get("session_id")
    if payload.get("tool_name") == "write_stdin" and process_id is not None:
        prior = read_json(Path(root) / "process-bindings" / (digest({"identity": identity, "process": str(process_id)}) + ".json"))
        if prior:
            scope = "task"
    if payload.get("hook_event_name") == "PostToolUse" and read_json(tool_path(root, identity, payload.get("tool_use_id"))):
        scope = "task"
    return scope


def handle(root, payload, provider, instance, change_id=None, registered_only=False):
    identity = {"provider": provider, "instance": instance, "session": payload.get("session_id"), "workspace": realpath(payload.get("cwd"))}
    event = payload.get("hook_event_name")
    runtime = None
    request = None
    scoped = not registered_only
    capture_scope = "task"
    patch_event = event == "PreToolUse" and payload.get("tool_name") == "apply_patch"
    is_patch_gate = patch_event
    try:
        if registered_only:
            cached = read_json(Path(root) / "sync/session-index" / (digest(identity) + ".json"))
            if not cached or cached.get("identity") != identity or not cached.get("enabled"):
                return {}
            capture_scope = registered_capture_scope(root, payload, identity, cached)
            is_patch_gate = patch_event and cached.get("capture_scope") != "session"
            runtime = Runtime(root, timeout=0.15)
            assignments = [r for r in registrations(runtime, identity) if r["enabled"]]
            if not assignments:
                return {}
            assignment = assignments[-1]
            capture_scope = registered_capture_scope(root, payload, identity, assignment)
            is_patch_gate = patch_event and assignment.get("capture_scope") != "session"
            scoped = True
            runtime.close()
            runtime = None
        raw_ref = write_json(Path(root) / "observations" / (digest(payload) + ".json"), payload, immutable=True)
        if event not in {"SessionStart", "PreToolUse", "UserPromptSubmit"}:
            request = prepare_observation(root, payload, identity, change_id, capture_scope)
        elif event == "UserPromptSubmit" and envelope_path(root, payload, identity).exists():
            request = prepare_observation(root, payload, identity, change_id, capture_scope)
        runtime = Runtime(root, timeout=0.15)
        if capture_scope == "session" and not is_patch_gate:
            request = request or prepare_observation(root, payload, identity, change_id, "session")
            runtime.apply(request)
            if event == "SessionStart":
                return {
                    "hookSpecificOutput": {
                        "hookEventName": event,
                        "additionalContext": canonical(
                            {
                                "scope": "session",
                                "identity": identity,
                                "capture": "会话工具事实；业务动作沿明确事项及原授权",
                                "detail_command": "APM.cmd brief --task <明确事项ID> --text",
                            }
                        ),
                    }
                }
            return {}
        if event == "SessionStart":
            try:
                run = runtime.resolve(identity)
            except InputError as error:
                if getattr(error, "error_code", None) != "binding_missing" or not change_id:
                    raise
                change = runtime.get("changes", change_id)
                if change["state"] not in {"ready", "active"} or change.get("active_run_id"):
                    return {
                        "hookSpecificOutput": {
                            "hookEventName": event,
                            "additionalContext": canonical(
                                {
                                    **alignment_context(change),
                                    "title": change["title"],
                                    "revision": change["revision"],
                                    "change": change_id,
                                    "state": change["state"],
                                    "bound": False,
                                    "active_run_id": change.get("active_run_id"),
                                    "next_action": change["next_action"],
                                    "pause_source": change.get("pause_source"),
                                    "candidate": change.get("submitted_candidate"),
                                    "detail_command": f'python -m apm.runtime --root "{runtime.root}" show {change_id}',
                                }
                            ),
                        }
                    }
                run = runtime.apply(
                    {
                        "operation_id": "start-" + operation_id(payload, identity),
                        "action": "start",
                        "change_id": change_id,
                        "expected_revision": change["revision"],
                        "identity": identity,
                        "source_event_ref": str(raw_ref),
                    }
                )["run"]
            cache_binding(root, run)
            return {"hookSpecificOutput": {"hookEventName": event, "additionalContext": canonical(context(runtime, run, identity))}}
        if event == "PreToolUse":
            runtime.db.execute("BEGIN IMMEDIATE")
            turn_binding = read_json(Path(root) / "turn-bindings" / (digest({"identity": identity, "turn_id": payload.get("turn_id")}) + ".json"))
            tool_input = payload.get("tool_input", {})
            process_id = tool_input.get("session_id") if isinstance(tool_input, dict) else None
            process_binding = (
                read_json(Path(root) / "process-bindings" / (digest({"identity": identity, "process": str(process_id)}) + ".json"))
                if process_id is not None
                else None
            )
            binding = process_binding or turn_binding
            run = runtime.resolve(identity, binding["run_id"] if binding else None)
            if is_patch_gate:
                rows = [x for x in registrations(runtime, identity) if x["run_id"] == run["id"]]
                try:
                    change = runtime.assert_active(run)
                except InputError as stale:
                    if (
                        stale.error_code != "run_closed"
                        or process_binding
                        or not turn_binding
                        or run["state"] != "submitted"
                        or runtime.get("changes", run["change_id"])["state"] not in {"waiting", "done"}
                    ):
                        raise
                    successor = runtime.resolve(identity)
                    successors = [
                        x
                        for x in registrations(runtime, identity)
                        if x["run_id"] == successor["id"] and x["enabled"] and x["generation"] == successor["generation"] and x["capture_scope"] == "task"
                    ]
                    if successor["change_id"] == run["change_id"] or not successors:
                        return denial(
                            f"A0: run_closed: Task {run['change_id']} is closed for writes; "
                            "claim the intended task with its adopted project directory"
                        )
                    change = runtime.assert_active(successor)
                    run, rows = successor, successors
                paths = patch_paths(payload, identity["workspace"])
                write_root = rows[-1]["write_root"] if rows else change["write_root"]
                if any(not contained(path, write_root) for path in paths):
                    return denial("A0: patch path is outside the adopted change write root")
                if "write_scope" in change:
                    allowed = scope_paths(change["write_root"], change["write_scope"])
                    if any(not any(contained(path, root_dir) for root_dir in allowed) for path in paths):
                        return denial("A0: patch path is outside the claimed write scope")
            if payload.get("tool_use_id"):
                write_json(
                    tool_path(root, identity, payload["tool_use_id"]),
                    {"run_id": run["id"], "generation": run["generation"], "change_id": run["change_id"]},
                    immutable=True,
                )
            return {"hookSpecificOutput": {"hookEventName": event, "permissionDecision": "allow"}} if is_patch_gate else {}
        if event == "UserPromptSubmit" and request is None:
            run = runtime.resolve(identity)
            if payload.get("turn_id"):
                turn_path = Path(root) / "turn-bindings" / (digest({"identity": identity, "turn_id": payload["turn_id"]}) + ".json")
                if not turn_path.exists():
                    try:
                        write_json(turn_path, {"run_id": run["id"], "generation": run["generation"], "change_id": run["change_id"]}, immutable=True)
                    except InputError as error:
                        if getattr(error, "error_code", None) != "idempotency_conflict":
                            raise
            request = prepare_observation(root, payload, identity, change_id)
        result = runtime.apply(request)
        if event == "Stop" and not payload.get("stop_hook_active"):
            if any(x.get("boundary_required") and x["enabled"] for x in registrations(runtime, identity)):
                prior_interrupt = runtime.db.execute("SELECT payload FROM events WHERE kind='observe' ORDER BY sequence DESC LIMIT 20").fetchall()
                interrupted = any(
                    json.loads(x[0]).get("request", {}).get("observation", {}).get("event") == "Interrupt"
                    and json.loads(x[0])["request"].get("identity") == identity
                    and json.loads(x[0])["request"]["observation"].get("turn_id") == payload.get("turn_id")
                    for x in prior_interrupt
                )
                if not interrupted:
                    checked = runtime.apply({"operation_id": "boundary-" + operation_id(payload, identity), "action": "check_boundary", "identity": identity})
                    if checked["boundary_pending"]:
                        return {
                            "decision": "block",
                            "reason": "APM：本次明确委派的交付仍待补交。请沿原任务提供实际成果引用、已验证范围、阻塞、下一步和接收人，使用handoff或submit保存；缺成果时保留待补交及原责任，沿原授权处理。",
                        }
        if result.get("observation", {}).get("status") == "needs_correlation":
            if runtime.get("unresolved", request["operation_id"])["status"] == "needs_correlation":
                return {"systemMessage": "A0 observation preserved; overview lists correlation action and original reference"}
        return {}
    except (InputError, sqlite3.Error, OSError, ValueError, TypeError) as error:
        if is_patch_gate:
            return denial("A0: " + getattr(error, "error_code", "record_unavailable") + ": " + str(error))
        try:
            if getattr(error, "error_code", None) == "idempotency_conflict":
                return conflict_result(root, payload, identity, error)
            if request is None:
                request = prepare_observation(root, payload, identity, change_id, capture_scope)
            path = spool(root, request)
            write_json(
                Path(root) / "delivery-diagnostics" / (uuid.uuid4().hex + ".json"),
                {"operation_id": request["operation_id"], "error": str(error), "spool_ref": str(path)},
            )
            if registered_only:
                return {"systemMessage": f"APM观察已暂存：{path}；服务恢复后沿原信封自动补录。"}
            return {"systemMessage": f"A0 recording pending: {path}; replay, then inspect overview for any correlation action"}
        except InputError as nested:
            if getattr(nested, "error_code", None) == "idempotency_conflict":
                return conflict_result(root, payload, identity, nested)
            raise
    finally:
        if runtime:
            runtime.close()
        if scoped and (Path(root) / "sync/policy.json").exists():
            try:
                from .dispatcher import drain

                drain(root, 10, deliver_stage=False)
            except (InputError, OSError, sqlite3.Error):
                pass
