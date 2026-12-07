"""Backward-compatible shim for panorama graph builder."""

from .domain.views.panorama import build_panorama as _build_panorama
from .sessions import registered_threads


def build_panorama(snapshot, history, facts, events, project=None):
    owners = [row.get("owner") for row in snapshot.get("changes", [])]
    owners += [(ent.get("current") or {}).get("owner") for ent in history.get("entities", [])]
    catalog = registered_threads(owners)
    return _build_panorama(snapshot, history, facts, events, project, catalog=catalog)


__all__ = ["build_panorama"]
