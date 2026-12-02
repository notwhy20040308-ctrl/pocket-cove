"""Short, non-activating Windows status notice after a manual launch."""
import ctypes as c
from ctypes import wintypes as w
import time


def show(result, names):
    failures = [k for k in names if result[k]["state"] in ("failed", "unknown")]
    passed = [name for k, name in names.items() if result[k]["state"] == "ok"]
    if failures:
        key = failures[0]
        text = f"AgentPocket · {names[key]}：{result[key]['detail']}\n详情可在 SETUP.cmd --status 查看"
    elif result["lan"]["state"] == "off" and result["tailscale"]["state"] == "off":
        text = "AgentPocket · 本机网关在线\n手机暂无已测通的局域网或 Tailscale 入口"
    else:
        text = "AgentPocket · 电脑侧已测通\n" + "  ·  ".join(passed)
    user, gdi = c.windll.user32, c.windll.gdi32
    rect = w.RECT()
    if not user.SystemParametersInfoW(48, 0, c.byref(rect), 0):
        return
    width = min(rect.right - rect.left, 440)
    user.CreateWindowExW.argtypes = [w.DWORD,w.LPCWSTR,w.LPCWSTR,w.DWORD,c.c_int,c.c_int,c.c_int,c.c_int,
                                      w.HWND,w.HMENU,w.HINSTANCE,c.c_void_p]
    user.CreateWindowExW.restype = w.HWND
    hwnd = user.CreateWindowExW(0x08000000|0x80|0x8|0x20, "STATIC", text.replace("\n","\r\n"), 0x80000000|0x00800000|1,
                                rect.right-width-10, rect.bottom-74, width, 64, None,None,None,None)
    if not hwnd:
        return
    gdi.GetStockObject.restype = w.HANDLE
    user.SendMessageW.argtypes = [w.HWND,w.UINT,w.WPARAM,w.LPARAM]
    user.ShowWindow.argtypes = [w.HWND,c.c_int]
    user.UpdateWindow.argtypes = [w.HWND]
    user.DestroyWindow.argtypes = [w.HWND]
    try:
        user.SendMessageW(hwnd, 0x30, gdi.GetStockObject(17), 1)
        user.ShowWindow(hwnd, 4)  # SW_SHOWNOACTIVATE
        user.UpdateWindow(hwnd)
        msg = w.MSG()
        end = time.monotonic() + (6 if failures else 3)
        while time.monotonic() < end:
            while user.PeekMessageW(c.byref(msg), None, 0, 0, 1):
                user.TranslateMessage(c.byref(msg))
                user.DispatchMessageW(c.byref(msg))
            time.sleep(.1)
    finally:
        user.DestroyWindow(hwnd)
