"""Two-tier disk hygiene audit and safe opt-in cleanup for AgentPocket.

Default mode is 100% READ-ONLY (writing only the single JSON report file).
Manual `--apply --yes` acts solely on verified OTA retention candidates by default.
Gateway `releases/` is strictly report-only; linked worktrees and tool-marked
disposable temp dirs remain report-only unless explicitly opted in.
"""
from __future__ import annotations

import argparse
import csv
import ctypes
from ctypes import wintypes
from datetime import datetime, timezone
import importlib.util
import io
import json
import locale
import os
from pathlib import Path
import re
import shutil
import socket
import stat
import struct
import subprocess
import sys
import tempfile
import time
from typing import Any, Callable

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_REPO_DIR = ROOT
DEFAULT_MIN_FREE_GIB = 30.0
DEFAULT_KEEP_OTA_VERSIONS = 5
DEFAULT_OTA_GRACE_SECONDS = 600
DEFAULT_TEST_AGE_HOURS = 24.0
DEFAULT_WORKTREE_AGE_HOURS = 24.0
DEFAULT_HYGIENE_TASK_NAME = "AgentPocketDiskHygieneDaily"
CRITICAL_PORTS = (45899, 8899, 8898)

DISPOSABLE_TEMP_MARKER = ".agent-pocket-disposable-temp"
RETIRED_RELEASE_MARKER = ".retired.json"

_TEMP_GIT_CONFIG_EXACT = frozenset({"GIT_CONFIG_COUNT", "GIT_CONFIG_PARAMETERS"})
_TEMP_GIT_CONFIG_PREFIXES = ("GIT_CONFIG_KEY_", "GIT_CONFIG_VALUE_")
_RELEASE_REF_RE = re.compile(r"(?:^|[\\/\"'\s=])releases[\\/]([^\\/\"'\s,;<>|*?]+)", re.IGNORECASE)
_LOCAL_SCRIPT_REF_RE = re.compile(r'["\']?([A-Za-z]:[\\/][^"\'\r\n]+?\.(?:cmd|bat|py|mjs|js))["\']?', re.IGNORECASE)
_PROTECTED_WORKTREE_TOKENS = ("iss227-public-pending",)
_PROTECTED_TEST_DIR_NAMES = frozenset({"delta-updates-20261124"})
_REPORT_MARKERS = frozenset({"transport.json", "report.json", "summary.json", "evidence.json"})
_EVIDENCE_SUFFIXES = frozenset({
    ".md", ".markdown", ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp",
    ".pdf", ".mp4", ".webm", ".har", ".zip",
})
_WORKTREE_ALLOWED_DEP_LINKS = frozenset({"node_modules", "relay/node_modules"})
_PROCESS_NAMES_TO_INSPECT = frozenset({"node.exe", "python.exe", "pythonw.exe"})

_ERROR_NOT_SUPPORTED = 50
_ERROR_INSUFFICIENT_BUFFER = 122
_ERROR_NO_DATA = 232


def resolve_default_data_dir() -> Path:
    env_dir = os.environ.get("AGENT_POCKET_DATA_DIR", "").strip()
    if env_dir:
        return Path(env_dir)
    if sys.platform == "win32":
        preferred = Path.home() / ".agent-pocket"
        if (preferred / "gateway.json").is_file():
            return preferred
        canonical = Path.home() / ".agent-pocket"
        if canonical.is_dir():
            return canonical
    return Path.home() / ".agent-pocket"


def resolve_default_tests_dir() -> Path:
    env_dir = os.environ.get("AGENT_POCKET_TESTS_DIR", "").strip()
    if env_dir:
        return Path(env_dir)
    if sys.platform == "win32":
        legacy_tests = ROOT / ".tmp-tests"
        if legacy_tests.is_dir():
            return legacy_tests
    return Path(tempfile.gettempdir()) / "agent-pocket-tests"


def _load_ota_retention():
    module_path = ROOT / "gateway" / "tools" / "releases" / "ota_retention.py"
    spec = importlib.util.spec_from_file_location("pocket_ota_retention", module_path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _is_temp_git_config_key(key: str) -> bool:
    upper = key.upper()
    return upper in _TEMP_GIT_CONFIG_EXACT or upper.startswith(_TEMP_GIT_CONFIG_PREFIXES)


def clean_git_env(base_env: dict[str, str] | None = None) -> dict[str, str]:
    """Strip temporary injected GIT_CONFIG_* variables while preserving other env vars."""
    source = os.environ if base_env is None else base_env
    return {k: v for k, v in source.items() if not _is_temp_git_config_key(k)}


def run_git(
    repo: Path,
    args: list[str],
    *,
    check: bool = True,
    env: dict[str, str] | None = None,
) -> subprocess.CompletedProcess[str]:
    cmd = [
        "git",
        "-C",
        str(repo),
        "-c",
        "safe.directory=*",
        "-c",
        "core.quotepath=false",
        "--no-optional-locks",
        *args,
    ]
    kwargs: dict[str, Any] = {}
    if sys.platform == "win32":
        kwargs["creationflags"] = subprocess.CREATE_NO_WINDOW
    result = subprocess.run(
        cmd,
        env=clean_git_env(env),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        **kwargs,
    )
    if check and result.returncode != 0:
        detail = (result.stderr or result.stdout or "").strip()
        raise RuntimeError(f"git {' '.join(args)} failed (rc={result.returncode}): {detail}")
    return result


def _is_reparse_stat(st: os.stat_result) -> bool:
    if stat.S_ISLNK(st.st_mode):
        return True
    attrs = getattr(st, "st_file_attributes", 0)
    return bool(attrs & getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0))


def is_reparse_or_link(path: Path) -> bool:
    try:
        st = os.lstat(path)
    except OSError:
        return True
    return _is_reparse_stat(st)


def _is_valid_single_name(name: Any) -> bool:
    return (
        isinstance(name, str)
        and bool(name)
        and "/" not in name
        and "\\" not in name
        and name not in (".", "..")
    )


def _verify_no_reparse_child(root: Path, rel_name: str) -> tuple[Path, os.stat_result]:
    """Return unresolved (root / rel_name, lstat) after rejecting traversal and reparse points."""
    if not _is_valid_single_name(rel_name):
        raise ValueError(f"Refusing unsafe relative name: {rel_name!r}")
    if is_reparse_or_link(root):
        raise ValueError(f"Refusing reparse root directory: {root}")
    candidate = root / rel_name
    st = os.lstat(candidate)
    if _is_reparse_stat(st):
        raise ValueError(f"Refusing reparse point or symlink: {candidate}")
    return candidate, st


def dir_size_no_follow(path: Path) -> tuple[int, float, bool]:
    """Return (logical_bytes, latest_mtime, scan_incomplete) without traversing junctions/symlinks."""
    try:
        root_st = os.lstat(path)
    except OSError:
        return 0, 0.0, True
    if _is_reparse_stat(root_st):
        return 0, root_st.st_mtime, False
    if not stat.S_ISDIR(root_st.st_mode):
        return (root_st.st_size if stat.S_ISREG(root_st.st_mode) else 0), root_st.st_mtime, False

    total = 0
    latest_mtime = root_st.st_mtime
    incomplete = False
    stack = [path]
    while stack:
        current = stack.pop()
        try:
            with os.scandir(current) as it:
                for entry in it:
                    try:
                        st = entry.stat(follow_symlinks=False)
                    except OSError:
                        incomplete = True
                        continue
                    if st.st_mtime > latest_mtime:
                        latest_mtime = st.st_mtime
                    if _is_reparse_stat(st):
                        continue
                    if stat.S_ISDIR(st.st_mode):
                        stack.append(Path(entry.path))
                    elif stat.S_ISREG(st.st_mode):
                        total += st.st_size
        except OSError:
            incomplete = True
            continue
    return total, latest_mtime, incomplete


def _safe_unlink_verified_file(child: Path, expected_dev: int, expected_ino: int) -> None:
    """Unlink a regular non-link, non-hardlink file after re-verifying (st_dev, st_ino)."""
    st = os.lstat(child)
    if _is_reparse_stat(st):
        raise ValueError(f"Refusing to unlink reparse point as regular file: {child}")
    if not stat.S_ISREG(st.st_mode):
        raise ValueError(f"Refusing to unlink non-regular file: {child}")
    if st.st_nlink > 1:
        raise ValueError(f"Refusing to unlink hardlinked file (nlink={st.st_nlink}): {child}")
    if (st.st_dev, st.st_ino) != (expected_dev, expected_ino):
        raise ValueError(f"File identity changed before unlink: {child}")
    try:
        os.unlink(child)
    except PermissionError:
        # Only clear read-only bit after re-verifying it is still the exact non-link, non-hardlink file.
        st2 = os.lstat(child)
        if _is_reparse_stat(st2) or not stat.S_ISREG(st2.st_mode) or st2.st_nlink > 1:
            raise ValueError(f"Refusing to chmod unsafe file: {child}")
        if (st2.st_dev, st2.st_ino) != (expected_dev, expected_ino):
            raise ValueError(f"File identity changed before chmod: {child}")
        os.chmod(child, stat.S_IWRITE | stat.S_IREAD)
        os.unlink(child)


def safe_rmtree_no_follow(
    path: Path,
    *,
    expected_root_id: tuple[int, int] | None = None,
) -> None:
    """Remove a directory tree without following/chmodding links, junctions, or hardlinks."""
    root_st = os.lstat(path)
    if _is_reparse_stat(root_st):
        raise ValueError(f"Refusing to recursively remove reparse point: {path}")
    if not stat.S_ISDIR(root_st.st_mode):
        raise ValueError(f"Refusing to recursively remove non-directory: {path}")
    if expected_root_id is not None and (root_st.st_dev, root_st.st_ino) != expected_root_id:
        raise ValueError(f"Root directory identity changed before removal: {path}")

    def _remove_dir(dir_path: Path, expected_id: tuple[int, int]) -> None:
        st_dir = os.lstat(dir_path)
        if _is_reparse_stat(st_dir) or not stat.S_ISDIR(st_dir.st_mode):
            raise ValueError(f"Refusing to traverse reparse or non-directory: {dir_path}")
        if (st_dir.st_dev, st_dir.st_ino) != expected_id:
            raise ValueError(f"Directory identity changed during traversal: {dir_path}")

        children: list[tuple[Path, os.stat_result]] = []
        with os.scandir(dir_path) as it:
            for entry in it:
                child = dir_path / entry.name
                child_st = os.lstat(child)
                children.append((child, child_st))

        for child, child_st in children:
            if _is_reparse_stat(child_st):
                # Remove ONLY the junction/symlink entry itself; NEVER chmod or descend into target.
                if stat.S_ISDIR(child_st.st_mode) and not stat.S_ISLNK(child_st.st_mode):
                    os.rmdir(child)
                else:
                    try:
                        os.unlink(child)
                    except OSError:
                        os.rmdir(child)
            elif stat.S_ISDIR(child_st.st_mode):
                _remove_dir(child, (child_st.st_dev, child_st.st_ino))
            elif stat.S_ISREG(child_st.st_mode):
                _safe_unlink_verified_file(child, child_st.st_dev, child_st.st_ino)
            else:
                raise ValueError(f"Refusing to remove special file: {child}")

        st_final = os.lstat(dir_path)
        if _is_reparse_stat(st_final) or (st_final.st_dev, st_final.st_ino) != expected_id:
            raise ValueError(f"Directory identity changed before rmdir: {dir_path}")
        os.rmdir(dir_path)

    _remove_dir(path, (root_st.st_dev, root_st.st_ino))


def extract_release_names(text: str) -> set[str]:
    if not isinstance(text, str) or not text:
        return set()
    return {m.group(1).strip() for m in _RELEASE_REF_RE.finditer(text) if m.group(1).strip()}


def _walk_json_strings(obj: Any) -> list[str]:
    found: list[str] = []
    if isinstance(obj, str):
        found.append(obj)
    elif isinstance(obj, dict):
        for v in obj.values():
            found.extend(_walk_json_strings(v))
    elif isinstance(obj, list):
        for item in obj:
            found.extend(_walk_json_strings(item))
    return found


def _read_json(path: Path) -> Any:
    return json.loads(path.read_text(encoding="utf-8-sig"))


def _decode_win32_cmd_bytes(raw: bytes) -> str:
    """Decode raw bytes from Windows CLI tools (strict UTF-8, then preferred/OEM, then replace)."""
    if not raw:
        return ""
    try:
        return raw.decode("utf-8")
    except UnicodeDecodeError:
        pass
    encodings: list[str] = []
    pref = locale.getpreferredencoding(False)
    if pref:
        encodings.append(pref)
    if sys.platform == "win32" and "oem" not in {e.lower() for e in encodings}:
        encodings.append("oem")
    for enc in encodings:
        try:
            return raw.decode(enc)
        except (LookupError, UnicodeDecodeError):
            continue
    return raw.decode(pref or "utf-8", errors="replace")


def extract_win32_tcp_port(net_port: int) -> int:
    """Extract host-byte-order TCP port from Win32 32-bit dwLocalPort (masking upper 16 bits)."""
    return socket.ntohs(int(net_port) & 0xFFFF)


def _query_extended_tcp_table(table_fn: Any, family: int, *, max_attempts: int = 3) -> tuple[bool, bytes | None, int]:
    """Bounded retry wrapper for iphlpapi.GetExtendedTcpTable on ERROR_INSUFFICIENT_BUFFER (122)."""
    size = ctypes.c_uint32(0)
    rc = table_fn(None, ctypes.byref(size), False, family, 3, 0)
    if rc == 0:
        return True, b"", 0
    if rc in (_ERROR_NO_DATA, _ERROR_NOT_SUPPORTED):
        return True, b"", rc
    if rc != _ERROR_INSUFFICIENT_BUFFER:
        return False, None, rc

    for _ in range(max_attempts):
        alloc = max(int(size.value), 64)
        buf = ctypes.create_string_buffer(alloc)
        rc = table_fn(buf, ctypes.byref(size), False, family, 3, 0)
        if rc == 0:
            return True, buf.raw[:alloc], 0
        if rc in (_ERROR_NO_DATA, _ERROR_NOT_SUPPORTED):
            return True, b"", rc
        if rc != _ERROR_INSUFFICIENT_BUFFER:
            return False, None, rc
    return False, None, _ERROR_INSUFFICIENT_BUFFER


def _win32_tcp_listeners() -> dict[str, Any]:
    """Return {listeners, ipv4Ok, ipv6Ok, errors} via iphlpapi.GetExtendedTcpTable."""
    if sys.platform != "win32":
        return {"listeners": {}, "ipv4Ok": False, "ipv6Ok": False, "errors": ["unsupported platform"]}

    table = ctypes.windll.iphlpapi.GetExtendedTcpTable
    listeners: dict[int, set[int]] = {}
    errors: list[str] = []

    # IPv4: TCP_TABLE_OWNER_PID_LISTENER = 3, row = 6 * uint32 (24 bytes)
    ipv4_ok, raw4, rc4 = _query_extended_tcp_table(table, socket.AF_INET, max_attempts=3)
    if not ipv4_ok:
        errors.append(f"GetExtendedTcpTable(AF_INET) failed with code {rc4}")
    elif raw4 and len(raw4) >= 4:
        (count,) = struct.unpack_from("<I", raw4, 0)
        for i in range(count):
            offset = 4 + i * 24
            if offset + 24 > len(raw4):
                ipv4_ok = False
                errors.append("GetExtendedTcpTable(AF_INET) buffer truncated")
                break
            _, _, net_port, _, _, pid = struct.unpack_from("<6I", raw4, offset)
            if pid > 0:
                listeners.setdefault(pid, set()).add(extract_win32_tcp_port(net_port))

    # IPv6: row = 16b localAddr + 4b scope + 4b port + 16b remote + 4b scope + 4b port + 4b state + 4b pid (56 bytes)
    ipv6_ok, raw6, rc6 = _query_extended_tcp_table(table, socket.AF_INET6, max_attempts=3)
    if not ipv6_ok:
        errors.append(f"GetExtendedTcpTable(AF_INET6) failed with code {rc6}")
    elif raw6 and len(raw6) >= 4:
        (count6,) = struct.unpack_from("<I", raw6, 0)
        for i in range(count6):
            offset = 4 + i * 56
            if offset + 56 > len(raw6):
                ipv6_ok = False
                errors.append("GetExtendedTcpTable(AF_INET6) buffer truncated")
                break
            net_port = struct.unpack_from("<I", raw6, offset + 20)[0]
            pid = struct.unpack_from("<I", raw6, offset + 52)[0]
            if pid > 0:
                listeners.setdefault(pid, set()).add(extract_win32_tcp_port(net_port))

    return {
        "listeners": listeners,
        "ipv4Ok": ipv4_ok,
        "ipv6Ok": ipv6_ok,
        "errors": errors,
    }


def _win32_process_snapshots() -> dict[int, str]:
    """Return {pid: exe_name_lower} via CreateToolhelp32Snapshot."""
    if sys.platform != "win32":
        return {}

    class PROCESSENTRY32W(ctypes.Structure):
        _fields_ = [
            ("dwSize", wintypes.DWORD),
            ("cntUsage", wintypes.DWORD),
            ("th32ProcessID", wintypes.DWORD),
            ("th32DefaultHeapID", ctypes.c_void_p),
            ("th32ModuleID", wintypes.DWORD),
            ("cntThreads", wintypes.DWORD),
            ("th32ParentProcessID", wintypes.DWORD),
            ("pcPriClassBase", wintypes.LONG),
            ("dwFlags", wintypes.DWORD),
            ("szExeFile", wintypes.WCHAR * 260),
        ]

    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.CreateToolhelp32Snapshot.argtypes = [wintypes.DWORD, wintypes.DWORD]
    kernel.CreateToolhelp32Snapshot.restype = wintypes.HANDLE
    kernel.Process32FirstW.argtypes = [wintypes.HANDLE, ctypes.POINTER(PROCESSENTRY32W)]
    kernel.Process32FirstW.restype = wintypes.BOOL
    kernel.Process32NextW.argtypes = [wintypes.HANDLE, ctypes.POINTER(PROCESSENTRY32W)]
    kernel.Process32NextW.restype = wintypes.BOOL
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]

    snap = kernel.CreateToolhelp32Snapshot(0x00000002, 0)
    if snap == ctypes.c_void_p(-1).value or not snap:
        raise OSError(f"CreateToolhelp32Snapshot failed: {ctypes.get_last_error()}")
    result: dict[int, str] = {}
    try:
        entry = PROCESSENTRY32W()
        entry.dwSize = ctypes.sizeof(PROCESSENTRY32W)
        ok = kernel.Process32FirstW(snap, ctypes.byref(entry))
        while ok:
            result[int(entry.th32ProcessID)] = entry.szExeFile.lower()
            ok = kernel.Process32NextW(snap, ctypes.byref(entry))
    finally:
        kernel.CloseHandle(snap)
    return result


def _win32_read_process_info(pid: int) -> tuple[str | None, str | None]:
    """Read (image_path, command_line) via Win32 APIs without PowerShell or WMIC."""
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    ntdll = ctypes.WinDLL("ntdll")
    kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel.OpenProcess.restype = wintypes.HANDLE
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel.QueryFullProcessImageNameW.argtypes = [
        wintypes.HANDLE,
        wintypes.DWORD,
        wintypes.LPWSTR,
        ctypes.POINTER(wintypes.DWORD),
    ]
    kernel.QueryFullProcessImageNameW.restype = wintypes.BOOL
    ntdll.NtQueryInformationProcess.argtypes = [
        wintypes.HANDLE,
        wintypes.ULONG,
        ctypes.c_void_p,
        wintypes.ULONG,
        ctypes.POINTER(wintypes.ULONG),
    ]
    ntdll.NtQueryInformationProcess.restype = wintypes.LONG

    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    ProcessCommandLineInformation = 60

    handle = kernel.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
    if not handle:
        return None, None
    try:
        img_buf = ctypes.create_unicode_buffer(1024)
        img_len = wintypes.DWORD(len(img_buf))
        image_path = (
            img_buf.value
            if kernel.QueryFullProcessImageNameW(handle, 0, img_buf, ctypes.byref(img_len))
            else None
        )

        needed = wintypes.ULONG(0)
        ntdll.NtQueryInformationProcess(handle, ProcessCommandLineInformation, None, 0, ctypes.byref(needed))
        buf_size = max(int(needed.value), 128)
        raw = ctypes.create_string_buffer(buf_size)
        status = ntdll.NtQueryInformationProcess(handle, ProcessCommandLineInformation, raw, buf_size, ctypes.byref(needed))
        cmdline: str | None = None
        if status == 0:
            ptr_size = ctypes.sizeof(ctypes.c_void_p)
            length = int.from_bytes(raw.raw[:2], "little")
            ptr_offset = 8 if ptr_size == 8 else 4
            ptr = int.from_bytes(raw.raw[ptr_offset:ptr_offset + ptr_size], "little")
            if ptr and length > 0:
                cmdline = ctypes.wstring_at(ptr, length // 2)
        return image_path, cmdline
    finally:
        kernel.CloseHandle(handle)


def default_process_provider(critical_ports: tuple[int, ...] = CRITICAL_PORTS) -> dict[str, Any]:
    """Inspect listening processes (especially :45899/:8899/:8898) and node/python workers."""
    if sys.platform != "win32":
        return {"ok": False, "ipv4Ok": False, "ipv6Ok": False, "error": "unsupported platform", "processes": []}
    try:
        tcp = _win32_tcp_listeners()
        all_procs = _win32_process_snapshots()
    except (OSError, OverflowError) as exc:
        return {"ok": False, "ipv4Ok": False, "ipv6Ok": False, "error": str(exc), "processes": []}

    ipv4_ok = bool(tcp["ipv4Ok"])
    ipv6_ok = bool(tcp["ipv6Ok"])
    listeners: dict[int, set[int]] = tcp["listeners"]
    if not (ipv4_ok and ipv6_ok):
        return {
            "ok": False,
            "ipv4Ok": ipv4_ok,
            "ipv6Ok": ipv6_ok,
            "error": "; ".join(tcp["errors"]) or "TCP listener table incomplete",
            "processes": [],
        }

    critical_set = set(critical_ports)
    target_pids: set[int] = set()
    for pid, ports in listeners.items():
        if ports & critical_set:
            target_pids.add(pid)
    for pid, name in all_procs.items():
        if name in _PROCESS_NAMES_TO_INSPECT:
            target_pids.add(pid)

    processes: list[dict[str, Any]] = []
    unreadable_listeners: list[dict[str, Any]] = []
    for pid in sorted(target_pids):
        ports = sorted(listeners.get(pid, set()))
        is_critical = bool(set(ports) & critical_set)
        is_worker_listener = bool(ports) and all_procs.get(pid, "") in _PROCESS_NAMES_TO_INSPECT
        image_path, cmdline = _win32_read_process_info(pid)
        # Fail closed when a critical or worker listening PID's command line cannot be read
        # (reading only node.exe imagePath is NOT sufficient to identify its loaded release!).
        if (is_critical or is_worker_listener) and not (cmdline and cmdline.strip()):
            unreadable_listeners.append({"pid": pid, "ports": ports, "name": all_procs.get(pid, "")})
        processes.append({
            "pid": pid,
            "name": all_procs.get(pid, ""),
            "ports": ports,
            "imagePath": image_path or "",
            "commandLine": cmdline or "",
        })

    if unreadable_listeners:
        return {
            "ok": False,
            "ipv4Ok": ipv4_ok,
            "ipv6Ok": ipv6_ok,
            "error": f"unable to inspect command line for listening PID(s): {unreadable_listeners}",
            "processes": processes,
        }
    return {"ok": True, "ipv4Ok": ipv4_ok, "ipv6Ok": ipv6_ok, "error": None, "processes": processes}


def parse_schtasks_csv_bytes(raw_stdout: bytes) -> dict[str, Any]:
    """Decode and strictly parse `schtasks /query /fo CSV /v` bytes; fail closed on malformed rows."""
    text = _decode_win32_cmd_bytes(raw_stdout)
    tasks: list[dict[str, Any]] = []
    reader = csv.reader(io.StringIO(text))
    header = next(reader, None)
    if not header or len(header) < 10:
        return {"ok": False, "error": "schtasks returned empty or malformed CSV header", "tasks": []}

    header_index = {col.strip().casefold(): idx for idx, col in enumerate(header)}
    idx_name = header_index.get("taskname", 1)
    idx_run = header_index.get("task to run", 8)
    idx_start_in = header_index.get("start in", 9)
    idx_status = header_index.get("status", 3)
    idx_next_run = header_index.get("next run time", 2)
    min_cols = max(idx_name, idx_run, idx_start_in) + 1

    malformed_rows = 0
    for row in reader:
        if not row or all(not cell.strip() for cell in row):
            continue
        if len(row) < min_cols:
            malformed_rows += 1
            continue
        if row[0] == header[0] and row[idx_name] == header[idx_name]:
            continue
        tasks.append({
            "taskName": row[idx_name],
            "taskToRun": row[idx_run],
            "startIn": row[idx_start_in],
            "status": row[idx_status] if len(row) > idx_status else "",
            "nextRunTime": row[idx_next_run] if len(row) > idx_next_run else "",
        })

    if malformed_rows > 0:
        return {
            "ok": False,
            "error": f"schtasks CSV contained {malformed_rows} malformed row(s)",
            "tasks": tasks,
        }
    return {"ok": True, "error": None, "tasks": tasks}


def default_scheduled_tasks_provider() -> dict[str, Any]:
    """Query Windows scheduled tasks via schtasks CSV output (raw bytes, no PowerShell)."""
    if sys.platform != "win32":
        return {"ok": False, "error": "unsupported platform", "tasks": []}
    try:
        proc = subprocess.run(
            ["schtasks", "/query", "/fo", "CSV", "/v"],
            capture_output=True,
            text=False,
            timeout=20,
            creationflags=subprocess.CREATE_NO_WINDOW,
        )
    except (OSError, subprocess.SubprocessError) as exc:
        return {"ok": False, "error": str(exc), "tasks": []}

    if proc.returncode != 0:
        detail = (_decode_win32_cmd_bytes(proc.stderr or proc.stdout)).strip()
        return {"ok": False, "error": f"schtasks exited {proc.returncode}: {detail[:200]}", "tasks": []}

    return parse_schtasks_csv_bytes(proc.stdout)


def query_hygiene_task_status(task_name: str = DEFAULT_HYGIENE_TASK_NAME) -> dict[str, Any]:
    """Read-only operator helper to inspect the scheduled daily disk-hygiene task."""
    if sys.platform != "win32":
        return {"taskName": task_name, "supported": False, "installed": False, "error": "Windows schtasks only"}
    try:
        proc = subprocess.run(
            ["schtasks", "/query", "/tn", task_name, "/fo", "CSV", "/v"],
            capture_output=True,
            text=False,
            timeout=15,
            creationflags=subprocess.CREATE_NO_WINDOW,
        )
    except (OSError, subprocess.SubprocessError) as exc:
        return {"taskName": task_name, "supported": True, "installed": False, "error": str(exc)}

    if proc.returncode != 0:
        detail = _decode_win32_cmd_bytes(proc.stderr or proc.stdout).strip()
        return {
            "taskName": task_name,
            "supported": True,
            "installed": False,
            "reportOnly": None,
            "detail": detail[:240],
        }

    parsed = parse_schtasks_csv_bytes(proc.stdout)
    if not parsed["ok"] or not parsed["tasks"]:
        return {
            "taskName": task_name,
            "supported": True,
            "installed": False,
            "error": parsed.get("error") or "no task record returned",
        }
    task = parsed["tasks"][0]
    action = task.get("taskToRun", "")
    has_apply = "--apply" in action
    return {
        "taskName": task.get("taskName", task_name),
        "supported": True,
        "installed": True,
        "status": task.get("status", ""),
        "nextRunTime": task.get("nextRunTime", ""),
        "taskToRun": action,
        "startIn": task.get("startIn", ""),
        "reportOnly": not has_apply,
    }


def _scan_indirect_task_scripts(data_root: Path, text: str) -> set[str]:
    """Best-effort read-only scan of small launcher scripts referenced by scheduled tasks."""
    refs: set[str] = set()
    for match in _LOCAL_SCRIPT_REF_RE.finditer(text):
        candidate = Path(match.group(1))
        try:
            if not candidate.is_file() or is_reparse_or_link(candidate):
                continue
            resolved = candidate.resolve()
            if not resolved.is_relative_to(data_root):
                continue
            st = os.lstat(candidate)
            if st.st_size > 64 * 1024:
                continue
            body = _decode_win32_cmd_bytes(candidate.read_bytes())
            refs.update(extract_release_names(body))
        except OSError:
            continue
    return refs


def inspect_gateway_releases(
    data_dir: Path,
    *,
    scheduled_tasks_provider: Callable[[], dict[str, Any]] = default_scheduled_tasks_provider,
    process_provider: Callable[[tuple[int, ...]], dict[str, Any]] = default_process_provider,
) -> dict[str, Any]:
    """Audit <data_dir>/releases strictly in report_only mode with fail-closed protection auditing."""
    data_root = data_dir.resolve()
    releases_dir = data_root / "releases"
    protected: dict[str, set[str]] = {}

    def _protect(name: str, reason: str) -> None:
        if name:
            protected.setdefault(name.casefold(), set()).add(reason)

    sources: dict[str, dict[str, Any]] = {}
    gateway_cfg: dict[str, Any] | None = None
    gateway_port = 8899

    # Source 1: gateway.json (missing gateway.json MUST fail closed -> ok=False)
    gw_cfg_path = data_root / "gateway.json"
    if gw_cfg_path.is_file():
        try:
            raw_cfg = _read_json(gw_cfg_path)
            if not isinstance(raw_cfg, dict):
                raise ValueError("gateway.json root is not an object")
            gateway_cfg = raw_cfg
            if isinstance(raw_cfg.get("port"), int) and 1 <= raw_cfg["port"] <= 65535:
                gateway_port = raw_cfg["port"]
            refs = set()
            for s in _walk_json_strings(raw_cfg):
                for rel_name in extract_release_names(s):
                    refs.add(rel_name)
                    _protect(rel_name, "gateway.json")
            sources["gatewayConfig"] = {"ok": True, "present": True, "referencedReleases": sorted(refs)}
        except (OSError, ValueError) as exc:
            sources["gatewayConfig"] = {"ok": False, "present": True, "error": str(exc), "referencedReleases": []}
    else:
        sources["gatewayConfig"] = {
            "ok": False,
            "present": False,
            "error": "gateway.json missing",
            "referencedReleases": [],
        }

    # Source 2: release.json (0 valid manifests MUST fail closed -> ok=False)
    release_manifest_paths: list[Path] = []
    manifest_errors: list[str] = []
    runtime_rel = (gateway_cfg or {}).get("runtimeDirectory", "gateway-runtime")
    runtime_dirs: list[Path] = []
    if isinstance(runtime_rel, str) and runtime_rel:
        runtime_dirs.append((data_root / runtime_rel).resolve())
    default_rt = (data_root / "gateway-runtime").resolve()
    if default_rt not in runtime_dirs:
        runtime_dirs.append(default_rt)

    for rt_dir in runtime_dirs:
        for pointer_name in ("latest-gateway-release.json", "release-pending.json"):
            pointer_path = rt_dir / pointer_name
            if not pointer_path.is_file():
                continue
            try:
                pointer_data = _read_json(pointer_path)
                ref_str = pointer_data.get("releaseRef") if isinstance(pointer_data, dict) else None
                if not isinstance(ref_str, str) or not ref_str:
                    raise ValueError(f"{pointer_name} missing releaseRef")
                ref_path = Path(ref_str)
                if not ref_path.is_absolute():
                    ref_path = (data_root / ref_path).resolve()
                if not ref_path.is_file():
                    raise FileNotFoundError(f"referenced release.json missing: {ref_path}")
                if ref_path not in release_manifest_paths:
                    release_manifest_paths.append(ref_path)
            except (OSError, ValueError) as exc:
                manifest_errors.append(f"{pointer_name}: {exc}")

    gw_entry = (gateway_cfg or {}).get("gatewayEntry")
    if isinstance(gw_entry, str):
        for rel_name in extract_release_names(gw_entry):
            candidate_manifest = releases_dir / rel_name / "release.json"
            if candidate_manifest.is_file() and candidate_manifest not in release_manifest_paths:
                release_manifest_paths.append(candidate_manifest)

    manifest_refs: set[str] = set()
    valid_manifest_count = 0
    for manifest_path in release_manifest_paths:
        try:
            m_data = _read_json(manifest_path)
            if not isinstance(m_data, dict):
                raise ValueError("release.json root is not an object")
            valid_manifest_count += 1
            for rel_name in extract_release_names(str(manifest_path)):
                manifest_refs.add(rel_name)
                _protect(rel_name, f"release.json:{manifest_path.parent.name}")
            for s in _walk_json_strings(m_data):
                for rel_name in extract_release_names(s):
                    manifest_refs.add(rel_name)
                    _protect(rel_name, f"release.json:{manifest_path.parent.name}")
        except (OSError, ValueError) as exc:
            manifest_errors.append(f"{manifest_path.name}: {exc}")

    if valid_manifest_count == 0 and not manifest_errors:
        manifest_errors.append("no valid release.json manifests discovered")

    sources["releaseManifest"] = {
        "ok": len(manifest_errors) == 0 and valid_manifest_count > 0,
        "manifestCount": valid_manifest_count,
        "referencedReleases": sorted(manifest_refs),
        **({"errors": manifest_errors} if manifest_errors else {}),
    }

    # Source 3: Windows scheduled tasks
    try:
        tasks_res = scheduled_tasks_provider()
    except Exception as exc:  # noqa: BLE001
        tasks_res = {"ok": False, "error": str(exc), "tasks": []}
    task_refs: set[str] = set()
    if tasks_res.get("ok"):
        for task in tasks_res.get("tasks", []):
            combined = f"{task.get('taskToRun', '')} {task.get('startIn', '')}"
            found_names = extract_release_names(combined) | _scan_indirect_task_scripts(data_root, combined)
            for rel_name in found_names:
                task_refs.add(rel_name)
                _protect(rel_name, f"scheduled_task:{task.get('taskName', 'unknown')}")
        sources["scheduledTasks"] = {
            "ok": True,
            "taskCount": len(tasks_res.get("tasks", [])),
            "referencedReleases": sorted(task_refs),
        }
    else:
        sources["scheduledTasks"] = {
            "ok": False,
            "error": tasks_res.get("error") or "scheduled tasks query failed",
            "referencedReleases": [],
        }

    # Source 4: Listening & active processes (especially :45899, :8899, :8898)
    ports_to_check = tuple(sorted({*CRITICAL_PORTS, gateway_port}))
    try:
        proc_res = process_provider(ports_to_check)
    except Exception as exc:  # noqa: BLE001
        proc_res = {"ok": False, "error": str(exc), "processes": []}
    proc_refs: set[str] = set()
    if proc_res.get("ok"):
        for proc in proc_res.get("processes", []):
            combined = f"{proc.get('imagePath', '')} {proc.get('commandLine', '')}"
            ports = proc.get("ports") or []
            pid = proc.get("pid")
            port_tag = f"port:{','.join(str(p) for p in ports)}" if ports else "process"
            for rel_name in extract_release_names(combined):
                proc_refs.add(rel_name)
                _protect(rel_name, f"live_{port_tag}:pid={pid}")
        sources["listeningProcesses"] = {
            "ok": True,
            "ipv4Ok": proc_res.get("ipv4Ok", True),
            "ipv6Ok": proc_res.get("ipv6Ok", True),
            "checkedPorts": list(ports_to_check),
            "inspectedProcessCount": len(proc_res.get("processes", [])),
            "referencedReleases": sorted(proc_refs),
        }
    else:
        sources["listeningProcesses"] = {
            "ok": False,
            "ipv4Ok": proc_res.get("ipv4Ok", False),
            "ipv6Ok": proc_res.get("ipv6Ok", False),
            "checkedPorts": list(ports_to_check),
            "error": proc_res.get("error") or "process inspection failed",
            "referencedReleases": [],
        }

    protection_complete = all(src.get("ok") is True for src in sources.values())

    protected_entries: list[dict[str, Any]] = []
    advisory_candidates: list[dict[str, Any]] = []
    has_incomplete_scan = False
    if releases_dir.is_dir() and not is_reparse_or_link(releases_dir):
        for entry in sorted(releases_dir.iterdir(), key=lambda p: p.name):
            reparse = is_reparse_or_link(entry)
            if not reparse and not entry.is_dir():
                continue
            reasons = sorted(protected.get(entry.name.casefold(), set()))
            if reparse:
                reasons.append("reparse_point")
            size_bytes, mtime, scan_incomplete = dir_size_no_follow(entry)
            if scan_incomplete:
                has_incomplete_scan = True
                reasons.append("scan_incomplete")

            # Pending-rollout sealed packages, manual backups, and unknown directories are NEVER eligible.
            # Only directories explicitly marked retired (and unreferenced by all live/config sources)
            # may appear as manual-review advisory candidates.
            if not reparse and not reasons:
                retired_marker = entry / RETIRED_RELEASE_MARKER
                has_retired = os.path.lexists(retired_marker) and not is_reparse_or_link(retired_marker)
                if has_retired:
                    try:
                        retired_data = _read_json(retired_marker)
                        if not isinstance(retired_data, dict):
                            has_retired = False
                    except (OSError, ValueError):
                        has_retired = False
                if not has_retired:
                    if os.path.lexists(entry / "release.json"):
                        reasons.append("pending_or_sealed_release")
                    else:
                        reasons.append("unknown_or_manual_directory")

            item = {
                "name": entry.name,
                "path": entry.as_posix(),
                "bytes": size_bytes,
                "mtime": mtime,
                "scanIncomplete": scan_incomplete,
            }
            if reasons:
                protected_entries.append({**item, "reasons": sorted(set(reasons))})
            else:
                advisory_candidates.append(item)

    # Gateway releases are strictly report-only by default: never eligible for automatic `--apply`.
    return {
        "directory": releases_dir.as_posix(),
        "protectionComplete": protection_complete,
        "mode": "report_only",
        "scanIncomplete": has_incomplete_scan,
        "sources": sources,
        "protected": protected_entries,
        "advisoryCandidates": advisory_candidates,
        "candidates": advisory_candidates if protection_complete else [],
        "eligibleForApply": [],
        "reclaimableBytes": 0,
        "advisoryReclaimableBytes": sum(c["bytes"] for c in advisory_candidates) if protection_complete else 0,
    }


def _check_worktree_status_with_ignored(wt_path: Path) -> tuple[bool, list[str]]:
    """Return (is_clean, reasons) checking tracked, untracked, AND git-ignored files."""
    st_res = run_git(
        wt_path,
        ["status", "--porcelain=v1", "-z", "--no-renames", "--ignored=matching", "--untracked-files=all"],
        check=False,
    )
    if st_res.returncode != 0:
        return False, ["git_status_failed"]

    dirty_reasons: set[str] = set()
    for record in st_res.stdout.split("\0"):
        if not record:
            continue
        code = record[:2]
        rel = record[3:].strip().rstrip("/").replace("\\", "/")
        if code == "!!":
            # Allow ONLY verified regenerable dependency junctions; protect private ignored files (.env, etc.)
            if rel in _WORKTREE_ALLOWED_DEP_LINKS and is_reparse_or_link(wt_path / rel):
                continue
            dirty_reasons.add("ignored_files_present")
        else:
            dirty_reasons.add("dirty_working_tree")
    return len(dirty_reasons) == 0, sorted(dirty_reasons)


def inspect_worktrees(
    repo: Path,
    *,
    min_age_hours: float = DEFAULT_WORKTREE_AGE_HOURS,
    now: float | None = None,
) -> dict[str, Any]:
    """Audit linked git worktrees in report-only mode with ignored-file and 24h age protection."""
    repo = repo.resolve()
    now_ts = time.time() if now is None else float(now)
    min_age_seconds = max(0.0, float(min_age_hours)) * 3600.0

    if not repo.is_dir():
        return {
            "repo": repo.as_posix(),
            "ok": False,
            "mode": "report_only",
            "error": "repo directory missing",
            "protected": [],
            "candidates": [],
            "eligibleForApply": [],
            "reclaimableBytes": 0,
            "advisoryReclaimableBytes": 0,
            "scanIncomplete": False,
        }
    try:
        raw = run_git(repo, ["worktree", "list", "--porcelain", "-z"]).stdout
    except RuntimeError as exc:
        return {
            "repo": repo.as_posix(),
            "ok": False,
            "mode": "report_only",
            "error": str(exc),
            "protected": [],
            "candidates": [],
            "eligibleForApply": [],
            "reclaimableBytes": 0,
            "advisoryReclaimableBytes": 0,
            "scanIncomplete": False,
        }

    records: list[dict[str, str]] = []
    for block in raw.split("\0\0"):
        if not block:
            continue
        rec: dict[str, str] = {}
        for field in block.split("\0"):
            if not field:
                continue
            k, _, v = field.partition(" ")
            rec[k] = v
        if "worktree" in rec:
            records.append(rec)

    cwd = Path.cwd().resolve()
    protected_list: list[dict[str, Any]] = []
    candidates: list[dict[str, Any]] = []
    has_incomplete_scan = False

    for idx, row in enumerate(records):
        wt_raw = Path(row["worktree"])
        wt_is_reparse = os.path.lexists(wt_raw) and is_reparse_or_link(wt_raw)
        wt_path = wt_raw if wt_is_reparse else wt_raw.resolve()
        branch = row.get("branch", "").removeprefix("refs/heads/")
        head = row.get("HEAD", "")
        reasons: list[str] = []

        if idx == 0 or wt_path == repo:
            reasons.append("primary_checkout")
        if not wt_is_reparse and cwd.is_relative_to(wt_path):
            reasons.append("current_working_directory")
        if "locked" in row:
            reasons.append("locked")
        lower_ident = f"{wt_path.as_posix().lower()} {branch.lower()}"
        for token in _PROTECTED_WORKTREE_TOKENS:
            if token in lower_ident:
                reasons.append(f"protected_worktree:{token}")

        size_bytes, mtime, scan_incomplete = dir_size_no_follow(wt_path) if os.path.lexists(wt_path) else (0, 0.0, False)
        if scan_incomplete:
            has_incomplete_scan = True

        if not reasons:
            if not os.path.lexists(wt_path):
                reasons.append("missing_on_disk_prunable")
            elif wt_is_reparse or is_reparse_or_link(wt_path):
                reasons.append("reparse_point")
            else:
                if scan_incomplete:
                    reasons.append("scan_incomplete")
                age_seconds = now_ts - mtime
                if age_seconds < min_age_seconds:
                    reasons.append("recent_worktree_activity")

                if not head:
                    reasons.append("missing_head")
                else:
                    anc = run_git(repo, ["merge-base", "--is-ancestor", head, "refs/heads/main"], check=False)
                    if anc.returncode != 0:
                        reasons.append("unmerged_commits_outside_main")

                clean_ok, clean_reasons = _check_worktree_status_with_ignored(wt_path)
                if not clean_ok:
                    reasons.extend(clean_reasons)

                git_dir_res = run_git(wt_path, ["rev-parse", "--absolute-git-dir"], check=False)
                if git_dir_res.returncode == 0:
                    admin = Path(git_dir_res.stdout.strip())
                    if any(os.path.lexists(admin / marker) for marker in (
                        "MERGE_HEAD", "CHERRY_PICK_HEAD", "REVERT_HEAD",
                        "rebase-apply", "rebase-merge", "sequencer", "BISECT_START", "index.lock", "locked",
                    )):
                        reasons.append("git_operation_in_progress")
                else:
                    reasons.append("admin_dir_unreadable")

        entry = {
            "path": wt_path.as_posix(),
            "branch": branch,
            "head": head,
            "bytes": size_bytes,
            "mtime": mtime,
            "ageHours": round(max(0.0, now_ts - mtime) / 3600.0, 2) if mtime > 0 else 0.0,
            "scanIncomplete": scan_incomplete,
        }
        if reasons:
            protected_list.append({**entry, "reasons": sorted(set(reasons))})
        else:
            candidates.append(entry)

    return {
        "repo": repo.as_posix(),
        "ok": True,
        "mode": "report_only",
        "minAgeHours": min_age_hours,
        "scanIncomplete": has_incomplete_scan,
        "protected": protected_list,
        "candidates": candidates,
        "eligibleForApply": [],
        "reclaimableBytes": 0,
        "advisoryReclaimableBytes": sum(c["bytes"] for c in candidates),
    }


def _scan_test_dir_evidence(entry_dir: Path) -> tuple[bool, bool, bool]:
    """Return (has_evidence_file, has_disposable_marker, scan_incomplete) without following links."""
    has_evidence = False
    has_marker = False
    incomplete = False
    marker_path = entry_dir / DISPOSABLE_TEMP_MARKER
    if os.path.lexists(marker_path):
        try:
            mst = os.lstat(marker_path)
            if not _is_reparse_stat(mst) and stat.S_ISREG(mst.st_mode):
                has_marker = True
        except OSError:
            incomplete = True

    stack = [entry_dir]
    while stack:
        current = stack.pop()
        try:
            with os.scandir(current) as it:
                for item in it:
                    try:
                        st = item.stat(follow_symlinks=False)
                    except OSError:
                        incomplete = True
                        continue
                    if _is_reparse_stat(st):
                        continue
                    if stat.S_ISDIR(st.st_mode):
                        stack.append(Path(item.path))
                    elif stat.S_ISREG(st.st_mode):
                        lname = item.name.casefold()
                        suffix = Path(lname).suffix
                        if lname in _REPORT_MARKERS or suffix in _EVIDENCE_SUFFIXES:
                            has_evidence = True
        except OSError:
            incomplete = True
    return has_evidence, has_marker, incomplete


def inspect_test_temp_dirs(
    tests_dir: Path,
    *,
    min_age_hours: float = DEFAULT_TEST_AGE_HOURS,
    now: float | None = None,
) -> dict[str, Any]:
    """Audit test directories in report-only mode; protect all evidence & unmarked historical dirs."""
    raw_root = Path(tests_dir)
    display_root = Path(os.path.abspath(raw_root)).as_posix()
    now_ts = time.time() if now is None else float(now)
    min_age_seconds = max(0.0, float(min_age_hours)) * 3600.0

    if not raw_root.is_dir():
        return {
            "directory": display_root,
            "present": False,
            "mode": "report_only",
            "minAgeHours": min_age_hours,
            "scanIncomplete": False,
            "protected": [],
            "candidates": [],
            "eligibleForApply": [],
            "reclaimableBytes": 0,
            "advisoryReclaimableBytes": 0,
        }
    if is_reparse_or_link(raw_root):
        return {
            "directory": display_root,
            "present": True,
            "mode": "report_only",
            "minAgeHours": min_age_hours,
            "scanIncomplete": True,
            "error": "tests directory itself is a reparse point",
            "protected": [],
            "candidates": [],
            "eligibleForApply": [],
            "reclaimableBytes": 0,
            "advisoryReclaimableBytes": 0,
        }

    protected_list: list[dict[str, Any]] = []
    candidates: list[dict[str, Any]] = []
    has_incomplete_scan = False

    for entry in sorted(raw_root.iterdir(), key=lambda p: p.name):
        reparse = is_reparse_or_link(entry)
        if not reparse and not entry.is_dir():
            continue
        reasons: list[str] = []
        if reparse:
            reasons.append("reparse_point")
        if entry.name.casefold() in _PROTECTED_TEST_DIR_NAMES:
            reasons.append("protected_tools_bundle")
        if not reparse and os.path.lexists(entry / "tools") and (entry / "tools").is_dir():
            reasons.append("contains_tools_directory")

        size_bytes, latest_mtime, size_incomplete = dir_size_no_follow(entry)
        age_seconds = now_ts - latest_mtime
        if age_seconds < min_age_seconds:
            reasons.append("recent_activity")

        ev_incomplete = False
        if not reparse:
            has_evidence, has_marker, ev_incomplete = _scan_test_dir_evidence(entry)
            if has_evidence:
                reasons.append("contains_evidence_or_report_artifact")
            if not has_marker:
                reasons.append("not_tool_marked_disposable")

        scan_incomplete = size_incomplete or ev_incomplete
        if scan_incomplete:
            has_incomplete_scan = True
            reasons.append("scan_incomplete")

        st_entry = None
        try:
            st_entry = os.lstat(entry)
        except OSError:
            reasons.append("lstat_failed")

        item = {
            "name": entry.name,
            "path": entry.as_posix(),
            "bytes": size_bytes,
            "latestMtime": latest_mtime,
            "ageHours": round(max(0.0, age_seconds) / 3600.0, 2),
            "scanIncomplete": scan_incomplete,
            **(
                {"stDev": st_entry.st_dev, "stIno": st_entry.st_ino}
                if st_entry is not None
                else {}
            ),
        }
        if reasons:
            protected_list.append({**item, "reasons": sorted(set(reasons))})
        else:
            candidates.append(item)

    return {
        "directory": display_root,
        "present": True,
        "mode": "report_only",
        "minAgeHours": min_age_hours,
        "scanIncomplete": has_incomplete_scan,
        "protected": protected_list,
        "candidates": candidates,
        "eligibleForApply": [],
        "reclaimableBytes": 0,
        "advisoryReclaimableBytes": sum(c["bytes"] for c in candidates),
    }


def _find_existing_usage_anchor(path: Path) -> Path:
    anchor = path
    while not anchor.exists():
        parent = anchor.parent
        if parent == anchor:
            return ROOT
        anchor = parent
    return anchor


def build_hygiene_report(
    *,
    data_dir: Path | None = None,
    repo: Path | None = None,
    tests_dir: Path | None = None,
    min_free_gb: float = DEFAULT_MIN_FREE_GIB,
    keep_ota_versions: int = DEFAULT_KEEP_OTA_VERSIONS,
    ota_grace_seconds: int = DEFAULT_OTA_GRACE_SECONDS,
    test_age_hours: float = DEFAULT_TEST_AGE_HOURS,
    worktree_age_hours: float = DEFAULT_WORKTREE_AGE_HOURS,
    now: float | None = None,
    scheduled_tasks_provider: Callable[[], dict[str, Any]] = default_scheduled_tasks_provider,
    process_provider: Callable[[tuple[int, ...]], dict[str, Any]] = default_process_provider,
) -> dict[str, Any]:
    """Run a 100% read-only hygiene inspection across disk, releases, OTA, worktrees, and temp dirs."""
    resolved_data = (data_dir if data_dir is not None else resolve_default_data_dir())
    data_root = Path(os.path.abspath(resolved_data))
    resolved_repo = (repo if repo is not None else DEFAULT_REPO_DIR)
    resolved_tests = (tests_dir if tests_dir is not None else resolve_default_tests_dir())

    usage_anchor = _find_existing_usage_anchor(data_root)
    usage = shutil.disk_usage(usage_anchor)
    free_gib = round(usage.free / (1024 ** 3), 2)
    total_gib = round(usage.total / (1024 ** 3), 2)
    drive_info = {
        "anchor": usage_anchor.as_posix(),
        "drive": usage_anchor.drive or "/",
        "totalBytes": usage.total,
        "freeBytes": usage.free,
        "totalGiB": total_gib,
        "freeGiB": free_gib,
        "minFreeGiB": min_free_gb,
        "alert": free_gib < min_free_gb,
    }

    gateway_releases = inspect_gateway_releases(
        data_root,
        scheduled_tasks_provider=scheduled_tasks_provider,
        process_provider=process_provider,
    )

    ota_mod = _load_ota_retention()
    app_releases_dir = data_root / "app-releases-v2"
    stable_ota = ota_mod.plan_ota_retention(
        app_releases_dir,
        keep_versions=keep_ota_versions,
        grace_seconds=ota_grace_seconds,
        now=now,
    )
    ota_channels: dict[str, Any] = {"stable": stable_ota}
    dev_dir = app_releases_dir / "dev"
    # Report dev channel whenever dev/ exists, even if dev/current.json is missing (fail closed: safeToPrune=False).
    if dev_dir.is_dir() or is_reparse_or_link(dev_dir):
        ota_channels["dev"] = ota_mod.plan_ota_retention(
            dev_dir,
            keep_versions=keep_ota_versions,
            grace_seconds=ota_grace_seconds,
            now=now,
        )

    worktrees = inspect_worktrees(resolved_repo, min_age_hours=worktree_age_hours, now=now)
    test_temps = inspect_test_temp_dirs(resolved_tests, min_age_hours=test_age_hours, now=now)

    ota_reclaimable = sum(ch["reclaimableBytes"] for ch in ota_channels.values())
    advisory_reclaimable = (
        gateway_releases["advisoryReclaimableBytes"]
        + worktrees["advisoryReclaimableBytes"]
        + test_temps["advisoryReclaimableBytes"]
    )
    scan_incomplete = bool(
        gateway_releases.get("scanIncomplete")
        or worktrees.get("scanIncomplete")
        or test_temps.get("scanIncomplete")
    )

    return {
        "schemaVersion": 2,
        "checkedAt": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
        "mode": "report",
        "drive": drive_info,
        "gatewayReleases": gateway_releases,
        "otaReleases": {
            "channels": ota_channels,
            "reclaimableBytes": ota_reclaimable,
        },
        "worktrees": worktrees,
        "testTempDirs": test_temps,
        "summary": {
            "alert": drive_info["alert"],
            "freeGiB": free_gib,
            "scanIncomplete": scan_incomplete,
            "gatewayProtectionComplete": gateway_releases["protectionComplete"],
            "gatewayCandidates": len(gateway_releases["eligibleForApply"]),
            "gatewayAdvisoryCandidates": len(gateway_releases["advisoryCandidates"]),
            "otaCandidateFiles": sum(len(ch["candidates"]) for ch in ota_channels.values()),
            "worktreeCandidates": len(worktrees["candidates"]),
            "testTempCandidates": len(test_temps["candidates"]),
            "totalReclaimableBytes": ota_reclaimable,
            "totalReclaimableMiB": round(ota_reclaimable / (1024 * 1024), 2),
            "advisoryReclaimableBytes": advisory_reclaimable,
            "advisoryReclaimableMiB": round(advisory_reclaimable / (1024 * 1024), 2),
        },
    }


def apply_hygiene_plan(
    report: dict[str, Any],
    *,
    data_dir: Path | None = None,
    repo: Path | None = None,
    tests_dir: Path | None = None,
    ota_grace_seconds: int = DEFAULT_OTA_GRACE_SECONDS,
    test_age_hours: float = DEFAULT_TEST_AGE_HOURS,
    worktree_age_hours: float = DEFAULT_WORKTREE_AGE_HOURS,
    allow_worktree_delete: bool = False,
    allow_test_temp_delete: bool = False,
    now: float | None = None,
    scheduled_tasks_provider: Callable[[], dict[str, Any]] = default_scheduled_tasks_provider,
    process_provider: Callable[[tuple[int, ...]], dict[str, Any]] = default_process_provider,
) -> dict[str, Any]:
    """Execute safe opt-in deletion.

    - Gateway `releases/`: ALWAYS report-only (never deleted by `--apply`).
    - OTA `app-releases-v2/`: re-planned & pruned atomically under `ota_publish_lock`.
    - Worktrees & disposable test dirs: report-only unless explicit opt-in flags are enabled.
    """
    _ = (data_dir, scheduled_tasks_provider, process_provider)
    resolved_repo = (repo if repo is not None else DEFAULT_REPO_DIR)
    resolved_tests = (tests_dir if tests_dir is not None else resolve_default_tests_dir())

    results: dict[str, Any] = {
        "appliedAt": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
        "status": "ok",
        "hasErrors": False,
        "gatewayReleases": {
            "deleted": [],
            "skipped": ["gateway releases are report-only by default (manual retirement required)"],
            "errors": [],
        },
        "otaReleases": {},
        "worktrees": {"deleted": [], "skipped": [], "errors": []},
        "testTempDirs": {"deleted": [], "skipped": [], "errors": []},
        "reclaimedBytes": 0,
    }

    # 1. OTA releases via shared ota_retention module UNDER ota_publish_lock
    ota_mod = _load_ota_retention()
    for ch_name, ch_plan in report.get("otaReleases", {}).get("channels", {}).items():
        ch_dir = Path(ch_plan["directory"])
        allowed_ids: dict[str, tuple[int, int]] = {}
        for c in ch_plan.get("candidates", []):
            name = c.get("name")
            dev = c.get("stDev")
            ino = c.get("stIno")
            if isinstance(name, str) and dev is not None and ino is not None:
                allowed_ids[name] = (dev, ino)
        try:
            applied = ota_mod.prune_ota_directory(
                ch_dir,
                keep_versions=int(ch_plan.get("keepVersions", DEFAULT_KEEP_OTA_VERSIONS)),
                grace_seconds=ota_grace_seconds,
                now=now,
                allowed_identities=allowed_ids,
                already_locked=False,
            )
        except OSError as exc:
            applied = {
                "applied": False,
                "skipped": True,
                "skipReason": str(exc),
                "deleted": [],
                "reclaimedBytes": 0,
                "errors": [str(exc)],
            }
        results["otaReleases"][ch_name] = applied
        results["reclaimedBytes"] += applied.get("reclaimedBytes", 0)

    # 2. Worktrees: report-only unless explicitly opted in
    wt_plan = report.get("worktrees", {})
    if not allow_worktree_delete:
        results["worktrees"]["skipped"].append("worktrees are report-only by default (pass --allow-worktree-delete to opt in)")
    elif wt_plan.get("candidates"):
        fresh_wt = inspect_worktrees(resolved_repo, min_age_hours=worktree_age_hours, now=now)
        fresh_map = {c["path"]: c for c in fresh_wt.get("candidates", [])}
        for cand in wt_plan["candidates"]:
            wt_p = Path(cand["path"])
            fresh = fresh_map.get(cand["path"])
            if not fresh or fresh["head"] != cand["head"] or fresh["branch"] != cand["branch"]:
                results["worktrees"]["skipped"].append(f"{cand['path']}: changed or protected on re-check")
                continue
            if is_reparse_or_link(wt_p):
                results["worktrees"]["errors"].append(f"refused reparse worktree: {cand['path']}")
                continue
            # Re-verify git removal eligibility BEFORE touching any node_modules junction!
            clean_ok, clean_reasons = _check_worktree_status_with_ignored(wt_p)
            if not clean_ok:
                results["worktrees"]["skipped"].append(f"{cand['path']}: not clean ({', '.join(clean_reasons)})")
                continue
            head_now = run_git(wt_p, ["rev-parse", "HEAD"], check=False)
            if head_now.returncode != 0 or head_now.stdout.strip() != cand["head"]:
                results["worktrees"]["skipped"].append(f"{cand['path']}: HEAD changed before removal")
                continue
            try:
                # Only unlink verified dependency junctions after all git eligibility checks passed.
                for rel_link in sorted(_WORKTREE_ALLOWED_DEP_LINKS):
                    link_path = wt_p / rel_link
                    if os.path.lexists(link_path) and is_reparse_or_link(link_path):
                        os.rmdir(link_path)
                run_git(resolved_repo.resolve(), ["worktree", "remove", str(wt_p)])
                results["worktrees"]["deleted"].append({"path": cand["path"], "bytes": fresh["bytes"]})
                results["reclaimedBytes"] += fresh["bytes"]
            except (OSError, RuntimeError) as exc:
                results["worktrees"]["errors"].append(f"{cand['path']}: {exc}")

    # 3. Tool-marked disposable test temp dirs: report-only unless explicitly opted in
    temp_plan = report.get("testTempDirs", {})
    if not allow_test_temp_delete:
        results["testTempDirs"]["skipped"].append("test temp dirs are report-only by default (pass --allow-test-temp-delete to opt in)")
    elif temp_plan.get("candidates"):
        fresh_temp = inspect_test_temp_dirs(resolved_tests, min_age_hours=test_age_hours, now=now)
        fresh_by_name = {c["name"]: c for c in fresh_temp.get("candidates", [])}
        for cand in temp_plan["candidates"]:
            name = cand.get("name")
            fresh = fresh_by_name.get(name) if isinstance(name, str) else None
            if not fresh:
                results["testTempDirs"]["skipped"].append(f"{name}: no longer eligible on re-check")
                continue
            expected_id = None
            if cand.get("stDev") is not None and cand.get("stIno") is not None:
                expected_id = (cand["stDev"], cand["stIno"])
                if (fresh.get("stDev"), fresh.get("stIno")) != expected_id:
                    results["testTempDirs"]["errors"].append(f"refused test temp dir whose identity changed: {name}")
                    continue
            try:
                target, st_target = _verify_no_reparse_child(resolved_tests, name)
                if not stat.S_ISDIR(st_target.st_mode):
                    raise ValueError(f"not a directory: {target}")
                safe_rmtree_no_follow(target, expected_root_id=expected_id)
                size_bytes = fresh["bytes"]
                results["testTempDirs"]["deleted"].append({"name": name, "bytes": size_bytes})
                results["reclaimedBytes"] += size_bytes
            except (OSError, ValueError) as exc:
                results["testTempDirs"]["errors"].append(f"{name}: {exc}")

    all_errors: list[str] = [
        *results["gatewayReleases"]["errors"],
        *results["worktrees"]["errors"],
        *results["testTempDirs"]["errors"],
    ]
    for ch_res in results["otaReleases"].values():
        all_errors.extend(ch_res.get("errors", []))
    if all_errors:
        results["hasErrors"] = True
        results["status"] = "partial_failure"
    return results


def write_report_atomic(output_path: Path, report: dict[str, Any]) -> None:
    output_path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(
        mode="w",
        encoding="utf-8",
        dir=output_path.parent,
        prefix=".disk-hygiene-report.",
        suffix=".tmp",
        delete=False,
    ) as handle:
        tmp = Path(handle.name)
        handle.write(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    try:
        tmp.replace(output_path)
    finally:
        tmp.unlink(missing_ok=True)


def format_summary(report: dict[str, Any]) -> str:
    s = report["summary"]
    d = report["drive"]
    status = "ALERT" if d["alert"] else "OK"
    gw_mode = report["gatewayReleases"]["mode"]
    lines = [
        f"disk-hygiene {status}: drive {d['drive']} free={d['freeGiB']:.2f} GiB (min={d['minFreeGiB']:.1f} GiB), "
        f"reclaimable={s['totalReclaimableMiB']:.2f} MiB (advisory={s['advisoryReclaimableMiB']:.2f} MiB)",
        f"  gateway releases: mode={gw_mode}, protectionComplete={s['gatewayProtectionComplete']}, "
        f"protected={len(report['gatewayReleases']['protected'])}, eligible={s['gatewayCandidates']}, "
        f"advisory={s['gatewayAdvisoryCandidates']}",
        f"  ota releases: candidates={s['otaCandidateFiles']} file(s), "
        f"reclaimable={round(report['otaReleases']['reclaimableBytes'] / (1024 * 1024), 2)} MiB",
        f"  worktrees: mode={report['worktrees']['mode']}, protected={len(report['worktrees']['protected'])}, "
        f"advisory={s['worktreeCandidates']}",
        f"  test temp dirs: mode={report['testTempDirs']['mode']}, protected={len(report['testTempDirs']['protected'])}, "
        f"advisory={s['testTempCandidates']}",
    ]
    if s.get("scanIncomplete"):
        lines.append("  warning: one or more directory scans were incomplete (size estimate may be lower-bound)")
    if report.get("reportFile"):
        lines.append(f"  report written: {report['reportFile']}")
    if report.get("applyResult"):
        ar = report["applyResult"]
        lines.append(
            f"  apply status={ar['status']}, reclaimed={round(ar['reclaimedBytes'] / (1024 * 1024), 2)} MiB"
        )
    return "\n".join(lines)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", action="store_true", help="Run read-only disk hygiene audit (default)")
    parser.add_argument("--apply", action="store_true", help="Delete verified OTA candidates (requires --yes)")
    parser.add_argument("--yes", action="store_true", help="Confirm opt-in deletion when combined with --apply")
    parser.add_argument("--allow-worktree-delete", action="store_true", help="Opt-in: also remove verified stale worktrees during --apply --yes")
    parser.add_argument("--allow-test-temp-delete", action="store_true", help="Opt-in: also remove verified tool-marked disposable temp dirs during --apply --yes")
    parser.add_argument("--task-status", action="store_true", help="Read-only: inspect AgentPocketDiskHygieneDaily scheduled task status")
    parser.add_argument("--task-name", default=DEFAULT_HYGIENE_TASK_NAME, help="Scheduled task name for --task-status")
    parser.add_argument("--json", action="store_true", help="Print JSON report to stdout")
    parser.add_argument("--output", type=Path, default=None, help="Output path for JSON report (default: <data-dir>/disk-hygiene-report.json)")
    parser.add_argument("--no-write", action="store_true", help="Skip writing the JSON report file")
    parser.add_argument("--data-dir", type=Path, default=None, help="AgentPocket data root")
    parser.add_argument("--repo", type=Path, default=DEFAULT_REPO_DIR, help="Primary git repository root")
    parser.add_argument("--tests-dir", type=Path, default=None, help="AgentPocket test temp root")
    parser.add_argument("--min-free-gb", type=float, default=DEFAULT_MIN_FREE_GIB, help="Free space alert threshold in GiB")
    parser.add_argument("--keep-ota-versions", type=int, default=DEFAULT_KEEP_OTA_VERSIONS, help="Latest OTA versions to keep")
    parser.add_argument("--ota-grace-seconds", type=int, default=DEFAULT_OTA_GRACE_SECONDS, help="OTA mtime grace window in seconds")
    parser.add_argument("--test-age-hours", type=float, default=DEFAULT_TEST_AGE_HOURS, help="Minimum age in hours for disposable temp dirs")
    parser.add_argument("--worktree-age-hours", type=float, default=DEFAULT_WORKTREE_AGE_HOURS, help="Minimum age in hours for stale linked worktrees")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    if args.task_status:
        info = query_hygiene_task_status(args.task_name)
        if args.json:
            print(json.dumps(info, ensure_ascii=False, indent=2))
        else:
            state = f"installed ({info.get('status', 'unknown')}, reportOnly={info.get('reportOnly')})" if info.get("installed") else "not installed"
            print(f"task {info['taskName']}: {state}")
            if info.get("taskToRun"):
                print(f"  action: {info['taskToRun']}")
        return 0

    if args.apply and not args.yes:
        print("disk-hygiene error: --apply requires explicit --yes confirmation", file=sys.stderr)
        return 1
    if args.apply and args.report:
        print("disk-hygiene error: --report and --apply are mutually exclusive", file=sys.stderr)
        return 1

    data_dir = args.data_dir if args.data_dir is not None else resolve_default_data_dir()
    tests_dir = args.tests_dir if args.tests_dir is not None else resolve_default_tests_dir()
    output_path = args.output if args.output is not None else (data_dir / "disk-hygiene-report.json")

    try:
        report = build_hygiene_report(
            data_dir=data_dir,
            repo=args.repo,
            tests_dir=tests_dir,
            min_free_gb=args.min_free_gb,
            keep_ota_versions=args.keep_ota_versions,
            ota_grace_seconds=args.ota_grace_seconds,
            test_age_hours=args.test_age_hours,
            worktree_age_hours=args.worktree_age_hours,
        )
        if args.apply and args.yes:
            report["mode"] = "apply"
            report["applyResult"] = apply_hygiene_plan(
                report,
                data_dir=data_dir,
                repo=args.repo,
                tests_dir=tests_dir,
                ota_grace_seconds=args.ota_grace_seconds,
                test_age_hours=args.test_age_hours,
                worktree_age_hours=args.worktree_age_hours,
                allow_worktree_delete=args.allow_worktree_delete,
                allow_test_temp_delete=args.allow_test_temp_delete,
            )
        if not args.no_write and output_path is not None:
            out_path = Path(os.path.abspath(output_path))
            write_report_atomic(out_path, report)
            report["reportFile"] = out_path.as_posix()
    except (OSError, ValueError, RuntimeError) as exc:
        print(f"disk-hygiene error: {exc}", file=sys.stderr)
        return 1

    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=2))
    else:
        print(format_summary(report))

    if report.get("applyResult", {}).get("hasErrors"):
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
