"""Unit tests for scripts/doc_drift_check.py."""
from __future__ import annotations

import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPTS_DIR = ROOT / "scripts"
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import doc_drift_check  # noqa: E402


class DocDriftTest(unittest.TestCase):
    def _init_temp_repo(self) -> Path:
        temp = tempfile.TemporaryDirectory(dir=ROOT / "tests")
        self.addCleanup(temp.cleanup)
        repo = Path(temp.name)
        self._git(repo, "init")
        self._git(repo, "config", "user.name", "Test Bot")
        self._git(repo, "config", "user.email", "test@example.local")
        return repo

    def _git(self, repo: Path, *args: str) -> str:
        res = doc_drift_check.run_git(repo, list(args))
        return res.stdout.strip()

    def _write_and_commit(self, repo: Path, files: dict[str, str], message: str) -> str:
        for rel, content in files.items():
            target = repo / rel
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8")
        self._git(repo, "add", *files.keys())
        self._git(repo, "commit", "-m", message)
        return self._git(repo, "rev-parse", "HEAD")

    def _run_cli(self, *args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [sys.executable, "-B", "-X", "utf8", str(ROOT / "scripts/doc_drift_check.py"), *args],
            cwd=str(ROOT),
            env=doc_drift_check.clean_git_env(),
            capture_output=True,
            text=True,
            encoding="utf-8",
        )

    def test_code_ahead_and_auto_clear_with_write_marks(self):
        repo = self._init_temp_repo()
        config = {
            "schemaVersion": 1,
            "project": "sample",
            "validators": [],
            "links": [
                {
                    "id": "api-contract",
                    "docPaths": ["docs/api.md"],
                    "codePatterns": ["src/api/**"],
                    "commitsAheadThreshold": 1,
                    "suggestedAction": "Update docs/api.md",
                }
            ],
            "externalLinks": [
                {
                    "id": "missing-external",
                    "repoName": "NonExistent",
                    "repoPath": "./does-not-exist-repo",
                    "optional": True,
                    "docPaths": ["docs/ext.md"],
                    "codePatterns": ["src/**"],
                }
            ],
        }
        self._write_and_commit(
            repo,
            {
                "docs/doc-code-links.json": json.dumps(config, indent=2),
                "docs/api.md": "# API v1\n",
                "src/api/routes.py": "ROUTES = ['/v1']\n",
            },
            "initial commit",
        )

        marks_file = repo / "var/drift-marks.json"
        # Initially clean
        proc0 = self._run_cli("--check", "--json", "--strict", "--repo", str(repo), "--write-marks", str(marks_file))
        self.assertEqual(proc0.returncode, 0, proc0.stderr)
        report0 = json.loads(proc0.stdout)
        self.assertEqual(report0["activeCount"], 0)
        self.assertEqual(report0["externalRules"][0]["status"], "skipped")

        # Update code after doc -> triggers code_ahead mark
        self._write_and_commit(
            repo,
            {"src/api/routes.py": "ROUTES = ['/v1', '/v2']\n"},
            "add v2 route",
        )
        self._write_and_commit(
            repo,
            {"src/api/auth.py": "AUTH = True\n"},
            "add auth module",
        )

        proc1 = self._run_cli("--check", "--json", "--strict", "--repo", str(repo), "--write-marks", str(marks_file))
        self.assertEqual(proc1.returncode, 2, proc1.stderr)
        report1 = json.loads(proc1.stdout)
        self.assertEqual(report1["activeCount"], 1)
        mark = report1["marks"][0]
        self.assertEqual(mark["ruleId"], "api-contract")
        self.assertEqual(mark["docPath"], "docs/api.md")
        self.assertEqual(mark["status"], "needs_review")
        self.assertEqual(mark["reason"], "code_ahead")
        self.assertEqual(mark["commitsAhead"], 2)
        self.assertIn("src/api/routes.py", mark["changedCodeFiles"])
        self.assertIn("src/api/auth.py", mark["changedCodeFiles"])
        first_detected = mark["firstDetectedAt"]
        self.assertTrue(first_detected)

        # Re-running preserves firstDetectedAt on ongoing mark
        proc1b = self._run_cli("--check", "--json", "--advisory", "--repo", str(repo), "--write-marks", str(marks_file))
        self.assertEqual(proc1b.returncode, 0, proc1b.stderr)
        report1b = json.loads(proc1b.stdout)
        self.assertEqual(report1b["marks"][0]["firstDetectedAt"], first_detected)

        # Update doc -> mark auto-clears and increments resolvedCount
        self._write_and_commit(
            repo,
            {"docs/api.md": "# API v2\nDocumented /v2 and auth.\n"},
            "sync api doc",
        )
        proc2 = self._run_cli("--check", "--json", "--strict", "--repo", str(repo), "--write-marks", str(marks_file))
        self.assertEqual(proc2.returncode, 0, proc2.stderr)
        report2 = json.loads(proc2.stdout)
        self.assertEqual(report2["activeCount"], 0)
        self.assertEqual(report2["resolvedCount"], 1)
        self.assertEqual(report2["resolvedIds"], ["api-contract:docs/api.md"])
        persisted = json.loads(marks_file.read_text(encoding="utf-8"))
        self.assertEqual(persisted["activeCount"], 0)
        self.assertEqual(persisted["marks"], [])
        self.assertEqual(persisted["resolvedCount"], 1)

    def test_renamed_and_deleted_code_files_flagged(self):
        repo = self._init_temp_repo()
        config = {
            "schemaVersion": 1,
            "project": "sample-rd",
            "validators": [],
            "links": [
                {
                    "id": "rename-rule",
                    "docPaths": ["docs/rename.md"],
                    "codePatterns": ["src/mod/**"],
                },
                {
                    "id": "delete-rule",
                    "docPaths": ["docs/delete.md"],
                    "codePatterns": ["src/del/**"],
                },
            ],
        }
        self._write_and_commit(
            repo,
            {
                "docs/doc-code-links.json": json.dumps(config, indent=2),
                "docs/rename.md": "# Rename Doc\n",
                "docs/delete.md": "# Delete Doc\n",
                "src/mod/alpha.py": "def alpha():\n    return 'alpha-payload-for-rename-detection'\n",
                "src/del/beta.py": "def beta():\n    return 42\n",
            },
            "initial commit",
        )

        # Rename src/mod/alpha.py -> src/mod/alpha_v2.py
        self._git(repo, "mv", "src/mod/alpha.py", "src/mod/alpha_v2.py")
        self._git(repo, "commit", "-m", "rename alpha")

        # Delete src/del/beta.py
        self._git(repo, "rm", "src/del/beta.py")
        self._git(repo, "commit", "-m", "delete beta")

        proc = self._run_cli("--check", "--json", "--repo", str(repo))
        self.assertEqual(proc.returncode, 0, proc.stderr)
        report = json.loads(proc.stdout)
        by_rule = {m["ruleId"]: m for m in report["marks"]}

        self.assertIn("rename-rule", by_rule)
        self.assertEqual(by_rule["rename-rule"]["reason"], "renamed_or_deleted")
        self.assertTrue(
            any(
                item.get("status", "").startswith("R")
                and item.get("oldPath") == "src/mod/alpha.py"
                and item.get("newPath") == "src/mod/alpha_v2.py"
                for item in by_rule["rename-rule"]["renamedOrDeletedFiles"]
            ),
            by_rule["rename-rule"]["renamedOrDeletedFiles"],
        )

        self.assertIn("delete-rule", by_rule)
        self.assertEqual(by_rule["delete-rule"]["reason"], "renamed_or_deleted")
        self.assertTrue(
            any(
                item.get("status") == "D" and item.get("path") == "src/del/beta.py"
                for item in by_rule["delete-rule"]["renamedOrDeletedFiles"]
            ),
            by_rule["delete-rule"]["renamedOrDeletedFiles"],
        )

    def test_clean_git_env_strips_temp_config_preserves_proxy_and_certs(self):
        dirty_env = {
            "PATH": "/usr/bin",
            "GIT_CONFIG_COUNT": "2",
            "GIT_CONFIG_KEY_0": "http.extraheader",
            "GIT_CONFIG_VALUE_0": "",
            "GIT_CONFIG_KEY_1": "safe.directory",
            "GIT_CONFIG_VALUE_1": "*",
            "GIT_CONFIG_PARAMETERS": "'core.autocrlf=false'",
            "HTTP_PROXY": "http://127.0.0.1:7890",
            "HTTPS_PROXY": "http://127.0.0.1:7890",
            "NO_PROXY": "127.0.0.1,localhost",
            "SSL_CERT_FILE": "/etc/ssl/certs/ca.pem",
            "REQUESTS_CA_BUNDLE": "/etc/ssl/certs/ca.pem",
            "NODE_EXTRA_CA_CERTS": "/etc/ssl/certs/corp-ca.pem",
        }
        cleaned = doc_drift_check.clean_git_env(dirty_env)

        for stripped in (
            "GIT_CONFIG_COUNT",
            "GIT_CONFIG_KEY_0",
            "GIT_CONFIG_VALUE_0",
            "GIT_CONFIG_KEY_1",
            "GIT_CONFIG_VALUE_1",
            "GIT_CONFIG_PARAMETERS",
        ):
            self.assertNotIn(stripped, cleaned)

        for preserved in (
            "PATH",
            "HTTP_PROXY",
            "HTTPS_PROXY",
            "NO_PROXY",
            "SSL_CERT_FILE",
            "REQUESTS_CA_BUNDLE",
            "NODE_EXTRA_CA_CERTS",
        ):
            self.assertEqual(cleaned.get(preserved), dirty_env[preserved])

    def test_runs_cleanly_against_real_repo_with_json(self):
        proc = self._run_cli("--check", "--json", "--repo", str(ROOT))
        self.assertEqual(proc.returncode, 0, proc.stderr)
        report = json.loads(proc.stdout)
        self.assertEqual(report["schemaVersion"], 1)
        self.assertIsInstance(report["validators"], list)
        self.assertGreaterEqual(len(report["validators"]), 2)
        self.assertIsInstance(report["rules"], list)
        self.assertGreaterEqual(len(report["rules"]), 6)
        self.assertIsInstance(report["marks"], list)
        for mark in report["marks"]:
            self.assertEqual(mark["status"], "needs_review")
            self.assertIn(
                mark["reason"],
                {
                    "code_ahead",
                    "renamed_or_deleted",
                    "missing_doc",
                    "validator_failed",
                    "symbol_missing",
                    "unmapped_intent",
                },
            )

    def test_item_symbol_level_drift_precision_unmapped_intent_and_auto_clear(self):
        repo = self._init_temp_repo()
        config = {
            "schemaVersion": 1,
            "project": "sample-items",
            "validators": [],
            "links": [
                {
                    "id": "interaction-inventory",
                    "docPaths": ["docs/interaction-inventory.md"],
                    "codePatterns": ["src/**"],
                    "itemMapPath": "docs/interaction-code-map.json",
                    "commitsAheadThreshold": 1,
                }
            ],
        }
        item_map = {
            "schemaVersion": 1,
            "docPath": "docs/interaction-inventory.md",
            "intentCoverage": {
                "file": "src/PocketIntent.kt",
                "interfaceName": "PocketIntent",
                "ignoredIntents": ["Dismiss"],
            },
            "items": [
                {
                    "id": "H01",
                    "title": "Alpha Action",
                    "intents": ["AlphaIntent"],
                    "anchors": [{"file": "src/Screen.kt", "symbols": ["alphaAction"]}],
                },
                {
                    "id": "H02",
                    "title": "Beta Action",
                    "intents": ["BetaIntent"],
                    "anchors": [{"file": "src/Screen.kt", "symbols": ["betaAction"]}],
                },
            ],
        }
        screen_v1 = (
            "package demo\n\n"
            "fun alphaAction() {\n"
            "    val x = 1\n"
            "}\n\n"
            "fun betaAction() {\n"
            "    val y = 2\n"
            "}\n"
        )
        intents_v1 = (
            "package demo\n\n"
            "internal sealed interface PocketIntent {\n"
            "    data object AlphaIntent : PocketIntent\n"
            "    data object BetaIntent : PocketIntent\n"
            "    data object Dismiss : PocketIntent\n"
            "}\n"
        )
        self._write_and_commit(
            repo,
            {
                "docs/doc-code-links.json": json.dumps(config, indent=2),
                "docs/interaction-code-map.json": json.dumps(item_map, indent=2),
                "docs/interaction-inventory.md": "# Inventory v1\n",
                "src/Screen.kt": screen_v1,
                "src/PocketIntent.kt": intents_v1,
            },
            "initial commit",
        )

        marks_file = repo / "var/drift-marks.json"
        proc0 = self._run_cli("--check", "--json", "--strict", "--repo", str(repo), "--write-marks", str(marks_file))
        self.assertEqual(proc0.returncode, 0, proc0.stderr)
        self.assertEqual(json.loads(proc0.stdout)["activeCount"], 0)

        # Modify ONLY alphaAction in Screen.kt -> H01 flagged, H02 NOT flagged
        screen_v2 = screen_v1.replace("val x = 1", "val x = 42")
        self._write_and_commit(repo, {"src/Screen.kt": screen_v2}, "modify alphaAction only")

        proc1 = self._run_cli("--check", "--json", "--strict", "--repo", str(repo), "--write-marks", str(marks_file))
        self.assertEqual(proc1.returncode, 2, proc1.stderr)
        report1 = json.loads(proc1.stdout)
        by_id1 = {m["id"]: m for m in report1["marks"]}
        self.assertIn("interaction-item:H01", by_id1)
        self.assertNotIn("interaction-item:H02", by_id1)
        self.assertEqual(by_id1["interaction-item:H01"]["reason"], "code_ahead")
        self.assertEqual(by_id1["interaction-item:H01"]["matchedSymbols"], ["Screen.kt#alphaAction"])

        # Add unmapped intent + remove betaAction symbol
        intents_v2 = intents_v1.replace(
            "    data object Dismiss : PocketIntent\n",
            "    data object UnboundIntent : PocketIntent\n    data object Dismiss : PocketIntent\n",
        )
        screen_v3 = "package demo\n\nfun alphaAction() {\n    val x = 42\n}\n"
        self._write_and_commit(
            repo,
            {"src/PocketIntent.kt": intents_v2, "src/Screen.kt": screen_v3},
            "add unmapped intent and delete betaAction",
        )

        proc2 = self._run_cli("--check", "--json", "--strict", "--repo", str(repo), "--write-marks", str(marks_file))
        self.assertEqual(proc2.returncode, 2, proc2.stderr)
        by_id2 = {m["id"]: m for m in json.loads(proc2.stdout)["marks"]}
        self.assertIn("interaction-intent:UnboundIntent", by_id2)
        self.assertEqual(by_id2["interaction-intent:UnboundIntent"]["reason"], "unmapped_intent")
        self.assertIn("interaction-item:H02", by_id2)
        self.assertEqual(by_id2["interaction-item:H02"]["reason"], "symbol_missing")

        # Sync docs, restore betaAction, bind UnboundIntent -> all marks auto-clear
        item_map["items"][1]["intents"].append("UnboundIntent")
        self._write_and_commit(
            repo,
            {
                "src/Screen.kt": screen_v2,
                "docs/interaction-code-map.json": json.dumps(item_map, indent=2),
                "docs/interaction-inventory.md": "# Inventory v2 synced\n",
            },
            "sync interaction docs and bindings",
        )

        proc3 = self._run_cli("--check", "--json", "--strict", "--repo", str(repo), "--write-marks", str(marks_file))
        self.assertEqual(proc3.returncode, 0, proc3.stderr)
        report3 = json.loads(proc3.stdout)
        self.assertEqual(report3["activeCount"], 0)
        self.assertIn("interaction-item:H01", report3["resolvedIds"])
        self.assertIn("interaction-item:H02", report3["resolvedIds"])
        self.assertIn("interaction-intent:UnboundIntent", report3["resolvedIds"])


if __name__ == "__main__":
    unittest.main()
