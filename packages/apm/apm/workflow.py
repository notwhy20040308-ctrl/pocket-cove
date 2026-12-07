"""Backward-compatible shim for project workflow views."""

from .domain.views.workflow import attach_project_context, task_list, version_number

__all__ = ["attach_project_context", "task_list", "version_number"]
