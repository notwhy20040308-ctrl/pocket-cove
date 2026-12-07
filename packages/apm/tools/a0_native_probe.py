"""Bounded native-hook capability probe; writes only to its evidence directory."""

import argparse
import hashlib
import json
import os
import sys
from datetime import datetime, timezone
from pathlib import Path


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    payload = json.load(sys.stdin)
    args.output.mkdir(parents=True, exist_ok=True)
    raw = json.dumps(payload, ensure_ascii=False, sort_keys=True).encode("utf-8")
    digest = hashlib.sha256(raw).hexdigest()
    path = args.output / (digest + ".json")
    if not path.exists():
        with path.open("xb") as stream:
            stream.write(raw)
            stream.flush()
            os.fsync(stream.fileno())
    event = payload.get("hook_event_name")
    if event == "PreToolUse" and "APM_DENY_SENTINEL" in json.dumps(payload.get("tool_input", {})):
        print(json.dumps({"hookSpecificOutput": {
            "hookEventName": "PreToolUse", "permissionDecision": "deny",
            "permissionDecisionReason": "A0 capability probe: sentinel write denied. Record this result and finish."
        }}))
    elif event in {"Stop", "Interrupt", "SessionEnd"}:
        print("{}")
    else:
        print("{}")
    return 0


if __name__ == "__main__":
    for stream in (sys.stdin, sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    raise SystemExit(main())
