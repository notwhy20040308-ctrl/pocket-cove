"""前序事实、当前采用事实与独立模拟库，通过 CLI 子进程演示。"""

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]


def write(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")


def run(output):
    run_id = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    folder = output / run_id
    folder.mkdir(parents=True)
    (folder / "requests").mkdir()
    transcript = []
    database = folder / "initial.sqlite3"

    def cli(label, *args, request=None, expected=0):
        extra = list(args)
        if request is not None:
            path = folder / "requests" / f"{label}.json"
            write(path, request)
            extra += ["--file", str(path)]
        command = [sys.executable, "-m", "apm", "--db", str(database), *extra]
        process = subprocess.run(command, cwd=ROOT, capture_output=True, encoding="utf-8",
                                 env={**os.environ, "PYTHONUTF8": "1"})
        try:
            data = json.loads(process.stdout if process.returncode == 0 else process.stderr)
        except json.JSONDecodeError:
            raise RuntimeError(f"{label}: {process.stdout} {process.stderr}") from None
        write(folder / f"{label}.json", data)
        transcript.append({"step": label, "database": database.name, "arguments": extra,
                           "exit_code": process.returncode, "output": f"{label}.json"})
        if process.returncode != expected:
            raise RuntimeError(f"{label}: expected {expected}, got {process.returncode}: {data}")
        return data

    seed = json.loads((ROOT / "examples/initial-items.json").read_text(encoding="utf-8"))
    write(folder / "initial-facts.json", seed)
    cli("01-init", "init")
    for index, request in enumerate(seed["items"], start=2):
        cli(f"{index:02}-seed", "apply", request=request)
    progress = json.loads((ROOT / "examples/r54-backend-progress.json").read_text(encoding="utf-8"))
    cli("04-r54-backend-progress", "apply", request=progress)
    release_progress = json.loads((ROOT / "examples/r53-release-r3-progress.json").read_text(encoding="utf-8"))
    for index, request in enumerate(release_progress["items"], start=1):
        cli(f"04-r53-progress-{index}", "apply", request=request)
    initial = cli("05-initial-inbox", "inbox")
    assert len(initial["items"]) == 3
    reminders = cli("06-initial-reminders", "reminders")
    assert len(reminders["candidates"]) == 2
    cards = {}
    for index, request in enumerate(seed["items"], start=7):
        cards[request["task_id"]] = cli(f"{index:02}-initial-card", "show", request["task_id"])
    write(folder / "initial-cards.json", {"mode": "offline_initial_snapshot", "cards": cards})
    r53_fact = cards["sampleapp:r53-adoption"]["task"]
    assert r53_fact["state"] == "waiting"
    assert r53_fact["revision"] == 4
    assert r53_fact["pinned"]["previous_combined_review"]["verdict"] == "blocked/high"
    assert r53_fact["pinned"]["combined_review_thread"] == "01a197c3-e6ba-7270-a8cc-52764a8b619a"
    r54_fact = cards["sampleapp:r54-first-three"]["task"]
    assert r54_fact["state"] == "active"
    assert r54_fact["pinned"]["backend_progress"]["commit"] == "7a6608c38c17a1a5fcdc8da2e7a4badfa12e04bb"
    assert r54_fact["pinned"]["frontend_progress"]["state"] == "implementing"
    assert r54_fact["pinned"]["overall_adoption"] == "pending"
    initial_hash = hashlib.sha256(database.read_bytes()).hexdigest()
    current = folder / "current.sqlite3"
    shutil.copy2(database, current)
    database = current
    completed = json.loads((ROOT / "examples/adoption-completed.json").read_text(encoding="utf-8"))
    for index, request in enumerate(completed["items"], start=1):
        cli(f"current-adoption-{index}", "apply", request=request)
    current_inbox = cli("current-inbox", "inbox")
    assert [item["id"] for item in current_inbox["items"]] == ["sampleapp:work-goal-decision"]
    current_reminders = cli("current-reminders", "reminders")
    assert [item["task_id"] for item in current_reminders["candidates"]] == ["sampleapp:work-goal-decision"]
    current_cards = {}
    for index, request in enumerate(seed["items"], start=1):
        current_cards[request["task_id"]] = cli(f"current-card-{index}", "show", request["task_id"])
    for task_id in ("sampleapp:r53-adoption", "sampleapp:r54-first-three"):
        task = current_cards[task_id]["task"]
        assert task["state"] == "done"
        assert task["completion_evidence"]
        assert task["pinned"]["current_runtime"]["source"] == "3006f2619cb11fdb9ffc68be565a8207f57431b8"
        history = cli("current-events-" + task_id.split(":")[1], "events", "--task", task_id)
        assert history["events"][0]["action"] == "create"
        assert history["events"][-1]["snapshot"]["state"] == "done"
        assert history["events"][-1]["actor"] == "coordinator-handoff-record"
    assert current_cards["sampleapp:r53-adoption"]["task"]["pinned"]["adopted_version"] == "v0.18.22"
    assert current_cards["sampleapp:r54-first-three"]["task"]["pinned"]["adopted_version"] == "v0.18.23"
    assert current_cards["sampleapp:work-goal-decision"]["task"]["state"] == "waiting"
    assert current_cards["sampleapp:work-goal-decision"]["task"]["wait_kind"] == "decision"
    write(folder / "current-cards.json", {"mode": "coordinator_handoff_record", "cards": current_cards})
    current_hash = hashlib.sha256(current.read_bytes()).hexdigest()
    simulation = folder / "simulation.sqlite3"
    shutil.copy2(folder / "initial.sqlite3", simulation)
    database = simulation
    sequence = 10

    def mutate(task, action, body, expected=0):
        nonlocal sequence
        sequence += 1
        revision = cli(f"{sequence:02}-read", "show", task)["task"]["revision"]
        request = {"operation_id": f"offline_simulation:{sequence}", "actor": "offline_simulation",
                   "task_id": task, "action": action, "expected_revision": revision, "body": body}
        return cli(f"{sequence:02}-{action}", "apply", request=request, expected=expected)

    r53 = "sampleapp:r53-adoption"
    notice = next(item for item in reminders["candidates"] if item["task_id"] == r53)
    mutate(r53, "reminder.record", {"reminder_id": notice["id"], "channel": "cli-local", "receipt": "offline_simulation:CLI展示"})
    mutate(r53, "reminder.ack", {"reminder_id": notice["id"], "note": "offline_simulation：已阅，继续等组合报告"})
    mutate(r53, "update", {"wait_kind": "adoption", "waiting_on": "offline_simulation：等待统筹安排采用",
                            "next_action": "offline_simulation：组合通过后安排采用",
                            "source": "offline_simulation:combined-review-pass",
                            "evidence": ["offline_simulation:combined-review-pass"]})
    mutate(r53, "transition", {"to": "active", "source": "offline_simulation:adoption-start",
                                "next_action": "offline_simulation：执行原项目采用核验"})
    mutate(r53, "transition", {"to": "done", "source": "offline_simulation:adoption-accepted",
                                "next_action": "offline_simulation：结果已归档",
                                "result": "offline_simulation：精确候选采用完成并验收",
                                "completion_evidence": ["offline_simulation:adoption-accepted"]})

    r54 = "sampleapp:r54-first-three"
    mutate(r54, "reassign", {"owner": "offline_simulation:r54-author", "source": "offline_simulation:assignment"})
    mutate(r54, "transition", {"to": "failed", "source": "offline_simulation:check-failed",
                                "failure_evidence": ["offline_simulation:区域保存未通过"], "next_action": "offline_simulation：修正区域保存"})
    mutate(r54, "transition", {"to": "active", "source": "offline_simulation:retry", "next_action": "offline_simulation：修复并复测"})
    mutate(r54, "transition", {"to": "waiting", "source": "offline_simulation:review-request", "wait_kind": "review",
                                "waiting_on": "offline_simulation:reviewer", "next_action": "offline_simulation：等待独审结果"})
    mutate(r54, "transition", {"to": "done", "source": "offline_simulation:review-pass", "result": "offline_simulation：前三项修复验收",
                                "completion_evidence": ["offline_simulation:review-pass"], "next_action": "offline_simulation：保存结果"})

    goal = "sampleapp:work-goal-decision"
    mutate(goal, "transition", {"to": "paused", "source": "offline_simulation:human-pause", "pause_reason": "offline_simulation：等待业务优先级",
                                 "resume_condition": "offline_simulation：人类明确恢复"})
    mutate(goal, "transition", {"to": "active", "source": "offline_simulation:implicit-resume-rejected"}, expected=2)
    mutate(goal, "resume", {"source": "offline_simulation:human-resume"})
    decision = cli("30-decision-inbox", "inbox", "--wait-kind", "decision")
    assert len(decision["items"]) == 1
    assert decision["items"][0]["id"] == goal
    final = cli("31-simulation-inbox", "inbox")
    assert len(final["items"]) == 1
    assert final["items"][0]["state"] == "waiting"
    events = cli("32-simulation-events", "events", "--after", "0")
    cursor = events["next_cursor"]
    assert cli("33-cursor-tail", "events", "--after", str(cursor))["events"] == []
    for task in (r53, r54):
        assert cli("34-final-" + task.split(":")[1], "show", task)["task"]["state"] == "done"
    assert hashlib.sha256((folder / "initial.sqlite3").read_bytes()).hexdigest() == initial_hash
    assert hashlib.sha256(current.read_bytes()).hexdigest() == current_hash
    write(folder / "transcript.json", transcript)
    summary = {
        "mode": "offline_simulation", "run": str(folder), "cli_calls": len(transcript),
        "initial_facts_db": str(folder / "initial.sqlite3"), "initial_sha256": initial_hash,
        "current_facts_db": str(current), "current_sha256": current_hash,
        "current_facts_mode": "coordinator_handoff_record",
        "current_done": {task_id: current_cards[task_id]["task"]["pinned"]["adopted_version"]
                         for task_id in (r53, r54)},
        "current_pending": [item["id"] for item in current_inbox["items"]],
        "current_runtime": current_cards[r54]["task"]["pinned"]["current_runtime"],
        "simulation_db": str(simulation), "initial_items": 3,
        "r53_initial_fact": {"state": r53_fact["state"], "revision": r53_fact["revision"],
                             "waiting_on": r53_fact["waiting_on"], "pinned": r53_fact["pinned"]},
        "r54_initial_fact": {"overall_state": r54_fact["state"], "backend": r54_fact["pinned"]["backend_progress"],
                             "frontend": r54_fact["pinned"]["frontend_progress"], "adoption": "pending"},
        "simulated_done": [r53, r54], "remaining": {"id": goal, "state": "waiting", "authorization": "pending"},
        "observations": ["本地提醒展示→送达记录→确认", "待验收→待采用→执行→证据完成", "改派→失败→返工→待评审→完成",
                         "暂停保留→普通转换恢复被拒→显式恢复原等待", "原始事实库指纹保持", "游标增量查询结束"]}
    write(folder / "summary.json", summary)
    write(output / "latest.json", {"run": str(folder), "summary": str(folder / "summary.json"),
                                  "current_db": str(current), "current_cards": str(folder / "current-cards.json"),
                                  "current_inbox": str(folder / "current-inbox.json")})
    return summary


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, default=Path("./fixtures/sample-data"))
    args = parser.parse_args()
    print(json.dumps(run(args.out), ensure_ascii=False, indent=2))
