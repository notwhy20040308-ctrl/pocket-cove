"""Open the existing Codex desktop or start it with the AgentPocket launcher."""

import ctypes as c
from ctypes import wintypes as w
from datetime import datetime
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys
import time
from urllib.error import URLError


ROOT = Path(__file__).resolve().parent
USER = c.WinDLL("user32", use_last_error=True)
KERNEL = c.WinDLL("kernel32", use_last_error=True)
WINDOW_CALLBACK = c.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)
USER.EnumWindows.argtypes = (WINDOW_CALLBACK, w.LPARAM)
USER.GetWindowThreadProcessId.argtypes = (w.HWND, c.POINTER(w.DWORD))
USER.GetForegroundWindow.restype = w.HWND
USER.GetClassNameW.argtypes = (w.HWND, w.LPWSTR, c.c_int)
USER.IsWindowVisible.argtypes = (w.HWND,)
USER.IsIconic.argtypes = (w.HWND,)
USER.GetWindowTextLengthW.argtypes = (w.HWND,)
USER.ShowWindowAsync.argtypes = (w.HWND, c.c_int)
USER.SetForegroundWindow.argtypes = (w.HWND,)
USER.BringWindowToTop.argtypes = (w.HWND,)
USER.AttachThreadInput.argtypes = (w.DWORD, w.DWORD, w.BOOL)
KERNEL.OpenProcess.argtypes = (w.DWORD, w.BOOL, w.DWORD)
KERNEL.OpenProcess.restype = w.HANDLE
KERNEL.CloseHandle.argtypes = (w.HANDLE,)
KERNEL.GetCurrentThreadId.restype = w.DWORD
KERNEL.CreateMutexW.argtypes = [c.c_void_p, w.BOOL, w.LPCWSTR]
KERNEL.CreateMutexW.restype = w.HANDLE
KERNEL.WaitForSingleObject.argtypes = [w.HANDLE, w.DWORD]
KERNEL.WaitForSingleObject.restype = w.DWORD


def is_codex(pid):
    path = PROCESS["process_image"](pid)
    return bool(path and PROCESS["codex_image"](path))


PROCESS = runpy.run_path(str(ROOT / "desktop_process.py"))


def owner(hwnd):
    pid = w.DWORD()
    if hwnd:
        USER.GetWindowThreadProcessId(hwnd, c.byref(pid))
    return pid.value


def activate(pids):
    windows = []

    @WINDOW_CALLBACK
    def inspect(hwnd, _):
        if owner(hwnd) not in pids or not USER.IsWindowVisible(hwnd) or not USER.GetWindowTextLengthW(hwnd):
            return True
        name = c.create_unicode_buffer(80)
        if USER.GetClassNameW(hwnd, name, len(name)) and name.value == "Chrome_WidgetWin_1":
            windows.append(hwnd)
        return True

    USER.EnumWindows(inspect, 0)
    if not windows:
        return 0
    hwnd = windows[0]
    if USER.IsIconic(hwnd):
        USER.ShowWindowAsync(hwnd, 9)
    if USER.GetForegroundWindow() == hwnd or USER.SetForegroundWindow(hwnd):
        return owner(hwnd)
    fg = USER.GetForegroundWindow()
    thread = USER.GetWindowThreadProcessId(fg, None) if fg else 0
    current = KERNEL.GetCurrentThreadId()
    attached = bool(thread and thread != current and USER.AttachThreadInput(current, thread, True))
    try:
        USER.BringWindowToTop(hwnd)
        USER.SetForegroundWindow(hwnd)
    finally:
        if attached:
            USER.AttachThreadInput(current, thread, False)
    return owner(hwnd) if USER.GetForegroundWindow() == hwnd else 0


def report(state, *, gateway_only=False, **details):
    path = ROOT / ("last-gateway-start.json" if gateway_only else "last-open.json")
    pending = path.with_name(f"last-open-{os.getpid()}.tmp")
    pending.write_text(json.dumps({"state": state, "at": datetime.now().astimezone().isoformat(), **details},
                                  ensure_ascii=False) + "\n", encoding="utf-8")
    pending.replace(path)


def gateway_health(launcher):
    result = launcher["gateway_request"]("/api/health")
    if result.get("ok") is not True or result.get("app") != "agent-pocket-gateway":
        raise RuntimeError("8899 端口返回了其他服务。")
    return result


def ensure_gateway(launcher):
    try:
        return gateway_health(launcher)
    except (OSError, URLError):
        config_path = launcher["GATEWAY"]
        config = launcher["rjson"](config_path)
        env = dict(os.environ, AGENT_POCKET_CONFIG=str(config_path), AGENT_POCKET_PORT=str(config["port"]))
        cfg = launcher["CFG"]
        if not cfg.get("gatewayUp") or Path(cfg["service"]).is_file():
            subprocess.run([cfg["pythonExe"], "-B", cfg["service"], "start-managed"], env=env,
                           creationflags=subprocess.CREATE_NO_WINDOW, check=True, timeout=40)
            return gateway_health(launcher)
        # A standalone checkout ships the Node launcher. Pin the paired port
        # so a conflict never silently moves an existing phone configuration.
        process = subprocess.Popen([cfg["nodeExe"], cfg["gatewayUp"], "--config", str(config_path),
                                    "--port", str(config["port"]), "--no-qr"], env=env,
                                   stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                   creationflags=subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP)
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            try:
                return gateway_health(launcher)
            except (OSError, URLError):
                if process.poll() is not None:
                    break
                time.sleep(0.25)
        raise RuntimeError(f"无法启动这份配对配置的网关（端口 {config['port']}）。请在 START.cmd 查看详情。")


def wait_for_desktop_exit(pids, seconds=300):
    # Wait on the processes selected at the click; an unrelated new process
    # that reuses a PID must never extend the wait or trigger a relaunch.
    deadline = time.monotonic() + seconds
    handles = []
    try:
        for pid in pids:
            handle = KERNEL.OpenProcess(0x00100000, False, pid)  # SYNCHRONIZE
            if handle:
                handles.append(handle)
        for handle in handles:
            remaining_ms = int(max(0, deadline - time.monotonic()) * 1000)
            if KERNEL.WaitForSingleObject(handle, remaining_ms) != 0:
                return False
        return True
    finally:
        for handle in handles:
            KERNEL.CloseHandle(handle)


def local_host(launcher):
    helper = runpy.run_path(str(ROOT / "desktop_startup.py"))
    return helper["await_local_host"](is_codex, lambda: gateway_health(launcher).get("codexNativeControl") is True, launcher["desktop_pids"])


def await_bridge(launcher, timeout, started=None):
    deadline = time.monotonic() + timeout
    while True:
        if started is not None and launcher["restore_taskbar"](started):
            started = None
        health = gateway_health(launcher)
        if health.get("codexNativeControl") is True:
            host = local_host(launcher)
            if started is not None:
                launcher["restore_taskbar"](started)
            if not gateway_health(launcher).get("codexNativeControl"):
                return False
            state = "ready" if host["localHost"] == "connected" else "bridge_ready_host_unconfirmed"
            report(state, version=health["version"], nativeControl=True, **host)
            return True
        if time.monotonic() >= deadline:
            return False
        time.sleep(1)


def bridge_outdated(launcher):
    try:
        broker = Path(launcher["CFG"].get("broker", ""))
        if not broker.is_file() or "pinVersion" not in broker.read_text(encoding="utf-8", errors="ignore"):
            return False
        ready = launcher["rjson"](ROOT / "bridge-ready.json")
        token = (ROOT / "bridge.auth").read_text(encoding="utf-8").strip()
        status = launcher["call"](ready["port"], "/status", {"X-Pocket-Probe": token})
        return status.get("initialized") is True and not status.get("pinVersion")
    except (OSError, ValueError, KeyError, URLError):
        return False


def codex_is_idle(launcher):
    try:
        rows = launcher["gateway_request"]("/api/agents/sessions?agent=codex&limit=64").get("sessions", [])
        if any(row.get("status") in ("running", "waiting", "queued") for row in rows):
            return False
        pending = launcher["gateway_request"]("/api/pending-interactions?status=pending&limit=100").get("items", [])
        return not any(str(item.get("sessionId", "")).startswith("codex:") for item in pending)
    except (OSError, ValueError, KeyError, URLError, ConnectionError):
        return False


def close_codex_processes(pids, launcher, *, allow_force=True):
    live_ready = None
    bridge_status = launcher.get("bridge_status")
    if callable(bridge_status):
        try:
            live_ready = bridge_status()
        except Exception:
            live_ready = None
    close_window = launcher.get("close_window")
    if close_window:
        close_window(pids)
        wait_for_desktop_exit(pids, 5)
    remaining = {pid for pid in launcher["desktop_pids"]() if is_codex(pid)}
    if remaining and allow_force:
        KERNEL.TerminateProcess.argtypes = (w.HANDLE, w.UINT)
        for pid in sorted(remaining):
            handle = KERNEL.OpenProcess(0x00101001, False, pid)
            if not handle:
                continue
            try:
                if is_codex(pid):
                    KERNEL.TerminateProcess(handle, 0)
            finally:
                KERNEL.CloseHandle(handle)
        wait_for_desktop_exit(remaining, 10)
    remaining = {pid for pid in launcher["desktop_pids"]() if is_codex(pid)}
    if not remaining and isinstance(live_ready, dict):
        stale_targets = []
        for key, expected_name in (("pid", "node.exe"), ("nativePid", "codex.exe")):
            stale = live_ready.get(key)
            if isinstance(stale, int) and stale > 0:
                stale_targets.append((stale, expected_name))
        if stale_targets:
            wait_for_desktop_exit([pid for pid, _ in stale_targets], 2)
            KERNEL.TerminateProcess.argtypes = (w.HANDLE, w.UINT)
            for stale, expected_name in stale_targets:
                image = PROCESS["process_image"](stale)
                if not image or Path(image).name.casefold() != expected_name:
                    continue
                handle = KERNEL.OpenProcess(0x00100001, False, stale)
                if handle:
                    try:
                        KERNEL.TerminateProcess(handle, 0)
                    finally:
                        KERNEL.CloseHandle(handle)
    return remaining


def close_codex_for_upgrade(pids, launcher):
    return close_codex_processes(pids, launcher, allow_force=codex_is_idle(launcher))


def open_pocket(launcher, gateway_only, force_relaunch=False):
    health = ensure_gateway(launcher)
    if gateway_only:
        report("gateway_ready", gateway_only=True, version=health["version"])
        return
    pids = {pid for pid in launcher["desktop_pids"]() if is_codex(pid)}
    bridged = health.get("codexNativeControl") is True and (health.get("codexDesktopBridge") or {}).get("state") != "detached"
    if pids:
        if force_relaunch:
            relaunch = True
        else:
            if bridged:
                prompt = ("检测到受控的 Codex 已在运行。\n\n"
                          "是否关闭当前 Codex 进程并重新拉起受控的 Codex？\n\n"
                          "选「是」将关闭并重新拉起；选「否」将直接切到当前窗口。")
                flags = 0x50124  # MB_YESNO | MB_ICONQUESTION | MB_DEFBUTTON2 | MB_SETFOREGROUND | MB_TOPMOST
            else:
                prompt = ("检测到 Codex 正在运行，但尚未接入 AgentPocket 控制桥。\n\n"
                          "是否关闭当前 Codex 进程，并重新拉起受控的 Codex？\n\n"
                          "选「是」将关闭并重新拉起受控版；选「否」将保留当前窗口。")
                flags = 0x50024  # MB_YESNO | MB_ICONQUESTION | MB_SETFOREGROUND | MB_TOPMOST
            relaunch = USER.MessageBoxW(None, prompt, "Codex（AgentPocket）", flags) == 6
        if relaunch:
            report("closing_existing_desktop")
            pids = close_codex_processes(pids, launcher, allow_force=True)
            if pids:
                report("desktop_close_failed", version=health["version"], nativeControl=bridged)
                if not force_relaunch:
                    USER.MessageBoxW(None, "无法完全关闭当前 Codex 进程，请先手动退出后再重试。",
                                     "Codex（AgentPocket）", 0x50030)
                return
            ensure_gateway(launcher)
        else:
            activate(pids)
            if bridged and await_bridge(launcher, 8, None):
                return
            report("kept_existing_desktop", version=health["version"], nativeControl=bridged)
            return

    started = launcher["start_desktop"]()
    if await_bridge(launcher, 45, started):
        return
    report("desktop_bridge_offline", version=health["version"], nativeControl=False)
    if not force_relaunch:
        USER.MessageBoxW(None, "网关在线，Codex 桌面桥仍未连接。手机审批暂时不可用。",
                         "Codex（AgentPocket）", 0x50030)


def recover_hung(pids, launcher):
    recovery = runpy.run_path(str(ROOT / "desktop_recovery.py"))
    return recovery["recover"](pids, is_codex, launcher["gateway_request"])


def main(gateway_only, force_relaunch=False):
    launcher = runpy.run_path(str(ROOT / "start-native-desktop.pyw"))
    c.set_last_error(0)
    mutex = KERNEL.CreateMutexW(None, False, "Local\\AgentPocketGatewayLogon" if gateway_only else "Local\\AgentPocketDesktopOpen")
    if not mutex:
        raise c.WinError(c.get_last_error())
    exists = c.get_last_error() == 183
    try:
        if not exists:
            try:
                open_pocket(launcher, gateway_only, force_relaunch=force_relaunch)
            finally:
                try:
                    checker = runpy.run_path(str(ROOT / "launch_connectivity.py"))
                    checker["diagnose"](launcher["GATEWAY"], notify=not gateway_only and not force_relaunch)
                except (OSError, RuntimeError, ValueError, KeyError):
                    # Preserve the desktop startup receipt and its original exception.
                    if not gateway_only and not force_relaunch:
                        USER.MessageBoxW(None, "连接自测未完成。请运行 SETUP.cmd --status 查看分项结果。",
                                         "AgentPocket", 0x30)
    finally:
        KERNEL.CloseHandle(mutex)


if __name__ == "__main__":
    args = set(sys.argv[1:])
    gateway_only = args == {"--gateway-only"}
    force_relaunch = "--relaunch" in args
    try:
        main(gateway_only, force_relaunch=force_relaunch)
    except Exception as error:
        report("failed", gateway_only=gateway_only, error=type(error).__name__, detail=str(error)[:180])
        if not gateway_only and not force_relaunch:
            USER.MessageBoxW(None, str(error), "Codex（AgentPocket）", 0x10)
        raise
