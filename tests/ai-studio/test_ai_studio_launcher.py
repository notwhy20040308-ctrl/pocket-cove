"""Verify launch plans without starting a browser or contacting AI Studio."""
from contextlib import redirect_stderr, redirect_stdout
import ctypes
from ctypes import wintypes
import importlib.util
import io
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import call, patch


SCRIPT = Path(__file__).resolve().parents[2] / "gateway/tools/ai-studio/launch-ai-studio-chrome.py"
sys.path.insert(0, str(SCRIPT.parent))
spec = importlib.util.spec_from_file_location("studio_launcher", SCRIPT)
launcher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(launcher)


@unittest.skipUnless(sys.platform == "win32", "Windows launcher")
class StudioLauncher(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.config = self.root / "gateway settings.json"
        self.config.write_text("{}", encoding="utf-8")
        self.profile = self.root / "local/AgentPocket/StudioEdge"
        self.edge = self.root / "apps/Microsoft/Edge/Application/msedge.exe"
        self.edge.parent.mkdir(parents=True)
        self.edge.touch()
        self.enterContext(patch.dict(os.environ, {
            "LOCALAPPDATA": str(self.root / "local"), "PROGRAMFILES": str(self.root / "apps"),
            "PROGRAMFILES(X86)": str(self.root / "apps86"), "AGENT_POCKET_CONFIG": str(self.config),
        }))
        self.enterContext(patch.object(launcher.shutil, "which", return_value=None))
        self.build = self.enterContext(patch.object(subprocess, "run"))
        self.start = self.enterContext(patch.object(subprocess, "Popen"))
        self.tray = self.enterContext(patch.object(launcher, "start_tray"))
        self.out = self.enterContext(redirect_stdout(io.StringIO()))
        self.err = self.enterContext(redirect_stderr(io.StringIO()))

    def test_default_edge_prepares_extension_then_launches_dedicated_profile(self):
        def require_build(_command):
            self.build.assert_called_once()
        self.start.side_effect = require_build
        launcher.main(["--from-gateway-config", str(self.config)])
        extension = self.config.parent / "extensions/ai-studio-bridge"
        self.build.assert_called_once_with([sys.executable, "-B", "-X", "utf8", str(launcher.BUILD),
                                           "--from-gateway-config", str(self.config), str(extension)], check=True)
        self.start.assert_called_once_with([str(self.edge), f"--user-data-dir={self.profile}",
                                           *launcher.BACKGROUND_FLAGS, f"--load-extension={extension}",
                                           "edge://extensions", launcher.STUDIO])
        self.tray.assert_called_once_with(self.profile, self.edge, False)
        self.assertIn(str(extension), self.out.getvalue())

    def test_chrome_override_uses_manual_install_and_retains_existing_login(self):
        chrome = self.root / "chrome.exe"
        chrome.touch()
        profile = self.root / "previously used"
        profile.mkdir()
        (profile / "Local State").write_text("{}", encoding="utf-8")
        launcher.main(["--chrome", str(chrome), "--profile-dir", str(profile), "--no-tray"])
        self.start.assert_called_once_with([str(chrome), f"--user-data-dir={profile}",
                                           *launcher.BACKGROUND_FLAGS, launcher.STUDIO])
        self.assertIn("chrome://extensions", self.out.getvalue())
        self.tray.assert_not_called()

    def test_start_hidden_and_no_tray_are_mutually_exclusive(self):
        launcher.main(["--start-hidden"])
        self.tray.assert_called_once_with(self.profile, self.edge, True)
        with self.assertRaises(SystemExit) as failure:
            launcher.main(["--no-tray", "--start-hidden"])
        self.assertEqual(failure.exception.code, 2)

    def test_reattaches_matching_active_profile_without_rebuilding_or_opening_a_tab(self):
        with patch.object(launcher, "profile_in_use", return_value=True), patch.object(launcher, "Win32") as win:
            win.return_value.profile_pid.return_value = 57
            win.return_value.executable.return_value = str(self.edge).upper()
            launcher.main([])
            launcher.main(["--start-hidden"])
            win.return_value.executable.return_value = str(self.root / "other/msedge.exe")
            with self.assertRaises(SystemExit):
                launcher.main([])
        self.assertEqual(self.tray.call_args_list, [call(self.profile, self.edge, False),
                                                    call(self.profile, self.edge, True)])
        self.build.assert_not_called()
        self.start.assert_not_called()

    def test_protects_daily_browser_data_and_handles_check_or_build_errors(self):
        for subdir in ("Google/Chrome/User Data/Default", "Microsoft/Edge/User Data", "Microsoft/Edge Beta"):
            with self.subTest(subdir=subdir), self.assertRaises(SystemExit):
                launcher.main(["--profile-dir", str(self.root / "local" / subdir)])
        with patch.object(launcher, "profile_in_use", side_effect=OSError("denied")), self.assertRaises(SystemExit):
            launcher.main([])
        self.assertIn("无法检查", self.err.getvalue())
        self.build.assert_not_called()
        self.build.side_effect = subprocess.CalledProcessError(3, "build.py")
        with self.assertRaises(SystemExit) as failure:
            launcher.main([])
        self.assertEqual(failure.exception.code, 3)
        self.start.assert_not_called()

    def test_active_windows_lock_blocks_launch_and_stale_lock_allows_it(self):
        self.profile.mkdir(parents=True)
        lock = self.profile / "lockfile"
        lock.touch()
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.CreateFileW.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, ctypes.c_void_p,
                                       wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE]
        kernel.CreateFileW.restype = wintypes.HANDLE
        handle = kernel.CreateFileW(str(lock), 0x80000000, 0, None, 3, 0, None)
        self.assertNotEqual(handle, ctypes.c_void_p(-1).value)
        try:
            with self.assertRaises(SystemExit):
                launcher.main([])
            self.assertIn("正在使用", self.err.getvalue())
            self.build.assert_not_called()
            self.start.assert_not_called()
        finally:
            kernel.CloseHandle.argtypes = [wintypes.HANDLE]
            kernel.CloseHandle(handle)
        launcher.main([])
        self.start.assert_called_once()


if __name__ == "__main__":
    unittest.main()
