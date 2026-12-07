"""Backward-compatible shim for legacy Codex NativeReader."""

from .executors.legacy_codex.native_reader import NativeReader

__all__ = ["NativeReader"]
