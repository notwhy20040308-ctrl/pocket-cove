"""Backward-compatible shim for session metadata lookup and decoration."""

from .executors.legacy_codex.sqlite_titles import THREAD_ID, registered_threads
from .executors.session_catalog import decorate_changes as _decorate_changes, decorate_history as _decorate_history, links


def decorate_changes(changes, runs, database=None):
    return _decorate_changes(changes, runs, catalog_resolver=lambda vals: registered_threads(vals, database))


def decorate_history(entities, facts, sources, changes, database=None):
    return _decorate_history(entities, facts, sources, changes, catalog_resolver=lambda vals: registered_threads(vals, database))


__all__ = ["THREAD_ID", "decorate_changes", "decorate_history", "links", "registered_threads"]
