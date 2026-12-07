"""三个渠道共用通知契约的隔离演示。"""
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from apm.notifications import OfflineAdapter, simulate_delivery

OUTPUT = Path("./fixtures/sample-data")


def write(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")


def run():
    latest = json.loads((OUTPUT / "demo/latest.json").read_text(encoding="utf-8"))
    database = Path(latest["current_db"])
    fingerprint = hashlib.sha256(database.read_bytes()).hexdigest()
    folder = OUTPUT / "notifications" / datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    folder.mkdir(parents=True)
    transcript = []

    def cli(label, *args):
        result = subprocess.run([sys.executable, "-m", "apm", "--db", str(database), *args], cwd=ROOT,
                                env={**os.environ, "PYTHONUTF8": "1"}, capture_output=True, encoding="utf-8")
        if result.returncode:
            raise RuntimeError(result.stderr)
        parsed = json.loads(result.stdout)
        write(folder / f"{label}.json", parsed)
        transcript.append({"step": label, "arguments": args, "exit_code": 0})
        return parsed

    reminders = cli("candidates", "reminders")
    assert "channel" not in reminders
    reminder = next(item for item in reminders["candidates"] if item["task_id"] == "sampleapp:work-goal-decision")
    plans, results = {}, {}
    for channel in ("qq", "codex", "other"):
        plan = cli(f"plan-{channel}", "notify-plan", "--reminder", reminder["id"], "--channel", channel,
                   "--target-file", str(ROOT / f"examples/targets/{channel}.json"),
                   "--config", str(ROOT / "examples/notification-config.json"))
        plans[channel] = plan
        outcomes = {"qq": ["indeterminate"], "codex": ["provider_accepted"], "other": ["failed", "provider_accepted"]}[channel]
        adapter, journal = OfflineAdapter(channel, outcomes=outcomes), {}
        trace = [simulate_delivery(plan, adapter, journal)]
        journal = json.loads(json.dumps(journal))
        trace.append(simulate_delivery(plan, adapter, journal))
        if channel == "other":
            assert trace[-1]["decision"] == "retry_later"
            trace.append(simulate_delivery(plan, adapter, journal, retry=True))
        if channel == "qq":
            assert trace[-1]["decision"] == "reconciled"
        if channel == "codex":
            assert trace[-1]["decision"] == "reuse_receipt"
        assert all(item["human_ack"] == "pending" for item in trace)
        write(folder / f"simulation-{channel}.json", {"capabilities": adapter.capabilities(), "trace": trace,
                                                     "journal": journal, "transport": adapter.transport})
        results[channel] = {"calls": adapter.calls, "last_decision": trace[-1]["decision"],
                            "receipt_state": trace[-1]["receipt"]["state"], "human_ack": "pending"}
    assert len({plan["intent_id"] for plan in plans.values()}) == 3
    assert hashlib.sha256(database.read_bytes()).hexdigest() == fingerprint
    write(folder / "transcript.json", transcript)
    summary = {"mode": "offline_simulation", "source_db": str(database), "source_sha256": fingerprint,
               "cli_calls": len(transcript), "channels": results,
               "observations": ["同一提醒以参数选择三个独立渠道意图", "未知结果先核对回执", "已知回执账本重载后复用",
                                "明确失败后显式重试", "各渠道传输回执保留人类确认pending", "源事项库指纹保持"],
               "summary": str(folder / "summary.json")}
    write(folder / "summary.json", summary)
    write(OUTPUT / "notifications/latest.json", summary)
    return summary


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    print(json.dumps(run(), ensure_ascii=False, indent=2))
