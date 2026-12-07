"""Backward-compatible shim for execution hooks."""

import argparse
import json
import os
import sys

from .executors.hook_engine import (
    alignment_context,
    binding_path,
    conflict_result,
    context,
    denial,
    envelope_path,
    handle,
    operation_id,
    patch_paths,
    prepare_observation,
    registered_capture_scope,
    tool_fact,
    tool_path,
)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", required=True)
    parser.add_argument("--provider", default=os.environ.get("APM_PROVIDER") or "codex")
    parser.add_argument("--instance", required=True)
    parser.add_argument("--change")
    parser.add_argument("--registered-only", action="store_true")
    args = parser.parse_args()
    payload = json.load(sys.stdin)
    print(json.dumps(handle(args.root, payload, args.provider, args.instance, args.change, args.registered_only), ensure_ascii=False))


if __name__ == "__main__":
    for stream in (sys.stdin, sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    main()
