"""Abstract protocols and strongly typed views decoupling APM from concrete Agent runtimes."""

from dataclasses import dataclass, field
from typing import Any, Protocol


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


class RuntimeBusPort(Protocol):
    """Standard Agent Execution Control Plane interface (RB-1 ~ RB-9)."""

    def platforms(self) -> list[dict[str, Any]]: ...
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
    ) -> dict[str, Any]: ...
    def list_sessions(
        self,
        *,
        platform: str = "all",
        limit: int = 30,
        include_subagents: bool = False,
        parent_session_id: str | None = None,
    ) -> list[dict[str, Any]]: ...
    def get_session(self, session_key: str) -> dict[str, Any]: ...
    def send_message(
        self,
        session_key: str,
        *,
        operation_id: str,
        text: str,
        mode: str = "queue",
        attachments: list[dict[str, Any]] | None = None,
    ) -> dict[str, Any]: ...
    def steer(
        self,
        session_key: str,
        *,
        operation_id: str,
        text: str,
        expected_turn_id: str | None = None,
        attachments: list[dict[str, Any]] | None = None,
    ) -> dict[str, Any]: ...
    def dispatch_message(
        self,
        session_key: str,
        *,
        operation_id: str,
        text: str,
        mode: str = "queue",
        expected_turn_id: str | None = None,
        fallback_to_queue: bool = False,
        attachments: list[dict[str, Any]] | None = None,
        wait_receipt_sec: float = 0.0,
    ) -> dict[str, Any]: ...
    def interrupt(
        self,
        session_key: str,
        *,
        operation_id: str,
        mode: str = "interrupt_turn",
        clear_queue: bool = True,
        reason: str | None = None,
    ) -> dict[str, Any]: ...
    def get_operation(self, operation_id: str) -> dict[str, Any] | None: ...
    def get_status(self, session_key: str) -> dict[str, Any]: ...
    def get_telemetry(
        self,
        session_key: str,
        *,
        include: str = "overview",
        agent_scope: str = "all",
        if_none_match: str | None = None,
    ) -> tuple[dict[str, Any] | None, str | None]: ...
    def get_model_settings(self, session_key: str) -> ModelSettingsView: ...
    def update_model(
        self,
        session_key: str,
        patch: dict[str, Any] | None = None,
        *,
        model_id: str | None = None,
        thinking: str | None = None,
        expected_revision: str | int | None = None,
        auto_read_revision: bool = True,
    ) -> dict[str, Any]: ...
    def archive_session(self, session_key: str) -> dict[str, Any]: ...


class SessionCatalogPort(Protocol):
    def lookup(self, values: list[Any]) -> dict[str, dict[str, Any]]: ...


class ReleaseVerifierPort(Protocol):
    def verify(self, repo: str, primary_path: str, outcome_path: str | None, *, expected_app: str | None = None) -> dict[str, Any]: ...
