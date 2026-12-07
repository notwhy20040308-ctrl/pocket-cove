"""渠道无关的通知计划与隔离适配器演示。"""

import copy
import hashlib
from typing import Protocol

from .core import Conflict, InputError, dump, now, require_text


def validate_target(channel, target):
    if not isinstance(target, dict):
        raise InputError("target 须为目标标识对象")
    if channel == "qq":
        required, optional = {"account_id", "kind", "target_id"}, set()
        if target.get("kind") not in ("private", "group"):
            raise InputError("QQ目标kind为private/group")
    elif channel == "codex":
        required, optional = {"thread_id"}, {"host_id"}
    elif channel == "other":
        required, optional = {"endpoint_ref"}, {"recipient"}
    else:
        raise InputError("channel 须选择已登记的qq/codex/other适配器")
    if target.keys() - (required | optional):
        raise InputError("target 字段须匹配渠道")
    for key in required | (optional & target.keys()):
        require_text(target.get(key), f"target.{key}")


def plan_notification(reminder, *, channel, target, config=None):
    require_text(channel, "channel")
    validate_target(channel, target)
    if config is None:
        config = {}
    if not isinstance(config, dict):
        raise InputError("config 须按channel分区")
    options = config.get(channel, {})
    if not isinstance(options, dict) or options.keys() - {"connection_ref", "authorization_ref", "retry"}:
        raise InputError("渠道配置采用connection_ref/authorization_ref/retry")
    retry = options.get("retry", {})
    if not isinstance(retry, dict) or retry.keys() - {"max_attempts", "base_delay_seconds"}:
        raise InputError("retry采用max_attempts/base_delay_seconds")
    policy = {"max_attempts": retry.get("max_attempts", 3),
              "base_delay_seconds": retry.get("base_delay_seconds", 30)}
    for key, value in policy.items():
        if type(value) is not int or not 1 <= value <= (20 if key == "max_attempts" else 86400):
            raise InputError(f"retry.{key}须为有效正整数")
    for key in ("connection_ref", "authorization_ref"):
        if key in options:
            require_text(options[key], key)
    for key in ("id", "task_id", "title", "next_action"):
        require_text(reminder.get(key), f"reminder.{key}")
    message = {"title": reminder["title"], "text": f"{reminder['title']}\n下一步：{reminder['next_action']}"}
    routing = {"reminder_id": reminder["id"], "channel": channel, "target": target}
    identity = hashlib.sha256(dump(routing).encode("utf-8")).hexdigest()
    content = {**routing, "message": message}
    return {"schema_version": 1, "state": "planned", "mode": "plan", "intent_id": f"notice:{identity}",
            "idempotency_key": f"notice:{identity}", "task_id": reminder["task_id"],
            "payload_digest": hashlib.sha256(dump(content).encode("utf-8")).hexdigest(),
            **copy.deepcopy(content), "config": {**copy.deepcopy(options), "retry": policy}}


class Adapter(Protocol):
    channel: str

    def capabilities(self) -> dict: ...
    def send(self, intent: dict, attempt: int) -> dict: ...
    def lookup(self, intent: dict) -> dict | None: ...


class OfflineAdapter:
    """通过注入结果与transport账本验证契约，实际渠道映射见设计。"""

    def __init__(self, channel, transport=None, outcomes=None, *, lookup=None, provider_idempotency=False):
        self.channel = channel
        self.transport = transport if transport is not None else {}
        self.outcomes = list(outcomes or ["provider_accepted"])
        self.lookup_supported = (channel == "qq") if lookup is None else lookup
        self.idempotent = provider_idempotency
        self.calls = 0

    def capabilities(self):
        return {"mode": "offline_simulation", "channel": self.channel,
                "accepted": True, "platform_confirmed": self.channel == "qq", "human_read": False,
                "lookup": self.lookup_supported, "provider_idempotency": self.idempotent}

    def send(self, intent, attempt):
        self.calls += 1
        key = intent["idempotency_key"]
        if self.idempotent and key in self.transport:
            return copy.deepcopy(self.transport[key])
        state = self.outcomes.pop(0) if self.outcomes else "provider_accepted"
        if state not in {"provider_accepted", "platform_confirmed", "failed", "indeterminate"}:
            raise InputError("模拟结果须为约定回执状态")
        if state == "platform_confirmed" and not self.capabilities()["platform_confirmed"]:
            raise InputError("platform_confirmed须有对应渠道证据能力")
        receipt = {"mode": "offline_simulation", "intent_id": intent["intent_id"], "channel": self.channel,
                   "attempt": attempt, "state": state, "external_id": None, "observed_at": now(),
                   "evidence": f"offline_simulation:{key}:{attempt}", "retryable": state == "failed"}
        if state in {"provider_accepted", "platform_confirmed", "indeterminate"}:
            accepted = {**receipt, "state": "provider_accepted" if state == "indeterminate" else state,
                        "external_id": f"offline:{key}", "retryable": False}
            self.transport[key] = accepted
            if state != "indeterminate":
                receipt = accepted
        return receipt

    def lookup(self, intent):
        if not self.lookup_supported:
            raise InputError("此适配器的lookup能力需要实际实现")
        return copy.deepcopy(self.transport.get(intent["idempotency_key"]))


def simulate_delivery(intent, adapter: Adapter, journal, *, retry=False):
    """显式调用一次模拟动作；journal由调用方保存，返回下一步而非后台轮询。"""
    caps = adapter.capabilities()
    if caps.get("mode") != "offline_simulation":
        raise InputError("隔离演示执行器采用offline_simulation适配器")
    if adapter.channel != intent["channel"]:
        raise InputError("适配器channel须匹配意图")
    key = intent["intent_id"]
    entry = journal.get(key)
    if entry and entry["payload_digest"] != intent["payload_digest"]:
        raise Conflict("同一通知幂等键的冻结内容发生变化")
    if entry is None:
        entry = {"payload_digest": intent["payload_digest"], "attempts": [], "state": "planned"}
        journal[key] = entry
    attempts = entry["attempts"]
    state = entry["state"]
    if state in {"provider_accepted", "platform_confirmed"}:
        return {"decision": "reuse_receipt", "receipt": copy.deepcopy(attempts[-1]), "human_ack": "pending"}
    if state == "indeterminate":
        found = adapter.lookup(intent) if caps.get("lookup") else None
        if found and found["state"] in {"provider_accepted", "platform_confirmed"}:
            entry["state"] = found["state"]
            attempts.append(found)
            return {"decision": "reconciled", "receipt": found, "human_ack": "pending"}
        if not caps.get("provider_idempotency"):
            return {"decision": "reconcile_required", "human_ack": "pending"}
    if attempts:
        if len(attempts) >= intent["config"]["retry"]["max_attempts"]:
            return {"decision": "attempts_exhausted", "human_ack": "pending"}
        if state == "failed" and not attempts[-1].get("retryable"):
            return {"decision": "manual_action", "human_ack": "pending"}
        if not retry:
            delay = intent["config"]["retry"]["base_delay_seconds"] * 2 ** (len(attempts) - 1)
            return {"decision": "retry_later", "delay_seconds": delay, "human_ack": "pending"}
    entry["state"] = "indeterminate"
    attempt = len(attempts) + 1
    attempts.append({"mode": "offline_simulation", "state": "indeterminate", "attempt": attempt,
                     "intent_id": key, "channel": intent["channel"], "observed_at": now(),
                     "evidence": "offline_simulation:attempt-started", "retryable": False})
    receipt = adapter.send(intent, attempt)
    attempts[-1] = copy.deepcopy(receipt)
    entry["state"] = receipt["state"]
    return {"decision": "attempt_recorded", "receipt": receipt, "human_ack": "pending"}
