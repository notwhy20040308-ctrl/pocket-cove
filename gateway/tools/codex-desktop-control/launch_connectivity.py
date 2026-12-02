"""Bounded read-only probes for a Windows AgentPocket launch."""
from concurrent.futures import ThreadPoolExecutor
import ctypes
from datetime import datetime
import http.client
import ipaddress
import json
import os
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import tempfile
import time
from urllib.parse import urlsplit


def load(path):
    return Path(path).read_text(encoding="utf-8-sig")


def local_listener_pids(port, host="127.0.0.1"):
    table = ctypes.windll.iphlpapi.GetExtendedTcpTable
    address = struct.unpack("<I", socket.inet_aton(host))[0]
    size = ctypes.c_uint32()
    if table(None, ctypes.byref(size), False, socket.AF_INET, 3, 0) != 122:
        return set()
    buffer = ctypes.create_string_buffer(size.value)
    if table(buffer, ctypes.byref(size), False, socket.AF_INET, 3, 0):
        return set()
    count, = struct.unpack_from("<I", buffer)
    rows = (struct.unpack_from("<6I", buffer, 4 + i * 24) for i in range(count))
    return {pid for _, ip, network_port, _, _, pid in rows
            if ip in (0, address) and socket.ntohs(network_port & 0xFFFF) == port}


class ProbeError(Exception):
    pass


def authenticated(host, port, pid, path, headers, body=None):
    # Validate that the IP is local and that the connected listener matches our
    # runtime marker before sending credentials. A stale DHCP address can be another PC.
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as local:
        local.bind((host, 0))
    if not isinstance(pid, int) or pid <= 0 or local_listener_pids(port, host) != {pid}:
        raise ProbeError("该地址没有这份配置的监听进程")
    conn = http.client.HTTPConnection(host, port, timeout=3)
    try:
        conn.connect()
        if local_listener_pids(port, host) != {pid}:
            raise ProbeError("端口归属已变化，请重新打开设置检查配置")
        conn.request("GET" if body is None else "POST", path,
                     body=json.dumps(body).encode() if body is not None else None, headers=headers)
        r = conn.getresponse()
        if r.status != 200:
            raise ProbeError(f"请求返回 HTTP {r.status}")
        return json.loads(r.read(256 * 1024))
    finally:
        conn.close()


def read_gateway(config, config_path, host):
    marker = json.loads(load(config_path.parent / config.get("runtimeDirectory", "gateway-runtime") / "control.json"))
    port = int(config.get("port", 8899))
    if marker.get("port") != port:
        raise ProbeError("启动记录与配置端口不一致")
    headers = {"X-Pocket-App-Key": config["appKey"]}
    value = authenticated(host, port, marker["pid"], "/api/health", headers)
    if value.get("app") != "agent-pocket-gateway" or value.get("ok") is not True:
        raise ProbeError("服务身份不符")
    if host != "127.0.0.1":
        rows = authenticated(host, port, marker["pid"], "/api/agents/sessions?agent=codex&limit=1", headers)
        if rows.get("ok") is not True or not isinstance(rows.get("sessions"), list):
            raise ProbeError("会话目录暂不可读")
    return "ok", value.get("version", ""), {"nativeControl":value.get("codexNativeControl") is True}


def pair_host(config, path, url=None):
    host = config.get("lanHost") or os.getenv("AGENT_POCKET_HOST") or config.get("host", "127.0.0.1")
    if url:
        host = urlsplit(url).hostname
    elif host in {"0.0.0.0", "::"}:
        # Ask the same selector that generated the QR code. Only its IP is retained.
        pair = Path(__file__).resolve().parents[1] / "setup/init-pairing.mjs"
        if not pair.is_file():
            desktop = json.loads(load(Path(__file__).with_name("desktop.json")))
            pair = Path(desktop["service"]).parent / "tools/setup/init-pairing.mjs"
        result = subprocess.run(["node", str(pair), "--config", str(path), "--print-only", "--json"],
                                capture_output=True, timeout=4, check=True, creationflags=subprocess.CREATE_NO_WINDOW)
        host = urlsplit(json.loads(result.stdout)["primaryLanUrl"]).hostname
    if host == "localhost":
        return None
    try:
        ip = ipaddress.ip_address(host)
    except ValueError:
        return host
    if ip.is_loopback or ip.is_unspecified:
        return None
    return str(ip)


def read_bridge(config):
    binding = config.get("codexNativeDesktop")
    if not binding:
        return "off", "未启用"
    if not Path(binding["tokenFile"]).is_file():
        raise ProbeError("已登记，缺少桥凭据。请重新打开 SETUP.cmd 或恢复原安装备份")
    last_error = "已登记，待桌面握手。请打开「Codex（AgentPocket）」"
    for suffix in ("", ".verified"):
        try:
            marker = json.loads(load(binding["controlFile"] + suffix))
            headers = {"X-Pocket-Probe": load(binding["tokenFile"]).strip(), "Content-Type": "application/json"}
            args = ("127.0.0.1", marker["port"], marker["pid"])
            status = authenticated(*args, "/status", headers)
            if status.get("initialized") is not True:
                continue
            result = authenticated(*args, "/control", headers, {"method":"model/list", "params":{"limit":1}})
            if not isinstance(result.get("result"), dict) or not isinstance(result["result"].get("data"), list):
                raise ProbeError("桌面桥在线，Codex 后台尚未应答")
            return "ok", "后台已应答" + ("，支持手机审批" if status.get("canAnswerPending") else "")
        except ProbeError as error:
            last_error = str(error)
        except (OSError, KeyError, ValueError, http.client.HTTPException):
            continue
    raise ProbeError(last_error)


def read_tailnet():
    exe = shutil.which("tailscale.exe")
    if not exe:
        return "off", "未配置"
    proc = subprocess.run([exe, "serve", "status", "--json"], capture_output=True, timeout=4,
                          creationflags=subprocess.CREATE_NO_WINDOW)
    if proc.returncode:
        return "unknown", "无法读取 Tailscale 状态"
    serve = json.loads(proc.stdout or b"{}")
    web = serve.get("Web", {})
    for name, value in (web or {}).items():
        if value.get("Handlers", {}).get("/", {}).get("Proxy") != "http://127.0.0.1:45899":
            continue
        url = urlsplit("https://" + name)
        if not url.hostname or not url.hostname.endswith(".ts.net") or url.port not in (443, None):
            return "unknown", "入口地址待核对"
        if (serve.get("AllowFunnel") or {}).get(name):
            raise ProbeError("入口已启用公网 Funnel，请核对私网设置")
        # Pin the local Tailscale node for this server-side check, retaining
        # the registered hostname for TLS. Desktop DNS can be rewritten by a VPN.
        ip = ipaddress.IPv4Address(subprocess.check_output([exe, "ip", "-4"], timeout=3,
                                    creationflags=subprocess.CREATE_NO_WINDOW).decode("ascii").strip())
        if ip not in ipaddress.ip_network("100.64.0.0/10"):
            return "unknown", "未找到本机 Tailscale IPv4 地址"
        curl = Path(os.environ["SystemRoot"]) / "System32/curl.exe"
        probe = subprocess.run([curl, "-q", "--silent", "--noproxy", "*", "--max-time", "3", "--max-filesize", "65536",
                                "--resolve", f"{url.hostname}:443:{ip}", "--write-out", "\n%{http_code}",
                                f"https://{url.hostname}/api/health"], capture_output=True, timeout=4,
                               creationflags=subprocess.CREATE_NO_WINDOW)
        if probe.returncode:
            raise ProbeError("私网 HTTPS 入口未应答，请检查 Tailscale 连接")
        raw, code = probe.stdout.rsplit(b"\n", 1)
        body = json.loads(raw)
        if code == b"403" and body.get("code") == "TAILNET_PHONE_REQUIRED" and body.get("hop") == "tailscale_edge":
            return "ok", "已到达限手机访问的入口"
        raise ProbeError(f"私网入口返回 HTTP {int(code)}，请检查入口配置")
    return "off", "未配置 AgentPocket 私网入口"


def timed(fn):
    start = time.monotonic()
    try:
        state, detail, *extra = fn()
        return {"state":state, "detail":detail, "ms":round((time.monotonic()-start)*1000), **(extra[0] if extra else {})}
    except ProbeError as error:
        state, detail = "failed", str(error)
    except ConnectionRefusedError:
        state, detail = "failed", "服务未监听，请检查是否已启动"
    except (TimeoutError, subprocess.TimeoutExpired):
        state, detail = "failed", "请求超时"
    except (KeyError, ValueError, OSError, subprocess.SubprocessError, http.client.HTTPException):
        state, detail = "failed", "暂不可达，请检查配置或网络后重试"
    return {"state":state, "detail":detail, "ms":round((time.monotonic()-start)*1000)}


def check(config_path, lan_url=None):
    path = Path(config_path)
    config = json.loads(load(path))
    def lan():
        host = pair_host(config, path, lan_url)
        if not host:
            return "off", "当前仅本机可用"
        try:
            ipaddress.IPv4Address(host)
        except ValueError:
            return "unknown", "此配对地址需从手机验证"
        read_gateway(config, path, host)
        return "ok", "从电脑已读到会话目录"
    bridge_dir = path.parent / "codex-desktop"
    if not config.get("codexNativeDesktop") and (bridge_dir / "setup.json").is_file():
        config = {**config, "codexNativeDesktop": {"controlFile": str(bridge_dir / "bridge-ready.json"),
                                                   "tokenFile": str(bridge_dir / "bridge.auth")}}
    probes = {"gateway":lambda:read_gateway(config, path, "127.0.0.1"), "lan":lan,
              "bridge":lambda:read_bridge(config),
              "tailscale":read_tailnet if int(config.get("port", 8899)) == 8899 else lambda:("off","未配置此网关的私网入口")}
    with ThreadPoolExecutor(max_workers=len(probes)) as pool:
        jobs = {k:pool.submit(timed, fn) for k,fn in probes.items()}
        result = {"testedAt":datetime.now().astimezone().isoformat(timespec="seconds"),
                **{k:job.result() for k,job in jobs.items()}, "phone":"unverified"}
    if result["bridge"]["state"] == "ok" and not result["gateway"].get("nativeControl"):
        result["bridge"].update(state="failed", detail="Codex 后台已应答，网关尚未连上桌面桥")
    return result


NAMES = {"gateway":"本机网关", "lan":"局域网", "bridge":"Codex 桌面桥", "tailscale":"Tailscale"}


def lines(result):
    yield f"连接自测　{result['testedAt']}"
    for key, name in NAMES.items():
        row = result[key]
        ready = "在线 " if key == "gateway" and row["state"] == "ok" else ""
        yield f"{name}：{ready}{row['detail']}" + (f"（{row['ms']} ms）" if row["state"] == "ok" else "")
    yield "手机实连　以手机「连接」页的验证结果为准"


def save(path, result):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", dir=path.parent, encoding="utf-8", delete=False) as out:
        tmp = Path(out.name)
        json.dump(result, out, ensure_ascii=False, indent=2)
    try:
        tmp.replace(path)
    finally:
        tmp.unlink(missing_ok=True)


def diagnose(config_path, lan_url=None, notify=False):
    result = check(config_path, lan_url)
    cfg = json.loads(load(config_path))
    save(Path(config_path).parent / cfg.get("runtimeDirectory", "gateway-runtime") / "last-connectivity.json", result)
    if notify:
        import runpy
        notice = runpy.run_path(str(Path(__file__).with_name("connectivity_notice.py")))
        notice["show"](result, NAMES)
    return result


if __name__ == "__main__":
    import argparse
    import runpy
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", type=Path)
    parser.add_argument("--notify", action="store_true")
    args = parser.parse_args()
    path = args.config or runpy.run_path(str(Path(__file__).resolve().parents[2] / "service.py"))["CONFIG"]
    if not path.is_file():
        parser.exit(1, "尚未配置网关，请双击 SETUP.cmd。\n")
    print("\n".join(lines(diagnose(path, notify=args.notify))))
