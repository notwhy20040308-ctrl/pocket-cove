"""Business CLI driving the same HTTP service used by the web workbench."""

import argparse
from datetime import datetime, timedelta, timezone
import hashlib
import json
from pathlib import Path
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid

from ..domain.errors import file_digest
from ..domain.views.presentation import resolve_reference, result_text
from ..executors.dispatcher import drain
from ..storage.files import spool, write_json
from ..storage.ledger import Runtime
from ..storage.sync_store import install
from .agent_cli import format_agent_text, handle_apm_agent_command, register_apm_agent_command, wants_text_output
from .backlog_cli import handle_backlog_command, register_backlog_subcommands
from .config import default_session_id
from .coordinator_cli import handle_coordinator_command, register_coordinator_subcommands
from .swarm_cli import handle_swarm_command, register_swarm_subcommands

_DIRECT_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def call(connection, route, body=None, method=None):
    req = urllib.request.Request(
        connection["url"] + route,
        data=json.dumps(body, ensure_ascii=False).encode() if body is not None else None,
        headers={"Authorization": "Bearer " + connection["token"], "Content-Type": "application/json"},
        method=method or ("POST" if body is not None else "GET"),
    )
    with _DIRECT_OPENER.open(req, timeout=10) as response:
        return json.load(response)


def command_call(connection, body, *, caller=call):
    try:
        result = caller(connection, "/api/command", body)
        if result.get("change") or result.get("run"):
            try:
                command_snapshot(connection, caller=caller)
            except (OSError, ValueError, urllib.error.URLError):
                pass
        return result
    except urllib.error.HTTPError:
        raise
    except (urllib.error.URLError, TimeoutError, OSError):
        path = spool(connection["root"], body)
        return {
            "delivery": "pending",
            "layer": "transport",
            "operation_id": body["operation_id"],
            "spool_ref": str(path),
            "detail": "请求已保存在本地队列，事项状态以服务重放回执为准",
        }


def command_snapshot(connection, *, caller=call):
    path = Path(connection["root"]) / "cli-overview.json"
    try:
        snapshot = caller(connection, "/api/overview")
        write_json(path, snapshot)
        return snapshot
    except urllib.error.HTTPError:
        raise
    except (urllib.error.URLError, TimeoutError, OSError):
        return json.loads(path.read_text(encoding="utf-8"))


def history_queue_item(entity):
    linked = entity.get("linked_work")
    result = {k: entity.get(k) for k in ("id", "project_id", "title", "current", "freshness")}
    if linked:
        result.update(
            source_current=entity["current"],
            linked_work=linked,
            current={
                "state": linked["state"],
                "owner": linked.get("owner"),
                "next_action": linked.get("next_action"),
                "runtime_task_id": linked["id"],
                "runtime_task_revision": linked["revision"],
            },
        )
        if linked["needs_review"]:
            result["freshness"] = "needs_review"
    return result


def current_change(snapshot, session, task_id=None, include_closed=False, assignments=()):
    if task_id:
        return resolve_reference(task_id, snapshot["changes"])
    assigned = {a["run_id"] for a in assignments if a.get("enabled") and a["identity"]["session"] == session}
    runs = [r for r in snapshot["runs"] if r["session"] == session or r["id"] in assigned]
    ids = {r["change_id"] for r in runs if r["state"] in {"active", "submitted"}}
    matches = [t for t in snapshot["changes"] if t["id"] in ids and t["state"] not in {"done", "cancelled"}]
    active = [t for t in matches if t.get("active_run_id") in {r["id"] for r in runs} and t["state"] == "active"]
    matches = active or matches
    if not matches:
        matches = [t for t in snapshot["changes"] if t.get("owner") == session and t["state"] == "ready"]
    if not matches and include_closed and runs:
        latest = max(runs, key=lambda r: r.get("started_at", ""))
        matches = [t for t in snapshot["changes"] if t["id"] == latest["change_id"]]
    if len(matches) != 1:
        raise ValueError("请指定事项ID；本会话可接续事项：" + ", ".join(t["id"] for t in matches))
    return matches[0]


def session_change(connection, snapshot, session, task_id=None, include_closed=False, *, caller=call):
    if task_id:
        return current_change(snapshot, session, task_id)
    try:
        assignments = caller(connection, "/api/sync/sessions?session=" + urllib.parse.quote(session))
    except urllib.error.HTTPError:
        raise
    except (urllib.error.URLError, TimeoutError, OSError):
        return current_change(snapshot, session, include_closed=include_closed)
    return current_change(snapshot, session, task_id, include_closed, assignments)


def handoff_args(parser):
    parser.add_argument("--result", help="当前成果")
    parser.add_argument("--validated-scope", help="实际验证范围")
    parser.add_argument("--blocker", action="append", default=[], help="当前阻塞，可重复")


def make_handoff(args):
    if not args.result or not args.validated_scope:
        raise ValueError("交接填写 --result 当前成果 与 --validated-scope 实际验证范围")
    artifacts = args.artifact if isinstance(args.artifact, list) else [args.artifact]
    return {
        "result": args.result,
        "validated_scope": args.validated_scope,
        "blockers": args.blocker,
        "next_action": args.next,
        "receiver": args.receiver,
        "artifacts": [{"path": str(Path(p).resolve()), "sha256": file_digest(p)} for p in artifacts],
    }


def text_argument(value):
    value = " ".join(value) if isinstance(value, list) else value
    return value[1:-1] if isinstance(value, str) and len(value) >= 2 and value.startswith('"') and value.endswith('"') else value


def build_parser():
    parser = argparse.ArgumentParser(description="AI CLI：接纳、领取、进展、交付与验收，同源GUI")
    parser.add_argument("--connection", required=True, help="本机服务connection.json")
    parser.add_argument("--session", default=default_session_id())
    parser.add_argument("--operation", help="重试同一命令时沿用原ID")
    sub = parser.add_subparsers(dest="command", required=True)
    setup = sub.add_parser("sync-install")
    setup.add_argument("--policy", required=True)
    sub.add_parser("sync-drain")
    registration = sub.add_parser("session-register")
    registration.add_argument("--file", required=True)
    sub.add_parser("inbox").add_argument("--all", action="store_true", help="查看包括历史交接在内的完整收件")
    ack = sub.add_parser("inbox-ack")
    ack.add_argument("id")
    ack.add_argument("--receipt", required=True)
    sub.add_parser("retry").add_argument("operation_id", help="重放原请求，沿用原修订与指纹")
    handoff = sub.add_parser("handoff")
    handoff.add_argument("id", nargs="?")
    handoff.add_argument("--file")
    handoff_args(handoff)
    handoff.add_argument("--artifact", action="append", help="原件路径；每次一个文件，可重复 --artifact")
    handoff.add_argument("--receiver")
    handoff.add_argument("--next")
    release = sub.add_parser("release")
    release.add_argument("id", nargs="?")
    release.add_argument("--file")
    release.add_argument("--adoption", help="源码采用回执，自动保存原件指纹")
    release.add_argument("--source", help="本次采用的原始依据")
    release.add_argument("--deployment", help="部署原件，自动计算文件指纹")
    release.add_argument("--outcome", help="部署结果原件")
    sub.add_parser("next")
    overview = sub.add_parser("overview")
    overview.add_argument("--project")
    work = sub.add_parser("list", help="按项目和问题查找当前事项、责任与实际写域")
    work.add_argument("--project")
    work.add_argument("--query")
    work.add_argument("--state", choices=["all", "ready", "active", "waiting", "paused", "done", "cancelled", "failed"])
    work.add_argument("--limit", type=int, default=12)
    sub.add_parser("projects", help="发现已接纳的项目和写域")
    sub.add_parser("version", help="正式服务采用的提交、源码指纹和启动时间")
    evidence = sub.add_parser("evidence-root", help="登记当前事项已批准的实际证据目录")
    evidence.add_argument("id")
    for field in ("path", "source", "approval"):
        evidence.add_argument("--" + field, required=True)
    relate = sub.add_parser("relate", help="关联已确认属于同一工作的事项")
    relate.add_argument("id")
    relate.add_argument("--with", dest="related_tasks", action="append", required=True, help="相关事项ID；每次一个，可重复 --with")
    relate.add_argument("--source", required=True)
    preg = sub.add_parser("project-register", help="接纳已批准项目及其证据目录")
    for field in ("project", "write-root", "evidence-root", "source", "approval"):
        preg.add_argument("--" + field, required=True)
    brief = sub.add_parser("brief", help="项目目标、范围、当前进展与接续摘要")
    brief.add_argument("--project")
    brief.add_argument("--task")
    brief.add_argument("--text", action="store_true", help="输出可直接交给接续会话的摘要")
    brief.add_argument("--full", action="store_true", help="读取完整来源、验收和历史接续")
    sub.add_parser("history").add_argument("--include-out-of-scope", action="store_true")
    hnext = sub.add_parser("history-next")
    hnext.add_argument("--limit", type=int, default=10)
    hnext.add_argument("--project")
    sub.add_parser("history-show").add_argument("id")
    sub.add_parser("history-import").add_argument("--file", required=True)
    sub.add_parser("history-sync").add_argument("--source", action="append", help="来源ID；每次一个，可重复 --source")
    events = sub.add_parser("events")
    events.add_argument("--after", type=int, default=0)
    events.add_argument("--task", help="按事项读取流转和工具事实")
    events.add_argument("--latest", action="store_true", help="读取最近一批记录")
    events.add_argument("--limit", type=int, default=200)
    sub.add_parser("show").add_argument("id", nargs="?")
    mapping = sub.add_parser("criteria")
    mapping.add_argument("id")
    mapping.add_argument("--file", required=True)
    mapping.add_argument("--source", required=True)
    mapping.add_argument("--evidence-root")
    create_cmd = sub.add_parser("create")
    create_cmd.add_argument("--write-scope", action="append", help="工作树内的相对写域，可重复填写")
    create_cmd.add_argument("--write-root", help="当前账本已接纳项目的工作目录；省略采用管理器工程")
    create_cmd.add_argument("--evidence-root", help="本目标已批准的实际证据目录；省略采用项目默认目录")
    create_cmd.add_argument("--owner", help="默认采用当前会话")
    create_cmd.add_argument("--id", help="默认自动生成事项ID")
    create_cmd.add_argument("--unblocks", help="此事项验收完成后可接续的下游事项 ID 或 T 短引用")
    create_cmd.add_argument("--parent", help="父任务 ID 或 T 短引用")
    create_cmd.add_argument("--depends-on", action="append", help="前置依赖事项 ID 或 T 短引用，可重复")
    create_cmd.add_argument("--verifier-cmd", help="可选独立只读验收命令，合入前自动在 worktree 执行")
    create_cmd.add_argument("--verifier-protect", action="append", help="受保护的相对文件路径，可重复，建单时锁定 SHA-256")
    create_cmd.add_argument("--verifier-timeout", type=int, help="独立只读验收命令超时秒数，默认 120")
    for name in ("title", "project", "next", "source", "approval"):
        create_cmd.add_argument("--" + name, required=True)
    create_cmd.add_argument("--criterion", action="append", required=True, help="每次一个验收条件文本，可重复 --criterion；自动编号c1、c2…")
    for action in ("start", "progress", "wait", "fail", "submit", "rework", "assign", "accept", "complete", "pause", "resume", "expand-write-scope"):
        p = sub.add_parser(action)
        p.add_argument("id", nargs="?", help="省略时采用当前会话的唯一事项")
        if action in ("progress", "wait", "fail", "rework", "assign", "submit"):
            p.add_argument("--next", required=True)
        if action in {"progress", "wait", "fail"}:
            p.add_argument("--summary", required=True)
        if action in {"wait", "fail"}:
            p.add_argument("--on", required=True, help="等待的对象或具体阻塞")
            p.add_argument("--next-owner", help="下一步责任者，默认当前负责人")
            p.add_argument("--source", required=True, help="本次等待或失败的实际依据")
        if action == "fail":
            p.add_argument("--layer", required=True, choices=["tool_before_process", "apm_business", "execution"], help="失败发生层")
        if action == "assign":
            p.add_argument("--owner", required=True)
        if action == "expand-write-scope":
            p.add_argument("--write-scope", action="append", required=True)
        if action == "submit":
            p.add_argument("--release-ref", help="发布清单引用")
            p.add_argument("--artifact", required=True)
            p.add_argument("--receiver", required=True)
            p.add_argument("--validation", required=True)
            p.add_argument("--handoff", help="成果、验证范围、阻塞、下一步与接收人JSON")
            handoff_args(p)
        if action in ("rework", "accept", "complete", "pause", "resume"):
            p.add_argument("--source", required=True)
        if action == "pause":
            p.add_argument("--condition", required=True)
        if action == "resume":
            p.add_argument("--evidence", required=True, help="一个证据文件路径；含空格时加引号")
            p.add_argument("--verifier", required=True)
            p.add_argument("--start", action="store_true", help="恢复并领取事项")
            p.add_argument("--next", help="等待验收的事项需要提供已授权的下一步")
        if action == "accept":
            p.add_argument("--criterion", action="append", required=True, help="验收条件ID，可重复；本次条件共用验收结果和核验人")
            p.add_argument("--status", required=True, choices=["pass", "fail"])
            p.add_argument("--evidence", action="append", required=True, help="可共用一份证据，或按条件顺序填写各自的文件路径")
            p.add_argument("--verifier", required=True)
    register_swarm_subcommands(sub)
    register_backlog_subcommands(sub)
    register_coordinator_subcommands(sub)
    register_apm_agent_command(sub)

    text_fields = {"title", "next", "source", "approval", "summary", "result", "validated_scope", "on", "condition", "receipt", "verifier", "blocker", "query", "reason"}
    path_fields = {"artifact", "validation", "adoption", "file", "handoff", "evidence", "write_root", "evidence_root", "deployment", "outcome", "path", "policy", "base_repo"}
    for name, child in sub.choices.items():
        if name in {"show", "list", "inbox", "inbox-ack", "handoff", "submit", "accept", "complete", "progress"}:
            child.add_argument("--text", action="store_true", help="输出人读正文；完整机器关联沿JSON结果及原件读取")
        child.epilog = "WORD 参数的多个词合并为一段文字。路径和标识每次接收一个值，含空格时加引号；多项输入按帮助重复对应选项。"
        for item in child._actions:
            if (item.dest in text_fields and not (name == "history-sync" and item.dest == "source")) or (name in {"create", "swarm-spawn"} and item.dest == "criterion"):
                item.nargs = "+"
                item.metavar = "WORD"
            elif item.dest in path_fields:
                item.metavar = "PATH"
            elif item.dest in {"criterion", "related_tasks", "task", "depends_on"} or (name == "history-sync" and item.dest == "source"):
                item.metavar = "ID"
    return parser


def main(*, caller=call):
    parser = build_parser()
    args = parser.parse_args()
    repeated = {"blocker", "related_tasks", "depends_on", "write_scope", "tags", "issue_ids", "add", "remove", "failed_issue_ids", "members", "issue_projects", "verifier_protect", "coord_aliases"}
    if args.command in {"create", "swarm-spawn"}:
        repeated.add("criterion")
    if args.command == "accept":
        repeated.update({"criterion", "evidence"})
    if args.command == "handoff":
        repeated.add("artifact")
    if args.command == "history-sync":
        repeated.add("source")
    for key, value in vars(args).items():
        if isinstance(value, (str, list)):
            setattr(args, key, [text_argument(v) for v in value] if key in repeated else text_argument(value))
    try:
        if args.command == "accept":
            if len(args.evidence) not in {1, len(args.criterion)}:
                raise ValueError("提供一份共用证据，或为每个条件按顺序提供证据")
            if len(args.criterion) == 1:
                args.criterion, args.evidence = args.criterion[0], args.evidence[0]
        connection = json.loads(Path(args.connection).read_text(encoding="utf-8"))
        if args.command == "retry":
            path = Path(args.connection).resolve().parent / "cli-requests" / (hashlib.sha256(args.operation_id.encode()).hexdigest() + ".json")
            saved = json.loads(path.read_text(encoding="utf-8"))
            body = saved["request"]
            result = command_call(connection, body, caller=caller) if saved.get("route", "/api/command") == "/api/command" else caller(connection, saved["route"], body)
            print(json.dumps(result, ensure_ascii=False))
            return 0
        if args.command in {"sync-install", "sync-drain"}:
            if args.command == "sync-install":
                policy = json.loads(Path(args.policy).read_text(encoding="utf-8"))
                if not policy.get("project") or not policy.get("source_ref"):
                    raise ValueError("同步策略须明确 project 及 source_ref 授权依据")
                runtime = Runtime(connection["root"])
                try:
                    install(runtime)
                finally:
                    runtime.close()
                write_json(Path(connection["root"]) / "sync/policy.json", policy)
            print(json.dumps(drain(connection["root"]), ensure_ascii=False))
            return 0
        if args.command == "session-register":
            body = {"operation_id": args.operation or "registration-" + uuid.uuid4().hex, "action": "register_session", **json.loads(Path(args.file).read_text(encoding="utf-8"))}
            result = caller(connection, "/api/command", body)
            print(json.dumps(result, ensure_ascii=False))
            return 0
        if args.command == "inbox":
            query = {"recipient": args.session, "actionable": "true" if args.text and not args.all else "false"}
            result = caller(connection, "/api/inbox?" + urllib.parse.urlencode(query))
            print(result_text(result) if args.text else json.dumps(result, ensure_ascii=False))
            return 0
        if args.command == "inbox-ack":
            body = {"operation_id": args.operation or "ack-" + uuid.uuid4().hex, "action": "inbox_ack", "delivery_id": args.id, "recipient": args.session, "receipt_ref": args.receipt}
            result = caller(connection, "/api/command", body)
            print(result_text(result) if args.text else json.dumps(result, ensure_ascii=False))
            return 0
        cache = None
        intent_args = vars(args).copy()
        intent_args.pop("text", None)
        intent_args.pop("output_json", None)
        if args.command == "create":
            for opt in ("write_root", "unblocks", "parent", "depends_on", "verifier_cmd", "verifier_protect", "verifier_timeout"):
                if intent_args.get(opt) is None:
                    intent_args.pop(opt, None)
        intent = json.dumps(intent_args, sort_keys=True, ensure_ascii=False)
        if args.operation:
            cache = Path(args.connection).resolve().parent / "cli-requests" / (hashlib.sha256(args.operation.encode()).hexdigest() + ".json")
            if cache.exists():
                saved = json.loads(cache.read_text(encoding="utf-8"))
                if args.command == "history-import" and json.loads(Path(args.file).read_text(encoding="utf-8")) != saved["request"]["manifest"]:
                    raise ValueError("导入清单已变化；请使用新的operation，原请求保持可追溯")
                if saved["intent"] != intent:
                    raise ValueError("同一operation须沿用原命令参数")
                body = saved["request"]
                result = command_call(connection, body, caller=caller) if saved.get("route", "/api/command") == "/api/command" else caller(connection, saved["route"], body)
                print(result_text(result) if getattr(args, "text", False) else json.dumps(result, ensure_ascii=False))
                return 0
        if args.command == "agent":
            result = handle_apm_agent_command(args, connection=connection)
            print(format_agent_text(result) if wants_text_output(args) else json.dumps(result, ensure_ascii=False))
            return 0
        if args.command in {"swarm-spawn", "swarm-land", "swarm-complete", "swarm-abort", "swarm-status", "alerts", "missions"}:
            result = handle_swarm_command(args, connection, caller)
        elif args.command in {"issue", "issues", "idea", "ideas", "batch", "batches"}:
            result = handle_backlog_command(args, connection, caller)
            if isinstance(result, str):
                print(result)
                return 0
        elif args.command in {"coordinator", "coordinators"}:
            result = handle_coordinator_command(args, connection, caller)
            if isinstance(result, str):
                print(result)
                return 0
        elif args.command == "projects":
            result = caller(connection, "/api/projects")
        elif args.command == "version":
            result = caller(connection, "/health")
        elif args.command == "overview":
            query = urllib.parse.urlencode({"project": args.project}) if args.project else ""
            result = caller(connection, "/api/overview" + ("?" + query if query else ""))
        elif args.command == "list":
            query = urllib.parse.urlencode({k: v for k, v in {"project": args.project, "query": args.query, "state": args.state, "limit": args.limit}.items() if v is not None})
            result = caller(connection, "/api/work?" + query)
        elif args.command == "brief":
            query = urllib.parse.urlencode({k: v for k, v in {"project": args.project, "task": args.task, "compact": str(not args.full).lower()}.items() if v})
            result = caller(connection, "/api/brief" + ("?" + query if query else ""))
            if args.text:
                print(result["continuation_text"])
                return 0
        elif args.command == "history":
            result = caller(connection, "/api/history/overview" + ("?include_out_of_scope=true" if args.include_out_of_scope else ""))
        elif args.command == "history-show":
            result = caller(connection, "/api/history/entity/" + urllib.parse.quote(args.id, safe=""))
        elif args.command == "history-next":
            overview = caller(connection, "/api/history/overview")
            if not 1 <= args.limit <= 50:
                raise ValueError("limit须为1..50")
            if args.project and not any(x["id"] == args.project for x in overview["projects"]):
                raise ValueError("项目不在当前已导入范围")
            issues = [x for x in overview["issues"] if x["state"] == "open" and x.get("category") != "source_coverage" and (not args.project or x.get("project_id") == args.project)]
            items = [x for x in overview["entities"] if ((x.get("linked_work") or x.get("current", {})).get("state") not in ("done", "cancelled") or x.get("review_issues") or (x.get("linked_work") or {}).get("needs_review")) and (not args.project or x["project_id"] == args.project)]
            items.sort(key=lambda x: not (x.get("linked_work") or {}).get("needs_review", False))
            result = {"issues": issues[: args.limit], "issues_total": len(issues), "items": [history_queue_item(x) for x in items[: args.limit]], "items_total": len(items), "coverage": overview["coverage"], "detail_command": "APM.cmd history-show <id>"}
        elif args.command in ("history-import", "history-sync"):
            operation = args.operation or uuid.uuid4().hex
            operation = operation if operation.startswith("history:") else "history:" + operation
            body = {"operation_id": operation, "action": "import" if args.command == "history-import" else "sync"}
            if args.command == "history-import":
                body["manifest"] = json.loads(Path(args.file).read_text(encoding="utf-8"))
            else:
                body["source_ids"] = args.source
            if cache:
                cache.parent.mkdir(parents=True, exist_ok=True)
                with cache.open("x", encoding="utf-8") as stream:
                    json.dump({"intent": intent, "request": body, "route": "/api/history/command"}, stream, ensure_ascii=False)
            result = caller(connection, "/api/history/command", body)
        elif args.command == "events":
            params = {"after": args.after, "limit": args.limit, "latest": str(args.latest).lower()}
            if args.task:
                params["task"] = args.task
            result = caller(connection, "/api/events?" + urllib.parse.urlencode(params))
        else:
            snapshot = command_snapshot(connection, caller=caller) if args.command not in {"overview", "next", "show"} else caller(connection, "/api/overview")
            if args.command == "next":
                result = {"items": sorted([x for x in snapshot["changes"] if x["state"] not in ("done", "cancelled", "paused")], key=lambda x: x["review_at"]), "observations_needing_correlation": snapshot["observations_needing_correlation"]}
            elif args.command == "show":
                result = session_change(connection, snapshot, args.session, args.id, include_closed=True, caller=caller)
            else:
                operation = args.operation or "cli-" + uuid.uuid4().hex
                body = _build_command_body(args, connection, snapshot, operation, caller=caller)
                if not cache:
                    cache = Path(args.connection).resolve().parent / "cli-requests" / (hashlib.sha256(operation.encode()).hexdigest() + ".json")
                if cache:
                    cache.parent.mkdir(parents=True, exist_ok=True)
                    with cache.open("x", encoding="utf-8") as stream:
                        json.dump({"intent": intent, "request": body}, stream, ensure_ascii=False)
                result = command_call(connection, body, caller=caller)
        print(result_text(result) if getattr(args, "text", False) else json.dumps(result, ensure_ascii=False))
    except urllib.error.HTTPError as error:
        raw = error.read().decode()
        error.close()
        try:
            detail = json.loads(raw)
        except ValueError:
            detail = {"error": "http_error", "detail": str(error)}
        detail.update(layer="apm_business", delivery="rejected", http_status=error.code)
        if "body" in locals() and body.get("operation_id"):
            detail.update(operation_id=body["operation_id"], retry_command="APM.cmd retry " + body["operation_id"])
        print(json.dumps(detail, ensure_ascii=False), file=sys.stderr)
        return 2
    except (OSError, ValueError, KeyError, StopIteration) as error:
        print(json.dumps({"error": getattr(error, "error_code", "command_failed"), "layer": "cli_input_or_transport", "detail": str(error)}, ensure_ascii=False), file=sys.stderr)
        return 2
    return 0


def _build_command_body(args, connection, snapshot, operation, *, caller=call):
    if args.command == "evidence-root":
        change = current_change(snapshot, args.session, args.id)
        return {"operation_id": operation, "action": "adopt_evidence_root", "change_id": change["id"], "expected_revision": change["revision"], "evidence_root": args.path, "source_ref": args.source, "approval_ref": args.approval, "initiator_session": args.session}
    if args.command == "relate":
        return {"operation_id": operation, "action": "relate_work", "change_id": args.id, "related_tasks": args.related_tasks, "source_ref": args.source}
    if args.command == "project-register":
        return {"operation_id": operation, "action": "register_project", "project": args.project, "write_root": args.write_root, "evidence_root": args.evidence_root, "source_ref": args.source, "approval_ref": args.approval}
    if args.command == "create":
        task_id = args.id or "work-" + hashlib.sha256(operation.encode()).hexdigest()[:12]
        body = {
            "operation_id": operation,
            "action": "create",
            "change": {
                "id": task_id,
                "project": args.project,
                "title": args.title,
                "owner": args.owner or args.session,
                "next_action": args.next,
                "source_ref": args.source,
                "write_root": snapshot["project_root"],
                "review_at": (datetime.now(timezone.utc) + timedelta(days=1)).isoformat(),
                "authorization": {"status": "approved", "ref": args.approval, "scope": args.title},
                "criteria": [{"id": f"c{i+1}", "expected": x, "required": True} for i, x in enumerate(args.criterion)],
                "mode": "real_feature",
            },
            "initiator_session": args.session,
        }
        if args.write_root:
            body["change"]["write_root"] = args.write_root
        if args.write_scope:
            body["change"]["write_scope"] = args.write_scope
        if args.evidence_root:
            body["change"]["evidence_root"] = args.evidence_root
        if args.unblocks:
            body["change"]["unblocks"] = current_change(snapshot, args.session, args.unblocks)["id"]
        if args.parent:
            body["change"]["parent_id"] = current_change(snapshot, args.session, args.parent)["id"]
        if args.depends_on:
            body["change"]["depends_on"] = [current_change(snapshot, args.session, dep)["id"] for dep in args.depends_on]
        if args.verifier_cmd:
            verifier = {"command": args.verifier_cmd}
            if args.verifier_protect:
                verifier["protected_files"] = args.verifier_protect
            if args.verifier_timeout is not None:
                verifier["timeout_seconds"] = args.verifier_timeout
            body["change"]["verifier"] = verifier
        return body

    change = session_change(connection, snapshot, args.session, args.id, include_closed=args.command == "release", caller=caller)
    body = {"operation_id": operation, "action": args.command, "change_id": change["id"], "expected_revision": change["revision"]}
    if args.command in ("start", "progress", "wait", "fail", "submit", "handoff", "release", "expand-write-scope"):
        if args.command == "start":
            body["identity"] = {"provider": "apm-managed", "instance": "gui-cli-1", "session": args.session, "workspace": change["write_root"]}
        else:
            run_id = change.get("active_run_id") or ((change.get("submitted_candidate") or {}).get("run_id") if args.command == "release" else None)
            run = next((x for x in snapshot["runs"] if x["id"] == run_id), None)
            if run is None:
                raise ValueError("先领取事项：APM.cmd start " + change["id"])
            registered = caller(connection, "/api/sync/sessions?session=" + urllib.parse.quote(args.session)) if args.command in {"handoff", "release"} or run["session"] != args.session else []
            assignment = next((x for x in registered if x["run_id"] == run["id"] and x["enabled"]), None)
            if run["session"] != args.session and assignment is None:
                raise ValueError("使用领取或明确注册的执行会话；当前领取会话为" + run["session"])
            body.update(identity=assignment["identity"] if assignment else {k: run[k] for k in ("provider", "instance", "session", "workspace")}, run_id=run["id"])
    if args.command == "expand-write-scope":
        body.update(action="expand_write_scope", write_scope=args.write_scope)
    if args.command == "submit" and args.release_ref:
        body["release_ref"] = args.release_ref
    if getattr(args, "next", None) is not None:
        body["next_action"] = args.next
    if hasattr(args, "source"):
        body["source_ref"] = args.source
    if args.command in {"progress", "wait", "fail"}:
        body["summary"] = args.summary
    if args.command in {"wait", "fail"}:
        body.update(action="report_failure" if args.command == "fail" else "wait", waiting_on=args.on, next_owner=args.next_owner or change["owner"])
        if args.command == "fail":
            body["failure_layer"] = args.layer
    if args.command == "assign":
        body["owner"] = args.owner
    if args.command == "submit":
        body.update(artifact=args.artifact, receiver=args.receiver, validation_ref=args.validation)
    if args.command == "submit" and args.handoff:
        body["handoff"] = json.loads(Path(args.handoff).read_text(encoding="utf-8"))
    elif args.command == "submit" and (args.result or args.validated_scope or change.get("sync_registered")):
        body["handoff"] = make_handoff(args)
    if args.command == "handoff":
        if args.file:
            body["handoff"] = json.loads(Path(args.file).read_text(encoding="utf-8"))
        else:
            if not args.artifact:
                raise ValueError("交接使用 --artifact 指向已有成果")
            body["handoff"] = make_handoff(args)
    if args.command == "release":
        if args.file:
            body.update(json.loads(Path(args.file).read_text(encoding="utf-8")), action="record_release")
        elif args.deployment and args.outcome and args.source:
            body.update(action="record_release", source_ref=args.source, deployment={"path": str(Path(args.deployment).resolve()), "sha256": file_digest(args.deployment)}, outcome={"path": str(Path(args.outcome).resolve()), "sha256": file_digest(args.outcome)})
        elif args.adoption and args.source:
            body.update(action="record_release", source_ref=args.source, adoption={"path": str(Path(args.adoption).resolve()), "sha256": file_digest(args.adoption)})
        else:
            raise ValueError("采用使用 --adoption 回执 --source 依据，或沿 --file 原请求")
    if args.command == "accept":
        body.update(action="record_acceptance", status=args.status, verifier=args.verifier)
        if isinstance(args.criterion, list):
            evidence = args.evidence * len(args.criterion) if len(args.evidence) == 1 else args.evidence
            body["checks"] = [{"criterion_id": key, "evidence_path": path} for key, path in zip(args.criterion, evidence, strict=True)]
        else:
            body.update(criterion_id=args.criterion, evidence_path=args.evidence)
    if args.command in {"assign", "accept", "complete", "rework"}:
        body["initiator_session"] = args.session
    if args.command == "pause":
        body["resume_condition"] = args.condition
    if args.command == "criteria":
        body.update(action="map_criteria", criteria=json.loads(Path(args.file).read_text(encoding="utf-8")))
        if args.evidence_root:
            body["evidence_root"] = args.evidence_root
    if args.command == "resume":
        body.update(pause_generation=change["generation"], source_kind="human_record", evidence_ref=args.evidence, verified_by=args.verifier)
        if args.start:
            body.update(claim=True, identity={"provider": "apm-managed", "instance": "gui-cli-1", "session": args.session, "workspace": change["write_root"]})
    return body
