"""Backward-compatible shim for r1 offline task store and domain errors."""

from .domain.errors import Conflict, InputError, dump, now, require_text, text_list, timestamp
from .domain.task_rules import ATTENTION, EDITABLE, FIELDS, STATES, TERMINAL, TRANSITIONS, WAITS, r1_gaps as gaps, validate_r1_task as validate
from .storage.legacy_r1 import Store

__all__ = [
    "ATTENTION", "Conflict", "EDITABLE", "FIELDS", "InputError", "STATES", "Store",
    "TERMINAL", "TRANSITIONS", "WAITS", "dump", "gaps", "now", "require_text", "text_list", "timestamp", "validate",
]
