"""Unit tests for RuntimeBusClient covering frozen RB-1 ~ RB-9 and legacy gateway fallback."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from threading import Thread
import unittest
from urllib.error import HTTPError

from apm.executors.runtime_bus_client import RuntimeBusClient


class _MockBusState:
    def __init__(self, *, v1_enabled=True):
        self.v1_enabled = v1_enabled
        self.calls = []
        self.created_ops = {}
        self.telemetry_etag = '"rev-abc123"'
        self.tokens = 12345


def _start_mock_server(state: _MockBusState):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def _send(self, code, payload=None, headers=None):
            raw = b"" if payload is None else json.dumps(payload).encode("utf-8")
            self.send_response(code)
            if payload is not None:
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
            for k, v in (headers or {}).items():
                self.send_header(k, v)
            self.end_headers()
            if raw:
                self.wfile.write(raw)

        def do_GET(self):
            state.calls.append(("GET", self.path, self.headers.get("Authorization"), self.headers.get("If-None-Match")))
            if self.path.startswith("/api/runtime/v1/") and not state.v1_enabled:
                return self._send(404, {"ok": False, "error": "NOT_FOUND"})
            if self.path == "/api/runtime/v1/platforms":
                return self._send(200, {"ok": True, "platforms": [{"id": "alpha", "label": "Alpha", "ready": True, "capabilities": {"canCreate": True}}]})
            if self.path == "/api/health":
                return self._send(200, {"ok": True, "adapters": {"alpha": {"ready": True, "detail": "ok"}}})
            if self.path in {"/api/runtime/v1/sessions/alpha%3As1", "/api/agents/sessions/alpha%3As1"}:
                if not state.v1_enabled:
                    return self._send(404, {"ok": False})
                return self._send(200, {"ok": True, "session": {"sessionKey": "alpha:s1", "platform": "alpha", "status": "idle"}})
            if self.path == "/api/runtime/v1/sessions/alpha%3As1/status":
                return self._send(200, {"ok": True, "sessionKey": "alpha:s1", "status": "running", "waitReason": "approval", "pendingApproval": {"title": "Approve tool"}})
            if self.path == "/api/agents/sessions/alpha%3As1/status":
                return self._send(404, {"ok": False})
            if self.path == "/api/agents/sessions/alpha%3As1/messages?limit=1":
                return self._send(200, {"ok": True, "session": {"id": "alpha:s1", "status": "running"}, "progress": {"status": "running", "waitReason": "tool", "lastEventAt": "2026-11-26T00:00:00Z"}})
            if "telemetry" in self.path:
                if self.headers.get("If-None-Match") == state.telemetry_etag:
                    return self._send(304)
                return self._send(200, {"ok": True, "overview": {"totals": {"totalTokens": state.tokens}}}, headers={"ETag": state.telemetry_etag})
            if self.path.endswith("/operations/op-1"):
                return self._send(200, {"ok": True, "operationId": "op-1", "sessionId": "alpha:s1", "receiptState": "completed"})
            if self.path.startswith("/api/runtime/v1/sessions?") or self.path.startswith("/api/agents/sessions?"):
                return self._send(200, {"ok": True, "sessions": [{"id": "alpha:s1", "platform": "alpha", "title": "Session One"}]})
            return self._send(404, {"ok": False})

        def do_POST(self):
            length = int(self.headers.get("Content-Length", "0"))
            body = json.loads(self.rfile.read(length)) if length else {}
            state.calls.append(("POST", self.path, body))
            if self.path.startswith("/api/runtime/v1/") and not state.v1_enabled:
                return self._send(404, {"ok": False})
            if self.path in {"/api/runtime/v1/sessions", "/api/agents/sessions"}:
                op = body.get("operationId")
                if op in state.created_ops:
                    if state.created_ops[op] != body:
                        return self._send(409, {"ok": False, "error": "OP_CONFLICT"})
                    return self._send(200, {"ok": True, "replayed": True, "session": {"sessionKey": "alpha:s1", "id": "alpha:s1"}})
                state.created_ops[op] = body
                return self._send(201, {"ok": True, "session": {"sessionKey": "alpha:s1", "id": "alpha:s1"}})
            if self.path.endswith("/messages"):
                return self._send(202, {"ok": True, "operationId": body["operationId"], "sessionId": "alpha:s1", "receiptState": "queued"})
            if self.path.endswith("/steer"):
                return self._send(202, {"ok": True, "operationId": body["operationId"], "receiptState": "applied", "turnId": "t-1"})
            if self.path.endswith("/interrupt") or self.path.endswith("/stop"):
                return self._send(200, {"ok": True, "sessionKey": "alpha:s1", "effective": "native_interrupt", "clearedQueueCount": 1})
            if self.path.endswith("/archive"):
                return self._send(200, {"ok": True, "archived": True})
            return self._send(404, {"ok": False})

        def do_PATCH(self):
            length = int(self.headers.get("Content-Length", "0"))
            body = json.loads(self.rfile.read(length)) if length else {}
            state.calls.append(("PATCH", self.path, body))
            if self.path.startswith("/api/runtime/v1/") and not state.v1_enabled:
                return self._send(404, {"ok": False})
            return self._send(200, {"ok": True, "current": body})

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, thread


class RuntimeBusClientTests(unittest.TestCase):
    def test_v1_contract_rb1_through_rb9_and_etag_304(self):
        state = _MockBusState(v1_enabled=True)
        server, thread = _start_mock_server(state)
        self.addCleanup(server.server_close)
        self.addCleanup(thread.join, 5)
        self.addCleanup(server.shutdown)

        bus = RuntimeBusClient(base_url=f"http://127.0.0.1:{server.server_port}", auth_token="secret-rt")
        # RB-1
        plats = bus.platforms()
        self.assertEqual(plats[0]["id"], "alpha")
        self.assertTrue(plats[0]["capabilities"]["canCreate"])
        # RB-2 idempotency + conflict
        first = bus.create_session(operation_id="create-op-1", platform="alpha", cwd="/tmp/wt", initial_message="hi")
        self.assertEqual(first["session"]["sessionKey"], "alpha:s1")
        replay = bus.create_session(operation_id="create-op-1", platform="alpha", cwd="/tmp/wt", initial_message="hi")
        self.assertTrue(replay["replayed"])
        with self.assertRaises(HTTPError) as err:
            bus.create_session(operation_id="create-op-1", platform="alpha", cwd="/tmp/other", initial_message="diff")
        self.assertEqual(err.exception.code, 409)
        err.exception.close()
        # RB-3
        self.assertEqual(len(bus.list_sessions()), 1)
        self.assertEqual(bus.get_session("alpha:s1")["sessionKey"], "alpha:s1")
        # RB-4 & RB-5
        self.assertEqual(bus.send_message("alpha:s1", operation_id="op-msg-1", text="hello")["receiptState"], "queued")
        self.assertEqual(bus.steer("alpha:s1", operation_id="op-steer-1", text="adjust")["turnId"], "t-1")
        # RB-6
        self.assertEqual(bus.interrupt("alpha:s1", operation_id="op-stop-1", mode="emergency_stop")["effective"], "native_interrupt")
        # RB-7
        self.assertEqual(bus.get_operation("op-1")["receiptState"], "completed")
        # RB-8
        st = bus.get_status("alpha:s1")
        self.assertEqual(st["waitReason"], "approval")
        # RB-9 telemetry ETag 304 + model + archive
        telem, etag = bus.get_telemetry("alpha:s1")
        self.assertEqual(telem["overview"]["totals"]["totalTokens"], 12345)
        self.assertEqual(etag, '"rev-abc123"')
        cached, etag2 = bus.get_telemetry("alpha:s1", if_none_match=etag)
        self.assertIsNone(cached)
        self.assertEqual(etag2, etag)
        self.assertTrue(bus.update_model("alpha:s1", {"modelId": "fast-tier"})["ok"])
        self.assertTrue(bus.archive_session("alpha:s1")["archived"])

    def test_agent_bus_url_runtime_token_and_canonical_revision(self):
        import tempfile
        from pathlib import Path

        state = _MockBusState(v1_enabled=True)
        server, thread = _start_mock_server(state)
        self.addCleanup(server.server_close)
        self.addCleanup(thread.join, 5)
        self.addCleanup(server.shutdown)

        with tempfile.TemporaryDirectory() as tmp:
            cfg_bus = Path(tmp) / "gw-split.json"
            cfg_bus.write_text(
                json.dumps({
                    "host": "127.0.0.1",
                    "port": 9999,
                    "agentBusUrl": f"http://127.0.0.1:{server.server_port}",
                    "runtimeToken": "rt-secret-69",
                    "appKey": "mobile-key-ignored",
                }),
                encoding="utf-8",
            )
            bus = RuntimeBusClient.from_config_file(cfg_bus)
            self.assertEqual(bus.base_url, f"http://127.0.0.1:{server.server_port}")
            self.assertEqual(bus.auth_token, "rt-secret-69")
            self.assertEqual(bus.platforms()[0]["id"], "alpha")
            self.assertEqual(state.calls[-1][2], "Bearer rt-secret-69")

            # Fallback to host:port when agentBusUrl absent
            cfg_fb = Path(tmp) / "gw-fallback.json"
            cfg_fb.write_text(json.dumps({"host": "127.0.0.1", "port": server.server_port, "appKey": "fallback-key"}), encoding="utf-8")
            bus_fb = RuntimeBusClient.from_config_file(cfg_fb)
            self.assertEqual(bus_fb.base_url, f"http://127.0.0.1:{server.server_port}")
            self.assertEqual(bus_fb.auth_token, "fallback-key")


            # Loopback normalization when gateway host is 0.0.0.0 or blank
            cfg_wildcard = Path(tmp) / "gw-wildcard.json"
            cfg_wildcard.write_text(json.dumps({"host": "0.0.0.0", "port": server.server_port, "appKey": "wild-key"}), encoding="utf-8")
            self.assertEqual(RuntimeBusClient.from_config_file(cfg_wildcard).base_url, f"http://127.0.0.1:{server.server_port}")

            cfg_blank = Path(tmp) / "gw-blank.json"
            cfg_blank.write_text(json.dumps({"host": "", "port": server.server_port, "appKey": "blank-key"}), encoding="utf-8")
            self.assertEqual(RuntimeBusClient.from_config_file(cfg_blank).base_url, f"http://127.0.0.1:{server.server_port}")

            # Canonical PATCH sends `revision` (never `expectedRevision`), preserving int type
            bus.update_model("alpha:s1", model_id="m2", expected_revision=4)
            patch_body = state.calls[-1][2]
            self.assertEqual(patch_body["revision"], 4)
            self.assertNotIn("expectedRevision", patch_body)


if __name__ == "__main__":
    unittest.main()
