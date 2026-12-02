"""Unit and counterexample tests for OTA retention and two-tier disk hygiene."""
from __future__ import annotations

import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[1]


def _load_module(name: str, rel_path: str):
    path = REPO_ROOT / rel_path
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


ota_retention = _load_module("test_ota_retention_mod", "gateway/tools/releases/ota_retention.py")
publish_app_update = _load_module("test_publish_app_update_mod", "gateway/tools/releases/publish_app_update.py")
disk_hygiene = _load_module("test_disk_hygiene_mod", "scripts/disk_hygiene_check.py")


def _write_json(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def _set_mtime(path: Path, ts: float) -> None:
    os.utime(path, (ts, ts))


def _make_ota_version(
    directory: Path,
    vc: int,
    *,
    mtime: float,
    deltas: list[dict] | None = None,
    omit_deltas: bool = False,
    payload_bytes: bytes = b"APK-BYTES",
) -> dict:
    apk_path = directory / f"{vc}.apk"
    apk_path.write_bytes(payload_bytes + str(vc).encode())
    _set_mtime(apk_path, mtime)
    digest = hashlib.sha256(apk_path.read_bytes()).hexdigest()
    manifest = {
        "packageName": "com.lumi.agentpocket",
        "versionCode": vc,
        "versionName": f"1.0.{vc}",
        "sha256": digest,
        "signerSha256": "a" * 64,
        "bytes": apk_path.stat().st_size,
    }
    if not omit_deltas:
        manifest["deltas"] = deltas or []
    json_path = directory / f"{vc}.json"
    _write_json(json_path, manifest)
    _set_mtime(json_path, mtime)
    for delta in deltas or []:
        if isinstance(delta, dict) and isinstance(delta.get("sha256"), str) and len(delta["sha256"]) == 64:
            sha = delta["sha256"]
            bsdiff_path = directory / f"{vc}.{sha}.bsdiff"
            bsdiff_path.write_bytes(b"BSDIFF40-FAKE")
            _set_mtime(bsdiff_path, mtime)
    return manifest


class OtaRetentionTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = Path(tempfile.mkdtemp(prefix="ota-retention-test-"))
        self.addCleanup(lambda: shutil.rmtree(self.tmp, ignore_errors=True))

    def test_protects_current_rollback_latest_n_delta_bases_and_grace_window(self) -> None:
        now = 2_000_000_000.0
        old_mtime = now - 7200.0
        recent_mtime = now - 120.0  # Inside 600s grace window

        delta_sha_200 = "1" * 64
        delta_sha_198 = "2" * 64

        _make_ota_version(self.tmp, 198, mtime=old_mtime, deltas=[{"baseVersionCode": 197, "sha256": delta_sha_198}])
        _make_ota_version(self.tmp, 200, mtime=old_mtime, omit_deltas=True)  # Older manifest omitting optional deltas
        _make_ota_version(self.tmp, 201, mtime=old_mtime)
        _make_ota_version(self.tmp, 202, mtime=recent_mtime)
        _make_ota_version(self.tmp, 203, mtime=old_mtime)
        _make_ota_version(self.tmp, 204, mtime=old_mtime)
        m205 = _make_ota_version(
            self.tmp,
            205,
            mtime=old_mtime,
            deltas=[{"baseVersionCode": 200, "sha256": delta_sha_200}],
        )
        _write_json(self.tmp / "current.json", m205)
        _write_json(self.tmp / "backups" / "rollback-201.json", {"versionCode": 201})

        plan = ota_retention.plan_ota_retention(self.tmp, keep_versions=2, grace_seconds=600, now=now)
        self.assertTrue(plan["safeToPrune"])

        candidate_names = {c["name"] for c in plan["candidates"]}
        self.assertEqual(
            candidate_names,
            {"203.apk", "203.json", "198.apk", "198.json", f"198.{delta_sha_198}.bsdiff"},
        )

        result = ota_retention.apply_ota_prune_plan(self.tmp, plan, grace_seconds=600, now=now)
        self.assertTrue(result["applied"])
        self.assertEqual(result["errors"], [])

        for must_exist in (
            "current.json",
            "205.apk",
            "205.json",
            f"205.{delta_sha_200}.bsdiff",
            "204.apk",
            "204.json",
            "202.apk",
            "202.json",
            "201.apk",
            "201.json",
            "200.apk",
            "200.json",
        ):
            self.assertTrue((self.tmp / must_exist).is_file(), f"protected artifact disappeared: {must_exist}")

        for must_be_gone in ("203.apk", "203.json", "198.apk", "198.json", f"198.{delta_sha_198}.bsdiff"):
            self.assertFalse((self.tmp / must_be_gone).exists(), f"candidate was not deleted: {must_be_gone}")

    def test_corrupt_manifest_skips_pruning_safely(self) -> None:
        now = 2_000_000_000.0
        old_mtime = now - 7200.0
        _make_ota_version(self.tmp, 100, mtime=old_mtime)
        _make_ota_version(self.tmp, 101, mtime=old_mtime)
        _make_ota_version(self.tmp, 102, mtime=old_mtime)
        (self.tmp / "current.json").write_text("{corrupt json", encoding="utf-8")

        plan = ota_retention.plan_ota_retention(self.tmp, keep_versions=1, grace_seconds=600, now=now)
        self.assertFalse(plan["safeToPrune"])
        self.assertEqual(plan["candidates"], [])

        res = ota_retention.apply_ota_prune_plan(self.tmp, plan, grace_seconds=600, now=now)
        self.assertTrue(res["skipped"])
        self.assertTrue((self.tmp / "100.apk").is_file())

    def test_gpt_counterexample_malformed_deltas_fails_closed(self) -> None:
        """GPT D2 counterexample: malformed deltas entry or non-list deltas MUST mark safeToPrune=False."""
        now = 2_000_000_000.0
        old_mtime = now - 7200.0

        for idx, bad_deltas in enumerate([
            [{"baseVersionCode": "1", "sha256": "1" * 64}],  # string baseVersionCode
            [{"baseVersionCode": 1}],                        # missing sha256/file
            ["not-a-dict"],                                  # non-dict entry
            "not-a-list",                                    # non-list deltas
            [{"baseVersionCode": True, "sha256": "1" * 64}], # bool is subclass of int!
        ]):
            ch = self.tmp / f"case-{idx}"
            ch.mkdir()
            _make_ota_version(ch, 1, mtime=old_mtime)
            m2 = _make_ota_version(ch, 2, mtime=old_mtime)
            m2["deltas"] = bad_deltas
            _write_json(ch / "2.json", m2)
            _write_json(ch / "current.json", m2)

            plan = ota_retention.plan_ota_retention(ch, keep_versions=1, grace_seconds=0, now=now)
            self.assertFalse(plan["safeToPrune"], f"case {idx} must fail closed")
            self.assertEqual(plan["candidates"], [], f"case {idx} must yield 0 candidates")

            applied = ota_retention.prune_ota_directory(ch, keep_versions=1, grace_seconds=0, now=now)
            self.assertTrue(applied["skipped"])
            self.assertTrue((ch / "1.apk").is_file(), f"case {idx} must NOT delete 1.apk")
            self.assertTrue((ch / "1.json").is_file(), f"case {idx} must NOT delete 1.json")

    def test_identity_bound_unlink_rejects_replaced_file_and_hardlink(self) -> None:
        now = 2_000_000_000.0
        old_mtime = now - 7200.0
        _make_ota_version(self.tmp, 1, mtime=old_mtime)
        m2 = _make_ota_version(self.tmp, 2, mtime=old_mtime)
        _write_json(self.tmp / "current.json", m2)

        # Hardlink 1.apk -> must be protected as hardlink and never pruned
        alias = self.tmp / "precious-hardlink.apk"
        os.link(self.tmp / "1.apk", alias)
        plan = ota_retention.plan_ota_retention(self.tmp, keep_versions=1, grace_seconds=0, now=now)
        self.assertTrue(plan["safeToPrune"])
        self.assertNotIn("1.apk", {c["name"] for c in plan["candidates"]})
        os.unlink(alias)

        # Now plan with nlink=1, then replace file with different inode before apply
        plan2 = ota_retention.plan_ota_retention(self.tmp, keep_versions=1, grace_seconds=0, now=now)
        self.assertIn("1.apk", {c["name"] for c in plan2["candidates"]})
        replacement = self.tmp / "temp-replacement.apk"
        replacement.write_bytes(b"REPLACED-NEW-CONTENT")
        _set_mtime(replacement, old_mtime)
        os.replace(replacement, self.tmp / "1.apk")

        res = ota_retention.apply_ota_prune_plan(self.tmp, plan2, grace_seconds=0, now=now)
        self.assertTrue(any("identity changed" in err for err in res["errors"]))
        self.assertTrue((self.tmp / "1.apk").is_file())

    def test_publish_app_update_with_keep_versions_prunes_safely_inside_lock(self) -> None:
        old_mtime = time.time() - 7200.0
        rel_dir = self.tmp / "app-releases-v2"
        rel_dir.mkdir()
        _make_ota_version(rel_dir, 10, mtime=old_mtime)
        _make_ota_version(rel_dir, 11, mtime=old_mtime)
        m12 = _make_ota_version(rel_dir, 12, mtime=old_mtime)
        _write_json(rel_dir / "current.json", m12)

        staged_apk = self.tmp / "new-13.apk"
        staged_apk.write_bytes(b"NEW-SIGNED-APK-13")
        sha13 = hashlib.sha256(staged_apk.read_bytes()).hexdigest()

        fake_record = {
            "packageName": "com.lumi.agentpocket",
            "versionCode": 13,
            "versionName": "1.0.13",
            "sha256": sha13,
            "signerSha256": "a" * 64,
            "bytes": staged_apk.stat().st_size,
        }

        with mock.patch.object(publish_app_update, "verify", return_value=dict(fake_record)):
            record = publish_app_update.publish(
                staged_apk,
                rel_dir,
                self.tmp,
                "a" * 64,
                update_signer=None,
                keep_versions=2,
                prune_grace_seconds=600,
            )

        self.assertEqual(record["versionCode"], 13)
        self.assertIsNone(record.get("retentionError"))
        self.assertTrue((rel_dir / "13.apk").is_file())
        self.assertTrue((rel_dir / "12.apk").is_file())
        self.assertFalse((rel_dir / "10.apk").exists())
        self.assertFalse((rel_dir / "11.apk").exists())

    def test_publish_app_update_isolates_retention_error_after_current_committed(self) -> None:
        """D2: A failure during post-publish retention MUST NOT report a committed publish as failed."""
        old_mtime = time.time() - 7200.0
        rel_dir = self.tmp / "app-releases-v2"
        rel_dir.mkdir()
        m12 = _make_ota_version(rel_dir, 12, mtime=old_mtime)
        _write_json(rel_dir / "current.json", m12)

        staged_apk = self.tmp / "new-13.apk"
        staged_apk.write_bytes(b"NEW-SIGNED-APK-13")
        sha13 = hashlib.sha256(staged_apk.read_bytes()).hexdigest()
        fake_record = {
            "packageName": "com.lumi.agentpocket",
            "versionCode": 13,
            "versionName": "1.0.13",
            "sha256": sha13,
            "signerSha256": "a" * 64,
            "bytes": staged_apk.stat().st_size,
        }

        real_loader = publish_app_update._load_sibling_module

        def fake_loader(name, filename):
            mod = real_loader(name, filename)
            if filename == "ota_retention.py":
                def boom(*_args, **_kwargs):
                    raise RuntimeError("simulated retention boom")
                mod.prune_ota_directory = boom
            return mod

        with mock.patch.object(publish_app_update, "verify", return_value=dict(fake_record)), \
             mock.patch.object(publish_app_update, "_load_sibling_module", side_effect=fake_loader):
            record = publish_app_update.publish(
                staged_apk,
                rel_dir,
                self.tmp,
                "a" * 64,
                update_signer=None,
                keep_versions=2,
                prune_grace_seconds=600,
            )

        # Publish succeeded and committed current.json cleanly; retentionError captured separately!
        self.assertEqual(record["versionCode"], 13)
        self.assertIn("simulated retention boom", record["retentionError"])
        committed = json.loads((rel_dir / "current.json").read_text(encoding="utf-8"))
        self.assertEqual(committed["versionCode"], 13)
        self.assertNotIn("retentionError", committed)

    def test_publish_app_update_skips_pruning_when_kept_manifest_corrupt(self) -> None:
        old_mtime = time.time() - 7200.0
        rel_dir = self.tmp / "app-releases-v2"
        rel_dir.mkdir()
        _make_ota_version(rel_dir, 10, mtime=old_mtime)
        _make_ota_version(rel_dir, 11, mtime=old_mtime)
        m12 = _make_ota_version(rel_dir, 12, mtime=old_mtime)
        _write_json(rel_dir / "current.json", m12)
        (rel_dir / "12.json").write_text("{corrupt", encoding="utf-8")

        staged_apk = self.tmp / "new-13.apk"
        staged_apk.write_bytes(b"NEW-SIGNED-APK-13")
        sha13 = hashlib.sha256(staged_apk.read_bytes()).hexdigest()
        fake_record = {
            "packageName": "com.lumi.agentpocket",
            "versionCode": 13,
            "versionName": "1.0.13",
            "sha256": sha13,
            "signerSha256": "a" * 64,
            "bytes": staged_apk.stat().st_size,
        }

        with mock.patch.object(publish_app_update, "verify", return_value=dict(fake_record)):
            record = publish_app_update.publish(
                staged_apk,
                rel_dir,
                self.tmp,
                "a" * 64,
                update_signer=None,
                keep_versions=2,
                prune_grace_seconds=600,
            )

        self.assertEqual(record["versionCode"], 13)
        self.assertTrue((rel_dir / "13.apk").is_file())
        self.assertTrue((rel_dir / "10.apk").is_file())
        self.assertTrue((rel_dir / "11.apk").is_file())


class DiskHygieneTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = Path(tempfile.mkdtemp(prefix="disk-hygiene-test-"))
        self.addCleanup(lambda: shutil.rmtree(self.tmp, ignore_errors=True))

    def _setup_fixture_data_dir(self, now: float) -> tuple[Path, Path, Path]:
        old_mtime = now - 48 * 3600.0
        recent_mtime = now - 600.0

        data_dir = self.tmp / "data"
        releases_dir = data_dir / "releases"
        runtime_dir = releases_dir / "coordination-runtime" / "runtime"
        runtime_dir.mkdir(parents=True)

        for rel_name in (
            "gateway-current",
            "gateway-previous",
            "gateway-legacy-45899",
            "gateway-task-only",
            "gateway-pending-sealed",
            "gateway-manual-backup",
            "gateway-explicit-retired",
        ):
            d = releases_dir / rel_name / "next" / "gateway"
            d.mkdir(parents=True)
            (d / "main.mjs").write_text("// stub\n", encoding="utf-8")

        # Sealed pending release has release.json, NOT yet activated
        _write_json(releases_dir / "gateway-pending-sealed" / "release.json", {"schemaVersion": 1})
        # Explicitly retired directory has .retired.json marker
        _write_json(releases_dir / "gateway-explicit-retired" / disk_hygiene.RETIRED_RELEASE_MARKER, {"retiredAt": "2026-11-01"})

        _write_json(data_dir / "gateway.json", {
            "port": 8899,
            "runtimeDirectory": "releases/coordination-runtime/runtime",
            "gatewayEntry": str(releases_dir / "gateway-current" / "next" / "gateway" / "main.mjs"),
        })

        rel_manifest = releases_dir / "gateway-current" / "release.json"
        _write_json(rel_manifest, {
            "schemaVersion": 1,
            "next": {"entry": str(releases_dir / "gateway-current" / "next" / "gateway" / "main.mjs")},
            "previous": {"entry": str(releases_dir / "gateway-previous" / "next" / "gateway" / "main.mjs")},
        })
        _write_json(runtime_dir / "latest-gateway-release.json", {
            "schemaVersion": 1,
            "releaseRef": str(rel_manifest),
        })

        # OTA directory: 204 (current, delta base=200!), 203 (latest 2), 202 (old unreferenced), 200 (live delta base!)
        ota_dir = data_dir / "app-releases-v2"
        ota_dir.mkdir(parents=True)
        delta_sha = "3" * 64
        _make_ota_version(ota_dir, 200, mtime=old_mtime)
        _make_ota_version(ota_dir, 202, mtime=old_mtime)
        _make_ota_version(ota_dir, 203, mtime=old_mtime)
        m204 = _make_ota_version(
            ota_dir,
            204,
            mtime=old_mtime,
            deltas=[{"baseVersionCode": 200, "sha256": delta_sha}],
        )
        _write_json(ota_dir / "current.json", m204)

        # Broken dev channel without current.json -> MUST still be reported with safeToPrune=False
        dev_dir = ota_dir / "dev"
        dev_dir.mkdir()
        (dev_dir / "10.apk").write_bytes(b"DEV-APK")

        # Test dirs
        tests_dir = self.tmp / "tests-root"
        (tests_dir / "delta-updates-20261124" / "tools").mkdir(parents=True)
        tools_bin = tests_dir / "delta-updates-20261124" / "tools" / "bsdiff.exe"
        tools_bin.write_bytes(b"TOOLS")
        _set_mtime(tools_bin, old_mtime)
        _set_mtime(tests_dir / "delta-updates-20261124", old_mtime)

        # Tool-marked disposable temp dir (no evidence files, old)
        disposable_temp = tests_dir / "agent-pocket-tmp-old123"
        disposable_temp.mkdir(parents=True)
        marker = disposable_temp / disk_hygiene.DISPOSABLE_TEMP_MARKER
        marker.write_text("disposable\n", encoding="utf-8")
        scratch = disposable_temp / "scratch.tmp"
        scratch.write_bytes(b"SCRATCH-DATA")
        _set_mtime(marker, old_mtime)
        _set_mtime(scratch, old_mtime)
        _set_mtime(disposable_temp, old_mtime)

        # Temp-named dir containing only report.md (evidence!) -> MUST NEVER be eligible
        evidence_dir = tests_dir / "media-stale123"
        evidence_dir.mkdir(parents=True)
        rep = evidence_dir / "report.md"
        rep.write_text("# Evidence Report\n", encoding="utf-8")
        _set_mtime(rep, old_mtime)
        _set_mtime(evidence_dir, old_mtime)

        # Recent disposable dir
        recent_temp = tests_dir / "media-recent123"
        recent_temp.mkdir(parents=True)
        recent_marker = recent_temp / disk_hygiene.DISPOSABLE_TEMP_MARKER
        recent_marker.write_text("disposable\n", encoding="utf-8")
        _set_mtime(recent_marker, recent_mtime)
        _set_mtime(recent_temp, recent_mtime)

        repo_dir = self.tmp / "no-repo"
        return data_dir, tests_dir, repo_dir

    def test_counterexample_1_missing_gateway_json_sets_protection_incomplete_and_zero_eligible(self) -> None:
        """GPT Counterexample 1: Missing gateway.json & empty tasks -> protectionComplete=False, 0 eligible."""
        data_dir = self.tmp / "empty-data"
        (data_dir / "releases" / "active-placeholder").mkdir(parents=True)
        (data_dir / "releases" / "pending-release").mkdir(parents=True)
        (data_dir / "releases" / "ops-backup").mkdir(parents=True)

        report = disk_hygiene.inspect_gateway_releases(
            data_dir,
            scheduled_tasks_provider=lambda: {"ok": True, "error": None, "tasks": []},
            process_provider=lambda _ports: {"ok": True, "ipv4Ok": True, "ipv6Ok": True, "error": None, "processes": []},
        )
        self.assertFalse(report["protectionComplete"])
        self.assertEqual(report["mode"], "report_only")
        self.assertEqual(report["eligibleForApply"], [])
        self.assertEqual(report["candidates"], [])
        self.assertFalse(report["sources"]["gatewayConfig"]["ok"])
        self.assertFalse(report["sources"]["releaseManifest"]["ok"])

    def test_counterexample_2_pending_sealed_and_manual_releases_never_eligible_and_apply_report_only(self) -> None:
        """GPT Counterexample 2 + D1: Pending sealed release & manual dirs NEVER eligible; gateway releases strictly report-only."""
        now = 2_000_000_000.0
        data_dir, tests_dir, repo_dir = self._setup_fixture_data_dir(now)

        def fake_tasks():
            return {
                "ok": True,
                "error": None,
                "tasks": [
                    {
                        "taskName": "\\AgentPocketHelper",
                        "taskToRun": f'python.exe "{data_dir}/releases/gateway-task-only/worker.py"',
                        "startIn": "",
                    }
                ],
            }

        def fake_procs(_ports):
            return {
                "ok": True,
                "ipv4Ok": True,
                "ipv6Ok": True,
                "error": None,
                "processes": [
                    {
                        "pid": 45899,
                        "name": "node.exe",
                        "ports": [45899],
                        "imagePath": "C:/Program Files/nodejs/node.exe",
                        "commandLine": f'node.exe "{data_dir}/releases/gateway-legacy-45899/next/infra/tailscale_private_ingress.mjs" 45899',
                    }
                ],
            }

        report = disk_hygiene.build_hygiene_report(
            data_dir=data_dir,
            repo=repo_dir,
            tests_dir=tests_dir,
            keep_ota_versions=2,
            ota_grace_seconds=600,
            test_age_hours=24.0,
            now=now,
            scheduled_tasks_provider=fake_tasks,
            process_provider=fake_procs,
        )

        # Gateway releases: protectionComplete=True, mode strictly report_only, eligibleForApply ALWAYS empty!
        gw = report["gatewayReleases"]
        self.assertTrue(gw["protectionComplete"])
        self.assertEqual(gw["mode"], "report_only")
        self.assertEqual(gw["eligibleForApply"], [])
        protected_by_name = {p["name"]: p["reasons"] for p in gw["protected"]}
        self.assertIn("pending_or_sealed_release", protected_by_name["gateway-pending-sealed"])
        self.assertIn("unknown_or_manual_directory", protected_by_name["gateway-manual-backup"])
        self.assertIn("gateway-legacy-45899", protected_by_name)
        self.assertIn("gateway-current", protected_by_name)
        self.assertIn("gateway-previous", protected_by_name)
        self.assertIn("gateway-task-only", protected_by_name)
        self.assertEqual([c["name"] for c in gw["advisoryCandidates"]], ["gateway-explicit-retired"])

        # Dev OTA channel without current.json MUST still be reported (safeToPrune=False)
        self.assertIn("dev", report["otaReleases"]["channels"])
        self.assertFalse(report["otaReleases"]["channels"]["dev"]["safeToPrune"])

        # Apply (--apply --yes default): deletes ONLY verified OTA candidates; NEVER deletes releases/ or test dirs!
        applied = disk_hygiene.apply_hygiene_plan(
            report,
            data_dir=data_dir,
            repo=repo_dir,
            tests_dir=tests_dir,
            ota_grace_seconds=600,
            test_age_hours=24.0,
            now=now,
            scheduled_tasks_provider=fake_tasks,
            process_provider=fake_procs,
        )

        # ALL gateway release dirs MUST survive --apply (including explicitly retired!)
        for rel in (
            "gateway-legacy-45899",
            "gateway-current",
            "gateway-previous",
            "gateway-task-only",
            "gateway-pending-sealed",
            "gateway-manual-backup",
            "gateway-explicit-retired",
        ):
            self.assertTrue((data_dir / "releases" / rel).is_dir(), f"gateway release must never be auto-deleted: {rel}")

        # Live delta-base 200.apk MUST survive; stale unreferenced 202.apk pruned cleanly under lock!
        self.assertTrue((data_dir / "app-releases-v2" / "200.apk").is_file())
        self.assertTrue((data_dir / "app-releases-v2" / "200.json").is_file())
        self.assertFalse((data_dir / "app-releases-v2" / "202.apk").exists())
        # Broken dev channel untouched
        self.assertTrue((data_dir / "app-releases-v2" / "dev" / "10.apk").is_file())
        # Test dirs untouched by default apply
        self.assertTrue((tests_dir / "agent-pocket-tmp-old123").is_dir())
        self.assertTrue((tests_dir / "media-stale123" / "report.md").is_file())
        self.assertGreater(applied["reclaimedBytes"], 0)

    def test_counterexample_4_temp_named_dir_with_report_md_or_png_never_eligible(self) -> None:
        """GPT Counterexample 4 + D4: Temp-named dir with report.md or *.png is NEVER eligible even at age=0 + opt-in."""
        now = 2_000_000_000.0
        tests_dir = self.tmp / "tests-evidence"

        # Case A: temp-named dir containing only report.md (even WITH disposable marker!)
        d_md = tests_dir / "media-evidence-md"
        d_md.mkdir(parents=True)
        (d_md / "report.md").write_text("# Keep me\n", encoding="utf-8")
        (d_md / disk_hygiene.DISPOSABLE_TEMP_MARKER).write_text("marker", encoding="utf-8")

        # Case B: temp-named dir containing a PNG screenshot
        d_png = tests_dir / "media-evidence-png"
        d_png.mkdir(parents=True)
        (d_png / "shot.png").write_bytes(b"\x89PNG")
        (d_png / disk_hygiene.DISPOSABLE_TEMP_MARKER).write_text("marker", encoding="utf-8")

        # Case C: unmarked historical dir
        d_hist = tests_dir / "media-unmarked"
        d_hist.mkdir(parents=True)
        (d_hist / "scratch.tmp").write_text("old", encoding="utf-8")

        # Case D: genuinely tool-marked disposable dir with zero evidence files
        d_ok = tests_dir / "agent-pocket-tmp-clean"
        d_ok.mkdir(parents=True)
        (d_ok / disk_hygiene.DISPOSABLE_TEMP_MARKER).write_text("disposable", encoding="utf-8")
        (d_ok / "scratch.bin").write_bytes(b"12345")

        res = disk_hygiene.inspect_test_temp_dirs(tests_dir, min_age_hours=0.0, now=now)
        self.assertEqual(res["mode"], "report_only")
        self.assertEqual(res["eligibleForApply"], [])
        self.assertEqual([c["name"] for c in res["candidates"]], ["agent-pocket-tmp-clean"])

        protected = {p["name"]: p["reasons"] for p in res["protected"]}
        self.assertIn("contains_evidence_or_report_artifact", protected["media-evidence-md"])
        self.assertIn("contains_evidence_or_report_artifact", protected["media-evidence-png"])
        self.assertIn("not_tool_marked_disposable", protected["media-unmarked"])

        # Opt-in delete removes ONLY d_ok; evidence dirs MUST survive!
        fake_report = {
            "gatewayReleases": {},
            "otaReleases": {"channels": {}},
            "worktrees": {},
            "testTempDirs": res,
        }
        applied = disk_hygiene.apply_hygiene_plan(
            fake_report,
            tests_dir=tests_dir,
            test_age_hours=0.0,
            allow_test_temp_delete=True,
            now=now,
        )
        self.assertFalse(d_ok.exists())
        self.assertTrue((d_md / "report.md").is_file())
        self.assertTrue((d_png / "shot.png").is_file())
        self.assertTrue(d_hist.is_dir())
        self.assertEqual(applied["status"], "ok")

    def test_win32_tcp_port_masking_retry_and_schtasks_decoding(self) -> None:
        """P0-2 + D5 + P1-2: Masked dwLocalPort, bounded retry on rc=122, OEM CSV decoding & malformed row fail-closed."""
        # 0x00010050 -> low 16 bits = 0x0050 (network byte order = 0x5000 = 80? Wait: ntohs(0x5000) == 80; ntohs(0x0050) == 20480!)
        # Verify masking avoids OverflowError and matches socket.ntohs(low16)!
        raw_port_80 = 0x00010000 | socket.htons(80)
        self.assertEqual(disk_hygiene.extract_win32_tcp_port(raw_port_80), 80)
        self.assertEqual(disk_hygiene.extract_win32_tcp_port(0x00010050), socket.ntohs(0x0050))

        # Bounded 3-attempt retry on rc == 122
        attempts = {"n": 0}

        def fake_table(buf, size_ref, _order, _family, _cls, _res):
            attempts["n"] += 1
            if buf is None:
                size_ref._obj.value = 16
                return 122
            if attempts["n"] <= 3:
                size_ref._obj.value = 32
                return 122
            return 0

        ok, _raw, rc = disk_hygiene._query_extended_tcp_table(fake_table, socket.AF_INET, max_attempts=3)
        self.assertTrue(ok)
        self.assertEqual(rc, 0)
        self.assertEqual(attempts["n"], 4)  # 1 size probe + 3 attempts

        # Exhausting retries fails closed
        def always_122(buf, size_ref, *_rest):
            size_ref._obj.value = 32
            return 122

        ok2, _raw2, rc2 = disk_hygiene._query_extended_tcp_table(always_122, socket.AF_INET6, max_attempts=3)
        self.assertFalse(ok2)
        self.assertEqual(rc2, 122)

        # Schtasks GBK/OEM decoding preserves localized paths without U+FFFD replacement
        header = '"HostName","TaskName","Next Run Time","Status","Logon Mode","Last Run Time","Last Result","Author","Task To Run","Start In"\r\n'
        row = '"PC","\\中文任务","N/A","Ready","Interactive","N/A","0","User","python D:\\用户\\releases\\gw-zh\\run.py","D:\\用户"\r\n'
        gbk_bytes = (header + row).encode("gbk")
        parsed = disk_hygiene.parse_schtasks_csv_bytes(gbk_bytes)
        self.assertTrue(parsed["ok"])
        self.assertEqual(len(parsed["tasks"]), 1)
        self.assertIn("gw-zh", disk_hygiene.extract_release_names(parsed["tasks"][0]["taskToRun"]))

        # Malformed CSV row MUST fail closed!
        malformed_bytes = (header + '"ONLY","THREE","COLS"\r\n').encode("utf-8")
        parsed_bad = disk_hygiene.parse_schtasks_csv_bytes(malformed_bytes)
        self.assertFalse(parsed_bad["ok"])
        self.assertIn("malformed", parsed_bad["error"])

    def test_worktree_audit_checks_ignored_files_age_and_stays_report_only_by_default(self) -> None:
        now = 2_000_000_000.0
        old_ts = now - 48 * 3600.0
        recent_ts = now - 300.0

        repo = self.tmp / "repo"
        repo.mkdir()
        disk_hygiene.run_git(repo, ["init", "-b", "main"])
        disk_hygiene.run_git(repo, ["config", "user.email", "test@example.com"])
        disk_hygiene.run_git(repo, ["config", "user.name", "Test"])
        (repo / ".gitignore").write_text(".env\n", encoding="utf-8")
        (repo / "README.md").write_text("root\n", encoding="utf-8")
        disk_hygiene.run_git(repo, ["add", ".gitignore", "README.md"])
        disk_hygiene.run_git(repo, ["commit", "-m", "init"])

        wt_old_clean = self.tmp / "wt-old-clean"
        wt_fresh_clean = self.tmp / "wt-fresh-clean"
        wt_ignored_env = self.tmp / "wt-ignored-env"
        wt_unmerged = self.tmp / "wt-unmerged"
        wt_iss227 = self.tmp / "iss227-public-pending"

        disk_hygiene.run_git(repo, ["worktree", "add", "-b", "feat/old-clean", str(wt_old_clean), "main"])
        disk_hygiene.run_git(repo, ["worktree", "add", "-b", "feat/fresh-clean", str(wt_fresh_clean), "main"])
        disk_hygiene.run_git(repo, ["worktree", "add", "-b", "feat/ignored-env", str(wt_ignored_env), "main"])
        (wt_ignored_env / ".env").write_text("SECRET=1\n", encoding="utf-8")
        disk_hygiene.run_git(repo, ["worktree", "add", "-b", "feat/unmerged", str(wt_unmerged), "main"])
        (wt_unmerged / "new.txt").write_text("unmerged\n", encoding="utf-8")
        disk_hygiene.run_git(wt_unmerged, ["add", "new.txt"])
        disk_hygiene.run_git(wt_unmerged, ["commit", "-m", "unmerged work"])
        disk_hygiene.run_git(repo, ["worktree", "add", "-b", "feat/iss227-public-pending", str(wt_iss227), "main"])

        # Age back wt_old_clean and wt_ignored_env to 48h ago; keep wt_fresh_clean at 5m ago
        for wt_dir, ts in [(wt_old_clean, old_ts), (wt_ignored_env, old_ts), (wt_fresh_clean, recent_ts)]:
            for p in [wt_dir, *wt_dir.rglob("*")]:
                try:
                    _set_mtime(p, ts)
                except OSError:
                    pass

        wt_report = disk_hygiene.inspect_worktrees(repo, min_age_hours=24.0, now=now)
        self.assertTrue(wt_report["ok"])
        self.assertEqual(wt_report["mode"], "report_only")
        self.assertEqual(wt_report["eligibleForApply"], [])
        self.assertEqual([c["path"] for c in wt_report["candidates"]], [wt_old_clean.resolve().as_posix()])

        protected_by_path = {p["path"]: p["reasons"] for p in wt_report["protected"]}
        self.assertIn("recent_worktree_activity", protected_by_path[wt_fresh_clean.resolve().as_posix()])
        self.assertIn("ignored_files_present", protected_by_path[wt_ignored_env.resolve().as_posix()])
        self.assertIn("unmerged_commits_outside_main", protected_by_path[wt_unmerged.resolve().as_posix()])
        self.assertTrue(any("iss227-public-pending" in r for r in protected_by_path[wt_iss227.resolve().as_posix()]))

    def test_junction_target_is_never_deleted_and_hardlink_is_refused(self) -> None:
        if sys.platform != "win32":
            self.skipTest("Windows junction test")
        external_target = self.tmp / "external-precious-target"
        external_target.mkdir()
        precious_file = external_target / "do-not-delete.txt"
        precious_file.write_text("KEEP ME", encoding="utf-8")

        doomed_dir = self.tmp / "doomed-temp"
        doomed_dir.mkdir()
        (doomed_dir / "temp.txt").write_text("temp", encoding="utf-8")
        junction_path = doomed_dir / "linked-deps"
        subprocess.run(
            ["cmd.exe", "/d", "/c", "mklink", "/J", str(junction_path), str(external_target)],
            check=True,
            capture_output=True,
            creationflags=subprocess.CREATE_NO_WINDOW,
        )

        disk_hygiene.safe_rmtree_no_follow(doomed_dir)
        self.assertFalse(doomed_dir.exists())
        self.assertTrue(precious_file.is_file(), "junction target file must NEVER be deleted")
        self.assertEqual(precious_file.read_text(encoding="utf-8"), "KEEP ME")

        # Hardlinked file inside tree MUST be refused (never chmod or unlink shared inode)
        hard_dir = self.tmp / "hard-temp"
        hard_dir.mkdir()
        os.link(precious_file, hard_dir / "shared.txt")
        with self.assertRaises(ValueError):
            disk_hygiene.safe_rmtree_no_follow(hard_dir)
        self.assertTrue(precious_file.is_file())

    def test_oss_portability_nonexistent_data_dir_walks_usage_anchor_and_cli_guards(self) -> None:
        missing_nested = self.tmp / "does" / "not" / "exist" / "yet"
        report = disk_hygiene.build_hygiene_report(
            data_dir=missing_nested,
            repo=self.tmp / "no-repo",
            tests_dir=self.tmp / "no-tests",
            scheduled_tasks_provider=lambda: {"ok": True, "error": None, "tasks": []},
            process_provider=lambda _ports: {"ok": True, "ipv4Ok": True, "ipv6Ok": True, "error": None, "processes": []},
        )
        self.assertIn("freeGiB", report["drive"])
        self.assertIn("totalGiB", report["drive"])
        self.assertTrue(Path(report["drive"]["anchor"]).exists())

        rc = disk_hygiene.main(["--apply", "--no-write", "--data-dir", str(self.tmp)])
        self.assertEqual(rc, 1)


if __name__ == "__main__":
    unittest.main()
