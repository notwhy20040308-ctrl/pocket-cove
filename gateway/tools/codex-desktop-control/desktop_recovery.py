"""User-confirmed recovery for one hung Codex desktop window on Windows."""
import ctypes as c
from ctypes import wintypes as w
import time


USER = c.WinDLL("user32", use_last_error=True)
KERNEL = c.WinDLL("kernel32", use_last_error=True)
CALLBACK = c.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)
USER.EnumWindows.argtypes = [CALLBACK, w.LPARAM]
USER.GetWindowThreadProcessId.argtypes = [w.HWND, c.POINTER(w.DWORD)]
USER.GetClassNameW.argtypes = [w.HWND, w.LPWSTR, c.c_int]
USER.IsHungAppWindow.argtypes = [w.HWND]
USER.IsWindowVisible.argtypes = [w.HWND]
USER.PostMessageW.argtypes = [w.HWND, w.UINT, w.WPARAM, w.LPARAM]
USER.MessageBoxW.argtypes = [w.HWND, w.LPCWSTR, w.LPCWSTR, w.UINT]
KERNEL.OpenProcess.argtypes = [w.DWORD, w.BOOL, w.DWORD]
KERNEL.OpenProcess.restype = w.HANDLE
KERNEL.CloseHandle.argtypes = [w.HANDLE]
KERNEL.WaitForSingleObject.argtypes = [w.HANDLE, w.DWORD]
KERNEL.TerminateProcess.argtypes = [w.HANDLE, w.UINT]


def owner(hwnd):
    pid = w.DWORD()
    USER.GetWindowThreadProcessId(hwnd, c.byref(pid))
    return pid.value


def hung_window(pids):
    matches = {}

    @CALLBACK
    def collect(hwnd, _):
        pid = owner(hwnd)
        if pid in pids and USER.IsWindowVisible(hwnd) and USER.IsHungAppWindow(hwnd):
            name = c.create_unicode_buffer(80)
            if USER.GetClassNameW(hwnd, name, len(name)) and name.value == "Chrome_WidgetWin_1":
                matches[pid] = hwnd
        return True

    USER.EnumWindows(collect, 0)
    if len(matches) == 1:
        return next(iter(matches.items()))


def busy_reason(request):
    try:
        view = request("/api/agents/sessions?agent=codex&includeSubagents=true&includeExec=true&limit=100")
        rows = view.get("sessions")
        if not view.get("ok") or view.get("partial") or not isinstance(rows, list) or not rows:
            return "暂时无法读取 Codex 任务状态。"
        for row in rows:
            if row.get("currentTurnId") or row.get("activeSubagentCount") or row.get("status") not in {"idle", "done", "completed"}:
                return "还有 Codex 任务运行、排队，或状态尚未确认。"
        pending = request("/api/pending-interactions?status=pending&limit=100")
        if not pending.get("ok") or not isinstance(pending.get("items"), list) or pending.get("nextCursor"):
            return "暂时无法确认待审批状态。"
        if any(str(i.get("sessionId", "")).startswith("codex:") for i in pending["items"]):
            return "还有 Codex 审批等待处理。"
    except (OSError, ValueError, TypeError, AttributeError):
        return "暂时无法读取网关状态。"
    return ""


def recover(pids, is_codex, request):
    """Return absent, kept, or exited. Keep the handle pinned throughout both checks."""
    candidate = hung_window(pids)
    if not candidate:
        return "absent"
    pid, hwnd = candidate
    handle = KERNEL.OpenProcess(0x00101001, False, pid)  # SYNCHRONIZE | QUERY_LIMITED_INFORMATION | TERMINATE
    if not handle:
        return "kept"
    def same_hung():
        return (KERNEL.WaitForSingleObject(handle, 0) == 258 and owner(hwnd) == pid
                and is_codex(pid) and bool(USER.IsHungAppWindow(hwnd)))
    try:
        time.sleep(1)
        if not same_hung():
            return "absent"
        reason = busy_reason(request)
        if reason:
            USER.MessageBoxW(None, reason + " 已保留当前窗口。", "Codex 恢复", 0x40)
            return "kept"
        prompt = (f"Windows 已连续检测到 Codex 窗口（PID {pid}）无响应。要关闭这一个实例并带桥重开吗？\n\n"
                  "先请求正常关闭。8 秒后仍无响应才强制结束。未保存的内容可能丢失，其他未显示的任务也可能中断。")
        if USER.MessageBoxW(None, prompt, "修复无响应的 Codex", 0x134) != 6:
            return "kept"
        if not same_hung() or busy_reason(request):
            return "kept"
        USER.PostMessageW(hwnd, 0x0010, 0, 0)  # WM_CLOSE
        if KERNEL.WaitForSingleObject(handle, 8000) == 0:
            return "exited"
        if same_hung() and not busy_reason(request) and KERNEL.TerminateProcess(handle, 1):
            if KERNEL.WaitForSingleObject(handle, 5000) == 0:
                return "exited"
        return "kept"
    finally:
        KERNEL.CloseHandle(handle)
