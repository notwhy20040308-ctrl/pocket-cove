"""Backward-compatible shim for the business CLI."""

from .api import cli as _cli
from .api.cli import call, current_change, handoff_args, history_queue_item, make_handoff, text_argument


def command_call(connection, body):
    return _cli.command_call(connection, body, caller=call)


def command_snapshot(connection):
    return _cli.command_snapshot(connection, caller=call)


def session_change(connection, snapshot, session, task_id=None, include_closed=False):
    return _cli.session_change(connection, snapshot, session, task_id, include_closed, caller=call)


def main():
    return _cli.main(caller=call)


__all__ = [
    "call", "command_call", "command_snapshot", "current_change", "handoff_args",
    "history_queue_item", "main", "make_handoff", "session_change", "text_argument",
]

if __name__ == "__main__":
    raise SystemExit(main())
