"""Read whether a Windows Codex desktop process is present."""

import csv
import ctypes as c
from ctypes import wintypes as w
import os
from pathlib import Path
import subprocess


def codex_image(path):
    image = Path(path)
    return (image.name.casefold() == "chatgpt.exe" and image.parent.name.casefold() == "app"
            and image.parent.parent.name.casefold().startswith("openai.codex_"))


def process_image(pid):
    kernel = c.WinDLL("kernel32", use_last_error=True)
    kernel.OpenProcess.argtypes = (w.DWORD, w.BOOL, w.DWORD)
    kernel.OpenProcess.restype = w.HANDLE
    kernel.CloseHandle.argtypes = (w.HANDLE,)
    kernel.QueryFullProcessImageNameW.argtypes = (w.HANDLE, w.DWORD, w.LPWSTR, c.POINTER(w.DWORD))
    handle = kernel.OpenProcess(0x1000, False, pid)
    if not handle:
        return None
    try:
        path = c.create_unicode_buffer(2048)
        length = w.DWORD(len(path))
        return path.value if kernel.QueryFullProcessImageNameW(handle, 0, path, c.byref(length)) else None
    finally:
        kernel.CloseHandle(handle)


def desktop_pids():
    tasklist = Path(os.environ["SystemRoot"]) / "System32/tasklist.exe"
    result = subprocess.run([tasklist, "/FI", "IMAGENAME eq ChatGPT.exe", "/FO", "CSV", "/NH"],
                            check=True, capture_output=True, creationflags=subprocess.CREATE_NO_WINDOW, timeout=3)
    return {int(row[1]) for row in csv.reader(result.stdout.decode("mbcs", "replace").splitlines())
            if len(row) > 1 and row[0].casefold() == "chatgpt.exe" and row[1].isdigit()}


def observe_desktop(*, list_pids=desktop_pids, read_image=process_image):
    unknown = False
    for pid in list_pids():
        path = read_image(pid)
        if path is None:
            unknown = True
        elif codex_image(path):
            return "running"
    return "unknown" if unknown else "stopped"


if __name__ == "__main__":
    print(observe_desktop())
