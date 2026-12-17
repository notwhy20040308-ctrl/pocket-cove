"""Read or probe a Markdown document through a verified, write-denying Windows file handle."""
import ctypes as c
from ctypes import wintypes as w
from contextlib import ExitStack
import hashlib
import json
import msvcrt
import ntpath
import os
from pathlib import PureWindowsPath
import re
import sys
import threading

ALLOWED_EXTENSIONS = {".md", ".markdown", ".html", ".htm"}
HTML_ASSET_EXTENSIONS = {".css", ".js", ".mjs", ".svg"}
MAX_READ_LIMIT = 512 * 1024 + 8192
MAX_HTML_READ_LIMIT = 16 * 1024 * 1024 + 8192
DEFAULT_IDLE_SEC = 25.0
FORBIDDEN_NAMES = {
    ".git",
    ".ssh",
    ".aws",
    ".system_generated",
    "keys",
    "secrets",
    "secret",
    "credentials",
    "credential",
    "node_modules",
}

ERROR_FILE_NOT_FOUND = 2
ERROR_PATH_NOT_FOUND = 3
FSCTL_READ_FILE_USN_DATA = 0x000900EB

kernel = c.WinDLL("kernel32", use_last_error=True)


def winfunc(name, result, *args):
    fn = getattr(kernel, name)
    fn.argtypes, fn.restype = args, result
    return fn


open_handle = winfunc(
    "CreateFileW",
    w.HANDLE,
    w.LPCWSTR,
    w.DWORD,
    w.DWORD,
    c.c_void_p,
    w.DWORD,
    w.DWORD,
    w.HANDLE,
)
close_handle = winfunc("CloseHandle", w.BOOL, w.HANDLE)
final_path = winfunc("GetFinalPathNameByHandleW", w.DWORD, w.HANDLE, w.LPWSTR, w.DWORD, w.DWORD)
drive_type = winfunc("GetDriveTypeW", w.UINT, w.LPCWSTR)
file_type = winfunc("GetFileType", w.DWORD, w.HANDLE)
device_io_control = winfunc(
    "DeviceIoControl",
    w.BOOL,
    w.HANDLE,
    w.DWORD,
    c.c_void_p,
    w.DWORD,
    c.c_void_p,
    w.DWORD,
    c.POINTER(w.DWORD),
    c.c_void_p,
)


class HandleInfo(c.Structure):
    _fields_ = [
        ("attributes", w.DWORD),
        ("created", w.FILETIME),
        ("access", w.FILETIME),
        ("modified", w.FILETIME),
        ("volume", w.DWORD),
        ("size_high", w.DWORD),
        ("size_low", w.DWORD),
        ("links", w.DWORD),
        ("id_high", w.DWORD),
        ("id_low", w.DWORD),
    ]


get_info = winfunc("GetFileInformationByHandle", w.BOOL, w.HANDLE, c.POINTER(HandleInfo))


class FileId(c.Structure):
    _fields_ = [("volume", c.c_ulonglong), ("id", c.c_ubyte * 16)]


file_info_ex = winfunc("GetFileInformationByHandleEx", w.BOOL, w.HANDLE, c.c_int, c.c_void_p, w.DWORD)


class AccessRejected(Exception):
    def __init__(self, code, reason):
        super().__init__(reason)
        self.code = code
        self.reason = reason


def is_forbidden_part(part):
    lower = part.lower()
    if lower in FORBIDDEN_NAMES:
        return True
    if lower == ".env" or lower.startswith(".env."):
        return True
    return False


RESERVED_DEVICE_RE = re.compile(
    r"CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|COM[0-9\xb2\xb3\xb9]|LPT[0-9\xb2\xb3\xb9]",
    re.I,
)


def is_reserved_name(part):
    fn = getattr(ntpath, "isreserved", None)
    if fn is not None:
        return fn(part)
    return bool(RESERVED_DEVICE_RE.fullmatch(part.partition(".")[0].rstrip(" ")))


def local_path(value):
    if not isinstance(value, str) or len(value) > 2048 or not re.match(r"^[A-Za-z]:[/\\]", value):
        raise AccessRejected("FORBIDDEN", "invalid_path")
    parts = re.split(r"[/\\]", value[3:])
    if not parts or not any(parts):
        raise AccessRejected("FORBIDDEN", "drive_root")
    for part in parts:
        if (
            not part
            or part in (".", "..")
            or re.search(r'[\x00-\x1f\x7f"<>|?*:%]', part)
            or part.endswith((".", " "))
            or is_forbidden_part(part)
            or is_reserved_name(part)
        ):
            raise AccessRejected("FORBIDDEN", "forbidden_segment")
    return PureWindowsPath(value)


def path_is_inside(file_path, root_path):
    if root_path == file_path or len(root_path.parts) < 2:
        return False
    try:
        file_path.relative_to(root_path)
        return True
    except ValueError:
        return False


def checked_handle(path, directory):
    # Pin each ancestor against rename until the leaf is opened.
    # FILE_FLAG_OPEN_REPARSE_POINT (0x00200000) inspects the component itself.
    # Leaf denies concurrent writers via FILE_SHARE_READ (1).
    flags = 0x00200000 | (0x02000000 if directory else 0)
    access = 0x80 if directory else 0x80000000
    share = 3 if directory else 1
    c.set_last_error(0)
    h = open_handle(str(path), access, share, None, 3, flags, None)
    if h == c.c_void_p(-1).value:
        err = c.get_last_error()
        if err in (ERROR_FILE_NOT_FOUND, ERROR_PATH_NOT_FOUND):
            raise AccessRejected("NOT_FOUND", "missing")
        raise AccessRejected("FORBIDDEN", f"open_failed_{err}")
    try:
        info = HandleInfo()
        name = c.create_unicode_buffer(32768)
        size = final_path(h, name, len(name), 0)
        if not get_info(h, c.byref(info)) or not (0 < size < len(name)):
            raise AccessRejected("FORBIDDEN", "stat_failed")
        if info.attributes & 0x400:
            raise AccessRejected("FORBIDDEN", "reparse_point")
        if bool(info.attributes & 0x10) != directory:
            raise AccessRejected("FORBIDDEN", "type_mismatch")
        if file_type(h) != 1:
            raise AccessRejected("FORBIDDEN", "non_disk_file")
        if name.value.lower() != ("\\\\?\\" + str(path)).lower():
            raise AccessRejected("FORBIDDEN", "final_path_mismatch")
        return h, info
    except BaseException:
        close_handle(h)
        raise


def filetime_to_ms(ft):
    ticks = (ft.dwHighDateTime << 32) | ft.dwLowDateTime
    # Windows FILETIME epoch (1601-01-01) to Unix epoch (1970-01-01) in 100ns ticks.
    epoch_diff = 116444736000000000
    if ticks < epoch_diff:
        return 0
    return (ticks - epoch_diff) // 10000


def read_usn(handle):
    """Read NTFS USN from an already-verified file handle for strong change proof."""
    buf = c.create_string_buffer(1024)
    returned = w.DWORD(0)
    if not device_io_control(
        handle, FSCTL_READ_FILE_USN_DATA, None, 0, buf, len(buf), c.byref(returned), None
    ):
        return None
    size = returned.value
    if size < 32:
        return None
    major = int.from_bytes(buf.raw[4:6], "little")
    if major == 2:
        usn = int.from_bytes(buf.raw[24:32], "little", signed=True)
    elif major == 3 and size >= 48:
        usn = int.from_bytes(buf.raw[40:48], "little", signed=True)
    else:
        return None
    return usn if usn > 0 else None


def read_verified_document(request):
    op = request.get("op", "read")
    if op not in ("read", "probe"):
        raise AccessRejected("FORBIDDEN", "invalid_op")

    file_path = local_path(request.get("file"))
    allowed_exts = ALLOWED_EXTENSIONS | HTML_ASSET_EXTENSIONS if request.get("allowHtmlAsset") is True else ALLOWED_EXTENSIONS
    if file_path.suffix.lower() not in allowed_exts:
        raise AccessRejected("FORBIDDEN", "unsupported_extension")
    raw_roots = request.get("roots")
    if not isinstance(raw_roots, list) or not raw_roots:
        raise AccessRejected("FORBIDDEN", "no_roots")
    roots = [local_path(value) for value in raw_roots]
    root = next((r for r in roots if path_is_inside(file_path, r)), None)
    if root is None or drive_type(file_path.anchor) != 3:
        raise AccessRejected("FORBIDDEN", "outside_roots")

    rel = file_path.relative_to(root)
    if request.get("topLevelOnly") is True and len(rel.parts) != 1:
        raise AccessRejected("FORBIDDEN", "outside_roots")

    ext = file_path.suffix.lower()
    read_limit = MAX_HTML_READ_LIMIT if ext in {".html", ".htm"} else MAX_READ_LIMIT
    max_read = int(request.get("maxBytes", 131072 + 8192))
    if max_read < 1 or max_read > read_limit:
        max_read = 131072 + 8192

    canonical = root / rel
    with ExitStack() as stack:
        for parent in reversed(canonical.parents):
            if parent == PureWindowsPath(canonical.anchor):
                continue
            handle, _ = checked_handle(parent, True)
            stack.callback(close_handle, handle)

        handle, info = checked_handle(canonical, False)
        handle_owned = [True]

        def _close_leaf():
            if handle_owned[0]:
                close_handle(handle)

        stack.callback(_close_leaf)

        if info.links != 1:
            raise AccessRejected("FORBIDDEN", "hardlink")

        file_size = (info.size_high << 32) | info.size_low
        file_id = FileId()
        if not file_info_ex(handle, 18, c.byref(file_id), c.sizeof(file_id)) or not any(file_id.id):
            raise AccessRejected("FORBIDDEN", "file_id_failed")

        mtime_ticks = (info.modified.dwHighDateTime << 32) | info.modified.dwLowDateTime
        mtime_ms = filetime_to_ms(info.modified)
        usn = read_usn(handle)
        handle_identity = (
            f"{file_id.volume}-{bytes(file_id.id).hex()}-{file_size}-{mtime_ticks}-u{usn}"
            if usn is not None
            else None
        )

        if op == "probe":
            return {
                "ok": True,
                "handleIdentity": handle_identity,
                "mtimeMs": mtime_ms,
                "fileSize": file_size,
                "readBytes": 0,
            }, b""

        if_handle = request.get("ifHandleIdentity")
        if (
            isinstance(if_handle, str)
            and if_handle
            and handle_identity is not None
            and if_handle == handle_identity
        ):
            return {
                "ok": True,
                "notModified": True,
                "handleIdentity": handle_identity,
                "mtimeMs": mtime_ms,
                "fileSize": file_size,
                "readBytes": 0,
            }, b""

        fd = msvcrt.open_osfhandle(handle, os.O_RDONLY | os.O_BINARY)
        handle_owned[0] = False
        stream = stack.enter_context(os.fdopen(fd, "rb"))

        raw = stream.read(max_read + 1)
        has_more = len(raw) > max_read
        data = raw[:max_read]
        digest = hashlib.sha256(data).hexdigest()
        identity = f"{file_id.volume}-{bytes(file_id.id).hex()}-{file_size}-{mtime_ticks}-{digest}"
        return {
            "ok": True,
            "notModified": False,
            "handleIdentity": handle_identity,
            "identity": identity,
            "mtimeMs": mtime_ms,
            "fileSize": file_size,
            "readBytes": len(data),
            "hasMore": has_more,
        }, data


def write_response(stdout, header, data=b""):
    stdout.write(json.dumps(header).encode("ascii") + b"\n" + data)
    stdout.flush()


def worker_loop(idle_sec):
    stdin = sys.stdin.buffer
    stdout = sys.stdout.buffer
    while True:
        timer = threading.Timer(idle_sec, os._exit, args=(0,))
        timer.daemon = True
        timer.start()
        try:
            raw_line = stdin.readline(65536)
        finally:
            timer.cancel()
        if not raw_line:
            return
        if not raw_line.endswith(b"\n"):
            return
        try:
            request = json.loads(raw_line)
            if not isinstance(request, dict):
                raise AccessRejected("FORBIDDEN", "invalid_request")
            header, data = read_verified_document(request)
            write_response(stdout, header, data)
        except AccessRejected as err:
            write_response(stdout, {"ok": False, "code": err.code, "reason": err.reason, "readBytes": 0})
        except BrokenPipeError:
            return
        except Exception:
            write_response(stdout, {"ok": False, "code": "FORBIDDEN", "reason": "unexpected", "readBytes": 0})


def main():
    args = sys.argv[1:]
    if "--worker" in args:
        idle_sec = DEFAULT_IDLE_SEC
        if "--idle-sec" in args:
            idx = args.index("--idle-sec")
            if idx + 1 < len(args):
                try:
                    parsed = float(args[idx + 1])
                    if 1.0 <= parsed <= 300.0:
                        idle_sec = parsed
                except ValueError:
                    pass
        worker_loop(idle_sec)
        return

    raw_line = sys.stdin.buffer.readline(65536)
    if not raw_line:
        raise AccessRejected("FORBIDDEN", "empty_request")
    request = json.loads(raw_line)
    if not isinstance(request, dict):
        raise AccessRejected("FORBIDDEN", "invalid_request")
    header, data = read_verified_document(request)
    write_response(sys.stdout.buffer, header, data)


if __name__ == "__main__":
    try:
        main()
    except AccessRejected as err:
        write_response(sys.stdout.buffer, {"ok": False, "code": err.code, "reason": err.reason, "readBytes": 0})
        sys.exit(0)
    except BrokenPipeError:
        sys.exit(0)
    except Exception:
        write_response(sys.stdout.buffer, {"ok": False, "code": "FORBIDDEN", "reason": "unexpected", "readBytes": 0})
        sys.exit(0)
