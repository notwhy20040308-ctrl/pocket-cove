"""Pure Python subprocess wrapper for Git worktree isolation, diff gating, safe merges, and full preservation."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess

from ..domain.errors import contained, fail, file_digest, realpath


def _git(repo, *args, check=True, timeout=30):
    cmd = ["git", "-c", "safe.directory=*", "-C", str(repo), *args]
    res = subprocess.run(
        cmd,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
        creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
    )
    if check and res.returncode != 0:
        detail = (res.stderr or res.stdout or "").strip()
        fail("git_error", f"git {' '.join(args)} failed: {detail}")
    return res


def _git_bytes(repo, *args, check=True, timeout=30):
    cmd = ["git", "-c", "safe.directory=*", "-C", str(repo), *args]
    res = subprocess.run(
        cmd,
        capture_output=True,
        timeout=timeout,
        creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
    )
    if check and res.returncode != 0:
        detail = (res.stderr or res.stdout or b"").decode("utf-8", errors="replace").strip()
        fail("git_error", f"git {' '.join(args)} failed: {detail}")
    return res


def is_git_repo(repo_path):
    path = Path(repo_path)
    if not path.is_dir():
        return False
    res = _git(path, "rev-parse", "--is-inside-work-tree", check=False)
    return res.returncode == 0 and res.stdout.strip() == "true"


def rev_parse(repo, ref="HEAD"):
    return _git(repo, "rev-parse", "--verify", f"{ref}^{{commit}}").stdout.strip()


def current_branch(repo):
    res = _git(repo, "symbolic-ref", "--short", "HEAD", check=False)
    return res.stdout.strip() if res.returncode == 0 else None


def is_clean(repo):
    return _git(repo, "status", "--porcelain").stdout.strip() == ""


def dirty_status(repo):
    return _git(repo, "status", "--porcelain").stdout.splitlines()


def add_worktree(repo, wt_path, *, branch=None, base_ref="HEAD", detach=False):
    target = Path(wt_path).resolve()
    target.parent.mkdir(parents=True, exist_ok=True)
    if detach:
        _git(repo, "worktree", "add", "--detach", str(target), base_ref)
    else:
        if not branch:
            fail("invalid_input", "Branch name required for writable worktree")
        _git(repo, "worktree", "add", "-b", branch, str(target), base_ref)
    return target


def remove_worktree(repo, wt_path, *, force=True):
    target = Path(wt_path)
    args = ["worktree", "remove"]
    if force:
        args.append("--force")
    args.append(str(target))
    res = _git(repo, *args, check=False)
    if res.returncode != 0 and target.exists():
        shutil.rmtree(target, ignore_errors=True)
    _git(repo, "worktree", "prune", check=False)


def delete_branch(repo, branch, *, force=False):
    if not branch:
        return
    _git(repo, "branch", "-D" if force else "-d", branch, check=False)


def changed_files(worktree_path, base_commit, head_ref="HEAD"):
    out = _git(worktree_path, "diff", "--name-only", "--no-renames", "-z", f"{base_commit}..{head_ref}").stdout
    return [part.replace("\\", "/") for part in out.split("\x00") if part]


def changed_files_for_target(repo, target_head, candidate_sha):
    """P0-05: Compute exact files introduced onto target_head by merging candidate_sha (three-dot merge-base diff)."""
    out = _git(repo, "diff", "--name-only", "--no-renames", "-z", f"{target_head}...{candidate_sha}").stdout
    return [part.replace("\\", "/") for part in out.split("\x00") if part]


def is_ancestor(repo, ancestor_ref, descendant_ref):
    res = _git(repo, "merge-base", "--is-ancestor", ancestor_ref, descendant_ref, check=False)
    return res.returncode == 0


def find_land_commit(repo, op_marker, *, candidate_sha=None, limit=10):
    """P0-04 / P1-06: Exact Git trailer line matching for APM-Land-Op (+ optional APM-Candidate-SHA)."""
    res = _git(repo, "log", f"-n{int(limit)}", "--format=%H%x1f%B%x1e", check=False)
    if res.returncode != 0:
        return None
    op_line = f"APM-Land-Op: {op_marker}"
    cand_line = f"APM-Candidate-SHA: {candidate_sha}" if candidate_sha else None
    for entry in res.stdout.split("\x1e"):
        if "\x1f" not in entry:
            continue
        sha, msg = entry.split("\x1f", 1)
        lines = {ln.strip() for ln in msg.splitlines()}
        if op_line in lines and (cand_line is None or cand_line in lines):
            return sha.strip()
    return None


def _write_verified_bytes(dst: Path, data: bytes) -> dict:
    dst.parent.mkdir(parents=True, exist_ok=True)
    expected_sha = hashlib.sha256(data).hexdigest()
    dst.write_bytes(data)
    actual_sha = file_digest(dst)
    if actual_sha != expected_sha:
        fail("preservation_failed", f"SHA-256 verification failed for preserved artifact {dst}")
    return {"path": str(dst), "sha256": actual_sha, "bytes": len(data)}


def export_dirty_patch(wt_path, patch_file):
    """P1-03: Preserve staged binary diff, unstaged binary diff, and untracked files with SHA-256 manifest."""
    raw_status = _git_bytes(wt_path, "status", "--porcelain", "-uall", "-z").stdout
    if not raw_status:
        return None
    wt_root = Path(wt_path).resolve()
    wt_norm = realpath(str(wt_root))
    target = Path(patch_file)
    bundle_dir = target.parent / (target.stem + ".bundle")
    bundle_dir.mkdir(parents=True, exist_ok=True)

    staged_bytes = _git_bytes(wt_path, "diff", "--cached", "--binary").stdout
    unstaged_bytes = _git_bytes(wt_path, "diff", "--binary").stdout
    staged_meta = _write_verified_bytes(bundle_dir / "staged.patch", staged_bytes) if staged_bytes else None
    unstaged_meta = _write_verified_bytes(bundle_dir / "unstaged.patch", unstaged_bytes) if unstaged_bytes else None

    entries = [e for e in raw_status.split(b"\x00") if e]
    untracked_records, status_lines = [], []
    idx = 0
    while idx < len(entries):
        rec = entries[idx].decode("utf-8", errors="surrogateescape")
        status_lines.append(rec)
        code, rel = rec[:2], rec[3:]
        if code.startswith(("R", "C")) or code.endswith(("R", "C")):
            idx += 2
            continue
        if code == "??":
            raw_src = wt_root / rel
            if raw_src.is_symlink():
                fail("preservation_failed", f"Cannot safely preserve untracked symlink: {rel}")
            src = raw_src.resolve()
            if not contained(realpath(str(src)), wt_norm):
                fail("preservation_failed", f"Untracked path escapes worktree root: {rel}")
            if not src.is_file():
                fail("preservation_failed", f"Cannot preserve non-regular untracked entry: {rel}")
            src_bytes = src.read_bytes()
            src_sha = hashlib.sha256(src_bytes).hexdigest()
            saved = _write_verified_bytes(bundle_dir / "untracked" / rel, src_bytes)
            if saved["sha256"] != src_sha:
                fail("preservation_failed", f"Untracked copy hash mismatch for {rel}")
            untracked_records.append({"relative_path": rel.replace("\\", "/"), **saved})
        idx += 1

    head_sha = _git(wt_path, "rev-parse", "HEAD", check=False).stdout.strip() or None
    manifest = {
        "version": 2,
        "head_sha": head_sha,
        "staged_patch": staged_meta,
        "unstaged_patch": unstaged_meta,
        "untracked_files": untracked_records,
        "status_lines": status_lines,
        "verified": True,
    }
    manifest_path = bundle_dir / "manifest.json"
    _write_verified_bytes(manifest_path, json.dumps(manifest, ensure_ascii=False, indent=2).encode("utf-8"))

    # Write human-readable summary patch at patch_file for backward-compatible file path consumers
    summary_header = f"# APM swarm-abort preserved bundle\n# Manifest: {manifest_path}\n"
    if untracked_records:
        summary_header += "# Untracked files:\n" + "".join(f"#   {u['relative_path']} (sha256={u['sha256'][:12]})\n" for u in untracked_records)
    combined = summary_header.encode("utf-8") + b"\n" + staged_bytes + (b"\n" if staged_bytes and unstaged_bytes else b"") + unstaged_bytes
    _write_verified_bytes(target, combined)
    return target


def merge_branch(repo, branch_or_sha, *, strategy="no-ff", message="Merge swarm branch"):
    """Merge verified branch/SHA into current HEAD; on conflict abort cleanly and return conflict files."""
    if strategy == "squash":
        res = _git(repo, "merge", "--squash", branch_or_sha, check=False)
        if res.returncode != 0:
            conflicts = _conflict_files(repo)
            _git(repo, "merge", "--abort", check=False)
            _git(repo, "reset", "--hard", "HEAD", check=False)
            return {"ok": False, "conflicts": conflicts, "detail": (res.stderr or res.stdout).strip()}
        commit_res = _git(repo, "commit", "-m", message, check=False)
        if commit_res.returncode != 0:
            _git(repo, "reset", "--hard", "HEAD", check=False)
            return {"ok": False, "conflicts": [], "detail": (commit_res.stderr or commit_res.stdout).strip()}
        return {"ok": True, "commit": rev_parse(repo, "HEAD")}
    res = _git(repo, "merge", "--no-ff", "-m", message, branch_or_sha, check=False)
    if res.returncode != 0:
        conflicts = _conflict_files(repo)
        _git(repo, "merge", "--abort", check=False)
        return {"ok": False, "conflicts": conflicts, "detail": (res.stderr or res.stdout).strip()}
    return {"ok": True, "commit": rev_parse(repo, "HEAD")}


def _conflict_files(repo):
    res = _git(repo, "diff", "--name-only", "--diff-filter=U", check=False)
    return [line.strip().replace("\\", "/") for line in res.stdout.splitlines() if line.strip()]
