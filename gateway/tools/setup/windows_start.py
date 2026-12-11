"""Run the Windows gateway, setup page, or Codex desktop entry."""

import json
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[3]
SERVICE = ROOT / "gateway/service.py"
UP = ROOT / "gateway/tools/setup/up.mjs"
DESKTOP = ROOT / "gateway/tools/setup/windows_desktop_entry.py"
STATUS = ROOT / "gateway/tools/setup/windows_setup.py"
CONNECTIVITY = ROOT / "gateway/tools/codex-desktop-control/launch_connectivity.py"


def check_connectivity(config):
    if not CONNECTIVITY.is_file():
        return
    subprocess.Popen(
        [sys.executable, "-B", "-X", "utf8", CONNECTIVITY, "--config", config],
        stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        creationflags=subprocess.CREATE_NO_WINDOW,
    )


def has_codex_bridge(config):
    try:
        data = json.loads(Path(config).read_text(encoding="utf-8-sig"))
    except (OSError, ValueError):
        return False
    return isinstance(data, dict) and isinstance(data.get("codexNativeDesktop"), dict)


def start(arguments, *, run=subprocess.run, service=SERVICE):
    if arguments[:1] == ["--status"]:
        if not STATUS.is_file():
            print("Status helper is unavailable in this checkout; run START.cmd --sentinel instead.", file=sys.stderr)
            return 1
        return run([sys.executable, "-B", "-X", "utf8", STATUS, *arguments]).returncode
    node = shutil.which("node.exe")
    if not node:
        return 1
    managed = service.is_file()
    config = runpy.run_path(str(service))["CONFIG"] if managed else Path(
        os.environ.get("AGENT_POCKET_CONFIG") or Path.home() / ".agent-pocket/gateway.json"
    )
    gateway_only = "--gateway-only" in arguments
    if gateway_only:
        arguments = [arg for arg in arguments if arg != "--gateway-only"]
    codex = arguments[:1] == ["--codex"]
    if codex:
        arguments = arguments[1:]
    elif arguments[:1] == ["--setup"]:
        arguments = ["--open", *arguments[1:]]
    open_page = "--open" in arguments
    extra = [arg for arg in arguments if arg != "--open"]
    if "--config" in extra:
        index = extra.index("--config")
        if index + 1 == len(extra):
            print("--config requires a path", file=sys.stderr)
            return 1
        config = Path(extra[index + 1]).resolve()
        del extra[index:index + 2]
    if managed and config.is_file() and not extra and not codex:
        env = {**os.environ, "AGENT_POCKET_CONFIG": str(config)}
        if open_page:
            env["AGENT_POCKET_OPEN_UI"] = "1"
        started = run([sys.executable, "-B", service, "start-managed"], env=env)
        if started.returncode:
            return started.returncode
        run([node, ROOT / "gateway/tools/setup/desktop-entry.mjs", "ensure", str(config)])
        if not gateway_only and not open_page and has_codex_bridge(config):
            run_desktop(run, node, config)
        check_connectivity(config)
        return 0
    if not config.is_file() or not managed or extra:
        if codex and config.is_file() and not extra:
            return run_desktop(run, node, config)
        cmd = [node, UP, "--config", str(config), "--desktop-shortcut", "--no-qr", *extra]
        if not codex and (open_page or not config.is_file()):
            cmd.append("--open")
        started = run(cmd)
        if not started.returncode and not codex:
            check_connectivity(config)
        if started.returncode or not codex:
            return started.returncode
    return run_desktop(run, node, config)


def run_desktop(run, node, config):
    return run([node, ROOT / "gateway/tools/setup/desktop-entry.mjs", "open", str(config)]).returncode


if __name__ == "__main__":
    sys.exit(start(sys.argv[1:]))
