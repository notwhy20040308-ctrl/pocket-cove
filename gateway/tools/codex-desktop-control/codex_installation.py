"""Resolve the desktop and CLI for the current Windows user's Codex installation."""
import ctypes
import os
from pathlib import Path


PACKAGE_FAMILY = "OpenAI.Codex_2p2nqsd0c76g0"
PACKAGE_NAME, PUBLISHER = PACKAGE_FAMILY.casefold().split("_")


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


def resolve_codex(desktop, cli):
    desktop, cli = Path(desktop), Path(cli)
    if not is_codex_package(desktop.parent.parent):
        return desktop, cli
    desktop = find_codex() or desktop
    if not desktop.is_file():
        raise FileNotFoundError(f"找不到当前 Windows 用户的 Codex 桌面程序：{desktop}")
    if (not any(is_codex_package(folder) for folder in cli.parents) and cli.is_file()
            and not cli.resolve().is_relative_to(cli_cache().resolve())):
        return desktop, cli
    cli = find_codex_cli(desktop)
    if cli is None:
        raise FileNotFoundError(f"找不到 Codex 桌面版的 CLI：{desktop}")
    return desktop, cli
