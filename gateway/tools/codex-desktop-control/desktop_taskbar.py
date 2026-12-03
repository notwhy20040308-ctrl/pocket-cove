"""Restore the registered Codex taskbar identity after a direct executable launch."""

import ctypes as c
from ctypes import wintypes as w
import uuid


CODEX_APP_ID = "OpenAI.Codex_2p2nqsd0c76g0!App"


def guid(value):
    return (c.c_byte * 16).from_buffer_copy(uuid.UUID(value).bytes_le)


class PropertyKey(c.Structure):
    _fields_ = [("format_id", c.c_byte * 16), ("property_id", w.DWORD)]


class StringProperty(c.Structure):
    _fields_ = [("kind", w.WORD), ("reserved", w.WORD * 3), ("value", c.c_void_p * 2)]


def set_window_app_id(hwnd):
    store = c.c_void_p()
    get_store = c.windll.shell32.SHGetPropertyStoreForWindow
    get_store.argtypes = (w.HWND, c.c_void_p, c.POINTER(c.c_void_p))
    if get_store(hwnd, guid("886d8eeb-8cf2-4446-8d02-cdba1dbdcf99"), c.byref(store)) < 0:
        return False
    methods = c.cast(store, c.POINTER(c.POINTER(c.c_void_p))).contents
    release = c.WINFUNCTYPE(w.ULONG, c.c_void_p)(methods[2])
    set_value = c.WINFUNCTYPE(c.c_long, c.c_void_p, c.POINTER(PropertyKey), c.POINTER(StringProperty))(methods[6])
    key = PropertyKey(guid("9f4c2855-9f79-4b39-a8d0-e1d42de1d5f3"), 5)
    app_id = c.create_unicode_buffer(CODEX_APP_ID)
    prop = StringProperty(31, value=(c.c_void_p * 2)(c.addressof(app_id), None))
    try:
        return set_value(store, c.byref(key), c.byref(prop)) >= 0
    finally:
        release(store)


def restore_taskbar_identity(pid):
    user = c.windll.user32
    callback = c.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)
    user.EnumWindows.argtypes = (callback, w.LPARAM)
    user.GetWindowThreadProcessId.argtypes = (w.HWND, c.POINTER(w.DWORD))
    user.IsWindowVisible.argtypes = (w.HWND,)
    user.GetClassNameW.argtypes = (w.HWND, w.LPWSTR, c.c_int)
    user.GetWindowTextLengthW.argtypes = (w.HWND,)
    changed = False

    @callback
    def inspect(hwnd, _):
        nonlocal changed
        owner = w.DWORD()
        user.GetWindowThreadProcessId(hwnd, c.byref(owner))
        if owner.value == pid and user.IsWindowVisible(hwnd) and user.GetWindowTextLengthW(hwnd):
            name = c.create_unicode_buffer(80)
            if user.GetClassNameW(hwnd, name, len(name)) and name.value == "Chrome_WidgetWin_1":
                changed = set_window_app_id(hwnd) or changed
        return True

    user.EnumWindows(inspect, 0)
    return changed
