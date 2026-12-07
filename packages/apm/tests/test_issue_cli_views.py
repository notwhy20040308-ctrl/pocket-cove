import io
import json
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

from apm.api import cli


def issue(number, status="open", **fields):
    return dict({"id": f"ISS-{number:03}", "project": "演示", "severity": "p1", "title": f"修复 {number}",
                 "status": status, "updated_at": f"2026-01-{number % 28 + 1:02}T12:00:00+00:00",
                 "dispatch_state": "unassigned", "description": "长正文"}, **fields)


class IssueViewCliTests(unittest.TestCase):
    def command(self, rows, *argv):
        paths = []
        def caller(connection, route):
            paths.append(route)
            items = rows
            if isinstance(rows, dict):
                project = parse_qs(urlsplit(route).query)["project"][0]
                items = rows[project]
            return {"ok": True, "items": items, "total": len(items)}
        with tempfile.TemporaryDirectory() as d:
            connection = Path(d) / "connection.json"
            connection.write_text("{}", encoding="utf-8")
            stdout = io.StringIO()
            with patch("sys.argv", ["apm", "--connection", str(connection), "issue", *argv]), redirect_stdout(stdout):
                self.assertEqual(0, cli.main(caller=caller))
        if isinstance(rows, dict):
            return stdout.getvalue(), paths
        self.assertEqual(1, len(paths))
        return stdout.getvalue(), paths[0]

    def test_plain_list_unchanged_and_compact_keeps_pending(self):
        rows = [issue(1), issue(2, "closed"), issue(3, "wontfix"), issue(4, "pending_acceptance")]
        output, _ = self.command(rows, "list")
        self.assertEqual({"ok": True, "total": 4, "items": rows}, json.loads(output))
        output, route = self.command(rows, "list", "--open", "--fields", "status,id", "--severity", "p1")
        self.assertEqual("/api/issues?severity=p1", route)
        page = json.loads(output)
        self.assertEqual(2, page["total"])
        self.assertEqual(["status", "id"], list(page["items"][0]))
        self.assertEqual(["open", "pending_acceptance"], [row["status"] for row in page["items"]])

    def test_table_is_one_line_per_record_and_default_owner_falls_back(self):
        row = issue(1, assignee_session_id="owner-1", title="第一行\n第二行\t第三列")
        table, _ = self.command([row], "list", "--table")
        self.assertIn("owner-1", table)
        self.assertEqual(2, len(table.splitlines()))
        table, _ = self.command([row], "list", "--fields", "assignee_label,id", "--table")
        self.assertEqual("assignee_label\tid\n—\tISS-001\n", table)

    def test_multiple_project_names_union_by_issue_id_before_projection(self):
        names = ("--project", "now", "--project", "past", "--project", "past")
        older = issue(10, "closed", updated_at="2026-01-01")
        reopened = issue(10, "open", updated_at="2026-01-15", project="past", dispatch_state="assigned")
        rows = {"now": [issue(2, "pending_acceptance"), older], "past": [reopened]}
        output, paths = self.command(rows, "summary", *names)
        self.assertEqual(["/api/issues?project=now", "/api/issues?project=past"], paths)
        self.assertIn("now / past · 2 张问题单", output)
        self.assertIn("open 1", output)
        self.assertIn("closed 0", output)
        self.assertEqual(1, output.count("ISS-010"))
        output, paths = self.command(rows, "list", *names, "--severity", "p1", "--open", "--fields", "id,project")
        self.assertTrue(all("severity=p1" in route for route in paths))
        self.assertEqual([{"id": "ISS-002", "project": "演示"}, {"id": "ISS-010", "project": "past"}],
                         json.loads(output)["items"])

    def test_reject_bad_input_even_for_empty_projects(self):
        with redirect_stderr(io.StringIO()):
            for argv in (("list", "--fields", "title,typo"), ("summary", "--project", "q", "--recent", "-1")):
                with self.subTest(argv=argv), self.assertRaises(SystemExit) as err:
                    self.command([], *argv)
                self.assertEqual(2, err.exception.code)

    def test_summary_shows_owner_and_distinct_recent_fixes_in_order(self):
        rows = [issue(1, "closed", fixed_commit="old"), issue(2, "wontfix", dispatch_state="in_progress"),
                issue(3, "pending_acceptance", fixed_commit="new"), issue(4, fixed_commit="new",
                      assignee_session_id="window-A", dispatch_state="assigned")]
        result, route = self.command(rows, "summary", "--project", "One", "--recent", "1")
        self.assertEqual("/api/issues?project=One", route)
        self.assertIn("待验收（1）", result)
        self.assertIn("已分配 / 推进中（1）", result)
        self.assertIn("window-A", result)
        self.assertIn("new  ISS-004", result)
        self.assertNotIn("old  ", result)
        self.assertIn("另有 1 条", result)
        self.assertNotIn("ISS-002", result)

    def test_summary_caps_utf8_bytes_including_windows_newlines(self):
        rows = [issue(n, "pending_acceptance" if n % 2 else "in_batch", fixed_commit=f"fix-{n}",
                      assignee_label="长名字" * 55, title="📄中文" * 67) for n in range(400)]
        result, _ = self.command(rows, "summary", "--project", "长" * 6000, "--recent", "400")
        self.assertLessEqual(len(result.replace("\n", "\r\n").encode("utf-8")), 5000)
        self.assertEqual(3, result.count("另有"))
        for section in ("待验收（200）", "已分配 / 推进中（200）", "关联工单最近更新（400）"):
            self.assertIn(section, result)

    def test_plural_aliases_and_explicit_json_flag(self):
        rows = [issue(1)]
        with tempfile.TemporaryDirectory() as d:
            connection = Path(d) / "connection.json"
            connection.write_text("{}", encoding="utf-8")
            for cmd, expected_route in (
                (["issues", "list", "--json"], "/api/issues"),
                (["ideas", "list", "--json"], "/api/ideas"),
                (["batches", "list", "--json"], "/api/batches"),
            ):
                routes = []
                def caller(_conn, route):
                    routes.append(route)
                    return {"ok": True, "items": rows, "total": len(rows)}
                stdout = io.StringIO()
                with patch("sys.argv", ["apm", "--connection", str(connection), *cmd]), redirect_stdout(stdout):
                    self.assertEqual(0, cli.main(caller=caller))
                self.assertEqual([expected_route], routes)
                self.assertEqual(1, json.loads(stdout.getvalue())["total"])
