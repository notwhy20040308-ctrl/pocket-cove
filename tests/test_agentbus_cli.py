"""Real behavioral tests for gateway/tools/runtime_bus_client.py, agentbus_cli.py, and AGENTBUS.cmd."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import unittest
from urllib.parse import parse_qs, unquote, urlparse

REPO_ROOT = Path(__file__).resolve().parents[1]
TOOLS_DIR = REPO_ROOT / "gateway" / "tools"
CLI_SCRIPT = TOOLS_DIR / "agentbus_cli.py"
CLIENT_SCRIPT = TOOLS_DIR / "runtime_bus_client.py"
CMD_LAUNCHER = REPO_ROOT / "AGENTBUS.cmd"

if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

from runtime_bus_client import RuntimeBusClient  # noqa: E402


class _MockAgentBus:
    def __init__(self, expected_token: str):
        self.expected_token = expected_token
        self.requests: list[dict] = []
        self.operations: dict[str, list[dict]] = {}
        self.pending_operations: list[dict] = [
            {
                "id": "op-q-1001",
                "operationId": "op-q-1001",
                "reference": "P-Q1",
                "receiptState": "queued",
                "requestedMode": "queue",
                "canCancel": True,
                "canPromote": True,
                "text": "Queued task one",
            },
            {
                "id": "op-q-1002",
                "operationId": "op-q-1002",
                "reference": "P-Q2",
                "receiptState": "queued",
                "requestedMode": "queue",
                "canCancel": True,
                "canPromote": False,
                "text": "Queued task two",
            },
        ]
        self.by_ref: dict[str, dict] = {
            "P-Q1": {"operationId": "op-q-1001", "sessionId": "codex:sess-1", "reference": "P-Q1", "receiptState": "queued"},
            "P-Q2": {"operationId": "op-q-1002", "sessionId": "codex:sess-1", "reference": "P-Q2", "receiptState": "queued"},
        }
        self.fail_steer_with_409 = False
        self.server_atomic_fallback = False
        self.full_text_by_op: dict[str, str] = {}
        parent = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, format, *args):
                return

            def _send(self, status: int, payload: dict):
                raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def _handle(self, method: str):
                length = int(self.headers.get("Content-Length") or "0")
                raw_body = self.rfile.read(length).decode("utf-8") if length > 0 else ""
                parsed_body = json.loads(raw_body) if raw_body.strip() else None
                parsed = urlparse(self.path)
                parent.requests.append({
                    "method": method,
                    "path": parsed.path,
                    "query": parse_qs(parsed.query),
                    "auth": self.headers.get("Authorization"),
                    "body": parsed_body,
                })

                if self.headers.get("Authorization") != f"Bearer {parent.expected_token}":
                    return self._send(401, {"ok": False, "error": "RUNTIME_AUTH_REQUIRED", "message": "Invalid runtimeToken"})

                path = parsed.path
                if method == "GET" and path == "/api/runtime/v1/health":
                    return self._send(200, {
                        "ok": True,
                        "app": "agent-pocket-gateway",
                        "version": "0.1.0-test",
                        "gatewayId": "gw-test-01",
                    })
                if method == "GET" and path == "/api/runtime/v1/platforms":
                    return self._send(200, {
                        "ok": True,
                        "platforms": [
                            {"id": "codex", "label": "Codex", "ready": True, "capabilities": {"canCreate": True, "canSteer": True}},
                        ],
                    })
                if method == "GET" and path == "/api/runtime/v1/sessions":
                    return self._send(200, {
                        "ok": True,
                        "sessions": [
                            {"id": "codex:sess-1", "sessionKey": "codex:sess-1", "status": "idle", "title": "Primary Session"},
                        ],
                    })
                if method == "POST" and path == "/api/runtime/v1/sessions":
                    return self._send(201, {
                        "ok": True,
                        "operationId": parsed_body["operationId"],
                        "session": {
                            "id": f"{parsed_body['platform']}:created-1",
                            "sessionKey": f"{parsed_body['platform']}:created-1",
                            "cwd": parsed_body["cwd"],
                            "title": parsed_body.get("title") or "Untitled",
                        },
                    })
                if method == "GET" and path == "/api/runtime/v1/sessions/codex%3Asess-1":
                    return self._send(200, {
                        "ok": True,
                        "session": {"id": "codex:sess-1", "sessionKey": "codex:sess-1", "status": "running", "title": "Primary Session"},
                    })
                if method == "GET" and path == "/api/runtime/v1/sessions/codex%3Asess-1/messages":
                    return self._send(200, {
                        "ok": True,
                        "messages": [{"id": "m1", "role": "assistant", "text": "Hello from AgentBus"}],
                        "nextBefore": None,
                    })
                if method == "GET" and path == "/api/runtime/v1/sessions/codex%3Asess-1/status":
                    full_q = parse_qs(parsed.query).get("fullQueueText") == ["1"]
                    items = []
                    for item in parent.pending_operations:
                        copy = dict(item)
                        if full_q and item["operationId"] in parent.full_text_by_op:
                            copy["text"] = parent.full_text_by_op[item["operationId"]]
                            copy.pop("textTruncated", None)
                        items.append(copy)
                    return self._send(200, {
                        "ok": True,
                        "sessionKey": "codex:sess-1",
                        "status": "running",
                        "currentTurnId": "turn-1",
                        "writable": True,
                        "pendingOperations": items,
                    })
                if method == "GET" and path == "/api/runtime/v1/sessions/codex%3Asess-1/operations":
                    return self._send(200, {
                        "ok": True,
                        "operations": [
                            {"operationId": "op-q-1001", "reference": "P-Q1", "receiptState": "queued", "queueDisposition": "queued"},
                        ],
                    })
                if method == "POST" and path == "/api/runtime/v1/sessions/codex%3Asess-1/messages":
                    qa = parsed_body.get("queueAction") if isinstance(parsed_body, dict) else None
                    if isinstance(qa, dict):
                        outer = parsed_body.get("operationId")
                        target = qa.get("operationId")
                        act = qa.get("action")
                        if not outer or not target or outer == target or act not in {"promote", "cancel", "skip", "check"}:
                            return self._send(422, {"ok": False, "error": "INVALID_QUEUE_ACTION"})
                        matched = next((x for x in parent.pending_operations if x["operationId"] == target), None)
                        ref = matched["reference"] if matched else "P-Q1"
                        if act in {"cancel", "promote", "skip"}:
                            parent.pending_operations = [x for x in parent.pending_operations if x["operationId"] != target]
                        if act == "promote":
                            return self._send(200, {
                                "ok": True,
                                "operation": {"operationId": target, "reference": ref, "receiptState": "rejected", "queueDisposition": "promoted"},
                                "promoted": {"operationId": f"{target}-now", "receiptState": "applied"},
                                "recalledInput": {"text": matched["text"] if matched else "Queued task", "attachmentIds": []},
                            })
                        if act == "cancel":
                            return self._send(200, {
                                "ok": True,
                                "operation": {"operationId": target, "reference": ref, "receiptState": "rejected", "queueDisposition": "cancelled"},
                                "recalledInput": {"text": matched["text"] if matched else "Queued task", "attachmentIds": []},
                            })
                        return self._send(200, {
                            "ok": True,
                            "operation": {"operationId": target, "reference": ref, "receiptState": "queued", "queueDisposition": act},
                        })
                    return self._send(202, {
                        "ok": True,
                        "operationId": parsed_body["operationId"],
                        "sessionKey": "codex:sess-1",
                        "receiptState": "queued",
                    })
                if method == "POST" and path == "/api/runtime/v1/sessions/codex%3Asess-1/steer":
                    if parent.server_atomic_fallback and parsed_body.get("fallbackToQueue") is True:
                        return self._send(202, {
                            "ok": True,
                            "operationId": parsed_body["operationId"],
                            "sessionKey": "codex:sess-1",
                            "requestedMode": "steer",
                            "effectiveMode": "queue",
                            "fallbackReason": "STEER_UNAVAILABLE",
                            "receiptState": "accepted",
                        })
                    if parent.fail_steer_with_409:
                        return self._send(409, {"ok": False, "error": "STEER_UNAVAILABLE", "message": "turn idle"})
                    return self._send(202, {
                        "ok": True,
                        "operationId": parsed_body["operationId"],
                        "sessionKey": "codex:sess-1",
                        "receiptState": "applied",
                    })
                if method == "POST" and path in {
                    "/api/runtime/v1/sessions/codex%3Asess-1/interrupt",
                    "/api/runtime/v1/sessions/codex%3Asess-1/stop",
                }:
                    return self._send(200, {
                        "ok": True,
                        "operationId": parsed_body["operationId"],
                        "sessionKey": "codex:sess-1",
                        "stopped": True,
                        "effective": "turn_interrupted" if path.endswith("/interrupt") else "emergency_stopped",
                    })
                if method == "GET" and path.startswith("/api/runtime/v1/operations/by-ref/"):
                    ref = unquote(path.rsplit("/", 1)[-1])
                    found = parent.by_ref.get(ref)
                    if not found:
                        return self._send(404, {"ok": False, "error": "OPERATION_NOT_FOUND"})
                    out = {"ok": True, **found}
                    if parse_qs(parsed.query).get("includeText") == ["1"] and found["operationId"] in parent.full_text_by_op:
                        out["text"] = parent.full_text_by_op[found["operationId"]]
                    return self._send(200, out)
                if method == "GET" and path.startswith("/api/runtime/v1/operations/"):
                    op_id = unquote(path.rsplit("/", 1)[-1])
                    seq = parent.operations.get(op_id)
                    if not seq:
                        return self._send(404, {"ok": False, "error": "OPERATION_NOT_FOUND"})
                    item = dict(seq.pop(0) if len(seq) > 1 else seq[0])
                    if parse_qs(parsed.query).get("includeText") == ["1"] and op_id in parent.full_text_by_op:
                        item["text"] = parent.full_text_by_op[op_id]
                    return self._send(200, item)
                return self._send(404, {"ok": False, "error": "NOT_FOUND"})

            def do_GET(self):
                self._handle("GET")

            def do_POST(self):
                self._handle("POST")

            def do_PATCH(self):
                self._handle("PATCH")

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.server.server_address[1]
        self.url = f"http://127.0.0.1:{self.port}"
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    def start(self):
        self.thread.start()
        return self

    def close(self):
        self.server.shutdown()
        self.server.server_close()


class TestAgentBusCli(unittest.TestCase):
    def setUp(self):
        self.token = "runtime-secret-token-123456"
        self.bus = _MockAgentBus(self.token).start()
        self.addCleanup(self.bus.close)
        self.tmpdir = tempfile.TemporaryDirectory(prefix="agentbus-cli-test-")
        self.addCleanup(self.tmpdir.cleanup)
        self.config_file = Path(self.tmpdir.name) / "gateway.json"
        self.config_file.write_text(
            json.dumps({
                "host": "127.0.0.1",
                "port": 8899,
                "agentBusUrl": self.bus.url,
                "appKey": "should-never-be-sent-to-agentbus",
                "runtimeToken": self.token,
            }),
            encoding="utf-8",
        )

    def _run_cli(self, *args: str, env_overrides: dict[str, str] | None = None) -> subprocess.CompletedProcess:
        env = {k: v for k, v in os.environ.items() if k not in {
            "AGENTBUS_URL", "AGENTBUS_TOKEN", "AGENTBUS_CONFIG", "AGENT_POCKET_CONFIG",
        }}
        if env_overrides:
            env.update(env_overrides)
        return subprocess.run(
            [sys.executable, "-B", "-X", "utf8", str(CLI_SCRIPT), *args],
            capture_output=True,
            text=True,
            encoding="utf-8",
            env=env,
            timeout=15,
        )

    def test_zero_apm_and_zero_hardcoded_user_paths(self):
        for file_path in (CLIENT_SCRIPT, CLI_SCRIPT, CMD_LAUNCHER):
            source = file_path.read_text(encoding="utf-8")
            self.assertNotIn("D:/" + "AI/Data", source, f"Hardcoded personal path found in {file_path}")
            self.assertNotIn("AIProjectManager", source, f"APM reference found in {file_path}")
            self.assertNotIn("sqlite3", source, f"SQLite dependency found in {file_path}")

    def test_config_prefers_agentbus_url_and_runtime_token(self):
        client = RuntimeBusClient.from_config_file(self.config_file)
        self.assertEqual(client.base_url, self.bus.url)
        self.assertEqual(client.auth_token, self.token)
        health = client.health()
        self.assertEqual(health["gatewayId"], "gw-test-01")
        self.assertEqual(self.bus.requests[-1]["auth"], f"Bearer {self.token}")

    def test_subprocess_auth_failure_and_env_resolution(self):
        bad = self._run_cli(
            "health",
            env_overrides={"AGENTBUS_URL": self.bus.url, "AGENTBUS_TOKEN": "wrong-token"},
        )
        self.assertEqual(bad.returncode, 2)
        err = json.loads(bad.stderr)
        self.assertEqual(err["ok"], False)
        self.assertEqual(err["http_status"], 401)
        self.assertEqual(err["error"], "RUNTIME_AUTH_REQUIRED")

        good_env = self._run_cli(
            "health",
            env_overrides={"AGENT_POCKET_CONFIG": str(self.config_file)},
        )
        self.assertEqual(good_env.returncode, 0, good_env.stderr)
        out = json.loads(good_env.stdout)
        self.assertEqual(out["ok"], True)
        self.assertEqual(out["action"], "health")
        self.assertEqual(out["gatewayId"], "gw-test-01")

    def test_subprocess_sessions_session_messages_create_send_interrupt_and_wait(self):
        cfg_args = ("--config", str(self.config_file))

        # platforms + sessions + session + messages
        res_plat = self._run_cli(*cfg_args, "platforms")
        self.assertEqual(res_plat.returncode, 0, res_plat.stderr)
        self.assertEqual(json.loads(res_plat.stdout)["platforms"][0]["id"], "codex")

        res_sessions = self._run_cli(*cfg_args, "sessions", "--platform", "codex", "--include-subagents", "--parent", "codex:root-1")
        self.assertEqual(res_sessions.returncode, 0, res_sessions.stderr)
        self.assertEqual(json.loads(res_sessions.stdout)["total"], 1)
        self.assertEqual(self.bus.requests[-1]["query"]["includeSubagents"], ["true"])
        self.assertEqual(self.bus.requests[-1]["query"]["parentSessionId"], ["codex:root-1"])

        res_one = self._run_cli(*cfg_args, "session", "codex:sess-1")
        self.assertEqual(res_one.returncode, 0, res_one.stderr)
        self.assertEqual(json.loads(res_one.stdout)["session"]["status"], "running")

        res_msgs = self._run_cli(*cfg_args, "messages", "codex:sess-1", "--limit", "5")
        self.assertEqual(res_msgs.returncode, 0, res_msgs.stderr)
        self.assertEqual(json.loads(res_msgs.stdout)["messages"][0]["text"], "Hello from AgentBus")

        # create with explicit operationId
        res_create = self._run_cli(
            *cfg_args, "create", "--platform", "codex", "--cwd", "/workspace/demo",
            "--title", "New", "Worker", "--operation", "op-create-001",
        )
        self.assertEqual(res_create.returncode, 0, res_create.stderr)
        created = json.loads(res_create.stdout)
        self.assertEqual(created["operationId"], "op-create-001")
        self.assertEqual(created["session"]["sessionKey"], "codex:created-1")

        # send with explicit operationId
        res_send = self._run_cli(
            *cfg_args, "send", "codex:sess-1", "--text", "Run", "tests", "--operation", "op-send-001",
        )
        self.assertEqual(res_send.returncode, 0, res_send.stderr)
        sent = json.loads(res_send.stdout)
        self.assertEqual(sent["operationId"], "op-send-001")
        self.assertEqual(sent["receiptState"], "queued")
        self.assertEqual(self.bus.requests[-1]["body"]["text"], "Run tests")

        # server-side atomic steer fallback under SAME original operationId (unpinned steer compatible)
        self.bus.server_atomic_fallback = True
        res_fallback = self._run_cli(
            *cfg_args, "send", "codex:sess-1", "-m", "Follow up", "--mode", "steer",
            "--fallback-queue", "--operation", "op-steer-002",
        )
        self.assertEqual(res_fallback.returncode, 0, res_fallback.stderr)
        fb = json.loads(res_fallback.stdout)
        self.assertEqual(fb["operationId"], "op-steer-002")
        self.assertEqual(fb["effective_mode"], "queue")
        self.assertEqual(fb["fallback_reason"], "STEER_UNAVAILABLE")
        self.assertEqual(self.bus.requests[-1]["body"]["fallbackToQueue"], True)

        # old gateway silently ignoring fallbackToQueue returns 409; client MUST NOT mutate operationId to :queue
        self.bus.server_atomic_fallback = False
        self.bus.fail_steer_with_409 = True
        before_count = len(self.bus.requests)
        res_old_gw = self._run_cli(
            *cfg_args, "send", "codex:sess-1", "-m", "Old gateway test", "--mode", "steer",
            "--fallback-queue", "--operation", "op-steer-003",
        )
        self.assertEqual(res_old_gw.returncode, 2)
        self.assertEqual(len(self.bus.requests), before_count + 1)
        self.assertEqual(self.bus.requests[-1]["body"]["operationId"], "op-steer-003")
        self.bus.fail_steer_with_409 = False

        # --text-file, queue list --full, and queue read --ref/--op
        msg_file = Path(self.tmpdir.name) / "long-msg.txt"
        long_text = "超长完整回执正文：" + ("甲" * 900) + "TAIL-END"
        msg_file.write_text(long_text, encoding="utf-8")
        res_tf = self._run_cli(*cfg_args, "send", "codex:sess-1", "--text-file", str(msg_file), "--operation", "op-textfile-001")
        self.assertEqual(res_tf.returncode, 0, res_tf.stderr)
        self.assertEqual(self.bus.requests[-1]["body"]["text"], long_text)

        self.bus.full_text_by_op["op-q-1001"] = long_text
        res_full = self._run_cli(*cfg_args, "queue", "codex:sess-1", "list", "--full")
        self.assertEqual(res_full.returncode, 0, res_full.stderr)
        full_data = json.loads(res_full.stdout)
        self.assertEqual(full_data["pendingOperations"][0]["text"], long_text)
        self.assertEqual(self.bus.requests[-1]["query"].get("fullQueueText"), ["1"])

        res_read = self._run_cli(*cfg_args, "queue", "codex:sess-1", "read", "--ref", "P-Q1")
        self.assertEqual(res_read.returncode, 0, res_read.stderr)
        read_data = json.loads(res_read.stdout)
        self.assertEqual(read_data["operation"]["text"], long_text)
        self.assertEqual(self.bus.requests[-1]["query"].get("includeText"), ["1"])

        # interrupt (turn + emergency_stop)
        res_intr = self._run_cli(
            *cfg_args, "interrupt", "codex:sess-1", "--operation", "op-intr-001", "--reason", "user", "stop",
        )
        self.assertEqual(res_intr.returncode, 0, res_intr.stderr)
        intr = json.loads(res_intr.stdout)
        self.assertEqual(intr["effective"], "turn_interrupted")
        self.assertEqual(self.bus.requests[-1]["body"]["clearQueue"], True)
        self.assertEqual(self.bus.requests[-1]["body"]["reason"], "user stop")

        res_stop = self._run_cli(
            *cfg_args, "interrupt", "codex:sess-1", "--mode", "emergency_stop", "--keep-queue", "--operation", "op-stop-001",
        )
        self.assertEqual(res_stop.returncode, 0, res_stop.stderr)
        self.assertEqual(json.loads(res_stop.stdout)["effective"], "emergency_stopped")
        self.assertEqual(self.bus.requests[-1]["path"], "/api/runtime/v1/sessions/codex%3Asess-1/stop")
        self.assertEqual(self.bus.requests[-1]["body"]["clearQueue"], False)

        # wait polls until terminal state
        self.bus.operations["op-wait-001"] = [
            {"operationId": "op-wait-001", "receiptState": "queued"},
            {"operationId": "op-wait-001", "receiptState": "applied"},
        ]
        res_wait = self._run_cli(*cfg_args, "wait", "op-wait-001", "--timeout", "3", "--interval", "0.02")
        self.assertEqual(res_wait.returncode, 0, res_wait.stderr)
        waited = json.loads(res_wait.stdout)
        self.assertEqual(waited["terminal"], True)
        self.assertEqual(waited["receiptState"], "applied")

        # text output mode
        res_text = self._run_cli(*cfg_args, "health", "--text")
        self.assertEqual(res_text.returncode, 0, res_text.stderr)
        self.assertIn("AgentBus OK", res_text.stdout)
        self.assertIn("gw-test-01", res_text.stdout)

    def test_wildcard_bind_host_normalizes_to_loopback(self):
        for bind_host in ("0.0.0.0", "::", "[::]"):
            cfg_path = Path(self.tmpdir.name) / f"wildcard-{bind_host.strip('[]').replace(':', 'v6')}.json"
            cfg_path.write_text(
                json.dumps({"host": bind_host, "agentBusPort": 8898, "runtimeToken": "tok-wild"}),
                encoding="utf-8",
            )
            client = RuntimeBusClient.from_config_file(cfg_path)
            self.assertEqual(client.base_url, "http://127.0.0.1:8898")
            self.assertEqual(client.auth_token, "tok-wild")

    def test_subprocess_queue_list_promote_cancel_and_cancel_all(self):
        cfg_args = ("--config", str(self.config_file))

        res_status = self._run_cli(*cfg_args, "status", "codex:sess-1", "--text")
        self.assertEqual(res_status.returncode, 0, res_status.stderr)
        self.assertIn("queued=2", res_status.stdout)

        res_list = self._run_cli(*cfg_args, "queue", "codex:sess-1", "list", "--include-recent")
        self.assertEqual(res_list.returncode, 0, res_list.stderr)
        listed = json.loads(res_list.stdout)
        self.assertEqual(listed["action"], "queue_list")
        self.assertEqual(listed["total"], 2)
        self.assertEqual(len(listed["recentOperations"]), 1)

        res_promote = self._run_cli(*cfg_args, "queue", "codex:sess-1", "send-now", "--ref", "p-q1", "--text")
        self.assertEqual(res_promote.returncode, 0, res_promote.stderr)
        self.assertIn("action=promote", res_promote.stdout)
        self.assertIn("promotedOp=op-q-1001-now", res_promote.stdout)

        res_cancel_all = self._run_cli(*cfg_args, "queue", "codex:sess-1", "cancel", "--all")
        self.assertEqual(res_cancel_all.returncode, 0, res_cancel_all.stderr)
        cleared = json.loads(res_cancel_all.stdout)
        self.assertTrue(cleared["ok"])
        self.assertEqual(len(cleared["cancelled"]), 1)
        self.assertEqual(cleared["cancelled"][0]["operationId"], "op-q-1002")
        self.assertEqual(len(self.bus.pending_operations), 0)

        res_check = self._run_cli(*cfg_args, "queue", "codex:sess-1", "check", "--ref", "P-Q1")
        self.assertEqual(res_check.returncode, 0, res_check.stderr)
        self.assertEqual(json.loads(res_check.stdout)["queueAction"], "check")


if __name__ == "__main__":
    unittest.main()
