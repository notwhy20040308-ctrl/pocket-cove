"""Create a per-user .lnk with the Windows Shell Link COM interface."""
import ctypes
import os
import tempfile
import uuid
from ctypes import wintypes
from pathlib import Path


class ShortcutConflict(ValueError):
    """A same-name shortcut is owned by a different installation."""


def desktop_directory():
    buffer = ctypes.create_unicode_buffer(32768)
    if ctypes.windll.shell32.SHGetFolderPathW(None, 0x10, None, 0, buffer) != 0:
        raise OSError("无法定位当前用户的桌面目录。")
    return Path(buffer.value)


def guid(text):
    return (ctypes.c_byte * 16).from_buffer_copy(uuid.UUID(text).bytes_le)


def method(obj, slot, *types):
    table = ctypes.cast(obj, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))).contents
    return ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, *types)(table[slot])


def checked(value):
    if value < 0:
        raise OSError(f"Windows 快捷方式操作失败（HRESULT {value & 0xffffffff:08x}）。")


def link_arguments(value):
    count = ctypes.c_int()
    parse = ctypes.windll.shell32.CommandLineToArgvW
    parse.argtypes = [wintypes.LPCWSTR, ctypes.POINTER(ctypes.c_int)]
    parse.restype = ctypes.POINTER(wintypes.LPWSTR)
    argv = parse("launcher.exe " + value, ctypes.byref(count))
    if not argv:
        raise ctypes.WinError()
    try:
        return tuple(argv[i] for i in range(1, count.value))
    finally:
        ctypes.windll.kernel32.LocalFree(ctypes.cast(argv, ctypes.c_void_p))


def ensure_shortcut(path, target, arguments, working_dir):
    ole = ctypes.windll.ole32
    checked(ole.CoInitialize(None))
    shell = ctypes.c_void_p()
    persist = ctypes.c_void_p()
    temporary = None
    try:
        checked(ole.CoCreateInstance(guid("00021401-0000-0000-c000-000000000046"), None, 1,
                                     guid("000214f9-0000-0000-c000-000000000046"), ctypes.byref(shell)))
        checked(method(shell, 0, ctypes.c_void_p, ctypes.c_void_p)(
            shell, guid("0000010b-0000-0000-c000-000000000046"), ctypes.byref(persist)))
        wide = wintypes.LPCWSTR
        if path.exists():
            try:
                checked(method(persist, 5, wide, wintypes.DWORD)(persist, str(path), 0))
            except OSError as exc:
                raise ShortcutConflict(f"桌面同名文件无法作为快捷方式读取：{path.name}") from exc
            executable = ctypes.create_unicode_buffer(32768)
            args = ctypes.create_unicode_buffer(32768)
            checked(method(shell, 3, wintypes.LPWSTR, ctypes.c_int, ctypes.c_void_p, wintypes.DWORD)(
                shell, executable, len(executable), None, 4))
            checked(method(shell, 10, wintypes.LPWSTR, ctypes.c_int)(shell, args, len(args)))
            if Path(executable.value) != target or link_arguments(args.value) != link_arguments(arguments):
                raise ShortcutConflict(f"桌面已有同名快捷方式。请将它改名，再打开安装向导：{path.name}")
            return
        checked(method(shell, 20, wide)(shell, str(target)))
        checked(method(shell, 11, wide)(shell, arguments))
        checked(method(shell, 9, wide)(shell, str(working_dir)))
        fd, name = tempfile.mkstemp(suffix=".lnk", dir=path.parent)
        os.close(fd)
        temporary = Path(name)
        checked(method(persist, 6, wide, wintypes.BOOL)(persist, str(temporary), True))
        temporary.rename(path)  # Windows refuses to replace a newly created competing shortcut.
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
        for obj in (persist, shell):
            if obj:
                method(obj, 2)(obj)
        ole.CoUninitialize()
