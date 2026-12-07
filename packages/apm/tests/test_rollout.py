import json
import os
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Barrier, Thread
import unittest

from apm.core import InputError
from apm.runtime import Runtime
from apm.synchronization import drain, install


class RolloutTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory(dir=os.environ.get("APM_TEST_TEMP"))
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.workspace = self.root / "checkout"
        self.workspace.mkdir()
        self.ledger = self.root / "ledger"
        self.apm = Runtime(self.ledger, initialize=True)
        self.addCleanup(lambda: self.apm.close())

    def apply(self, op, action, **fields):
        return self.apm.apply({"operation_id": op, "action": action, **fields})

    def create(self, task, workspace, paths):
        self.apply("create-" + task, "create", change={
            "id": task, "project": "SampleApp", "title": task, "source_ref": "P-4V",
            "next_action": "隔离联调", "review_at": "2026-11-26T00:00:00Z",
            "write_root": str(workspace), "owner": task,
            "authorization": {"status": "approved", "scope": task, "ref": "P-4V"},
            "write_scope": paths,
        })
        return {"provider": "test", "instance": "desk", "session": task, "workspace": str(workspace)}

    def start(self, task, identity):
        revision = self.apm.get("changes", task)["revision"]
        return self.apply("start-" + task, "start", change_id=task, identity=identity, expected_revision=revision)

    def test_claim_expand_and_resume_share_physical_boundary(self):
        a = self.create("A", self.workspace, ["android-compose"])
        b = self.create("B", self.workspace, ["Android-Compose/app"])
        c = self.create("C", self.workspace, ["android-compose-other"])
        other = self.root / "other-checkout"
        other.mkdir()
        d = self.create("D", other, ["android-compose/app"])
        self.start("A", a)
        if os.name == "nt":
            b["workspace"] = b["workspace"].upper()
        else:
            self.skipTest("Windows path semantics")
        with self.assertRaises(InputError) as captured:
            self.start("B", b)
        self.assertEqual(captured.exception.error_code, "write_scope_conflict")
        run_c = self.start("C", c)["run"]
        self.start("D", d)
        rev = self.apm.get("changes", "C")["revision"]
        with self.assertRaises(InputError) as captured:
            self.apply("expand-C", "expand_write_scope", run_id=run_c["id"], identity=c,
                       write_scope=["android-compose/app"], expected_revision=rev)
        self.assertEqual(captured.exception.error_code, "write_scope_conflict")
        self.assertEqual(self.apm.get("changes", "C")["revision"], rev)
        task = self.apm.get("changes", "A")
        paused = self.apply("pause-A", "pause", change_id="A", expected_revision=task["revision"],
                            source_ref="handoff", resume_condition="approved")["change"]
        self.start("B", b)
        with self.assertRaises(InputError) as captured:
            self.apply("resume-A", "resume", change_id="A", expected_revision=paused["revision"], identity=a,
                       pause_generation=paused["generation"], claim=True, source_ref="P-4V",
                       source_kind="human_record", evidence_ref="P-4V", verified_by="fixture")
        self.assertEqual(captured.exception.error_code, "write_scope_conflict")
        self.assertEqual(self.apm.get("changes", "A")["state"], "paused")

    def test_two_concurrent_claims_only_commit_one(self):
        identities = {name: self.create(name, self.workspace, ["gateway"]) for name in ("A", "B")}
        barrier = Barrier(2)

        def claim(name):
            runtime = Runtime(self.ledger)
            try:
                barrier.wait(timeout=5)
                runtime.apply({"operation_id": "start-" + name, "action": "start", "change_id": name,
                               "expected_revision": 1, "identity": identities[name]})
                return "active"
            except InputError as error:
                return error.error_code
            finally:
                runtime.close()

        with ThreadPoolExecutor(2) as executor:
            self.assertCountEqual(executor.map(claim, identities), ["active", "write_scope_conflict"])

    def test_directed_handoff_recovers_original_gateway_receipt(self):
        observed = {"posts": [], "state": "queued", "operation": None}

        class Gateway(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def reply(self, code, receipt):
                body = json.dumps(receipt).encode()
                self.send_response(code)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self):
                if observed["operation"] is None:
                    self.reply(404, {})
                    return
                self.reply(200, {"operationId": observed["operation"], "sessionId": "antigravity:B",
                                 "receiptState": observed["state"]})

            def do_POST(self):
                payload = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                observed["posts"].append((self.path, payload))
                observed["operation"] = payload["operationId"]
                self.close_connection = True

        server = ThreadingHTTPServer(("127.0.0.1", 0), Gateway)
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(server.server_close)
        self.addCleanup(thread.join, 5)
        self.addCleanup(server.shutdown)
        config = self.root / "gateway.json"
        config.write_text(json.dumps({"port": server.server_port, "appKey": "apm-isolated-fixture"}))
        install(self.apm)
        (self.ledger / "sync/policy.json").write_text(json.dumps({
            "agent_pocket": {"config": str(config), "recipients": {"B": "antigravity:B"}}
        }))
        a = self.create("A", self.workspace, ["gateway"])
        run = self.start("A", a)["run"]
        artifact = self.workspace / "candidate.json"
        artifact.write_text("{}")
        self.assertEqual(drain(self.ledger)["deliveries"], [])
        submitted = self.apply("candidate", "submit", expected_revision=2, identity=a, run_id=run["id"],
                               artifact=str(artifact), receiver="B", next_action="Review",
                               validation_ref="local-check", release_ref="release-42")
        self.assertEqual(submitted["change"]["submitted_candidate"]["release_ref"], "release-42")
        uncertain = drain(self.ledger)["deliveries"][0]
        self.assertEqual(uncertain["status"], "delivery_uncertain")
        self.apm.close()
        self.apm = Runtime(self.ledger)
        queued = drain(self.ledger)["deliveries"][0]
        self.assertEqual(queued["status"], "queued")
        self.assertEqual(uncertain["id"], queued["id"])
        self.assertEqual(self.apm.get("sync_outbox", queued["id"])["stage"]["release_ref"], "release-42")
        observed["state"] = "applied"
        ack = drain(self.ledger)["deliveries"][0]
        self.assertEqual(ack["status"], "acknowledged")
        self.assertEqual(self.apm.get("sync_outbox", ack["id"])["receipt_ref"],
                         "agent-pocket:" + observed["operation"])
        self.assertEqual(len(observed["posts"]), 1)
        path, payload = observed["posts"][0]
        self.assertEqual(path, "/api/runtime/v1/sessions/antigravity%3AB/messages")
        self.assertEqual(payload["mode"], "queue")
