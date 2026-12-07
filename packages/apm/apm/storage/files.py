"""Atomic JSON file writes, binding caches, and durable operation spools."""

import json
import os
from pathlib import Path
import uuid

from ..domain.errors import canonical, digest, fail


def write_json(path, value, immutable=False):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    raw = canonical(value).encode("utf-8")
    temporary = path.with_name("." + uuid.uuid4().hex + ".tmp")
    with temporary.open("xb") as stream:
        stream.write(raw)
        stream.flush()
        os.fsync(stream.fileno())
    try:
        if immutable:
            try:
                os.link(temporary, path)
            except FileExistsError:
                if path.read_bytes() != raw:
                    fail("idempotency_conflict", "Immutable event content differs")
        else:
            os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)
    return path


def read_json(path):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8-sig"))
    except (OSError, ValueError):
        return None


def cache_binding(root, run):
    identity = {key: run[key] for key in ("provider", "instance", "session", "workspace")}
    return write_json(
        Path(root) / "sessions" / (digest(identity) + ".json"),
        {"identity": identity, "run_id": run["id"], "generation": run["generation"]},
    )


def spool(root, request):
    """One durable immutable envelope per operation; replay keeps its original identity."""
    directory = Path(root) / "spool"
    directory.mkdir(parents=True, exist_ok=True)
    raw = canonical(request).encode("utf-8")
    target = directory / (digest(request["operation_id"]) + ".json")
    if target.exists():
        if target.read_bytes() != raw:
            fail("idempotency_conflict", "Spool operation already contains a different request")
        return target
    temporary = directory / ("." + uuid.uuid4().hex + ".tmp")
    with temporary.open("xb") as stream:
        stream.write(raw)
        stream.flush()
        os.fsync(stream.fileno())
    try:
        os.link(temporary, target)
    except FileExistsError:
        if target.read_bytes() != raw:
            fail("idempotency_conflict", "Concurrent spool request differs")
    finally:
        temporary.unlink(missing_ok=True)
    return target
