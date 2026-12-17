"""Find and restyle only the main windows of one Chromium user-data directory."""
import ctypes
from ctypes import wintypes as w
from dataclasses import dataclass
import os


GWL_STYLE = -16
GWL_EXSTYLE = -20
WS_CAPTION = 0x00C00000
WS_VISIBLE = 0x10000000
WS_MINIMIZE = 0x20000000
WS_EX_TOPMOST = 0x00000008
WS_EX_TRANSPARENT = 0x00000020
WS_EX_TOOLWINDOW = 0x00000080
WS_EX_APPWINDOW = 0x00040000
WS_EX_LAYERED = 0x00080000
STEALTH_STYLE = WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW
LWA_ALPHA = 2
SW_SHOWNOACTIVATE = 4
HWND_TOP = 0
HWND_BOTTOM = 1
HWND_TOPMOST = -1
SWP_NOSIZE = 0x0001
SWP_NOMOVE = 0x0002
SWP_NOZORDER = 0x0004
SWP_NOACTIVATE = 0x0010
SWP_FRAMECHANGED = 0x0020
SWP_SHOWWINDOW = 0x0040
SWP_HIDEWINDOW = 0x0080
SWP_KEEP_POSITION = SWP_NOSIZE | SWP_NOMOVE
PTR = ctypes.c_ssize_t
UPTR = ctypes.c_size_t


def bind(dll, name, returns, *args):
    func = getattr(dll, name)
    func.restype = returns
    func.argtypes = args
    return func


def checked(result):
    if not result:
        raise ctypes.WinError(ctypes.get_last_error())
    return result


def path_key(path):
    return os.path.normcase(os.path.normpath(path))


@dataclass(frozen=True)
class Window:
    hwnd: int
    pid: int


@dataclass(frozen=True)
class WindowAppearance:
    style: int
    ex_style: int
    rect: tuple[int, int, int, int]
    opacity: tuple[int, int, int] = (0, 255, LWA_ALPHA)


class Win32:
    def __init__(self):
        user = self.user = ctypes.WinDLL("user32", use_last_error=True)
        kernel = self.kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        self.enum_callback = ctypes.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)
        self.enum_windows = bind(user, "EnumWindows", w.BOOL, self.enum_callback, w.LPARAM)
        self.find_window = bind(user, "FindWindowExW", w.HWND, w.HWND, w.HWND, w.LPCWSTR, w.LPCWSTR)
        self.get_pid = bind(user, "GetWindowThreadProcessId", w.DWORD, w.HWND, ctypes.POINTER(w.DWORD))
        self.get_class = bind(user, "GetClassNameW", ctypes.c_int, w.HWND, w.LPWSTR, ctypes.c_int)
        self.get_owner = bind(user, "GetWindow", w.HWND, w.HWND, w.UINT)
        self.is_visible = bind(user, "IsWindowVisible", w.BOOL, w.HWND)
        self.is_iconic = bind(user, "IsIconic", w.BOOL, w.HWND)
        self.show_window = bind(user, "ShowWindow", w.BOOL, w.HWND, ctypes.c_int)
        self.get_long = bind(user, "GetWindowLongW", w.LONG, w.HWND, ctypes.c_int)
        self.set_long = bind(user, "SetWindowLongW", w.LONG, w.HWND, ctypes.c_int, w.LONG)
        self.get_rect = bind(user, "GetWindowRect", w.BOOL, w.HWND, ctypes.POINTER(w.RECT))
        self.get_alpha = bind(user, "GetLayeredWindowAttributes", w.BOOL, w.HWND,
                              ctypes.POINTER(w.DWORD), ctypes.POINTER(w.BYTE), ctypes.POINTER(w.DWORD))
        self.set_alpha = bind(user, "SetLayeredWindowAttributes", w.BOOL, w.HWND, w.DWORD, w.BYTE, w.DWORD)
        self.set_pos = bind(user, "SetWindowPos", w.BOOL, w.HWND, w.HWND, ctypes.c_int, ctypes.c_int,
                            ctypes.c_int, ctypes.c_int, w.UINT)
        self.foreground = bind(user, "SetForegroundWindow", w.BOOL, w.HWND)
        self.open_process = bind(kernel, "OpenProcess", w.HANDLE, w.DWORD, w.BOOL, w.DWORD)
        self.process_image = bind(kernel, "QueryFullProcessImageNameW", w.BOOL, w.HANDLE, w.DWORD,
                                  w.LPWSTR, ctypes.POINTER(w.DWORD))
        self.close_handle = bind(kernel, "CloseHandle", w.BOOL, w.HANDLE)

    def pid(self, hwnd):
        pid = w.DWORD()
        self.get_pid(hwnd, ctypes.byref(pid))
        return pid.value

    def profile_pid(self, profile):
        # Chromium's Windows process singleton names its message-only HWND with the profile root.
        hwnd = self.find_window(-3, None, "Chrome_MessageWindow", str(profile))
        return self.pid(hwnd) if hwnd else 0

    def executable(self, pid):
        process = self.open_process(0x1000, False, pid)  # PROCESS_QUERY_LIMITED_INFORMATION
        if not process:
            return None
        try:
            buffer = ctypes.create_unicode_buffer(32768)
            size = w.DWORD(len(buffer))
            if self.process_image(process, 0, buffer, ctypes.byref(size)):
                return buffer.value
        finally:
            self.close_handle(process)

    def profile_windows(self, profile, browser):
        pid = self.profile_pid(profile)
        if not pid or path_key(self.executable(pid) or "") != path_key(browser):
            return []
        windows = []

        @self.enum_callback
        def visit(hwnd, _):
            if self.pid(hwnd) == pid and not self.get_owner(hwnd, 4):  # GW_OWNER
                name = ctypes.create_unicode_buffer(64)
                self.get_class(hwnd, name, len(name))
                if name.value == "Chrome_WidgetWin_1" and self.style(hwnd, GWL_STYLE) & WS_CAPTION == WS_CAPTION:
                    windows.append(Window(hwnd, pid))
            return True

        checked(self.enum_windows(visit, 0))
        return windows

    def alive(self, window):
        return self.pid(window.hwnd) == window.pid

    def style(self, hwnd, index):
        return self.get_long(hwnd, index) & 0xFFFFFFFF

    def set_style(self, hwnd, index, value):
        ctypes.set_last_error(0)
        if not self.set_long(hwnd, index, value) and (error := ctypes.get_last_error()):
            raise ctypes.WinError(error)

    def rectangle(self, hwnd):
        rect = w.RECT()
        checked(self.get_rect(hwnd, ctypes.byref(rect)))
        return rect.left, rect.top, rect.right, rect.bottom

    def opacity(self, hwnd):
        key, alpha, flags = w.DWORD(), w.BYTE(), w.DWORD()
        checked(self.get_alpha(hwnd, ctypes.byref(key), ctypes.byref(alpha), ctypes.byref(flags)))
        return key.value, alpha.value, flags.value

    def normalize(self, hwnd):
        if not self.is_iconic(hwnd):
            return True
        self.show_window(hwnd, SW_SHOWNOACTIVATE)
        # A concurrent shell minimize can win this transition. The next timer
        # tick can retry once the shell has finished it.
        return not self.is_iconic(hwnd)

    def snapshot(self, hwnd):
        if not self.normalize(hwnd):
            return None
        style = self.style(hwnd, GWL_STYLE)
        ex_style = self.style(hwnd, GWL_EXSTYLE)
        rect = self.rectangle(hwnd)
        if ex_style & WS_EX_LAYERED:
            return WindowAppearance(style, ex_style, rect, self.opacity(hwnd))
        return WindowAppearance(style, ex_style, rect)

    def is_stealth(self, hwnd):
        ex_style = self.style(hwnd, GWL_EXSTYLE)
        return (ex_style & (STEALTH_STYLE | WS_EX_APPWINDOW) == STEALTH_STYLE
                and not self.is_iconic(hwnd) and bool(self.is_visible(hwnd)))

    def conceal(self, hwnd, original):
        if not self.normalize(hwnd):
            return
        ex_style = (original.ex_style | STEALTH_STYLE) & ~(WS_EX_APPWINDOW | WS_EX_TOPMOST)
        if self.style(hwnd, GWL_EXSTYLE) != ex_style:
            # Explorer reevaluates taskbar membership on hide/show.
            self.hide_for_style_change(hwnd)
            self.set_style(hwnd, GWL_EXSTYLE, ex_style)
        checked(self.set_alpha(hwnd, 0, 1, LWA_ALPHA))
        checked(self.set_pos(hwnd, HWND_BOTTOM, 0, 0, 0, 0,
                             SWP_NOACTIVATE | SWP_KEEP_POSITION | SWP_FRAMECHANGED | SWP_SHOWWINDOW))

    def hide_for_style_change(self, hwnd):
        checked(self.set_pos(hwnd, None, 0, 0, 0, 0,
                             SWP_NOACTIVATE | SWP_NOZORDER | SWP_KEEP_POSITION | SWP_HIDEWINDOW))

    def restore(self, hwnd, original):
        # Restore opacity before the shell transition, including recovery from a partial conceal.
        current = self.style(hwnd, GWL_EXSTYLE)
        if current & WS_EX_LAYERED:
            checked(self.set_alpha(hwnd, *original.opacity))
        if current != original.ex_style:
            self.hide_for_style_change(hwnd)
        self.set_style(hwnd, GWL_EXSTYLE, original.ex_style)
        if original.ex_style & WS_EX_LAYERED:
            checked(self.set_alpha(hwnd, *original.opacity))
        normal = self.normalize(hwnd)
        # SetWindowPos and ShowWindow own the transient visibility bits.
        transient_bits = WS_VISIBLE | WS_MINIMIZE
        style = (original.style & ~transient_bits) | (self.style(hwnd, GWL_STYLE) & transient_bits)
        self.set_style(hwnd, GWL_STYLE, style)
        x, y, right, bottom = original.rect
        after = HWND_TOPMOST if original.ex_style & WS_EX_TOPMOST else HWND_TOP
        flags = SWP_NOACTIVATE | SWP_FRAMECHANGED | SWP_SHOWWINDOW
        if not normal:
            flags |= SWP_KEEP_POSITION
        checked(self.set_pos(hwnd, after, x, y, right - x, bottom - y,
                             flags))
