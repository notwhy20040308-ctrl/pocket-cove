"""Standalone AgentBus CLI (zero APM SQLite dependency) reusable under `APM.cmd agent ...`."""

import argparse
import json
import os
from pathlib import Path
import sys
from urllib.error import HTTPError, URLError
import uuid

from ..executors.runtime_bus_client import RuntimeBusClient


def _add_connection_args(parser, *, suppress_defaults=False):
    kw = {"default": argparse.SUPPRESS} if suppress_defaults else {}
    parser.add_argument("--config", help="RuntimeBus 配置文件（如 gateway.json）", **kw)
    parser.add_argument("--url", help="RuntimeBus 基础 URL", **kw)
    parser.add_argument("--token", help="RuntimeBus Bearer 鉴权 Token", **kw)
    parser.add_argument("--auth-header", dest="auth_header", help="可选自定义鉴权请求头，默认 Authorization", **kw)
    parser.add_argument(
        "--route-prefix",
        dest="route_prefix",
        help="路由前缀，默认 /api/runtime/v1",
        **(kw if suppress_defaults else {"default": "/api/runtime/v1"}),
    )


def _add_output_args(parser, *, include_text_flag=True, suppress_defaults=False):
    kw = {"default": argparse.SUPPRESS} if suppress_defaults else {}
    parser.add_argument("--json", dest="output_json", action="store_true", help="输出机器可读 JSON", **kw)
    if include_text_flag:
        parser.add_argument("--text", dest="output_text", action="store_true", help="输出人读友好摘要", **kw)
    parser.add_argument("--human", dest="output_text", action="store_true", help="输出人读友好摘要", **kw)
    parser.add_argument("--format", dest="output_format", choices=["json", "text"], help="输出格式（json/text）", **kw)


def register_agent_subparsers(sub, *, include_connection_args=True):
    """Attach platforms/sessions/send/interrupt/model/status/telemetry/archive subcommands."""
    def _decorate(child, *, include_text_flag=True):
        if include_connection_args:
            _add_connection_args(child, suppress_defaults=True)
        _add_output_args(child, include_text_flag=include_text_flag, suppress_defaults=True)
        return child

    _decorate(sub.add_parser("platforms", help="查询执行平台就绪状态与能力矩阵"))

    sess = _decorate(sub.add_parser("sessions", help="列出会话（默认过滤子代理，可按父会话筛选）"))
    sess.add_argument("--platform", "--agent", dest="platform", default="all")
    sess.add_argument("--limit", type=int, default=30)
    sess.add_argument("--include-subagents", dest="include_subagents", action="store_true")
    sess.add_argument("--parent", dest="parent_session_id", help="按父会话 ID 筛选")

    send = _decorate(sub.add_parser("send", help="向指定会话发送消息（queue/steer/immediate）"), include_text_flag=False)
    send.add_argument("session_key", help="目标会话键")
    send.add_argument("--text", "-m", "--message", dest="message_text", nargs="+", required=True, help="发送内容")
    send.add_argument("--mode", default="queue", choices=["queue", "steer", "immediate"])
    send.add_argument("--expected-turn", dest="expected_turn_id", help="steer 绑定的期望轮次 ID")
    send.add_argument("--fallback-queue", dest="fallback_to_queue", action="store_true", help="插队不可用时自动降级排队")
    send.add_argument("--wait", dest="wait_receipt_sec", type=float, default=0.0, help="等待回执终态秒数")
    send.add_argument("--operation", dest="agent_operation", help="显式幂等操作 ID")

    intr = _decorate(sub.add_parser("interrupt", help="打断当前轮次或紧急止损"))
    intr.add_argument("session_key", help="目标会话键")
    intr.add_argument("--mode", default="interrupt_turn", choices=["interrupt_turn", "emergency_stop"])
    intr.add_argument("--keep-queue", dest="keep_queue", action="store_true", help="打断时保留排队消息")
    intr.add_argument("--reason", nargs="+", help="打断原因")
    intr.add_argument("--operation", dest="agent_operation", help="显式幂等操作 ID")

    mdl = _decorate(sub.add_parser("model", help="查看或切换会话模型与思考强度"))
    mdl.add_argument("session_key", help="目标会话键")
    mdl.add_argument("--show", action="store_true", help="查看当前模型配置与可选档位")
    mdl.add_argument("--set-model", dest="set_model", help="目标模型 ID")
    mdl.add_argument("--thinking", help="思考强度档位（如 low/medium/high/xhigh/max）")
    mdl.add_argument("--expected-revision", dest="expected_revision", help="期望配置 revision")
    mdl.add_argument("--no-auto-revision", dest="no_auto_revision", action="store_true", help="禁止更新前自动读取 revision")

    st = _decorate(sub.add_parser("status", help="查看会话轻量运行与审批状态"))
    st.add_argument("session_key", help="目标会话键")

    tel = _decorate(sub.add_parser("telemetry", help="查看会话 Token 与运行遥测"))
    tel.add_argument("session_key", help="目标会话键")
    tel.add_argument("--scope", dest="agent_scope", default="all", choices=["main", "all"])
    tel.add_argument("--include", default="overview")

    arc = _decorate(sub.add_parser("archive", help="归档会话"))
    arc.add_argument("session_key", help="目标会话键")


def register_apm_agent_command(sub):
    agent = sub.add_parser("agent", help="独立 RuntimeBus 执行控制面 CLI（platforms/sessions/send/interrupt/model/status/telemetry/archive）")
    _add_connection_args(agent)
    _add_output_args(agent)
    agent_sub = agent.add_subparsers(dest="agent_action", required=True)
    register_agent_subparsers(agent_sub, include_connection_args=True)


def build_standalone_parser():
    parser = argparse.ArgumentParser(prog="agentbus", description="独立 AgentBus 执行控制面 CLI（零 APM 账本依赖）")
    _add_connection_args(parser)
    _add_output_args(parser)
    sub = parser.add_subparsers(dest="agent_action", required=True)
    register_agent_subparsers(sub, include_connection_args=True)
    return parser


def _join_words(value):
    if value is None:
        return None
    if isinstance(value, list):
        return " ".join(str(x) for x in value).strip()
    return str(value).strip()


def resolve_bus_client(args, *, connection=None) -> RuntimeBusClient:
    url = getattr(args, "url", None) or os.environ.get("AGENTBUS_URL") or os.environ.get("APM_RUNTIME_BUS_URL")
    token = getattr(args, "token", None) or os.environ.get("AGENTBUS_TOKEN") or os.environ.get("APM_RUNTIME_BUS_TOKEN") or ""
    auth_header = getattr(args, "auth_header", None) or "Authorization"
    route_prefix = getattr(args, "route_prefix", None) or "/api/runtime/v1"
    config_path = getattr(args, "config", None) or os.environ.get("AGENTBUS_CONFIG") or os.environ.get("APM_RUNTIME_BUS_CONFIG")

    if getattr(args, "url", None):
        return RuntimeBusClient(
            base_url=url,
            auth_token=token,
            auth_header=auth_header,
            auth_prefix="Bearer " if auth_header == "Authorization" else "",
            route_prefix=route_prefix,
        )
    if getattr(args, "config", None):
        return RuntimeBusClient.from_config_file(
            args.config,
            route_prefix=route_prefix,
            auth_header=getattr(args, "auth_header", None),
        )
    if url:
        return RuntimeBusClient(
            base_url=url,
            auth_token=token,
            auth_header=auth_header,
            auth_prefix="Bearer " if auth_header == "Authorization" else "",
            route_prefix=route_prefix,
        )
    if config_path and Path(config_path).is_file():
        return RuntimeBusClient.from_config_file(
            config_path,
            route_prefix=route_prefix,
            auth_header=getattr(args, "auth_header", None),
        )
    if connection and connection.get("root"):
        root = Path(connection["root"])
        for rel in ("config.json", "sync/policy.json"):
            candidate = root / rel
            if candidate.is_file():
                raw = json.loads(candidate.read_text(encoding="utf-8-sig"))
                bus_cfg = raw.get("runtime_bus") or raw.get("_".join(("agent", "pocket"))) or {}
                if bus_cfg.get("base_url"):
                    return RuntimeBusClient(
                        base_url=bus_cfg["base_url"],
                        auth_token=bus_cfg.get("token", ""),
                        auth_header=bus_cfg.get("auth_header", "Authorization"),
                        auth_prefix=bus_cfg.get("auth_prefix", "Bearer "),
                        route_prefix=bus_cfg.get("route_prefix", route_prefix),
                    )
                if bus_cfg.get("config") and Path(bus_cfg["config"]).is_file():
                    return RuntimeBusClient.from_config_file(bus_cfg["config"], route_prefix=route_prefix)
    raise ValueError("请提供 --config <gateway.json>、--url/--token 或设置 AGENTBUS_CONFIG 环境变量")


def execute_agent_action(args, bus: RuntimeBusClient) -> dict:
    action = args.agent_action
    op = getattr(args, "agent_operation", None) or getattr(args, "operation", None) or f"agent-{action}-{uuid.uuid4().hex[:12]}"
    if action == "platforms":
        items = bus.platforms()
        return {"ok": True, "action": "platforms", "platforms": items, "total": len(items)}
    if action == "sessions":
        items = bus.list_sessions(
            platform=args.platform,
            limit=args.limit,
            include_subagents=bool(args.include_subagents),
            parent_session_id=args.parent_session_id,
        )
        return {"ok": True, "action": "sessions", "sessions": items, "total": len(items)}
    if action == "send":
        msg = _join_words(args.message_text)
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
    if action == "status":
        res = bus.get_status(args.session_key)
        return {"ok": True, "action": "status", "sessionKey": args.session_key, **res}
    if action == "telemetry":
        data, etag = bus.get_telemetry(args.session_key, include=args.include, agent_scope=args.agent_scope)
        return {"ok": True, "action": "telemetry", "sessionKey": args.session_key, "etag": etag, "telemetry": data}
    if action == "archive":
        res = bus.archive_session(args.session_key)
        return {"ok": True, "action": "archive", "sessionKey": args.session_key, **res}
    raise ValueError(f"Unsupported agent action: {action}")


def format_agent_text(result: dict) -> str:
    action = result.get("action")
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
    if action == "send":
        fb = f" (fallback: {result['fallback_reason']})" if result.get("fallback_reason") else ""
        return (
            f"Session {result.get('sessionKey')} | mode={result.get('effective_mode')}{fb} | "
            f"receipt={result.get('receiptState', 'unknown')} | op={result.get('operationId', '-')}"
        )
    if action == "interrupt":
        return f"Session {result.get('sessionKey')} interrupted | effective={result.get('effective', '-')}"
    if action == "model_show":
        s = result.get("settings") or {}
        opt_ids = [o.get("id") for o in (s.get("options") or [])[:6] if isinstance(o, dict)]
        return (
            f"Session {s.get('sessionKey')} | model={s.get('modelId') or 'default'} | "
            f"thinking={s.get('thinking') or 'default'} | rev={s.get('revision')} | "
            f"scope={s.get('scope')} | writable={s.get('writable')} | options={', '.join(opt_ids) or '-'}"
        )
    if action == "model_update":
        cur = result.get("current") or {}
        return f"Session {result.get('sessionKey')} updated | model={cur.get('modelId')} | thinking={cur.get('thinking')}"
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
        total_tok = totals.get("totalTokens")
        if total_tok is None and any(k in totals for k in ("prompt", "output")):
            prompt_t = int(totals.get("prompt") or 0)
            cached_t = int(totals.get("cached") or 0)
            output_t = int(totals.get("output") or 0)
            total_tok = f"{max(0, prompt_t - cached_t) + output_t} (raw={prompt_t + output_t}, cached={cached_t})"
        return f"Session {result.get('sessionKey')} | totalTokens={total_tok if total_tok is not None else '-'} | occupied={ov.get('occupiedTokens', '-')} | etag={result.get('etag') or '-'}"
    if action == "archive":
        return f"Session {result.get('sessionKey')} archived={result.get('archived', True)}"
    return json.dumps(result, ensure_ascii=False)


def wants_text_output(args) -> bool:
    if getattr(args, "output_format", None) == "text":
        return True
    if getattr(args, "output_format", None) == "json" or getattr(args, "output_json", False):
        return False
    return bool(getattr(args, "output_text", False))


def handle_apm_agent_command(args, *, connection=None, bus_factory=resolve_bus_client):
    bus = bus_factory(args, connection=connection)
    return execute_agent_action(args, bus)


def main(argv=None, *, bus_factory=resolve_bus_client) -> int:
    parser = build_standalone_parser()
    args = parser.parse_args(argv)
    try:
        bus = bus_factory(args)
        result = execute_agent_action(args, bus)
        print(format_agent_text(result) if wants_text_output(args) else json.dumps(result, ensure_ascii=False))
        return 0
    except HTTPError as error:
        raw = error.read().decode("utf-8", errors="replace")
        error.close()
        try:
            detail = json.loads(raw)
        except ValueError:
            detail = {"error": "http_error", "detail": raw or str(error)}
        detail.update(ok=False, http_status=error.code)
        print(json.dumps(detail, ensure_ascii=False), file=sys.stderr)
        return 2
    except (URLError, OSError, ValueError) as error:
        print(json.dumps({"ok": False, "error": "agentbus_error", "detail": str(error)}, ensure_ascii=False), file=sys.stderr)
        return 2
