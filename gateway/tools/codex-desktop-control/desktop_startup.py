"""Verify the Electron local host and acknowledge its specific recovered startup notice."""
import ctypes as c
from ctypes import wintypes as w
from datetime import datetime, timedelta, timezone
import os
from pathlib import Path
import re
import time


USER = c.WinDLL("user32", use_last_error=True)
WINPROC = c.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)
USER.EnumWindows.argtypes = [WINPROC, w.LPARAM]
USER.EnumChildWindows.argtypes = [w.HWND, WINPROC, w.LPARAM]
USER.GetClassNameW.argtypes = [w.HWND, w.LPWSTR, c.c_int]
USER.GetWindowThreadProcessId.argtypes = [w.HWND, c.POINTER(w.DWORD)]
USER.GetDlgCtrlID.argtypes = [w.HWND]
USER.IsWindowVisible.argtypes = [w.HWND]
USER.IsWindow.argtypes = [w.HWND]
USER.PostMessageW.argtypes = [w.HWND, w.UINT, w.WPARAM, w.LPARAM]
USER.SendMessageTimeoutW.argtypes = [w.HWND, w.UINT, w.WPARAM, c.c_void_p, w.UINT, w.UINT, c.POINTER(c.c_size_t)]
USER.SendMessageTimeoutW.restype = w.LPARAM
KERNEL = c.WinDLL("kernel32", use_last_error=True)
KERNEL.OpenProcess.argtypes = [w.DWORD, w.BOOL, w.DWORD]
KERNEL.OpenProcess.restype = w.HANDLE
KERNEL.CloseHandle.argtypes = [w.HANDLE]
KERNEL.GetProcessTimes.argtypes = [w.HANDLE] + [c.POINTER(w.FILETIME)] * 4


def window_class(hwnd):
    buf = c.create_unicode_buffer(128)
    USER.GetClassNameW(hwnd, buf, len(buf))
    return buf.value


def window_text(hwnd):
    buf = c.create_unicode_buffer(8192)
    size = c.c_size_t()
    if USER.SendMessageTimeoutW(hwnd, 13, len(buf), c.cast(buf, c.c_void_p), 2, 200, c.byref(size)):
        return buf.value
    return ""


def owner(hwnd):
    pid = w.DWORD()
    USER.GetWindowThreadProcessId(hwnd, c.byref(pid))
    return pid.value


def codex_windows(is_codex):
    windows = {}
    @WINPROC
    def collect(hwnd, _):
        if USER.IsWindowVisible(hwnd):
            cls = window_class(hwnd)
            if cls in ("Chrome_WidgetWin_1", "#32770") and is_codex(owner(hwnd)):
                dialogs = windows.setdefault(owner(hwnd), [])
                if cls == "#32770":
                    dialogs.append(hwnd)
        return True
    USER.EnumWindows(collect, 0)
    return windows


def is_local_error(text):
    return ("A JavaScript error occurred in the main process" in text
            and re.search(r"(?m)^\s*Error: Connection for host ID local not found\s*$", text) is not None
            and ".getConnection (" in text and ".createAppHost (" in text)


def recovered_notice(hwnd, pid):
    if owner(hwnd) != pid or window_class(hwnd) != "#32770" or window_text(hwnd) != "Error":
        return False
    texts, buttons = [], []
    @WINPROC
    def inspect(control, _):
        kind = window_class(control)
        if kind == "Static":
            texts.append(window_text(control))
        elif kind == "Button":
            buttons.append(control)
        return True
    USER.EnumChildWindows(hwnd, inspect, 0)
    if (len(buttons) == 1 and USER.GetDlgCtrlID(buttons[0]) in (1, 2)
            and window_text(buttons[0]).replace("&", "").strip().casefold() in {"ok", "确定", "確定"}
            and is_local_error("\n".join(texts))):
        if owner(hwnd) == pid and owner(buttons[0]) == pid:
            if USER.PostMessageW(buttons[0], 0x00F5, 0, 0):  # BM_CLICK on the single acknowledgement
                for _ in range(10):
                    if not USER.IsWindow(hwnd) or not USER.IsWindowVisible(hwnd):
                        return True
                    time.sleep(0.1)
    return False


def read_host_state(path):
    # Sample bounded blocks. Ignore user text and host IDs in quoted payloads.
    manager = re.compile(rb"^\S+ info \[electron-message-handler\] remote_connections\.manager_state_set hostId=local\s+nextError=(\S+) nextState=(\w+)")
    try:
        with path.open("rb") as f:
            end = f.seek(0, 2)
            f.seek(max(0, end - 2 * 1024 * 1024))
            data = f.read(2 * 1024 * 1024)
    except OSError:
        return None
    state = None
    for line in data.splitlines():
        m = manager.match(line)
        if m:
            state = (m[1], m[2]) == (b"null", b"connected")
        elif b" info [electron-message-handler] remote_connections.connection_state_changed " in line and b" hostId=local " in line:
            if re.search(rb"\bstate=(?:disconnected|connecting|failed)\b", line):
                state = False
    return state


def host_log(pid):
    root = Path(os.environ["LOCALAPPDATA"]) / "Codex/Logs"
    handle = KERNEL.OpenProcess(0x1000, False, pid)
    if not handle:
        return None
    try:
        stamps = [w.FILETIME() for _ in range(4)]
        if not KERNEL.GetProcessTimes(handle, *(c.byref(t) for t in stamps)):
            return None
        born = ((stamps[0].dwHighDateTime << 32) + stamps[0].dwLowDateTime) / 10_000_000 - 11644473600
    finally:
        KERNEL.CloseHandle(handle)
    today = datetime.now(timezone.utc)
    for day in (today, today - timedelta(days=1)):
        folder = root / day.strftime("%Y/%m/%d")
        files = [f for f in folder.glob(f"codex-desktop-*-{pid}-t0-i1-*.log") if f.stat().st_ctime >= born - 1]
        if files:
            return max(files, key=lambda f:f.stat().st_mtime)
    return None


def await_local_host(is_codex, bridge_online, process_ids, timeout=18):
    deadline = time.monotonic() + timeout
    candidates = {pid for pid in process_ids() if is_codex(pid)}
    while True:
        windows = codex_windows(is_codex)
        for pid in candidates | windows.keys():
            log = host_log(pid)
            if log and read_host_state(log) and bridge_online():
                acknowledged = any(recovered_notice(hwnd, pid) for hwnd in windows.get(pid, []))
                return {"localHost": "connected", "hostPid": pid, "startupNoticeAcknowledged": acknowledged}
        if time.monotonic() >= deadline:
            return {"localHost": "unconfirmed"}
        time.sleep(0.75)
