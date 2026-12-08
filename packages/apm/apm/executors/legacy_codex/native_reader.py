"""Read exact registered native tool items over the installed Codex app-server protocol."""

import json
import os
import queue
import shutil
import subprocess
import threading
import time


class NativeReader:
    def __init__(self, executable, log_root):
        log_root.mkdir(parents=True, exist_ok=True)
        self.stderr = (log_root / "native-reader.stderr").open("ab")
        try:
            self.process = subprocess.Popen(
                [executable, "app-server", "--stdio"],
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=self.stderr,
                text=True,
                encoding="utf-8",
                errors="replace",
                creationflags=0x08000000 if os.name == "nt" else 0,
            )
        except OSError:
            self.stderr.close()
            raise
        self.results = queue.Queue()
        self.sequence = 0
        self.reader = threading.Thread(target=self._read, daemon=True)
        self.reader.start()
        self.request(
            "initialize",
            {"clientInfo": {"name": "apm_registered_tool_reader", "version": "1"}, "capabilities": {"experimentalApi": True}},
        )
        self.send({"method": "initialized", "params": {}})

    def _read(self):
        for line in self.process.stdout:
            try:
                value = json.loads(line)
            except ValueError:
                continue
            if "id" in value and "method" not in value:
                self.results.put(value)
            elif "id" in value and "method" in value:
                self.send({"id": value["id"], "error": {"code": -32601, "message": "Read-only registered item client"}})
        self.results.put(None)

    def send(self, value):
        self.process.stdin.write(json.dumps(value, ensure_ascii=False) + "\n")
        self.process.stdin.flush()

    def request(self, method, params):
        self.sequence += 1
        self.send({"id": self.sequence, "method": method, "params": params})
        deadline = time.monotonic() + 5
        while True:
            value = self.results.get(timeout=max(0.01, deadline - time.monotonic()))
            if value is None:
                raise OSError("Native reader closed")
            if value.get("id") == self.sequence:
                if "error" in value:
                    raise ValueError(json.dumps(value["error"], ensure_ascii=False))
                return value["result"]
            if time.monotonic() >= deadline:
                raise queue.Empty()

    def close(self):
        try:
            self.process.stdin.close()
        except OSError:
            pass
        try:
            self.process.wait(timeout=4)
        except subprocess.TimeoutExpired:
            self.process.terminate()
            self.process.wait(timeout=4)
        self.stderr.close()


def open_legacy_reader(policy, log_root):
    exe = policy.get("codex_cli") if policy.get("native_reader") else None
    if exe and (os.path.isfile(exe) or shutil.which(exe)):
        return NativeReader(exe, log_root)
    return None
