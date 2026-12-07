"""Open the isolated local workbench, reusing its authenticated local service."""
import argparse
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import time
import uuid
import webbrowser

PKG_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(PKG_ROOT))
from apm.manage import call


def main():
    default_root = os.environ.get("APM_LEDGER_ROOT", str(PKG_ROOT / "var" / "ledger"))
    parser = argparse.ArgumentParser(description="打开本地 APM 独立工作台")
    parser.add_argument("--root", default=default_root)
    parser.add_argument("--port", type=int, default=int(os.environ.get("APM_PORT", "8766")))
    parser.add_argument("--no-browser", action="store_true")
    args = parser.parse_args()
    root = Path(args.root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    connection = root / "connection.json"

    def ready():
        try:
            config = json.loads(connection.read_text(encoding="utf-8"))
            snapshot = call(config, "/api/overview")
            return config if Path(snapshot["root"]).resolve() == root else None
        except (OSError, ValueError, KeyError):
            return None

    config = ready()
    if not config:
        with socket.socket() as probe:
            probe.settimeout(0.3)
            if probe.connect_ex(("127.0.0.1", args.port)) == 0:
                raise SystemExit(f"Port {args.port} is already in use; pass --port or stop the existing service.")
        logroot = root / "service-launches"
        logroot.mkdir(parents=True, exist_ok=True)
        label = uuid.uuid4().hex
        with (logroot / f"{label}.stdout.log").open("wb") as out, (logroot / f"{label}.stderr.log").open("wb") as err:
            process = subprocess.Popen(
                [sys.executable, "-B", "-m", "apm.service", "--root", str(root), "--port", str(args.port)],
                cwd=PKG_ROOT,
                stdout=out,
                stderr=err,
                creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
            )
        (logroot / f"{label}.json").write_text(
            json.dumps({"pid": process.pid, "root": str(root), "port": args.port}),
            encoding="utf-8",
        )
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            config = ready()
            if config:
                break
            if process.poll() is not None:
                raise SystemExit(f"Service exited unexpectedly; check logs in {logroot}")
            time.sleep(0.2)
        if not config:
            raise SystemExit(f"Timed out waiting for APM service; check logs in {logroot}")

    if not args.no_browser:
        webbrowser.open(config["url"] + "/#token=" + config["token"])
    print(f"APM workbench ready: http://127.0.0.1:{args.port}/")


if __name__ == "__main__":
    main()
