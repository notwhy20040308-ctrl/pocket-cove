from __future__ import annotations

import contextlib
import hashlib
import io
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest import mock
import zipfile


REPO_ROOT = Path(__file__).resolve().parent.parent
SCRIPTS_DIR = REPO_ROOT / "scripts"
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import package_gateway_release as packager  # noqa: E402


def make_fake_pe_bytes(machine: int = 0x8664, payload: bytes = b"STUB-NODE-BINARY") -> bytes:
    """Build a minimal valid Windows PE binary header for deterministic testing."""
    pe_offset = 0x40
    dos_header = bytearray(pe_offset)
    dos_header[0:2] = b"MZ"
    struct.pack_into("<I", dos_header, 0x3C, pe_offset)
    coff_header = b"PE\x00\x00" + struct.pack("<H", machine) + b"\x00" * 18
    return bytes(dos_header) + coff_header + payload


def compute_sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def write_text(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def write_bytes(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)


def build_synthetic_repo(root: Path, *, include_tailscale_guide: bool = True) -> None:
    # Valid distributable files
    write_text(root / "START.cmd", "@echo off\r\necho start\r\n")
    write_text(root / "package.json", '{"name":"pocket-cove","license":"Apache-2.0"}\n')
    write_text(root / "LICENSE", "Apache License, Version 2.0\n")
    write_text(root / "NOTICE", "Pocket Cove\n")
    write_text(root / "README.md", "# Pocket Cove\n")
    write_text(root / "config/brand.json", '{"brandName":"Pocket Cove"}\n')
    if include_tailscale_guide:
        write_text(
            root / "docs/guides/remote-access-tailscale.md",
            "# Tailscale Remote Access\n",
        )
    write_text(root / "gateway/main.mjs", "console.log('gateway');\n")
    write_text(root / "gateway/contracts/app-release.json", '{"schemaVersion":1}\n')
    write_text(root / "gateway/adapters/codex/adapter.mjs", "export const ok = true;\n")
    write_text(root / "relay/protocol.mjs", "export const proto = 1;\n")
    write_text(root / "themes/examples/sample.json", '{"theme":"sample"}\n')

    # Decoy secrets, caches, backups, VCS, dependencies, and internal-only modules
    write_text(root / "gateway.json", '{"appKey":"root-secret"}\n')
    write_text(root / "config/brand.internal.json", '{"brandName":"Internal"}\n')
    write_bytes(root / "secret.p12", b"\x30\x82\x01\x02")
    write_text(root / "gateway/gateway.json", '{"appKey":"nested-secret"}\n')
    write_text(root / "gateway/brand.internal.json", '{"internal":true}\n')
    write_bytes(root / "gateway/secret.p12", b"pkcs12")
    write_text(root / "gateway/tls.key", "PRIVATE-KEY")
    write_text(root / "gateway/cert.pem", "PEM-DATA")
    write_text(root / "gateway/vault.password", "super-secret")
    write_text(root / "gateway/main.mjs.bak", "old")
    write_text(root / "gateway/main.mjs.bak2", "older")
    write_bytes(root / "gateway/__pycache__/mod.cpython-314.pyc", b"\x00pyc")
    write_bytes(root / "gateway/stray.pyc", b"\x00pyc")
    write_text(root / "gateway/.git/HEAD", "ref: refs/heads/main\n")
    write_text(root / "gateway/adapters/ai-studio/bridge.mjs", "internal\n")
    write_text(root / "gateway/adapters/lumi/session.mjs", "internal\n")
    write_text(root / "gateway/adapters/cyberlife/core.mjs", "internal\n")
    write_text(root / "gateway/adapters/fridge/api.mjs", "internal\n")
    write_text(root / "gateway/bff/fridge/routes.mjs", "internal\n")
    write_text(root / "relay/node_modules/leftpad/index.js", "module.exports = {};\n")
    write_text(root / "relay/local.secret.json", '{"token":"nope"}\n')


class PackageGatewayReleaseTest(unittest.TestCase):
    def test_lite_standalone_and_sha256sums_end_to_end(self) -> None:
        with tempfile.TemporaryDirectory(prefix="test-pkg-gw-") as tmp:
            tmp_path = Path(tmp)
            repo_dir = tmp_path / "repo"
            out_dir = tmp_path / "out"
            build_synthetic_repo(repo_dir)

            stub_node = tmp_path / "node.exe"
            stub_node_bytes = make_fake_pe_bytes(machine=0x8664, payload=b"FAKE-NODE-22.13.0")
            write_bytes(stub_node, stub_node_bytes)

            fake_apk = tmp_path / "builds" / "pocket-cove-oss-release-v0.1.14.apk"
            write_bytes(fake_apk, b"PK\x03\x04FAKE-APK-BYTES")

            stdout_buf = io.StringIO()
            with mock.patch.object(
                packager, "probe_node_version", return_value=(22, 13, 0)
            ), contextlib.redirect_stdout(stdout_buf):
                rc = packager.main([
                    "--repo", str(repo_dir),
                    "--version", "v0.1.14",
                    "--out-dir", str(out_dir),
                    "--apk", str(fake_apk),
                    "--node-exe", str(stub_node),
                ])

            self.assertEqual(rc, 0)
            summary = json.loads(stdout_buf.getvalue())

            lite_zip_path = out_dir / "pocket-cove-gateway-v0.1.14.zip"
            standalone_zip_path = out_dir / "pocket-cove-gateway-win-x64-standalone-v0.1.14.zip"
            sums_path = out_dir / "SHA256SUMS-v0.1.14.txt"

            self.assertTrue(lite_zip_path.is_file())
            self.assertTrue(standalone_zip_path.is_file())
            self.assertTrue(sums_path.is_file())

            with zipfile.ZipFile(lite_zip_path, "r") as zf:
                lite_names = zf.namelist()
                self.assertEqual(lite_names, sorted(lite_names))
                self.assertIn("START.cmd", lite_names)
                self.assertIn("package.json", lite_names)
                self.assertIn("LICENSE", lite_names)
                self.assertIn("NOTICE", lite_names)
                self.assertIn("README.md", lite_names)
                self.assertIn("config/brand.json", lite_names)
                self.assertIn("docs/guides/remote-access-tailscale.md", lite_names)
                self.assertIn("gateway/main.mjs", lite_names)
                self.assertIn("gateway/release-version.json", lite_names)
                self.assertEqual(
                    json.loads(zf.read("gateway/release-version.json").decode("utf-8")),
                    {"releaseVersion": "0.1.14", "tagName": "v0.1.14"},
                )
                self.assertIn("gateway/contracts/app-release.json", lite_names)
                self.assertIn("gateway/adapters/codex/adapter.mjs", lite_names)
                self.assertIn("relay/protocol.mjs", lite_names)
                self.assertIn("themes/examples/sample.json", lite_names)

                self.assertNotIn("runtime/node.exe", lite_names)
                self.assertNotIn("PORTABLE-README.txt", lite_names)
                for forbidden in (
                    "gateway.json",
                    "gateway/gateway.json",
                    "config/brand.internal.json",
                    "gateway/brand.internal.json",
                    "secret.p12",
                    "gateway/secret.p12",
                    "gateway/tls.key",
                    "gateway/cert.pem",
                    "gateway/vault.password",
                    "gateway/main.mjs.bak",
                    "gateway/main.mjs.bak2",
                    "gateway/__pycache__/mod.cpython-314.pyc",
                    "gateway/stray.pyc",
                    "gateway/.git/HEAD",
                    "gateway/adapters/ai-studio/bridge.mjs",
                    "gateway/adapters/lumi/session.mjs",
                    "gateway/adapters/cyberlife/core.mjs",
                    "gateway/adapters/fridge/api.mjs",
                    "gateway/bff/fridge/routes.mjs",
                    "relay/node_modules/leftpad/index.js",
                    "relay/local.secret.json",
                ):
                    self.assertNotIn(forbidden, lite_names)

                for info in zf.infolist():
                    self.assertEqual(info.date_time, packager.FIXED_ZIP_DATE_TIME)

            with zipfile.ZipFile(standalone_zip_path, "r") as zf:
                standalone_names = zf.namelist()
                self.assertEqual(standalone_names, sorted(standalone_names))
                self.assertEqual(
                    set(standalone_names) - set(lite_names),
                    {"PORTABLE-README.txt", "runtime/node.exe", "runtime/NODEJS-LICENSE.txt"},
                )
                self.assertEqual(zf.read("runtime/node.exe"), stub_node_bytes)
                node_license = zf.read("runtime/NODEJS-LICENSE.txt").decode("utf-8")
                self.assertIn("MIT License", node_license)
                portable_readme = zf.read("PORTABLE-README.txt").decode("utf-8")
                readme_lines = portable_readme.splitlines()
                self.assertEqual(len(readme_lines), 6)
                self.assertIn("START.cmd", portable_readme)
                self.assertIn("Node.js", portable_readme)

            # Verify SHA256SUMS matches actual artifacts and uses APK basename
            lines = sums_path.read_text(encoding="utf-8").splitlines()
            expected_artifacts = {
                fake_apk.name: compute_sha256(fake_apk),
                lite_zip_path.name: compute_sha256(lite_zip_path),
                standalone_zip_path.name: compute_sha256(standalone_zip_path),
            }
            self.assertEqual(len(lines), len(expected_artifacts))
            parsed_names: list[str] = []
            for line in lines:
                digest, filename = line.split("  ", 1)
                self.assertEqual(digest, expected_artifacts[filename])
                parsed_names.append(filename)
            self.assertEqual(parsed_names, sorted(expected_artifacts))

            # Verify concise JSON summary contract
            self.assertEqual(summary["lite_zip"]["file_count"], len(lite_names))
            self.assertEqual(summary["lite_zip"]["bytes"], lite_zip_path.stat().st_size)
            self.assertEqual(summary["standalone_zip"]["file_count"], len(standalone_names))
            self.assertEqual(summary["standalone_zip"]["bytes"], standalone_zip_path.stat().st_size)
            self.assertEqual(summary["standalone_zip"]["node_version"], "22.13.0")
            self.assertEqual(summary["sha256sums"]["entries"], 3)

    def test_deterministic_zip_reproducibility(self) -> None:
        with tempfile.TemporaryDirectory(prefix="test-pkg-repro-") as tmp:
            tmp_path = Path(tmp)
            repo_dir = tmp_path / "repo"
            build_synthetic_repo(repo_dir)
            out1 = tmp_path / "out1"
            out2 = tmp_path / "out2"

            s1 = packager.package_release(
                repo_dir=repo_dir,
                version="v0.1.14",
                out_dir=out1,
                skip_standalone=True,
            )
            s2 = packager.package_release(
                repo_dir=repo_dir,
                version="v0.1.14",
                out_dir=out2,
                skip_standalone=True,
            )
            self.assertEqual(s1["lite_zip"]["sha256"], s2["lite_zip"]["sha256"])
            self.assertEqual(
                (out1 / "pocket-cove-gateway-v0.1.14.zip").read_bytes(),
                (out2 / "pocket-cove-gateway-v0.1.14.zip").read_bytes(),
            )

    def test_skip_standalone_and_missing_optional_guide_graceful(self) -> None:
        with tempfile.TemporaryDirectory(prefix="test-pkg-skip-") as tmp:
            tmp_path = Path(tmp)
            repo_dir = tmp_path / "repo"
            out_dir = tmp_path / "out"
            build_synthetic_repo(repo_dir, include_tailscale_guide=False)

            summary = packager.package_release(
                repo_dir=repo_dir,
                version="v0.1.14-dryrun",
                out_dir=out_dir,
                skip_standalone=True,
            )
            self.assertIsNone(summary["standalone_zip"])
            self.assertIn("docs/guides/remote-access-tailscale.md", summary["missing_optional"])
            self.assertFalse(
                (out_dir / "pocket-cove-gateway-win-x64-standalone-v0.1.14-dryrun.zip").exists()
            )
            sums_lines = (out_dir / "SHA256SUMS-v0.1.14-dryrun.txt").read_text(encoding="utf-8").splitlines()
            self.assertEqual(len(sums_lines), 1)
            self.assertTrue(sums_lines[0].endswith("  pocket-cove-gateway-v0.1.14-dryrun.zip"))

    def test_node_exe_validation_rejects_non_pe_wrong_arch_and_old_version(self) -> None:
        with tempfile.TemporaryDirectory(prefix="test-pkg-node-") as tmp:
            tmp_path = Path(tmp)

            not_pe = tmp_path / "not-pe.exe"
            write_text(not_pe, "not a windows PE binary\n" * 4)
            with self.assertRaises(packager.PackagingError):
                packager.resolve_node_exe(not_pe, version_probe=lambda _p: (22, 13, 0))

            x86_pe = tmp_path / "x86-node.exe"
            write_bytes(x86_pe, make_fake_pe_bytes(machine=0x014C))
            with self.assertRaises(packager.PackagingError):
                packager.resolve_node_exe(x86_pe, version_probe=lambda _p: (22, 13, 0))

            x64_pe = tmp_path / "node.exe"
            write_bytes(x64_pe, make_fake_pe_bytes(machine=0x8664))
            with self.assertRaises(packager.PackagingError):
                packager.resolve_node_exe(x64_pe, version_probe=lambda _p: (22, 12, 9))

            resolved_path, resolved_ver = packager.resolve_node_exe(
                x64_pe, version_probe=lambda _p: (22, 13, 0)
            )
            self.assertEqual(resolved_path, x64_pe.resolve())
            self.assertEqual(resolved_ver, (22, 13, 0))

    def test_archive_validator_blocks_all_forbidden_patterns(self) -> None:
        forbidden_cases = [
            "gateway.json",
            "gateway/gateway.json",
            "config/brand.internal.json",
            "gateway/client.p12",
            "gateway/server.key",
            "gateway/ca.pem",
            "gateway/secret.password",
            ".git/config",
            "relay/node_modules/pkg/index.js",
            "gateway/__pycache__/a.pyc",
            "gateway/adapters/lumi/index.mjs",
            "gateway/adapters/ai-studio/index.mjs",
            "gateway/adapters/cyberlife/index.mjs",
            "gateway/adapters/fridge/index.mjs",
            "gateway/main.mjs.bak",
            "runtime/node.exe",
        ]
        for bad_path in forbidden_cases:
            with self.subTest(bad_path=bad_path):
                with self.assertRaises(packager.PackagingError):
                    packager.validate_archive_entries(
                        ["START.cmd", bad_path],
                        allow_runtime_node=False,
                    )

        # runtime/node.exe is permitted only in standalone mode
        packager.validate_archive_entries(
            ["START.cmd", "PORTABLE-README.txt", "runtime/node.exe"],
            allow_runtime_node=True,
        )


if __name__ == "__main__":
    unittest.main()
