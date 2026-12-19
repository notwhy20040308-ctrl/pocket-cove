"""Resolve the desktop and CLI for the current Windows user's Codex installation."""
import ctypes
import os
from pathlib import Path
import subprocess
import tempfile


PACKAGE_FAMILY = "OpenAI.Codex_2p2nqsd0c76g0"
PACKAGE_NAME, PUBLISHER = PACKAGE_FAMILY.casefold().split("_")
APP_EXECUTION_ALIAS = "chatgpt-desktop.exe"
APP_USER_MODEL_ID = f"{PACKAGE_FAMILY}!App"
_IO_REPARSE_TAG_APPEXECLINK = 0x8000001B
_FSCTL_GET_REPARSE_POINT = 0x000900A8
_FILE_FLAG_BACKUP_SEMANTICS = 0x02000000
_FILE_FLAG_OPEN_REPARSE_POINT = 0x00200000
_INVALID_HANDLE_VALUE = ctypes.c_void_p(-1).value


def is_codex_app_execution_alias(path):
    """Verify that path is a Windows MSIX AppExecutionAlias targeting OpenAI.Codex!App."""
    if os.name != "nt":
        return False
    target = Path(path)
    if not target.exists():
        return False
    kernel = ctypes.windll.kernel32
    kernel.CreateFileW.argtypes = [ctypes.c_wchar_p, ctypes.c_uint32, ctypes.c_uint32,
                                   ctypes.c_void_p, ctypes.c_uint32, ctypes.c_uint32, ctypes.c_void_p]
    kernel.CreateFileW.restype = ctypes.c_void_p
    kernel.DeviceIoControl.argtypes = [ctypes.c_void_p, ctypes.c_uint32, ctypes.c_void_p, ctypes.c_uint32,
                                       ctypes.c_void_p, ctypes.c_uint32, ctypes.POINTER(ctypes.c_uint32), ctypes.c_void_p]
    kernel.DeviceIoControl.restype = ctypes.c_int
    kernel.CloseHandle.argtypes = [ctypes.c_void_p]
    handle = kernel.CreateFileW(
        str(target), 0, 7, None, 3,
        _FILE_FLAG_OPEN_REPARSE_POINT | _FILE_FLAG_BACKUP_SEMANTICS, None,
    )
    if not handle or handle == _INVALID_HANDLE_VALUE:
        return False
    try:
        buf = ctypes.create_string_buffer(4096)
        returned = ctypes.c_uint32(0)
        if not kernel.DeviceIoControl(handle, _FSCTL_GET_REPARSE_POINT, None, 0,
                                      buf, len(buf), ctypes.byref(returned), None):
            return False
        if returned.value < 12:
            return False
        tag = int.from_bytes(buf.raw[:4], "little")
        if tag != _IO_REPARSE_TAG_APPEXECLINK:
            return False
        payload = buf.raw[8:returned.value].decode("utf-16le", errors="ignore")
        return APP_USER_MODEL_ID.casefold() in payload.casefold()
    finally:
        kernel.CloseHandle(handle)


def find_codex_alias(desktop=None):
    """Return the MSIX AppExecutionAlias so launched Codex retains full Windows Package Identity."""
    if desktop is not None:
        desktop_path = Path(desktop)
        if not is_codex_package(desktop_path.parent.parent):
            return None
    local_app_data = os.environ.get("LOCALAPPDATA")
    if not local_app_data:
        return None
    alias = Path(local_app_data) / "Microsoft/WindowsApps" / APP_EXECUTION_ALIAS
    return alias if is_codex_app_execution_alias(alias) else None


def find_codex():
    kernel = ctypes.windll.kernel32
    count, length = ctypes.c_uint32(), ctypes.c_uint32()
    find = kernel.GetPackagesByPackageFamily
    if find(PACKAGE_FAMILY, ctypes.byref(count), None, ctypes.byref(length), None) != 122:
        return None
    names = (ctypes.c_wchar_p * count.value)()
    buffer = ctypes.create_unicode_buffer(length.value)
    if find(PACKAGE_FAMILY, ctypes.byref(count), names, ctypes.byref(length), buffer) != 0:
        return None
    for package in sorted(names, key=lambda name: tuple(map(int, name.split("_")[1].split("."))), reverse=True):
        length = ctypes.c_uint32()
        locate = kernel.GetPackagePathByFullName
        if locate(package, ctypes.byref(length), None) != 122:
            continue
        path = ctypes.create_unicode_buffer(length.value)
        if locate(package, ctypes.byref(length), path) == 0:
            exe = Path(path.value) / "app/ChatGPT.exe"
            if exe.is_file():
                return exe
    return None


def cli_cache():
    return Path(os.environ["LOCALAPPDATA"]) / "OpenAI/Codex/bin"


def find_codex_cli(desktop):
    bundled = desktop.parent / "resources/codex.exe"
    if bundled.is_file():
        return bundled
    return max((p for p in cli_cache().glob("*/codex.exe") if p.is_file()),
               key=lambda path: path.stat().st_mtime, default=None)


def is_codex_package(folder):
    name = folder.name.casefold()
    return name.startswith(PACKAGE_NAME + "_") and name.endswith("_" + PUBLISHER)


def pending_package(current):
    """Look only for a newer main package matching the registered CPU architecture."""
    def version(folder):
        parts = folder.name.split("_")
        if len(parts) != 5 or parts[3] or not is_codex_package(folder):
            return ()
        numbers = parts[1].split(".")
        if len(numbers) != 4 or not all(n.isascii() and n.isdecimal() for n in numbers):
            return ()
        return tuple(map(int, numbers))

    latest = version(current)
    if not latest:
        return None
    best = None
    for folder in current.parent.glob("OpenAI.Codex_*"):
        candidate = version(folder)
        if candidate <= latest or folder.name.split("_")[2] != current.name.split("_")[2]:
            continue
        if (folder / "app/ChatGPT.exe").is_file() and (folder / "app/resources/codex.exe").is_file():
            latest, best = candidate, folder
    return best


# Use the OS WinRT metadata and Framework compiler already required by the
# bridge. The helper is built only on a pending upgrade. Never force-close apps.
_REGISTER = """using System;
using Windows.Management.Deployment;
class RegisterCodex {
    static int Main(string[] args) {
        try {
            var manager = new PackageManager();
            var op = manager.RegisterPackagesByFullNameAsync(args, new RegisterPackageOptions());
            while (op.Status == Windows.Foundation.AsyncStatus.Started)
                System.Threading.Thread.Sleep(50);
            return String.IsNullOrEmpty(op.GetResults().ErrorText) ? 0 : 1;
        } catch (Exception) { return 1; }
    }
}"""


def register_staged(folder):
    # Ask Windows to resolve the staged identity. Never run a candidate from
    # a directory listing or write a version back into desktop.json.
    locate = ctypes.windll.kernel32.GetStagedPackagePathByFullName
    length = ctypes.c_uint32()
    if locate(folder.name, ctypes.byref(length), None) != 122:
        return
    path = ctypes.create_unicode_buffer(length.value)
    if locate(folder.name, ctypes.byref(length), path) or Path(path.value) != folder:
        return
    win = Path(os.environ["SystemRoot"])
    net = win / "Microsoft.NET"
    compiler = next((net / arch / "v4.0.30319/csc.exe" for arch in ("Framework64", "Framework")
                     if (net / arch / "v4.0.30319/csc.exe").is_file()), None)
    runtime = next((net / "assembly/GAC_MSIL/System.Runtime").glob("*/System.Runtime.dll"), None)
    if not compiler or not runtime:
        return
    metadata = win / "System32/WinMetadata"
    refs = [runtime, *(metadata / ("Windows." + name + ".winmd")
                       for name in ("Foundation", "Management", "ApplicationModel"))]
    with tempfile.TemporaryDirectory() as scratch:
        source = Path(scratch) / "RegisterCodex.cs"
        source.write_text(_REGISTER, encoding="ascii")
        exe = source.with_suffix(".exe")
        flags = dict(creationflags=subprocess.CREATE_NO_WINDOW, stdin=subprocess.DEVNULL,
                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
        subprocess.run([compiler, "/nologo", "/out:" + str(exe),
                        *("/r:" + str(ref) for ref in refs), source], timeout=10, **flags)
        subprocess.run([exe, folder.name], timeout=30, **flags)


def resolve_codex(desktop, cli):
    desktop, cli = Path(desktop), Path(cli)
    if not is_codex_package(desktop.parent.parent):
        return desktop, cli
    registered = find_codex()
    desktop = registered or desktop
    if registered:
        try:
            pending = pending_package(registered.parent.parent)
        except OSError:
            pending = None
        if pending:
            try:
                register_staged(pending)
            except (OSError, AttributeError, subprocess.SubprocessError):
                # The Store may be updating the same package. Re-read even on timeout.
                pass
            desktop = find_codex() or registered
    if not desktop.is_file():
        raise FileNotFoundError(f"找不到当前 Windows 用户的 Codex 桌面程序：{desktop}")
    if (not any(is_codex_package(folder) for folder in cli.parents) and cli.is_file()
            and not cli.resolve().is_relative_to(cli_cache().resolve())):
        return desktop, cli
    cli = find_codex_cli(desktop)
    if cli is None:
        raise FileNotFoundError(f"找不到 Codex 桌面版的 CLI：{desktop}")
    return desktop, cli
