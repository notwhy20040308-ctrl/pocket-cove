"""CLI subcommands for Issue, Idea, and Batch train operations."""

import urllib.parse

from .issue_views import field_names, issue_summary, list_view, nonnegative_count


def _add_json_compat(parser):
    parser.add_argument("--json", dest="output_json", action="store_true", help="输出 JSON（默认行为，显式传参兼容）")
    return parser


def register_backlog_subcommands(sub):
    # --- issue ---
    issue = sub.add_parser("issue", aliases=["issues"], help="问题单列表、进度摘要和登记")
    issue_sub = issue.add_subparsers(dest="issue_action", required=True)

    il = _add_json_compat(issue_sub.add_parser("list", help="列出问题单"))
    il.add_argument("--project", dest="issue_projects", metavar="PROJECT", action="append",
                    help="项目登记名，可重复指定多个名称合并查看")
    il.add_argument("--status")
    il.add_argument("--severity", choices=["p0", "p1", "p2"])
    il.add_argument("--batch")
    il.add_argument("--dispatch-state", dest="dispatch_state", choices=["unassigned", "pending_pickup", "assigned", "in_progress"])
    il.add_argument("--assignee", dest="assignee_session_id")
    il.add_argument("--query")
    il.add_argument("--open", action="store_true", help="只看未结单，含待验收")
    il.add_argument("--fields", type=field_names, metavar="列名,列名", help="按指定顺序输出字段")
    il.add_argument("--table", action="store_true", help="按列显示，默认含编号、优先级、状态、负责人和标题")

    summary = _add_json_compat(issue_sub.add_parser("summary", help="项目问题单进度、待验收和最近修复提交（最多 5 KB）"))
    summary.add_argument("--project", dest="issue_projects", metavar="PROJECT", action="append", required=True,
                         help="项目登记名，可重复指定多个名称合并查看")
    summary.add_argument("--recent", type=nonnegative_count, default=5, help="最多显示几个不同的修复提交")

    ic = _add_json_compat(issue_sub.add_parser("create", help="新建问题单"))
    ic.add_argument("--project", required=True)
    ic.add_argument("--title", required=True)
    ic.add_argument("--description", default="")
    ic.add_argument("--severity", default="p1", choices=["p0", "p1", "p2"])
    ic.add_argument("--module", default="")
    ic.add_argument("--evidence", dest="evidence_ref")
    ic.add_argument("--source", dest="source_ref", default="cli")
    ic.add_argument("--coordinator-session", dest="coordinator_session_id")
    ic.add_argument("--coordinator-label", dest="coordinator_label")
    ic.add_argument("--assignee-session", dest="assignee_session_id")
    ic.add_argument("--assignee-label", dest="assignee_label")
    ic.add_argument("--dispatch-state", dest="dispatch_state", choices=["unassigned", "pending_pickup", "assigned", "in_progress"])
    ic.add_argument("--no-notify", dest="no_notify", action="store_true", help="跳过自动通知统筹会话")

    _add_json_compat(issue_sub.add_parser("show", help="查看问题单详情")).add_argument("id")

    iu = _add_json_compat(issue_sub.add_parser("update", help="更新问题单"))
    iu.add_argument("id")
    iu.add_argument("--title")
    iu.add_argument("--description")
    iu.add_argument("--severity", choices=["p0", "p1", "p2"])
    iu.add_argument("--module")
    iu.add_argument("--status", choices=["open", "pending_acceptance", "closed", "wontfix"])
    iu.add_argument("--evidence", dest="evidence_ref")
    iu.add_argument("--source", dest="source_ref")
    iu.add_argument("--commit", dest="fixed_commit")
    iu.add_argument("--coordinator-session", dest="coordinator_session_id")
    iu.add_argument("--coordinator-label", dest="coordinator_label")
    iu.add_argument("--assignee-session", dest="assignee_session_id")
    iu.add_argument("--assignee-label", dest="assignee_label")
    iu.add_argument("--dispatch-state", dest="dispatch_state", choices=["unassigned", "pending_pickup", "assigned", "in_progress"])
    iu.add_argument("--no-notify", dest="no_notify", action="store_true", help="跳过重开自动通知统筹会话")

    # --- idea ---
    idea = sub.add_parser("idea", aliases=["ideas"], help="发散型灵感池管理（list/create/show/update/promote）")
    idea_sub = idea.add_subparsers(dest="idea_action", required=True)

    idl = _add_json_compat(idea_sub.add_parser("list", help="列出灵感"))
    idl.add_argument("--project")
    idl.add_argument("--status", choices=["inbox", "exploring", "planned", "pending_acceptance", "shipped", "parked"])
    idl.add_argument("--tag")
    idl.add_argument("--query")

    idc = _add_json_compat(idea_sub.add_parser("create", help="记录新灵感"))
    idc.add_argument("--project", required=True)
    idc.add_argument("--title", required=True)
    idc.add_argument("--notes", default="")
    idc.add_argument("--tag", dest="tags", action="append", default=[])
    idc.add_argument("--status", default="inbox", choices=["inbox", "exploring", "planned", "pending_acceptance", "shipped", "parked"])
    idc.add_argument("--source", dest="source_ref", default="cli")

    _add_json_compat(idea_sub.add_parser("show", help="查看灵感详情")).add_argument("id")

    idu = _add_json_compat(idea_sub.add_parser("update", help="更新灵感"))
    idu.add_argument("id")
    idu.add_argument("--title")
    idu.add_argument("--notes")
    idu.add_argument("--append-note")
    idu.add_argument("--tag", dest="tags", action="append")
    idu.add_argument("--status", choices=["inbox", "exploring", "planned", "pending_acceptance", "shipped", "parked"])
    idu.add_argument("--source", dest="source_ref")

    idp = _add_json_compat(idea_sub.add_parser("promote", help="将灵感晋升为 Issue 或关联 Change"))
    idp.add_argument("id")
    idp.add_argument("--target", default="issue", choices=["issue", "change"])
    idp.add_argument("--change-id")
    idp.add_argument("--severity", default="p1", choices=["p0", "p1", "p2"])
    idp.add_argument("--module")
    idp.add_argument("--evidence", dest="evidence_ref")

    # --- batch ---
    batch = sub.add_parser("batch", aliases=["batches"], help="批次列车与 L1/L2/L3 门禁管理")
    batch_sub = batch.add_subparsers(dest="batch_action", required=True)

    bl = _add_json_compat(batch_sub.add_parser("list", help="列出批次列车"))
    bl.add_argument("--project")
    bl.add_argument("--status")

    bc = _add_json_compat(batch_sub.add_parser("create", help="创建批次列车"))
    bc.add_argument("--project", required=True)
    bc.add_argument("--title", required=True)
    bc.add_argument("--issue", dest="issue_ids", action="append", default=[])

    _add_json_compat(batch_sub.add_parser("show", help="查看批次详情")).add_argument("id")

    bi = _add_json_compat(batch_sub.add_parser("issues", help="增减批次关联问题单"))
    bi.add_argument("id")
    bi.add_argument("--add", action="append", default=[])
    bi.add_argument("--remove", action="append", default=[])

    bl1 = _add_json_compat(batch_sub.add_parser("l1", help="记录单条 Issue 的 L1 局部快检结果"))
    bl1.add_argument("id")
    bl1.add_argument("--issue", dest="issue_id", required=True)
    bl1.add_argument("--summary", required=True)
    bl1.add_argument("--commit")
    bl1.add_argument("--failed", action="store_true", help="标记本次 L1 未通过")

    _add_json_compat(batch_sub.add_parser("freeze", help="冻结批次（校验全批 L1 已通过）")).add_argument("id")

    bv = _add_json_compat(batch_sub.add_parser("verify", help="记录批次 L2 全量回归与独立复审结果"))
    bv.add_argument("id")
    bv.add_argument("--status", required=True, choices=["pass", "fail"])
    bv.add_argument("--command", dest="verify_command")
    bv.add_argument("--evidence", dest="evidence_ref")
    bv.add_argument("--verdict", dest="review_verdict")
    bv.add_argument("--candidate-digest", dest="candidate_digest")
    bv.add_argument("--freeze-round", dest="freeze_round", type=int)
    bv.add_argument("--failed-issue", dest="failed_issue_ids", action="append", default=[])

    br = _add_json_compat(batch_sub.add_parser("release", help="记录批次 L3 发版冒烟并原子流转整批 Issue（关闭或待验收）"))
    br.add_argument("id")
    br.add_argument("--version", dest="release_version", required=True)
    br.add_argument("--status", default="pass", choices=["pass", "fail"])
    br.add_argument("--evidence", dest="evidence_ref")
    br.add_argument("--candidate-digest", dest="candidate_digest")
    br.add_argument("--freeze-round", dest="freeze_round", type=int)
    br.add_argument("--failed-issue", dest="failed_issue_ids", action="append", default=[])
    br.add_argument("--await-acceptance", dest="await_acceptance", action="store_true", help="L3 发版后将整批 Issue 转入待人类验收（pending_acceptance）而非直接关闭")


def _qs(params):
    clean = {k: v for k, v in params.items() if v is not None and v != ""}
    return ("?" + urllib.parse.urlencode(clean)) if clean else ""


def _issue_page(connection, caller, projects, **filters):
    def fetch(project):
        return caller(connection, "/api/issues" + _qs({"project": project, **filters}))

    if len(projects) <= 1:
        return fetch(next(iter(projects), None))
    if any(not project.strip() for project in projects):
        raise ValueError("合并项目查询时，每个 --project 都需要指定登记名")

    records = {}
    for project in projects:
        for row in fetch(project)["items"]:
            previous = records.get(row["id"])
            if previous is None or row["updated_at"] >= previous["updated_at"]:
                records[row["id"]] = row
    return {"ok": True, "total": len(records), "items": [records[key] for key in sorted(records)]}


def handle_backlog_command(args, connection, caller):
    if args.command in {"issue", "issues"}:
        act = args.issue_action
        if act in {"summary", "list"}:
            projects = tuple(dict.fromkeys(args.issue_projects or ()))
        if act == "summary":
            page = _issue_page(connection, caller, projects)
            return issue_summary(page["items"], " / ".join(projects), args.recent)
        if act == "list":
            page = _issue_page(connection, caller, projects, status=args.status, severity=args.severity,
                               batch_id=args.batch, dispatch_state=args.dispatch_state,
                               assignee_session_id=args.assignee_session_id, query=args.query)
            return list_view(page, only_open=args.open, fields=args.fields, table=args.table)
        if act == "show":
            return caller(connection, "/api/issues/" + urllib.parse.quote(args.id, safe=""))
        if act == "create":
            body = {
                "project": args.project,
                "title": args.title,
                "description": args.description,
                "severity": args.severity,
                "module": args.module,
                "evidence_ref": args.evidence_ref,
                "source_ref": args.source_ref,
                "coordinator_session_id": args.coordinator_session_id,
                "coordinator_label": args.coordinator_label,
                "assignee_session_id": args.assignee_session_id,
                "assignee_label": args.assignee_label,
                "dispatch_state": args.dispatch_state,
            }
            if args.no_notify:
                body["notify_coordinator"] = False
            if getattr(args, "session", None) and args.session != "local-cli":
                body["actor_session_id"] = args.session
            return caller(connection, "/api/issues", {k: v for k, v in body.items() if v is not None})
        if act == "update":
            body = {
                k: v
                for k, v in {
                    "title": args.title,
                    "description": args.description,
                    "severity": args.severity,
                    "module": args.module,
                    "status": args.status,
                    "evidence_ref": args.evidence_ref,
                    "source_ref": args.source_ref,
                    "fixed_commit": args.fixed_commit,
                    "coordinator_session_id": args.coordinator_session_id,
                    "coordinator_label": args.coordinator_label,
                    "assignee_session_id": args.assignee_session_id,
                    "assignee_label": args.assignee_label,
                    "dispatch_state": args.dispatch_state,
                }.items()
                if v is not None
            }
            if args.no_notify:
                body["notify_coordinator"] = False
            if getattr(args, "session", None) and args.session != "local-cli":
                body["actor_session_id"] = args.session
            return caller(connection, "/api/issues/" + urllib.parse.quote(args.id, safe=""), body, method="PATCH")

    if args.command in {"idea", "ideas"}:
        act = args.idea_action
        if act == "list":
            return caller(connection, "/api/ideas" + _qs({"project": args.project, "status": args.status, "tag": args.tag, "query": args.query}))
        if act == "show":
            return caller(connection, "/api/ideas/" + urllib.parse.quote(args.id, safe=""))
        if act == "create":
            return caller(
                connection,
                "/api/ideas",
                {"project": args.project, "title": args.title, "notes": args.notes, "tags": args.tags, "status": args.status, "source_ref": args.source_ref},
            )
        if act == "update":
            body = {
                k: v
                for k, v in {
                    "title": args.title,
                    "notes": args.notes,
                    "append_note": args.append_note,
                    "tags": args.tags,
                    "status": args.status,
                    "source_ref": args.source_ref,
                }.items()
                if v is not None
            }
            return caller(connection, "/api/ideas/" + urllib.parse.quote(args.id, safe=""), body, method="PATCH")
        if act == "promote":
            body = {
                k: v
                for k, v in {
                    "target": args.target,
                    "change_id": args.change_id,
                    "severity": args.severity,
                    "module": args.module,
                    "evidence_ref": args.evidence_ref,
                }.items()
                if v is not None
            }
            return caller(connection, f"/api/ideas/{urllib.parse.quote(args.id, safe='')}/promote", body)

    if args.command in {"batch", "batches"}:
        act = args.batch_action
        if act == "list":
            return caller(connection, "/api/batches" + _qs({"project": args.project, "status": args.status}))
        if act == "show":
            return caller(connection, "/api/batches/" + urllib.parse.quote(args.id, safe=""))
        if act == "create":
            return caller(connection, "/api/batches", {"project": args.project, "title": args.title, "issue_ids": args.issue_ids})
        if act == "issues":
            return caller(connection, f"/api/batches/{urllib.parse.quote(args.id, safe='')}/issues", {"add": args.add, "remove": args.remove})
        if act == "l1":
            body = {"issue_id": args.issue_id, "passed": not args.failed, "summary": args.summary, "commit": args.commit}
            return caller(connection, f"/api/batches/{urllib.parse.quote(args.id, safe='')}/l1", {k: v for k, v in body.items() if v is not None})
        if act == "freeze":
            return caller(connection, f"/api/batches/{urllib.parse.quote(args.id, safe='')}/freeze", {})
        if act == "verify":
            body = {
                "passed": args.status == "pass",
                "command": args.verify_command,
                "evidence_ref": args.evidence_ref,
                "review_verdict": args.review_verdict,
                "candidate_digest": args.candidate_digest,
                "freeze_round": args.freeze_round,
                "failed_issue_ids": args.failed_issue_ids,
            }
            return caller(connection, f"/api/batches/{urllib.parse.quote(args.id, safe='')}/verify", {k: v for k, v in body.items() if v is not None})
        if act == "release":
            body = {
                "release_version": args.release_version,
                "passed": args.status == "pass",
                "evidence_ref": args.evidence_ref,
                "candidate_digest": args.candidate_digest,
                "freeze_round": args.freeze_round,
                "failed_issue_ids": args.failed_issue_ids,
            }
            if args.await_acceptance:
                body["await_acceptance"] = True
            return caller(connection, f"/api/batches/{urllib.parse.quote(args.id, safe='')}/release", {k: v for k, v in body.items() if v is not None})
    return None
