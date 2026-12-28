"""Official standalone AgentBus CLI for AgentPocket (zero SQLite, zero APM dependency)."""

import argparse
import hashlib
import json
from pathlib import Path
import sys
from urllib.error import HTTPError, URLError
import uuid

try:
    from .runtime_bus_client import DEFAULT_ROUTE_PREFIX, RuntimeBusClient, TERMINAL_RECEIPT_STATES
except ImportError:
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    from runtime_bus_client import DEFAULT_ROUTE_PREFIX, RuntimeBusClient, TERMINAL_RECEIPT_STATES


def _add_connection_args(parser: argparse.ArgumentParser, *, suppress_defaults: bool = False) -> None:
    kw = {"default": argparse.SUPPRESS} if suppress_defaults else {}
    parser.add_argument("--config", help="Gateway/AgentBus 配置文件路径（JSON）", **kw)
    parser.add_argument("--url", help="AgentBus 基础 URL（默认读取 agentBusUrl 或 http://127.0.0.1:8898）", **kw)
    parser.add_argument("--token", help="AgentBus Bearer runtimeToken", **kw)
    parser.add_argument("--auth-header", dest="auth_header", help="自定义鉴权请求头，默认 Authorization", **kw)
    parser.add_argument(
        "--route-prefix",
        dest="route_prefix",
        help=f"路由前缀，默认 {DEFAULT_ROUTE_PREFIX}",
        **(kw if suppress_defaults else {"default": DEFAULT_ROUTE_PREFIX}),
    )


def _add_output_args(
    parser: argparse.ArgumentParser,
    *,
    include_text_flag: bool = True,
    suppress_defaults: bool = False,
) -> None:
    kw = {"default": argparse.SUPPRESS} if suppress_defaults else {}
    parser.add_argument("--json", dest="output_json", action="store_true", help="输出机器可读 JSON", **kw)
    if include_text_flag:
        parser.add_argument("--text", dest="output_text", action="store_true", help="输出人读友好摘要", **kw)
    parser.add_argument("--human", dest="output_text", action="store_true", help="输出人读友好摘要", **kw)
    parser.add_argument("--format", dest="output_format", choices=["json", "text"], help="输出格式（json/text）", **kw)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="agentbus",
        description="AgentPocket 官方 AgentBus 控制面 CLI（零 SQLite、零外部账本依赖）",
    )
    _add_connection_args(parser)
    _add_output_args(parser)
    sub = parser.add_subparsers(dest="action", required=True)

    def _decorate(child: argparse.ArgumentParser, *, include_text_flag: bool = True) -> argparse.ArgumentParser:
        _add_connection_args(child, suppress_defaults=True)
        _add_output_args(child, include_text_flag=include_text_flag, suppress_defaults=True)
        return child

    hlt = _decorate(sub.add_parser("health", help="查询 AgentBus 运行态健康检查"))
    hlt.add_argument("--live", action="store_true", help="跳过 readonly 探针，执行完整实时检查")

    plt = _decorate(sub.add_parser("platforms", help="查询执行平台就绪状态与能力矩阵"))
    plt.add_argument("--live", action="store_true", help="执行完整实时平台探测")

    sess = _decorate(sub.add_parser("sessions", help="列出会话（支持按平台与父会话筛选）"))
    sess.add_argument("--platform", "--agent", dest="platform", default="all")
    sess.add_argument("--limit", type=int, default=30)
    sess.add_argument("--include-subagents", dest="include_subagents", action="store_true")
    sess.add_argument("--parent", dest="parent_session_id", help="按父会话 ID 筛选子代理")

    one = _decorate(sub.add_parser("session", help="查看单个会话详情"))
    one.add_argument("session_key", help="目标会话键（如 codex:<id>）")

    msgs = _decorate(sub.add_parser("messages", help="分页读取会话消息历史"))
    msgs.add_argument("session_key", help="目标会话键")
    msgs.add_argument("--limit", type=int, default=20)
    msgs.add_argument("--before", help="向前翻页游标")

    send = _decorate(sub.add_parser("send", help="向会话发送消息（queue/steer/immediate）"), include_text_flag=False)
    send.add_argument("session_key", help="目标会话键")
    send.add_argument("--text", "-m", "--message", dest="message_text", nargs="+", help="发送内容")
    send.add_argument("--text-file", dest="text_file", help="从 UTF-8 文件读取发送内容")
    send.add_argument("--mode", default="queue", choices=["queue", "steer", "immediate"])
    send.add_argument("--expected-turn", dest="expected_turn_id", help="steer 绑定的期望轮次 ID")
    send.add_argument("--fallback-queue", dest="fallback_to_queue", action="store_true", help="即时引导不可用时由服务端同号原子降级排队")
    send.add_argument("--wait", dest="wait_receipt_sec", type=float, default=0.0, help="等待回执终态秒数")
    send.add_argument("--operation", dest="operation_id", help="显式幂等 operationId")

    que = _decorate(sub.add_parser("queue", help="查看或处理会话的已入队消息（list/read/promote/send-now/cancel/delete/skip/check）"))
    que.add_argument("session_key", help="目标会话键")
    que.add_argument(
        "queue_op",
        nargs="?",
        default="list",
        choices=["list", "read", "promote", "send-now", "cancel", "delete", "skip", "check"],
        help="队列操作：list(默认)/read(单条原文)/promote|send-now(立即发送)/cancel|delete(取消删除)/skip(标记跳过)/check(强制核验)",
    )
    que.add_argument("--op", "--target-op", dest="target_operation_id", help="目标排队消息的 operationId")
    que.add_argument("--ref", dest="target_reference", help="目标排队消息的短编号（如 P-3Q5）")
    que.add_argument("--all", dest="cancel_all", action="store_true", help="与 cancel/delete 搭配，取消该会话全部可取消的排队消息")
    que.add_argument("--full", dest="full_text", action="store_true", help="list 时按需拉取完整未截断原文（仅 runtime 生效）")
    que.add_argument("--include-recent", dest="include_recent", action="store_true", help="list 时附带最近操作回执")
    que.add_argument("--limit", type=int, default=20, help="--include-recent 返回条数（1..100，默认 20）")
    que.add_argument("--operation", dest="operation_id", help="外层幂等 operationId（必须与目标排队消息 --op 不同）")

    intr = _decorate(sub.add_parser("interrupt", help="打断当前轮次或紧急止损"))
    intr.add_argument("session_key", help="目标会话键")
    intr.add_argument("--mode", default="interrupt_turn", choices=["interrupt_turn", "emergency_stop"])
    intr.add_argument("--expected-turn", dest="expected_turn_id", help="绑定当前活动轮次 ID")
    intr.add_argument("--keep-queue", dest="keep_queue", action="store_true", help="打断时保留排队消息")
    intr.add_argument("--reason", nargs="+", help="打断原因")
    intr.add_argument("--operation", dest="operation_id", help="显式幂等 operationId")

    crt = _decorate(sub.add_parser("create", help="幂等创建新会话"))
    crt.add_argument("--platform", "--agent", dest="platform", required=True, help="目标平台 ID")
    crt.add_argument("--cwd", required=True, help="工作目录绝对路径")
    crt.add_argument("--title", nargs="+", help="可选会话标题")
    crt.add_argument("--model", help="可选初始模型 ID")
    crt.add_argument("--thinking", help="可选思考强度档位")
    crt.add_argument("--initial-message", "-m", dest="initial_message", nargs="+", help="可选首条消息")
    crt.add_argument("--approval-policy", dest="approval_policy", help="可选审批策略")
    crt.add_argument("--sandbox", help="可选沙盒模式")
    crt.add_argument("--operation", dest="operation_id", help="显式幂等 operationId")

    wt = _decorate(sub.add_parser("wait", help="轮询等待指定 operationId 到达终态"))
    wt.add_argument("operation_id", help="待等待的操作编号")
    wt.add_argument("--timeout", type=float, default=30.0, help="最长等待秒数（默认 30）")
    wt.add_argument("--interval", type=float, default=0.25, help="轮询间隔秒数（默认 0.25）")

    st = _decorate(sub.add_parser("status", help="查看会话轻量运行与审批状态"))
    st.add_argument("session_key", help="目标会话键")

    tel = _decorate(sub.add_parser("telemetry", help="查看会话 Token 与运行遥测"))
    tel.add_argument("session_key", help="目标会话键")
    tel.add_argument("--scope", dest="agent_scope", default="all", choices=["main", "all"])
    tel.add_argument("--include", default="overview")

    mdl = _decorate(sub.add_parser("model", help="查看或切换会话模型与思考强度"))
    mdl.add_argument("session_key", help="目标会话键")
    mdl.add_argument("--show", action="store_true", help="查看当前模型配置与可选档位")
    mdl.add_argument("--set-model", dest="set_model", help="目标模型 ID")
    mdl.add_argument("--thinking", help="思考强度档位")
    mdl.add_argument("--expected-revision", dest="expected_revision", help="期望配置 revision")
    mdl.add_argument("--no-auto-revision", dest="no_auto_revision", action="store_true", help="禁止自动读取 revision")

    arc = _decorate(sub.add_parser("archive", help="归档会话"))
    arc.add_argument("session_key", help="目标会话键")

    vo = _decorate(sub.add_parser("verify-origin", help="校验新建独立审核席的首轮来源与零跨审注入"))
    vo.add_argument("session_key", help="目标会话键")
    vo.add_argument("--create-op", dest="create_operation_id", required=True, help="建窗原始 operationId")
    vo.add_argument("--initial-op", dest="initial_operation_id", help="可选期望 initialOperationId")
    vo.add_argument("--prompt-sha256", dest="expected_prompt_sha256", help="可选期望首条委托 SHA-256")
    vo.add_argument("--prompt-file", dest="prompt_file", help="可选读取原始委托文件并自动计算 SHA-256")
    vo.add_argument("--allow-extra-ops", dest="allow_extra_ops", action="store_true", help="允许首轮之后存在额外发信（默认严禁）")

    return parser


def _join_words(value: Any) -> str | None:
    if value is None:
        return None
    if isinstance(value, list):
        return " ".join(str(part) for part in value).strip()
    return str(value).strip()


def resolve_client(args: argparse.Namespace) -> RuntimeBusClient:
    return RuntimeBusClient.from_env_or_config(
        config_path=getattr(args, "config", None),
        url=getattr(args, "url", None),
        token=getattr(args, "token", None),
        auth_header=getattr(args, "auth_header", None),
        route_prefix=getattr(args, "route_prefix", DEFAULT_ROUTE_PREFIX),
    )


def execute_action(args: argparse.Namespace, bus: RuntimeBusClient) -> dict:
    action = args.action
    op = getattr(args, "operation_id", None) or f"agentbus-{action}-{uuid.uuid4().hex[:12]}"

    if action == "health":
        res = bus.health(readonly=not bool(args.live))
        return {"ok": True, "action": "health", **res}
    if action == "platforms":
        items = bus.platforms(readonly=not bool(args.live))
        return {"ok": True, "action": "platforms", "platforms": items, "total": len(items)}
    if action == "sessions":
        items = bus.list_sessions(
            platform=args.platform,
            limit=args.limit,
            include_subagents=bool(args.include_subagents),
            parent_session_id=args.parent_session_id,
        )
        return {"ok": True, "action": "sessions", "sessions": items, "total": len(items)}
    if action == "session":
        detail = bus.get_session(args.session_key)
        return {"ok": True, "action": "session", "sessionKey": args.session_key, "session": detail}
    if action == "messages":
        page = bus.get_messages(args.session_key, limit=args.limit, before=args.before)
        return {"ok": True, "action": "messages", "sessionKey": args.session_key, **page}
    if action == "send":
        text_file = getattr(args, "text_file", None)
        if args.message_text and text_file:
            raise ValueError("--text 与 --text-file 不能同时使用")
        if text_file:
            msg = Path(text_file).read_text(encoding="utf-8-sig")
        elif args.message_text:
            msg = _join_words(args.message_text) or ""
        else:
            raise ValueError("请提供 --text 或 --text-file 发送内容")
        res = bus.dispatch_message(
            args.session_key,
            operation_id=op,
            text=msg,
            mode=args.mode,
            expected_turn_id=args.expected_turn_id,
            fallback_to_queue=bool(args.fallback_to_queue),
            wait_receipt_sec=float(args.wait_receipt_sec or 0.0),
        )
        return {"ok": True, "action": "send", "sessionKey": args.session_key, **res}
    if action == "queue":
        queue_op = getattr(args, "queue_op", None) or "list"
        explicit_outer = getattr(args, "operation_id", None)
        if queue_op == "list":
            full_text = bool(getattr(args, "full_text", False))
            snapshot = bus.list_queued(args.session_key, full_text=full_text)
            pending = snapshot.get("pendingOperations") or []
            out = {
                "ok": True,
                "action": "queue_list",
                "sessionKey": snapshot.get("sessionKey") or args.session_key,
                "status": snapshot.get("status"),
                "currentTurnId": snapshot.get("currentTurnId"),
                "writable": snapshot.get("writable"),
                "fullText": full_text,
                "pendingOperations": pending,
                "total": len(pending),
                "pendingOperationsTruncated": bool(snapshot.get("pendingOperationsTruncated", False)),
            }
            if bool(getattr(args, "include_recent", False)):
                out["recentOperations"] = bus.list_operations(args.session_key, limit=int(getattr(args, "limit", 20)))
            return out
        if queue_op == "read":
            target_op = getattr(args, "target_operation_id", None)
            target_ref = getattr(args, "target_reference", None)
            if not target_op and not target_ref:
                raise ValueError("queue read 需要指定 --op <operationId> 或 --ref <短编号>")
            receipt = (
                bus.get_operation(target_op, include_text=True)
                if target_op
                else bus.get_operation_by_ref(target_ref, include_text=True)
            )
            if not receipt:
                raise ValueError(f"未找到指定操作回执: {target_op or target_ref}")
            return {"ok": True, "action": "queue_read", "sessionKey": args.session_key, "operation": receipt}
        if bool(getattr(args, "cancel_all", False)):
            if queue_op not in {"cancel", "delete"}:
                raise ValueError("--all 仅支持与 cancel / delete 搭配使用")
            if getattr(args, "target_operation_id", None) or getattr(args, "target_reference", None):
                raise ValueError("--all 不能与 --op 或 --ref 同时使用")
            res = bus.cancel_all_queued(args.session_key, operation_prefix=explicit_outer)
            return {"action": "queue_cancel_all", **res}
        target_op = bus.resolve_queued_operation_id(
            args.session_key,
            operation_id=getattr(args, "target_operation_id", None),
            reference=getattr(args, "target_reference", None),
        )
        res = bus.queue_action(
            args.session_key,
            target_operation_id=target_op,
            action=queue_op,
            operation_id=explicit_outer,
        )
        return {"ok": bool(res.get("ok", True)), "action": "queue_action", **res}
    if action == "interrupt":
        res = bus.interrupt(
            args.session_key,
            operation_id=op,
            mode=args.mode,
            clear_queue=not bool(args.keep_queue),
            reason=_join_words(args.reason),
            expected_turn_id=getattr(args, "expected_turn_id", None),
        )
        return {"ok": True, "action": "interrupt", "sessionKey": args.session_key, **res}
    if action == "create":
        res = bus.create_session(
            operation_id=op,
            platform=args.platform,
            cwd=args.cwd,
            title=_join_words(args.title),
            model=args.model,
            thinking=args.thinking,
            initial_message=_join_words(args.initial_message),
            approval_policy=args.approval_policy,
            sandbox=args.sandbox,
        )
        return {"ok": True, "action": "create", **res}
    if action == "wait":
        receipt = bus.wait_operation(args.operation_id, timeout_sec=args.timeout, poll_interval=args.interval)
        state = receipt.get("receiptState") if isinstance(receipt, dict) else None
        terminal = state in TERMINAL_RECEIPT_STATES
        return {
            "ok": terminal,
            "action": "wait",
            "operationId": args.operation_id,
            "terminal": terminal,
            "receiptState": state,
            "receipt": receipt,
        }
    if action == "status":
        res = bus.get_status(args.session_key)
        return {"ok": True, "action": "status", "sessionKey": args.session_key, **res}
    if action == "telemetry":
        data, etag = bus.get_telemetry(args.session_key, include=args.include, agent_scope=args.agent_scope)
        return {"ok": True, "action": "telemetry", "sessionKey": args.session_key, "etag": etag, "telemetry": data}
    if action == "model":
        if args.set_model is not None or args.thinking is not None:
            res = bus.update_model(
                args.session_key,
                model_id=args.set_model,
                thinking=args.thinking,
                expected_revision=args.expected_revision,
                auto_read_revision=not bool(args.no_auto_revision),
            )
            return {"ok": True, "action": "model_update", "sessionKey": args.session_key, **res}
        view = bus.get_model_settings(args.session_key)
        return {"ok": True, "action": "model_show", "settings": view.to_dict()}
    if action == "archive":
        res = bus.archive_session(args.session_key)
        return {"ok": True, "action": "archive", "sessionKey": args.session_key, **res}
    if action == "verify-origin":
        expected_sha = getattr(args, "expected_prompt_sha256", None)
        if getattr(args, "prompt_file", None):
            raw_prompt = Path(args.prompt_file).read_text(encoding="utf-8-sig").strip()
            expected_sha = hashlib.sha256(raw_prompt.encode("utf-8")).hexdigest()
        res = bus.verify_session_origin(
            args.session_key,
            create_operation_id=args.create_operation_id,
            initial_operation_id=getattr(args, "initial_operation_id", None),
            expected_prompt_sha256=expected_sha,
            require_no_extra_ops=not bool(getattr(args, "allow_extra_ops", False)),
        )
        return {"action": "verify_origin", **res}
    raise ValueError(f"Unsupported agentbus action: {action}")


def format_text(result: dict) -> str:
    action = result.get("action")
    if action == "health":
        return f"AgentBus OK | app={result.get('app', '-')} | version={result.get('version', '-')} | gatewayId={result.get('gatewayId', '-')}"
    if action == "platforms":
        lines = ["ID | Ready | Label | Capabilities"]
        for p in result.get("platforms") or []:
            caps = p.get("capabilities") or {}
            enabled = ",".join(k for k, v in caps.items() if v is True) if isinstance(caps, dict) else ""
            lines.append(f"{p.get('id')} | {'READY' if p.get('ready') else 'OFF'} | {p.get('label', '')} | {enabled or '-'}")
        return "\n".join(lines)
    if action == "sessions":
        lines = [f"Sessions ({result.get('total', 0)}):"]
        for s in result.get("sessions") or []:
            sid = s.get("sessionKey") or s.get("id")
            title = (s.get("displayTitle") or s.get("title") or "").replace("\n", " ")[:60]
            lines.append(f"- {sid} [{s.get('status', 'unknown')}] {title}")
        return "\n".join(lines)
    if action == "session":
        s = result.get("session") or {}
        return f"Session {result.get('sessionKey')} | status={s.get('status', '-')} | title={s.get('displayTitle') or s.get('title') or '-'}"
    if action == "messages":
        msgs = result.get("messages") or []
        lines = [f"Messages ({len(msgs)}) for {result.get('sessionKey')}:"]
        for m in msgs:
            text = str(m.get("text") or "").replace("\n", " ")[:80]
            lines.append(f"- [{m.get('role', '?')}] {text}")
        return "\n".join(lines)
    if action == "send":
        fb = f" (fallback: {result['fallback_reason']})" if result.get("fallback_reason") else ""
        dstate = result.get("deliveryState")
        d_part = f" | delivery={dstate}" if dstate else ""
        resend_part = f" | safeToResend={result['safeToResend']}" if "safeToResend" in result else ""
        return (
            f"Session {result.get('sessionKey')} | mode={result.get('effective_mode')}{fb} | "
            f"receipt={result.get('receiptState', 'unknown')}{d_part}{resend_part} | op={result.get('operationId', '-')}"
        )
    if action == "queue_list":
        pending = result.get("pendingOperations") or []
        trunc = " (truncated)" if result.get("pendingOperationsTruncated") else ""
        lines = [
            f"Queue ({len(pending)}{trunc}) for {result.get('sessionKey')} "
            f"[status={result.get('status') or '-'}, turn={result.get('currentTurnId') or '-'}]:"
        ]
        if not pending:
            lines.append("- (empty)")
        for item in pending:
            ref = item.get("reference") or "-"
            op_id = item.get("operationId") or item.get("id") or "-"
            state = item.get("receiptState") or "-"
            mode = item.get("requestedMode") or "-"
            flags = []
            if item.get("canPromote"):
                flags.append("promote")
            if item.get("canCancel"):
                flags.append("cancel")
            flag_str = ",".join(flags) or "readonly"
            if result.get("fullText"):
                lines.append(f"- {ref} | op={op_id} | state={state} | mode={mode} | actions={flag_str}\n{item.get('text') or '(no text)'}")
            else:
                preview = str(item.get("text") or "").replace("\r", " ").replace("\n", " ").strip()[:80]
                if item.get("textTruncated"):
                    preview += "..."
                lines.append(f"- {ref} | op={op_id} | state={state} | mode={mode} | actions={flag_str} | {preview or '(no text)'}")
        recent = result.get("recentOperations")
        if isinstance(recent, list):
            lines.append(f"Recent operations ({len(recent)}):")
            for rec in recent:
                ref = rec.get("reference") or "-"
                op_id = rec.get("operationId") or "-"
                state = rec.get("receiptState") or "-"
                disp = rec.get("queueDisposition") or "-"
                lines.append(f"- {ref} | op={op_id} | state={state} | disp={disp}")
        return "\n".join(lines)
    if action == "queue_read":
        op_obj = result.get("operation") or {}
        ref = op_obj.get("reference") or "-"
        op_id = op_obj.get("operationId") or "-"
        state = op_obj.get("receiptState") or "-"
        dstate = op_obj.get("deliveryState")
        d_part = f" | delivery={dstate}" if dstate else ""
        late_part = " | lateConfirmed=true" if op_obj.get("lateConfirmed") else ""
        mode = op_obj.get("effectiveMode") or op_obj.get("requestedMode") or "-"
        lines = [
            f"Operation {op_id} ({ref}) | state={state}{d_part}{late_part} | mode={mode}",
            str(op_obj.get("text") or "(no text)"),
        ]
        err_msg = op_obj.get("errorMessage") or (op_obj.get("errorDetail") or {}).get("message")
        if err_msg:
            err_detail = op_obj.get("errorDetail") or {}
            extra = [f"code={err_detail['code']}" if err_detail.get("code") is not None else "",
                     f"reason={err_detail['reason']}" if err_detail.get("reason") else "",
                     f"num={err_detail['errorNumber']}" if err_detail.get("errorNumber") else ""]
            suffix = (" [" + ", ".join(x for x in extra if x) + "]") if any(extra) else ""
            lines.append(f"Error: {err_msg}{suffix}")
        atts = op_obj.get("attachments") or []
        if atts:
            att_lines = [
                f"{a.get('id')} ({a.get('name', '?')}, {a.get('mediaType', '?')}, {a.get('byteLength', '?')}B, sha256={a.get('sha256', '-')})"
                if not a.get("missing") else f"{a.get('id')} (missing)"
                for a in atts if isinstance(a, dict)
            ]
            if att_lines:
                lines.append("Attachments: " + "; ".join(att_lines))
        elif op_obj.get("attachmentIds"):
            lines.append("Attachments: " + ", ".join(str(x) for x in op_obj["attachmentIds"]))
        return "\n".join(lines)
    if action == "queue_action":
        op_obj = result.get("operation") or {}
        ref = op_obj.get("reference") or "-"
        state = op_obj.get("receiptState") or "-"
        disp = op_obj.get("queueDisposition") or "-"
        promoted = result.get("promoted") or {}
        promo_part = f" | promotedOp={promoted.get('operationId')} ({promoted.get('receiptState', '-')})" if promoted else ""
        recalled = result.get("recalledInput")
        recall_part = f" | recalled={len(str(recalled.get('text') or ''))}ch" if isinstance(recalled, dict) else ""
        return (
            f"Session {result.get('sessionKey')} | action={result.get('queueAction')} | "
            f"target={result.get('targetOperationId')} ({ref}) | state={state} | disp={disp}{promo_part}{recall_part}"
        )
    if action == "queue_cancel_all":
        return (
            f"Session {result.get('sessionKey')} | cancel_all | total={result.get('totalPending', 0)} | "
            f"cancelled={len(result.get('cancelled') or [])} | skipped={len(result.get('skipped') or [])} | "
            f"errors={len(result.get('errors') or [])}"
        )
    if action == "interrupt":
        return f"Session {result.get('sessionKey')} interrupted | effective={result.get('effective', '-')}"
    if action == "create":
        s = result.get("session") or {}
        return f"Created {s.get('sessionKey') or s.get('id') or '-'} | op={result.get('operationId', '-')}"
    if action == "wait":
        err_msg = result.get("errorMessage") or (result.get("errorDetail") or {}).get("message")
        err_part = f" | error={err_msg}" if err_msg else ""
        return f"Operation {result.get('operationId')} | terminal={result.get('terminal')} | state={result.get('receiptState') or 'not_found'}{err_part}"
    if action == "status":
        pending = result.get("pendingOperations")
        q_part = f" | queued={len(pending)}" if isinstance(pending, list) else ""
        return (
            f"Session {result.get('sessionKey')} | status={result.get('status')} | "
            f"turn={result.get('currentTurnId') or '-'} | wait={result.get('waitReason') or '-'} | "
            f"approval={'YES' if result.get('pendingApproval') else 'no'}{q_part}"
        )
    if action == "telemetry":
        tel = result.get("telemetry") or {}
        ov = (tel.get("overview") or {}) if isinstance(tel, dict) else {}
        totals = (ov.get("totals") or {}) if isinstance(ov, dict) else {}
        return f"Session {result.get('sessionKey')} | totalTokens={totals.get('totalTokens', '-')} | occupied={ov.get('occupiedTokens', '-')} | etag={result.get('etag') or '-'}"
    if action == "model_show":
        s = result.get("settings") or {}
        return f"Session {s.get('sessionKey')} | model={s.get('modelId') or 'default'} | thinking={s.get('thinking') or 'default'} | rev={s.get('revision')}"
    if action == "model_update":
        cur = result.get("current") or {}
        return f"Session {result.get('sessionKey')} updated | model={cur.get('modelId')} | thinking={cur.get('thinking')}"
    if action == "archive":
        return f"Session {result.get('sessionKey')} archived={result.get('archived', True)}"
    if action == "verify_origin":
        mismatches = ", ".join(result.get("mismatches") or []) or "none"
        return (
            f"VerifyOrigin {result.get('sessionKey')} | verified={result.get('verified')} | "
            f"createOp={result.get('createOperationId')} | initialOp={result.get('initialOperationId') or '-'} | "
            f"extraOps={result.get('extraOperationCount', 0)} | mismatches={mismatches}"
        )
    return json.dumps(result, ensure_ascii=False)


def wants_text_output(args: argparse.Namespace) -> bool:
    if getattr(args, "output_format", None) == "text":
        return True
    if getattr(args, "output_format", None) == "json" or getattr(args, "output_json", False):
        return False
    return bool(getattr(args, "output_text", False))


def main(argv: list[str] | None = None, *, client_factory=resolve_client) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        bus = client_factory(args)
        result = execute_action(args, bus)
        print(format_text(result) if wants_text_output(args) else json.dumps(result, ensure_ascii=False))
        return 0 if result.get("ok", True) else 1
    except HTTPError as error:
        raw = error.read().decode("utf-8", errors="replace")
        error.close()
        try:
            detail = json.loads(raw)
        except ValueError:
            detail = {"error": "http_error", "detail": raw or str(error)}
        if not isinstance(detail, dict):
            detail = {"error": "http_error", "detail": detail}
        detail.update(ok=False, http_status=error.code)
        print(json.dumps(detail, ensure_ascii=False), file=sys.stderr)
        return 2
    except (URLError, OSError, ValueError) as error:
        print(json.dumps({"ok": False, "error": "agentbus_error", "detail": str(error)}, ensure_ascii=False), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
