#!/usr/bin/env python3
"""Deterministic dual-tier Portable Gateway Release Packager for Pocket Cove.

Pure Python 3 stdlib, Windows-safe UTF-8, zero PowerShell.

Builds in --out-dir:
  1. pocket-cove-gateway-<version>.zip
     Lite bundle (~2 MB) with START.cmd, package.json, docs, config/brand.json,
     gateway/, and optional relay/ & themes/, strictly stripped of secrets and
     internal-only modules.
  2. pocket-cove-gateway-win-x64-standalone-<version>.zip (unless --skip-standalone)
     Exact same files as the lite bundle plus verified Windows x64 runtime/node.exe
     (Node.js >= 22.13.0) and a 5-line bilingual PORTABLE-README.txt.
  3. SHA256SUMS-<version>.txt
     Sorted `<sha256>  <filename>` manifest covering --apk (if provided) and all
     generated ZIP artifacts.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
import fnmatch
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
from typing import Callable, Iterable
import zipfile


MIN_NODE_VERSION = (22, 13, 0)
PE_MACHINE_AMD64 = 0x8664
FIXED_ZIP_DATE_TIME = (2025, 1, 1, 0, 0, 0)
ZIP_COMPRESS_LEVEL = 9
HASH_CHUNK_BYTES = 1024 * 1024

VERSION_TOKEN_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
NODE_VERSION_RE = re.compile(r"^v?(\d+)\.(\d+)\.(\d+)(?:[+-].*)?$")

REQUIRED_ROOT_FILES = (
    "START.cmd",
    "package.json",
)

OPTIONAL_ROOT_FILES = (
    "LICENSE",
    "NOTICE",
    "README.md",
    "config/brand.json",
    "docs/guides/remote-access-tailscale.md",
)

REQUIRED_DIRS = ("gateway",)
OPTIONAL_DIRS = ("relay", "themes")

EXCLUDED_DIR_NAMES = frozenset({
    ".git",
    "node_modules",
    "__pycache__",
    ".pytest_cache",
    ".mypy_cache",
    ".ruff_cache",
    ".venv",
    "venv",
})

EXCLUDED_SUBTREES = (
    "gateway/adapters/ai-studio",
    "gateway/adapters/lumi",
    "gateway/adapters/cyberlife",
    "gateway/adapters/fridge",
    "gateway/bff/fridge",
)

FORBIDDEN_BASENAMES = frozenset({
    "gateway.json",
    "brand.internal.json",
    "local.properties",
    "agent-pocket-update-root.txt",
    ".env",
    ".ds_store",
    "thumbs.db",
    "control.json",
    "secret.json",
    "secrets.json",
    "credentials.json",
    "auth.json",
    "token.json",
    "tokens.json",
    "pairing.json",
})

FORBIDDEN_EXTENSIONS = frozenset({
    ".pyc",
    ".pyo",
    ".p12",
    ".pfx",
    ".key",
    ".pem",
    ".password",
    ".keystore",
    ".jks",
    ".sqlite",
    ".sqlite3",
    ".db",
    ".apk",
    ".aab",
})

FORBIDDEN_UNCONDITIONAL_GLOBS = (
    "*.bak*",
    ".env.*",
)

FORBIDDEN_PERSONAL_JSON_GLOBS = (
    "*.internal.json",
    "*.secret.json",
    "*.secrets.json",
    "*.local.json",
    "*.private.json",
    "gateway.*.json",
)

EXECUTABLE_EXTENSIONS = frozenset({".cmd", ".bat", ".sh", ".exe"})

PORTABLE_README_ARCNAME = "PORTABLE-README.txt"
RELEASE_VERSION_ARCNAME = "gateway/release-version.json"
RUNTIME_NODE_ARCNAME = "runtime/node.exe"
RUNTIME_NODE_LICENSE_ARCNAME = "runtime/NODEJS-LICENSE.txt"

PORTABLE_README_BYTES = (
    "Pocket Cove Gateway — Windows Portable Standalone Bundle / Windows 零安装便携版\r\n"
    "No Node.js installation required (includes bundled runtime\\node.exe). / 无需安装 Node.js（已内置 runtime\\node.exe）。\r\n"
    "1. Unzip this folder anywhere -> 2. Double-click START.cmd -> 3. Scan the QR code in Pocket Cove App.\r\n"
    "1. 解压到任意目录 -> 2. 双击 START.cmd 启动 -> 3. 用手机 Pocket Cove App 扫码配对。\r\n"
    "Remote 5G access guide / 5G 远程访问指南: docs\\guides\\remote-access-tailscale.md\r\n"
    "Node.js runtime license / Node.js 运行时许可: runtime\\NODEJS-LICENSE.txt\r\n"
).encode("utf-8")

NODEJS_MIT_NOTICE_BYTES = (
    "Node.js Runtime Bundled Notice (MIT License)\n"
    "\n"
    "This standalone bundle redistributes an unmodified official Node.js binary\n"
    "(runtime/node.exe) under the MIT License:\n"
    "  Copyright Node.js contributors. All rights reserved.\n"
    "  https://github.com/nodejs/node/blob/main/LICENSE\n"
    "\n"
    "Permission is hereby granted, free of charge, to any person obtaining a copy\n"
    "of this software and associated documentation files (the \"Software\"), to\n"
    "deal in the Software without restriction, including without limitation the\n"
    "rights to use, copy, modify, merge, publish, distribute, sublicense, and/or\n"
    "sell copies of the Software, and to permit persons to whom the Software is\n"
    "furnished to do so, subject to the following conditions:\n"
    "\n"
    "The above copyright notice and this permission notice shall be included in\n"
    "all copies or substantial portions of the Software.\n"
    "\n"
    "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR\n"
    "IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,\n"
    "FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE\n"
    "AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER\n"
    "LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING\n"
    "FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS\n"
    "IN THE SOFTWARE.\n"
).encode("utf-8")


class PackagingError(RuntimeError):
    """Actionable failure during release packaging."""


@dataclass(frozen=True)
class ArchiveEntry:
    arcname: str
    source_path: Path | None = None
    inline_bytes: bytes | None = None

    def read_bytes(self) -> bytes:
        if self.inline_bytes is not None:
            return self.inline_bytes
        if self.source_path is None:
            raise PackagingError(f"Archive entry {self.arcname} has neither source_path nor inline_bytes")
        return self.source_path.read_bytes()


def configure_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if callable(reconfigure):
            try:
                reconfigure(encoding="utf-8", errors="replace")
            except OSError:
                pass


def to_posix(rel_path: str | Path) -> str:
    raw = str(rel_path).replace("\\", "/")
    while raw.startswith("./"):
        raw = raw[2:]
    return raw


def validate_version(version: str) -> str:
    clean = version.strip()
    if not clean or not VERSION_TOKEN_RE.match(clean) or ".." in clean:
        raise PackagingError(
            f"Invalid --version {version!r}: expected 1-64 characters of [A-Za-z0-9._-] without '..'."
        )
    return clean


def forbidden_reason(arcname: str, *, allow_runtime_node: bool = False) -> str | None:
    """Return a human-readable violation reason if arcname must never be packaged."""
    if not arcname:
        return "empty archive path"
    if "\\" in arcname or arcname.startswith("/"):
        return f"non-canonical archive path ({arcname})"

    parts = arcname.split("/")
    if any(part in ("", ".", "..") for part in parts):
        return f"unsafe path segment ({arcname})"

    lower_posix = arcname.lower()
    lower_parts = [part.lower() for part in parts]

    if allow_runtime_node and arcname in (RUNTIME_NODE_ARCNAME, RUNTIME_NODE_LICENSE_ARCNAME):
        return None
    if not allow_runtime_node and lower_posix in (RUNTIME_NODE_ARCNAME, RUNTIME_NODE_LICENSE_ARCNAME.lower()):
        return "runtime/* standalone files are only allowed in the standalone bundle"

    for seg in lower_parts[:-1]:
        if seg in EXCLUDED_DIR_NAMES:
            return f"forbidden directory ({seg}/)"

    for subtree in EXCLUDED_SUBTREES:
        if lower_posix == subtree or lower_posix.startswith(subtree + "/"):
            return f"excluded internal subtree ({subtree})"

    base = lower_parts[-1]
    if base in EXCLUDED_DIR_NAMES:
        return f"forbidden path ({base})"
    if base in FORBIDDEN_BASENAMES:
        return f"forbidden secret/config filename ({base})"

    ext = Path(base).suffix.lower()
    if ext in FORBIDDEN_EXTENSIONS:
        return f"forbidden extension ({ext})"

    for pattern in FORBIDDEN_UNCONDITIONAL_GLOBS:
        if fnmatch.fnmatchcase(base, pattern):
            return f"forbidden filename pattern ({pattern})"

    if not base.endswith(".example.json"):
        for pattern in FORBIDDEN_PERSONAL_JSON_GLOBS:
            if fnmatch.fnmatchcase(base, pattern):
                return f"forbidden personal JSON pattern ({pattern})"

    return None


def validate_archive_entries(
    arcnames: Iterable[str],
    *,
    allow_runtime_node: bool = False,
) -> None:
    seen: set[str] = set()
    violations: list[str] = []
    for name in arcnames:
        if name in seen:
            violations.append(f"duplicate archive entry: {name}")
            continue
        seen.add(name)
        reason = forbidden_reason(name, allow_runtime_node=allow_runtime_node)
        if reason is not None:
            violations.append(f"{name}: {reason}")
    if violations:
        details = "; ".join(violations[:10])
        suffix = f" (+{len(violations) - 10} more)" if len(violations) > 10 else ""
        raise PackagingError(f"Forbidden archive entries detected: {details}{suffix}")


def _is_excluded_subtree(rel_dir_posix: str) -> bool:
    lower = rel_dir_posix.lower()
    for subtree in EXCLUDED_SUBTREES:
        if lower == subtree or lower.startswith(subtree + "/"):
            return True
    return False


def collect_lite_entries(repo_dir: Path) -> tuple[list[ArchiveEntry], list[str]]:
    """Collect sorted, validated ArchiveEntry items for the lite gateway bundle."""
    repo = repo_dir.resolve()
    if not repo.is_dir():
        raise PackagingError(f"Repository directory does not exist: {repo}")

    entries_by_arcname: dict[str, ArchiveEntry] = {}
    missing_optional: list[str] = []

    for rel in REQUIRED_ROOT_FILES:
        full = repo / rel
        if not full.is_file():
            raise PackagingError(f"Required file missing in repository: {rel} ({full})")
        entries_by_arcname[rel] = ArchiveEntry(arcname=rel, source_path=full)

    for rel in OPTIONAL_ROOT_FILES:
        full = repo / rel
        if full.is_file():
            entries_by_arcname[rel] = ArchiveEntry(arcname=rel, source_path=full)
        else:
            missing_optional.append(rel)

    for dir_name in REQUIRED_DIRS + OPTIONAL_DIRS:
        root_dir = repo / dir_name
        if not root_dir.is_dir():
            if dir_name in REQUIRED_DIRS:
                raise PackagingError(f"Required directory missing in repository: {dir_name}/ ({root_dir})")
            missing_optional.append(f"{dir_name}/")
            continue

        dir_file_count = 0
        for current_root, dirnames, filenames in os.walk(root_dir, topdown=True, followlinks=False):
            current_path = Path(current_root)
            rel_dir = to_posix(current_path.relative_to(repo))

            kept_dirs: list[str] = []
            for dname in sorted(dirnames):
                if dname.lower() in EXCLUDED_DIR_NAMES:
                    continue
                child_rel = f"{rel_dir}/{dname}"
                if _is_excluded_subtree(child_rel):
                    continue
                if (current_path / dname).is_symlink():
                    continue
                kept_dirs.append(dname)
            dirnames[:] = kept_dirs

            for fname in sorted(filenames):
                full_file = current_path / fname
                if full_file.is_symlink() or not full_file.is_file():
                    continue
                arcname = f"{rel_dir}/{fname}"
                if forbidden_reason(arcname, allow_runtime_node=False) is not None:
                    continue
                entries_by_arcname[arcname] = ArchiveEntry(arcname=arcname, source_path=full_file)
                dir_file_count += 1

        if dir_name in REQUIRED_DIRS and dir_file_count == 0:
            raise PackagingError(f"Required directory {dir_name}/ produced 0 packageable files")

    ordered = [entries_by_arcname[k] for k in sorted(entries_by_arcname)]
    validate_archive_entries((entry.arcname for entry in ordered), allow_runtime_node=False)
    return ordered, missing_optional


def verify_windows_x64_pe(node_path: Path) -> None:
    """Verify node_path is an existing Windows x64 PE executable (.exe)."""
    if not node_path.is_file():
        raise PackagingError(f"Node.js executable not found: {node_path}")
    if node_path.suffix.lower() != ".exe":
        raise PackagingError(f"Standalone runtime must be a Windows .exe binary, got: {node_path}")

    size = node_path.stat().st_size
    if size < 0x40:
        raise PackagingError(f"File is too small to be a valid Windows PE binary: {node_path} ({size} bytes)")

    with node_path.open("rb") as fh:
        dos_header = fh.read(0x40)
        if dos_header[:2] != b"MZ":
            raise PackagingError(f"Not a Windows PE executable (missing MZ header): {node_path}")
        (pe_offset,) = struct.unpack_from("<I", dos_header, 0x3C)
        if pe_offset + 6 > size:
            raise PackagingError(f"Corrupt Windows PE header offset ({pe_offset}): {node_path}")
        fh.seek(pe_offset)
        pe_header = fh.read(6)
        if pe_header[:4] != b"PE\x00\x00":
            raise PackagingError(f"Not a valid Windows PE executable (missing PE signature): {node_path}")
        (machine,) = struct.unpack_from("<H", pe_header, 4)
        if machine != PE_MACHINE_AMD64:
            raise PackagingError(
                f"Expected Windows x64 PE (machine 0x{PE_MACHINE_AMD64:04x}), "
                f"got 0x{machine:04x} for {node_path}"
            )


def parse_node_version(raw: str) -> tuple[int, int, int]:
    match = NODE_VERSION_RE.match(raw.strip())
    if not match:
        raise PackagingError(f"Unrecognized Node.js version output: {raw!r}")
    return int(match.group(1)), int(match.group(2)), int(match.group(3))


def probe_node_version(node_path: Path) -> tuple[int, int, int]:
    """Execute `<node.exe> -v` and return (major, minor, patch)."""
    try:
        proc = subprocess.run(
            [str(node_path), "-v"],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=15,
            check=False,
        )
    except OSError as exc:
        raise PackagingError(f"Failed to execute {node_path} -v: {exc}") from exc
    except subprocess.TimeoutExpired as exc:
        raise PackagingError(f"Timed out executing {node_path} -v") from exc

    if proc.returncode != 0:
        stderr = proc.stderr.strip()
        raise PackagingError(f"{node_path} -v exited with code {proc.returncode}: {stderr}")

    return parse_node_version(proc.stdout)


def resolve_node_exe(
    node_exe_arg: str | Path | None,
    *,
    version_probe: Callable[[Path], tuple[int, int, int]] | None = None,
) -> tuple[Path, tuple[int, int, int]]:
    if node_exe_arg is not None:
        node_path = Path(node_exe_arg).resolve()
    else:
        discovered = shutil.which("node") or shutil.which("node.exe")
        if not discovered:
            raise PackagingError(
                "Could not auto-discover node.exe on PATH. Pass --node-exe <path-to-node.exe> "
                "or --skip-standalone."
            )
        node_path = Path(discovered).resolve()

    verify_windows_x64_pe(node_path)

    probe = version_probe if version_probe is not None else probe_node_version
    version = probe(node_path)
    if version < MIN_NODE_VERSION:
        detected = ".".join(str(x) for x in version)
        required = ".".join(str(x) for x in MIN_NODE_VERSION)
        raise PackagingError(
            f"Bundled node.exe must be >= {required}, but {node_path} reported {detected}."
        )
    return node_path, version


def write_deterministic_zip(
    target_path: Path,
    entries: list[ArchiveEntry],
    *,
    allow_runtime_node: bool = False,
) -> tuple[int, int]:
    """Write a reproducible DEFLATE(level=9) ZIP archive atomically.

    Returns (file_count, byte_size).
    """
    sorted_entries = sorted(entries, key=lambda item: item.arcname)
    expected_names = [entry.arcname for entry in sorted_entries]
    validate_archive_entries(expected_names, allow_runtime_node=allow_runtime_node)

    target_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = target_path.with_name(f".{target_path.name}.tmp.{os.getpid()}")

    try:
        with zipfile.ZipFile(
            tmp_path,
            mode="w",
            compression=zipfile.ZIP_DEFLATED,
            compresslevel=ZIP_COMPRESS_LEVEL,
        ) as zf:
            for entry in sorted_entries:
                zinfo = zipfile.ZipInfo(filename=entry.arcname, date_time=FIXED_ZIP_DATE_TIME)
                zinfo.compress_type = zipfile.ZIP_DEFLATED
                zinfo.create_system = 3  # Unix permissions for deterministic cross-OS output
                ext = Path(entry.arcname).suffix.lower()
                mode = 0o100755 if ext in EXECUTABLE_EXTENSIONS else 0o100644
                zinfo.external_attr = mode << 16
                zf.writestr(
                    zinfo,
                    entry.read_bytes(),
                    compress_type=zipfile.ZIP_DEFLATED,
                    compresslevel=ZIP_COMPRESS_LEVEL,
                )

        # Post-write integrity & hygiene gate on the actual archive directory.
        with zipfile.ZipFile(tmp_path, mode="r") as verify_zf:
            actual_names = verify_zf.namelist()
            validate_archive_entries(actual_names, allow_runtime_node=allow_runtime_node)
            if actual_names != expected_names:
                raise PackagingError(
                    f"Archive entry mismatch for {target_path.name}: "
                    f"expected {len(expected_names)}, got {len(actual_names)}"
                )

        os.replace(tmp_path, target_path)
    except Exception:
        try:
            if tmp_path.exists():
                tmp_path.unlink()
        except OSError:
            pass
        raise

    return len(sorted_entries), target_path.stat().st_size


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        while True:
            chunk = fh.read(HASH_CHUNK_BYTES)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def write_sha256sums(target_path: Path, artifacts: list[tuple[str, str]]) -> int:
    """Write sorted GNU-format `<sha256>  <filename>` manifest atomically."""
    sorted_items = sorted(artifacts, key=lambda pair: pair[0])
    content = "".join(f"{digest}  {filename}\n" for filename, digest in sorted_items).encode("utf-8")

    target_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = target_path.with_name(f".{target_path.name}.tmp.{os.getpid()}")
    try:
        tmp_path.write_bytes(content)
        os.replace(tmp_path, target_path)
    except Exception:
        try:
            if tmp_path.exists():
                tmp_path.unlink()
        except OSError:
            pass
        raise
    return len(content)


def package_release(
    *,
    repo_dir: Path,
    version: str,
    out_dir: Path,
    apk_path: Path | None = None,
    node_exe: Path | None = None,
    skip_standalone: bool = False,
    node_version_probe: Callable[[Path], tuple[int, int, int]] | None = None,
) -> dict[str, object]:
    clean_version = validate_version(version)
    resolved_repo = repo_dir.resolve()
    resolved_out = out_dir.resolve()
    resolved_out.mkdir(parents=True, exist_ok=True)

    resolved_apk: Path | None = None
    if apk_path is not None:
        resolved_apk = apk_path.resolve()
        if not resolved_apk.is_file():
            raise PackagingError(f"APK file not found: {resolved_apk}")

    lite_entries, missing_optional = collect_lite_entries(resolved_repo)
    release_ver = clean_version[1:] if clean_version.lower().startswith("v") else clean_version
    release_meta_bytes = (
        json.dumps({"releaseVersion": release_ver, "tagName": clean_version}, ensure_ascii=False, indent=2) + "\n"
    ).encode("utf-8")
    lite_entries = [e for e in lite_entries if e.arcname != RELEASE_VERSION_ARCNAME] + [
        ArchiveEntry(arcname=RELEASE_VERSION_ARCNAME, inline_bytes=release_meta_bytes),
    ]

    # Resolve & validate node.exe BEFORE writing output artifacts so failures are clean.
    resolved_node: Path | None = None
    node_version: tuple[int, int, int] | None = None
    if not skip_standalone:
        resolved_node, node_version = resolve_node_exe(
            node_exe,
            version_probe=node_version_probe,
        )

    lite_filename = f"pocket-cove-gateway-{clean_version}.zip"
    lite_zip_path = resolved_out / lite_filename
    lite_count, lite_bytes = write_deterministic_zip(
        lite_zip_path,
        lite_entries,
        allow_runtime_node=False,
    )
    lite_sha256 = sha256_file(lite_zip_path)

    checksum_rows: list[tuple[str, str]] = [(lite_filename, lite_sha256)]

    apk_summary: dict[str, object] | None = None
    if resolved_apk is not None:
        apk_sha256 = sha256_file(resolved_apk)
        checksum_rows.append((resolved_apk.name, apk_sha256))
        apk_summary = {
            "path": str(resolved_apk),
            "filename": resolved_apk.name,
            "bytes": resolved_apk.stat().st_size,
            "sha256": apk_sha256,
        }

    standalone_summary: dict[str, object] | None = None
    if not skip_standalone:
        assert resolved_node is not None and node_version is not None
        sibling_license = resolved_node.parent / "LICENSE"
        node_license_entry = (
            ArchiveEntry(arcname=RUNTIME_NODE_LICENSE_ARCNAME, source_path=sibling_license)
            if sibling_license.is_file()
            else ArchiveEntry(arcname=RUNTIME_NODE_LICENSE_ARCNAME, inline_bytes=NODEJS_MIT_NOTICE_BYTES)
        )
        standalone_entries = list(lite_entries) + [
            ArchiveEntry(arcname=PORTABLE_README_ARCNAME, inline_bytes=PORTABLE_README_BYTES),
            ArchiveEntry(arcname=RUNTIME_NODE_ARCNAME, source_path=resolved_node),
            node_license_entry,
        ]
        standalone_filename = f"pocket-cove-gateway-win-x64-standalone-{clean_version}.zip"
        standalone_zip_path = resolved_out / standalone_filename
        standalone_count, standalone_bytes = write_deterministic_zip(
            standalone_zip_path,
            standalone_entries,
            allow_runtime_node=True,
        )
        standalone_sha256 = sha256_file(standalone_zip_path)
        checksum_rows.append((standalone_filename, standalone_sha256))
        standalone_summary = {
            "path": str(standalone_zip_path),
            "filename": standalone_filename,
            "file_count": standalone_count,
            "bytes": standalone_bytes,
            "sha256": standalone_sha256,
            "node_exe": str(resolved_node),
            "node_version": ".".join(str(x) for x in node_version),
        }

    sums_filename = f"SHA256SUMS-{clean_version}.txt"
    sums_path = resolved_out / sums_filename
    sums_bytes = write_sha256sums(sums_path, checksum_rows)

    return {
        "version": clean_version,
        "repo": str(resolved_repo),
        "out_dir": str(resolved_out),
        "lite_zip": {
            "path": str(lite_zip_path),
            "filename": lite_filename,
            "file_count": lite_count,
            "bytes": lite_bytes,
            "sha256": lite_sha256,
        },
        "standalone_zip": standalone_summary,
        "sha256sums": {
            "path": str(sums_path),
            "filename": sums_filename,
            "entries": len(checksum_rows),
            "bytes": sums_bytes,
        },
        "apk": apk_summary,
        "missing_optional": missing_optional,
    }


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Package deterministic lite & Windows x64 standalone Pocket Cove Gateway ZIP bundles.",
    )
    parser.add_argument(
        "--repo",
        required=True,
        help="Path to the source Pocket Cove repository root.",
    )
    parser.add_argument(
        "--version",
        required=True,
        help="Release version tag (e.g. v0.1.14).",
    )
    parser.add_argument(
        "--out-dir",
        required=True,
        help="Output directory for generated ZIP bundles and SHA256SUMS file.",
    )
    parser.add_argument(
        "--apk",
        default=None,
        help="Optional path to release APK to include in SHA256SUMS-<version>.txt.",
    )
    parser.add_argument(
        "--node-exe",
        default=None,
        help="Optional path to Windows x64 node.exe (>= 22.13.0) for the standalone bundle.",
    )
    parser.add_argument(
        "--skip-standalone",
        action="store_true",
        help="Skip building pocket-cove-gateway-win-x64-standalone-<version>.zip.",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    configure_stdio()
    parser = build_arg_parser()
    args = parser.parse_args(argv)
    try:
        summary = package_release(
            repo_dir=Path(args.repo),
            version=args.version,
            out_dir=Path(args.out_dir),
            apk_path=Path(args.apk) if args.apk else None,
            node_exe=Path(args.node_exe) if args.node_exe else None,
            skip_standalone=bool(args.skip_standalone),
        )
    except PackagingError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    print(json.dumps(summary, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
