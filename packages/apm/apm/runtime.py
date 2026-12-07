"""Backward-compatible shim for A0 isolated run ledger (SCHEMA=201)."""

import argparse
import json
from pathlib import Path
import sqlite3
import sys

from .domain.errors import InputError, canonical, contained, digest, fail, file_digest, normalized_identity, now, realpath, text, timestamp
from .domain.task_rules import required_criteria
from .executors.release_verifier import verify_release
from .storage.files import cache_binding, spool, write_json
from .storage.ledger import APPLICATION_ID, SCHEMA, Runtime as _BaseRuntime, replay


class Runtime(_BaseRuntime):
    def apply(self, request, *, release_verifier=None, clock=None):
        verifier = release_verifier or verify_release
        if clock is None:
            sync_mod = sys.modules.get("apm.synchronization")
            clock = getattr(sync_mod, "now", now) if sync_mod is not None else now
        return super().apply(request, release_verifier=verifier, clock=clock)


def main():
    parser = argparse.ArgumentParser(description="A0 isolated session/run ledger")
    parser.add_argument("--root", required=True)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("init")
    sub.add_parser("overview")
    show = sub.add_parser("show")
    show.add_argument("change_id")
    events = sub.add_parser("events")
    events.add_argument("--after", type=int, default=0)
    events.add_argument("--limit", type=int, default=50)
    apply_cmd = sub.add_parser("apply")
    apply_cmd.add_argument("--file", required=True)
    sub.add_parser("replay")
    args = parser.parse_args()
    runtime = None
    try:
        if args.command == "replay":
            result = replay(args.root)
        else:
            runtime = Runtime(args.root, initialize=args.command == "init")
            if args.command == "apply":
                raw = sys.stdin.read() if args.file == "-" else Path(args.file).read_text(encoding="utf-8-sig")
                result = runtime.apply(json.loads(raw))
            elif args.command == "show":
                result = runtime.get("changes", args.change_id)
            elif args.command == "events":
                result = runtime.event_page(args.after, args.limit)
            else:
                result = runtime.snapshot()
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0
    except (InputError, OSError, sqlite3.Error, ValueError, KeyError, TypeError) as error:
        print(json.dumps({"ok": False, "code": getattr(error, "error_code", "runtime_error"), "error": str(error)}, ensure_ascii=False), file=sys.stderr)
        return 2
    finally:
        if runtime:
            runtime.close()


if __name__ == "__main__":
    for stream in (sys.stdin, sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    raise SystemExit(main())
