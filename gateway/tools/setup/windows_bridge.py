"""Provision the Codex desktop launcher under the selected user's gateway profile."""
import csv
from contextlib import contextmanager
import ctypes
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile

from windows_shortcut import desktop_directory, ensure_shortcut


ROOT = Path(__file__).resolve().parents[3]
SOURCE = ROOT / "gateway/tools/codex-desktop-control"
LAUNCH_FILES = ("open-native-desktop.pyw", "start-native-desktop.pyw", "desktop_recovery.py", "desktop_startup.py",
                "launch_connectivity.py", "connectivity_notice.py", "desktop_taskbar.py", "desktop_process.py", "broker-entry.mjs")


def atomic_write(path, data):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as out:
        temporary = Path(out.name)
    try:
        temporary.write_bytes(data)
        if path.exists():
            # Preserve the existing config's Windows ACL and attributes at replacement.
            kernel = ctypes.WinDLL("kernel32", use_last_error=True)
            if not kernel.ReplaceFileW(str(path), str(temporary), None, 0, None, None):
                raise ctypes.WinError(ctypes.get_last_error())
        else:
            temporary.rename(path)
    finally:
        temporary.unlink(missing_ok=True)


def encode_json(value):
    return (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode("utf-8")


@contextmanager
def setup_lock(folder):
    import msvcrt
    with (folder / "setup.lock").open("a+b") as lock:
        lock.seek(0)
        try:
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError as exc:
            raise RuntimeError("另一个设置窗口正在运行，请回到那个窗口继续。") from exc
        try:
            yield
        finally:
            lock.seek(0)
            msvcrt.locking(lock.fileno(), msvcrt.LK_UNLCK, 1)


def load(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def private_directory(path):
    system = Path(os.environ["SystemRoot"]) / "System32"
    who = subprocess.check_output([system / "whoami.exe", "/user", "/fo", "csv", "/nh"]).decode("mbcs")
    sid = next(csv.reader(who.splitlines()))[-1]
    if not sid.startswith("S-1-"):
        raise ValueError("无法确认当前 Windows 用户。")
    subprocess.run([system / "icacls.exe", path, "/inheritance:r", "/grant:r",
                    f"*{sid}:(OI)(CI)F", "*S-1-5-18:(OI)(CI)F"], check=True, stdout=subprocess.DEVNULL)


def find_codex():
    # Query the current user's registered package without enumerating WindowsApps.
    kernel = ctypes.windll.kernel32
    count, length = ctypes.c_uint32(), ctypes.c_uint32()
    family = "OpenAI.Codex_2p2nqsd0c76g0"
    find = kernel.GetPackagesByPackageFamily
    if find(family, ctypes.byref(count), None, ctypes.byref(length), None) != 122:
        return None
    names = (ctypes.c_wchar_p * count.value)()
    buffer = ctypes.create_unicode_buffer(length.value)
    if find(family, ctypes.byref(count), names, ctypes.byref(length), buffer) != 0:
        return None
    for package in reversed(names):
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


def dependencies(desktop):
    if not desktop:
        raise ValueError("当前用户尚未安装 Codex 桌面版。安装后再双击 SETUP.cmd 即可启用手机审批。")
    cache = Path(os.environ["LOCALAPPDATA"]) / "OpenAI/Codex/bin"
    binaries = sorted(cache.glob("*/codex.exe"), key=lambda f:f.stat().st_mtime, reverse=True)
    cli = next((p for p in [*binaries, desktop.parent / "resources/codex.exe"] if p.is_file()), None)
    if not cli:
        raise ValueError("请先在这台电脑打开一次 Codex，完成首次安装后再运行 SETUP.cmd。")
    compilers = [Path(os.environ["SystemRoot"]) / "Microsoft.NET" / folder / "v4.0.30319/csc.exe"
                 for folder in ("Framework64", "Framework")]
    compiler = next((p for p in compilers if p.is_file()), None)
    if not compiler:
        raise ValueError("启用桌面桥需要 Windows .NET Framework 4.x 的 csc.exe。请安装 .NET Framework 后重试。")
    return cli, compiler


def prepare_bridge(config_path, config, node, desktop, *, shortcuts=None, native_tools=None, create_shortcut=True):
    root = config_path.parent / "codex-desktop"
    registration = config.get("codexNativeDesktop")
    expected = {"controlFile": str(root / "bridge-ready.json"), "tokenFile": str(root / "bridge.auth"), "sessions": []}
    marker = root / "setup.json"
    if registration and (not marker.is_file() or
                         any(Path(registration.get(k, "")) != Path(expected[k]) for k in ("controlFile", "tokenFile"))):
        return "managed", registration
    cli, compiler = native_tools or dependencies(desktop)
    pythonw = Path(sys.executable).with_name("pythonw.exe")
    if not pythonw.is_file():
        raise ValueError("找不到 pythonw.exe，请修复 Windows Python 安装后重试。")
    fresh = not root.exists()
    if not fresh and (not marker.is_file() or load(marker).get("gatewayConfig") != str(config_path)):
        raise ValueError(f"已有同名目录，请检查后重新运行安装向导：{root}")

    # Build in a private staging directory. A failed first install leaves the
    # production registration untouched; reruns reuse both existing secrets.
    with tempfile.TemporaryDirectory(dir=config_path.parent, prefix=".desktop-") as scratch:
        stage = Path(scratch) / "assets"
        stage.mkdir()
        private_directory(stage)
        for name in LAUNCH_FILES:
            shutil.copyfile(SOURCE / name, stage / name)
        fingerprint = hashlib.sha256((SOURCE / "launcher.cs").read_bytes()).hexdigest()
        executable = "codex-native-dispatch.exe"
        build = fresh or not (root / executable).is_file() or load(marker).get("sourceSha256") != fingerprint
        if build:
            subprocess.run([compiler, "/nologo", "/target:exe", "/out:" + str(stage / executable),
                            SOURCE / "launcher.cs"], check=True, stdout=subprocess.DEVNULL)
        desktop_config = {
            "gatewayConfig": str(config_path), "service": str(ROOT / "gateway/service.py"),
            "gatewayUp": str(ROOT / "gateway/tools/setup/up.mjs"),
            "broker": str(SOURCE / "stdio-bridge.mjs"), "desktopExe": str(desktop),
            "codexHome": str(Path(os.environ.get("CODEX_HOME") or Path.home() / ".codex").resolve()),
            "codexExe": str(cli), "nodeExe": str(node), "pythonExe": sys.executable,
        }
        (stage / "desktop.json").write_bytes(encode_json(desktop_config))
        if not (root / "bridge.auth").exists():
            (stage / "bridge.auth").write_text(secrets.token_hex(32), encoding="ascii")
        else:
            token = (root / "bridge.auth").read_text(encoding="ascii").strip()
            if len(token) != 64 or any(c not in "0123456789abcdef" for c in token):
                raise ValueError("桌面桥凭据文件损坏，仍可使用手机配对。请从此用户的备份恢复 bridge.auth。")
        if not (root / "sessions.json").exists():
            (stage / "sessions.json").write_bytes(b"[]\n")
        (stage / "setup.json").write_bytes(encode_json({"gatewayConfig":str(config_path), "sourceSha256":fingerprint}))
        if fresh or not (root / "command-packs/active.json").is_file() or create_shortcut:
            subprocess.run([node, SOURCE / "command-packs.mjs", stage if fresh else root,
                            SOURCE / "command-handlers.mjs"], check=True, stdout=subprocess.DEVNULL)
        if fresh:
            stage.rename(root)
        else:
            for path in sorted(stage.iterdir(), key=lambda p:p.name == "setup.json"):
                destination = root / path.name
                if not destination.exists() or destination.read_bytes() != path.read_bytes():
                    path.replace(destination)
        if create_shortcut:
            shortcut = (shortcuts if shortcuts is not None else desktop_directory()) / "Codex（AgentPocket）.lnk"
            args = subprocess.list2cmdline(["-B", str(root / "open-native-desktop.pyw")])
            ensure_shortcut(shortcut, pythonw, args, root)
    return "installed", registration or expected
