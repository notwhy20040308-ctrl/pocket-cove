"""Read and decode an image through a verified, write-denying Windows file handle."""
import ctypes as c
from ctypes import wintypes as w
from contextlib import ExitStack, contextmanager
import hashlib
import io
import json
import msvcrt
import ntpath
import os
from pathlib import PureWindowsPath
import re
import sys
from PIL import Image, ImageOps

MAX_INPUT = 32 << 20
MAX_PIXELS = 16_000_000
FORMATS = {".png": "PNG", ".jpg": "JPEG", ".jpeg": "JPEG", ".webp": "WEBP"}
kernel = c.WinDLL("kernel32", use_last_error=True)


def winfunc(name, result, *args):
    fn = getattr(kernel, name)
    fn.argtypes, fn.restype = args, result
    return fn


open_handle = winfunc("CreateFileW", w.HANDLE, w.LPCWSTR, w.DWORD, w.DWORD,
                      c.c_void_p, w.DWORD, w.DWORD, w.HANDLE)
close_handle = winfunc("CloseHandle", w.BOOL, w.HANDLE)
final_path = winfunc("GetFinalPathNameByHandleW", w.DWORD, w.HANDLE, w.LPWSTR, w.DWORD, w.DWORD)
drive_type = winfunc("GetDriveTypeW", w.UINT, w.LPCWSTR)
file_type = winfunc("GetFileType", w.DWORD, w.HANDLE)


class HandleInfo(c.Structure):
    _fields_ = [("attributes", w.DWORD), ("created", w.FILETIME), ("access", w.FILETIME),
                ("modified", w.FILETIME), ("volume", w.DWORD), ("size_high", w.DWORD),
                ("size_low", w.DWORD), ("links", w.DWORD), ("id_high", w.DWORD), ("id_low", w.DWORD)]


get_info = winfunc("GetFileInformationByHandle", w.BOOL, w.HANDLE, c.POINTER(HandleInfo))


class FileId(c.Structure):
    _fields_ = [("volume", c.c_ulonglong), ("id", c.c_ubyte * 16)]


file_info_ex = winfunc("GetFileInformationByHandleEx", w.BOOL, w.HANDLE, c.c_int, c.c_void_p, w.DWORD)
sensitive = re.compile(r"^(?:\.git.*|\.ssh|\.aws|\.codex|\.system_generated|windows|programdata|"
                       r"gateway-runtime|credentials?|secrets?|tokens?|certificates?|private|transcripts?|"
                       r"logs?|backups?|config|configs|database|databases)(?:[._-].*)?$", re.I)


RESERVED_DEVICE_RE = re.compile(
    r"^(?:CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|COM[0-9\xb2\xb3\xb9]|LPT[0-9\xb2\xb3\xb9])(?:\.|$)",
    re.I,
)


def is_reserved_name(part):
    fn = getattr(ntpath, "isreserved", None)
    if fn is not None:
        return fn(part)
    return bool(RESERVED_DEVICE_RE.match(part.rstrip(" .")))


def local_path(value):
    if not isinstance(value, str) or len(value) > 2048 or not re.match(r"^[A-Za-z]:[/\\]", value):
        raise ValueError()
    parts = re.split(r"[/\\]", value[3:])
    for part in parts:
        if (not part or re.search(r'[\x00-\x1f\x7f"<>|?*:%]', part) or part.endswith((".", " "))
                or sensitive.fullmatch(part) or is_reserved_name(part)):
            raise ValueError()
    return PureWindowsPath(value)


def allowed(file, root, session):
    if root == file or root not in file.parents or len(root.parts) < 3:
        return False
    parts = [p.lower() for p in file.parts]
    if "brain" in parts:
        i = parts.index("brain")
        return len(root.parts) >= i + 2 and session == "antigravity:" + parts[i + 1]
    if "appdata" in parts:
        return False
    names = [p.lower() for p in root.parts[1:]]
    return ("artifacts" in names or "outputs" in names or
            names[-2:] == ["var", "previews"])


def checked_handle(path, directory):
    # Pin each ancestor against rename until the leaf is opened. OPEN_REPARSE_POINT
    # inspects the component itself. The leaf additionally denies concurrent writers.
    h = open_handle(str(path), 0x80 if directory else 0x80000000, 3 if directory else 1,
                    None, 3, 0x00200000 | (0x02000000 if directory else 0), None)
    if h == c.c_void_p(-1).value:
        raise ValueError()
    try:
        info = HandleInfo()
        name = c.create_unicode_buffer(32768)
        size = final_path(h, name, len(name), 0)
        if not (get_info(h, c.byref(info)) and 0 < size < len(name)
                and name.value.lower() == ("\\\\?\\" + str(path)).lower()
                and not info.attributes & 0x400 and bool(info.attributes & 0x10) == directory
                and file_type(h) == 1):
            raise ValueError()
        return h, info
    except BaseException:
        close_handle(h)
        raise


@contextmanager
def verified(request):
    file = local_path(request["file"])
    roots = [local_path(value) for value in request["roots"]]
    root = next((p for p in roots if allowed(file, p, request["session"])), None)
    if file.suffix.lower() not in FORMATS or root is None or drive_type(file.anchor) != 3:
        raise ValueError()
    file = root / file.relative_to(root)
    with ExitStack() as stack:
        for parent in reversed(file.parents):
            if parent == PureWindowsPath(file.anchor):
                continue
            handle, _ = checked_handle(parent, True)
            stack.callback(close_handle, handle)
        handle, info = checked_handle(file, False)
        try:
            fd = msvcrt.open_osfhandle(handle, os.O_RDONLY | os.O_BINARY)
        except BaseException:
            close_handle(handle)
            raise
        stream = stack.enter_context(os.fdopen(fd, "rb"))
        size = info.size_high << 32 | info.size_low
        if info.links != 1 or not 0 < size <= MAX_INPUT:
            raise ValueError()
        file_id = FileId()
        if not file_info_ex(handle, 18, c.byref(file_id), c.sizeof(file_id)) or not any(file_id.id):
            raise ValueError()
        mtime = info.modified.dwHighDateTime << 32 | info.modified.dwLowDateTime
        basic = (c.c_int64 * 5)()
        if not file_info_ex(handle, 0, c.byref(basic), c.sizeof(basic)):
            raise ValueError()
        metadata = f"{file_id.volume}-{bytes(file_id.id).hex()}-{size}-{mtime}-{basic[3]}-"
        hint = request.get("hint", "")
        # A projection may reuse a previously validated digest. A download,
        # including a cached 304, always hashes the verified handle again.
        cached = request["variant"] == "probe" and "identity" not in request and hint.startswith(metadata)
        identity = hint if cached else metadata + hashlib.file_digest(stream, "sha256").hexdigest()
        if request.get("identity", identity) != identity:
            raise ValueError()
        stream.seek(0)
        yield stream, FORMATS[file.suffix.lower()], identity, cached


def limit_process_memory():
    # Keep the commit limit in force across the decoder and the native WebP encoder.
    # The job handle lives for this short-lived worker's entire lifetime.
    class BasicLimits(c.Structure):
        _fields_ = [("process_time", c.c_int64), ("job_time", c.c_int64), ("flags", w.DWORD),
                    ("min_working_set", c.c_size_t), ("max_working_set", c.c_size_t),
                    ("active", w.DWORD), ("affinity", c.c_size_t), ("priority", w.DWORD),
                    ("scheduling", w.DWORD)]

    class Limits(c.Structure):
        _fields_ = [("basic", BasicLimits), ("io", c.c_uint64 * 6), ("process_limit", c.c_size_t),
                    ("job_limit", c.c_size_t), ("process_peak", c.c_size_t), ("job_peak", c.c_size_t)]

    job = winfunc("CreateJobObjectW", w.HANDLE, c.c_void_p, w.LPCWSTR)(None, None)
    set_limit = winfunc("SetInformationJobObject", w.BOOL, w.HANDLE, c.c_int, c.c_void_p, w.DWORD)
    assign = winfunc("AssignProcessToJobObject", w.BOOL, w.HANDLE, w.HANDLE)
    query = winfunc("QueryInformationJobObject", w.BOOL, w.HANDLE, c.c_int, c.c_void_p, w.DWORD, c.c_void_p)
    limits = Limits()
    limits.basic.flags = 0x100  # JOB_OBJECT_LIMIT_PROCESS_MEMORY
    limits.process_limit = 320 << 20
    if not job or not set_limit(job, 9, c.byref(limits), c.sizeof(limits)) or not assign(job, w.HANDLE(-1)):
        raise ValueError()
    def peak():
        if not query(job, 9, c.byref(limits), c.sizeof(limits), None):
            raise ValueError()
        return limits.process_peak
    return peak


def encode(image, variant):
    edge, budget = (640, 35 << 10) if variant == "thumb" else (2560, 4 << 20)
    image.thumbnail((edge, edge), Image.Resampling.LANCZOS)
    image = ImageOps.exif_transpose(image).convert("RGBA" if image.has_transparency_data else "RGB")
    image.info.clear()
    for _ in range(5):
        for quality in (78, 58, 38):
            out = io.BytesIO()
            image.save(out, "WEBP", quality=quality, method=3)
            if out.tell() <= budget:
                return out.getvalue()
        image.thumbnail(tuple(max(1, n * 3 // 4) for n in image.size))
    raise ValueError()


@contextmanager
def native_result(request):
    fmt = {"png": "PNG", "jpeg": "JPEG", "webp": "WEBP"}[request["mime"]]
    raw = sys.stdin.buffer.read(MAX_INPUT + 1)
    if not 0 < len(raw) <= MAX_INPUT:
        raise ValueError()
    identity = "result-" + hashlib.sha256(raw).hexdigest()
    if request.get("identity", identity) != identity:
        raise ValueError()
    with io.BytesIO(raw) as stream:
        yield stream, fmt, identity, False


def main():
    peak = limit_process_memory()
    request = json.loads(sys.stdin.buffer.readline(65536))
    source = native_result if "mime" in request else verified
    with source(request) as (stream, fmt, identity, cached):
        with Image.open(stream, formats=[fmt]) as image:
            if image.format != fmt or image.width * image.height > MAX_PIXELS:
                raise ValueError()
            variant = request["variant"]
            if variant == "probe":
                if not cached:
                    image.verify()
                data = b""
            elif variant in ("thumb", "full"):
                data = encode(image, variant)
            else:
                raise ValueError()
            header = json.dumps({"identity": identity, "size": len(data), "peakBytes": peak()})
            sys.stdout.buffer.write(header.encode("ascii") + b"\n" + data)


if __name__ == "__main__":
    try:
        main()
    except Exception:
        sys.exit(1)
