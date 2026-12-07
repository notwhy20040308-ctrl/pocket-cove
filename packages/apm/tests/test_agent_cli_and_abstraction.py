"""Tests for ISS-005: typed ModelSettingsView, dispatch_message multi-mode/fallback/wait, Bearer auth, subagent filters, and standalone AgentBus CLI."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import io
import json
from pathlib import Path
import sys
import tempfile
from threading import Thread
import unittest
from unittest.mock import patch

from apm.api.agent_cli import main as agent_cli_main
from apm.api.cli import main as apm_cli_main
from apm.executors.protocol import ModelSettingsView
from apm.executors.runtime_bus_client import RuntimeBusClient
from apm.executors.swarm_orchestrator import SwarmOrchestrator
from apm.storage.ledger import Runtime


class _MockAgentBusState:
    def __init__(self):
        self.calls = []
        self.model_revision = "rev-7"
        self.current_model = "model-a"
        self.current_thinking = "medium"
        self.session_status = "idle"
        self.current_turn_id = None
        self.steer_reject_code = None
        self.op_polls = {}


def _start_server(state: _MockAgentBusState):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def _send(self, code, payload, headers=None):
            raw = json.dumps(payload).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(raw)))
            for k, v in (headers or {}).items():
                self.send_header(k, v)
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self):
            state.calls.append(("GET", self.path, self.headers.get("Authorization")))
            if self.path == "/api/runtime/v1/platforms":
                return self._send(
                    200,
                    {
                        "ok": True,
                        "platforms": [
                            {
                                "id": "alpha",
                                "label": "Alpha Runner",
                                "ready": True,
                                "capabilities": {"canCreate": True, "canSteer": True, "supportsModelSwitch": True},
                            }
                        ],
                    },
                )
            if self.path.startswith("/api/runtime/v1/sessions?"):
                return self._send(
                    200,
                    {
                        "ok": True,
                        "sessions": [
                            {"id": "alpha:s1", "sessionKey": "alpha:s1", "status": state.session_status, "displayTitle": "Main Session"}
                        ],
                    },
                )
            if self.path == "/api/runtime/v1/sessions/alpha%3As1/model-settings":
                return self._send(
                    200,
                    {
                        "ok": True,
                        "sessionId": "alpha:s1",
                        "scope": "session",
                        "effective": "next_turn",
                        "provider": "alpha",
                        "writable": True,
                        "revision": state.model_revision,
                        "current": {"modelId": state.current_model, "thinking": state.current_thinking},
                        "options": [
                            {"id": "model-a", "label": "Model A", "thinking": [{"value": "low"}, {"value": "high"}]},
                            {"id": "model-b", "label": "Model B", "thinking": [{"value": "high"}, {"value": "max"}]},
                        ],
                    },
                )
            if self.path == "/api/runtime/v1/sessions/alpha%3As1/status":
                return self._send(
                    200,
                    {
                        "ok": True,
                        "sessionKey": "alpha:s1",
                        "status": state.session_status,
                        "currentTurnId": state.current_turn_id,
                        "waitReason": "tool" if state.session_status == "running" else None,
                        "pendingApproval": None,
                    },
                )
            if "/telemetry?" in self.path:
                return self._send(
                    200,
                    {"ok": True, "overview": {"totals": {"totalTokens": 4321}}},
                    headers={"ETag": '"tel-etag-1"'},
                )
            if "/operations/" in self.path:
                op_id = self.path.rsplit("/", 1)[-1]
                count = state.op_polls.get(op_id, 0) + 1
                state.op_polls[op_id] = count
                receipt_state = "applied" if count >= 2 else "queued"
                return self._send(200, {"ok": True, "operationId": op_id, "sessionId": "alpha:s1", "receiptState": receipt_state})
            return self._send(404, {"ok": False, "error": "NOT_FOUND"})

        def do_POST(self):
            length = int(self.headers.get("Content-Length", "0"))
            body = json.loads(self.rfile.read(length)) if length else {}
            state.calls.append(("POST", self.path, body, self.headers.get("Authorization")))
            if self.path == "/api/runtime/v1/sessions":
                return self._send(201, {"ok": True, "session": {"sessionKey": "alpha:spawned-1", "id": "alpha:spawned-1"}})
            if self.path.endswith("/steer"):
                if state.steer_reject_code:
                    return self._send(409, {"ok": False, "reasonCode": state.steer_reject_code, "error": state.steer_reject_code})
                return self._send(
                    202,
                    {"ok": True, "operationId": body["operationId"], "sessionId": "alpha:s1", "receiptState": "applied", "turnId": body.get("expectedTurnId")},
                )
            if self.path.endswith("/messages"):
                return self._send(
                    202,
                    {"ok": True, "operationId": body["operationId"], "sessionId": "alpha:s1", "receiptState": "queued"},
                )
            if self.path.endswith("/interrupt") or self.path.endswith("/stop"):
                return self._send(200, {"ok": True, "sessionKey": "alpha:s1", "effective": "native_interrupt", "clearQueue": body.get("clearQueue")})
            if self.path.endswith("/archive"):
                return self._send(200, {"ok": True, "archived": True})
            return self._send(404, {"ok": False})

        def do_PATCH(self):
            length = int(self.headers.get("Content-Length", "0"))
            body = json.loads(self.rfile.read(length)) if length else {}
            state.calls.append(("PATCH", self.path, body, self.headers.get("Authorization")))
            if body.get("revision") != state.model_revision:
                return self._send(409, {"ok": False, "error": "REVISION_CONFLICT", "expected": state.model_revision})
            if "modelId" in body:
                state.current_model = body["modelId"]
            if "thinking" in body:
                state.current_thinking = body["thinking"]
            state.model_revision = "rev-8"
            return self._send(
                200,
                {"ok": True, "revision": state.model_revision, "current": {"modelId": state.current_model, "thinking": state.current_thinking}},
            )

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, thread


class AgentCliAndAbstractionTests(unittest.TestCase):
    def setUp(self):
        self.state = _MockAgentBusState()
        self.server, self.thread = _start_server(self.state)
        self.base_url = f"http://127.0.0.1:{self.server.server_port}"
        self.tmp = tempfile.TemporaryDirectory()
        self.cfg_path = Path(self.tmp.name) / "gateway.json"
        self.cfg_path.write_text(json.dumps({"baseUrl": self.base_url, "appKey": "tok-bearer-59"}), encoding="utf-8")

    def tearDown(self):
        self.server.shutdown()
        self.thread.join(5)
        self.server.server_close()
        self.tmp.cleanup()

    def test_typed_model_settings_auto_revision_bearer_auth_and_subagent_filters(self):
        bus = RuntimeBusClient.from_config_file(self.cfg_path)
        self.assertEqual(bus.auth_header, "Authorization")
        self.assertEqual(bus.auth_prefix, "Bearer ")

        # list_sessions passes includeSubagents and parentSessionId
        sessions = bus.list_sessions(platform="alpha", limit=10, include_subagents=True, parent_session_id="alpha:root")
        self.assertEqual(len(sessions), 1)
        get_path, auth = self.state.calls[-1][1], self.state.calls[-1][2]
        self.assertEqual(auth, "Bearer tok-bearer-59")
        self.assertIn("includeSubagents=true", get_path)
        self.assertIn("parentSessionId=alpha%3Aroot", get_path)

        # Typed get_model_settings
        view = bus.get_model_settings("alpha:s1")
        self.assertIsInstance(view, ModelSettingsView)
        self.assertEqual(view.model_id, "model-a")
        self.assertEqual(view.thinking, "medium")
        self.assertEqual(view.revision, "rev-7")
        self.assertEqual(view.scope, "session")
        self.assertTrue(view.writable)
        self.assertEqual(len(view.options), 2)

        # Typed update_model auto-reads revision to avoid 409
        updated = bus.update_model("alpha:s1", model_id="model-b", thinking="xhigh")
        self.assertTrue(updated["ok"])
        self.assertEqual(updated["current"], {"modelId": "model-b", "thinking": "xhigh"})
        patch_body = self.state.calls[-1][2]
        self.assertEqual(patch_body["revision"], "rev-7")
        self.assertNotIn("expectedRevision", patch_body)

    def test_dispatch_message_modes_fallback_and_receipt_wait(self):
        bus = RuntimeBusClient.from_config_file(self.cfg_path)

        # 1) queue + wait_receipt_sec polls get_operation until applied
        r_q = bus.dispatch_message(
            "alpha:s1",
            operation_id="op-wait-1",
            text="queued msg",
            mode="queue",
            attachments=[{"path": "/tmp/a.png"}],
            wait_receipt_sec=2.0,
            poll_interval=0.02,
        )
        self.assertEqual(r_q["effective_mode"], "queue")
        self.assertTrue(r_q["waited"])
        self.assertEqual(r_q["receiptState"], "applied")

        # 2) immediate while idle -> mode="immediate"
        self.state.session_status = "idle"
        r_idle = bus.dispatch_message("alpha:s1", operation_id="op-imm-idle", text="start now", mode="immediate")
        self.assertEqual(r_idle["effective_mode"], "immediate")

        # 3) immediate while running with turnId -> automatically binds currentTurnId and steers
        self.state.session_status = "running"
        self.state.current_turn_id = "turn-42"
        r_run = bus.dispatch_message("alpha:s1", operation_id="op-imm-run", text="course correct", mode="immediate")
        self.assertEqual(r_run["effective_mode"], "steer")
        self.assertEqual(r_run["turnId"], "turn-42")

        # 4) steer rejected with STEER_UNAVAILABLE + fallback_to_queue=True -> downgrades to queue cleanly
        self.state.steer_reject_code = "STEER_UNAVAILABLE"
        r_fb = bus.dispatch_message(
            "alpha:s1",
            operation_id="op-steer-fb",
            text="fallback text",
            mode="steer",
            fallback_to_queue=True,
        )
        self.assertEqual(r_fb["requested_mode"], "steer")
        self.assertEqual(r_fb["effective_mode"], "queue")
        self.assertEqual(r_fb["fallback_reason"], "STEER_UNAVAILABLE")

    def test_standalone_agent_cli_and_apm_agent_subcommand(self):
        def run_standalone(*argv):
            buf = io.StringIO()
            with patch("sys.stdout", buf):
                code = agent_cli_main(["--config", str(self.cfg_path), *argv])
            self.assertEqual(code, 0, buf.getvalue())
            return buf.getvalue().strip()

        # Standalone zero-ledger CLI: JSON & --text modes across all 8 subcommands
        p_json = json.loads(run_standalone("platforms", "--json"))
        self.assertEqual(p_json["platforms"][0]["id"], "alpha")
        self.assertIn("READY", run_standalone("platforms", "--text"))

        s_json = json.loads(run_standalone("sessions", "--platform", "alpha", "--include-subagents", "--parent", "alpha:p1"))
        self.assertEqual(s_json["total"], 1)
        self.assertIn("alpha:s1", run_standalone("sessions", "--text"))

        send_json = json.loads(
            run_standalone("send", "alpha:s1", "--text", "hello", "from", "cli", "--mode", "queue", "--wait", "2", "--json")
        )
        self.assertEqual(send_json["effective_mode"], "queue")
        self.assertEqual(send_json["receiptState"], "applied")
        self.assertIn("mode=queue", run_standalone("send", "alpha:s1", "--text", "hi", "--human"))

        m_show = json.loads(run_standalone("model", "alpha:s1", "--show"))
        self.assertEqual(m_show["settings"]["modelId"], "model-a")
        self.assertIn("model=model-a", run_standalone("model", "alpha:s1", "--show", "--text"))

        m_set = json.loads(run_standalone("model", "alpha:s1", "--set-model", "model-b", "--thinking", "high"))
        self.assertEqual(m_set["current"]["thinking"], "high")

        self.assertIn("status=idle", run_standalone("status", "alpha:s1", "--text"))
        self.assertIn("totalTokens=4321", run_standalone("telemetry", "alpha:s1", "--scope", "main", "--text"))
        intr_json = json.loads(run_standalone("interrupt", "alpha:s1", "--mode", "emergency_stop", "--keep-queue"))
        self.assertEqual(intr_json["clearQueue"], False)
        self.assertIn("archived=True", run_standalone("archive", "alpha:s1", "--text"))

        # Reuse via `APM.cmd agent ...` with connection.json pointing to ledger config.json
        ledger_root = Path(self.tmp.name) / "ledger"
        ledger_root.mkdir()
        (ledger_root / "config.json").write_text(json.dumps({"runtime_bus": {"config": str(self.cfg_path)}}), encoding="utf-8")
        conn_path = ledger_root / "connection.json"
        conn_path.write_text(json.dumps({"url": "http://127.0.0.1:8766", "token": "t", "root": str(ledger_root)}), encoding="utf-8")

        buf = io.StringIO()
        with patch.object(sys, "argv", ["apm", "--connection", str(conn_path), "agent", "platforms", "--text"]), patch("sys.stdout", buf):
            code = apm_cli_main()
        self.assertEqual(code, 0, buf.getvalue())
        self.assertIn("Alpha Runner", buf.getvalue())

    def test_swarm_spawn_passes_thinking_approval_and_sandbox(self):
        ledger_root = Path(self.tmp.name) / "swarm-ledger"
        ledger_root.mkdir()
        rt = Runtime(ledger_root, initialize=True)
        rt.close()
        repo = Path(self.tmp.name) / "repo"
        repo.mkdir()
        wt_root = Path(self.tmp.name) / "wts"

        class _FakeVcs:
            @staticmethod
            def is_git_repo(p):
                return True

            @staticmethod
            def rev_parse(p, ref="HEAD"):
                return "deadbeef"

            @staticmethod
            def current_branch(p):
                return "main"

            @staticmethod
            def add_worktree(base_repo, wt_path, branch=None, base_ref="HEAD", detach=False):
                Path(wt_path).mkdir(parents=True, exist_ok=True)

            @staticmethod
            def remove_worktree(*a, **kw):
                pass

            @staticmethod
            def delete_branch(*a, **kw):
                pass

        bus = RuntimeBusClient.from_config_file(self.cfg_path)
        orch = SwarmOrchestrator(ledger_root, worktree_root=wt_root, bus_client=bus, vcs=_FakeVcs)
        res = orch.spawn(
            {
                "operation_id": "op-spawn-think",
                "project": "demo",
                "title": "Spawn with thinking",
                "platform": "alpha",
                "base_repo": str(repo),
                "session_cwd": str(repo),
                "model": "model-b",
                "thinking": "xhigh",
                "approval_policy": "on-request",
                "sandbox": "workspace-write",
                "criteria": [{"id": "c1", "expected": "ok", "required": True}],
                "next_action": "build",
                "source_ref": "P-9P",
                "approval_ref": "P-9P",
            }
        )
        self.assertTrue(res["ok"])
        self.assertEqual(res["change"]["swarm"]["thinking"], "xhigh")
        self.assertEqual(res["change"]["swarm"]["approval_policy"], "on-request")
        self.assertEqual(res["change"]["swarm"]["sandbox"], "workspace-write")
        create_calls = [c for c in self.state.calls if c[0] == "POST" and c[1] == "/api/runtime/v1/sessions"]
        self.assertEqual(create_calls[-1][2]["cwd"], str(repo.resolve()))
        self.assertEqual(create_calls[-1][2]["thinking"], "xhigh")
        self.assertEqual(create_calls[-1][2]["approvalPolicy"], "on-request")
        self.assertEqual(create_calls[-1][2]["sandbox"], "workspace-write")


if __name__ == "__main__":
    unittest.main()
