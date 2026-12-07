"""Offline r1 CLI entrypoint (schema 1) delegating to storage.legacy_r1."""

import argparse
import json
import sqlite3
import sys

from ..domain.errors import InputError
from ..domain.task_rules import STATES, WAITS
from ..notifications import plan_notification
from ..storage.legacy_r1 import Store


def main():
    parser = argparse.ArgumentParser(description="本机跨项目事项 / 事件 / 本地提醒记录")
    parser.add_argument("--db", required=True, help="显式 SQLite 路径，离线演示采用独立路径")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("init")
    apply = sub.add_parser("apply")
    apply.add_argument("--file", required=True, help="JSON 文件；- 表示 UTF-8 stdin")
    show = sub.add_parser("show")
    show.add_argument("task_id")
    inbox = sub.add_parser("inbox")
    inbox.add_argument("--project")
    inbox.add_argument("--state", choices=sorted(STATES))
    inbox.add_argument("--wait-kind", choices=sorted(WAITS))
    inbox.add_argument("--owner")
    events = sub.add_parser("events")
    events.add_argument("--after", type=int, default=0)
    events.add_argument("--task")
    events.add_argument("--limit", type=int, default=100)
    reminders = sub.add_parser("reminders")
    reminders.add_argument("--at")
    notify = sub.add_parser("notify-plan", help="输出通知意图；channel按次显式选择")
    notify.add_argument("--reminder", required=True)
    notify.add_argument("--channel", required=True, choices=["qq", "codex", "other"])
    notify.add_argument("--target-file", required=True)
    notify.add_argument("--config")
    args = parser.parse_args()
    store = None
    try:
        store = Store(args.db, initialize=args.command == "init")
        if args.command == "init":
            result = {"ok": True, "db": str(store.path), "schema": 1}
        elif args.command == "apply":
            if args.file == "-":
                request = json.loads(sys.stdin.read())
            else:
                with open(args.file, encoding="utf-8-sig") as stream:
                    request = json.load(stream)
            result = store.apply(request)
        elif args.command == "show":
            result = store.show(args.task_id)
        elif args.command == "inbox":
            result = {"items": store.inbox(args.project, args.state, args.wait_kind, args.owner)}
        elif args.command == "events":
            if args.after < 0 or not 1 <= args.limit <= 500:
                raise InputError("after 须 >=0，limit 须为 1..500")
            result = store.events(args.after, args.task, args.limit)
        elif args.command == "reminders":
            result = store.reminders(args.at)
        elif args.command == "notify-plan":
            candidates = store.reminders()["candidates"]
            reminder = next((item for item in candidates if item["id"] == args.reminder), None)
            if reminder is None:
                raise InputError("选择当前已到期的待处理提醒ID")
            with open(args.target_file, encoding="utf-8-sig") as stream:
                target = json.load(stream)
            config = None
            if args.config:
                with open(args.config, encoding="utf-8-sig") as stream:
                    config = json.load(stream)
            result = plan_notification(reminder, channel=args.channel, target=target, config=config)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0
    except (InputError, OSError, json.JSONDecodeError, sqlite3.Error) as error:
        print(json.dumps({"ok": False, "error": str(error), "code": getattr(error, "code", 2)}, ensure_ascii=False), file=sys.stderr)
        return getattr(error, "code", 2)
    finally:
        if store:
            store.close()
