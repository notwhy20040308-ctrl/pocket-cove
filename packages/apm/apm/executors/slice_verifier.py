"""Independent read-only slice verifier gate executed before swarm_land merges."""

import os
from pathlib import Path
import subprocess
import time

from ..domain.errors import contained, fail, file_digest, now, realpath
from ..domain.task_rules import validate_verifier

_TAIL_CHARS = 600


def _decode_tail(value, limit=_TAIL_CHARS):
    if value is None:
        return ""
    if isinstance(value, bytes):
        text_val = value.decode("utf-8", errors="replace")
    else:
        text_val = str(value)
    cleaned = text_val.strip()
    if len(cleaned) <= limit:
        return cleaned
    return "..." + cleaned[-(limit - 3):]


def _format_output_tail(stdout, stderr):
    parts = []
    err_tail = _decode_tail(stderr)
    out_tail = _decode_tail(stdout)
    if err_tail:
        parts.append(f"stderr: {err_tail}")
    if out_tail:
        parts.append(f"stdout: {out_tail}")
    return (" | " + " ; ".join(parts)) if parts else ""


def snapshot_protected_files(root_dir, rel_paths):
    """Compute a locked {rel_path: sha256} map against root_dir for verifier.protected_files."""
    spec = validate_verifier({"command": "noop", "protected_files": list(rel_paths or [])}, root_dir=root_dir)
    return dict(spec.get("protected_files") or {})


def verify_protected_files(wt_path, protected_files):
    """Check every locked protected file inside wt_path against its expected SHA-256 baseline."""
    if not protected_files:
        return 0
    if not isinstance(protected_files, dict):
        fail("verifier_tampered", "verifier.protected_files must be a locked {path: sha256} map")
    wt_real = realpath(str(wt_path))
    checked = 0
    for raw_rel, expected_sha in protected_files.items():
        if not isinstance(raw_rel, str) or not raw_rel.strip():
            fail("verifier_tampered", "Protected verifier file path is invalid")
        rel = raw_rel.strip().replace("\\", "/")
        rel_path = Path(rel)
        if rel_path.is_absolute() or ".." in rel_path.parts or rel.startswith("/"):
            fail("verifier_tampered", f"Protected verifier file escapes worktree: {raw_rel}")
        target = Path(wt_path) / rel
        if not contained(realpath(str(target)), wt_real):
            fail("verifier_tampered", f"Protected verifier file escapes worktree: {raw_rel}")
        if not target.is_file():
            fail("verifier_tampered", f"Protected verifier file missing in worktree: {rel}")
        actual_sha = file_digest(target)
        if not isinstance(expected_sha, str) or actual_sha.lower() != expected_sha.lower():
            fail(
                "verifier_tampered",
                f"Protected verifier file tampered: {rel} (expected {str(expected_sha)[:12]}, actual {actual_sha[:12]})",
            )
        checked += 1
    return checked


def run_slice_verifier(wt_path, verifier):
    """Run optional read-only verifier gate in wt_path; returns None when no verifier command is configured."""
    if not verifier or not isinstance(verifier, dict):
        return None
    command = verifier.get("command")
    if isinstance(command, str):
        command = command.strip()
    if not command:
        return None

    checked = verify_protected_files(wt_path, verifier.get("protected_files"))

    timeout_raw = verifier.get("timeout_seconds", 120)
    try:
        timeout_s = float(timeout_raw) if timeout_raw is not None else 120.0
        if timeout_s <= 0:
            timeout_s = 120.0
    except (TypeError, ValueError):
        timeout_s = 120.0

    env = dict(os.environ)
    env["PYTHONDONTWRITEBYTECODE"] = "1"
    env["APM_VERIFIER_READONLY"] = "1"
    is_shell_cmd = isinstance(command, str)
    creationflags = 0
    if os.name == "nt":
        creationflags = 0x08000000
        if is_shell_cmd:
            comspec = str(env.get("COMSPEC") or "").lower()
            if "powershell" in comspec or "pwsh" in comspec or not comspec:
                env["COMSPEC"] = "cmd.exe"

    started = time.monotonic()
    try:
        proc = subprocess.run(
            command,
            cwd=str(wt_path),
            shell=is_shell_cmd,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout_s,
            env=env,
            creationflags=creationflags,
        )
    except subprocess.TimeoutExpired as exc:
        tail = _format_output_tail(exc.stdout, exc.stderr)
        fail("verifier_timeout", f"Verifier timed out after {timeout_raw}s{tail}")
    except OSError as exc:
        fail("verifier_failed", f"Verifier failed to launch: {exc}")

    duration_ms = int((time.monotonic() - started) * 1000)
    if proc.returncode != 0:
        tail = _format_output_tail(proc.stdout, proc.stderr)
        fail("verifier_failed", f"Verifier exited with code {proc.returncode}{tail}")

    return {
        "status": "passed",
        "command": command,
        "exit_code": 0,
        "duration_ms": duration_ms,
        "protected_files_checked": checked,
        "stdout_tail": _decode_tail(proc.stdout, 400),
        "stderr_tail": _decode_tail(proc.stderr, 400),
        "verified_at": now(),
    }
