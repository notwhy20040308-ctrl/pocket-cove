import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import unittest


def _canonical(value):
    return json.dumps(
        value,
        separators=(",", ":"),
        ensure_ascii=False,
        sort_keys=True,
    )


class ReleaseReceiptTests(unittest.TestCase):
    def test_nested_service_receipt_and_mismatched_versions(self):
        checker = Path(__file__).resolve().parents[1] / "apm" / "release_check.mjs"
        deployment = {
            "kind": "deployment",
            "verdict": "pass",
            "version": "0.18.85",
            "commit": "abc1234def567890abc1234def567890abc12345",
            "verifiedAt": "2026-11-17T00:00:00Z",
            "health": {
                "app": "sample-service",
                "version": "0.18.85",
                "releaseCommit": "abc1234def567890abc1234def567890abc12345",
            },
        }
        original = {
            "outcome": "deployed",
            "service": {
                "version": "0.18.85",
                "releaseCommit": "abc1234def567890abc1234def567890abc12345",
            },
        }
        cases = [(original, True)]
        wrong = json.loads(json.dumps(original))
        wrong["service"]["version"] = "0.18.84"
        cases.append((wrong, False))
        wrong = json.loads(json.dumps(original))
        wrong["commit"] = "different-source"
        cases.append((wrong, False))
        wrong = json.loads(json.dumps(original))
        wrong["outcome"] = "failed"
        cases.append((wrong, False))
        cases.append(({"version": "0.18.85", "commit": original["service"]["releaseCommit"]}, True))

        with tempfile.TemporaryDirectory() as tmp:
            deploy_file = Path(tmp) / "deployment.json"
            deploy_file.write_text(json.dumps(deployment), encoding="utf-8")
            for index, (value, valid) in enumerate(cases):
                with self.subTest(index=index):
                    file = Path(tmp) / f"outcome-{index}.json"
                    file.write_text(json.dumps(value), encoding="utf-8")
                    code = """import {readFileSync} from 'node:fs';
import {pathToFileURL} from 'node:url';
const {assertDeploymentOutcome} = await import(pathToFileURL(process.argv[2]).href);
const deployment = JSON.parse(readFileSync(process.argv[3], 'utf8'));
try {
  assertDeploymentOutcome(deployment, JSON.parse(readFileSync(process.argv[4], 'utf8')));
  console.log(JSON.stringify({version: deployment.version, commit: deployment.commit}));
} catch (error) { console.error(error.message); process.exitCode = 2; }
"""
                    result = subprocess.run(
                        ["node", "--input-type=module", "-e", code, "apm-receipt-probe", str(checker), str(deploy_file), str(file)],
                        capture_output=True,
                        text=True,
                        encoding="utf-8",
                        creationflags=subprocess.CREATE_NO_WINDOW if hasattr(subprocess, "CREATE_NO_WINDOW") else 0,
                    )
                    self.assertEqual(result.returncode, 0 if valid else 2, result.stderr)
                    if valid:
                        adopted = json.loads(result.stdout)
                        self.assertEqual(adopted["version"], "0.18.85")
                        self.assertEqual(adopted["commit"], original["service"]["releaseCommit"])
