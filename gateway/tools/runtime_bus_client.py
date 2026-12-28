"""Zero-dependency stdlib Python client for the AgentPocket AgentBus control plane."""

from dataclasses import dataclass, field
import hashlib
import json
import os
from pathlib import Path
import time
from typing import Any
from urllib.error import HTTPError
from urllib.parse import quote, urlencode
from urllib.request import ProxyHandler, Request, build_opener
import uuid

OPENER = build_opener(ProxyHandler({}))
DEFAULT_AGENTBUS_URL = "http://127.0.0.1:8898"
DEFAULT_ROUTE_PREFIX = "/api/runtime/v1"
STEER_FALLBACK_CODES = {"STEER_UNAVAILABLE", "TURN_IDLE", "TURN_SYNCING", "NO_ACTIVE_TURN", "TURN_MISMATCH", "TURN_CHANGED"}
RUNNING_STATES = {"running", "busy", "streaming", "in_progress", "waiting_approval", "active"}
TERMINAL_RECEIPT_STATES = {"applied", "completed", "rejected", "failed"}
QUEUE_ACTION_ALIASES = {
    "promote": "promote",
    "send-now": "promote",
    "send_now": "promote",
    "now": "promote",
    "cancel": "cancel",
    "delete": "cancel",
    "remove": "cancel",
    "drop": "cancel",
    "skip": "skip",
    "check": "check",
}


@dataclass(frozen=True)
class ModelSettingsView:
    """Strongly typed view of an Agent session's model & thinking settings."""

    session_key: str
    model_id: str | None = None
    thinking: str | None = None
    revision: str | int | None = None
    scope: str | None = None
    writable: bool = True
    effective: str | None = None
    provider: str | None = None
    options: list[dict[str, Any]] = field(default_factory=list)
    raw: dict[str, Any] = field(default_factory=dict)

    @classmethod
    def from_payload(cls, session_key: str, data: dict[str, Any]) -> "ModelSettingsView":
        payload = data if isinstance(data, dict) else {}
        current = payload.get("current") if isinstance(payload.get("current"), dict) else {}
        model_id = current.get("modelId") if "modelId" in current else payload.get("modelId")
        thinking = current.get("thinking") if "thinking" in current else payload.get("thinking")
        revision = payload.get("revision") if "revision" in payload else current.get("revision")
        writable = payload.get("writable")
        if writable is None:
            writable = True
        options = payload.get("options") if isinstance(payload.get("options"), list) else []
        return cls(
            session_key=payload.get("sessionKey") or payload.get("sessionId") or session_key,
            model_id=model_id,
            thinking=thinking,
            revision=revision,
            scope=payload.get("scope"),
            writable=bool(writable),
            effective=payload.get("effective"),
            provider=payload.get("provider"),
            options=options,
            raw=payload,
        )

    def to_dict(self) -> dict[str, Any]:
        return {
            "sessionKey": self.session_key,
            "modelId": self.model_id,
            "thinking": self.thinking,
            "revision": self.revision,
            "scope": self.scope,
            "writable": self.writable,
            "effective": self.effective,
            "provider": self.provider,
            "options": self.options,
        }


def _read_http_error_body(error: HTTPError) -> dict[str, Any]:
    try:
        raw = error.read().decode("utf-8", errors="replace")
    except Exception:
        raw = ""
    try:
        body = json.loads(raw)
    except Exception:
        body = {"error": "http_error", "detail": raw or str(error)}
    if not isinstance(body, dict):
        body = {"error": "http_error", "detail": body}
    body.setdefault("http_status", error.code)
    return body


def _http_error_code(error: HTTPError) -> str | None:
    try:
        raw = error.read().decode("utf-8", errors="replace")
        body = json.loads(raw)
    except Exception:
        return None
    if isinstance(body, dict):
        return body.get("reasonCode") or body.get("error") or body.get("code")
    return None


def default_user_config_path() -> Path:
    return Path.home() / ".agent-pocket" / "gateway.json"


class RuntimeBusClient:
    """Platform-agnostic HTTP client for AgentPocket's local AgentBus (/api/runtime/v1)."""

    def __init__(
        self,
        *,
        base_url: str = DEFAULT_AGENTBUS_URL,
        auth_token: str = "",
        auth_header: str = "Authorization",
        auth_prefix: str = "Bearer ",
        route_prefix: str = DEFAULT_ROUTE_PREFIX,
        timeout: float = 10.0,
    ):
        self.base_url = str(base_url or DEFAULT_AGENTBUS_URL).rstrip("/")
        self.auth_token = str(auth_token or "")
        self.auth_header = auth_header or "Authorization"
        self.auth_prefix = auth_prefix
        self.route_prefix = str(route_prefix or DEFAULT_ROUTE_PREFIX).rstrip("/")
        self.timeout = float(timeout)

    @classmethod
    def from_config_file(
        cls,
        config_path: str | os.PathLike[str],
        *,
        route_prefix: str = DEFAULT_ROUTE_PREFIX,
        auth_header: str | None = None,
        auth_prefix: str | None = None,
        timeout: float = 10.0,
    ) -> "RuntimeBusClient":
        path = Path(config_path)
        if not path.is_file():
            raise ValueError(f"AgentBus config file not found: {path}")
        raw = json.loads(path.read_text(encoding="utf-8-sig"))
        if not isinstance(raw, dict):
            raise ValueError(f"Invalid AgentBus config JSON object: {path}")

        base_url = raw.get("agentBusUrl") or raw.get("baseUrl") or raw.get("url")
        if not base_url:
            raw_host = str(raw.get("agentBusHost") or raw.get("host") or "127.0.0.1").strip()
            host = "127.0.0.1" if raw_host in ("", "0.0.0.0", "::", "[::]") else raw_host
            port = raw.get("agentBusPort") or raw.get("port") or 8898
            base_url = f"http://{host}:{int(port)}"

        token = raw.get("runtimeToken") or raw.get("token") or ""
        header = auth_header or raw.get("authHeader") or "Authorization"
        prefix = auth_prefix if auth_prefix is not None else ("Bearer " if header.lower() == "authorization" else "")
        effective_prefix = raw.get("routePrefixV1") or route_prefix
        return cls(
            base_url=base_url,
            auth_token=token,
            auth_header=header,
            auth_prefix=prefix,
            route_prefix=effective_prefix,
            timeout=timeout,
        )

    @classmethod
    def from_env_or_config(
        cls,
        *,
        config_path: str | None = None,
        url: str | None = None,
        token: str | None = None,
        auth_header: str | None = None,
        route_prefix: str = DEFAULT_ROUTE_PREFIX,
        timeout: float = 10.0,
    ) -> "RuntimeBusClient":
        header = auth_header or "Authorization"
        prefix = "Bearer " if header.lower() == "authorization" else ""

        if url:
            effective_token = token if token is not None else (os.environ.get("AGENTBUS_TOKEN") or "")
            return cls(
                base_url=url,
                auth_token=effective_token,
                auth_header=header,
                auth_prefix=prefix,
                route_prefix=route_prefix,
                timeout=timeout,
            )

        if config_path:
            client = cls.from_config_file(
                config_path,
                route_prefix=route_prefix,
                auth_header=auth_header,
                timeout=timeout,
            )
            if token:
                client.auth_token = token
            return client

        env_url = os.environ.get("AGENTBUS_URL")
        if env_url:
            effective_token = token if token is not None else (os.environ.get("AGENTBUS_TOKEN") or "")
            return cls(
                base_url=env_url,
                auth_token=effective_token,
                auth_header=header,
                auth_prefix=prefix,
                route_prefix=route_prefix,
                timeout=timeout,
            )

        for env_key in ("AGENTBUS_CONFIG", "AGENT_POCKET_CONFIG"):
            env_cfg = os.environ.get(env_key)
            if env_cfg and Path(env_cfg).is_file():
                client = cls.from_config_file(
                    env_cfg,
                    route_prefix=route_prefix,
                    auth_header=auth_header,
                    timeout=timeout,
                )
                if token:
                    client.auth_token = token
                return client

        user_default = default_user_config_path()
        if user_default.is_file():
            client = cls.from_config_file(
                user_default,
                route_prefix=route_prefix,
                auth_header=auth_header,
                timeout=timeout,
            )
            if token:
                client.auth_token = token
            return client

        raise ValueError(
            "AgentBus connection not configured: pass --config <gateway.json>, --url/--token, "
            "or set AGENT_POCKET_CONFIG / AGENTBUS_URL + AGENTBUS_TOKEN"
        )

    def _request_raw(
        self,
        path: str,
        *,
        method: str | None = None,
        payload: dict[str, Any] | None = None,
        extra_headers: dict[str, str] | None = None,
        timeout: float | None = None,
    ) -> tuple[dict[str, Any], str | None]:
        headers: dict[str, str] = {}
        if self.auth_token:
            headers[self.auth_header] = f"{self.auth_prefix}{self.auth_token}"
        if extra_headers:
            headers.update(extra_headers)
        body = None
        if payload is not None:
            headers["Content-Type"] = "application/json"
            body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        req = Request(
            self.base_url + path,
            data=body,
            headers=headers,
            method=method or ("POST" if payload is not None else "GET"),
        )
        with OPENER.open(req, timeout=timeout or self.timeout) as response:
            etag = response.headers.get("ETag")
            data = json.load(response)
            return data, etag

    def health(self, *, readonly: bool = True) -> dict[str, Any]:
        qs = "?readonly=1" if readonly else ""
        data, _ = self._request_raw(f"{self.route_prefix}/health{qs}")
        return data

    def platforms(self, *, readonly: bool = True) -> list[dict[str, Any]]:
        qs = "?readonly=1" if readonly else ""
        data, _ = self._request_raw(f"{self.route_prefix}/platforms{qs}")
        return data.get("platforms", [])

    def create_session(
        self,
        *,
        operation_id: str,
        platform: str,
        cwd: str,
        title: str | None = None,
        model: str | None = None,
        thinking: str | None = None,
        initial_message: str | None = None,
        approval_policy: str | None = None,
        sandbox: str | None = None,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "operationId": operation_id,
            "agent": platform,
            "platform": platform,
            "cwd": cwd,
        }
        for key, value in (
            ("title", title),
            ("model", model),
            ("thinking", thinking),
            ("initialMessage", initial_message),
            ("approvalPolicy", approval_policy),
            ("sandbox", sandbox),
        ):
            if value is not None:
                payload[key] = value
        data, _ = self._request_raw(f"{self.route_prefix}/sessions", method="POST", payload=payload, timeout=20.0)
        return data

    def list_sessions(
        self,
        *,
        platform: str = "all",
        limit: int = 30,
        include_subagents: bool = False,
        parent_session_id: str | None = None,
    ) -> list[dict[str, Any]]:
        params: dict[str, Any] = {
            "agent": platform,
            "platform": platform,
            "limit": limit,
            "includeSubagents": "true" if include_subagents else "false",
        }
        if parent_session_id:
            params["parentSessionId"] = parent_session_id
        qs = urlencode(params)
        data, _ = self._request_raw(f"{self.route_prefix}/sessions?{qs}")
        return data.get("sessions", [])

    def get_session(self, session_key: str) -> dict[str, Any]:
        encoded = quote(session_key, safe="")
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}")
        return data.get("session", data)

    def get_messages(
        self,
        session_key: str,
        *,
        limit: int = 20,
        before: str | None = None,
    ) -> dict[str, Any]:
        encoded = quote(session_key, safe="")
        params: dict[str, Any] = {"limit": limit}
        if before:
            params["before"] = before
        qs = urlencode(params)
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/messages?{qs}")
        return data

    def send_message(
        self,
        session_key: str,
        *,
        operation_id: str,
        text: str,
        mode: str = "queue",
        attachments: list[Any] | None = None,
        fallback_to_queue: bool = False,
        expected_turn_id: str | None = None,
    ) -> dict[str, Any]:
        encoded = quote(session_key, safe="")
        payload: dict[str, Any] = {"operationId": operation_id, "mode": mode, "text": text}
        if fallback_to_queue:
            payload["fallbackToQueue"] = True
        if expected_turn_id is not None:
            payload["expectedTurnId"] = expected_turn_id
        if attachments:
            payload["attachments"] = attachments
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/messages", method="POST", payload=payload)
        return data

    def steer(
        self,
        session_key: str,
        *,
        operation_id: str,
        text: str,
        expected_turn_id: str | None = None,
        attachments: list[Any] | None = None,
        fallback_to_queue: bool = False,
    ) -> dict[str, Any]:
        encoded = quote(session_key, safe="")
        payload: dict[str, Any] = {"operationId": operation_id, "mode": "steer", "text": text}
        if expected_turn_id is not None:
            payload["expectedTurnId"] = expected_turn_id
        if fallback_to_queue:
            payload["fallbackToQueue"] = True
        if attachments:
            payload["attachments"] = attachments
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/steer", method="POST", payload=payload)
        return data

    def wait_operation(
        self,
        operation_id: str,
        *,
        timeout_sec: float = 30.0,
        poll_interval: float = 0.25,
    ) -> dict[str, Any] | None:
        deadline = time.monotonic() + max(0.0, float(timeout_sec))
        interval = max(0.01, float(poll_interval))
        latest = None
        while True:
            latest = self.get_operation(operation_id)
            if latest and latest.get("receiptState") in TERMINAL_RECEIPT_STATES:
                return latest
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                return latest
            time.sleep(min(interval, remaining))

    def dispatch_message(
        self,
        session_key: str,
        *,
        operation_id: str,
        text: str,
        mode: str = "queue",
        expected_turn_id: str | None = None,
        fallback_to_queue: bool = False,
        attachments: list[Any] | None = None,
        wait_receipt_sec: float = 0.0,
        poll_interval: float = 0.25,
    ) -> dict[str, Any]:
        if mode not in {"queue", "steer", "immediate"}:
            raise ValueError(f"Unsupported dispatch mode: {mode}")
        effective_mode = mode
        fallback_reason = None

        if mode == "queue":
            result = self.send_message(session_key, operation_id=operation_id, text=text, mode="queue", attachments=attachments)
        elif mode == "steer":
            result = self.steer(
                session_key,
                operation_id=operation_id,
                text=text,
                expected_turn_id=expected_turn_id,
                attachments=attachments,
                fallback_to_queue=bool(fallback_to_queue),
            )
            effective_mode = result.get("effectiveMode") or "steer"
            fallback_reason = result.get("fallbackReason")
        elif fallback_to_queue:
            result = self.send_message(
                session_key,
                operation_id=operation_id,
                text=text,
                mode="immediate",
                attachments=attachments,
                fallback_to_queue=True,
                expected_turn_id=expected_turn_id,
            )
            effective_mode = result.get("effectiveMode") or "immediate"
            fallback_reason = result.get("fallbackReason")
        else:
            status = self.get_status(session_key)
            running = str(status.get("status") or "").lower() in RUNNING_STATES
            turn_id = expected_turn_id or status.get("currentTurnId")
            if running and turn_id:
                result = self.steer(
                    session_key,
                    operation_id=operation_id,
                    text=text,
                    expected_turn_id=turn_id,
                    attachments=attachments,
                )
                effective_mode = result.get("effectiveMode") or "steer"
            elif running:
                result = self.steer(
                    session_key,
                    operation_id=operation_id,
                    text=text,
                    expected_turn_id=None,
                    attachments=attachments,
                )
                effective_mode = result.get("effectiveMode") or "steer"
            else:
                result = self.send_message(session_key, operation_id=operation_id, text=text, mode="immediate", attachments=attachments)
                effective_mode = result.get("effectiveMode") or "immediate"

        out = dict(result)
        out["requested_mode"] = mode
        out["effective_mode"] = effective_mode
        if fallback_reason:
            out["fallback_reason"] = fallback_reason
        if wait_receipt_sec and wait_receipt_sec > 0 and out.get("receiptState") not in TERMINAL_RECEIPT_STATES:
            op_lookup = out.get("operationId") or operation_id
            waited = self.wait_operation(op_lookup, timeout_sec=wait_receipt_sec, poll_interval=poll_interval)
            if waited:
                out["waited"] = True
                out["receiptState"] = waited.get("receiptState", out.get("receiptState"))
                out["finalReceipt"] = waited
        return out

    def interrupt(
        self,
        session_key: str,
        *,
        operation_id: str,
        mode: str = "interrupt_turn",
        clear_queue: bool = True,
        reason: str | None = None,
        expected_turn_id: str | None = None,
    ) -> dict[str, Any]:
        encoded = quote(session_key, safe="")
        payload: dict[str, Any] = {"operationId": operation_id, "mode": mode, "clearQueue": clear_queue}
        if reason:
            payload["reason"] = reason
        if expected_turn_id is not None:
            payload["expectedTurnId"] = expected_turn_id
        endpoint = "stop" if mode == "emergency_stop" else "interrupt"
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/{endpoint}", method="POST", payload=payload)
        return data

    def get_operation(self, operation_id: str, *, include_text: bool = False) -> dict[str, Any] | None:
        encoded = quote(operation_id, safe="")
        suffix = "?includeText=1" if include_text else ""
        try:
            data, _ = self._request_raw(f"{self.route_prefix}/operations/{encoded}{suffix}")
            return data
        except HTTPError as error:
            if error.code == 404:
                error.close()
                return None
            raise

    def list_operations(self, session_key: str, *, limit: int = 20) -> list[dict[str, Any]]:
        encoded = quote(session_key, safe="")
        bounded = max(1, min(100, int(limit)))
        qs = urlencode({"limit": bounded})
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/operations?{qs}")
        ops = data.get("operations", [])
        return ops if isinstance(ops, list) else []

    def get_operation_by_ref(self, reference: str, *, include_text: bool = False) -> dict[str, Any] | None:
        ref = str(reference or "").strip()
        if not ref:
            return None
        encoded = quote(ref, safe="")
        suffix = "?includeText=1" if include_text else ""
        try:
            data, _ = self._request_raw(f"{self.route_prefix}/operations/by-ref/{encoded}{suffix}")
            return data
        except HTTPError as error:
            if error.code == 404:
                error.close()
                return None
            raise

    def list_queued(self, session_key: str, *, full_text: bool = False) -> dict[str, Any]:
        status = self.get_status(session_key, full_queue_text=full_text)
        pending = status.get("pendingOperations")
        if not isinstance(pending, list):
            pending = []
        return {
            "sessionKey": status.get("sessionKey") or status.get("sessionId") or session_key,
            "status": status.get("status"),
            "currentTurnId": status.get("currentTurnId"),
            "writable": status.get("writable"),
            "pendingOperations": pending,
            "pendingOperationsTruncated": bool(status.get("pendingOperationsTruncated", False)),
        }

    def resolve_queued_operation_id(
        self,
        session_key: str,
        *,
        operation_id: str | None = None,
        reference: str | None = None,
    ) -> str:
        op_id = str(operation_id or "").strip()
        if op_id:
            return op_id
        ref = str(reference or "").strip()
        if not ref:
            raise ValueError("请指定目标排队消息的 --op <operationId> 或 --ref <短编号，如 P-3Q5>")
        ref_cf = ref.casefold()
        snapshot = self.list_queued(session_key)
        for item in snapshot.get("pendingOperations") or []:
            item_ref = str(item.get("reference") or "").strip()
            if item_ref and item_ref.casefold() == ref_cf:
                found = item.get("operationId") or item.get("id")
                if found:
                    return str(found)
        receipt = self.get_operation_by_ref(ref)
        if receipt is None and ref.upper() != ref:
            receipt = self.get_operation_by_ref(ref.upper())
        if isinstance(receipt, dict) and receipt.get("operationId"):
            op_session = receipt.get("sessionId") or receipt.get("sessionKey")
            if op_session and op_session != session_key:
                raise ValueError(f"引用 {ref} 属于会话 {op_session}，不属于目标会话 {session_key}")
            return str(receipt["operationId"])
        raise ValueError(f"未在会话 {session_key} 中找到引用为 {ref} 的排队消息")

    def queue_action(
        self,
        session_key: str,
        *,
        target_operation_id: str,
        action: str,
        operation_id: str | None = None,
    ) -> dict[str, Any]:
        canonical = QUEUE_ACTION_ALIASES.get(str(action or "").strip().lower())
        if not canonical:
            raise ValueError(f"不支持的队列操作: {action}（可选: promote/send-now, cancel/delete, skip, check）")
        target_op = str(target_operation_id or "").strip()
        if not target_op:
            raise ValueError("缺少目标排队消息的 operationId")
        if operation_id is not None:
            outer_op = str(operation_id).strip()
            if not outer_op:
                raise ValueError("外层 operationId 不能为空")
            if outer_op == target_op:
                raise ValueError("外层 operationId 不能与目标排队消息的 operationId 相同")
        else:
            outer_op = f"queue-{canonical}-{uuid.uuid4().hex[:12]}"
            while outer_op == target_op:
                outer_op = f"queue-{canonical}-{uuid.uuid4().hex[:12]}"
        encoded = quote(session_key, safe="")
        payload = {
            "operationId": outer_op,
            "queueAction": {
                "operationId": target_op,
                "action": canonical,
            },
        }
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/messages", method="POST", payload=payload)
        return {
            **data,
            "sessionKey": session_key,
            "targetOperationId": target_op,
            "queueAction": canonical,
            "outerOperationId": outer_op,
        }

    def cancel_all_queued(
        self,
        session_key: str,
        *,
        operation_prefix: str | None = None,
    ) -> dict[str, Any]:
        snapshot = self.list_queued(session_key)
        pending = snapshot.get("pendingOperations") or []
        cancelled: list[dict[str, Any]] = []
        skipped: list[dict[str, Any]] = []
        errors: list[dict[str, Any]] = []
        prefix = str(operation_prefix or "").strip()
        for idx, item in enumerate(pending):
            target_op = item.get("operationId") or item.get("id")
            if not target_op:
                continue
            target_op = str(target_op)
            if item.get("canCancel") is False:
                skipped.append(
                    {
                        "operationId": target_op,
                        "reference": item.get("reference"),
                        "receiptState": item.get("receiptState"),
                        "reason": "NOT_CANCELABLE",
                    }
                )
                continue
            if prefix:
                outer_op = f"{prefix}-{idx + 1}"
                if len(outer_op) < 8:
                    outer_op = f"qcancel-{outer_op}"
            else:
                outer_op = f"queue-cancel-{uuid.uuid4().hex[:12]}"
            if outer_op == target_op:
                outer_op = f"{outer_op}-x"
            try:
                res = self.queue_action(
                    session_key,
                    target_operation_id=target_op,
                    action="cancel",
                    operation_id=outer_op,
                )
                entry: dict[str, Any] = {
                    "operationId": target_op,
                    "reference": item.get("reference"),
                    "outerOperationId": outer_op,
                    "operation": res.get("operation"),
                }
                if res.get("recalledInput"):
                    entry["recalledInput"] = res["recalledInput"]
                cancelled.append(entry)
            except HTTPError as error:
                body = _read_http_error_body(error)
                error.close()
                errors.append(
                    {
                        "operationId": target_op,
                        "reference": item.get("reference"),
                        "http_status": error.code,
                        "error": body.get("error") or body.get("code") or f"HTTP_{error.code}",
                        "message": body.get("message") or body.get("detail") or str(error),
                    }
                )
            except OSError as error:
                errors.append(
                    {
                        "operationId": target_op,
                        "reference": item.get("reference"),
                        "error": "transport_error",
                        "message": str(error),
                    }
                )
        return {
            "ok": len(errors) == 0,
            "sessionKey": snapshot.get("sessionKey") or session_key,
            "totalPending": len(pending),
            "pendingOperationsTruncated": bool(snapshot.get("pendingOperationsTruncated", False)),
            "cancelled": cancelled,
            "skipped": skipped,
            "errors": errors,
        }

    def get_status(self, session_key: str, *, full_queue_text: bool = False) -> dict[str, Any]:
        encoded = quote(session_key, safe="")
        suffix = "?fullQueueText=1" if full_queue_text else ""
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/status{suffix}")
        return data

    def get_telemetry(
        self,
        session_key: str,
        *,
        include: str = "overview",
        agent_scope: str = "all",
        if_none_match: str | None = None,
    ) -> tuple[dict[str, Any] | None, str | None]:
        encoded = quote(session_key, safe="")
        qs = urlencode({"include": include, "agentScope": agent_scope})
        headers = {"If-None-Match": if_none_match} if if_none_match else None
        try:
            return self._request_raw(f"{self.route_prefix}/sessions/{encoded}/telemetry?{qs}", extra_headers=headers)
        except HTTPError as error:
            if error.code == 304:
                error.close()
                return None, if_none_match
            raise

    def get_model_settings(self, session_key: str) -> ModelSettingsView:
        encoded = quote(session_key, safe="")
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/model-settings")
        return ModelSettingsView.from_payload(session_key, data)

    def update_model(
        self,
        session_key: str,
        patch: dict[str, Any] | None = None,
        *,
        model_id: str | None = None,
        thinking: str | None = None,
        expected_revision: str | int | None = None,
        auto_read_revision: bool = True,
    ) -> dict[str, Any]:
        encoded = quote(session_key, safe="")
        body = dict(patch) if isinstance(patch, dict) else {}
        if "expectedRevision" in body and "revision" not in body:
            body["revision"] = body.pop("expectedRevision")
        else:
            body.pop("expectedRevision", None)
        typed_call = patch is None or model_id is not None or thinking is not None or expected_revision is not None
        if model_id is not None:
            body["modelId"] = model_id
        if thinking is not None:
            body["thinking"] = thinking
        if expected_revision is not None:
            body["revision"] = expected_revision
        elif typed_call and auto_read_revision and "revision" not in body:
            try:
                current = self.get_model_settings(session_key)
                if current.revision is not None:
                    body["revision"] = current.revision
            except HTTPError as error:
                if error.code not in {404, 405}:
                    raise
                error.close()
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/model-settings", method="PATCH", payload=body)
        return data

    def archive_session(self, session_key: str) -> dict[str, Any]:
        encoded = quote(session_key, safe="")
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/archive", method="POST", payload={})
        return data

    def verify_session_origin(
        self,
        session_key: str,
        *,
        create_operation_id: str,
        initial_operation_id: str | None = None,
        expected_prompt_sha256: str | None = None,
        require_no_extra_ops: bool = True,
    ) -> dict[str, Any]:
        op = self.get_operation(create_operation_id, include_text=True)
        status = self.get_status(session_key)
        prov = status.get("creationProvenance") if isinstance(status.get("creationProvenance"), dict) else {}
        mismatches: list[str] = []
        is_create_op = isinstance(op, dict) and op.get("kind") == "session_create"
        if not is_create_op:
            mismatches.append("operation_not_session_create")
        op_session = (op or {}).get("sessionId") or (op or {}).get("sessionKey")
        session_match = bool(
            is_create_op
            and op_session == session_key
            and prov.get("recorded") is True
            and prov.get("sessionId") == session_key
            and prov.get("createOperationId") == create_operation_id
        )
        if not session_match:
            mismatches.append("session_provenance_mismatch")
        op_initial = (op or {}).get("initialOperationId")
        prov_initial = prov.get("initialOperationId")
        initial_op_match = op_initial == prov_initial and (initial_operation_id is None or op_initial == initial_operation_id)
        if not initial_op_match:
            mismatches.append("initial_operation_mismatch")
        op_sha = (op or {}).get("initialMessageSha256")
        prov_sha = prov.get("initialMessageSha256")
        op_text = (op or {}).get("text")
        computed_text_sha = hashlib.sha256(op_text.strip().encode("utf-8")).hexdigest() if isinstance(op_text, str) and op_text.strip() else None
        prompt_match = True
        if op_sha and prov_sha and op_sha != prov_sha:
            prompt_match = False
        if op_sha and computed_text_sha and op_sha != computed_text_sha:
            prompt_match = False
        if expected_prompt_sha256:
            want = str(expected_prompt_sha256).strip().lower()
            if not op_sha or op_sha.lower() != want or (prov_sha and prov_sha.lower() != want):
                prompt_match = False
        if not prompt_match:
            mismatches.append("initial_prompt_sha256_mismatch")
        first_mode = prov.get("firstMessageMode") or (op or {}).get("firstMessageMode")
        init_delivery = prov.get("initialDelivery") if isinstance(prov.get("initialDelivery"), dict) else (
            (op or {}).get("initialDelivery") if isinstance((op or {}).get("initialDelivery"), dict) else {}
        )
        init_delivery_state = (
            prov.get("initialDeliveryState")
            or (op or {}).get("initialDeliveryState")
            or init_delivery.get("state")
            or "unverified"
        )
        if first_mode == "inline" and op_initial and op_initial == create_operation_id:
            initial_delivery_confirmed = bool(
                (op or {}).get("receiptState") == "completed"
                and prov.get("initialDeliveryVerified") is True
                and init_delivery.get("verified") is True
                and bool(op_sha)
            )
        elif op_initial:
            init_sha = init_delivery.get("textSha256")
            init_sha_ok = not op_sha or not init_sha or str(init_sha).lower() == str(op_sha).lower()
            initial_delivery_confirmed = bool(
                prov.get("initialDeliveryVerified") is True
                and init_delivery.get("verified") is True
                and init_delivery.get("sessionId") == session_key
                and init_delivery.get("operationId") == op_initial
                and init_sha_ok
            )
        else:
            initial_delivery_confirmed = False
        if not initial_delivery_confirmed:
            if init_delivery_state == "evidence_missing":
                mismatches.append("initial_delivery_evidence_missing")
            else:
                mismatches.append("initial_delivery_not_confirmed")
        evidence_complete = prov.get("provenanceEvidenceComplete") is True
        if require_no_extra_ops and not evidence_complete:
            mismatches.append("provenance_evidence_incomplete")
        extra_count = int(prov.get("extraOperationCount") or 0)
        no_cross_injection = (extra_count == 0 and not bool(prov.get("crossInjectionDetected")))
        if require_no_extra_ops and not no_cross_injection:
            mismatches.append("cross_injection_detected")
        verified = len(mismatches) == 0
        return {
            "ok": verified,
            "verified": verified,
            "sessionKey": session_key,
            "createOperationId": create_operation_id,
            "initialOperationId": op_initial,
            "initialMessageSha256": op_sha,
            "initialDeliveryVerified": initial_delivery_confirmed,
            "initialDeliveryState": init_delivery_state,
            "provenanceEvidenceComplete": evidence_complete,
            "checks": {
                "isSessionCreate": is_create_op,
                "sessionMatch": session_match,
                "initialOperationMatch": initial_op_match,
                "promptSha256Match": prompt_match,
                "initialDeliveryConfirmed": initial_delivery_confirmed,
                "provenanceEvidenceComplete": evidence_complete,
                "noCrossInjection": no_cross_injection,
            },
            "mismatches": mismatches,
            "extraOperationCount": extra_count,
            "extraOperationIds": prov.get("extraOperationIds") or [],
            "provenance": prov,
            "operation": op,
        }
