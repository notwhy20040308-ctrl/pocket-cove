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
        def require_build(_command, **_kwargs):
            self.build.assert_called_once()
        self.start.side_effect = require_build
        launcher.main(["--from-gateway-config", str(self.config)])
        extension = self.config.parent / "extensions/ai-studio-bridge"
        self.build.assert_called_once_with([sys.executable, "-B", "-X", "utf8", str(launcher.BUILD),
                                           "--from-gateway-config", str(self.config), str(extension)], check=True)
        expected_flags = subprocess.CREATE_NEW_PROCESS_GROUP | launcher.CREATE_BREAKAWAY_FROM_JOB
        self.start.assert_called_once_with(
            [str(self.edge), f"--user-data-dir={self.profile}",
             *launcher.BACKGROUND_FLAGS, f"--load-extension={extension}",
             "edge://extensions", launcher.STUDIO],
            creationflags=expected_flags,
        )
        self.tray.assert_called_once_with(self.profile, self.edge, False)
        self.assertIn(str(extension), self.out.getvalue())

    def test_chrome_override_uses_manual_install_and_retains_existing_login(self):
        chrome = self.root / "chrome.exe"
        chrome.touch()
        profile = self.root / "previously used"
        profile.mkdir()
        (profile / "Local State").write_text("{}", encoding="utf-8")
        launcher.main(["--chrome", str(chrome), "--profile-dir", str(profile), "--no-tray"])
        expected_flags = subprocess.CREATE_NEW_PROCESS_GROUP | launcher.CREATE_BREAKAWAY_FROM_JOB
        self.start.assert_called_once_with(
            [str(chrome), f"--user-data-dir={profile}",
             *launcher.BACKGROUND_FLAGS, launcher.STUDIO],
            creationflags=expected_flags,
        )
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

    def test_spawn_detached_falls_back_when_parent_job_denies_breakaway(self):
        self.start.side_effect = [PermissionError("access denied"), "ok"]
        result = launcher.spawn_detached(["demo.exe"], extra_flags=subprocess.CREATE_NO_WINDOW)
        self.assertEqual(result, "ok")
        base = subprocess.CREATE_NO_WINDOW | subprocess.CREATE_NEW_PROCESS_GROUP
        self.assertEqual(
            self.start.call_args_list,
            [
                call(["demo.exe"], creationflags=base | launcher.CREATE_BREAKAWAY_FROM_JOB),
                call(["demo.exe"], creationflags=base),
            ],
        )


@unittest.skipUnless(sys.platform == "win32", "Windows Job Object integration")
class StudioLauncherJobBreakaway(unittest.TestCase):
    def test_spawn_detached_actually_breaks_out_of_win32_memory_job(self):
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)

        class IO_COUNTERS(ctypes.Structure):
            _fields_ = [(n, ctypes.c_uint64) for n in (
                "ReadOperationCount", "WriteOperationCount", "OtherOperationCount",
                "ReadTransferCount", "WriteTransferCount", "OtherTransferCount",
            )]

        class JOBOBJECT_BASIC_LIMIT_INFORMATION(ctypes.Structure):
            _fields_ = [
                ("PerProcessUserTimeLimit", ctypes.c_int64),
                ("PerJobUserTimeLimit", ctypes.c_int64),
                ("LimitFlags", wintypes.DWORD),
                ("MinimumWorkingSetSize", ctypes.c_size_t),
                ("MaximumWorkingSetSize", ctypes.c_size_t),
                ("ActiveProcessLimit", wintypes.DWORD),
                ("Affinity", ctypes.c_size_t),
                ("PriorityClass", wintypes.DWORD),
                ("SchedulingClass", wintypes.DWORD),
            ]

        class JOBOBJECT_EXTENDED_LIMIT_INFORMATION(ctypes.Structure):
            _fields_ = [
                ("BasicLimitInformation", JOBOBJECT_BASIC_LIMIT_INFORMATION),
                ("IoInfo", IO_COUNTERS),
                ("ProcessMemoryLimit", ctypes.c_size_t),
                ("JobMemoryLimit", ctypes.c_size_t),
                ("PeakProcessMemoryUsed", ctypes.c_size_t),
                ("PeakJobMemoryUsed", ctypes.c_size_t),
            ]

        kernel.CreateJobObjectW.argtypes = [ctypes.c_void_p, wintypes.LPCWSTR]
        kernel.CreateJobObjectW.restype = wintypes.HANDLE
        kernel.SetInformationJobObject.argtypes = [wintypes.HANDLE, ctypes.c_int, ctypes.c_void_p, wintypes.DWORD]
        kernel.SetInformationJobObject.restype = wintypes.BOOL
        kernel.AssignProcessToJobObject.argtypes = [wintypes.HANDLE, wintypes.HANDLE]
        kernel.AssignProcessToJobObject.restype = wintypes.BOOL
        kernel.IsProcessInJob.argtypes = [wintypes.HANDLE, wintypes.HANDLE, ctypes.POINTER(wintypes.BOOL)]
        kernel.IsProcessInJob.restype = wintypes.BOOL
        kernel.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
        kernel.OpenProcess.restype = wintypes.HANDLE
        kernel.TerminateProcess.argtypes = [wintypes.HANDLE, wintypes.UINT]
        kernel.TerminateProcess.restype = wintypes.BOOL
        kernel.CloseHandle.argtypes = [wintypes.HANDLE]

        job = kernel.CreateJobObjectW(None, None)
        self.assertTrue(job)
        h_parent = None
        h_child = None
        parent = None
        try:
            ext = JOBOBJECT_EXTENDED_LIMIT_INFORMATION()
            ext.BasicLimitInformation.LimitFlags = 0x00000200 | 0x00000800  # JOB_MEMORY | BREAKAWAY_OK
            ext.JobMemoryLimit = 2048 * 1024 * 1024
            self.assertTrue(kernel.SetInformationJobObject(job, 9, ctypes.byref(ext), ctypes.sizeof(ext)))

            helper = (
                f"import importlib.util, sys; "
                f"sys.path.insert(0, {str(SCRIPT.parent)!r}); "
                f"spec = importlib.util.spec_from_file_location('s', {str(SCRIPT)!r}); "
                f"m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m); "
                f"sys.stdin.readline(); "
                f"p = m.spawn_detached([sys.executable, '-c', 'import time; time.sleep(10)']); "
                f"print(p.pid, flush=True)"
            )
            parent = subprocess.Popen(
                [sys.executable, "-B", "-c", helper],
                stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
            )
            h_parent = kernel.OpenProcess(0x0100 | 0x0001 | 0x1000, False, parent.pid)
            self.assertTrue(kernel.AssignProcessToJobObject(job, h_parent))

            parent.stdin.write("go\n")
            parent.stdin.flush()
            child_pid = int(parent.stdout.readline().strip())
            h_child = kernel.OpenProcess(0x1000 | 0x0001, False, child_pid)
            self.assertTrue(h_child)
            in_job = wintypes.BOOL(True)
            self.assertTrue(kernel.IsProcessInJob(h_child, job, ctypes.byref(in_job)))
            self.assertFalse(bool(in_job.value))
        finally:
            if h_child:
                kernel.TerminateProcess(h_child, 0)
                kernel.CloseHandle(h_child)
            if parent:
                if parent.stdin:
                    parent.stdin.close()
                if parent.stdout:
                    parent.stdout.close()
                parent.wait(timeout=5)
            if h_parent:
                kernel.CloseHandle(h_parent)
            kernel.CloseHandle(job)


if __name__ == "__main__":
    unittest.main()
