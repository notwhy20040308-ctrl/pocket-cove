import copy
import json
import os
from pathlib import Path
import sqlite3
import tempfile
import threading
import unittest

from apm.core import Store, InputError, Conflict

TEST_ROOT = Path(os.environ.get("APM_TEST_ROOT") or Path(tempfile.gettempdir()) / "apm-unit-tests")


class ManagerTests(unittest.TestCase):
    def setUp(self):
        TEST_ROOT.mkdir(parents=True, exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(dir=TEST_ROOT, ignore_cleanup_errors=True)
        self.path = Path(self.temp.name) / "test.sqlite3"
        self.store = Store(self.path, initialize=True)
        self.index = 0

    def tearDown(self):
        self.store.close()
        self.temp.cleanup()

    def request(self, action="create", task_id="p:one", body=None, revision=None):
        self.index += 1
        result = {"operation_id": f"test-{self.index}", "actor": "test", "action": action,
                  "task_id": task_id, "body": body if body is not None else {
                      "project": "p", "title": "目标", "state": "ready", "source": "human:test",
                      "next_action": "编写成果", "owner": "author",
                      "authorization": {"status": "approved", "basis": "human_record",
                                        "scope": "本地测试", "ref": "human:test"}}}
        if revision is not None:
            result["expected_revision"] = revision
        return result

    def mutate(self, action, body, task="p:one"):
        return self.store.apply(self.request(action, task, body, self.store.get(task)["revision"]))

    def test_seed_records_exact_facts_and_gaps(self):
        data = json.loads((Path(__file__).parents[1] / "examples/initial-items.json").read_text(encoding="utf-8"))
        for request in data["items"]:
            self.store.apply(request)
        inbox = self.store.inbox()
        self.assertEqual(len(inbox), 3)
        self.assertEqual(len(self.store.inbox(wait_kind="decision")), 1)
        r53 = self.store.get("sampleapp:r53-adoption")
        self.assertEqual(r53["state"], "waiting")
        self.assertEqual(r53["pinned"]["formal_version"], "v0.18.21")
        self.assertEqual(r53["pinned"]["candidate_commit"], "c4d937a44a210e0d2e90313b1b4997ed46894d22")
        r54 = self.store.show("sampleapp:r54-first-three")
        self.assertEqual(r54["task"]["state"], "active")
        self.assertIn("01a1791e", r54["task"]["pinned"]["backend"])
        self.assertIn("01a185ba", r54["task"]["pinned"]["frontend"])
        self.assertEqual(self.store.get("sampleapp:work-goal-decision")["authorization"]["status"], "pending")

    def test_idempotency_survives_restart_and_later_updates(self):
        request = self.request()
        first = self.store.apply(request)
        self.mutate("update", {"note": "新证据整理中"})
        self.store.close()
        self.store = Store(self.path)
        self.assertEqual(self.store.apply(request), first)
        self.assertEqual(self.store.get("p:one")["revision"], 2)
        altered = copy.deepcopy(request)
        altered["body"]["title"] = "另一目标"
        with self.assertRaises(Conflict):
            self.store.apply(altered)
        self.assertEqual(len(self.store.events()["events"]), 2)

    def test_module_development_complete_retains_overall_active_and_pending_adoption(self):
        examples = Path(__file__).parents[1] / "examples"
        seed = json.loads((examples / "initial-items.json").read_text(encoding="utf-8"))
        for request in seed["items"]:
            self.store.apply(request)
        progress = json.loads((examples / "r54-backend-progress.json").read_text(encoding="utf-8"))
        self.store.apply(progress)
        task = self.store.get("sampleapp:r54-first-three")
        self.assertEqual(task["state"], "active")
        self.assertEqual(task["pinned"]["backend_progress"]["state"], "implementation-complete-awaiting-integration-review")
        self.assertEqual(task["pinned"]["backend_progress"]["commit"], "7a6608c38c17a1a5fcdc8da2e7a4badfa12e04bb")
        self.assertEqual(task["pinned"]["frontend_progress"]["state"], "implementing")
        self.assertEqual(task["pinned"]["overall_adoption"], "pending")
        self.assertNotIn("completion_evidence", task)
        events = self.store.events(task_id=task["id"])["events"]
        self.assertEqual([event["action"] for event in events], ["create", "update"])
        self.assertNotIn("backend_progress", events[0]["snapshot"]["pinned"])
        self.assertEqual(events[1]["snapshot"]["state"], "active")

    def test_two_writers_cas_preserves_one_result(self):
        self.store.apply(self.request())
        barrier = threading.Barrier(2)
        outcomes = []

        def writer(label):
            store = Store(self.path)
            try:
                barrier.wait()
                store.apply({"operation_id": label, "actor": label, "action": "update",
                             "task_id": "p:one", "expected_revision": 1, "body": {"next_action": label}})
                outcomes.append("success")
            except Conflict:
                outcomes.append("conflict")
            finally:
                store.close()

        threads = [threading.Thread(target=writer, args=(label,)) for label in ("a", "b")]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertCountEqual(outcomes, ["success", "conflict"])
        self.assertEqual(self.store.get("p:one")["revision"], 2)
        self.assertEqual(len(self.store.events()["events"]), 2)

    def test_r53_review_failure_fix_and_release_r3_wait_keep_history(self):
        examples = Path(__file__).parents[1] / "examples"
        seed = json.loads((examples / "initial-items.json").read_text(encoding="utf-8"))
        self.store.apply(seed["items"][0])
        progress = json.loads((examples / "r53-release-r3-progress.json").read_text(encoding="utf-8"))
        for request in progress["items"]:
            self.store.apply(request)
        task = self.store.get("sampleapp:r53-adoption")
        self.assertEqual(task["state"], "waiting")
        self.assertEqual(task["revision"], 4)
        self.assertEqual(task["pinned"]["release_digest"], "be7d9f0444e2d1be402f436d5495589b8b2992707bc5129f132930e6af0c52cf")
        self.assertEqual(task["pinned"]["candidate_commit"], "c4d937a44a210e0d2e90313b1b4997ed46894d22")
        self.assertEqual(task["pinned"]["formal_version"], "v0.18.21")
        self.assertEqual(task["pinned"]["formal_write_count"], 0)
        self.assertEqual(task["pinned"]["release_script_fix"]["state"], "implementation-complete")
        self.assertIn("01a197c3-e2b0", task["waiting_on"])
        self.assertIn("01a197c3-e6ba", task["waiting_on"])
        self.assertNotIn("01a197aa", task["waiting_on"])
        events = self.store.events(task_id=task["id"])["events"]
        self.assertEqual([event["snapshot"]["state"] for event in events], ["waiting", "failed", "active", "waiting"])
        self.assertIn("01a197aa", events[0]["snapshot"]["waiting_on"])
        self.assertIn("R53-INTEGRATION-001", events[1]["snapshot"]["failure_evidence"][0])
        self.assertEqual([row["id"] for row in self.store.reminders()["candidates"]], ["sampleapp:r53-adoption:4"])

    def test_transaction_failure_rolls_back_projection_reminder_and_operation(self):
        self.store.db.execute("CREATE TRIGGER break_event BEFORE INSERT ON events BEGIN SELECT RAISE(ABORT,'probe'); END")
        request = self.request()
        with self.assertRaises(sqlite3.IntegrityError):
            self.store.apply(request)
        for table in ("tasks", "events", "reminders", "operations"):
            self.assertEqual(self.store.db.execute(f"SELECT count(*) FROM {table}").fetchone()[0], 0)
        self.store.db.execute("DROP TRIGGER break_event")
        self.assertEqual(self.store.apply(request)["revision"], 1)

    def test_pause_requires_explicit_resume_and_retains_wait_context(self):
        self.store.apply(self.request())
        self.mutate("transition", {"to": "waiting", "wait_kind": "review", "waiting_on": "独审",
                                    "source": "handoff:review", "next_action": "等待报告"})
        self.mutate("transition", {"to": "paused", "source": "human:pause", "pause_reason": "预算暂停",
                                    "resume_condition": "人类明确恢复"})
        self.assertEqual(len(self.store.inbox(state="paused")), 1)
        self.assertEqual(self.store.reminders()["candidates"], [])
        with self.assertRaises(InputError):
            self.mutate("transition", {"to": "active", "source": "assistant:promise"})
        with self.assertRaises(InputError):
            self.mutate("resume", {"next_action": "继续"})
        self.mutate("resume", {"source": "human:resume"})
        task = self.store.get("p:one")
        self.assertEqual(task["state"], "waiting")
        self.assertEqual(task["waiting_on"], "独审")

    def test_wait_failure_and_completion_require_evidence(self):
        self.store.apply(self.request())
        with self.assertRaises(InputError):
            self.mutate("transition", {"to": "waiting", "source": "test"})
        self.mutate("transition", {"to": "active", "source": "human:start"})
        with self.assertRaises(InputError):
            self.mutate("transition", {"to": "failed", "source": "test"})
        self.mutate("transition", {"to": "failed", "source": "test", "failure_evidence": ["probe:error"], "next_action": "修复"})
        self.mutate("transition", {"to": "active", "source": "human:retry"})
        self.assertNotIn("failure_evidence", self.store.get("p:one"))
        failed_events = [event for event in self.store.events()["events"] if event["snapshot"]["state"] == "failed"]
        self.assertEqual(failed_events[0]["snapshot"]["failure_evidence"], ["probe:error"])
        with self.assertRaises(InputError):
            self.mutate("transition", {"to": "done", "source": "test", "result": "完成"})
        self.mutate("transition", {"to": "done", "source": "test", "result": "验收通过", "completion_evidence": ["test:acceptance"]})
        self.assertEqual(self.store.inbox(), [])
        self.assertEqual(self.store.reminders()["candidates"], [])
        self.assertEqual(len(self.store.inbox(state="done")), 1)

    def test_reminder_poll_delivery_ack_and_new_generation(self):
        self.store.apply(self.request())
        first = self.store.reminders()["candidates"][0]
        self.assertEqual(first["id"], self.store.reminders()["candidates"][0]["id"])
        with self.assertRaises(Conflict):
            self.mutate("reminder.ack", {"reminder_id": first["id"], "note": "阅"})
        self.mutate("reminder.record", {"reminder_id": first["id"], "channel": "cli-local", "receipt": "terminal-session:1"})
        self.assertEqual(self.store.reminders()["candidates"], [])
        self.mutate("reminder.ack", {"reminder_id": first["id"], "note": "已阅，任务继续"})
        self.assertEqual(self.store.get("p:one")["state"], "ready")
        self.mutate("update", {"evidence": ["test:new-evidence"]})
        self.assertEqual(self.store.reminders()["candidates"], [])
        self.store.close()
        self.store = Store(self.path)
        self.assertEqual(self.store.reminders()["candidates"], [])
        self.mutate("reassign", {"owner": "new-author", "source": "human:reassign"})
        second = self.store.reminders()["candidates"][0]
        self.assertNotEqual(first["id"], second["id"])
        self.assertEqual(second["owner"], "new-author")
        current = self.store.show("p:one")["reminders"]
        self.assertEqual([item["id"] for item in current], [second["id"]])
        self.assertTrue(any(event["action"] == "reminder.ack" for event in self.store.events()["events"]))
        self.mutate("update", {"title": "已更新的目标标题"})
        renamed = self.store.reminders()["candidates"][0]
        self.assertNotEqual(renamed["id"], second["id"])
        self.assertEqual(renamed["title"], "已更新的目标标题")

    def test_future_reminder_offset_boundary_and_pause_check_time(self):
        request = self.request()
        request["body"].update(remind_at="2099-01-01T08:00:00+08:00")
        self.store.apply(request)
        self.assertEqual(self.store.reminders("2099-01-01T00:00:00-00:00")["candidates"][0]["id"], "p:one:1")
        self.assertEqual(self.store.reminders("2098-12-31T23:59:59.999999Z")["candidates"], [])
        self.assertEqual(self.store.reminders()["candidates"], [])
        with self.assertRaises(InputError):
            self.mutate("update", {"due_at": "2026-11-01T12:00:00"})
        self.assertEqual(self.store.get("p:one")["revision"], 1)

    def test_terminal_reopen_requires_context_and_cancelled_authorization(self):
        self.store.apply(self.request())
        self.mutate("transition", {"to": "cancelled", "source": "human:cancel", "cancel_reason": "需求取消"})
        with self.assertRaises(InputError):
            self.mutate("reopen", {"source": "human:reopen", "reason": "新目标", "next_action": "重新安排"})
        self.mutate("reopen", {"source": "human:reopen", "reason": "人类重新授权", "next_action": "重新安排",
                               "authorization": {"status": "approved", "basis": "human_record", "ref": "human:new", "scope": "新目标"}})
        self.assertEqual(self.store.get("p:one")["state"], "ready")

    def test_cross_project_query_and_incremental_events(self):
        self.store.apply(self.request())
        other = self.request(task_id="q:one")
        other["body"]["project"] = "q"
        self.store.apply(other)
        self.assertEqual(len(self.store.inbox()), 2)
        self.assertEqual(self.store.inbox(project="q")[0]["id"], "q:one")
        first = self.store.events(limit=1)
        second = self.store.events(after=first["next_cursor"], limit=1)
        self.assertEqual(second["events"][0]["task_id"], "q:one")
        self.assertEqual(self.store.events(after=second["next_cursor"])["events"], [])

    def test_invalid_shapes_are_input_errors(self):
        for field, value in (("state", []), ("authorization", []), ("pinned", []), ("evidence", "x")):
            request = self.request()
            request["body"][field] = value
            with self.assertRaises(InputError):
                self.store.apply(request)
        self.assertEqual(self.store.inbox(), [])

    def test_missing_owner_and_evidence_are_visible(self):
        request = self.request()
        request["body"].pop("owner")
        request["body"].pop("authorization")
        self.store.apply(request)
        report = self.store.show("p:one")
        self.assertTrue(any("owner" in gap for gap in report["gaps"]))
        self.assertTrue(any("evidence" in gap for gap in report["gaps"]))
        self.assertTrue(any("unknown" in gap for gap in report["gaps"]))


if __name__ == "__main__":
    unittest.main()
