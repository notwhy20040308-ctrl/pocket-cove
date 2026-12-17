"""Windows notification-area host for the dedicated AI Studio browser."""
import argparse
import atexit
import ctypes
from ctypes import wintypes as w
import hashlib
import os
from pathlib import Path
import sys
import time

from studio_windows import PTR, UPTR, Win32, bind, checked, path_key


class Keepalive:
    def __init__(self, win, windows, start_hidden=False):
        self.win = win
        self.windows = windows
        self.auto = True
        self.hide_all = start_hidden
        self.hidden = {}

    def tick(self):
        for window in list(self.hidden):
            if not self.win.alive(window):
                del self.hidden[window]
        windows = self.windows()
        for window in windows:
            hwnd = window.hwnd
            try:
                if window in self.hidden:
                    if not self.win.is_stealth(hwnd):
                        self.win.conceal(hwnd, self.hidden[window])
                elif (self.hide_all and self.win.is_visible(hwnd)) or (self.auto and self.win.is_iconic(hwnd)):
                    if (original := self.win.snapshot(hwnd)) is not None:
                        self.hidden[window] = original
                        self.win.conceal(hwnd, original)
            except (OSError, RuntimeError):
                if self.win.alive(window):
                    raise
                self.hidden.pop(window, None)
        return bool(windows or self.hidden)

    def stash(self):
        self.hide_all = True
        self.tick()

    def show(self):
        windows = self.windows()
        self.restore_all()
        for window in windows:
            if self.win.alive(window) and self.win.is_visible(window.hwnd):
                self.win.normalize(window.hwnd)
                self.win.foreground(window.hwnd)
                break

    def toggle(self):
        if self.hide_all or self.hidden:
            self.show()
        else:
            self.stash()

    def restore_all(self):
        self.hide_all = False
        errors = []
        for window, original in list(self.hidden.items()):
            try:
                if self.win.alive(window):
                    self.win.restore(window.hwnd, original)
            except (OSError, RuntimeError) as error:
                if self.win.alive(window):
                    errors.append(error)
                    continue
            del self.hidden[window]
        if errors:
            raise errors[0]


class NotifyIcon(ctypes.Structure):
    _fields_ = [
        ("cbSize", w.DWORD), ("hWnd", w.HWND), ("uID", w.UINT), ("uFlags", w.UINT),
        ("uCallbackMessage", w.UINT), ("hIcon", w.HICON), ("szTip", w.WCHAR * 128),
        ("dwState", w.DWORD), ("dwStateMask", w.DWORD), ("szInfo", w.WCHAR * 256),
        ("uVersion", w.UINT), ("szInfoTitle", w.WCHAR * 64), ("dwInfoFlags", w.DWORD),
        ("guidItem", ctypes.c_byte * 16), ("hBalloonIcon", w.HICON),
    ]


WM_TRAY = 0x8000
WM_STASH = WM_TRAY + 1
SHOW, HIDE, AUTO, EXIT = range(1, 5)


class Tray:
    def __init__(self, win, name, keepalive):
        self.win = win
        self.name = name
        self.keepalive = keepalive
        self.hwnd = None
        self.error = None
        self.last_click = float("-inf")
        self.last_window = time.monotonic()
        self.seen_window = False
        user = win.user
        wndproc = ctypes.WINFUNCTYPE(PTR, w.HWND, w.UINT, w.WPARAM, w.LPARAM)

        class WindowClass(ctypes.Structure):
            _fields_ = [
                ("style", w.UINT), ("lpfnWndProc", wndproc), ("cbClsExtra", ctypes.c_int),
                ("cbWndExtra", ctypes.c_int), ("hInstance", w.HINSTANCE), ("hIcon", w.HICON),
                ("hCursor", w.HANDLE), ("hbrBackground", w.HBRUSH), ("lpszMenuName", w.LPCWSTR),
                ("lpszClassName", w.LPCWSTR),
            ]

        self.callback = wndproc(self.dispatch)
        instance = bind(win.kernel, "GetModuleHandleW", w.HMODULE, w.LPCWSTR)(None)
        self.window_class = WindowClass(lpfnWndProc=self.callback, hInstance=instance, lpszClassName=name)
        self.register_class = bind(user, "RegisterClassW", w.ATOM, ctypes.POINTER(WindowClass))
        self.unregister_class = bind(user, "UnregisterClassW", w.BOOL, w.LPCWSTR, w.HINSTANCE)
        self.create_window = bind(user, "CreateWindowExW", w.HWND, w.DWORD, w.LPCWSTR, w.LPCWSTR,
                                  w.DWORD, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int,
                                  w.HWND, w.HMENU, w.HINSTANCE, w.LPVOID)
        self.destroy_window = bind(user, "DestroyWindow", w.BOOL, w.HWND)
        self.default_proc = bind(user, "DefWindowProcW", PTR, w.HWND, w.UINT, w.WPARAM, w.LPARAM)
        self.quit = bind(user, "PostQuitMessage", None, ctypes.c_int)
        self.post = bind(user, "PostMessageW", w.BOOL, w.HWND, w.UINT, w.WPARAM, w.LPARAM)
        self.get_message = bind(user, "GetMessageW", ctypes.c_int, ctypes.POINTER(w.MSG), w.HWND, w.UINT, w.UINT)
        self.dispatch_message = bind(user, "DispatchMessageW", PTR, ctypes.POINTER(w.MSG))
        self.set_timer = bind(user, "SetTimer", UPTR, w.HWND, UPTR, w.UINT, ctypes.c_void_p)
        self.kill_timer = bind(user, "KillTimer", w.BOOL, w.HWND, UPTR)
        self.load_icon = bind(user, "LoadIconW", w.HICON, w.HINSTANCE, ctypes.c_void_p)
        self.double_click_time = bind(user, "GetDoubleClickTime", w.UINT)() / 1000
        self.create_menu = bind(user, "CreatePopupMenu", w.HMENU)
        self.append_menu = bind(user, "AppendMenuW", w.BOOL, w.HMENU, w.UINT, UPTR, w.LPCWSTR)
        self.destroy_menu = bind(user, "DestroyMenu", w.BOOL, w.HMENU)
        self.cursor = bind(user, "GetCursorPos", w.BOOL, ctypes.POINTER(w.POINT))
        self.track_menu = bind(user, "TrackPopupMenu", w.UINT, w.HMENU, w.UINT, ctypes.c_int,
                               ctypes.c_int, ctypes.c_int, w.HWND, ctypes.c_void_p)
        self.notify = bind(ctypes.WinDLL("shell32", use_last_error=True), "Shell_NotifyIconW", w.BOOL,
                           w.DWORD, ctypes.POINTER(NotifyIcon))
        register_message = bind(user, "RegisterWindowMessageW", w.UINT, w.LPCWSTR)
        self.taskbar_created = checked(register_message("TaskbarCreated"))

    def icon(self, action):
        data = NotifyIcon(ctypes.sizeof(NotifyIcon), self.hwnd, 1, 7, WM_TRAY,
                          self.load_icon(None, 32512), "AI Studio 后台保活")
        return self.notify(action, ctypes.byref(data))

    def poll(self):
        now = time.monotonic()
        if self.keepalive.tick():
            self.last_window = now
            self.seen_window = True
        elif now - self.last_window > (5 if self.seen_window else 60):
            self.quit(0)

    def menu(self, hwnd):
        point = w.POINT()
        checked(self.cursor(ctypes.byref(point)))
        menu = checked(self.create_menu())
        try:
            checked(self.append_menu(menu, 0, SHOW, "显示 AI Studio 窗口"))
            checked(self.append_menu(menu, 0, HIDE, "隐身到后台保活"))
            checked(self.append_menu(menu, 8 if self.keepalive.auto else 0, AUTO, "防最小化自动隐身"))
            checked(self.append_menu(menu, 0x800, 0, None))
            checked(self.append_menu(menu, 0, EXIT, "退出托盘托管"))
            self.win.foreground(hwnd)
            choice = self.track_menu(menu, 0x102, point.x, point.y, 0, hwnd, None)
            self.post(hwnd, 0, 0, 0)  # Let Explorer dismiss the tray menu normally.
            if choice == SHOW:
                self.keepalive.show()
            elif choice == HIDE:
                self.keepalive.stash()
            elif choice == AUTO:
                self.keepalive.auto = not self.keepalive.auto
                self.poll()
            elif choice == EXIT:
                self.quit(0)
        finally:
            self.destroy_menu(menu)

    def dispatch(self, hwnd, message, wp, lp):
        try:
            if message == WM_TRAY:
                if lp == 0x205:  # WM_RBUTTONUP
                    self.menu(hwnd)
                elif lp == 0x202:  # WM_LBUTTONUP
                    now = time.monotonic()
                    if now - self.last_click > self.double_click_time:
                        self.keepalive.toggle()
                        self.last_click = now
                return 0
            if message == 0x113:  # WM_TIMER
                self.poll()
                return 0
            if message == WM_STASH:
                self.keepalive.stash()
                return 0
            if message == self.taskbar_created:
                self.icon(0)  # NIM_ADD after Explorer restarts.
                return 0
            if message == 0x11:  # WM_QUERYENDSESSION
                return 1
            if message == 0x10 or (message == 0x16 and wp):  # WM_CLOSE / WM_ENDSESSION
                self.quit(0)
                return 0
            return self.default_proc(hwnd, message, wp, lp)
        except Exception as error:
            self.error = error
            self.quit(1)
            return 0

    def run(self):
        checked(self.register_class(ctypes.byref(self.window_class)))
        try:
            self.hwnd = checked(self.create_window(0, self.name, "", 0, 0, 0, 0, 0, None, None,
                                                   self.window_class.hInstance, None))
            if not self.icon(0):
                raise RuntimeError("无法在 Windows 通知区域添加 AI Studio 图标")
            checked(self.set_timer(self.hwnd, 1, 600, None))
            self.poll()
            message = w.MSG()
            while (result := self.get_message(ctypes.byref(message), None, 0, 0)) > 0:
                self.dispatch_message(ctypes.byref(message))
            if result == -1:
                raise ctypes.WinError(ctypes.get_last_error())
            if self.error:
                raise self.error
        finally:
            try:
                self.keepalive.restore_all()
            finally:
                if self.hwnd:
                    self.kill_timer(self.hwnd, 1)
                    self.icon(2)  # NIM_DELETE
                    self.destroy_window(self.hwnd)
                self.unregister_class(self.name, self.window_class.hInstance)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile-dir", type=Path, required=True)
    parser.add_argument("--browser", type=Path, required=True)
    parser.add_argument("--start-hidden", action="store_true")
    args = parser.parse_args(argv)
    win = Win32()
    # Keep one notification icon and one owner of the saved styles per profile.
    digest = hashlib.sha256(os.fsencode(path_key(args.profile_dir))).hexdigest()
    name = f"AgentPocketStudioTray-{digest}"
    create_mutex = bind(win.kernel, "CreateMutexW", w.HANDLE, w.LPVOID, w.BOOL, w.LPCWSTR)
    mutex = checked(create_mutex(None, False, f"Local\\{name}"))
    try:
        if ctypes.get_last_error() == 183:  # ERROR_ALREADY_EXISTS
            if args.start_hidden and (existing := win.find_window(None, None, name, None)):
                post = bind(win.user, "PostMessageW", w.BOOL, w.HWND, w.UINT, w.WPARAM, w.LPARAM)
                checked(post(existing, WM_STASH, 0, 0))
            return
        keepalive = Keepalive(win, lambda: win.profile_windows(args.profile_dir, args.browser), args.start_hidden)
        atexit.register(keepalive.restore_all)
        Tray(win, name, keepalive).run()
    finally:
        win.close_handle(mutex)


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        if sys.stderr is not None:
            raise
        user = ctypes.WinDLL("user32")
        message_box = bind(user, "MessageBoxW", ctypes.c_int, w.HWND, w.LPCWSTR, w.LPCWSTR, w.UINT)
        message_box(None, str(error), "AI Studio 托盘保活", 0x10)
        raise SystemExit(1)
