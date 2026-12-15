"""Local Windows installer called by the confirmed, loopback-only setup page.

Use the Windows OpenSSH capability and service. Never edit a user's existing
key list, change their password, add an account or promote an account.
"""
import base64
import ctypes
import ctypes.wintypes as w
import ipaddress
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time

RESULT = {
    0: "CONFIGURED",
    1: "SETUP_FAILED",
    2: "EXISTING_SSH_CONFIG",
    3: "INSTALL_REBOOT_REQUIRED",
    4: "ELEVATION_CANCELLED",
    5: "ADMIN_CONFIRMATION_REQUIRED",
    6: "ACCOUNT_CHANGED",
    7: "INSTALL_FAILED",
    8: "SERVICE_MISSING",
    9: "INSTALL_STATE_UNKNOWN",
}
SERVER_CAPABILITY = "/CapabilityName:OpenSSH.Server~~~~0.0.1.0"


def settings(account, destination, source, key, privilege):
    if not re.fullmatch(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}", account):
        raise ValueError("Unsupported local account")
    network = ipaddress.ip_network("100.64.0.0/10")
    if source == destination or any(ipaddress.ip_address(a) not in network for a in (source, destination)):
        raise ValueError("Expected two Tailscale addresses")
    raw = base64.b64decode(key, validate=True)
    if len(raw) != 51 or not raw.startswith(b"\0\0\0\x0bssh-ed25519\0\0\0\x20"):
        raise ValueError("Invalid key")
    if privilege not in ("standard", "administrator"):
        raise ValueError("Invalid account choice")
    # A fresh server accepts only the selected local account on the private
    # interface. Keep its authorized keys separate from normal user/admin keys.
    return (
        "# Pocket Cove: local Windows OpenSSH setup\n"
        f"ListenAddress {destination}\n"
        f"AllowUsers {account.lower()}@{source}\n"
        "HostKey __PROGRAMDATA__/ssh/ssh_host_ed25519_key\n"
        "AuthorizedKeysFile __PROGRAMDATA__/ssh/pocket_cove_authorized_keys\n"
        "PubkeyAuthentication yes\n"
        "PasswordAuthentication no\n"
        "AuthenticationMethods publickey\n"
        "AllowTcpForwarding no\n"
        "AllowAgentForwarding no\n"
    ), f'from="{source}" ssh-ed25519 {key} PocketCove\n'


def system(name):
    return str(Path(os.environ["SystemRoot"]) / "System32" / name)


def run(*command, timeout=30):
    return subprocess.run(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          creationflags=subprocess.CREATE_NO_WINDOW, timeout=timeout, check=False)


def service():
    result = run(system("sc.exe"), "query", "sshd")
    if result.returncode == 1060:
        return "missing"
    values = re.findall(rb":\s*(\d+)\b", result.stdout)
    if result.returncode or len(values) < 2:
        return "unknown"
    return {b"1": "stopped", b"4": "running"}.get(values[1], "pending")


def root():
    return Path(os.environ["ProgramData"]) / "ssh"


def host_key():
    fields = (root() / "ssh_host_ed25519_key.pub").read_text(encoding="utf8").split()
    if len(fields) < 2 or fields[0] != "ssh-ed25519":
        raise ValueError("No server host key")
    return " ".join(fields[:2])


def install_server():
    # SCM may still report "missing" between capability installation and reboot.
    # A retry must not start another install while Windows is servicing the first.
    info = run(system("dism.exe"), "/Online", "/English", "/Get-CapabilityInfo",
               SERVER_CAPABILITY, timeout=60)
    field = re.search(rb"(?im)^[ \t]*State[ \t]*:[ \t]*([^\r\n]+)", info.stdout)
    if info.returncode or not field:
        return 9
    state = field[1].lower().replace(b" ", b"").strip()
    if state in (b"installpending", b"uninstallpending", b"removepending"):
        return 3
    if state == b"installed":
        return 8 if service() == "missing" else 0
    if state not in (b"notpresent", b"staged"):
        return 9
    proc = run(system("dism.exe"), "/Online", "/Add-Capability",
               SERVER_CAPABILITY, "/NoRestart", timeout=480)
    if proc.returncode == 3010:
        return 3
    return 7 if proc.returncode else 0


def configure(args):
    config, line = settings(*args)
    directory = root()
    ssh_config = directory / "sshd_config"
    authorized = directory / "pocket_cove_authorized_keys"
    status = service()
    # A pre-existing custom service is not ours to rewrite or restart.
    if ssh_config.exists() and ssh_config.read_text(encoding="utf-8-sig") != config:
        return 2
    if authorized.exists() and authorized.read_text(encoding="utf8") != line:
        return 2
    if status == "running":
        return 0 if ssh_config.exists() and authorized.exists() else 2
    if status == "missing":
        result = install_server()
        if result:
            return result
        status = service()
    if status != "stopped":
        return 1
    directory.mkdir(exist_ok=True)
    if not (directory / "ssh_host_ed25519_key").exists():
        if run(system("OpenSSH/ssh-keygen.exe"), "-A").returncode:
            return 1
    host_key()
    for file, body in ((authorized, line), (ssh_config, config)):
        if file.exists():
            if file.read_text(encoding="utf-8-sig") != body:
                return 2
        else:
            with file.open("x", encoding="ascii", newline="\n") as stream:
                stream.write(body)
        if run(system("icacls.exe"), str(file), "/inheritance:r", "/grant:r",
               "*S-1-5-18:F", "*S-1-5-32-544:F").returncode:
            return 1
    if run(system("OpenSSH/sshd.exe"), "-t", "-f", str(ssh_config)).returncode:
        return 1
    if run(system("sc.exe"), "start", "sshd").returncode:
        return 1
    for _ in range(20):
        if service() == "running":
            return 0 if run(system("sc.exe"), "config", "sshd", "start=", "delayed-auto").returncode == 0 else 1
        time.sleep(0.5)
    return 1


class ExecuteInfo(ctypes.Structure):
    _fields_ = [
        ("cbSize", w.DWORD), ("fMask", w.ULONG), ("hwnd", w.HWND), ("lpVerb", w.LPCWSTR),
        ("lpFile", w.LPCWSTR), ("lpParameters", w.LPCWSTR), ("lpDirectory", w.LPCWSTR),
        ("nShow", ctypes.c_int), ("hInstApp", w.HINSTANCE), ("lpIDList", w.LPVOID),
        ("lpClass", w.LPCWSTR), ("hkeyClass", w.HKEY), ("dwHotKey", w.DWORD),
        ("hIcon", w.HANDLE), ("hProcess", w.HANDLE),
    ]


def confirm(args):
    settings(*args)
    if os.environ["USERNAME"].casefold() != args[0].casefold():
        return 6
    groups = run(system("whoami.exe"), "/groups", "/fo", "csv", "/nh")
    if groups.returncode or (b"S-1-5-32-544" in groups.stdout and args[-1] != "administrator"):
        return 5
    if ctypes.windll.shell32.IsUserAnAdmin():
        return configure(args)
    info = ExecuteInfo()
    info.cbSize = ctypes.sizeof(info)
    info.fMask = 0x40  # SEE_MASK_NOCLOSEPROCESS
    info.lpVerb = "runas"
    info.lpFile = sys.executable
    info.lpParameters = subprocess.list2cmdline(["-I", "-B", "-X", "utf8", str(Path(__file__).resolve()), "install", *args])
    info.nShow = 0
    if not ctypes.windll.shell32.ShellExecuteExW(ctypes.byref(info)):
        return 4
    handle = w.HANDLE(info.hProcess)
    try:
        code = w.DWORD()
        if ctypes.windll.kernel32.WaitForSingleObject(handle, 550000) != 0:
            return 1
        if not ctypes.windll.kernel32.GetExitCodeProcess(handle, ctypes.byref(code)):
            return 1
        return code.value
    finally:
        ctypes.windll.kernel32.CloseHandle(handle)


if __name__ == "__main__":
    action, *args = sys.argv[1:]
    if action == "install":
        sys.exit(configure(args) if ctypes.windll.shell32.IsUserAnAdmin() else 1)
    if action != "confirm":
        sys.exit(1)
    try:
        rc = confirm(args)
        result = {"ok": rc == 0, "code": RESULT.get(rc, "SETUP_FAILED")}
        if rc == 0:
            result["hostKey"] = host_key()
    except (OSError, ValueError, subprocess.SubprocessError):
        result = {"ok": False, "code": "SETUP_FAILED"}
    print(json.dumps(result))
