"""CLI subcommands for per-project coordinator hot-switching and atomic handoff."""

import urllib.parse


def _add_json_compat(parser):
    parser.add_argument("--json", dest="output_json", action="store_true", help="输出 JSON（默认行为，显式传参兼容）")
    return parser


def register_coordinator_subcommands(sub):
    coord = sub.add_parser(
        "coordinator",
        aliases=["coordinators"],
        help="按项目热配置主统筹与一键交接（list/show/set/unset/handoff）",
    )
    coord_sub = coord.add_subparsers(dest="coordinator_action", required=True)

    cl = _add_json_compat(coord_sub.add_parser("list", help="列出所有项目的当前主统筹与未结单数"))
    cl.add_argument("--table", action="store_true", help="按表格式输出")

    cs = _add_json_compat(coord_sub.add_parser("show", help="查看指定项目当前生效的主统筹"))
    cs.add_argument("--project", required=True)

    cset = _add_json_compat(coord_sub.add_parser("set", help="热绑定或更新项目主统筹（即时生效，无需重启）"))
    cset.add_argument("--project", required=True)
    cset.add_argument("--session", dest="coord_session_id", required=True, help="目标主统筹会话ID")
    cset.add_argument("--label", help="主统筹显示名称")
    cset.add_argument("--alias", dest="coord_aliases", action="append", help="项目别名，可重复指定")
    cset.add_argument("--note", help="备注说明")

    cunset = _add_json_compat(coord_sub.add_parser("unset", help="解绑项目主统筹"))
    cunset.add_argument("--project", required=True)

    ch = _add_json_compat(coord_sub.add_parser("handoff", help="一键交接项目主统筹：原子换绑、改挂未结单并生成交接摘要"))
    ch.add_argument("--project", required=True)
    ch.add_argument("--to", dest="to_session_id", required=True, help="接班主统筹会话ID")
    ch.add_argument("--label", dest="to_label", help="接班主统筹名称")
    ch.add_argument("--from", dest="from_session_id", help="显式指定旧主统筹会话ID（默认取当前绑定）")
    ch.add_argument("--include-assigned", action="store_true", help="同时将旧主统筹名下直接认领(assignee)的未结单转交新统筹")
    ch.add_argument("--no-unassigned-issues", action="store_true", help="不自动补挂当前未填 coordinator 的历史未结单")
    ch.add_argument("--alias", dest="coord_aliases", action="append", help="补充登记的项目别名，可重复指定")
    ch.add_argument("--note", help="交接说明")
    ch.add_argument("--notify", action="store_true", help="交接完成后经 RuntimeBus 给接班会话发送紧凑接班摘要")
    ch.add_argument("--text", action="store_true", help="输出可直接交给接班会话的纯文本摘要")


def _format_coordinator_table(payload):
    items = payload.get("items") or []
    if not items:
        fallback = payload.get("fallback_coordinator_session_id")
        return f"暂无按项目绑定的主统筹（全局兜底: {fallback or '无'}）"
    lines = ["PROJECT | SESSION | LABEL | OPEN/PENDING | ALIASES"]
    for item in items:
        counts = item.get("issue_counts") or {}
        aliases = ", ".join(item.get("aliases") or []) or "-"
        lines.append(
            f"{item['project']} | {item['session_id']} | {item.get('label') or '-'} | "
            f"{counts.get('open', 0)}/{counts.get('pending_acceptance', 0)} | {aliases}"
        )
    return "\n".join(lines)


def handle_coordinator_command(args, connection, caller):
    act = args.coordinator_action
    if act == "list":
        result = caller(connection, "/api/projects/coordinators")
        return _format_coordinator_table(result) if args.table else result
    if act == "show":
        return caller(connection, "/api/projects/" + urllib.parse.quote(args.project, safe="") + "/coordinator")
    if act == "set":
        body = {"session_id": args.coord_session_id}
        if args.label is not None:
            body["label"] = args.label
        if args.coord_aliases is not None:
            body["aliases"] = args.coord_aliases
        if args.note is not None:
            body["note"] = args.note
        return caller(
            connection,
            "/api/projects/" + urllib.parse.quote(args.project, safe="") + "/coordinator",
            body,
            method="PUT",
        )
    if act == "unset":
        return caller(
            connection,
            "/api/projects/" + urllib.parse.quote(args.project, safe="") + "/coordinator",
            method="DELETE",
        )
    if act == "handoff":
        body = {
            "to_session_id": args.to_session_id,
            "include_assigned": bool(args.include_assigned),
            "include_unassigned_issues": not bool(args.no_unassigned_issues),
            "notify_target": bool(args.notify),
        }
        if args.to_label is not None:
            body["to_label"] = args.to_label
        if args.from_session_id is not None:
            body["from_session_id"] = args.from_session_id
        if args.coord_aliases:
            body["aliases"] = args.coord_aliases
        if args.note is not None:
            body["note"] = args.note
        result = caller(
            connection,
            "/api/projects/" + urllib.parse.quote(args.project, safe="") + "/coordinator/handoff",
            body,
            method="POST",
        )
        return result["handoff_text"] if args.text else result
    raise ValueError(f"Unknown coordinator action: {act}")
