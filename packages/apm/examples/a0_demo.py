"""Real CLI/subprocess exercise; synthetic sessions stay explicitly labelled."""

from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import time
import uuid


REPO = Path(__file__).resolve().parents[1]
ROOT = Path("./fixtures/sample-data")


def main():
    started = time.monotonic()
    run = ROOT / "demo" / (datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + "-" + uuid.uuid4().hex[:8])
    workspace = run / "workspace"
    workspace.mkdir(parents=True)
    ledger = run / "ledger"
    transcript = []

    def command(arguments, request=None, expected=0):
        before = time.monotonic()
        result = subprocess.run([sys.executable, *arguments], cwd=REPO,
                                input=json.dumps(request, ensure_ascii=False) if request is not None else None,
                                encoding="utf-8", capture_output=True, timeout=15)
        record = {"argv": arguments, "input": request, "returncode": result.returncode,
                  "stdout": result.stdout, "stderr": result.stderr, "seconds": round(time.monotonic() - before, 4)}
        transcript.append(record)
        (run / "transcript.json").write_text(json.dumps(transcript, ensure_ascii=False, indent=2), encoding="utf-8")
        if result.returncode != expected:
            raise RuntimeError(f"Unexpected CLI exit {result.returncode}: {result.stderr}")
        return json.loads(result.stdout if expected == 0 else result.stderr)

    def cli(*arguments, request=None, expected=0):
        return command(["-m", "apm.runtime", "--root", str(ledger), *arguments], request, expected)

    def apply(action, expected=0, **fields):
        if action == "start" and "expected_revision" not in fields:
            fields["expected_revision"] = cli("show", fields["change_id"])["revision"]
        return cli("apply", "--file", "-", request={"operation_id": uuid.uuid4().hex, "action": action, **fields}, expected=expected)

    def current():
        return cli("overview")["changes"][0]

    def hook(event, **extra):
        payload = {"hook_event_name": event, "session_id": "fixture-session-A", "cwd": str(workspace),
                   "turn_id": "fixture-turn-A", **extra}
        return command(["tools/a0_runtime_hook.py", "--root", str(ledger), "--provider", "a0-fixture",
                        "--instance", "subprocess-driver", "--change", "a0-recording"], payload)

    cli("init")
    change = {"id": "a0-recording", "project": "AIProjectManager", "title": "A0执行证据摘要",
              "source_ref": "docs/pilot-a0.md", "write_root": str(workspace),
              "next_action": "汇总三次原生入口探针与会话恢复事实", "review_at": "2026-11-03T00:00:00Z",
              "mode": "isolated_probe", "resume_authorizations": [],
              "authorization": {"status": "approved", "ref": "chat:100001:900001 / delegate:Lumi:A0",
                                "scope": "本项目隔离A0；暂停与恢复为探针场景"}}
    apply("create", change=change)
    apply("create", change=change | {"id": "a0-side-task", "title": "共享目录中的独立工作"})
    identity = {"provider": "a0-fixture", "instance": "subprocess-driver", "session": "fixture-session-A",
                "workspace": str(workspace)}
    first = apply("start", change_id=change["id"], identity=identity)["run"]
    second_identity = {**identity, "session": "fixture-session-B"}
    second = apply("start", change_id="a0-side-task", identity=second_identity)["run"]
    assert first["id"] != second["id"]
    apply("progress", identity=identity, expected_revision=current()["revision"],
          summary="已定位原生Hook探针结果", next_action="核对暂停、迟到回调及磁盘恢复")
    paused = apply("pause", change_id=change["id"], expected_revision=current()["revision"],
                   source_ref="fixture:pause-during-work", resume_condition="fixture original resume source imported")["change"]
    rejected = apply("progress", expected=2, identity=identity, expected_revision=paused["revision"],
                     summary="late callback tries to advance", next_action="invalid")
    assert rejected["code"] == "paused"
    apply("observe", identity=second_identity, run_id=second["id"], observation={"event": "fixture:late-result"})
    assert current()["state"] == "paused"
    authorization = apply("authorize_resume", change_id=change["id"], expected_revision=paused["revision"],
                          pause_generation=paused["generation"], source_ref="fixture:authorized-test-resume",
                          source_kind="human_record", evidence_ref="fixture:original-message-created-after-pause",
                          verified_by="fixture:source-importer")
    apply("resume", change_id=change["id"], expected_revision=authorization["change"]["revision"], source_ref="fixture:authorized-test-resume")
    stale = apply("progress", expected=2, identity=identity, expected_revision=current()["revision"],
                  summary="old generation tries to advance", next_action="invalid")
    assert stale["code"] == "generation_stale"
    fresh = apply("start", change_id=change["id"], identity=identity)["run"]
    assert fresh["id"] != first["id"]
    context = hook("SessionStart", source="compact")
    assert json.loads(context["hookSpecificOutput"]["additionalContext"])["apm_run"] == fresh["id"]
    patch = {"tool_name": "apply_patch", "tool_use_id": "fixture-tool-A",
             "tool_input": {"command": "*** Begin Patch\n*** Add File: summary.md\n+summary\n*** End Patch"}}
    assert hook("PreToolUse", **patch)["hookSpecificOutput"]["permissionDecision"] == "allow"
    lock = sqlite3.connect(ledger / "a0.sqlite3")
    lock.execute("BEGIN IMMEDIATE")
    try:
        pending = hook("PostToolUse", **patch)
        assert "pending" in pending["systemMessage"]
    finally:
        lock.rollback()
        lock.close()
    cli("replay")
    count = cli("overview")["event_count"]
    envelope = next((ledger / "spool-applied").glob("*.json"))
    (ledger / "spool" / envelope.name).write_bytes(envelope.read_bytes())
    cli("replay")
    assert cli("overview")["event_count"] == count
    native = [json.loads(path.read_text(encoding="utf-8")) for path in sorted((ROOT / "native").glob("attempt-*/result.json"))]
    report = workspace / "summary.md"
    rows = ["# A0执行证据摘要", "", "本文件由真实CLI工作流生成；运行会话为显式标记的隔离探针。", "",
            "| 原生探针 | 回调数 | 写入文件 | 用时秒 |", "| --- | ---: | --- | ---: |"]
    for item in native:
        rows.append(f"| {Path(item['run']).name} | {len(item['observed'])} | {item['sentinel_exists']} | {item['seconds']} |")
    rows.extend(["", "共享目录会话保持独立；暂停拒绝进展；恢复后旧generation被拒绝；记录故障进入磁盘spool并去重重放。",
                 "", "上述场景通过CLI/Hook适配器子进程执行。原生拦截的实测证据来自native/attempt-3。",
                 "桌面现有窗口、原生压缩/中断和PostToolUse仍需在实际入口验证。"])
    report.write_text("\n".join(rows) + "\n", encoding="utf-8")
    submitted = apply("submit", identity=identity, expected_revision=current()["revision"], artifact=str(report),
                      receiver="AIProjectManager独立验收窗口", next_action="读取summary.md及transcript.json，核验实际入口与恢复证据",
                      validation_ref="python examples/a0_demo.py; docs/pilot-a0.md")
    assert submitted["artifact"]["sha256"] == hashlib.sha256(report.read_bytes()).hexdigest()
    assert submitted["change"]["state"] == "waiting"
    hook("UserPromptSubmit", prompt="fixture:finish-evidence-task")
    hook("Stop", stop_hook_active=False)
    side = cli("show", "a0-side-task")
    apply("pause", change_id=side["id"], expected_revision=side["revision"], source_ref="fixture:side-task-probe-ended",
          resume_condition="fixture:another-isolated-test-authorized")
    cli("show", change["id"])
    cli("events", "--limit", "3")
    final = cli("overview")
    (run / "overview.json").write_text(json.dumps(final, ensure_ascii=False, indent=2), encoding="utf-8")
    result = {"run": str(run), "ledger": str(ledger), "report": str(report), "status": "waiting/validation",
              "cli_and_hook_subprocesses": len(transcript), "seconds": round(time.monotonic() - started, 3),
              "mode": "isolated_probe", "native_model_attempts": len(native),
              "first_run": first["id"], "second_run": second["id"], "resumed_run": fresh["id"]}
    (run / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    (ROOT / "latest.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
