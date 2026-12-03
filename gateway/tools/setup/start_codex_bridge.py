"""One-click Codex Desktop bridge setup & launcher for AgentPocket / Pocket Cove.

Wires `~/.agent-pocket/gateway.json` (LAN + Tailscale 0.0.0.0 default + `codexNativeDesktop`
bridge registration), ensures the gateway is running with the wired config, and launches or
activates Codex Desktop through `open-native-desktop.pyw`.
"""
import argparse
import http.client
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

from windows_bridge import (  # noqa: E402
    ROOT,
    atomic_write,
    encode_json,
    find_codex,
    load,
    prepare_bridge,
    private_directory,
    setup_lock,
)

PAIR_SCRIPT = ROOT / "gateway/tools/setup/init-pairing.mjs"
UP_SCRIPT = ROOT / "gateway/tools/setup/up.mjs"
SERVICE_SCRIPT = ROOT / "gateway/service.py"


def default_config_path() -> Path:
    override = os.environ.get("AGENT_POCKET_CONFIG", "").strip()
    if override:
        return Path(override).expanduser().resolve()
    return (Path.home() / ".agent-pocket" / "gateway.json").resolve()


def probe_gateway(config: dict) -> dict | None:
    port = int(config.get("port", 8899))
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=2.5)
    try:
        headers = {}
        app_key = str(config.get("appKey") or "").strip()
        if app_key:
            headers["X-Pocket-App-Key"] = app_key
        conn.request("GET", "/api/health", headers=headers)
        res = conn.getresponse()
        if res.status != 200:
            return None
        data = json.loads(res.read(262144))
        if data.get("ok") is True and data.get("app") == "agent-pocket-gateway":
            return data
        return None
    except (OSError, ValueError, http.client.HTTPException):
        return None
    finally:
        conn.close()


def ensure_gateway_config(node: str, config_path: Path, port: int | None) -> tuple[dict, dict]:
    if not config_path.parent.exists():
        config_path.parent.mkdir(parents=True, exist_ok=True)
        if os.name == "nt":
            try:
                private_directory(config_path.parent)
            except Exception:
                pass
    args = [node, str(PAIR_SCRIPT), "--config", str(config_path), "--json"]
    if config_path.is_file():
        args.append("--print-only")
    else:
        args.extend(["--bind", "lan"])
        if port:
            args.extend(["--port", str(port)])
    res = subprocess.run(args, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if res.returncode != 0:
        detail = (res.stderr or res.stdout or "").strip()
        raise RuntimeError(f"初始化网关配置失败：{detail}")
    pairing = json.loads(res.stdout)
    cfg = load(config_path)
    return cfg, pairing


def ensure_gateway_running(node: str, config_path: Path, config: dict, *, restart: bool) -> dict | None:
    health = probe_gateway(config)
    if health and not restart:
        return health
    env = {
        **os.environ,
        "AGENT_POCKET_CONFIG": str(config_path),
        "AGENT_POCKET_PORT": str(config.get("port", 8899)),
    }
    if SERVICE_SCRIPT.is_file():
        action = "restart" if (health and restart) else "start-managed"
        subprocess.run([sys.executable, "-B", str(SERVICE_SCRIPT), action], env=env, check=True, timeout=45)
        return probe_gateway(config)

    # Standalone / OSS checkout: launch Node gateway detached pinned to config port.
    cmd = [
        node,
        str(UP_SCRIPT),
        "--config",
        str(config_path),
        "--port",
        str(config.get("port", 8899)),
        "--no-qr",
    ]
    if health and restart:
        cmd.append("--restart")
    flags = (subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP) if os.name == "nt" else 0
    proc = subprocess.Popen(
        cmd,
        env=env,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        creationflags=flags,
    )
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        h = probe_gateway(config)
        if h:
            return h
        if proc.poll() is not None:
            break
        time.sleep(0.35)
    return probe_gateway(config)


def launch_codex_desktop(config_path: Path) -> Path:
    launcher = config_path.parent / "codex-desktop" / "open-native-desktop.pyw"
    if not launcher.is_file():
        raise RuntimeError(f"未找到桥接启动脚本：{launcher}")
    pythonw = Path(sys.executable).with_name("pythonw.exe")
    exe = pythonw if pythonw.is_file() else Path(sys.executable)
    flags = subprocess.CREATE_NEW_PROCESS_GROUP if os.name == "nt" else 0
    subprocess.Popen(
        [str(exe), "-B", str(launcher)],
        cwd=str(launcher.parent),
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        creationflags=flags,
    )
    return launcher


def run_bridge_setup(
    config_path: Path,
    *,
    port: int | None = None,
    setup_only: bool = False,
    no_gateway: bool = False,
    desktop_detector=find_codex,
    native_tools=None,
    create_shortcut: bool = True,
) -> dict:
    node = shutil.which("node")
    if not node:
        raise RuntimeError("未检测到 Node.js，请先安装 Node.js 22.13 或更高版本。")
    ver = subprocess.check_output([node, "--version"], text=True, encoding="ascii").strip()
    parts = [int(x) for x in ver.lstrip("v").split(".")[:2]]
    if tuple(parts) < (22, 13):
        raise RuntimeError(f"当前 Node.js {ver} 版本过低，请升级至 22.13+。")

    if not config_path.parent.exists():
        config_path.parent.mkdir(parents=True, exist_ok=True)
        if os.name == "nt":
            try:
                private_directory(config_path.parent)
            except Exception:
                pass

    with setup_lock(config_path.parent):
        config, pairing = ensure_gateway_config(node, config_path, port)
        desktop = desktop_detector()
        if not desktop:
            raise RuntimeError(
                "未检测到 Codex 桌面版（ChatGPT.exe）。请先安装并打开一次 Codex Desktop，再重新运行 START_CODEX_BRIDGE.cmd。"
            )
        install_state, registration = prepare_bridge(
            config_path,
            config,
            node,
            desktop,
            native_tools=native_tools,
            create_shortcut=create_shortcut,
        )
        config_updated = False
        if registration and registration != config.get("codexNativeDesktop"):
            next_cfg = {**config, "codexNativeDesktop": registration}
            atomic_write(config_path, encode_json(next_cfg))
            config = next_cfg
            config_updated = True

    health = None
    if not no_gateway and not setup_only:
        health = ensure_gateway_running(node, config_path, config, restart=config_updated)

    launched = False
    if not setup_only:
        launch_codex_desktop(config_path)
        launched = True

    return {
        "ok": True,
        "configPath": str(config_path),
        "host": config.get("host", "0.0.0.0"),
        "port": config.get("port", 8899),
        "bridgeState": install_state,
        "configUpdated": config_updated,
        "codexNativeDesktop": registration,
        "gatewayOnline": bool(health),
        "codexNativeControl": bool(health and health.get("codexNativeControl")),
        "launchedDesktop": launched,
        "tailscale": pairing.get("tailscale"),
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Configure and launch Codex Desktop with native bridge wired to gateway.json.")
    parser.add_argument("--config", type=Path, default=default_config_path())
    parser.add_argument("--port", type=int, default=None)
    parser.add_argument("--setup-only", action="store_true", help="Provision bridge and wire gateway.json without launching Codex Desktop.")
    parser.add_argument("--no-gateway", action="store_true", help="Do not start or restart the gateway service.")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args(argv)

    try:
        result = run_bridge_setup(
            args.config.expanduser().resolve(),
            port=args.port,
            setup_only=args.setup_only,
            no_gateway=args.no_gateway,
        )
    except Exception as exc:
        if args.json:
            print(json.dumps({"ok": False, "error": str(exc)}, ensure_ascii=False))
        else:
            print(f"\n[Codex Bridge] 启动失败：{exc}", file=sys.stderr)
        return 1

    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0

    print("\n=== Codex 桌面桥接已打通 (Codex Native Bridge Ready) ===")
    print(f"配置文件:   {result['configPath']}")
    print(f"监听地址:   {result['host']}:{result['port']}")
    print(f"桥接登记:   {'已写入 gateway.json' if result['configUpdated'] else '已复用现有桥接配置'}")
    print(f"网关状态:   {'在线' if result['gatewayOnline'] else '未启动（请运行 START.cmd）'}")
    if result["launchedDesktop"]:
        print("Codex 桌面: 已通过桥接器启动/唤起，现在可在手机端直接控制与审批 Codex 会话。")
    ts = result.get("tailscale") or {}
    if ts.get("status") == "connected":
        print(f"Tailscale:  已就绪 ({ts.get('primaryIp')}) — 手机 5G 与局域网均可直连。")
    elif ts.get("status") == "installed_offline":
        print("Tailscale:  已安装但未连接 — 打开 Tailscale 登录即可免配置跨网连接。")
    elif ts:
        print(f"Tailscale:  未安装（推荐安装以便 5G / 公司电脑直连）：{ts.get('installCommand')}  或访问 {ts.get('downloadUrl')}")
    print("")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
