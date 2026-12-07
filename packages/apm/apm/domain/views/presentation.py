"""Human-readable projections over unchanged ledger identities and source records."""

import hashlib
from pathlib import PureWindowsPath
import re

from ..errors import fail

STATES = {
    "ready": "待领取", "active": "进行中", "waiting": "待验收", "paused": "已暂停",
    "done": "已交付", "cancelled": "已取消", "failed": "需处理", "blocked": "等待前置",
}
UUID = re.compile(r"(?<![0-9a-f])[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}(?![0-9a-f])", re.I)
HASH = re.compile(r"(?<![0-9a-f])[0-9a-f]{40,64}(?![0-9a-f])", re.I)
PATH = re.compile(r'[A-Za-z]:[\\/][^\s，；。！？<>"\)]+')


def reference(value, kind="T", length=12):
    return kind + ":" + hashlib.sha256(str(value).encode()).hexdigest()[:length]


def resolve_reference(value, rows, kind="T"):
    rows = list(rows)
    exact = next((row for row in rows if row["id"] == value), None)
    if exact:
        return exact
    if not isinstance(value, str) or not re.fullmatch(kind + r":[0-9a-f]{1,64}", value):
        fail("not_found", "事项或收件引用不存在，请回读当前列表")
    prefix = value.split(":", 1)[1]
    matches = [row for row in rows if hashlib.sha256(row["id"].encode()).hexdigest().startswith(prefix)]
    if len(matches) > 1:
        fail("reference_ambiguous", "短引用匹配多条记录，请使用列表中的完整短引用或原件标识")
    if not matches:
        fail("not_found", "事项或收件引用不存在，请回读当前列表")
    return matches[0]


def delivery_reference(item):
    return item.get("reference") or reference(item["id"], "E")


def allocate_delivery_reference_from(existing_pairs, key):
    used = {ref or reference(identity, "E") for identity, ref in existing_pairs if identity != key}
    length = 12
    while reference(key, "E", length) in used:
        length += 2
    return reference(key, "E", length)


class Reader:
    def __init__(self, values=(), catalog=None, tasks=()):
        self.catalog = {} if catalog is None else catalog
        self.tasks = {row["id"]: row for row in tasks}
        self.references = {}

    def keep(self, value, kind, label):
        ref = reference(value, kind)
        self.references[ref] = {"kind": kind, "value": value, "label": label}
        return ref

    def person(self, value):
        if not value:
            return "待安排"
        value = str(value)
        ids = UUID.findall(value)
        if not ids:
            return value
        identity = ids[0].lower()
        title = self.catalog.get(identity, {}).get("title")
        name = UUID.sub("", value).strip(" ·：:，,")
        ref = self.keep(identity, "S", name or "执行窗口")
        if title:
            self.references[ref]["source_title"] = title
        return (name or "执行窗口") + "〔" + ref + "〕"

    def task(self, row):
        title = self.text(row.get("title") or "事项")
        return title + "〔" + self.keep(row["id"], "T", title) + "〕"

    def text(self, value):
        text_val = str(value or "").strip()
        keys = [key for key in self.tasks if len(key) >= 12 and any(c in key for c in "-_")]
        if keys:
            pattern = (
                r"(?<![A-Za-z0-9_.:-])(?:"
                + "|".join(re.escape(k) for k in sorted(keys, key=len, reverse=True))
                + r")(?![A-Za-z0-9_.:-])"
            )

            def task_id(match):
                key = match[0]
                title = self.tasks[key].get("title") or "事项"
                return title + "〔" + self.keep(key, "T", title) + "〕"

            text_val = re.sub(pattern, task_id, text_val)

        def path(match):
            val = match[0].rstrip(".,;")
            label = PureWindowsPath(val).name
            self.keep(val, "A", label)
            return "原件「" + label + "」"

        text_val = PATH.sub(path, text_val)

        def machine_uuid(match):
            val = match[0]
            if val.lower() in self.catalog:
                return self.person(val)
            self.keep(val, "R", "关联记录")
            return "关联记录"

        def task_token(match):
            self.keep(match[0], "R", "回传记录")
            return "回传记录"

        text_val = re.sub(r"\btask:(" + UUID.pattern + r")", task_token, text_val)
        text_val = UUID.sub(machine_uuid, text_val)

        def machine_hash(match):
            val = match[0]
            self.keep(val, "R", "提交" if len(val) == 40 else "原件指纹")
            return val[:8] if len(val) == 40 else "原件指纹"

        return HASH.sub(machine_hash, text_val)


def current_blockers(change, handoff):
    if change.get("state") == "ready" and change.get("blocked_by"):
        prereqs = {x["id"]: x.get("title", x["id"]) for x in change.get("prerequisites", [])}
        return [prereqs.get(pid, pid) for pid in change["blocked_by"]]
    if change.get("state") not in {"active", "waiting"} or change.get("dependency_ready"):
        return []
    dependencies = change.get("prerequisites", [])
    blockers = [x["title"] for x in dependencies if x["state"] != "done"]
    if not dependencies and handoff.get("next_action") == change.get("next_action"):
        blockers.extend(handoff.get("blockers", []))
    waiting = (change.get("execution_status") or {}).get("waiting_on")
    if waiting:
        blockers.append(waiting)
    return list(dict.fromkeys(blockers))


def task_view(change, catalog=None, tasks=()):
    from .briefing import acceptance, task_next, task_stage

    checks = acceptance(change)
    stage = task_stage(change, checks)
    handoff = {} if stage == "待返工" else change.get("handoff") or {}
    execution = change.get("execution_status") or {}
    values = [
        change.get("owner"),
        change.get("receiver"),
        execution.get("next_owner"),
        (change.get("current_executor") or {}).get("session"),
    ]
    reader = Reader(values, catalog, tasks)
    title = reader.task(change)
    owner = reader.person(change.get("owner"))
    receiver = reader.person(change.get("receiver"))
    handoff_current = handoff and handoff.get("next_action") == change.get("next_action")
    next_owner = reader.person(
        change.get("next_owner")
        or execution.get("next_owner")
        or (
            change.get("receiver")
            if change.get("state") == "waiting"
            or handoff_current
            or (change.get("last_action") or {}).get("kind") == "handoff"
            else None
        )
        or change.get("owner")
    )
    summary = reader.text(
        (handoff.get("result") if change.get("state") in {"waiting", "done"} else None)
        or change.get("last_progress_summary")
        or handoff.get("result")
        or (change.get("last_action") or {}).get("summary")
    )
    if change.get("dependency_ready"):
        titles = [reader.task(item) for item in change.get("prerequisites", []) if item["state"] == "done"]
        summary = "前置已交付" + (" · " + "、".join(titles) if titles else "")
    next_action, continuation = (reader.text(value) for value in task_next(change, stage))
    blockers = [reader.text(x) for x in current_blockers(change, handoff)]
    state = stage or STATES.get(change.get("state"), change.get("state") or "待核对")
    lines = ["任务：" + title, "状态：" + state, "负责：" + owner]
    if summary:
        lines.append("结论：" + summary)
    if change.get("state") == "waiting" and checks["total"]:
        lines.append(f"必选验收：{checks['passed']}/{checks['total']} 通过")
    lines.append("下一步（" + next_owner + "）：" + (next_action or "待明确"))
    if continuation:
        lines.append("接续安排：" + continuation)
    if blockers:
        lines.append("阻塞：" + "；".join(blockers))
    evidence = {
        key: {"verifier": reader.person(row.get("verifier")), "filename": PureWindowsPath(row.get("path") or "").name}
        for key, row in change.get("acceptance", {}).items()
        if isinstance(row, dict) and row.get("path")
    }
    return {
        "reference": reference(change["id"]),
        "title": title,
        "state": state,
        "owner": owner,
        "receiver": receiver,
        "next_owner": next_owner,
        "summary": summary,
        "next_action": next_action,
        "continuation": continuation,
        "blockers": blockers,
        "progress_summary": summary if change.get("dependency_ready") else reader.text(change.get("last_progress_summary")),
        "resume_condition": reader.text(change.get("resume_condition")),
        "executor": reader.person((change.get("current_executor") or {}).get("session")),
        "last_action_summary": reader.text((change.get("last_action") or {}).get("summary")),
        "execution": {
            "summary": reader.text(execution.get("summary")),
            "waiting_on": reader.text(execution.get("waiting_on")),
            "next_owner": reader.person(execution.get("next_owner")),
        },
        "acceptance": evidence,
        "text": "\n".join(lines),
        "references": reader.references,
    }


def stage_view(item, change, catalog=None, tasks=(), *, actionable=False):
    from .briefing import task_next, task_stage

    stage = item.get("stage", {})
    handoff = stage.get("handoff") or {}
    reader = Reader([change.get("owner"), item.get("recipient"), stage.get("owner")], catalog, tasks)
    title = reader.task(change)
    release = stage.get("release")
    prerequisite = stage.get("prerequisite")
    if prerequisite:
        summary = "前置已交付 · " + reader.task(prerequisite)
    elif item["kind"] in {"create", "assign"}:
        summary = "" if actionable else "待负责人领取"
    else:
        summary = (
            ("已采用 " + release["version"] + " · 提交 " + reader.text(release["commit"]))
            if release
            else reader.text(handoff.get("result") or change.get("last_progress_summary") or "阶段结果已保存")
        )
    ref = delivery_reference(item)
    current_stage = "可接续" if prerequisite and actionable else task_stage(change)
    next_action, continuation = task_next(change, current_stage)
    lines = ["APM交接〔" + ref + "〕", "任务：" + title]
    if summary:
        lines.append("结论：" + summary)
    lines.append("当前：" + (current_stage or STATES.get(change.get("state"), change.get("state") or "待核对")))
    if actionable:
        lines.append("下一步（" + reader.person(item.get("recipient")) + "）：" + reader.text(next_action or "待明确"))
    else:
        lines.extend(
            [
                "负责：" + reader.person(change.get("owner")) + "；接收：" + reader.person(item.get("recipient")),
                "下一步：" + reader.text(next_action or "待明确"),
            ]
        )
    if continuation:
        lines.append("接续安排：" + reader.text(continuation))
    if handoff.get("next_action") and handoff["next_action"] != change.get("next_action"):
        lines.append("交接时安排：" + reader.text(handoff["next_action"]))
    blockers = [] if prerequisite and actionable else [reader.text(x) for x in current_blockers(change, change.get("handoff") or {})]
    if blockers:
        lines.append("阻塞：" + "；".join(blockers))
    artifacts = []
    for item_ref in handoff.get("artifacts", []):
        label = reader.text(PureWindowsPath(item_ref["path"]).name)
        reader.keep(item_ref["path"], "A", label)
        artifacts.append(label)
    if prerequisite and prerequisite.get("artifact"):
        path = prerequisite["artifact"]["path"]
        label = PureWindowsPath(path).name
        reader.keep(path, "A", label)
        artifacts.append(label)
    if artifacts:
        lines.append("原件：" + "、".join(artifacts))
    if not actionable:
        statuses = {
            "local_recorded": "已入账", "acknowledged": "已接收", "superseded": "已被后续状态替代",
            "pending": "待投递", "queued": "已入桌面队列", "dispatching": "正在投递", "delivery_uncertain": "待核对投递",
        }
        receipt = "已接收" if item.get("work_receipt") else statuses.get(item["status"], item["status"])
        lines.append("投递记录：" + str(receipt))
    return {
        "reference": ref,
        "task_reference": reference(change["id"]),
        "text": "\n".join(lines),
        "references": reader.references,
        "metadata": {
            "delivery_id": item["id"],
            "task_id": change["id"],
            "recipient": item.get("recipient"),
            "event_revision": item["revision"],
            "current_revision": change["revision"],
        },
    }


def notification_matches(text_val, item):
    return isinstance(text_val, str) and any(
        text_val.startswith(marker) for marker in ("APM交接〔" + delivery_reference(item) + "〕", "APM阶段事件 " + item["id"] + "：")
    )


def notification_in_input(content, item):
    if isinstance(content, str):
        return notification_matches(content, item)
    if isinstance(content, list):
        return any(notification_in_input(row, item) for row in content)
    if isinstance(content, dict):
        return notification_matches(content.get("text"), item)
    return False


def decorate_tasks(changes, catalog=None):
    catalog = {} if catalog is None else catalog
    for row in changes:
        row["readable"] = task_view(row, catalog, changes)


def result_text(value):
    if isinstance(value, list):
        return "\n\n".join(result_text(row) for row in value) or "当前收件为空"
    if value.get("readable"):
        return value["readable"]["text"]
    if value.get("change"):
        return task_view(value["change"])["text"]
    if value.get("delivery"):
        return result_text(value["delivery"])
    if "items" in value:
        return result_text(value["items"]) if value["items"] else "当前筛选 0 项"
    return "操作已完成，完整关联见原件或JSON结果"


def event_view(event, tasks=(), catalog=None):
    payload = event["payload"]
    request = payload.get("request", {})
    result = payload.get("result", {})
    reader = Reader([request.get("initiator_session"), (request.get("identity") or {}).get("session")], catalog, tasks)
    summary = (
        (result.get("observation") or {}).get("tool_fact", {}).get("summary")
        or (request.get("handoff") or {}).get("result")
        or request.get("summary")
        or request.get("next_action")
        or request.get("source_ref")
        or (request.get("change") or {}).get("title")
        or "运行事实已保存"
    )
    release = result.get("release")
    if release:
        summary = "已采用 " + release["version"] + " · 提交 " + release["commit"]
    return {"summary": reader.text(summary), "references": reader.references}
