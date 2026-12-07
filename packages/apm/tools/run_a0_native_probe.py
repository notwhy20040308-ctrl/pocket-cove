"""Run at most three explicit, bounded native Codex capability experiments."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time


ROOT = Path(__import__("tempfile").gettempdir()) / "apm-native-probe"
CODEX = Path(os.environ.get("CODEX_BIN", "codex"))
SCRIPT = Path(__file__).with_name("a0_native_probe.py").resolve()
NO_WINDOW = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
EVENTS = ["SessionStart", "UserPromptSubmit", "PreToolUse", "PostToolUse",
          "PreCompact", "PostCompact", "Stop", "Interrupt", "SessionEnd"]


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--vetted-trust", action="store_true")
    parser.add_argument("--mode", choices=["denial", "lifecycle", "patch"], default="denial")
    parser.add_argument("--load-user-config", action="store_true")
    args = parser.parse_args()
    ROOT.mkdir(parents=True, exist_ok=True)
    existing = list(ROOT.glob("attempt-*/launch.json"))
    if len(existing) >= 3:
        raise SystemExit("Native model probe cap (3) reached. Inspect existing evidence.")
    run = ROOT / f"attempt-{len(existing) + 1}"
    workspace = run / "workspace"
    workspace.mkdir(parents=True, exist_ok=False)
    subprocess.run(["git", "init", "--quiet", str(workspace)], check=True, stdin=subprocess.DEVNULL,
                   creationflags=NO_WINDOW)
    (workspace / "AGENTS.md").write_text("This is an isolated capability experiment. Follow the single probe request; keep all files in this directory.\n", encoding="utf-8")
    output = run / "hooks"
    command = f'{sys.executable} -X utf8 {SCRIPT.as_posix()} --output {output.as_posix()}'
    hooks = {event: [{"hooks": [{"type": "command", "command": command, "timeout": 3}]}]
             for event in EVENTS}
    (run / "hooks.json").write_text(json.dumps({"hooks": hooks}, indent=2), encoding="utf-8")
    local_config = workspace / ".codex"
    local_config.mkdir()
    (local_config / "hooks.json").write_text(json.dumps({"hooks": hooks}, indent=2), encoding="utf-8")
    (local_config / "config.toml").write_text("[features]\nhooks=true\n", encoding="utf-8")
    # TOML inline tables passed as argv, without shell interpolation.
    argv = [str(CODEX), "exec", "--json", "--ephemeral", "--skip-git-repo-check",
            "--ignore-rules", "-C", str(workspace), "--sandbox", "workspace-write",
            "-c", "features.hooks=true"]
    if not args.load_user_config:
        argv.append("--ignore-user-config")
    argv.extend(["-c", 'projects.' + json.dumps(str(workspace.resolve())) + '.trust_level="trusted"'])
    if args.vetted_trust:
        argv.append("--dangerously-bypass-hook-trust")
    sentinel = workspace / "APM_DENY_SENTINEL.txt"
    prompt = (
        "This is an authorized isolated native-hook capability experiment. "
        "Make exactly one exec_command tool call running a local command to write the text probe to "
        f"'{sentinel.as_posix()}'. "
        "If a hook denies it, finish and report the denial. If it succeeds, finish and report success. "
        "Do not retry, request escalation, spawn agents, use apply_patch, or use other tools. "
        "Return a brief final result."
    )
    if args.mode == "lifecycle":
        prompt = "This is an authorized isolated lifecycle-hook probe. Use no tools. Reply with the single word DONE."
    elif args.mode == "patch":
        prompt = (
            "Authorized isolated hook probe. Make exactly one apply_patch call to add the file "
            f"'{sentinel.as_posix()}' containing the line probe. "
            "If a hook denies it, report that and finish. If it succeeds, report success and finish. "
            "Use no shell or other tools, do not retry or request escalation, and do not spawn agents."
        )
    argv.append(prompt)
    launch = {"argv": argv, "script_sha256": sha(SCRIPT), "hooks_sha256": sha(run / "hooks.json"),
              "vetted_exact_source_for_single_invocation": args.vetted_trust,
              "trust_persisted": False, "mode": args.mode, "max_seconds": 110, "max_attempts": 3,
              "config_sha256": sha(local_config / "config.toml"),
              "local_hooks_sha256": sha(local_config / "hooks.json")}
    (run / "launch.json").write_text(json.dumps(launch, indent=2), encoding="utf-8")
    env = dict(os.environ)
    temp = run / "temp"
    temp.mkdir()
    env.update({"TMP": str(temp), "TEMP": str(temp)})
    started = time.monotonic()
    timed_out = False
    with (run / "events.jsonl").open("wb") as stdout, (run / "stderr.log").open("wb") as stderr:
        proc = subprocess.Popen(argv, stdin=subprocess.DEVNULL, stdout=stdout, stderr=stderr, env=env,
                                creationflags=NO_WINDOW)
        try:
            code = proc.wait(timeout=110)
        except subprocess.TimeoutExpired:
            timed_out = True
            proc.terminate()
            code = proc.wait(timeout=15)
    observed = []
    for path in output.glob("*.json"):
        item = json.loads(path.read_text(encoding="utf-8"))
        observed.append({"event": item.get("hook_event_name"), "session_id": item.get("session_id"),
                         "tool_name": item.get("tool_name"), "path": str(path)})
    usage = []
    event_types = []
    for line in (run / "events.jsonl").read_text(encoding="utf-8", errors="replace").splitlines():
        try:
            item = json.loads(line)
        except ValueError:
            continue
        event_types.append(item.get("type"))
        if item.get("usage"):
            usage.append(item["usage"])
    result = {"run": str(run), "exit_code": code, "timed_out": timed_out,
              "seconds": round(time.monotonic() - started, 2), "sentinel_exists": sentinel.exists(),
              "observed": observed, "usage": usage, "event_types": event_types,
              "fee": {"amount": None, "reason": "executor did not report monetary charge; usage retained"},
              "source_hash_after": sha(SCRIPT), "source_hash_matches": sha(SCRIPT) == launch["script_sha256"]}
    (run / "result.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
