"""Canonical serialization, error types, timestamps, and path normalization."""

from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path


class InputError(ValueError):
    code = 2


class Conflict(InputError):
    code = 3


def fail(code, message):
    error = InputError(message)
    error.error_code = code
    raise error


def dump(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


canonical = dump


def digest(value):
    return hashlib.sha256(canonical(value).encode("utf-8")).hexdigest()


def now():
    return datetime.now(timezone.utc).isoformat(timespec="microseconds")


def timestamp(value):
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
        if parsed.utcoffset() is None:
            raise ValueError()
        return parsed.astimezone(timezone.utc).isoformat(timespec="microseconds")
    except (ValueError, TypeError, AttributeError):
        raise InputError("时间须采用带时区的 ISO 8601 格式") from None


def require_text(value, field):
    if not isinstance(value, str) or not value.strip():
        raise InputError(f"{field} 须为有效文字")


def text(value, field):
    if not isinstance(value, str) or not value.strip():
        fail("invalid_input", f"{field} requires text")
    return value


def text_list(value, field):
    if not isinstance(value, list) or not value:
        raise InputError(f"{field} 须含至少一项证据引用")
    for item in value:
        require_text(item, field)


def realpath(value):
    return os.path.normcase(str(Path(text(value, "path")).resolve()))


def contained(path, root):
    return Path(path).is_relative_to(Path(root))


def file_digest(path):
    hasher = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            hasher.update(chunk)
    return hasher.hexdigest()


def normalized_identity(identity):
    return {**identity, "workspace": realpath(identity["workspace"])}
