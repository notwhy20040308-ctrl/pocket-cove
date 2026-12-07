"""Pure write-scope normalization and physical/logical conflict rules."""

from pathlib import Path, PureWindowsPath

from .errors import contained, fail, realpath


def scope_paths(root, entries):
    if not isinstance(entries, list) or not 1 <= len(entries) <= 64:
        fail("invalid_write_scope", "Provide 1 to 64 project-relative paths")
    paths = []
    for entry in entries:
        if not isinstance(entry, str) or not entry.strip():
            fail("invalid_write_scope", "Write-scope paths must be nonempty")
        path = Path(entry)
        windows_path = PureWindowsPath(entry)
        if windows_path.anchor or ":" in entry or ".." in windows_path.parts:
            fail("invalid_write_scope", "Use paths relative to the adopted worktree")
        resolved = realpath(str(Path(root) / path))
        if not contained(resolved, root):
            fail("invalid_write_scope", "Write scope resolves outside the adopted worktree")
        paths.append(resolved)
    return paths


def normalize(root, entries):
    paths = sorted(set(scope_paths(root, entries)), key=lambda path: (len(Path(path).parts), path))
    scope = []
    for path in paths:
        if not any(contained(path, parent) for parent in scope):
            scope.append(path)
    return [Path(path).relative_to(root).as_posix() for path in scope]


def paths_overlap(left_paths, right_paths):
    return any(contained(left, right) or contained(right, left) for left in left_paths for right in right_paths)


def check_physical_conflict(change, active_changes):
    """Ensure physical write-scope paths do not overlap any active task."""
    root = change["write_root"]
    paths = scope_paths(root, change.get("write_scope", ["."]))
    for other in active_changes:
        if other["id"] == change["id"]:
            continue
        if "write_scope" not in change and "write_scope" not in other:
            continue
        occupied = scope_paths(other["write_root"], other.get("write_scope", ["."]))
        if paths_overlap(paths, occupied):
            fail(
                "write_scope_conflict",
                f"Write scope is held by {other['id']}; use an isolated worktree or hand off first",
            )


def check_logical_conflict(base_repo, write_scope, active_leases, *, exclude_change_id=None):
    """Ensure logical repo-relative scopes do not overlap across concurrent swarm workers."""
    if not write_scope:
        return
    repo = realpath(base_repo)
    desired = scope_paths(repo, write_scope)
    for lease in active_leases:
        if lease.get("role") != "worker":
            continue
        if exclude_change_id and lease.get("change_id") == exclude_change_id:
            continue
        if realpath(lease["base_repo"]) != repo:
            continue
        other_scope = lease.get("write_scope") or ["."]
        occupied = scope_paths(repo, other_scope)
        if paths_overlap(desired, occupied):
            fail(
                "write_scope_conflict",
                f"Logical write scope overlaps active swarm worker {lease['change_id']} ({lease.get('session_key') or 'unassigned'})",
            )
