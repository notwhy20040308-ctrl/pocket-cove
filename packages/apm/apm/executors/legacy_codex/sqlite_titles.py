"""Legacy fallback reading registered Codex thread titles from local SQLite state."""

from contextlib import closing
import os
from pathlib import Path
import re
import sqlite3

THREAD_ID = re.compile(r"(?<![0-9a-f])([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})(?![0-9a-f])", re.I)


def registered_threads(values, database=None):
    ids = sorted({m.lower() for value in values for m in THREAD_ID.findall(str(value or ""))})
    if not ids:
        return {}
    if database is None:
        home = Path(os.environ.get("CODEX_HOME", Path.home() / ".codex"))
        databases = sorted(home.glob("state_*.sqlite"), key=lambda p: int(p.stem.split("_")[-1]) if p.stem.split("_")[-1].isdigit() else -1)
        if not databases:
            return {}
        database = databases[-1]
    try:
        with closing(sqlite3.connect(Path(database).resolve().as_uri() + "?mode=ro", uri=True, timeout=0.2)) as db:
            rows = db.execute("SELECT id,title FROM threads WHERE id IN (" + ",".join("?" for _ in ids) + ")", ids).fetchall()
        return {key: {"id": key, "title": title, "url": "codex://threads/" + key} for key, title in rows}
    except (OSError, sqlite3.Error):
        return {}
