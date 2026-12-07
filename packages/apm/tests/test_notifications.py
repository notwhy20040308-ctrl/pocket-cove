import copy
import json
import unittest

from apm.core import Conflict, InputError
from apm.notifications import OfflineAdapter, plan_notification, simulate_delivery


class NotificationTests(unittest.TestCase):
    def setUp(self):
        self.reminder = {"id": "project:task:3", "task_id": "project:task", "title": "待决定事项", "next_action": "查阅原件并决定"}
        self.targets = {"qq": {"account_id": "test-account", "kind": "private", "target_id": "test-user"},
                        "codex": {"thread_id": "test-thread"}, "other": {"endpoint_ref": "test-connector"}}

    def plan(self, channel="qq", **kwargs):
        return plan_notification(self.reminder, channel=channel, target=self.targets[channel], **kwargs)

    def test_channel_selection_stable_keys_and_immutable_reminder(self):
        before = copy.deepcopy(self.reminder)
        qq, codex, other = (self.plan(channel) for channel in self.targets)
        self.assertEqual(len({qq["intent_id"], codex["intent_id"], other["intent_id"]}), 3)
        self.assertEqual(qq, self.plan())
        target = dict(reversed(list(self.targets["qq"].items())))
        self.assertEqual(plan_notification(self.reminder, channel="qq", target=target), qq)
        target["target_id"] = "different-recipient"
        self.assertNotEqual(plan_notification(self.reminder, channel="qq", target=target)["intent_id"], qq["intent_id"])
        self.assertEqual(self.reminder, before)
        self.assertEqual(qq["state"], "planned")

    def test_config_partition_and_target_validation(self):
        config = {"qq": {"connection_ref": "qq-ref", "retry": {"max_attempts": 2}},
                  "codex": {"connection_ref": "codex-ref"}}
        self.assertEqual(self.plan("codex", config=config)["config"]["connection_ref"], "codex-ref")
        for channel, target in (("codex", {"thread_id": "x", "user_id": "y"}),
                                ("qq", {"account_id": "x", "kind": "unknown", "target_id": "y"}),
                                ("other", {}), ("unknown", {})):
            with self.assertRaises(InputError):
                plan_notification(self.reminder, channel=channel, target=target)
        with self.assertRaises(InputError):
            self.plan(config={"qq": {"token": "test-placeholder"}})
        with self.assertRaises(TypeError):
            plan_notification(self.reminder, target=self.targets["qq"])

    def test_known_receipt_reused_after_journal_reload_and_ack_stays_pending(self):
        intent = self.plan("codex")
        adapter, journal = OfflineAdapter("codex"), {}
        first = simulate_delivery(intent, adapter, journal)
        restored = json.loads(json.dumps(journal))
        second = simulate_delivery(intent, adapter, restored)
        self.assertEqual(adapter.calls, 1)
        self.assertEqual(second["decision"], "reuse_receipt")
        self.assertEqual(second["receipt"], first["receipt"])
        self.assertEqual(first["receipt"]["state"], "provider_accepted")
        self.assertEqual(second["human_ack"], "pending")
        self.assertFalse(adapter.capabilities()["human_read"])
        confirmed = simulate_delivery(self.plan(), OfflineAdapter("qq", outcomes=["platform_confirmed"]), {})
        self.assertEqual(confirmed["receipt"]["state"], "platform_confirmed")
        self.assertEqual(confirmed["human_ack"], "pending")

    def test_same_key_changed_content_is_conflict(self):
        journal, adapter = {}, OfflineAdapter("qq")
        first = self.plan()
        simulate_delivery(first, adapter, journal)
        self.reminder["next_action"] = "同一提醒的新正文"
        altered = self.plan()
        self.assertEqual(altered["intent_id"], first["intent_id"])
        with self.assertRaises(Conflict):
            simulate_delivery(altered, adapter, journal)
        self.assertEqual(adapter.calls, 1)

    def test_indeterminate_uses_lookup_before_retry(self):
        intent, journal = self.plan(), {}
        adapter = OfflineAdapter("qq", outcomes=["indeterminate"])
        self.assertEqual(simulate_delivery(intent, adapter, journal)["receipt"]["state"], "indeterminate")
        result = simulate_delivery(intent, adapter, journal, retry=True)
        self.assertEqual(result["decision"], "reconciled")
        self.assertEqual(adapter.calls, 1)
        self.assertEqual(result["human_ack"], "pending")

    def test_unknown_without_lookup_or_provider_idempotency_requires_reconciliation(self):
        intent, journal = self.plan("codex"), {}
        adapter = OfflineAdapter("codex", outcomes=["indeterminate"])
        simulate_delivery(intent, adapter, journal)
        result = simulate_delivery(intent, adapter, journal, retry=True)
        self.assertEqual(result["decision"], "reconcile_required")
        self.assertEqual(adapter.calls, 1)

    def test_explicit_retry_schedule_and_attempt_limit(self):
        intent = self.plan("other", config={"other": {"retry": {"max_attempts": 2, "base_delay_seconds": 5}}})
        journal, adapter = {}, OfflineAdapter("other", outcomes=["failed", "failed", "provider_accepted"])
        simulate_delivery(intent, adapter, journal)
        decision = simulate_delivery(intent, adapter, journal)
        self.assertEqual(decision, {"decision": "retry_later", "delay_seconds": 5, "human_ack": "pending"})
        simulate_delivery(intent, adapter, journal, retry=True)
        self.assertEqual(simulate_delivery(intent, adapter, journal, retry=True)["decision"], "attempts_exhausted")
        self.assertEqual(adapter.calls, 2)

    def test_simulator_restricts_mode_and_receipt_capabilities(self):
        adapter = OfflineAdapter("qq")
        adapter.capabilities = lambda: {"mode": "live"}
        with self.assertRaises(InputError):
            simulate_delivery(self.plan(), adapter, {})
        with self.assertRaises(InputError):
            simulate_delivery(self.plan("codex"), OfflineAdapter("codex", outcomes=["platform_confirmed"]), {})

    def test_interrupted_attempt_retains_unknown_state(self):
        adapter, journal, intent = OfflineAdapter("codex"), {}, self.plan("codex")

        def interrupted_send(intent, attempt):
            raise OSError("offline_simulation:process-interruption")

        adapter.send = interrupted_send
        with self.assertRaises(OSError):
            simulate_delivery(intent, adapter, journal)
        restored = json.loads(json.dumps(journal))
        result = simulate_delivery(intent, OfflineAdapter("codex"), restored, retry=True)
        self.assertEqual(result["decision"], "reconcile_required")
        self.assertEqual(len(restored[intent["intent_id"]]["attempts"]), 1)
