"""Create a per-profile Codex desktop entry, or invoke it on explicit request."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

from windows_bridge import find_codex, load, prepare_bridge, setup_lock
from windows_shortcut import ShortcutConflict, desktop_directory, ensure_shortcut


def desktop_entry(action, path, node, *, shortcuts=None, detector=find_codex, native_tools=None,
                  launch=subprocess.Popen):
    if action not in ("ensure", "open"):
        raise ValueError("Unknown desktop action")
    path = path.resolve()
    if not path.is_file():
        return "CONFIG_REQUIRED"
    with setup_lock(path.parent):
        config = load(path)
        if not isinstance(config, dict):
            return "CONFIG_REQUIRED"
        desktop = detector()
        if not desktop:
            return "CODEX_REQUIRED"
        pythonw = Path(sys.executable).with_name("pythonw.exe")
        if not pythonw.is_file():
            return "PYTHON_REQUIRED"
        # A new profile's local transport is discovered from this fixed path by
        # the gateway. Preserve explicit registrations and concurrent config edits.
        install, registration = prepare_bridge(path, config, node, desktop, native_tools=native_tools,
                                               create_shortcut=False)
        root = Path(registration["controlFile"]).parent
        script = root / "open-native-desktop.pyw"
        saved = load(root / "desktop.json")
        if not script.is_file() or Path(saved["gatewayConfig"]).resolve() != path:
            return "CONFIG_REQUIRED"
        if install == "managed":
            # Keep the original interpreter and launcher of a private install.
            pythonw = Path(saved["pythonExe"]).with_name("pythonw.exe")
            if not pythonw.is_file():
                return "PYTHON_REQUIRED"
        if action == "ensure":
            folder = shortcuts if shortcuts is not None else desktop_directory()
            name = "Codex（AgentPocket）.lnk" if config.get("codexNativeDesktop") else "Codex（Pocket Cove）.lnk"
            ensure_shortcut(folder / name, pythonw, subprocess.list2cmdline(["-B", str(script)]), root)
            return "SHORTCUT_READY"
        base_flags = subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP
        breakaway_flag = getattr(subprocess, "CREATE_BREAKAWAY_FROM_JOB", 0x01000000)
        try:
            launch([str(pythonw), "-B", str(script)], cwd=root, stdin=subprocess.DEVNULL,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                   creationflags=base_flags | breakaway_flag)
        except PermissionError:
            launch([str(pythonw), "-B", str(script)], cwd=root, stdin=subprocess.DEVNULL,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                   creationflags=base_flags)
        return "OPEN_REQUESTED"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("ensure", "open"))
    parser.add_argument("--config", type=Path, required=True)
    parser.add_argument("--node", type=Path, required=True)
    args = parser.parse_args()
    try:
        code = desktop_entry(args.action, args.config, args.node) if os.name == "nt" else "WINDOWS_REQUIRED"
    except ShortcutConflict:
        code = "SHORTCUT_CONFLICT"
    except (OSError, ValueError, RuntimeError, TypeError, KeyError, subprocess.SubprocessError):
        code = "DESKTOP_SETUP_FAILED"
    print(json.dumps({"ok": code in ("SHORTCUT_READY", "OPEN_REQUESTED"), "code": code}))


if __name__ == "__main__":
    main()
