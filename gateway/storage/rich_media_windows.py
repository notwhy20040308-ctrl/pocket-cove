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
import shutil
import subprocess
import sys
from PIL import Image, ImageOps

MAX_INPUT = 32 << 20
MAX_VIDEO_INPUT = 512 << 20
MAX_VIDEO_DURATION_MS = 300_000
CLIP_DIRECT_MAX_BYTES = 4 << 20
CLIP_PREVIEW_MAX_BYTES = 24 << 20
CLIP_PREVIEW_PROFILE = "m720-v1"
TRANSCODE_PROCESS_MEMORY = 1536 << 20
MAX_PIXELS = 16_000_000
FORMATS = {".png": "PNG", ".jpg": "JPEG", ".jpeg": "JPEG", ".webp": "WEBP", ".gif": "GIF", ".bmp": "BMP", ".mp4": "MP4", ".mp3": "MP3"}
TRANSCODE_VIDEO_CODECS = {"h264", "hevc", "vp9", "av1", "mpeg4"}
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
sensitive = re.compile(r"^(?:\.env|\.git.*|\.ssh|\.aws|\.codex|\.system_generated|windows|programdata|"
                       r"gateway-runtime|credentials?|secrets?|tokens?|certificates?|private|transcripts?|"
                       r"logs?|backups?|config|configs|database|databases)(?:[._-].*)?$", re.I)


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
        raise ValueError()
    parts = re.split(r"[/\\]", value[3:])
    for part in parts:
        if (not part or re.search(r'[\x00-\x1f\x7f"<>|?*:%]', part) or part.endswith((".", " "))
                or sensitive.fullmatch(part) or is_reserved_name(part)):
            raise ValueError()
    return PureWindowsPath(value)


EXTRA_TOP_LEVEL_ROOTS = frozenset(
    part.strip().lower()
    for part in re.split(r"[,;]+", os.environ.get("AGENT_POCKET_MEDIA_EXTRA_ROOTS", ""))
    if part.strip()
)


def allowed(file, root, session, document_media=False):
    if root == file or root not in file.parents:
        return False
    parts = [p.lower() for p in file.parts]
    if "brain" in parts:
        i = parts.index("brain")
        return len(root.parts) >= i + 2 and session == "antigravity:" + parts[i + 1]
    if "appdata" in parts:
        return False
    names = [p.lower() for p in root.parts[1:]]
    if names and names[0] in EXTRA_TOP_LEVEL_ROOTS:
        return True
    if len(root.parts) < 3:
        return False
    if names == ["ai", "outputs"]:
        return False
    if document_media:
        if len(names) == 2 and names[0] == "users":
            return False
        return True
    return ("artifacts" in names or "outputs" in names or names[-1] in {".evidence", "docs", "assets", "exports", "review_bundle"} or
            names[-2:] == ["var", "previews"] or names[:2] == ["ai", "tests"] or
            len(names) >= 4 and names[:2] == ["ai", "data"] and names[3] == "designs")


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
    document_media = bool(request.get("document_media"))
    root = next((p for p in roots if allowed(file, p, request["session"], document_media=document_media)), None)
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
        fmt = FORMATS[file.suffix.lower()]
        max_size = MAX_VIDEO_INPUT if fmt == "MP4" else MAX_INPUT
        if info.links != 1 or not 0 < size <= max_size:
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


def limit_process_memory(process_limit=320 << 20):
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
    limits.basic.flags = 0x100 | 0x2000  # PROCESS_MEMORY and KILL_ON_JOB_CLOSE for decoder children
    limits.process_limit = process_limit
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
def native_result(request, inline_bytes=None):
    fmt = FORMATS["." + request["mime"]]
    if fmt in ("MP4", "MP3"):
        raise ValueError()
    raw = sys.stdin.buffer.read(MAX_INPUT + 1) if inline_bytes is None else inline_bytes
    if not 0 < len(raw) <= MAX_INPUT:
        raise ValueError()
    identity = "result-" + hashlib.sha256(raw).hexdigest()
    if request.get("identity", identity) != identity:
        raise ValueError()
    with io.BytesIO(raw) as stream:
        yield stream, fmt, identity, False


def png_pixels(stream):
    # Keep the original sample depth, palette and alpha, including 16-bit PNGs.
    # Ancillary text, profiles, EXIF and bytes following IEND are not sent.
    stream.seek(0)
    out = bytearray(stream.read(8))
    while True:
        header = stream.read(8)
        if len(header) != 8:
            raise ValueError()
        length = int.from_bytes(header[:4], "big")
        kind = header[4:]
        if length > MAX_INPUT or kind == b"acTL":
            raise ValueError()
        payload = stream.read(length + 4)
        if len(payload) != length + 4:
            raise ValueError()
        if kind in (b"IHDR", b"PLTE", b"tRNS", b"IDAT", b"IEND"):
            out.extend(header)
            out.extend(payload)
        if kind == b"IEND":
            return out


def _run_ffmpeg_transcode(ffmpeg, source, dest, max_kbps, tighter=False):
    scale = "scale='min(1280,iw)':'min(720,ih)':force_original_aspect_ratio=decrease:force_divisible_by=2"
    common_tail = [
        "-map", "0:v:0", "-map", "0:a:0?",
        "-vf", scale, "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "64k", "-ac", "2",
        "-movflags", "+faststart", "-f", "mp4", dest,
    ]
    nvenc_cq = "35" if tighter else "32"
    x264_crf = "32" if tighter else "29"
    attempts = [
        [ffmpeg, "-y", "-v", "error", "-nostdin", *source,
         "-c:v", "h264_nvenc", "-preset", "p4", "-rc", "vbr", "-cq", nvenc_cq,
         "-maxrate", f"{max_kbps}k", "-bufsize", f"{max_kbps * 2}k", *common_tail],
        [ffmpeg, "-y", "-v", "error", "-nostdin", *source,
         "-c:v", "libx264", "-preset", "veryfast", "-crf", x264_crf, "-threads", "2",
         "-maxrate", f"{max_kbps}k", "-bufsize", f"{max_kbps * 2}k", *common_tail],
    ]
    for cmd in attempts:
        try:
            if os.path.exists(dest):
                os.remove(dest)
            proc = subprocess.run(cmd, timeout=50, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            if proc.returncode == 0 and os.path.isfile(dest) and os.path.getsize(dest) > 0:
                return os.path.getsize(dest)
        except Exception:
            pass
    raise ValueError()


def is_valid_mp3_header(stream):
    stream.seek(0)
    head = stream.read(4096)
    stream.seek(0)
    if len(head) < 3:
        return False
    if head[:3] == b"ID3":
        return True
    limit = len(head) - 2
    for i in range(limit):
        if head[i] == 0xFF and (head[i + 1] & 0xE0) == 0xE0:
            version = (head[i + 1] & 0x18) >> 3
            layer = (head[i + 1] & 0x06) >> 1
            bitrate = (head[i + 2] & 0xF0) >> 4
            sample_rate = (head[i + 2] & 0x0C) >> 2
            if version != 1 and layer != 0 and bitrate != 15 and sample_rate != 3:
                return True
    return False


def audio_result(request, stream, cached):
    variant = request["variant"]
    total = os.fstat(stream.fileno()).st_size
    if not 0 < total <= MAX_INPUT or not is_valid_mp3_header(stream):
        raise ValueError()
    if variant == "audio":
        return {}, None
    if variant == "probe" and cached:
        return {}, b""
    if variant == "probe":
        duration = 0
        ffprobe = shutil.which("ffprobe")
        if ffprobe:
            try:
                cmd = [ffprobe, "-v", "error", "-protocol_whitelist", "file", "-f", "mp3",
                       "-i", request["file"], "-show_entries", "format=duration", "-of", "json"]
                result = json.loads(subprocess.check_output(cmd, timeout=3, stderr=subprocess.DEVNULL))
                dur_val = float(result.get("format", {}).get("duration", 0))
                if 0 < dur_val <= 3600:
                    duration = round(dur_val * 1000)
            except Exception:
                duration = 0
        meta = dict(kind="audio", sizeBytes=total, variants=["audio"])
        if duration > 0:
            meta["durationMs"] = duration
        return meta, b""
    raise ValueError()


def video_result(request, stream, cached):
    variant = request["variant"]
    total = os.fstat(stream.fileno()).st_size
    if stream.read(8)[4:] != b"ftyp":
        raise ValueError()
    if variant == "clip":
        if total > CLIP_DIRECT_MAX_BYTES:
            raise ValueError()
        return {}, None
    if variant == "probe" and cached:
        return {}, b""
    # verified() pins every path component and denies writes/deletes until the
    # decoder exits. The MOV demuxer cannot follow external data references.
    source = ["-protocol_whitelist", "file", "-f", "mov", "-enable_drefs", "0",
              "-use_absolute_path", "0", "-i", request["file"]]
    if variant == "probe":
        ffmpeg = shutil.which("ffmpeg")
        cmd = [shutil.which("ffprobe"), "-v", "error", *source, "-select_streams", "v:0",
               "-show_entries", "stream=codec_name,width,height:format=duration", "-of", "json"]
        result = json.loads(subprocess.check_output(cmd, timeout=4, stderr=subprocess.DEVNULL))
        video = result["streams"][0]
        codec = str(video.get("codec_name", "")).lower()
        width, height = video["width"], video["height"]
        duration = round(float(result["format"]["duration"]) * 1000)
        needs_transcode = total > CLIP_DIRECT_MAX_BYTES or codec != "h264"
        allowed_codec = (codec in TRANSCODE_VIDEO_CODECS and bool(ffmpeg)) if needs_transcode else (codec == "h264")
        if not (allowed_codec and width > 0 and height > 0
                and width * height <= MAX_PIXELS and 0 < duration <= MAX_VIDEO_DURATION_MS):
            raise ValueError()
        variants = ["poster", "clip"] if ffmpeg else ["clip"]
        meta = dict(width=width, height=height, durationMs=duration, sizeBytes=total, variants=variants)
        if needs_transcode:
            meta["transcode"] = True
        return meta, b""
    if variant == "transcode-clip":
        ffmpeg = shutil.which("ffmpeg")
        dest = request.get("output_file", "")
        if (not ffmpeg or not isinstance(dest, str) or len(dest) > 2048
                or not dest.endswith(".part") or any(ch in dest for ch in "\x00\r\n")
                or not os.path.isdir(os.path.dirname(dest))):
            raise ValueError()
        dur_ms = int(request.get("durationMs") or 0)
        if dur_ms <= 0:
            probe_cmd = [shutil.which("ffprobe"), "-v", "error", *source, "-show_entries", "format=duration", "-of", "json"]
            probe_out = json.loads(subprocess.check_output(probe_cmd, timeout=4, stderr=subprocess.DEVNULL))
            dur_ms = round(float(probe_out["format"]["duration"]) * 1000)
        if not 0 < dur_ms <= MAX_VIDEO_DURATION_MS:
            raise ValueError()
        dur_s = max(1.0, dur_ms / 1000.0)
        max_kbps = min(1000, max(250, int((20 * 8 * 1024) / dur_s) - 64))
        out_size = _run_ffmpeg_transcode(ffmpeg, source, dest, max_kbps, tighter=False)
        if out_size > CLIP_PREVIEW_MAX_BYTES:
            tighter_kbps = max(200, int(max_kbps * 0.65))
            out_size = _run_ffmpeg_transcode(ffmpeg, source, dest, tighter_kbps, tighter=True)
        if not 0 < out_size <= CLIP_PREVIEW_MAX_BYTES:
            raise ValueError()
        return dict(previewBytes=out_size, previewProfile=CLIP_PREVIEW_PROFILE), b""
    if variant == "poster":
        cmd = [shutil.which("ffmpeg"), "-v", "error", "-nostdin", "-threads", "1",
               *source, "-map", "0:v:0", "-frames:v", "1", "-vf",
               "scale=640:640:force_original_aspect_ratio=decrease", "-threads", "1",
               "-c:v", "png", "-f", "image2pipe", "pipe:1"]
        raw = subprocess.check_output(cmd, timeout=5, stderr=subprocess.DEVNULL)
        with Image.open(io.BytesIO(raw), formats=["PNG"]) as image:
            return {}, encode(image, "thumb")
    raise ValueError()


def supports_pixels(image, fmt):
    if getattr(image, "n_frames", 1) != 1:
        return False
    # Old clients decode the lossless route as PNG. Allow room for PNG rows
    # and encoding overhead without producing a second image at listing time.
    channels = 4 if image.has_transparency_data else 3
    return fmt == "PNG" or (image.width * channels + 1) * image.height <= (31 << 20)


def original_pixels(image):
    # Only requested when opening the full-resolution view.
    pixels = ImageOps.exif_transpose(image).convert("RGBA" if image.has_transparency_data else "RGB")
    pixels.info.clear()
    out = io.BytesIO()
    pixels.save(out, "PNG", compress_level=1)
    if out.tell() > MAX_INPUT:
        raise ValueError()
    return out.getvalue()


def serve(request, peak, output, inline_bytes=None):
    ctx = native_result(request, inline_bytes=inline_bytes) if "mime" in request else verified(request)
    with ctx as (stream, fmt, identity, cached):
        variant = request["variant"]
        meta = {}
        if fmt == "MP4":
            meta, data = video_result(request, stream, cached)
        elif fmt == "MP3":
            meta, data = audio_result(request, stream, cached)
        else:
            with Image.open(stream, formats=[fmt]) as image:
                if image.format != fmt or image.width * image.height > MAX_PIXELS:
                    raise ValueError()
                if variant == "probe":
                    variants = ["thumb", "full"]
                    if supports_pixels(image, fmt):
                        variants.append("lossless")
                    meta = dict(width=image.width, height=image.height, variants=variants)
                    if not cached:
                        image.verify()
                    stream.seek(0, 2)
                    meta["sizeBytes"] = stream.tell()
                    data = b""
                elif variant == "lossless" and fmt == "PNG":
                    image.verify()
                    data = png_pixels(stream)
                elif variant == "lossless" and supports_pixels(image, fmt):
                    data = original_pixels(image)
                elif variant in ("thumb", "full"):
                    data = encode(image, variant)
                else:
                    raise ValueError()
        if data is None:
            start, end = request["start"], request["end"]
            if not (0 <= start <= end < os.fstat(stream.fileno()).st_size):
                raise ValueError()
            size = end - start + 1
        else:
            size = len(data)
        header = json.dumps({"identity": identity, "size": size, "peakBytes": peak(), **meta})
        output.write(header.encode("ascii") + b"\n")
        if data is None:
            stream.seek(start)
            while size > 0:
                part = stream.read(min(size, 65536))
                if not part:
                    raise ValueError()
                output.write(part)
                size -= len(part)
        else:
            output.write(data)


def main():
    request = json.loads(sys.stdin.buffer.readline(65536))
    mem_limit = TRANSCODE_PROCESS_MEMORY if request.get("variant") == "transcode-clip" else (320 << 20)
    peak = limit_process_memory(mem_limit)
    variant = request.get("variant")
    if variant == "probe-inline":
        results = []
        for item in request["items"]:
            size = int(item["size"])
            if not 0 < size <= MAX_INPUT:
                raise ValueError()
            raw = sys.stdin.buffer.read(size)
            if len(raw) != size:
                raise ValueError()
            output = io.BytesIO()
            try:
                serve(
                    dict(
                        session=request["session"],
                        roots=request["roots"],
                        mime=item["mime"],
                        identity=item["identity"],
                        variant="probe",
                    ),
                    peak,
                    output,
                    inline_bytes=raw,
                )
                results.append(json.loads(output.getvalue()))
            except Exception:
                results.append(None)
        body = json.dumps(results).encode("ascii")
        header = json.dumps(dict(identity="batch", size=len(body)))
        sys.stdout.buffer.write(header.encode("ascii") + b"\n" + body)
        return
    if variant != "probe-files":
        serve(request, peak, sys.stdout.buffer)
        return
    results = []
    for item in request["files"]:
        output = io.BytesIO()
        try:
            serve(dict(session=request["session"], roots=request["roots"], file=item["file"],
                       hint=item.get("hint", ""), variant="probe",
                       document_media=bool(request.get("document_media"))), peak, output)
            results.append(json.loads(output.getvalue()))
        except Exception:
            results.append(None)
    body = json.dumps(results).encode("ascii")
    header = json.dumps(dict(identity="batch", size=len(body)))
    sys.stdout.buffer.write(header.encode("ascii") + b"\n" + body)


if __name__ == "__main__":
    try:
        main()
    except Exception:
        sys.exit(1)
