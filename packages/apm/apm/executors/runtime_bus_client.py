"""Standard Agent Runtime Bus client implementing canonical RB-1 ~ RB-9 contract."""

from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import time
from urllib.error import HTTPError
from urllib.parse import quote, urlencode
from urllib.request import ProxyHandler, Request, build_opener

from ..domain.errors import now
from .protocol import ModelSettingsView

OPENER = build_opener(ProxyHandler({}))
RETRY_WINDOW = timedelta(hours=23)
STEER_FALLBACK_CODES = {"STEER_UNAVAILABLE", "TURN_IDLE", "TURN_SYNCING", "NO_ACTIVE_TURN", "TURN_MISMATCH"}
RUNNING_STATES = {"running", "busy", "streaming", "waiting_approval", "active"}
TERMINAL_RECEIPT_STATES = {"applied", "completed", "rejected", "failed"}


def _http_error_code(error: HTTPError) -> str | None:
    try:
        raw = error.read().decode("utf-8", errors="replace")
        body = json.loads(raw)
    except Exception:
        return None
    if isinstance(body, dict):
        return body.get("reasonCode") or body.get("error") or body.get("code")
    return None


class RuntimeBusClient:
    """Platform-agnostic HTTP client for the independent Agent Execution Control Plane."""

    def __init__(
        self,
        *,
        base_url: str,
        auth_token: str,
        auth_header: str = "Authorization",
        auth_prefix: str = "Bearer ",
        route_prefix: str = "/api/runtime/v1",
        transport_label: str = "runtime-bus",
        timeout: float = 5.0,
    ):
        self.base_url = base_url.rstrip("/")
        self.auth_token = auth_token
        self.auth_header = auth_header
        self.auth_prefix = auth_prefix
        self.route_prefix = route_prefix.rstrip("/")
        self.transport_label = transport_label
        self.timeout = timeout

    @classmethod
    def from_config_file(
        cls,
        config_path,
        *,
        route_prefix="/api/runtime/v1",
        auth_header=None,
        auth_prefix=None,
        transport_label="runtime-bus",
        timeout=5.0,
    ):
        raw = json.loads(Path(config_path).read_text(encoding="utf-8-sig"))
        raw_host = str(raw.get("host") or "").strip()
        host = "127.0.0.1" if raw_host in {"", "0.0.0.0", "::", "[::]"} else raw_host
        port = raw.get("port")
        base_url = raw.get("agentBusUrl") or raw.get("baseUrl") or raw.get("url") or f"http://{host}:{int(port)}"
        token = raw.get("runtimeToken") or raw.get("token") or raw.get("appKey") or ""
        header = auth_header or raw.get("authHeader") or "Authorization"
        prefix = auth_prefix if auth_prefix is not None else ("Bearer " if header == "Authorization" else "")
        effective_prefix = raw.get("routePrefixV1", route_prefix)
        return cls(
            base_url=base_url,
            auth_token=token,
            auth_header=header,
            auth_prefix=prefix,
            route_prefix=effective_prefix,
            transport_label=transport_label,
            timeout=timeout,
        )

    def _request_raw(self, path, *, method=None, payload=None, extra_headers=None, timeout=None):
        headers = {}
        if self.auth_token:
            headers[self.auth_header] = f"{self.auth_prefix}{self.auth_token}"
        if extra_headers:
            headers.update(extra_headers)
        body = None
        if payload is not None:
            headers["Content-Type"] = "application/json"
            body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        req = Request(self.base_url + path, data=body, headers=headers, method=method or ("POST" if payload is not None else "GET"))
        with OPENER.open(req, timeout=timeout or self.timeout) as response:
            etag = response.headers.get("ETag")
            data = json.load(response)
            return data, etag

    # RB-1: Platform discovery and capabilities
    def platforms(self):
        data, _ = self._request_raw(f"{self.route_prefix}/platforms")
        return data.get("platforms", [])

    # RB-2: Idempotent session creation
    def create_session(
        self,
        *,
        operation_id,
        platform,
        cwd,
        title=None,
        model=None,
        thinking=None,
        initial_message=None,
        approval_policy=None,
        sandbox=None,
    ):
        payload = {"operationId": operation_id, "agent": platform, "platform": platform, "cwd": cwd}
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

    # RB-3: Session listing and metadata lookup
    def list_sessions(self, *, platform="all", limit=30, include_subagents=False, parent_session_id=None):
        params = {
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

    def get_session(self, session_key):
        encoded = quote(session_key, safe="")
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}")
        return data.get("session", data)

    # RB-4: Queued / immediate message delivery
    def send_message(self, session_key, *, operation_id, text, mode="queue", attachments=None):
        encoded = quote(session_key, safe="")
        payload = {"operationId": operation_id, "mode": mode, "text": text}
        if attachments:
            payload["attachments"] = attachments
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/messages", method="POST", payload=payload)
        return data

    # RB-5: Live turn steering
    def steer(self, session_key, *, operation_id, text, expected_turn_id=None, attachments=None):
        encoded = quote(session_key, safe="")
        payload = {"operationId": operation_id, "mode": "steer", "text": text}
        if expected_turn_id is not None:
            payload["expectedTurnId"] = expected_turn_id
        if attachments:
            payload["attachments"] = attachments
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/steer", method="POST", payload=payload)
        return data

    def _wait_operation(self, operation_id, wait_receipt_sec, poll_interval=0.25):
        deadline = time.monotonic() + float(wait_receipt_sec)
        latest = None
        while True:
            latest = self.get_operation(operation_id)
            if latest and latest.get("receiptState") in TERMINAL_RECEIPT_STATES:
                return latest
            if time.monotonic() >= deadline:
                return latest
            time.sleep(min(poll_interval, max(0.01, deadline - time.monotonic())))

    def dispatch_message(
        self,
        session_key,
        *,
        operation_id,
        text,
        mode="queue",
        expected_turn_id=None,
        fallback_to_queue=False,
        attachments=None,
        wait_receipt_sec=0.0,
        poll_interval=0.25,
    ):
        if mode not in {"queue", "steer", "immediate"}:
            raise ValueError(f"Unsupported dispatch mode: {mode}")
        effective_mode = mode
        fallback_reason = None
        eff_op_id = operation_id

        def _fallback_queue(reason):
            nonlocal effective_mode, fallback_reason, eff_op_id
            effective_mode = "queue"
            fallback_reason = reason
            eff_op_id = f"{operation_id}:queue"
            return self.send_message(session_key, operation_id=eff_op_id, text=text, mode="queue", attachments=attachments)

        def _try_steer(turn_id):
            nonlocal effective_mode
            effective_mode = "steer"
            try:
                resp = self.steer(session_key, operation_id=operation_id, text=text, expected_turn_id=turn_id, attachments=attachments)
            except HTTPError as error:
                code = _http_error_code(error)
                if fallback_to_queue and (code in STEER_FALLBACK_CODES or error.code in {409, 422}):
                    error.close()
                    return _fallback_queue(code or f"HTTP_{error.code}")
                raise
            if resp.get("receiptState") == "rejected" and fallback_to_queue:
                code = resp.get("reasonCode") or resp.get("error")
                if code in STEER_FALLBACK_CODES:
                    return _fallback_queue(code)
            return resp

        if mode == "queue":
            result = self.send_message(session_key, operation_id=operation_id, text=text, mode="queue", attachments=attachments)
        elif mode == "steer":
            result = _try_steer(expected_turn_id)
        else:
            status = self.get_status(session_key)
            running = str(status.get("status") or "").lower() in RUNNING_STATES
            turn_id = expected_turn_id or status.get("currentTurnId")
            if running and turn_id:
                result = _try_steer(turn_id)
            elif running and fallback_to_queue:
                result = _fallback_queue("TURN_SYNCING")
            elif running:
                result = _try_steer(None)
            else:
                try:
                    result = self.send_message(session_key, operation_id=operation_id, text=text, mode="immediate", attachments=attachments)
                    effective_mode = "immediate"
                except HTTPError as error:
                    code = _http_error_code(error)
                    if fallback_to_queue and error.code in {409, 422}:
                        error.close()
                        result = _fallback_queue(code or f"HTTP_{error.code}")
                    else:
                        raise

        out = dict(result)
        out["requested_mode"] = mode
        out["effective_mode"] = effective_mode
        if fallback_reason:
            out["fallback_reason"] = fallback_reason
        if wait_receipt_sec and wait_receipt_sec > 0 and out.get("receiptState") not in TERMINAL_RECEIPT_STATES:
            op_lookup = out.get("operationId") or eff_op_id
            waited = self._wait_operation(op_lookup, wait_receipt_sec, poll_interval=poll_interval)
            if waited:
                out["waited"] = True
                out["receiptState"] = waited.get("receiptState", out.get("receiptState"))
                out["finalReceipt"] = waited
        return out

    # RB-6: Interrupt active turn / emergency stop
    def interrupt(self, session_key, *, operation_id, mode="interrupt_turn", clear_queue=True, reason=None):
        encoded = quote(session_key, safe="")
        payload = {"operationId": operation_id, "mode": mode, "clearQueue": clear_queue}
        if reason:
            payload["reason"] = reason
        endpoint = "stop" if mode == "emergency_stop" else "interrupt"
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/{endpoint}", method="POST", payload=payload)
        return data

    # RB-7: Operation receipt lookup
    def get_operation(self, operation_id):
        encoded = quote(operation_id, safe="")
        try:
            data, _ = self._request_raw(f"{self.route_prefix}/operations/{encoded}")
            return data
        except HTTPError as error:
            if error.code == 404:
                error.close()
                return None
            raise

    # RB-8: Lightweight runtime & approval status
    def get_status(self, session_key):
        encoded = quote(session_key, safe="")
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/status")
        return data

    # RB-9: Telemetry (with ETag/304), typed model settings, and archive
    def get_telemetry(self, session_key, *, include="overview", agent_scope="all", if_none_match=None):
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

    def get_model_settings(self, session_key) -> ModelSettingsView:
        encoded = quote(session_key, safe="")
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/model-settings")
        return ModelSettingsView.from_payload(session_key, data)

    def update_model(
        self,
        session_key,
        patch=None,
        *,
        model_id=None,
        thinking=None,
        expected_revision=None,
        auto_read_revision=True,
    ):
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

    def archive_session(self, session_key):
        encoded = quote(session_key, safe="")
        data, _ = self._request_raw(f"{self.route_prefix}/sessions/{encoded}/archive", method="POST", payload={})
        return data

    def reconcile_stage_delivery(self, item, *, dispatch_key="bus_dispatch", allow_send=True):
        dispatch = item.get(dispatch_key) or item.get("pocket_dispatch")
        operation = dispatch["operationId"]
        session_key = dispatch["sessionId"]
        receipt = self.get_operation(operation)
        if receipt is None:
            if not allow_send:
                return
            if datetime.now(timezone.utc) - datetime.fromisoformat(dispatch["startedAt"]) >= RETRY_WINDOW:
                item.update(status="delivery_uncertain", reconciliation="operation_window_elapsed")
                return
            receipt = self.send_message(session_key, operation_id=operation, text=dispatch["text"], mode="queue")
        if receipt.get("operationId") != operation or receipt.get("sessionId", receipt.get("sessionKey")) != session_key:
            raise ValueError("Runtime bus receipt identity differs from the fixed delivery")
        state = receipt.get("receiptState")
        item["transport"] = {"type": self.transport_label, "state": state, "operation_id": operation, "at": now()}
        if state in {"applied", "completed"}:
            item.update(status="acknowledged", acknowledged_at=now(), receipt_ref=f"{self.transport_label}:{operation}")
        elif state == "queued":
            item["status"] = "queued"
        elif state == "rejected":
            item.update(status="delivery_failed", reconciliation="gateway_rejected")
        elif state in {"accepted", "uncertain"}:
            item["status"] = "delivery_uncertain"
        else:
            raise ValueError("Runtime bus returned an unknown receipt state")
