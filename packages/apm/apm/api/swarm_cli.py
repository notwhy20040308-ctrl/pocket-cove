"""CLI subcommands for swarm-spawn, swarm-land, swarm-abort, swarm-status, and alerts."""

import urllib.parse
import uuid


def register_swarm_subcommands(sub):
    spawn = sub.add_parser("swarm-spawn", help="隔离孵化异构蜂群工蜂（写域锁+Worktree+RuntimeBus建会话）")
    spawn.add_argument("--parent", help="父任务 ID")
    spawn.add_argument("--id", help="子任务 ID")
    spawn.add_argument("--project", required=True)
    spawn.add_argument("--title", required=True)
    spawn.add_argument("--platform", "--agent", dest="platform", required=True, help="目标执行平台 ID")
    spawn.add_argument("--base-repo", required=True, help="目标 Git 仓库绝对路径")
    spawn.add_argument("--base-ref", default="HEAD")
    spawn.add_argument("--target-branch")
    spawn.add_argument("--role", default="worker", choices=["worker", "reviewer"])
    spawn.add_argument("--model")
    spawn.add_argument("--thinking", help="模型思考强度档位（如 low/medium/high/xhigh/max）")
    spawn.add_argument("--approval-policy", dest="approval_policy", help="执行审批策略")
    spawn.add_argument("--sandbox", help="执行沙箱策略")
    spawn.add_argument("--session-cwd", dest="session_cwd", help="可选统一会话分组工作目录（避免多工蜂在桌面端分散建组）")
    spawn.add_argument("--write-scope", action="append", help="相对仓库写域，可重复")
    spawn.add_argument("--depends-on", action="append", help="前置依赖任务 ID，可重复")
    spawn.add_argument("--criterion", action="append", required=True, help="验收条件，可重复")
    spawn.add_argument("--next", required=True)
    spawn.add_argument("--source", required=True)
    spawn.add_argument("--approval", required=True)
    spawn.add_argument("--evidence-root")
    spawn.add_argument("--max-tokens", type=int)
    spawn.add_argument("--stall-timeout", type=int)
    spawn.add_argument("--budget-auto-stop", action="store_true", help="预算超限时允许哨兵自动暂停并急停工蜂")
    spawn.add_argument("--max-consecutive-failures", type=int, help="连续失败熔断阈值，达到后哨兵自动暂停并急停工蜂")
    spawn.add_argument("--verifier-cmd", help="可选独立只读验收命令，合入前自动在 worktree 执行")
    spawn.add_argument("--verifier-protect", action="append", help="受保护的相对文件路径，可重复，建单时锁定 SHA-256")
    spawn.add_argument("--verifier-timeout", type=int, help="独立只读验收命令超时秒数，默认 120")
    spawn.add_argument("--auto-wake", action="store_true")
    spawn.add_argument("--reuse-session")

    status = sub.add_parser("swarm-status", help="查看活跃蜂群主题与状态")
    status.add_argument("--parent")
    status.add_argument("--status", choices=["working", "standby", "attention", "ended"])

    alerts = sub.add_parser("alerts", help="读取 APM 哨兵告警流")
    alerts.add_argument("--after", type=int, default=0)
    alerts.add_argument("--limit", type=int, default=50)
    alerts.add_argument("--order", default="asc", choices=["asc", "desc"])

    missions = sub.add_parser("missions", help="查询或操作蜂群主题编队（Mission 4 态 4 接口）")
    msub = missions.add_subparsers(dest="mission_action", required=True)
    mlist = msub.add_parser("list", help="列出蜂群主题与成员四态")
    mlist.add_argument("--project")
    mlist.add_argument("--state", choices=["working", "standby", "attention", "ended"])
    mlist.add_argument("--active-only", action="store_true")
    mget = msub.add_parser("get", help="查看单个蜂群主题详情")
    mget.add_argument("mission_id")
    msettle = msub.add_parser("settle", help="结项指定成员或整组一键结项")
    msettle.add_argument("mission_id")
    msettle.add_argument("--member", action="append", dest="members")
    msettle.add_argument("--strategy", default="no-ff", choices=["no-ff", "squash"])
    msettle.add_argument("--archive-session", action="store_true")
    msettle.add_argument("--source", default="cli:missions-settle")
    mhalt = msub.add_parser("halt", help="急停指定成员或组内活跃成员")
    mhalt.add_argument("mission_id")
    mhalt.add_argument("--member", action="append", dest="members")
    mhalt.add_argument("--mode", default="pause", choices=["pause", "cancel"])
    mhalt.add_argument("--reason", default="operator_halt")
    mhalt.add_argument("--source", default="cli:missions-halt")
    mhalt.add_argument("--force", action="store_true")


def handle_swarm_command(args, connection, caller):
    op = args.operation or f"{args.command}-{uuid.uuid4().hex[:12]}"
    if args.command == "swarm-spawn":
        mission_id = args.parent or f"standalone--{args.project}"
        body = {
            "operation_id": op,
            "parent_id": args.parent,
            "id": args.id,
            "project": args.project,
            "title": args.title,
            "platform": args.platform,
            "base_repo": args.base_repo,
            "base_ref": args.base_ref,
            "target_branch": args.target_branch,
            "role": args.role,
            "model": args.model,
            "thinking": args.thinking,
            "approval_policy": args.approval_policy,
            "sandbox": args.sandbox,
            "session_cwd": args.session_cwd,
            "write_scope": args.write_scope,
            "depends_on": args.depends_on,
            "criteria": [{"id": f"c{i+1}", "expected": x, "required": True} for i, x in enumerate(args.criterion)],
            "next_action": args.next,
            "source_ref": args.source,
            "approval_ref": args.approval,
            "evidence_root": args.evidence_root,
            "auto_wake": args.auto_wake,
            "reuse_session": args.reuse_session,
        }
        budget = {}
        if args.max_tokens:
            budget["max_total_tokens"] = args.max_tokens
        if args.stall_timeout:
            budget["stall_timeout_seconds"] = args.stall_timeout
        if args.budget_auto_stop:
            budget["auto_stop"] = True
        if args.max_consecutive_failures:
            budget["max_consecutive_failures"] = args.max_consecutive_failures
        if budget:
            body["budget"] = budget
        if args.verifier_cmd:
            verifier = {"command": args.verifier_cmd}
            if args.verifier_protect:
                verifier["protected_files"] = args.verifier_protect
            if args.verifier_timeout is not None:
                verifier["timeout_seconds"] = args.verifier_timeout
            body["verifier"] = verifier
        return caller(
            connection,
            f"/api/swarm/missions/{urllib.parse.quote(mission_id, safe='')}/dispatch",
            {k: v for k, v in body.items() if v is not None},
        )
    if args.command == "swarm-status":
        params = {k: v for k, v in {"state": args.status}.items() if v}
        qs = ("?" + urllib.parse.urlencode(params)) if params else ""
        if args.parent:
            return caller(connection, f"/api/swarm/missions/{urllib.parse.quote(args.parent, safe='')}{qs}")
        return caller(connection, "/api/swarm/missions" + qs)
    if args.command == "alerts":
        qs = urllib.parse.urlencode({"after": args.after, "limit": args.limit, "order": getattr(args, "order", "asc")})
        return caller(connection, "/api/alerts?" + qs)
    if args.command == "missions":
        act = args.mission_action
        if act == "list":
            params = {k: v for k, v in {"project": args.project, "state": args.state}.items() if v}
            if args.active_only:
                params["include_ended"] = "false"
            qs = ("?" + urllib.parse.urlencode(params)) if params else ""
            return caller(connection, "/api/swarm/missions" + qs)
        if act == "get":
            return caller(connection, "/api/swarm/missions/" + urllib.parse.quote(args.mission_id, safe=""))
        if act == "settle":
            body = {"operation_id": op, "strategy": args.strategy, "archive_session": args.archive_session, "source_ref": args.source}
            if args.members:
                body["member_ids"] = args.members
            return caller(connection, f"/api/swarm/missions/{urllib.parse.quote(args.mission_id, safe='')}/settle", body)
        if act == "halt":
            body = {"operation_id": op, "mode": args.mode, "reason": args.reason, "source_ref": args.source, "force": args.force}
            if args.members:
                body["member_ids"] = args.members
            return caller(connection, f"/api/swarm/missions/{urllib.parse.quote(args.mission_id, safe='')}/halt", body)
    return None
