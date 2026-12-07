"""Legacy r1 offline task/event/reminder SQLite store (schema version 1)."""

import copy
import hashlib
import json
from pathlib import Path
import sqlite3

from ..domain.errors import Conflict, InputError, dump, now, require_text, timestamp
from ..domain.task_rules import ATTENTION, EDITABLE, FIELDS, TERMINAL, TRANSITIONS, r1_gaps, validate_r1_task


class Store:
    def __init__(self, path, initialize=False):
        self.path = Path(path).resolve()
        if initialize:
            self.path.parent.mkdir(parents=True, exist_ok=True)
        elif not self.path.is_file():
            raise InputError("先以 init 初始化显式 --db 路径")
        self.db = sqlite3.connect(str(self.path), timeout=10, isolation_level=None)
        self.db.row_factory = sqlite3.Row
        if self.db.execute("PRAGMA application_id").fetchone()[0] == 0x41504D32:
            self.db.close()
            raise InputError("schema_mismatch：A0运行库请使用 python -m apm.runtime --root 对应目录")
        self.db.execute("PRAGMA foreign_keys=ON")
        self.db.execute("PRAGMA busy_timeout=10000")
        if initialize:
            self.db.executescript(
                """
                BEGIN IMMEDIATE;
                CREATE TABLE IF NOT EXISTS meta(version INTEGER NOT NULL);
                INSERT INTO meta SELECT 1 WHERE NOT EXISTS(SELECT 1 FROM meta);
                CREATE TABLE IF NOT EXISTS tasks(
                    id TEXT PRIMARY KEY, project TEXT NOT NULL, state TEXT NOT NULL,
                    revision INTEGER NOT NULL, data TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS events(
                    seq INTEGER PRIMARY KEY AUTOINCREMENT, task_id TEXT NOT NULL,
                    revision INTEGER NOT NULL, actor TEXT NOT NULL, action TEXT NOT NULL,
                    observed_at TEXT NOT NULL, body TEXT NOT NULL, snapshot TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS operations(
                    id TEXT PRIMARY KEY, digest TEXT NOT NULL, result TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS reminders(
                    id TEXT PRIMARY KEY, task_id TEXT NOT NULL REFERENCES tasks(id),
                    generation INTEGER NOT NULL, task_revision INTEGER NOT NULL,
                    reason TEXT NOT NULL, due_at TEXT NOT NULL, state TEXT NOT NULL,
                    delivery TEXT, acknowledgement TEXT,
                    UNIQUE(task_id,generation));
                CREATE INDEX IF NOT EXISTS events_task ON events(task_id,seq);
                COMMIT;
            """
            )
        try:
            version = self.db.execute("SELECT version FROM meta").fetchone()
            if version is None or version[0] != 1:
                raise InputError("资料库版本需要匹配 r1 schema 1")
        except sqlite3.OperationalError:
            raise InputError("资料库结构需要 init 初始化") from None

    def close(self):
        self.db.close()

    def get(self, task_id):
        row = self.db.execute("SELECT data FROM tasks WHERE id=?", (task_id,)).fetchone()
        if row is None:
            raise InputError(f"事项不存在：{task_id}")
        return json.loads(row[0])

    def show(self, task_id):
        task = self.get(task_id)
        return {
            "task": task,
            "gaps": r1_gaps(task),
            "reminders": [
                dict(row)
                for row in self.db.execute(
                    "SELECT * FROM reminders WHERE task_id=? AND generation=?",
                    (task_id, task["attention_generation"]),
                )
            ],
        }

    def inbox(self, project=None, state=None, wait_kind=None, owner=None):
        result = []
        for row in self.db.execute("SELECT data FROM tasks ORDER BY project,id"):
            task = json.loads(row[0])
            if state:
                if task["state"] != state:
                    continue
            elif task["state"] in TERMINAL:
                continue
            if project and task["project"] != project:
                continue
            if wait_kind and (task["state"] != "waiting" or task.get("wait_kind") != wait_kind):
                continue
            if owner and task.get("owner") != owner:
                continue
            result.append(
                {
                    "id": task["id"],
                    "project": task["project"],
                    "title": task["title"],
                    "revision": task["revision"],
                    "state": task["state"],
                    "owner": task.get("owner"),
                    "wait_kind": task.get("wait_kind"),
                    "waiting_on": task.get("waiting_on"),
                    "next_action": task["next_action"],
                    "source": task["source"],
                    "pinned": task.get("pinned", {}),
                    "gaps": r1_gaps(task),
                }
            )
        return result

    def events(self, after=0, task_id=None, limit=100):
        rows = self.db.execute(
            "SELECT * FROM events WHERE seq>? AND (? IS NULL OR task_id=?) ORDER BY seq LIMIT ?",
            (after, task_id, task_id, limit),
        )
        result = []
        for row in rows:
            item = dict(row)
            for key in ("body", "snapshot"):
                item[key] = json.loads(item[key])
            result.append(item)
        return {"events": result, "next_cursor": result[-1]["seq"] if result else after}

    def reminders(self, at=None):
        instant = timestamp(at) if at else now()
        result = []
        for row in self.db.execute(
            """
            SELECT r.*,t.data FROM reminders r JOIN tasks t ON t.id=r.task_id
            WHERE r.state='pending' AND r.due_at<=? ORDER BY r.due_at,r.id""",
            (instant,),
        ):
            item = dict(row)
            task = json.loads(item.pop("data"))
            item.update(
                title=task["title"],
                project=task["project"],
                owner=task.get("owner"),
                waiting_on=task.get("waiting_on"),
                next_action=task["next_action"],
                current_revision=task["revision"],
                gaps=r1_gaps(task),
            )
            result.append(item)
        return {"at": instant, "candidates": result}

    def _attention(self, task, old):
        changed = old is None or any(task.get(key) != old.get(key) for key in ATTENTION)
        generation = (old or {}).get("attention_generation", 0) + int(changed)
        task["attention_generation"] = generation
        if not changed:
            return
        self.db.execute(
            "UPDATE reminders SET state='superseded' WHERE task_id=? AND state IN ('pending','recorded')",
            (task["id"],),
        )
        if task["state"] in TERMINAL:
            return
        times = [task[key] for key in ("due_at", "remind_at") if task.get(key)]
        if task["state"] == "paused":
            times = [task["remind_at"]] if task.get("remind_at") else []
            if not times:
                return
        if task["state"] == "active" and not times:
            return
        due = min(times) if times else now()
        self.db.execute(
            "INSERT INTO reminders(id,task_id,generation,task_revision,reason,due_at,state) VALUES(?,?,?,?,?,?,?)",
            (
                f"{task['id']}:{generation}",
                task["id"],
                generation,
                task["revision"],
                task["state"] + (":" + task["wait_kind"] if task["state"] == "waiting" else ""),
                due,
                "pending",
            ),
        )

    def apply(self, request):
        if not isinstance(request, dict):
            raise InputError("信封须为 JSON 对象")
        unknown = request.keys() - {"operation_id", "actor", "action", "task_id", "expected_revision", "body"}
        if unknown:
            raise InputError(f"信封字段需要核对：{sorted(unknown)}")
        for field in ("operation_id", "actor", "action", "task_id"):
            require_text(request.get(field), field)
        body = request.get("body", {})
        if not isinstance(body, dict):
            raise InputError("body 须为 JSON 对象")
        signature = hashlib.sha256(dump(request).encode("utf-8")).hexdigest()
        self.db.execute("BEGIN IMMEDIATE")
        try:
            previous = self.db.execute("SELECT digest,result FROM operations WHERE id=?", (request["operation_id"],)).fetchone()
            if previous:
                if previous["digest"] != signature:
                    raise Conflict("operation_id 已关联另一份请求")
                self.db.execute("COMMIT")
                return json.loads(previous["result"])
            result = self._apply(request, body)
            self.db.execute("INSERT INTO operations VALUES(?,?,?)", (request["operation_id"], signature, dump(result)))
            self.db.execute("COMMIT")
            return result
        except Exception:
            if self.db.in_transaction:
                self.db.execute("ROLLBACK")
            raise

    def _apply(self, request, body):
        task_id, action = request["task_id"], request["action"]
        if action == "create":
            if self.db.execute("SELECT 1 FROM tasks WHERE id=?", (task_id,)).fetchone():
                raise Conflict("事项 ID 已存在")
            if body.keys() - FIELDS:
                raise InputError(f"任务字段需要核对：{sorted(body.keys() - FIELDS)}")
            if "id" in body and body["id"] != task_id:
                raise InputError("body.id 须匹配 task_id")
            task = copy.deepcopy(body)
            task.update(id=task_id, revision=1, created_at=now(), updated_at=now())
            validate_r1_task(task)
            self.db.execute("INSERT INTO tasks VALUES(?,?,?,?,?)", (task_id, task["project"], task["state"], 1, dump(task)))
            self._attention(task, None)
        else:
            old = self.get(task_id)
            expected = request.get("expected_revision")
            if type(expected) is not int or expected != old["revision"]:
                raise Conflict(f"版本冲突：当前 revision={old['revision']}")
            if action in {"reminder.record", "reminder.ack"}:
                return self._receipt(request, body, old)
            task = copy.deepcopy(old)
            if action == "update":
                self._fields(body, EDITABLE)
                task.update(copy.deepcopy(body))
            elif action == "reassign":
                self._fields(body, {"owner", "source", "next_action"})
                require_text(body.get("owner"), "owner")
                require_text(body.get("source"), "source")
                task.update(body)
            elif action == "transition":
                self._fields(body, (FIELDS - {"id", "project", "title", "owner", "state", "resume_state"}) | {"to"})
                target = body.get("to")
                if not isinstance(target, str) or target not in TRANSITIONS[old["state"]]:
                    raise InputError(f"状态转换须符合约定：{old['state']} → {target}")
                require_text(body.get("source"), "source")
                if target == "paused":
                    task["resume_state"] = old["state"]
                task.update({key: value for key, value in body.items() if key != "to"})
                task["state"] = target
            elif action == "resume":
                self._fields(body, {"source", "next_action"})
                if old["state"] != "paused":
                    raise InputError("resume 用于 paused 事项")
                require_text(body.get("source"), "source")
                task.update(body)
                task["state"] = old["resume_state"]
                for key in ("resume_state", "pause_reason", "resume_condition", "remind_at"):
                    task.pop(key, None)
            elif action == "reopen":
                self._fields(body, {"source", "reason", "next_action", "authorization"})
                if old["state"] not in TERMINAL:
                    raise InputError("reopen 用于 done/cancelled 事项")
                require_text(body.get("source"), "source")
                require_text(body.get("reason"), "reason")
                require_text(body.get("next_action"), "next_action")
                if old["state"] == "cancelled":
                    auth = body.get("authorization", {})
                    if not isinstance(auth, dict) or auth.get("status") != "approved":
                        raise InputError("取消后重新打开须附新的批准来源")
                task.update({key: value for key, value in body.items() if key != "reason"})
                task["state"] = "ready"
                for key in ("completion_evidence", "result", "cancel_reason", "due_at", "remind_at"):
                    task.pop(key, None)
            else:
                raise InputError(f"操作需要核对：{action}")
            if task["state"] not in {"waiting", "paused"}:
                task.pop("wait_kind", None)
                task.pop("waiting_on", None)
            if task["state"] not in {"failed", "paused"}:
                task.pop("failure_evidence", None)
            if task["state"] != "paused":
                for key in ("pause_reason", "resume_condition", "resume_state"):
                    task.pop(key, None)
            validate_r1_task(task)
            task["revision"] = old["revision"] + 1
            task["updated_at"] = now()
            self._attention(task, old)
        self.db.execute(
            "UPDATE tasks SET state=?,revision=?,data=? WHERE id=?",
            (task["state"], task["revision"], dump(task), task_id),
        )
        cursor = self._event(request, body, task)
        return {
            "ok": True,
            "task_id": task_id,
            "revision": task["revision"],
            "event_seq": cursor,
            "state": task["state"],
            "gaps": r1_gaps(task),
        }

    @staticmethod
    def _fields(body, allowed):
        if body.keys() - allowed:
            raise InputError(f"操作字段需要核对：{sorted(body.keys() - allowed)}")
        if not body:
            raise InputError("body 须包含本次变更")

    def _event(self, request, body, task):
        cursor = self.db.execute(
            "INSERT INTO events(task_id,revision,actor,action,observed_at,body,snapshot) VALUES(?,?,?,?,?,?,?)",
            (task["id"], task["revision"], request["actor"], request["action"], now(), dump(body), dump(task)),
        )
        return cursor.lastrowid

    def _receipt(self, request, body, task):
        self._fields(body, {"reminder_id", "channel", "receipt", "note"})
        require_text(body.get("reminder_id"), "reminder_id")
        row = self.db.execute(
            "SELECT * FROM reminders WHERE id=? AND task_id=?", (body["reminder_id"], task["id"])
        ).fetchone()
        if row is None:
            raise InputError("提醒 ID 需要匹配本事项")
        if request["action"] == "reminder.record":
            if body.get("channel") != "cli-local":
                raise InputError("r1 送达记录使用 cli-local 渠道")
            require_text(body.get("receipt"), "receipt")
            if row["state"] != "pending":
                raise Conflict("提醒送达记录已存在或已被新代次替代")
            if row["due_at"] > now():
                raise InputError("提醒尚待触发时间")
            column, state = "delivery", "recorded"
        else:
            require_text(body.get("note"), "note")
            if row["state"] != "recorded":
                raise Conflict("提醒确认须基于当前代次的送达记录")
            column, state = "acknowledgement", "acknowledged"
        record = dump({"actor": request["actor"], "observed_at": now(), **body})
        self.db.execute(f"UPDATE reminders SET state=?,{column}=? WHERE id=?", (state, record, body["reminder_id"]))
        seq = self._event(request, body, task)
        return {
            "ok": True,
            "task_id": task["id"],
            "revision": task["revision"],
            "reminder_id": body["reminder_id"],
            "reminder_state": state,
            "event_seq": seq,
        }
