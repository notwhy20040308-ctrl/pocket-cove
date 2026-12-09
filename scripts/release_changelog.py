"""Validate the bundled Android release history used by builds and structure checks."""

from datetime import date
import json
from pathlib import Path
import re


def load_release_changelog(changelog_path: Path) -> list[dict]:
    try:
        data = json.loads(changelog_path.read_text(encoding="utf-8-sig"))
    except (OSError, ValueError) as exc:
        raise ValueError(f"cannot read {changelog_path}: {exc}") from exc

    if not isinstance(data, dict) or type(data.get("schemaVersion")) is not int or data["schemaVersion"] != 1:
        raise ValueError(f"{changelog_path} must declare schemaVersion=1")
    releases = data.get("releases")
    if not isinstance(releases, list) or not releases:
        raise ValueError(f"{changelog_path} must have a non-empty releases list")

    previous_code = None
    for index, entry in enumerate(releases):
        if not isinstance(entry, dict):
            raise ValueError(f"release entry #{index} is not an object")
        code = entry.get("versionCode")
        if type(code) is not int or code <= 0:
            raise ValueError(f"release entry #{index} has invalid versionCode={code!r}")
        if previous_code is not None and code >= previous_code:
            raise ValueError(f"releases must have unique, descending versionCode (saw {code} after {previous_code})")
        previous_code = code
        for field in ("versionName", "title"):
            value = entry.get(field)
            if not isinstance(value, str) or not value.strip():
                raise ValueError(f"release {code} must have a non-empty {field}")
        highlights = entry.get("highlights")
        if not isinstance(highlights, list) or not highlights or any(
            not isinstance(item, str) or not item.strip() for item in highlights
        ):
            raise ValueError(f"release {code} must have non-empty string highlights")
        value = entry.get("date")
        try:
            if not isinstance(value, str) or not re.fullmatch(r"\d{4}-\d{2}-\d{2}", value):
                raise ValueError
            date.fromisoformat(value)
        except ValueError:
            raise ValueError(f"release {code} has an invalid YYYY-MM-DD date: {value!r}") from None
    return releases
