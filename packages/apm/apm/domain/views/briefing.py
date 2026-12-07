"""Read-only project brief shared by the human dashboard and AI CLI."""

from copy import deepcopy
from datetime import datetime, timezone

from .presentation import Reader, reference, resolve_reference, task_view

STATE_NAMES = {
    "ready": "待开始", "active": "推进中", "waiting": "待验收", "paused": "已暂停",
    "done": "已交付", "failed": "需处理", "cancelled": "已取消",
}
DELIVERY_REVIEW = "待确认交付"
ACTION_NAMES = {
    "create": "已登记", "start": "已领取", "progress": "进展回传", "submit": "候选提交", "handoff": "阶段交接",
    "wait": "登记等待", "report_failure": "登记受阻", "complete": "交付确认", "pause": "暂停", "resume": "恢复",
    "assign": "责任更新", "register_session": "执行会话登记", "record_release": "采用回执",
    "record_acceptance": "验收回传", "observe": "工具观察",
}
HISTORY_STATE_NAMES = {**STATE_NAMES, "waiting": "等待接续", "paused": "范围暂停", "unknown": "待核对", "deferred": "明确后置"}


def project_key(value):
    return str(value).casefold()


def link_history(entity, changes):
    current = entity.get("current", {})
    task_id = current.get("runtime_task_id")
    task = next((x for x in changes if x["id"] == task_id), None)
    if task is None:
        return None
    return {
        "id": task_id,
        "project": task["project"],
        "recorded_revision": current.get("runtime_task_revision"),
        "revision": task["revision"],
        "state": task["state"],
        "owner": task.get("owner"),
        "next_action": task.get("next_action"),
        "needs_review": current.get("runtime_task_revision") != task["revision"],
    }


def criteria_view(criteria):
    return [
        {**criterion, "expected": criterion.get("expected") or criterion.get("expected_behavior") or "验收行为待补充"}
        for criterion in criteria
    ]


def acceptance(change):
    artifact = (change.get("submitted_candidate") or {}).get("artifact", {})
    rows = []
    for criterion in criteria_view(change.get("criteria", [])):
        evidence = change.get("acceptance", {}).get(criterion["id"], {})
        current = bool(
            artifact.get("sha256")
            and evidence.get("candidate_sha256") == artifact["sha256"]
            and evidence.get("candidate_round") == change.get("candidate_round")
            and evidence.get("criteria_revision") == change.get("criteria_revision", 1)
        )
        rows.append({**criterion, "status": evidence.get("status", "pending") if current else "pending"})
    required = [x for x in rows if x.get("required", True)]
    return {"passed": sum(x["status"] == "pass" for x in required), "total": len(required), "criteria": rows}


def task_stage(change, checks=None):
    state = change["state"]
    if state == "ready" and change.get("blocked_by"):
        return "等待前置"
    if change.get("dependency_ready"):
        return "可接续"
    if state == "active":
        kind = (change.get("execution_status") or {}).get("kind")
        return {"wait": "执行等待", "report_failure": "执行受阻"}.get(kind)
    if state == "ready" and change.get("candidate_history"):
        return "待返工"
    if state == "waiting":
        if any(item["state"] != "done" for item in change.get("prerequisites", [])):
            return "等待前置交付"
        checks = checks if checks is not None else acceptance(change)
        if checks["total"] and checks["passed"] == checks["total"]:
            return DELIVERY_REVIEW
        if any(row["status"] == "fail" for row in checks["criteria"] if row.get("required", True)):
            return "验收有未通过项"
    return None


def task_next(change, stage):
    next_action = change.get("next_action")
    if stage == "可接续":
        return ("核对前置交付回执并继续", None)
    return ("确认是否交付", next_action) if stage == DELIVERY_REVIEW else (next_action, None)


def task_brief(change, now_dt):
    state = change["state"]
    checks = acceptance(change)
    stage = task_stage(change, checks)
    reasons = []
    if state not in {"done", "cancelled", "paused"}:
        if state == "failed":
            reasons.append("需处理")
        if not change.get("owner"):
            reasons.append("待安排负责人")
        if not change.get("next_action"):
            reasons.append("待补下一步")
        if state == "waiting":
            reasons.append(stage or "等待验收回传")
        try:
            due = datetime.fromisoformat(change.get("review_at", "").replace("Z", "+00:00"))
            if due.tzinfo is None:
                due = due.replace(tzinfo=timezone.utc)
            if due <= now_dt:
                reasons.append("已到复核时间")
        except (ValueError, TypeError):
            reasons.append("复核时间待核对")
    keys = [
        "id", "title", "project", "state", "revision", "owner", "next_action", "source_ref",
        "authorization", "write_root", "evidence_root", "last_progress_summary", "review_at",
        "waiting_on", "receiver", "resume_condition", "pause_source", "candidate_round", "criteria_revision",
        "active_run_id", "sessions", "last_progress_at", "last_action", "last_tool", "execution_status",
        "current_executor", "project_adoption", "continuation_review", "executor_write_roots", "related_work",
        "readable", "parent_id", "depends_on", "blocked_by", "swarm",
    ]
    task = {k: change.get(k) for k in keys}
    task.update(attention=reasons, acceptance=checks, candidate=(change.get("submitted_candidate") or {}).get("artifact"))
    execution = change.get("execution_status") or {}
    task["display_state"] = stage or STATE_NAMES.get(state, state)
    task["next_owner"] = (
        execution.get("next_owner")
        or (change.get("receiver") if (change.get("last_action") or {}).get("kind") == "handoff" else None)
        or change.get("owner")
        if state == "active"
        else (change.get("receiver") if state == "waiting" else change.get("owner"))
    )
    if state == "ready":
        task["claim_status"] = "等待前置" if change.get("blocked_by") else "等待领取"
    elif state == "active":
        task["claim_status"] = "已领取" if change.get("active_run_id") else "等待领取"
    else:
        task["claim_status"] = task["display_state"]
    if state == "active" and execution:
        task["attention"].append(task["display_state"] + "：" + execution["summary"])
    return task


def continuation_text(projects, generated_at, task_id=None):
    lines = [
        "项目接续摘要",
        f"读取时间：{generated_at}",
        "先回读项目权威入口及事项最新修订，核对本会话职责、原始授权、暂停要求和验收条件。",
    ]
    for project in projects:
        lines += ["", f"项目：{project['title']}（{project['id']}）"]
        if project.get("goal"):
            lines.append("目标：" + project["goal"])
        if project.get("authority_entry"):
            lines.append("权威入口：" + project["authority_entry"])
        if project.get("assessed_at"):
            lines.append("项目判断时间：" + project["assessed_at"])
        if project.get("formal_version"):
            lines.append(f"登记版本：{project['formal_version']} · {project.get('formal_source') or ''}（历史镜像）")
        for label, key in [("源码采用回执", "source_adoption"), ("部署回执", "runtime_release"), ("运行采样", "runtime_observation")]:
            value = project.get(key)
            if value:
                lines.append(f"{label}：{value.get('version')} · {value.get('commit')} · {value.get('verified_at') or value.get('at')}")
        for control in project.get("scope_controls", []):
            lines.append(f"范围约定：{control.get('scope', '')} · {control.get('state', '')}")
        for task in project["tasks"]:
            if task_id and task["id"] != task_id:
                continue
            if not task_id and task["state"] in {"done", "cancelled"}:
                continue
            next_action, continuation = task_next(task, task["display_state"])
            lines += [
                f"事项：{task['title']} [{task['id']}] · {task['display_state']} · Rev {task['revision']}",
                f"负责人：{task.get('owner') or '待安排'}",
                f"下一步（{task.get('next_owner') or '待安排'}）：{next_action or '待补齐'}",
                f"原始要求：{task.get('source_ref') or '待回读'}",
            ]
            if continuation:
                lines.append(f"接续安排：{continuation}")
            approval = task.get("authorization") or {}
            lines.append(f"登记授权：{approval.get('status', '待核对')} · {approval.get('scope', '')} · {approval.get('ref', '')}")
            if task.get("write_root"):
                lines.append("写域：" + task["write_root"])
            if task.get("executor_write_roots"):
                lines.append("登记写域：" + "；".join(task["executor_write_roots"]))
            if task.get("continuation_review"):
                context = task["continuation_review"]
                lines.append("接续复核：原记录引用" + ",".join(context["recorded_versions"]) + "；项目已采用" + context["adopted_version"])
            if task.get("last_progress_summary"):
                lines.append("最近进展：" + task["last_progress_summary"])
            if task["state"] == "paused":
                lines.append("恢复条件：" + (task.get("resume_condition") or "回读原暂停记录及人类明确恢复依据"))
                if task.get("pause_source"):
                    lines.append("暂停依据：" + task["pause_source"])
            if task.get("candidate"):
                lines.append(f"候选：{task['candidate'].get('path')} · SHA256 {task['candidate'].get('sha256')}")
            for criterion in task["acceptance"]["criteria"]:
                lines.append(f"验收 {criterion['id']} [{criterion['status']}]：{criterion['expected']}")
            lines.append(f"最新事项回读：APM.cmd show {task['id']}")
            for ref in task.get("historical_refs", []):
                lines.append(
                    f"关联历史 {ref['id']}：来源任务Rev {ref.get('recorded_revision') or '待核对'}；"
                    f"当前任务Rev {task['revision']} · {STATE_NAMES.get(task['state'], task['state'])}；版本差异待核对"
                )
        for entity in project.get("history_open", []):
            if task_id and entity["id"] != task_id:
                continue
            current = entity["current"]
            lines += [
                f"历史接续：{entity['title']} [{entity['id']}] · {HISTORY_STATE_NAMES.get(entity['display_state'], entity['display_state'])}",
                f"负责人：{entity.get('owner') or '待核对'}",
                f"下一步：{entity.get('next_action') or '待补齐'}",
            ]
            if entity.get("linked_work"):
                linked = entity["linked_work"]
                lines.append(
                    f"关联工作：{linked['project']}/{linked['id']} · {STATE_NAMES.get(linked['state'], linked['state'])} · "
                    f"来源Rev {linked.get('recorded_revision')} / 当前Rev {linked['revision']}；APM.cmd show {linked['id']}"
                )
                if entity.get("resume_condition"):
                    lines.append("当前恢复条件：" + entity["resume_condition"])
            for key in ["candidate_version", "adopted_version", "trigger", "disposition", "resume_condition"]:
                if current.get(key):
                    lines.append(f"{key}：{current[key]}")
            if entity["state"] == "paused":
                lines.append("暂停接续：回读原暂停依据及人类明确恢复要求。")
            lines.append(f"判断时间：{entity.get('assessed_at') or '待核对'}；依据ID：{', '.join(entity.get('based_on') or [])}")
            lines.append(f"原件与判断回读：APM.cmd history-show {entity['id']}")
        if project.get("history_id"):
            lines.append(f"项目来源与覆盖：APM.cmd history-next --project {project['history_id']}")
    lines.append("执行接续沿已核对的负责人和授权；涉及范围取舍时带原话、具体变化与影响请人类决定。")
    return "\n".join(lines)


def build_brief(snapshot, history, project=None, task_id=None, now=None):
    now_dt = now or datetime.now(timezone.utc)
    groups = {}
    for record in history.get("projects", []):
        current = record.get("current", {})
        groups[project_key(record["id"])] = {
            "id": record["id"], "title": record.get("title", record["id"]), "history_id": record["id"],
            "goal": record.get("goal", ""), "authority_entry": record.get("authority_entry", ""),
            "assessed_at": record.get("assessed_at"), "scope_controls": current.get("scope_controls", []),
            "formal_version": current.get("formal_version"), "formal_source": current.get("formal_source"),
            "runtime_release": current.get("runtime_release"),
            "formal_recorded_at": current.get("formal_recorded_at") or (current.get("runtime_release") or {}).get("verified_at"),
            "source_adoption": current.get("source_adoption"), "runtime_observation": current.get("runtime_observation"),
            "lifecycle": current.get("lifecycle"), "tasks": [], "capabilities": [], "issues": [],
        }
    for scope in snapshot.get("project_scopes", []):
        groups.setdefault(project_key(scope["project"]), {"id": scope["project"], "title": scope["project"], "tasks": [], "capabilities": [], "issues": []})
    for change in snapshot.get("changes", []):
        key = project_key(change["project"])
        group = groups.setdefault(key, {"id": change["project"], "title": change["project"], "tasks": [], "capabilities": [], "issues": []})
        group["tasks"].append(task_brief(change, now_dt))
    for entity in history.get("entities", []):
        group = groups.get(project_key(entity["project_id"]))
        if group is not None:
            group["capabilities"].append({k: entity.get(k) for k in ["id", "title", "current", "assessed_at", "freshness", "based_on", "sessions"]})
    for issue in history.get("issues", []):
        group = groups.get(project_key(issue.get("project_id", "")))
        if group is not None and issue.get("state") == "open":
            group["issues"].append(issue)
    if project:
        groups = {k: v for k, v in groups.items() if k == project_key(project)}
        if not groups:
            raise ValueError("项目不在当前账本与历史范围中")
    for item in groups.values():
        item["history_open"] = []
        review_issues = [x for x in item["issues"] if x.get("category") != "source_coverage"]
        for entity in item["capabilities"]:
            linked = link_history({**entity, "project_id": item["id"]}, snapshot.get("changes", []))
            entity["linked_work"] = linked
            reasons = list(dict.fromkeys(("责任待核对：" if x.get("category") == "responsibility" else "依据待核对：") + x["message"] for x in review_issues if x.get("entity_id") == entity["id"]))
            if linked and linked["needs_review"]:
                reasons.append("关联历史版本待核对")
            if linked:
                target = next((t for t in item["tasks"] if t["id"] == linked["id"]), None)
                if target and linked["needs_review"]:
                    target.setdefault("historical_refs", []).append({**linked, "id": entity["id"]})
                if target:
                    if target["state"] not in {"paused", "done", "cancelled"}:
                        target["attention"] = list(dict.fromkeys(target["attention"] + reasons))
                    continue
                task = next(t for t in snapshot["changes"] if t["id"] == linked["id"])
                effective = task_brief(task, now_dt)
                if effective["state"] not in {"done", "cancelled"}:
                    if effective["state"] != "paused":
                        effective["attention"] = list(dict.fromkeys(effective["attention"] + reasons))
                    item["history_open"].append({**entity, **effective, "id": entity["id"], "kind": "history", "project": item["id"], "linked_work": linked, "display_state": effective["state"]})
                continue
            current = entity.get("current") or {}
            if current.get("state") in {"done", "cancelled"}:
                continue
            state = current.get("state", "unknown")
            deferred = current.get("phase") == "deferred" or current.get("disposition") == "deferred"
            item["history_open"].append({**entity, "kind": "history", "project": item["id"], "state": state, "display_state": "deferred" if deferred else state, "owner": current.get("owner") or current.get("triage_owner"), "next_action": current.get("next_action"), "attention": [] if state == "paused" or deferred else reasons, "acceptance": {"total": 0, "passed": 0}})
        item["review_counts"] = {
            "responsibility_basis": len(review_issues),
            "linked_versions": sum(bool((x.get("linked_work") or {}).get("needs_review")) for x in item["capabilities"]),
            "source_coverage": sum(x.get("category") == "source_coverage" for x in item["issues"]),
        }
        item["continuations"] = [dict(t, kind="work") for t in item["tasks"]] + item["history_open"]
    if task_id and task_id.startswith("T:"):
        task_id = resolve_reference(task_id, [t for p in groups.values() for t in p["continuations"]])["id"]
    if task_id and not any(t["id"] == task_id for p in groups.values() for t in p["continuations"]):
        raise ValueError("事项不在当前选定项目中")
    if task_id:
        groups = {k: v for k, v in groups.items() if any(t["id"] == task_id for t in v["continuations"])}
    projects = list(groups.values())
    rank = {"failed": 0, "active": 1, "waiting": 2, "ready": 3, "paused": 4, "done": 5, "cancelled": 6}
    for item in projects:
        item["tasks"].sort(key=lambda t: (rank.get(t["state"], 4), t.get("review_at") or "", t["id"]))
        item["counts"] = {state: sum(t["state"] == state for t in item["tasks"]) for state in STATE_NAMES}
        item["attention_count"] = sum(bool(t["attention"]) for t in item["continuations"])
    projects.sort(key=lambda p: (-p["attention_count"], p["title"]))
    generated_at = now_dt.isoformat()
    future = []
    for p in projects:
        for task in p["tasks"]:
            if task["state"] in {"paused", "done", "cancelled"}:
                continue
            try:
                due = datetime.fromisoformat((task.get("review_at") or "").replace("Z", "+00:00"))
                if due.tzinfo is None:
                    due = due.replace(tzinfo=timezone.utc)
                if due > now_dt:
                    future.append(due)
            except ValueError:
                pass
    return {
        "generated_at": generated_at,
        "next_review_at": min(future).isoformat() if future else None,
        "runtime_cursor": snapshot.get("cursor", 0),
        "history_cursor": history.get("cursor", 0),
        "projects": projects,
        "coverage": history.get("coverage", {}),
        "counts": {state: sum(p["counts"][state] for p in projects) for state in STATE_NAMES},
        "observations_needing_correlation": len(snapshot.get("observations_needing_correlation", [])),
        "continuation_text": continuation_text(projects, generated_at, task_id),
    }


def short_brief(brief, task_id=None, limit=6, *, catalog=None):
    result = deepcopy(brief)
    all_tasks = [t for p in result["projects"] for t in p["continuations"]]
    if task_id and task_id.startswith("T:"):
        task_id = resolve_reference(task_id, all_tasks)["id"]
    catalog = {} if catalog is None else catalog
    reader = Reader(catalog=catalog, tasks=all_tasks)
    lines = ["当前接续", "读取时间：" + brief["generated_at"]]
    projects = []
    for project in result["projects"]:
        rows = project["continuations"]
        selected = [t for t in rows if t["id"] == task_id] if task_id else [t for t in rows if t.get("kind") == "work" and t["state"] not in {"done", "cancelled"}]
        selected.sort(key=lambda t: (t.get("last_action") or {}).get("at", ""), reverse=True)
        selected.sort(key=lambda t: not bool(t.get("execution_status")))
        selected.sort(key=lambda t: t["state"] == "paused")
        total = len(selected)
        selected = selected if task_id else selected[:limit]
        lines += ["", f"{project['title']}：开放 {sum(project['counts'].get(s, 0) for s in ['active', 'ready', 'waiting', 'failed'])} · 暂停 {project['counts'].get('paused', 0)} · 已交付 {project['counts'].get('done', 0)}"]
        if project.get("authority_entry"):
            lines.append("权威入口：" + project["authority_entry"])
        for label, key in [("源码采用回执", "source_adoption"), ("部署回执", "runtime_release"), ("运行采样", "runtime_observation")]:
            v = project.get(key)
            if v:
                lines.append(f"{label}：{v.get('version')} / {str(v.get('commit') or '')[:8]} · {v.get('verified_at') or v.get('at')}")
        if project.get("formal_version"):
            lines.append(f"历史登记：{project['formal_version']} · 版本依据时间 {project.get('formal_recorded_at') or '见原件'}")
        for c in project.get("scope_controls", []):
            lines.append(f"范围约定：{c.get('scope')} · {c.get('state')}")
        compact = []
        for t in selected:
            row = {k: t.get(k) for k in ["id", "title", "kind", "state", "display_state", "revision", "owner", "next_action", "next_owner", "last_action", "last_tool", "last_progress_summary", "last_progress_at", "execution_status", "claim_status", "source_ref", "pause_source", "resume_condition", "receiver", "waiting_on", "project_adoption", "continuation_review", "executor_write_roots", "related_work"]}
            row["detail_command"] = "APM.cmd brief --task " + reference(t["id"]) + " --full --text"
            row["readable"] = task_view(t, catalog, all_tasks)
            compact.append(row)
            label = t.get("display_state") or STATE_NAMES.get(t["state"], t["state"])
            lines += [row["readable"]["text"]]
            if t.get("claim_status"):
                lines.append("领取：" + t["claim_status"])
            if t.get("related_work"):
                peers = sorted({key for group in t["related_work"] for key in group["task_ids"] if key != t["id"]})
                lines.append("关联事项：" + "、".join(reference(key) for key in peers))
            if t.get("continuation_review"):
                context = t["continuation_review"]
                lines.append("接续复核：原记录引用" + ",".join(context["recorded_versions"]) + "；项目已采用" + context["adopted_version"])
            if t.get("last_action"):
                a = t["last_action"]
                kind = a.get("kind", "进展回传")
                act_label = ACTION_NAMES.get(kind, kind)
                detail = a.get("summary") if a.get("summary") not in {kind, t.get("last_progress_summary"), t.get("next_action")} else ""
                lines.append(f"最近动作：{act_label}{' · ' + reader.text(detail[:160]) if detail else ''}")
            if t.get("execution_status"):
                lines.append(f"{label}：{t['execution_status']['summary']}；等待 {t['execution_status'].get('waiting_on') or t.get('next_owner')}")
            if t["state"] == "paused":
                lines.append(f"恢复：{t.get('resume_condition') or t.get('next_action')}；依据 {t.get('pause_source')}")
            lines.append("详情：" + row["detail_command"])
            if task_id:
                auth = t.get("authorization") or {}
                row.update(authorization=auth, write_root=t.get("write_root"), acceptance=t.get("acceptance"))
                lines.append(f"依据：{t.get('source_ref')}；授权 {auth.get('status')} · {auth.get('ref')}")
                lines.append(f"写域：{t.get('write_root')}；当前候选验收 {t['acceptance']['passed']}/{t['acceptance']['total']}")
        omitted = total - len(compact)
        if omitted:
            lines.append(f"其余 {omitted} 项：APM.cmd brief --project {project['id']} --full --text")
        if project.get("history_open"):
            lines.append(f"历史接续 {len(project['history_open'])} 项：APM.cmd history-next --project {project.get('history_id') or project['id']}")
        projects.append({k: project.get(k) for k in ["id", "title", "counts", "authority_entry", "assessed_at", "formal_recorded_at", "formal_version", "formal_source", "runtime_release", "source_adoption", "runtime_observation", "scope_controls"]} | {"tasks": compact, "omitted_tasks": omitted, "history_open_count": len(project.get("history_open", []))})
    result = {k: result[k] for k in ["generated_at", "runtime_cursor", "history_cursor", "counts", "observations_needing_correlation"]}
    result.update(projects=projects, continuation_text=reader.text("\n".join(lines)), detail_command="APM.cmd brief --full --text", readable_references=reader.references)
    return result
