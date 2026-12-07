"""Backward-compatible shim for the HTTP service."""

import os

from .api.config import project_scopes
from .api.service import create_app as _create_app, main
from .domain.task_rules import WORKFLOW


def create_app(root, token, port=8766, **kwargs):
    if "startfile_fn" not in kwargs:
        kwargs["startfile_fn"] = (lambda url: os.startfile(url)) if hasattr(os, "startfile") else None
    return _create_app(root, token, port, **kwargs)


__all__ = ["WORKFLOW", "create_app", "main", "project_scopes"]

if __name__ == "__main__":
    main()
