"""Read Codex Desktop's local automation definitions and optional scheduler clock."""
import json
import os
from pathlib import Path
import re
import sqlite3
import stat
import sys
import tomllib
from contextlib import closing
from datetime import datetime, timezone

MAX_ENTRIES = 256
MAX_FILE_BYTES = 128 * 1024
MAX_TOTAL_BYTES = 4 * 1024 * 1024
TASK_ID = re.compile(r"[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}")
UNITS = {"MINUTELY": "minute", "HOURLY": "hour", "DAILY": "day", "WEEKLY": "week", "MONTHLY": "month"}


def cadence(rule):
    # A single weekday and wall-clock time still describe one occurrence per interval.
    values = {}
    for part in rule.removeprefix("RRULE:").split(";"):
        key, sep, value = part.partition("=")
        if not sep or key in values:
            return None
        values[key] = value
    unit = UNITS.get(values.pop("FREQ", ""))
    interval = values.pop("INTERVAL", "1")
    if not unit or not re.fullmatch(r"[1-9]\d{0,8}", interval):
        return None
    if unit == "week" and values.get("BYDAY") in ("MO", "TU", "WE", "TH", "FR", "SA", "SU"):
        del values["BYDAY"]
    for field, limit, units in (("BYHOUR", 24, ("day", "week", "month")),
                                ("BYMINUTE", 60, ("hour", "day", "week", "month"))):
        if field in values and unit in units and re.fullmatch(r"\d{1,2}", values[field]) and int(values[field]) < limit:
            del values[field]
    if not values:
        return {"unit": unit, "interval": int(interval)}


def instant(ms):
    if type(ms) is int and 1_000_000_000_000 <= ms <= 253402300799999:
        when = datetime.fromtimestamp(ms // 1000, timezone.utc).replace(microsecond=ms % 1000 * 1000)
        return when.isoformat(timespec="milliseconds").replace("+00:00", "Z")


def next_runs(home, records):
    clock_file = home / "sqlite" / "codex.db"
    try:
        if clock_file.resolve(strict=True) != clock_file:
            return
        with closing(sqlite3.connect(clock_file.as_uri() + "?mode=ro", uri=True, timeout=0.1)) as db:
            db.execute("PRAGMA query_only=ON")
            columns = {row[1] for row in db.execute("PRAGMA table_info(automations)")}
            last = "last_run_at" if "last_run_at" in columns else "NULL"
            query = (f"SELECT next_run_at,{last} FROM automations WHERE id=? AND target_thread_id=?"
                     " AND kind='heartbeat' AND status=? AND rrule=?")
            if "remote_host" in columns:
                query += " AND remote_host IS NULL"
            for owner, rule, task in records:
                if task["state"] not in ("active", "paused"):
                    continue
                row = db.execute(query, (task["id"], owner, task["state"].upper(), rule)).fetchone()
                if row and task["state"] == "active" and (upcoming := instant(row[0])):
                    task["nextRunAt"] = upcoming
                if row and (trigger := instant(row[1])):
                    task["lastRun"] = {"triggeredAt": trigger}
    except (OSError, sqlite3.Error, ValueError, OverflowError):
        # The native TOML definition remains readable when the optional clock is absent.
        return


def read_index(home):
    home = home.resolve(strict=True)
    root = home / "automations"
    try:
        if root.resolve(strict=True) != root:
            raise ValueError("linked automations directory")
    except FileNotFoundError:
        return []
    records = []
    total = 0
    with os.scandir(root) as entries:
        for count, entry in enumerate(entries, 1):
            if count > MAX_ENTRIES:
                raise ValueError("automation entry limit")
            if not entry.is_dir(follow_symlinks=False):
                continue
            folder = Path(entry.path)
            if folder.resolve(strict=True) != folder:
                continue
            file = folder / "automation.toml"
            try:
                if file.resolve(strict=True) != file:
                    continue
                info = file.stat()
            except FileNotFoundError:
                continue
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
                raise ValueError("unexpected automation file")
            if info.st_size > MAX_FILE_BYTES or total + info.st_size > MAX_TOTAL_BYTES:
                raise ValueError("automation byte limit")
            with file.open("rb") as source:
                data = source.read(min(MAX_FILE_BYTES, MAX_TOTAL_BYTES - total) + 1)
            total += len(data)
            if len(data) > MAX_FILE_BYTES or total > MAX_TOTAL_BYTES:
                raise ValueError("automation byte limit")
            definition = tomllib.loads(data.decode("utf-8-sig"))
            if definition.get("kind") != "heartbeat":
                continue
            owner, task_id = definition.get("target_thread_id"), definition.get("id")
            if not isinstance(owner, str) or not TASK_ID.fullmatch(owner):
                raise ValueError("invalid target thread")
            if task_id != entry.name or not TASK_ID.fullmatch(task_id):
                raise ValueError("invalid automation id")
            name = definition.get("name")
            name = " ".join(name.split())[:160] if isinstance(name, str) else ""
            state = {"ACTIVE": "active", "PAUSED": "paused"}.get(definition.get("status"), "unknown")
            task = {"id": task_id, "name": name or task_id, "state": state}
            rule = definition.get("rrule", "")
            if isinstance(rule, str) and len(rule) <= 512:
                if period := cadence(rule):
                    task["cadence"] = period
            else:
                rule = ""
            records.append((owner, rule, task))
    if records:
        next_runs(home, records)
    return [(owner, task) for owner, _, task in sorted(records, key=lambda r: r[2]["id"])]


if __name__ == "__main__":
    print(json.dumps(read_index(Path(sys.argv[1])), ensure_ascii=True))
