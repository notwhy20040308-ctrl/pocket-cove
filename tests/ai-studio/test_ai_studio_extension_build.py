"""Offline checks for first install and in-place upgrade with synthetic settings."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

BUILD = Path(__file__).resolve().parents[2] / "gateway/adapters/ai-studio/extension/build.py"


class UnpackedExtension(unittest.TestCase):
    def test_bootstrap_then_upgrade(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp) / "extension"
            cmd = [sys.executable, "-B", str(BUILD)]
            subprocess.run([*cmd, "--bootstrap", folder], check=True)
            worker = folder / "background.js"
            manifest = folder / "manifest.json"
            content = folder / "content.js"
            page_mirror = folder / "page-mirror.js"
            self.assertEqual({p.name for p in folder.iterdir()}, {p.name for p in (worker, content, page_mirror, manifest)})
            original = worker.read_text("utf-8")
            declarations = original.splitlines()[:2]
            self.assertEqual(declarations, ['const GATEWAY_BASE = "http://127.0.0.1:8899";', 'const STUDIO_KEY = "";'])
            self.assertEqual(json.loads(manifest.read_bytes())["host_permissions"],
                             ["http://127.0.0.1:8899/*", "https://aistudio.google.com/*"])
            settings = ['const GATEWAY_BASE = "http://localhost:18999";', 'const STUDIO_KEY = "synthetic-test-only";']
            edited = original.replace(declarations[0], settings[0], 1).replace(declarations[1], settings[1], 1)
            worker.write_bytes(edited.encode())
            refusal = subprocess.run([*cmd, "--bootstrap", folder], capture_output=True)
            self.assertNotEqual(refusal.returncode, 0)
            self.assertEqual(worker.read_text("utf-8"), edited)
            old_content = content.read_bytes()
            for mode in (["--upgrade"], []):
                subprocess.run([*cmd, *mode, folder], check=True)
                self.assertEqual(worker.read_text("utf-8"), edited)
                self.assertEqual(content.read_bytes(), old_content)
                self.assertEqual(json.loads(manifest.read_bytes())["host_permissions"][0], "http://localhost:18999/*")
            for script in (worker, content):
                subprocess.run(["node", "--check", script], check=True)

    def test_config_discovery_default_destination_overrides_and_rotation(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            config = directory / "gateway.json"
            output = directory / "extensions/ai-studio-bridge"
            main_key, old_key = 'synthetic-key-with-a-quote-"12345678', "discard-this-secret-from-old-config"
            data = {"host": "0.0.0.0", "port": 17899, "appKey": "unrelated-secret",
                    "aiStudioBridge": {"browserKey": old_key}, "aiStudio": {"browserKey": main_key}}
            config.write_text(json.dumps(data), encoding="utf-8-sig")
            env = {k: v for k, v in os.environ.items() if k not in ("AGENT_POCKET_PORT", "AGENT_POCKET_HOST")}
            env["AGENT_POCKET_CONFIG"] = str(config)
            cmd = [sys.executable, "-B", str(BUILD)]

            def run(args, key, base, folder=output, **overrides):
                result = subprocess.run([*cmd, *args], env={**env, **overrides}, capture_output=True)
                self.assertEqual(result.returncode, 0)
                self.assertNotIn(key.encode(), result.stdout + result.stderr)
                worker = (folder / "background.js").read_text("utf-8")
                self.assertEqual(worker.splitlines()[:2], [f"const GATEWAY_BASE = {json.dumps(base)};",
                                                           f"const STUDIO_KEY = {json.dumps(key)};"])
                manifest = (folder / "manifest.json").read_text("utf-8")
                self.assertEqual(json.loads(manifest)["host_permissions"], [base + "/*", "https://aistudio.google.com/*"])
                self.assertNotIn(key, manifest + (folder / "content.js").read_text("utf-8"))
                self.assertNotIn(data["appKey"], worker)
                return worker

            run(["--from-gateway-config", config], main_key, "http://127.0.0.1:17899")
            first = run([], main_key, "http://127.0.0.1:27899", AGENT_POCKET_PORT="27899")
            self.assertEqual(run([], main_key, "http://127.0.0.1:27899", AGENT_POCKET_PORT="27899"), first)
            del data["aiStudio"]
            config.write_text(json.dumps(data), encoding="utf-8")
            run([], old_key, "http://127.0.0.1:17899")
            key = "12345678-local-synthetic-override-12345678"
            custom = directory / "custom"
            run(["--gateway-base", "http://localhost:29899/", "--studio-key", key, custom],
                key, "http://localhost:29899", custom, AGENT_POCKET_CONFIG=str(directory / "missing"))
            run(["--from-gateway-config", config, "--studio-key", key], key, "http://[::1]:17899",
                AGENT_POCKET_HOST="::1")

    def test_invalid_config_or_remote_origin_preserves_existing_installation(self):
        with tempfile.TemporaryDirectory() as temp:
            config = Path(temp) / "gateway.json"
            directory = Path(temp) / "extension"
            cmd = [sys.executable, "-B", str(BUILD)]
            subprocess.run([*cmd, "--bootstrap", directory], check=True)
            previous = {p.name: p.read_bytes() for p in directory.iterdir()}
            secret = "private-synthetic-token-only-for-fixture"
            env = {k: v for k, v in os.environ.items() if k not in ("AGENT_POCKET_PORT", "AGENT_POCKET_HOST")}
            for data, args in [
                ({"aiStudio": {}, "aiStudioBridge": {"browserKey": secret}}, []),
                ({"aiStudio": {"browserKey": "short-key"}}, []),
                ({"port": 0, "aiStudio": {"browserKey": secret}}, []),
                ({"aiStudio": {"browserKey": secret}}, ["--gateway-base", "http://127.0.0.1@remote.invalid:8899"]),
                ({"aiStudio": {"browserKey": secret}}, ["--gateway-base", "https://remote.invalid"]),
            ]:
                config.write_text(json.dumps(data), encoding="utf-8")
                reply = subprocess.run([*cmd, "--from-gateway-config", config, *args, directory], env=env, capture_output=True)
                self.assertNotEqual(reply.returncode, 0)
                self.assertNotIn(secret.encode(), reply.stdout + reply.stderr)
                self.assertEqual({p.name: p.read_bytes() for p in directory.iterdir()}, previous)

    def test_upgrade_requires_existing_settings(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            worker = folder / "background.js"
            worker.write_bytes(b"// incomplete installation")
            result = subprocess.run([sys.executable, "-B", str(BUILD), "--upgrade", folder], capture_output=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(worker.read_bytes(), b"// incomplete installation")
            self.assertEqual(list(folder.iterdir()), [worker])


if __name__ == "__main__":
    unittest.main()
