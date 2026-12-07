"""Issue projections for the local CLI. The server owns the full records."""

from argparse import ArgumentTypeError
from collections import Counter

from ..domain.backlog import ISSUE_STATUSES


ISSUE_FIELDS = (
    "id", "project", "title", "description", "severity", "module", "status",
    "batch_id", "evidence_ref", "source_ref", "fixed_commit", "reopen_count",
    "coordinator_session_id", "coordinator_label", "assignee_session_id", "assignee_label",
    "dispatch_state", "created_at", "updated_at",
)
TABLE_FIELDS = ("id", "severity", "status", "assignee", "title")
TERMINAL = {"closed", "wontfix"}
SUMMARY_BYTES = 5000


def field_names(value):
    fields = tuple(dict.fromkeys(name.strip() for name in value.split(",")))
    if any(field not in ISSUE_FIELDS for field in fields):
        raise ArgumentTypeError("可选字段：" + ",".join(ISSUE_FIELDS))
    return fields


def nonnegative_count(value):
    count = int(value)
    if count < 0:
        raise ArgumentTypeError("提交数须大于等于 0")
    return count


def _cell(value):
    return " ".join(str(value).split()) if value is not None else "—"


def list_view(page, *, only_open, fields, table):
    if not (only_open or fields or table):
        return page
    items = page["items"]
    if only_open:
        items = [row for row in items if row["status"] not in TERMINAL]
    if table:
        columns = fields or TABLE_FIELDS
        lines = ["\t".join(columns)]
        for row in items:
            cells = dict(row, assignee=row.get("assignee_label") or row.get("assignee_session_id"))
            values = [cells.get(column) for column in columns]
            lines.append("\t".join(_cell(value) for value in values))
        return "\n".join(lines)
    if fields:
        items = [{name: row.get(name) for name in fields} for row in items]
    return {**page, "total": len(items), "items": items}


def _short(value, limit):
    cell = _cell(value)
    return cell if len(cell) <= limit else cell[:limit - 1] + "…"


def _summary_row(row):
    owner = row.get("assignee_label") or row.get("assignee_session_id") or "未登记负责人"
    return f"{row['id']}  {row['severity']}  {_short(owner, 48)}  {_short(row['title'], 48)}"


def _line_bytes(line):
    # Count the longest supported line ending, including the last print newline.
    return len(line.encode("utf-8")) + 2


def _fit_sections(lines, sections):
    # Give each section one row per pass; reserve its header and omission count.
    groups = [[f"{label}（{total}）"] for label, total, _ in sections]
    available = SUMMARY_BYTES - sum(map(_line_bytes, lines))
    iterators = {}
    for index, (_, total, rows) in enumerate(sections):
        available -= _line_bytes(groups[index][0]) + _line_bytes(f"  … 另有 {total} 条")
        iterators[index] = iter(rows)
    while iterators:
        for index, rows in list(iterators.items()):
            line = next(rows, None)
            if line is None or _line_bytes(line) > available:
                del iterators[index]
                continue
            groups[index].append(line)
            available -= _line_bytes(line)
    for group, (_, total, _) in zip(groups, sections):
        lines.extend(group)
        missing = total - (len(group) - 1)
        if missing:
            lines.append(f"  … 另有 {missing} 条")
    return "\n".join(lines)


def issue_summary(items, project, recent):
    counts = Counter(row["status"] for row in items)
    ordered = sorted(items, key=lambda row: (row["updated_at"], row["id"]), reverse=True)
    pending = [row for row in ordered if row["status"] == "pending_acceptance"]
    working = [row for row in ordered if row["status"] in {"in_batch", "fixed_unverified", "verified"}
               or (row["status"] == "open" and row.get("dispatch_state") in {"assigned", "in_progress"})]
    commits = {}
    for row in ordered:
        if row.get("fixed_commit"):
            commits.setdefault(row["fixed_commit"], row)

    lines = [f"{_short(project, 80)} · {len(items)} 张问题单",
             "  ".join(f"{status} {counts[status]}" for status in ISSUE_STATUSES)]
    recent_rows = list(commits.items())[:recent]
    work_lines = (f"{_summary_row(row)}  {row['status']}/{row.get('dispatch_state') or '—'}" for row in working)
    fix_lines = (f"{_cell(commit)[:12]}  {_summary_row(row)}" for commit, row in recent_rows)
    return _fit_sections(lines, [
        ("待验收", len(pending), map(_summary_row, pending)),
        ("已分配 / 推进中", len(working), work_lines),
        ("修复提交 · 按关联工单最近更新", len(commits), fix_lines),
    ])
