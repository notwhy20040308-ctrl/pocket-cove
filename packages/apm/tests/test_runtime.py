import tempfile
"""Runtime behavioral invariants using isolated temporary databases."""

import copy
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import time
import unittest
import uuid

from apm.core import InputError, Store
from apm.runtime import Runtime, replay, spool
from apm.runtime_hook import handle


class RuntimeTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True); self.addCleanup(self._tmp.cleanup); self.root = Path(self._tmp.name) / "work"
        self.workspace = self.root / "workspace"
        self.workspace.mkdir(parents=True)
        self.runtime = Runtime(self.root, initialize=True)
        self.identity = {"provider": "codex", "instance": "executor-A", "session": "session-A",
                         "workspace": str(self.workspace)}
        self.change = {"id": "change-A", "project": "a0-fixture", "title": "Observable single feature",
                       "source_ref": "fixture:human-requirement", "write_root": str(self.workspace),
                       "next_action": "Produce an observable artifact", "review_at": "2026-11-03T00:00:00Z",
                       "resume_authorizations": ["fixture:explicit-human-resume"],
                       "authorization": {"status": "approved", "ref": "fixture:human-approval",
                                         "scope": "Isolated test workspace"}}
        self.runtime.apply({"operation_id": "create-A", "action": "create", "change": self.change})

    def tearDown(self):
        self.runtime.close()

    def apply(self, action, **fields):
        return self.runtime.apply({"operation_id": uuid.uuid4().hex, "action": action, **fields})

    def start(self, identity=None, change_id="change-A"):
        return self.apply("start", change_id=change_id, identity=identity or self.identity,
                          expected_revision=self.runtime.get("changes", change_id)["revision"])["run"]

    def authorize_resume(self, source="fixture:explicit-human-resume"):
        paused = self.runtime.get("changes", "change-A")
        return self.apply("authorize_resume", change_id="change-A", expected_revision=paused["revision"],
                          pause_generation=paused["generation"], source_ref=source, source_kind="human_record",
                          evidence_ref="fixture:original-human-message-created-after-pause", verified_by="fixture:source-importer")["change"]

    def submit(self):
        path = self.workspace / "result.txt"
        path.write_bytes(b"observable-result\n")
        return self.apply("submit", identity=self.identity,
                          expected_revision=self.runtime.get("changes", "change-A")["revision"], artifact=str(path),
                          receiver="fixture:reviewer", next_action="Validate the submitted artifact",
                          validation_ref="fixture:run-observable-behavior-check")

    def assert_code(self, code, function):
        with self.assertRaises(InputError) as captured:
            function()
        self.assertEqual(getattr(captured.exception, "error_code", None), code)

    def payload(self, event, **extra):
        return {"session_id": "session-A", "cwd": str(self.workspace), "hook_event_name": event,
                "turn_id": "turn-1", **extra}

    def test_two_sessions_in_same_workspace_keep_distinct_runs(self):
        first = self.start()
        second_identity = {**self.identity, "session": "session-B"}
        self.apply("create", change=self.change | {"id": "change-B"})
        second = self.start(second_identity, "change-B")
        self.assertNotEqual(first["id"], second["id"])
        self.assertEqual(self.runtime.resolve(self.identity)["id"], first["id"])
        self.assertEqual(self.runtime.resolve(second_identity)["id"], second["id"])
        self.assert_code("binding_mismatch", lambda: self.runtime.resolve(second_identity, first["id"]))
        self.assert_code("binding_ambiguous", lambda: self.runtime.resolve({**self.identity, "session": None}))

    def test_single_foreign_candidate_is_never_inferred(self):
        run = self.start()
        self.assert_code("binding_missing", lambda: self.runtime.resolve({**self.identity, "session": "unknown"}))
        self.assert_code("binding_mismatch", lambda: self.runtime.resolve({**self.identity, "instance": "other"}, run["id"]))

    def test_idempotency_and_receipt_survive_reopen(self):
        request = {"operation_id": "stable-start", "action": "start", "change_id": "change-A", "identity": self.identity,
                   "expected_revision": 1}
        first = self.runtime.apply(request)
        count = self.runtime.snapshot()["event_count"]
        self.runtime.close()
        self.runtime = Runtime(self.root)
        self.assertEqual(self.runtime.apply(request), first)
        self.assertEqual(self.runtime.snapshot()["event_count"], count)
        self.assert_code("idempotency_conflict", lambda: self.runtime.apply({**request, "change_id": "different"}))

    def test_stale_cas_rolls_back_changes_events_and_receipts(self):
        self.start()
        before = self.runtime.snapshot()
        self.assert_code("revision_conflict", lambda: self.apply("progress", identity=self.identity,
                        expected_revision=1, summary="Meaningful result", next_action="Validate"))
        self.assertEqual(self.runtime.snapshot(), before)

    def test_pause_resume_requires_known_source_and_invalidates_old_run(self):
        old = self.start()
        change = self.runtime.get("changes", "change-A")
        paused = self.apply("pause", change_id="change-A", expected_revision=change["revision"],
                            source_ref="fixture:human-pause", resume_condition="explicit human resume")["change"]
        self.assert_code("paused", lambda: self.runtime.assert_active(old))
        self.assert_code("paused", lambda: self.start())
        self.assert_code("resume_authorization_missing", lambda: self.apply("resume", change_id="change-A",
                         expected_revision=paused["revision"], source_ref="agent:claims-resume"))
        authorized = self.authorize_resume()
        self.apply("resume", change_id="change-A", expected_revision=authorized["revision"],
                   source_ref="fixture:explicit-human-resume")
        self.assert_code("generation_stale", lambda: self.runtime.assert_active(old))
        fresh = self.start()
        self.assertNotEqual(fresh["id"], old["id"])
        self.runtime.assert_active(fresh)

    def test_activity_and_late_callbacks_preserve_business_progress(self):
        run = self.start()
        before = self.runtime.get("changes", "change-A")
        self.apply("pause", change_id="change-A", expected_revision=before["revision"],
                   source_ref="fixture:pause", resume_condition="human resumes")
        paused = self.runtime.get("changes", "change-A")
        self.apply("observe", identity=self.identity, run_id=run["id"], observation={"event": "late_tool_result"})
        self.assertEqual(self.runtime.get("changes", "change-A"), paused)
        self.assertIsNone(paused["last_progress_at"])
        self.assertIsNotNone(self.runtime.get("runs", run["id"])["last_observed_at"])

    def test_submit_records_exact_artifact_and_waits_for_validation(self):
        run = self.start()
        result = self.submit()
        self.assertEqual(result["artifact"]["sha256"], hashlib.sha256(b"observable-result\n").hexdigest())
        self.assertEqual(result["change"]["state"], "waiting")
        self.assertEqual(result["change"]["waiting_on"], "validation")
        self.assertEqual(self.runtime.get("runs", run["id"])["state"], "submitted")
        self.assert_code("run_closed", lambda: self.runtime.assert_active(run | {"state": "submitted"}))

    def test_scope_rejects_artifact_and_workspace_escape(self):
        self.assert_code("workspace_mismatch", lambda: self.start({**self.identity, "workspace": str(self.root)}))
        self.start()
        self.assert_code("artifact_scope", lambda: self.apply("submit", identity=self.identity,
                         expected_revision=2, artifact=str(self.root / "outside.txt")))

    def test_patch_gate_missing_binding_paused_and_escape(self):
        patch = self.payload("PreToolUse", tool_name="apply_patch", tool_use_id="tool-1",
                             tool_input={"command": "*** Begin Patch\n*** Add File: result.txt\n+result\n*** End Patch"})
        denied = handle(self.root, patch, "codex", "executor-A")
        self.assertEqual(denied["hookSpecificOutput"]["permissionDecision"], "deny")
        handle(self.root, self.payload("SessionStart", source="startup"), "codex", "executor-A", "change-A")
        allowed = handle(self.root, patch, "codex", "executor-A")
        self.assertEqual(allowed["hookSpecificOutput"]["permissionDecision"], "allow")
        escape = copy.deepcopy(patch)
        escape["tool_input"]["command"] = "*** Begin Patch\n*** Move to: ../outside.txt\n*** End Patch"
        self.assertEqual(handle(self.root, escape, "codex", "executor-A")["hookSpecificOutput"]["permissionDecision"], "deny")
        self.apply("pause", change_id="change-A", expected_revision=2, source_ref="fixture:pause", resume_condition="human resumes")
        self.assertEqual(handle(self.root, patch, "codex", "executor-A")["hookSpecificOutput"]["permissionDecision"], "deny")

    def test_compact_callback_preserves_binding_and_next_action(self):
        first = handle(self.root, self.payload("SessionStart", source="startup"), "codex", "executor-A", "change-A")
        first_context = json.loads(first["hookSpecificOutput"]["additionalContext"])
        self.apply("progress", identity=self.identity, expected_revision=2,
                   summary="Built first artifact", next_action="Validate its actual behavior")
        compact = handle(self.root, self.payload("SessionStart", source="compact"), "codex", "executor-A", "change-A")
        context = json.loads(compact["hookSpecificOutput"]["additionalContext"])
        self.assertEqual(context["apm_run"], first_context["apm_run"])
        self.assertEqual(context["next_action"], "Validate its actual behavior")
        self.assertTrue(context["resume"])
        self.assertEqual(context["source_ref"], "fixture:human-requirement")
        self.assertEqual(context["authorization"]["ref"], "fixture:human-approval")
        self.assertTrue(Path(context["write_root"]).samefile(self.workspace))

    def test_recording_failure_spools_and_replay_deduplicates(self):
        handle(self.root, self.payload("SessionStart", source="startup"), "codex", "executor-A", "change-A")
        handle(self.root, self.payload("PreToolUse", tool_name="Bash", tool_use_id="tool-9"), "codex", "executor-A")
        self.runtime.db.execute("BEGIN IMMEDIATE")
        started = time.monotonic()
        result = handle(self.root, self.payload("PostToolUse", tool_name="Bash", tool_use_id="tool-9"), "codex", "executor-A")
        self.assertLess(time.monotonic() - started, 1.5)
        self.assertIn("pending", result["systemMessage"])
        self.runtime.db.rollback()
        pending = next((self.root / "spool").glob("*.json"))
        request = json.loads(pending.read_text(encoding="utf-8"))
        self.assertEqual(request["run_id"], self.runtime.resolve(self.identity)["id"])
        first = replay(self.root)
        self.assertEqual(first["results"][0]["status"], "applied")
        count = self.runtime.snapshot()["event_count"]
        spool(self.root, request)  # Delivery repeated after the first acknowledgement was lost.
        replay(self.root)
        self.assertEqual(self.runtime.snapshot()["event_count"], count)
        self.assertTrue((self.root / "spool-applied" / pending.name).is_file())

    def test_interrupt_records_fact_with_no_continuation_output(self):
        self.start()
        handle(self.root, self.payload("UserPromptSubmit"), "codex", "executor-A")
        result = handle(self.root, self.payload("Interrupt"), "codex", "executor-A")
        self.assertEqual(result, {})
        self.assertEqual(self.runtime.get("changes", "change-A")["state"], "active")

    def test_r1_or_foreign_database_is_refused(self):
        foreign = self.root / "foreign"
        foreign.mkdir()
        connection = sqlite3.connect(foreign / "a0.sqlite3")
        connection.execute("CREATE TABLE tasks(id TEXT PRIMARY KEY)")
        connection.commit()
        connection.close()
        self.assert_code("schema_mismatch", lambda: Runtime(foreign, initialize=True))

    def test_malformed_requests_leave_the_existing_ledger_unchanged(self):
        before = self.runtime.snapshot()
        self.assert_code("invalid_input", lambda: self.runtime.apply([]))
        self.assert_code("invalid_input", lambda: self.apply("create", change=[]))
        invalid = {**self.change, "id": "invalid", "resume_authorizations": "fixture:source"}
        self.assert_code("invalid_input", lambda: self.apply("create", change=invalid))
        self.assert_code("invalid_input", lambda: self.apply("start", change_id="change-A", identity=[], expected_revision=1))
        self.assertEqual(self.runtime.snapshot(), before)

    def test_single_claim_cas_and_submitted_candidate_stay_protected(self):
        run = self.start()
        other = self.identity | {"session": "session-B"}
        self.assert_code("revision_conflict", lambda: self.apply("start", identity=other,
                         change_id="change-A", expected_revision=1))
        self.assert_code("claim_conflict", lambda: self.start(other))
        result = self.submit()
        self.assert_code("candidate_waiting", lambda: self.start(other))
        context = handle(self.root, self.payload("SessionStart", source="compact"), "codex", "executor-A", "change-A")
        restored = json.loads(context["hookSpecificOutput"]["additionalContext"])
        self.assertEqual(restored["state"], "waiting")
        self.assertEqual(restored["apm_run"], run["id"])
        self.assertEqual(restored["candidate"]["artifact"], result["artifact"])
        paused = self.apply("pause", change_id="change-A", expected_revision=result["change"]["revision"],
                            source_ref="fixture:pause-review", resume_condition="explicit human source")["change"]
        authorized = self.authorize_resume()
        resumed = self.apply("resume", change_id="change-A", expected_revision=authorized["revision"],
                             source_ref="fixture:explicit-human-resume")["change"]
        self.assertEqual(resumed["state"], "waiting")
        self.assertEqual(resumed["submitted_candidate"], result["change"]["submitted_candidate"])

    def test_callback_keeps_execution_run_after_session_switch(self):
        first = self.start()
        pre = self.payload("PreToolUse", tool_name="Bash", tool_use_id="old-call")
        handle(self.root, pre, "codex", "executor-A")
        self.submit()
        self.apply("create", change=self.change | {"id": "change-B"})
        second = self.start(change_id="change-B")
        self.assertNotEqual(first["id"], second["id"])
        post = self.payload("PostToolUse", tool_name="Bash", tool_use_id="old-call")
        self.assertEqual(handle(self.root, post, "codex", "executor-A"), {})
        event = self.runtime.event_page()["events"][-1]["payload"]["request"]
        self.assertEqual(event["run_id"], first["id"])
        self.assertEqual(event["observation"]["tool_use_id"], "old-call")
        self.assertTrue(Path(event["observation"]["raw_ref"]).is_file())

    def test_first_startup_failure_is_queryable_and_correlatable(self):
        self.runtime.db.execute("BEGIN IMMEDIATE")
        response = handle(self.root, self.payload("SessionStart", source="startup"), "codex", "executor-A", "change-A")
        self.assertIn("pending", response["systemMessage"])
        self.runtime.db.rollback()
        run = self.start()
        self.assertEqual(replay(self.root)["results"][0]["status"], "needs_correlation")
        pending = self.runtime.snapshot()["observations_needing_correlation"][0]
        self.assertEqual(pending["request"]["change_id"], "change-A")
        result = self.apply("correlate_observation", observation_id=pending["id"], run_id=run["id"],
                            source_ref="fixture:startup-trace", reason="Same source session and approved change; attempt occurred before start succeeded")
        self.assertEqual(result["observation"]["status"], "correlated")
        self.assertEqual(self.runtime.get("changes", "change-A")["state"], "active")
        self.assertEqual(self.runtime.snapshot()["observations_needing_correlation"], [])

    def test_offline_callback_and_online_duplicate_keep_identical_request(self):
        self.start()
        handle(self.root, self.payload("PreToolUse", tool_name="Bash", tool_use_id="offline-call"), "codex", "executor-A")
        self.runtime.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        self.runtime.close()
        path = self.root / "a0.sqlite3"
        backup = self.root / "offline.sqlite3"
        path.rename(backup)
        post = self.payload("PostToolUse", tool_name="Bash", tool_use_id="offline-call")
        try:
            result = handle(self.root, post, "codex", "executor-A")
            self.assertIn("pending", result["systemMessage"])
        finally:
            backup.rename(path)
            self.runtime = Runtime(self.root)
        self.assertEqual(replay(self.root)["results"][0]["status"], "applied")
        count = self.runtime.snapshot()["event_count"]
        self.assertEqual(handle(self.root, post, "codex", "executor-A"), {})
        self.assertEqual(self.runtime.snapshot()["event_count"], count)
        self.assertEqual(list((self.root / "spool").glob("*.json")), [])

    def test_explicit_rework_preserves_prior_candidate_and_handoff_is_readable(self):
        run = self.start()
        self.apply("progress", identity=self.identity, expected_revision=2, summary="Built the observable behavior",
                   next_action="Submit result")
        result = self.submit()
        ready = self.apply("rework", change_id="change-A", expected_revision=result["change"]["revision"],
                           source_ref="fixture:independent-feedback", next_action="Correct the observed behavior")["change"]
        self.assertEqual(ready["state"], "ready")
        self.assertNotIn("submitted_candidate", ready)
        self.assertNotIn("waiting_on", ready)
        self.assertEqual(ready["candidate_history"][0]["run_id"], run["id"])
        fresh = self.start()
        self.assertNotEqual(fresh["id"], run["id"])
        self.assertEqual(ready["last_progress_summary"], "Built the observable behavior")
        events = self.runtime.event_page(after=0, limit=2)
        self.assertEqual(len(events["events"]), 2)
        self.assertEqual(events["next_cursor"], events["events"][-1]["sequence"])

    def test_old_task_cli_refuses_a0_schema_before_mutating_it(self):
        before = self.runtime.snapshot()
        with self.assertRaisesRegex(InputError, "schema_mismatch"):
            Store(self.root / "a0.sqlite3", initialize=True)
        self.assertEqual(self.runtime.snapshot(), before)

    def test_old_turn_keeps_its_scope_after_explicit_session_switch(self):
        self.start()
        handle(self.root, self.payload("UserPromptSubmit"), "codex", "executor-A")
        self.submit()
        self.apply("create", change=self.change | {"id": "change-B"})
        self.start(change_id="change-B")
        patch = self.payload("PreToolUse", tool_name="apply_patch", tool_use_id="old-turn-call",
                             tool_input={"command": "*** Begin Patch\n*** Add File: result.txt\n+result\n*** End Patch"})
        rejected = handle(self.root, patch, "codex", "executor-A")
        self.assertEqual(rejected["hookSpecificOutput"]["permissionDecision"], "deny")
        new_prompt = self.payload("UserPromptSubmit", turn_id="turn-2")
        handle(self.root, new_prompt, "codex", "executor-A")
        new_patch = {**patch, "turn_id": "turn-2", "tool_use_id": "new-turn-call"}
        self.assertEqual(handle(self.root, new_patch, "codex", "executor-A")["hookSpecificOutput"]["permissionDecision"], "allow")

    def test_unbound_session_reads_pause_and_candidate_without_claiming(self):
        self.start()
        result = self.submit()
        payload = self.payload("SessionStart", session_id="session-B", source="resume")
        context = json.loads(handle(self.root, payload, "codex", "executor-A", "change-A")["hookSpecificOutput"]["additionalContext"])
        self.assertFalse(context["bound"])
        self.assertEqual(context["state"], "waiting")
        self.assertEqual(context["candidate"]["artifact"], result["artifact"])
        self.assertEqual(len(self.runtime.snapshot()["runs"]), 1)

    def test_paused_change_switch_claims_selected_change_with_its_own_revision(self):
        first = self.start()
        self.apply("create", change=self.change | {"id": "change-B"})
        self.apply("pause", change_id="change-A", expected_revision=2,
                   source_ref="fixture:pause-A", resume_condition="human resumes A")
        second = self.start(change_id="change-B")
        self.assertEqual(second["change_id"], "change-B")
        self.assertNotEqual(first["id"], second["id"])
        self.assertEqual(self.runtime.resolve(self.identity)["id"], second["id"])
        self.apply("progress", identity=self.identity, expected_revision=2,
                   summary="B progressed independently", next_action="Validate B")
        self.assertEqual(self.runtime.get("changes", "change-A")["state"], "paused")
        other = self.identity | {"session": "session-B"}
        self.assert_code("claim_conflict", lambda: self.start(other, "change-B"))

    def test_lifecycle_duplicate_and_distinct_payloads_have_correct_event_identity(self):
        self.start()
        handle(self.root, self.payload("UserPromptSubmit", prompt="original"), "codex", "executor-A")
        stop = self.payload("Stop", last_assistant_message="first result", stop_hook_active=False)
        self.assertEqual(handle(self.root, stop, "codex", "executor-A"), {})
        count = self.runtime.snapshot()["event_count"]
        self.assertEqual(handle(self.root, stop, "codex", "executor-A"), {})
        self.assertEqual(self.runtime.snapshot()["event_count"], count)
        self.assertEqual(handle(self.root, stop | {"last_assistant_message": "a distinct result"}, "codex", "executor-A"), {})
        self.assertEqual(self.runtime.snapshot()["event_count"], count + 1)
        explicit = stop | {"event_id": "source-stop-1"}
        handle(self.root, explicit, "codex", "executor-A")
        count = self.runtime.snapshot()["event_count"]
        conflict = handle(self.root, explicit | {"last_assistant_message": "conflicting source content"}, "codex", "executor-A")
        self.assertIn("identity conflict", conflict["systemMessage"])
        self.assertEqual(self.runtime.snapshot()["event_count"], count)

    def test_offline_prompt_duplicate_retains_first_envelope_and_one_correlation(self):
        run = self.start()
        self.runtime.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        self.runtime.close()
        path = self.root / "a0.sqlite3"
        backup = self.root / "offline.sqlite3"
        path.rename(backup)
        prompt = self.payload("UserPromptSubmit", prompt="one source prompt")
        try:
            response = handle(self.root, prompt, "codex", "executor-A", "change-A")
            self.assertIn("pending", response["systemMessage"])
        finally:
            backup.rename(path)
            self.runtime = Runtime(self.root)
        replay(self.root)
        pending = self.runtime.snapshot()["observations_needing_correlation"]
        self.assertEqual(len(pending), 1)
        count = self.runtime.snapshot()["event_count"]
        handle(self.root, prompt, "codex", "executor-A", "change-A")
        self.assertEqual(self.runtime.snapshot()["event_count"], count)
        self.assertEqual(len(self.runtime.snapshot()["observations_needing_correlation"]), 1)
        self.apply("correlate_observation", observation_id=pending[0]["id"], run_id=run["id"],
                   source_ref="fixture:recovered-prompt", reason="Verified original session and retained source payload")
        self.assertEqual(handle(self.root, prompt, "codex", "executor-A", "change-A"), {})
        self.assertEqual(self.runtime.snapshot()["observations_needing_correlation"], [])
        self.apply("pause", change_id="change-A", expected_revision=2,
                   source_ref="fixture:pause-after-correlation", resume_condition="human resumes")
        self.apply("create", change=self.change | {"id": "change-B"})
        second = self.start(change_id="change-B")
        count = self.runtime.snapshot()["event_count"]
        self.assertEqual(handle(self.root, prompt, "codex", "executor-A", "change-B"), {})
        self.assertEqual(self.runtime.snapshot()["event_count"], count)
        self.assertEqual(self.runtime.resolve(self.identity)["id"], second["id"])
        self.assertEqual(list((self.root / "source-conflicts").glob("*.json")), [])

    def test_prompt_retransmission_after_switch_preserves_first_source_and_turn(self):
        self.start()
        prompt = self.payload("UserPromptSubmit", prompt="original A request")
        handle(self.root, prompt, "codex", "executor-A", "change-A")
        original_envelopes = {p.name: p.read_bytes() for p in (self.root / "hook-envelopes").glob("*.json")}
        original_turn = {p.name: p.read_bytes() for p in (self.root / "turn-bindings").glob("*.json")}
        self.apply("pause", change_id="change-A", expected_revision=2,
                   source_ref="fixture:pause-A", resume_condition="human resumes")
        self.apply("create", change=self.change | {"id": "change-B"})
        second = self.start(change_id="change-B")
        count = self.runtime.snapshot()["event_count"]
        self.assertEqual(handle(self.root, prompt, "codex", "executor-A", "change-B"), {})
        self.assertEqual(self.runtime.snapshot()["event_count"], count)
        self.assertEqual(original_envelopes, {p.name: p.read_bytes() for p in (self.root / "hook-envelopes").glob("*.json")})
        self.assertEqual(original_turn, {p.name: p.read_bytes() for p in (self.root / "turn-bindings").glob("*.json")})
        self.assertEqual(self.runtime.resolve(self.identity)["id"], second["id"])
        self.assertEqual(list((self.root / "source-conflicts").glob("*.json")), [])

    def test_offline_explicit_prompt_conflict_returns_structured_subprocess_result(self):
        self.start()
        prompt = self.payload("UserPromptSubmit", event_id="source-prompt-1", prompt="first body")
        handle(self.root, prompt, "codex", "executor-A", "change-A")
        original = {p.name: p.read_bytes() for p in (self.root / "hook-envelopes").glob("*.json")}
        count = self.runtime.snapshot()["event_count"]
        self.runtime.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        self.runtime.close()
        path = self.root / "a0.sqlite3"
        backup = self.root / "offline.sqlite3"
        path.rename(backup)
        try:
            result = subprocess.run([sys.executable, str(Path(__file__).resolve().parents[1] / "tools/a0_runtime_hook.py"),
                                     "--root", str(self.root), "--instance", "executor-A", "--change", "change-A"],
                                    input=json.dumps(prompt | {"prompt": "different conflicting body"}),
                                    capture_output=True, text=True, encoding="utf-8", timeout=5,
                                    creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0)
        finally:
            backup.rename(path)
            self.runtime = Runtime(self.root)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stderr, "")
        self.assertIn("identity conflict", json.loads(result.stdout)["systemMessage"])
        self.assertEqual(self.runtime.snapshot()["event_count"], count)
        self.assertEqual(original, {p.name: p.read_bytes() for p in (self.root / "hook-envelopes").glob("*.json")})
        self.assertEqual(len(list((self.root / "source-conflicts").glob("*.json"))), 1)


if __name__ == "__main__":
    unittest.main()
