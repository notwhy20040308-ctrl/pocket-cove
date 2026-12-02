"""Dependency-aware retention planner for AgentPocket OTA release directories."""
from __future__ import annotations

from base64 import urlsafe_b64decode
from contextlib import contextmanager, nullcontext
import json
import os
from pathlib import Path
import re
import stat
import sys
import time
from typing import Any, Iterator

DEFAULT_GRACE_SECONDS = 600
DEFAULT_KEEP_VERSIONS = 5

_JSON_RE = re.compile(r"^([1-9]\d{0,9})\.json$")
_APK_RE = re.compile(r"^([1-9]\d{0,9})\.apk$")
_BSDIFF_RE = re.compile(r"^([1-9]\d{0,9})\.([0-9a-f]{64})\.bsdiff$")
_HEX64_RE = re.compile(r"^[0-9a-fA-F]{64}$")
_ROLLBACK_MANIFEST_RE = re.compile(r"^(?:rollback|previous).*\.json$", re.IGNORECASE)


def _is_reparse_stat(st: os.stat_result) -> bool:
    if stat.S_ISLNK(st.st_mode):
        return True
    attrs = getattr(st, "st_file_attributes", 0)
    return bool(attrs & getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0))


def _is_reparse_or_link(path: Path) -> bool:
    try:
        st = os.lstat(path)
    except OSError:
        return True
    return _is_reparse_stat(st)


def _is_valid_basename(value: Any) -> bool:
    return (
        isinstance(value, str)
        and bool(value)
        and "/" not in value
        and "\\" not in value
        and value not in (".", "..")
    )


@contextmanager
def ota_publish_lock(directory: Path) -> Iterator[None]:
    """Cross-platform exclusive lock on `<directory>/publish.lock` (Win32 msvcrt / POSIX fcntl)."""
    root = Path(directory)
    if not root.is_dir() or _is_reparse_or_link(root):
        raise OSError(f"Refusing to lock missing or reparse OTA directory: {root}")
    lock_path = root / "publish.lock"
    if os.path.lexists(lock_path) and _is_reparse_or_link(lock_path):
        raise OSError(f"Refusing to lock reparse publish.lock: {lock_path}")
    with lock_path.open("a+b") as lock:
        if sys.platform == "win32":
            import msvcrt

            lock.seek(0)
            msvcrt.locking(lock.fileno(), msvcrt.LK_LOCK, 1)
            try:
                yield
            finally:
                lock.seek(0)
                msvcrt.locking(lock.fileno(), msvcrt.LK_UNLCK, 1)
        else:
            import fcntl

            fcntl.flock(lock.fileno(), fcntl.LOCK_EX)
            try:
                yield
            finally:
                fcntl.flock(lock.fileno(), fcntl.LOCK_UN)


def _validate_delta_entry(entry: Any, *, source: str) -> tuple[int, str | None, str | None]:
    if not isinstance(entry, dict):
        raise ValueError(f"{source}: delta entry must be an object")
    base_vc = entry.get("baseVersionCode")
    if type(base_vc) is not int or base_vc <= 0:
        raise ValueError(f"{source}: delta entry has invalid or missing baseVersionCode")

    sha_norm: str | None = None
    if "sha256" in entry:
        raw_sha = entry["sha256"]
        if not isinstance(raw_sha, str) or not _HEX64_RE.fullmatch(raw_sha):
            raise ValueError(f"{source}: delta entry has invalid sha256")
        sha_norm = raw_sha.lower()

    file_ref: str | None = None
    if "file" in entry:
        raw_file = entry["file"]
        if not _is_valid_basename(raw_file):
            raise ValueError(f"{source}: delta entry has invalid file")
        file_ref = raw_file

    if sha_norm is None and file_ref is None:
        raise ValueError(f"{source}: delta entry must specify a valid sha256 or file")
    return base_vc, sha_norm, file_ref


def _parse_validated_deltas(raw_deltas: Any, *, source: str) -> list[tuple[int, str | None, str | None]]:
    if not isinstance(raw_deltas, list):
        raise ValueError(f"{source}: deltas must be a list")
    return [_validate_delta_entry(item, source=source) for item in raw_deltas]


def _parse_manifest(path: Path, *, require_artifact_ref: bool = False) -> dict[str, Any]:
    try:
        st = os.lstat(path)
    except OSError as exc:
        raise ValueError(f"{path.name}: cannot stat manifest: {exc}") from exc
    if _is_reparse_stat(st) or not stat.S_ISREG(st.st_mode):
        raise ValueError(f"{path.name}: manifest must be a regular non-link file")

    raw = json.loads(path.read_text(encoding="utf-8-sig"))
    if not isinstance(raw, dict):
        raise ValueError(f"{path.name}: expected JSON object")

    vc = raw.get("versionCode")
    if type(vc) is not int or vc <= 0:
        raise ValueError(f"{path.name}: invalid or missing versionCode")

    has_valid_sha = False
    if "sha256" in raw:
        raw_sha = raw["sha256"]
        if not isinstance(raw_sha, str) or not _HEX64_RE.fullmatch(raw_sha):
            raise ValueError(f"{path.name}: invalid sha256")
        has_valid_sha = True

    has_valid_file = False
    if "file" in raw:
        raw_file = raw["file"]
        if not _is_valid_basename(raw_file):
            raise ValueError(f"{path.name}: invalid file")
        has_valid_file = True

    if require_artifact_ref and not (has_valid_sha or has_valid_file):
        raise ValueError(f"{path.name}: missing valid sha256 or file")

    plain_deltas: list[tuple[int, str | None, str | None]] | None = None
    if "deltas" in raw and raw["deltas"] is not None:
        plain_deltas = _parse_validated_deltas(raw["deltas"], source=path.name)

    signed_deltas: list[tuple[int, str | None, str | None]] | None = None
    if "signedUpdate" in raw and raw["signedUpdate"] is not None:
        signed = raw["signedUpdate"]
        if not isinstance(signed, dict):
            raise ValueError(f"{path.name}: signedUpdate must be an object")
        release = signed.get("release")
        if not isinstance(release, dict):
            raise ValueError(f"{path.name}: signedUpdate.release must be an object")
        payload_b64 = release.get("payload")
        if not isinstance(payload_b64, str) or not payload_b64:
            raise ValueError(f"{path.name}: signedUpdate.release.payload missing")
        try:
            padded = payload_b64 + "=" * (-len(payload_b64) % 4)
            decoded = json.loads(urlsafe_b64decode(padded).decode("utf-8"))
        except Exception as exc:
            raise ValueError(f"{path.name}: signedUpdate payload decode failed: {exc}") from exc
        if not isinstance(decoded, dict):
            raise ValueError(f"{path.name}: signedUpdate payload must be a JSON object")
        signed_vc = decoded.get("versionCode")
        if type(signed_vc) is not int or signed_vc != vc:
            raise ValueError(f"{path.name}: signedUpdate versionCode mismatch ({signed_vc} != {vc})")
        if has_valid_sha and "sha256" in decoded:
            s_sha = decoded["sha256"]
            if not isinstance(s_sha, str) or s_sha.lower() != raw["sha256"].lower():
                raise ValueError(f"{path.name}: signedUpdate sha256 mismatch")
        if "deltas" in decoded and decoded["deltas"] is not None:
            signed_deltas = _parse_validated_deltas(decoded["deltas"], source=f"{path.name}:signedUpdate")
        if plain_deltas is not None and signed_deltas is not None:
            if set(plain_deltas) != set(signed_deltas):
                raise ValueError(f"{path.name}: plaintext deltas disagree with signedUpdate deltas")

    return raw


def _extract_deltas(manifest: dict[str, Any], *, source: str = "manifest") -> list[tuple[int, str | None, str | None]]:
    """Return validated (baseVersionCode, sha256, file) tuples from plaintext and signedUpdate."""
    found: list[tuple[int, str | None, str | None]] = []
    if "deltas" in manifest and manifest["deltas"] is not None:
        found.extend(_parse_validated_deltas(manifest["deltas"], source=source))

    signed = manifest.get("signedUpdate")
    if isinstance(signed, dict):
        release = signed.get("release")
        if not isinstance(release, dict):
            raise ValueError(f"{source}: signedUpdate.release must be an object")
        payload_b64 = release.get("payload")
        if not isinstance(payload_b64, str) or not payload_b64:
            raise ValueError(f"{source}: signedUpdate.release.payload missing")
        padded = payload_b64 + "=" * (-len(payload_b64) % 4)
        decoded = json.loads(urlsafe_b64decode(padded).decode("utf-8"))
        if not isinstance(decoded, dict):
            raise ValueError(f"{source}: signedUpdate payload must be a JSON object")
        if "deltas" in decoded and decoded["deltas"] is not None:
            found.extend(_parse_validated_deltas(decoded["deltas"], source=f"{source}:signedUpdate"))
    elif signed is not None:
        raise ValueError(f"{source}: signedUpdate must be an object")

    return found


def _discover_version_files(directory: Path) -> list[dict[str, Any]]:
    artifacts: list[dict[str, Any]] = []
    if not directory.is_dir():
        return artifacts
    for entry in sorted(directory.iterdir(), key=lambda p: p.name):
        name = entry.name
        vc: int | None = None
        kind: str | None = None
        delta_sha: str | None = None
        if m := _JSON_RE.match(name):
            vc, kind = int(m.group(1)), "manifest"
        elif m := _APK_RE.match(name):
            vc, kind = int(m.group(1)), "apk"
        elif m := _BSDIFF_RE.match(name):
            vc, kind, delta_sha = int(m.group(1)), "bsdiff", m.group(2)
        else:
            continue

        try:
            st = os.lstat(entry)
        except OSError:
            continue
        is_link = _is_reparse_stat(st)
        if not is_link and not stat.S_ISREG(st.st_mode):
            continue
        is_hardlink = (not is_link) and (st.st_nlink > 1)
        artifacts.append({
            "path": entry,
            "name": name,
            "versionCode": vc,
            "kind": kind,
            "deltaSha256": delta_sha,
            "bytes": st.st_size if not is_link else 0,
            "mtime": st.st_mtime,
            "stDev": st.st_dev,
            "stIno": st.st_ino,
            "nlink": st.st_nlink,
            "isReparse": is_link,
            "isHardlink": is_hardlink,
        })
    return artifacts


def plan_ota_retention(
    directory: Path,
    *,
    keep_versions: int = DEFAULT_KEEP_VERSIONS,
    grace_seconds: int = DEFAULT_GRACE_SECONDS,
    now: float | None = None,
) -> dict[str, Any]:
    """Compute a conservative, dependency-aware retention plan for an OTA release directory.

    Fail-closed rules:
    - Release directory itself is missing or a symlink/reparse point -> safeToPrune=False.
    - Missing, symlinked, or invalid current.json / <vc>.json / rollback manifest -> safeToPrune=False.
    - Malformed deltas or signedUpdate payload (when declared) -> safeToPrune=False.
    - All baseVersionCode, delta, and explicit file references in ANY kept manifest are protected.
    - Reparse points, hardlinks (st_nlink > 1), and grace-window files are protected.
    """
    if type(keep_versions) is not int or keep_versions < 1:
        raise ValueError("keep_versions must be a positive integer")
    if grace_seconds < 0:
        raise ValueError("grace_seconds must be non-negative")

    raw_root = Path(directory)
    display_root = Path(os.path.abspath(raw_root)).as_posix()
    now_ts = time.time() if now is None else float(now)

    def _unsafe(reason: str, current_vc: int | None = None) -> dict[str, Any]:
        return {
            "directory": display_root,
            "safeToPrune": False,
            "skipReason": reason,
            "keepVersions": keep_versions,
            "graceSeconds": grace_seconds,
            "currentVersionCode": current_vc,
            "protectedVersions": {},
            "protectedFiles": [],
            "candidates": [],
            "reclaimableBytes": 0,
        }

    if not raw_root.is_dir():
        return _unsafe("release directory does not exist")
    if _is_reparse_or_link(raw_root):
        return _unsafe("release directory is a reparse point or symlink")

    current_path = raw_root / "current.json"
    if not os.path.lexists(current_path):
        return _unsafe("current.json missing")
    try:
        current_manifest = _parse_manifest(current_path, require_artifact_ref=True)
    except (OSError, ValueError) as exc:
        return _unsafe(f"current.json invalid: {exc}")

    current_vc = current_manifest["versionCode"]
    artifacts = _discover_version_files(raw_root)
    all_versions = sorted({item["versionCode"] for item in artifacts}, reverse=True)

    protected_reasons: dict[int, set[str]] = {}

    def _protect_version(vc: int, reason: str) -> None:
        protected_reasons.setdefault(vc, set()).add(reason)

    _protect_version(current_vc, "current")

    # Scan rollback / backup manifests
    backup_manifests: list[tuple[str, dict[str, Any]]] = []
    backups_dir = raw_root / "backups"
    if os.path.lexists(backups_dir):
        if _is_reparse_or_link(backups_dir):
            return _unsafe("backups directory is a reparse point or symlink", current_vc)
        if backups_dir.is_dir():
            for entry in sorted(backups_dir.iterdir(), key=lambda p: p.name):
                if entry.suffix.lower() == ".json":
                    try:
                        data = _parse_manifest(entry, require_artifact_ref=False)
                    except (OSError, ValueError) as exc:
                        return _unsafe(f"backup manifest backups/{entry.name} invalid: {exc}", current_vc)
                    backup_manifests.append((f"backups/{entry.name}", data))
                    _protect_version(data["versionCode"], f"rollback_backup:backups/{entry.name}")

    for entry in sorted(raw_root.iterdir(), key=lambda p: p.name):
        if _ROLLBACK_MANIFEST_RE.match(entry.name):
            try:
                data = _parse_manifest(entry, require_artifact_ref=False)
            except (OSError, ValueError) as exc:
                return _unsafe(f"rollback manifest {entry.name} invalid: {exc}", current_vc)
            backup_manifests.append((entry.name, data))
            _protect_version(data["versionCode"], f"rollback_backup:{entry.name}")

    # Latest N versions
    for vc in all_versions[:keep_versions]:
        _protect_version(vc, f"latest_{keep_versions}")

    primary_kept = set(protected_reasons.keys())
    delta_base_reasons: dict[int, set[str]] = {}
    referenced_files: dict[str, set[str]] = {}

    def _record_manifest_deps(source_label: str, manifest: dict[str, Any]) -> None:
        vc = manifest["versionCode"]
        manifest_file = manifest.get("file")
        if isinstance(manifest_file, str) and manifest_file:
            referenced_files.setdefault(manifest_file, set()).add(f"manifest_file_of:{source_label}")
        for base_vc, sha, delta_file in _extract_deltas(manifest, source=source_label):
            delta_base_reasons.setdefault(base_vc, set()).add(f"delta_base_of:{source_label}")
            if sha:
                fname = f"{vc}.{sha}.bsdiff"
                referenced_files.setdefault(fname, set()).add(f"delta_of:{source_label}")
            if delta_file:
                referenced_files.setdefault(delta_file, set()).add(f"delta_of:{source_label}")

    try:
        _record_manifest_deps(f"current({current_vc})", current_manifest)
        for label, b_manifest in backup_manifests:
            _record_manifest_deps(label, b_manifest)
    except (ValueError, KeyError) as exc:
        return _unsafe(f"failed to validate delta dependencies: {exc}", current_vc)

    for vc in sorted(primary_kept):
        manifest_path = raw_root / f"{vc}.json"
        if os.path.lexists(manifest_path):
            try:
                data = _parse_manifest(manifest_path, require_artifact_ref=True)
                if data["versionCode"] != vc:
                    return _unsafe(
                        f"manifest {manifest_path.name} versionCode mismatch ({data['versionCode']} != {vc})",
                        current_vc,
                    )
                if vc == current_vc:
                    if (
                        "sha256" in current_manifest
                        and "sha256" in data
                        and current_manifest["sha256"].lower() != data["sha256"].lower()
                    ):
                        return _unsafe(
                            f"current.json sha256 disagrees with {manifest_path.name}",
                            current_vc,
                        )
                    if (
                        "file" in current_manifest
                        and "file" in data
                        and current_manifest["file"] != data["file"]
                    ):
                        return _unsafe(
                            f"current.json file disagrees with {manifest_path.name}",
                            current_vc,
                        )
                _record_manifest_deps(str(vc), data)
            except (OSError, ValueError) as exc:
                return _unsafe(f"kept manifest {manifest_path.name} invalid: {exc}", current_vc)
        else:
            has_other_files = any(item["versionCode"] == vc for item in artifacts)
            if has_other_files or vc == current_vc:
                return _unsafe(f"kept manifest {vc}.json missing", current_vc)

    # Merge delta base versions into protected_reasons (for reporting and APK/manifest retention)
    for base_vc, reasons in delta_base_reasons.items():
        for reason in reasons:
            _protect_version(base_vc, reason)

    protected_files: list[dict[str, Any]] = []
    candidates: list[dict[str, Any]] = []

    for item in artifacts:
        vc = item["versionCode"]
        name = item["name"]
        kind = item["kind"]
        reasons: list[str] = []

        if item["isReparse"]:
            reasons.append("reparse_point")
        if item["isHardlink"]:
            reasons.append("hardlink")
        if vc in primary_kept:
            reasons.extend(sorted(protected_reasons[vc]))
        elif vc in delta_base_reasons and kind in ("apk", "manifest"):
            # Delta base versions must keep their APK and manifest, while their own older bsdiffs can expire.
            reasons.extend(sorted(delta_base_reasons[vc]))
        if name in referenced_files:
            reasons.extend(sorted(referenced_files[name]))
        age_seconds = now_ts - item["mtime"]
        if age_seconds < grace_seconds:
            reasons.append("grace_window")

        entry_summary = {
            "path": item["path"].as_posix(),
            "name": name,
            "versionCode": vc,
            "kind": item["kind"],
            "bytes": item["bytes"],
            "mtime": item["mtime"],
            "stDev": item["stDev"],
            "stIno": item["stIno"],
        }

        if reasons:
            protected_files.append({**entry_summary, "reasons": sorted(set(reasons))})
        else:
            candidates.append(entry_summary)

    return {
        "directory": display_root,
        "safeToPrune": True,
        "skipReason": None,
        "keepVersions": keep_versions,
        "graceSeconds": grace_seconds,
        "currentVersionCode": current_vc,
        "protectedVersions": {str(vc): sorted(reasons) for vc, reasons in sorted(protected_reasons.items())},
        "protectedFiles": protected_files,
        "candidates": candidates,
        "reclaimableBytes": sum(c["bytes"] for c in candidates),
    }


def apply_ota_prune_plan(
    directory: Path,
    plan: dict[str, Any],
    *,
    grace_seconds: int = DEFAULT_GRACE_SECONDS,
    now: float | None = None,
) -> dict[str, Any]:
    """Delete only identity-verified candidate files from a safe plan without following links."""
    raw_root = Path(directory)
    if not plan.get("safeToPrune"):
        return {
            "applied": False,
            "skipped": True,
            "skipReason": plan.get("skipReason") or "plan not safe to prune",
            "deleted": [],
            "reclaimedBytes": 0,
            "errors": [],
        }
    if not raw_root.is_dir() or _is_reparse_or_link(raw_root):
        return {
            "applied": False,
            "skipped": True,
            "skipReason": "release directory missing or is a reparse point",
            "deleted": [],
            "reclaimedBytes": 0,
            "errors": [f"refused unsafe release directory: {raw_root}"],
        }

    now_ts = time.time() if now is None else float(now)
    deleted: list[dict[str, Any]] = []
    errors: list[str] = []
    reclaimed = 0

    for item in plan.get("candidates", []):
        name = item.get("name")
        if not _is_valid_basename(name):
            errors.append(f"refused unsafe candidate name: {name!r}")
            continue
        # Never call .resolve() before lstat/reparse verification.
        target = raw_root / name
        try:
            st = os.lstat(target)
        except FileNotFoundError:
            continue
        except OSError as exc:
            errors.append(f"lstat failed for {name}: {exc}")
            continue
        if _is_reparse_stat(st):
            errors.append(f"refused reparse point or symlink: {name}")
            continue
        if not stat.S_ISREG(st.st_mode):
            errors.append(f"refused non-regular file: {name}")
            continue
        if st.st_nlink > 1:
            errors.append(f"refused hardlinked file (nlink={st.st_nlink}): {name}")
            continue
        expected_dev = item.get("stDev")
        expected_ino = item.get("stIno")
        if expected_dev is not None and expected_ino is not None:
            if (st.st_dev, st.st_ino) != (expected_dev, expected_ino):
                errors.append(f"refused file whose identity changed before unlink: {name}")
                continue
        if (now_ts - st.st_mtime) < grace_seconds:
            errors.append(f"skipped grace-window file at apply time: {name}")
            continue
        try:
            os.unlink(target)
            deleted.append({"name": name, "path": target.as_posix(), "bytes": st.st_size})
            reclaimed += st.st_size
        except OSError as exc:
            errors.append(f"unlink failed for {name}: {exc}")

    return {
        "applied": True,
        "skipped": False,
        "skipReason": None,
        "deleted": deleted,
        "reclaimedBytes": reclaimed,
        "errors": errors,
    }


def prune_ota_directory(
    directory: Path,
    *,
    keep_versions: int = DEFAULT_KEEP_VERSIONS,
    grace_seconds: int = DEFAULT_GRACE_SECONDS,
    now: float | None = None,
    allowed_identities: dict[str, tuple[int, int]] | None = None,
    already_locked: bool = False,
) -> dict[str, Any]:
    """Re-plan and apply OTA retention atomically under the shared channel publish lock."""
    root = Path(directory)
    if not root.is_dir() or _is_reparse_or_link(root):
        return {
            "applied": False,
            "skipped": True,
            "skipReason": "release directory missing or is a reparse point",
            "deleted": [],
            "reclaimedBytes": 0,
            "errors": [],
        }

    lock_cm = nullcontext() if already_locked else ota_publish_lock(root)
    with lock_cm:
        fresh_plan = plan_ota_retention(
            root,
            keep_versions=keep_versions,
            grace_seconds=grace_seconds,
            now=now,
        )
        if not fresh_plan.get("safeToPrune"):
            return apply_ota_prune_plan(root, fresh_plan, grace_seconds=grace_seconds, now=now)

        if allowed_identities is not None:
            matched_candidates = []
            for cand in fresh_plan.get("candidates", []):
                expected_id = allowed_identities.get(cand["name"])
                if expected_id is None:
                    continue
                if (cand["stDev"], cand["stIno"]) == expected_id:
                    matched_candidates.append(cand)
            fresh_plan = {
                **fresh_plan,
                "candidates": matched_candidates,
                "reclaimableBytes": sum(c["bytes"] for c in matched_candidates),
            }

        return apply_ota_prune_plan(root, fresh_plan, grace_seconds=grace_seconds, now=now)
