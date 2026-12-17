"""Verify an AgentPocket APK and publish its stable release record atomically."""

import argparse
from datetime import UTC, datetime
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import uuid
import zipfile

DEFAULT_PACKAGE_NAME = "com.pocketcove.app"
CHANGELOG_ASSET_ENTRY = "assets/release-changelog.json"


def extract_release_notes_from_apk(apk_path, version_name, version_code):
    """Read matching release notes from bundled assets/release-changelog.json inside an APK."""
    try:
        with zipfile.ZipFile(apk_path, "r") as archive:
            if CHANGELOG_ASSET_ENTRY not in archive.namelist():
                return None
            raw = archive.read(CHANGELOG_ASSET_ENTRY).decode("utf-8-sig")
    except (OSError, zipfile.BadZipFile, UnicodeDecodeError):
        return None
    try:
        data = json.loads(raw)
    except ValueError:
        return None
    releases = data.get("releases") if isinstance(data, dict) else None
    if not isinstance(releases, list):
        return None
    target_vc = int(version_code)
    target_ver = str(version_name).strip()
    for entry in releases:
        if not isinstance(entry, dict):
            continue
        if entry.get("versionCode") != target_vc:
            continue
        entry_ver = str(entry.get("versionName", "")).strip()
        if target_ver and entry_ver != target_ver:
            continue
        title = str(entry.get("title", "")).strip()
        raw_highlights = entry.get("highlights")
        highlights = [str(item).strip() for item in raw_highlights] if isinstance(raw_highlights, list) else []
        highlights = [item for item in highlights if item]
        if title and highlights:
            return "\n".join([title, *[f"• {item}" for item in highlights]])
    return None


def verify(toolchain, apk, expected_signer, *, package_name=DEFAULT_PACKAGE_NAME):
    def run(*command):
        return subprocess.check_output(command, text=True, encoding="utf-8", errors="replace")

    report = run("java", "-jar", str(toolchain / "lib" / "apksigner.jar"), "verify", "--print-certs", str(apk))
    signers = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})", report)
    if [value.lower() for value in signers] != [expected_signer]:
        raise SystemExit("APK signer does not match the configured AgentPocket release certificate")
    badging = None
    aapt_candidates = [toolchain / "aapt2.exe", toolchain / "aapt.exe"]
    gradle_cache = Path(os.environ.get("GRADLE_USER_HOME", str(Path.home() / ".gradle"))) / "caches"
    if gradle_cache.is_dir():
        aapt_candidates.extend(sorted(gradle_cache.glob("**/aapt2-*-windows/aapt2.exe"), reverse=True))
    last_err = None
    for candidate in aapt_candidates:
        if not candidate.is_file():
            continue
        try:
            badging = run(str(candidate), "dump", "badging", str(apk))
            break
        except subprocess.CalledProcessError as err:
            last_err = err
    if badging is None:
        raise last_err or SystemExit("No working aapt2/aapt binary found")
    escaped_pkg = re.escape(package_name)
    package = re.search(rf"^package: name='{escaped_pkg}' versionCode='([1-9]\d*)' versionName='([^']+)'", badging, re.M)
    if not package:
        raise SystemExit(f"APK package or version is invalid (expected package {package_name})")
    with apk.open("rb") as file:
        checksum = hashlib.file_digest(file, "sha256").hexdigest()
    return {"packageName": package_name, "versionCode": int(package[1]), "versionName": package[2],
            "sha256": checksum, "signerSha256": expected_signer, "bytes": apk.stat().st_size}


def _load_sibling_module(name, filename):
    helper_path = Path(__file__).with_name(filename)
    spec = importlib.util.spec_from_file_location(name, helper_path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def publish(apk, directory, toolchain, signer, *, update_signer=None, delta_bases=3,
            keep_versions=None, prune_grace_seconds=600, package_name=DEFAULT_PACKAGE_NAME,
            notes=None, require_notes=False):
    helper = _load_sibling_module("pocket_update_artifacts", "update_artifacts.py")
    if update_signer is None:
        configured = directory.parent / "keys" / "update-publisher"
        if configured.exists():
            update_signer = configured
    if update_signer is not None:
        helper.load_key(update_signer, package_name=package_name)
    directory.mkdir(parents=True, exist_ok=True)
    current = directory / "current.json"
    token = uuid.uuid4().hex
    staged = directory / f".publish-{token}.apk"
    intermediate = directory / f".publish-{token}.json"
    # Stage directly inside `directory` so Windows NTFS preserves inherited ACLs on `os.replace`.
    try:
        shutil.copyfile(apk, staged)
        if package_name == DEFAULT_PACKAGE_NAME:
            record = verify(toolchain, staged, signer)
        else:
            record = verify(toolchain, staged, signer, package_name=package_name)
        version = record["versionCode"]
        explicit_notes = notes.strip() if isinstance(notes, str) else ""
        resolved_notes = explicit_notes or extract_release_notes_from_apk(staged, record["versionName"], version)
        if require_notes and not resolved_notes:
            raise SystemExit(
                f"RELEASE GATE BLOCKED: APK v{record['versionName']} (versionCode={version}) has no matching release "
                f"changelog entry in {CHANGELOG_ASSET_ENTRY} and no --notes override."
            )
        if resolved_notes:
            record["notes"] = resolved_notes
        retention = _load_sibling_module("pocket_ota_retention", "ota_retention.py")
        with retention.ota_publish_lock(directory):
            previous = None
            if current.exists():
                previous = json.loads(current.read_text(encoding="utf-8"))
                if version <= previous["versionCode"]:
                    if version != previous["versionCode"] or record["sha256"] != previous["sha256"]:
                        raise SystemExit("Publish a higher versionCode")
            published = directory / f"{version}.apk"
            if published.exists():
                with published.open("rb") as file:
                    if hashlib.file_digest(file, "sha256").hexdigest() != record["sha256"]:
                        raise SystemExit("Existing versionCode has different bytes")
            archived = directory / f"{version}.json"
            if archived.exists():
                record_on_disk = json.loads(archived.read_text(encoding="utf-8"))
                if any(record_on_disk.get(field) != value for field, value in record.items()):
                    raise SystemExit("Existing release metadata has different content")
                if previous and previous["versionCode"] == version and previous != record_on_disk:
                    raise SystemExit("Current channel conflicts with archived release metadata")
                record = record_on_disk
            else:
                record["publishedAt"] = datetime.now(UTC).isoformat()
                if update_signer is not None:
                    def write_patch(destination, data):
                        if destination.exists():
                            if destination.read_bytes() != data:
                                raise ValueError("Existing delta has different bytes")
                            return
                        intermediate.write_bytes(data)
                        os.replace(intermediate, destination)

                    record["deltas"], record["signedUpdate"] = helper.make_offer(
                        directory, staged, record, update_signer, delta_bases, write_patch
                    )
            if not published.exists():
                os.replace(staged, published)
            serialized = json.dumps(record, ensure_ascii=False, indent=2) + "\n"
            intermediate.write_text(serialized, encoding="utf-8")
            os.replace(intermediate, directory / f"{version}.json")
            intermediate.write_text(serialized, encoding="utf-8")
            os.replace(intermediate, current)
            if keep_versions is not None:
                result = dict(record)
                try:
                    retention_res = retention.prune_ota_directory(
                        directory,
                        keep_versions=keep_versions,
                        grace_seconds=prune_grace_seconds,
                        already_locked=True,
                    )
                    result["retention"] = retention_res
                    if retention_res.get("errors"):
                        result["retentionError"] = "; ".join(retention_res["errors"])
                    else:
                        result["retentionError"] = None
                except Exception as exc:  # noqa: BLE001
                    # Never report a committed current.json publish as failed due to post-publish retention.
                    result["retention"] = {"applied": False, "skipped": True, "errors": [str(exc)]}
                    result["retentionError"] = str(exc)
                return result
            return record
    finally:
        for leftover in (staged, intermediate):
            try:
                leftover.unlink(missing_ok=True)
            except OSError:
                pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--channel", choices=("stable",), default="stable")
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--signer-sha256", required=True)
    parser.add_argument("--update-signer", type=Path)
    parser.add_argument("--delta-bases", type=int, choices=range(1, 6), default=3)
    parser.add_argument("--package-name", default=DEFAULT_PACKAGE_NAME,
                        help=f"Expected Android applicationId (default: {DEFAULT_PACKAGE_NAME})")
    parser.add_argument("--keep-versions", type=int, default=None,
                        help="Optional: prune older unreferenced OTA artifacts after publish, keeping at least N versions")
    parser.add_argument("--prune-grace-seconds", type=int, default=600,
                        help="Grace window in seconds protecting recently modified OTA files during pruning (default: 600)")
    parser.add_argument("--notes", type=str, default=None,
                        help="Optional release notes override; defaults to matching entry in APK assets/release-changelog.json")
    parser.add_argument("--require-notes", action="store_true",
                        help="Fail publish if neither --notes nor a matching bundled release-changelog.json entry is present")
    args = parser.parse_args()
    if args.keep_versions is not None and args.keep_versions < 1:
        parser.error("--keep-versions must be >= 1")
    if args.prune_grace_seconds < 0:
        parser.error("--prune-grace-seconds must be >= 0")
    signer = args.signer_sha256.strip().lower()
    if not re.fullmatch(r"[a-f0-9]{64}", signer):
        parser.error("Provide the SHA-256 fingerprint of the release signing certificate")
    record = publish(args.apk.resolve(strict=True), args.directory.resolve(), args.build_tools.resolve(strict=True), signer,
                     update_signer=args.update_signer, delta_bases=args.delta_bases,
                     keep_versions=args.keep_versions, prune_grace_seconds=args.prune_grace_seconds,
                     package_name=args.package_name.strip(), notes=args.notes, require_notes=args.require_notes)
    print(json.dumps(record, ensure_ascii=False))


if __name__ == "__main__":
    main()
