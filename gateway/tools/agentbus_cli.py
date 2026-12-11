"""Official standalone AgentBus CLI for AgentPocket (zero SQLite, zero APM dependency)."""

import argparse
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
    send.add_argument("--text", "-m", "--message", dest="message_text", nargs="+", required=True, help="发送内容")
    send.add_argument("--mode", default="queue", choices=["queue", "steer", "immediate"])
    send.add_argument("--expected-turn", dest="expected_turn_id", help="steer 绑定的期望轮次 ID")
    send.add_argument("--fallback-queue", dest="fallback_to_queue", action="store_true", help="即时引导不可用时自动降级排队")
    send.add_argument("--wait", dest="wait_receipt_sec", type=float, default=0.0, help="等待回执终态秒数")
    send.add_argument("--operation", dest="operation_id", help="显式幂等 operationId")

    intr = _decorate(sub.add_parser("interrupt", help="打断当前轮次或紧急止损"))
    intr.add_argument("session_key", help="目标会话键")
    intr.add_argument("--mode", default="interrupt_turn", choices=["interrupt_turn", "emergency_stop"])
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
        msg = _join_words(args.message_text) or ""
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
    if action == "interrupt":
        res = bus.interrupt(
            args.session_key,
            operation_id=op,
            mode=args.mode,
            clear_queue=not bool(args.keep_queue),
            reason=_join_words(args.reason),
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
        return (
            f"Session {result.get('sessionKey')} | mode={result.get('effective_mode')}{fb} | "
            f"receipt={result.get('receiptState', 'unknown')} | op={result.get('operationId', '-')}"
        )
    if action == "interrupt":
        return f"Session {result.get('sessionKey')} interrupted | effective={result.get('effective', '-')}"
    if action == "create":
        s = result.get("session") or {}
        return f"Created {s.get('sessionKey') or s.get('id') or '-'} | op={result.get('operationId', '-')}"
    if action == "wait":
        return f"Operation {result.get('operationId')} | terminal={result.get('terminal')} | state={result.get('receiptState') or 'not_found'}"
    if action == "status":
        return (
            f"Session {result.get('sessionKey')} | status={result.get('status')} | "
            f"turn={result.get('currentTurnId') or '-'} | wait={result.get('waitReason') or '-'} | "
            f"approval={'YES' if result.get('pendingApproval') else 'no'}"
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
