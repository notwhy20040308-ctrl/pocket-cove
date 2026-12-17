"""用独立的 Windows 浏览器目录启动 AI Studio 并准备本机网关扩展。"""
import argparse
import ctypes
from ctypes import wintypes
import os
from pathlib import Path
import shutil
import subprocess
import sys

from studio_windows import Win32, path_key


BUILD = Path(__file__).resolve().parents[2] / "adapters/ai-studio/extension/build.py"
TRAY = Path(__file__).with_name("studio_tray.py").resolve()
STUDIO = "https://aistudio.google.com"
BACKGROUND_FLAGS = (
    "--disable-background-timer-throttling",
    "--disable-backgrounding-occluded-windows",
    "--disable-renderer-backgrounding",
    "--disable-features=CalculateNativeWinOcclusion",
)


def find_browser():
    for relative in ("Microsoft/Edge/Application/msedge.exe", "Google/Chrome/Application/chrome.exe"):
        for name in ("PROGRAMFILES", "PROGRAMFILES(X86)", "LOCALAPPDATA"):
            root = os.environ.get(name)
            if root and (candidate := Path(root) / relative).is_file():
                return candidate
        if found := shutil.which(Path(relative).name):
            return Path(found)


def default_config():
    if path := os.environ.get("AGENT_POCKET_CONFIG"):
        return Path(path)
    return Path.home() / ".agent-pocket/gateway.json"


def validate_profile(profile, local):
    if profile.exists() and not profile.is_dir():
        raise ValueError("专用用户数据路径必须是目录")
    for product in ("Google/Chrome", "Google/Chrome Beta", "Google/Chrome Dev", "Google/Chrome SxS",
                    "Microsoft/Edge", "Microsoft/Edge Beta", "Microsoft/Edge Dev", "Microsoft/Edge SxS",
                    "Chromium", "BraveSoftware/Brave-Browser", "Vivaldi"):
        daily = (local / product / "User Data").resolve()
        if profile.is_relative_to(daily) or daily.is_relative_to(profile):
            raise ValueError("请选择日常浏览器用户数据目录之外的独立目录")
    if any((ancestor / "Local State").is_file() for ancestor in profile.parents):
        raise ValueError("请选择独立的用户数据根目录，当前路径位于已有浏览器配置内")


def profile_in_use(profile):
    # Chromium's process singleton has a message-only window named for the user-data directory.
    user32 = ctypes.WinDLL("user32", use_last_error=True)
    find_window = user32.FindWindowExW
    find_window.argtypes = [wintypes.HWND, wintypes.HWND, wintypes.LPCWSTR, wintypes.LPCWSTR]
    find_window.restype = wintypes.HWND
    ctypes.set_last_error(0)
    if find_window(-3, None, "Chrome_MessageWindow", str(profile)):
        return True
    if error := ctypes.get_last_error():
        raise ctypes.WinError(error)
    # Chrome also holds its Windows lockfile without sharing while this profile is open.
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    open_file = kernel.CreateFileW
    open_file.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, ctypes.c_void_p,
                          wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE]
    open_file.restype = wintypes.HANDLE
    handle = open_file(str(profile / "lockfile"), 0x80000000, 7, None, 3, 0, None)
    if handle != ctypes.c_void_p(-1).value:
        kernel.CloseHandle.argtypes = [wintypes.HANDLE]
        kernel.CloseHandle(handle)
        return False
    error = ctypes.get_last_error()
    if error in (2, 3):  # file or directory does not exist
        return False
    if error in (32, 33):  # sharing or lock violation
        return True
    raise ctypes.WinError(error)


CREATE_BREAKAWAY_FROM_JOB = getattr(subprocess, "CREATE_BREAKAWAY_FROM_JOB", 0x01000000)


def spawn_detached(command, *, extra_flags=0):
    """Launch a long-lived desktop/tray child outside any parent gateway memory Job Object."""
    base_flags = extra_flags | subprocess.CREATE_NEW_PROCESS_GROUP
    try:
        return subprocess.Popen(command, creationflags=base_flags | CREATE_BREAKAWAY_FROM_JOB)
    except PermissionError:
        return subprocess.Popen(command, creationflags=base_flags)


def start_tray(profile, browser, start_hidden):
    pythonw = Path(sys.executable).with_name("pythonw.exe")
    command = [str(pythonw if pythonw.is_file() else sys.executable), "-B", "-X", "utf8", str(TRAY),
               "--profile-dir", str(profile), "--browser", str(browser)]
    if start_hidden:
        command.append("--start-hidden")
    spawn_detached(command, extra_flags=subprocess.CREATE_NO_WINDOW)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--chrome", type=Path, help="Chrome、Edge 或 Chromium 的可执行文件")
    parser.add_argument("--profile-dir", type=Path, help="专用用户数据目录，默认位于本机 AgentPocket 目录")
    parser.add_argument("--from-gateway-config", "--gateway-config", dest="gateway_config", type=Path,
                        help="网关配置文件 gateway.json")
    parser.add_argument("--extension-dir", type=Path, help="扩展生成目录，默认位于网关配置旁")
    tray_mode = parser.add_mutually_exclusive_group()
    tray_mode.add_argument("--no-tray", action="store_true", help="只启动浏览器")
    tray_mode.add_argument("--start-hidden", action="store_true", help="启动后直接隐身到托盘保活")
    args = parser.parse_args(argv)
    if sys.platform != "win32":
        parser.error("此启动器使用 Windows 浏览器占用检查，请在 Windows 运行")
    browser = args.chrome or find_browser()
    if not browser or not browser.is_file():
        parser.error("找不到 Chrome 或 Edge，请用 --chrome 指定浏览器程序")
    browser = browser.resolve()
    edge = browser.name.lower() == "msedge.exe"
    local = Path(os.environ.get("LOCALAPPDATA") or Path.home() / "AppData/Local")
    profile = (args.profile_dir or local / "AgentPocket" / ("StudioEdge" if edge else "StudioChrome")).expanduser().resolve()
    config = (args.gateway_config or default_config()).expanduser().resolve()
    extension = (args.extension_dir or config.parent / "extensions/ai-studio-bridge").resolve()
    try:
        validate_profile(profile, local)
        if profile_in_use(profile):
            if not args.no_tray:
                win = Win32()
                pid = win.profile_pid(profile)
                if pid and path_key(win.executable(pid) or "") == path_key(browser):
                    start_tray(profile, browser, args.start_hidden)
                    print("已将打开的 AI Studio 专用浏览器交给托盘托管。")
                    return
            parser.error(f"这个专用目录正在使用。请退出使用它的浏览器窗口后重试：{profile}")
    except ValueError as error:
        parser.error(str(error))
    except OSError as error:
        parser.error(f"无法检查专用目录的占用状态：{error}")
    if not config.is_file():
        parser.error(f"找不到网关配置，请用 --gateway-config 指定 gateway.json：{config}")
    manager = "edge://extensions" if edge else "chrome://extensions"
    first_run = not (profile / "Local State").exists()
    try:
        subprocess.run([sys.executable, "-B", "-X", "utf8", str(BUILD), "--from-gateway-config",
                        str(config), str(extension)], check=True)
        profile.mkdir(parents=True, exist_ok=True)
        command = [str(browser), f"--user-data-dir={profile}", *BACKGROUND_FLAGS]
        if edge or browser.name.lower() == "chromium.exe":
            command.append(f"--load-extension={extension}")
        if first_run:
            command.append(manager)
        command.append(STUDIO)
        spawn_detached(command)
        if not args.no_tray:
            start_tray(profile, browser, args.start_hidden)
    except subprocess.CalledProcessError as error:
        parser.exit(error.returncode, "扩展生成失败，请检查上面的构建提示。\n")
    except OSError as error:
        parser.exit(1, f"无法启动 AI Studio：{error}\n")
    print(f"扩展目录：{extension}\n在 {manager} 检查 AgentPocket 扩展。首次手动安装时打开“开发者模式”，"
          "选择“加载已解压的扩展程序”并选中上述目录。")


if __name__ == "__main__":
    main()
