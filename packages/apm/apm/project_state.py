"""Backward-compatible shim for local client project-state read model."""

from .api.service import _collect_project_state as project_state
from .domain.views.project_state import STAGE, build_project_state

__all__ = ["STAGE", "build_project_state", "project_state"]
