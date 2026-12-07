"""Backward-compatible shim for transactional write-scope claims."""

from .domain.write_scopes import check_logical_conflict, check_physical_conflict, normalize, scope_paths


def require_available(runtime, change):
    return check_physical_conflict(change, runtime.active_changes(exclude_id=change["id"]))


__all__ = ["check_logical_conflict", "check_physical_conflict", "normalize", "require_available", "scope_paths"]
