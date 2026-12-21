import csv
import ctypes
from ctypes import wintypes
import io
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys
import time
from urllib.error import URLError
from urllib.request import ProxyHandler, Request, build_opener

ROOT = Path(__file__).resolve().parent
CFG = json.loads((ROOT / "desktop.json").read_text(encoding="utf-8"))
GATEWAY = Path(CFG["gatewayConfig"])
NO_WINDOW = subprocess.CREATE_NO_WINDOW
SYSTEM = Path(os.environ["SystemRoot"]) / "System32"
OPENER = build_opener(ProxyHandler({}))
STATE = ROOT / "status.json"
CONNECTIVITY = runpy.run_path(str(ROOT / "launch_connectivity.py"))
TASKBAR_PATH = ROOT / "desktop_taskbar.py"
TASKBAR = runpy.run_path(str(TASKBAR_PATH)) if TASKBAR_PATH.is_file() else {}

def rjson(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))

def report(state, **fields):
    pending = STATE.with_name("status-" + str(os.getpid()) + ".json")
    pending.write_text(json.dumps(dict(state=state, **fields), ensure_ascii=False, indent=2)+"\n", encoding="utf-8")
    pending.replace(STATE)

def call(port, path, headers):
    with OPENER.open(Request(f"http://127.0.0.1:{port}"+path, headers=headers), timeout=4) as response:
        return json.load(response)

def gateway_request(path):
    cfg = rjson(GATEWAY)
    marker = rjson(GATEWAY.parent / cfg.get("runtimeDirectory", "gateway-runtime") / "control.json")
    if marker.get("port") != cfg["port"]:
        raise ConnectionError("启动记录与网关端口不一致")
    try:
        return CONNECTIVITY["authenticated"]("127.0.0.1", cfg["port"], marker["pid"], path,
                                             {"X-Pocket-App-Key": cfg["appKey"]})
    except CONNECTIVITY["ProbeError"] as error:
        raise ConnectionError(str(error)) from error

def bridge_status():
    try:
        ready = rjson(ROOT/"bridge-ready.json")
        if not isinstance(ready["port"], int) or not 1 <= ready["port"] <= 65535: return None
        token = (ROOT/"bridge.auth").read_text(encoding="utf-8").strip()
        value = call(ready["port"],"/status",{"X-Pocket-Probe":token})
        return ready if value.get("initialized") else None
    except (OSError, ValueError, KeyError):
        return None

def desktop_pids():
    result = subprocess.run([str(SYSTEM/"tasklist.exe"),"/FI","IMAGENAME eq ChatGPT.exe","/FO","CSV","/NH"],
       check=True,capture_output=True,creationflags=NO_WINDOW,timeout=8)
    rows=csv.reader(io.StringIO(result.stdout.decode("mbcs","replace")))
    return {int(row[1]) for row in rows if len(row)>1 and row[0].lower()=="chatgpt.exe" and row[1].isdigit()}

def close_window(pids):
    user = ctypes.WinDLL("user32",use_last_error=True)
    callback_type = ctypes.WINFUNCTYPE(wintypes.BOOL,wintypes.HWND,wintypes.LPARAM)
    user.GetWindowThreadProcessId.argtypes=[wintypes.HWND,ctypes.POINTER(wintypes.DWORD)]
    user.IsWindowVisible.argtypes=[wintypes.HWND]
    user.GetClassNameW.argtypes=[wintypes.HWND,wintypes.LPWSTR,ctypes.c_int]
    user.PostMessageW.argtypes=[wintypes.HWND,wintypes.UINT,wintypes.WPARAM,wintypes.LPARAM]
    pid=wintypes.DWORD()
    name=ctypes.create_unicode_buffer(80)
    targets=[]
    @callback_type
    def inspect(hwnd, _):
        user.GetWindowThreadProcessId(hwnd,ctypes.byref(pid))
        if pid.value in pids and user.IsWindowVisible(hwnd) and user.GetClassNameW(hwnd,name,len(name)):
            if name.value=="Chrome_WidgetWin_1":
                targets.append(hwnd)
        return True
    user.EnumWindows(inspect,0)
    for hwnd in targets:
        user.PostMessageW(hwnd,0x0010,0,0)
    return len(targets)

def wait_for_idle():
    consecutive=0
    until=time.monotonic()+600
    while time.monotonic()<until:
        if bridge_status() or not desktop_pids(): return True
        response=gateway_request("/api/agents/sessions?agent=codex&limit=64")
        running=[r for r in response.get("sessions",[]) if r.get("status") in ("running","queued","waiting")]
        consecutive=0 if running else consecutive+1
        if consecutive>=2: return True
        time.sleep(5)
    return False

_INHERITED_TURN_ENV = {
    "CODEX_APP_SERVER_WS_URL",
    "CODEX_APP_SERVER_FORCE_CLI",
    "CODEX_APP_SERVER_USE_LOCAL_DAEMON",
    "CODEX_CI",
    "CODEX_VERSION",
    "CODEX_THREAD_ID",
    "CODEX_SESSION_ID",
    "CODEX_TOOL_CALL_ID",
    "CODEX_PERMISSION_PROFILE",
    "CODEX_INTERNAL_ORIGINATOR_OVERRIDE",
    "CODEX_APPLY_PATCH_PRESERVE_LINE_ENDINGS",
    "CODEX_APP_RUNTIME_CLI_PATH",
    "CODEX_APP_TOOLS_PIPE_PATH",
    "CODEX_DESKTOP_MCP_BINDINGS",
    "CODEX_MCP_PARENT_BINDING",
    "CODEX_MCP_PARENT_PID",
    "CODEX_POWERSHELL_PATH",
    "CODEX_TASK_WORKSPACE_VERIFYING_IDENTITY",
    "CODEX_ELECTRON_USER_DATA_PATH",
    "CODEX_ELECTRON_AGENT_RUN_ID",
    "BROWSER_USE_ACCESS_EXECUTOR_ID",
    "BROWSER_USE_ACCESS_PIPE_PATH",
    "BROWSER_USE_ACCESS_VERIFYING_IDENTITY",
    "CHROME_CRASHPAD_PIPE_NAME",
}


def start_desktop():
    installation = runpy.run_path(str(ROOT / "codex_installation.py"))
    exe, cli = installation["resolve_codex"](CFG["desktopExe"], CFG["codexExe"])
    find_alias = installation.get("find_codex_alias")
    alias = find_alias(exe) if find_alias else None
    launcher = ROOT / "codex-native-dispatch.exe"
    if not launcher.is_file():
        launcher = ROOT / "codex-native-control.exe"
    env = {k: v for k, v in os.environ.items() if k.upper() not in _INHERITED_TURN_ENV}
    env.update({
        "CODEX_CLI_PATH": str(launcher),
        "POCKET_PROBE_MODE": "desktop",
        "POCKET_PROBE_ROOT": str(ROOT),
        "CODEX_HOME": CFG["codexHome"],
        "POCKET_PROBE_NODE": CFG["nodeExe"],
        "POCKET_PROBE_CODEX": str(cli),
        "POCKET_PROBE_MODULE": CFG["broker"],
        "POCKET_PROBE_GATEWAY_CONFIG": str(GATEWAY),
    })
    popen_kwargs = dict(
        cwd=exe.parent,
        env=env,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    if alias:
        # Use the MSIX AppExecutionAlias as lpApplicationName (executable) to preserve full
        # Windows Package Identity while keeping argv[0] at native app\ChatGPT.exe so Owl Shell
        # locks the native `...\Codex\web\Codex` single-instance profile instead of splitting into
        # `...\Codex\web\chatgpt-desktop` and spawning a second window on Toast/Start Menu clicks.
        popen_kwargs["executable"] = str(alias)
    base_flags = subprocess.CREATE_NEW_PROCESS_GROUP
    breakaway = getattr(subprocess, "CREATE_BREAKAWAY_FROM_JOB", 0x01000000)
    try:
        return subprocess.Popen([str(exe)], creationflags=base_flags | breakaway, **popen_kwargs)
    except OSError:
        return subprocess.Popen([str(exe)], creationflags=base_flags, **popen_kwargs)

def restore_taskbar(process):
    restore = TASKBAR.get("restore_taskbar_identity")
    if restore and process is not None and process.poll() is None:
        return restore(process.pid)
    return False

def restart_gateway():
    health=gateway_request("/api/health")
    if health.get("ok") is not True or health.get("app")!="agent-pocket-gateway":
        raise RuntimeError("无法确认正式网关身份")
    if health.get("codexNativeControl"): return health
    env={**os.environ,"AGENT_POCKET_CONFIG":str(GATEWAY),"AGENT_POCKET_PORT":str(rjson(GATEWAY)["port"])}
    service=CFG["service"]
    if not Path(service).is_file() and CFG.get("gatewayUp"):
        # Standalone gateways observe the profile's desktop binding on demand.
        # Give its first handshake a moment; never stop a live paired service.
        for _ in range(6):
            time.sleep(0.5)
            health = gateway_request("/api/health")
            if health.get("codexNativeControl"): return health
        raise RuntimeError("网关已在线，桌面桥仍在等待握手，请在 /setup 查看连接状态。")
    try:
        subprocess.run([CFG["pythonExe"],"-B",service,"stop"],check=True,env=env,timeout=20,creationflags=NO_WINDOW)
    finally:
        subprocess.run([CFG["pythonExe"],"-B",service,"start-managed"],check=True,env=env,timeout=35,creationflags=NO_WINDOW)
    health=gateway_request("/api/health")
    if not health.get("codexNativeControl"):
        raise RuntimeError("网关尚未接入桌面的控制通道")
    return health

def main():
    mode=sys.argv[1] if len(sys.argv)>1 else "open"
    report("checking")
    if not bridge_status() and desktop_pids():
        if mode=="after-idle":
            report("waiting_for_turns")
            if not wait_for_idle():
                report("desktop_busy")
                return
            if desktop_pids() and not bridge_status():
                count=close_window(desktop_pids())
                if count:
                    for _ in range(12):
                        if not desktop_pids(): break
                        time.sleep(1)
        if desktop_pids() and not bridge_status():
            report("waiting_for_desktop_exit")
            return
    if not bridge_status():
        process = start_desktop()
        deadline=time.monotonic()+45
        identified = restore_taskbar(process)
        while time.monotonic()<deadline and not bridge_status():
            time.sleep(1.5)
            if not identified:
                identified = restore_taskbar(process)
        if not identified:
            restore_taskbar(process)
    if not bridge_status():
        report("desktop_handshake_unconfirmed")
        return
    health=restart_gateway()
    report("ready", version=health["version"], nativeControl=True)

if __name__=="__main__":
    try: main()
    except Exception as error:
        report("failed", error=type(error).__name__, detail=str(error)[:180])
        raise
