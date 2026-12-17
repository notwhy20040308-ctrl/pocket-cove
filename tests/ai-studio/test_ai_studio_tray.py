import ctypes
from pathlib import Path
import sys
import unittest
from unittest.mock import Mock, call


TOOL = Path(__file__).resolve().parents[2] / "gateway/tools/ai-studio"
sys.path.insert(0, str(TOOL))

from studio_tray import Keepalive, Tray
from studio_windows import (
    GWL_EXSTYLE, GWL_STYLE, HWND_BOTTOM, HWND_TOP, LWA_ALPHA, STEALTH_STYLE,
    SW_SHOWNOACTIVATE, SWP_NOACTIVATE, WS_CAPTION, WS_EX_APPWINDOW,
    WS_EX_LAYERED, WS_VISIBLE, Win32, Window, WindowAppearance,
)


class ProfileMatching(unittest.TestCase):
    def test_only_the_exact_profile_process_and_unowned_main_windows_match(self):
        win = Mock()
        win.profile_pid.side_effect = lambda profile: {"StudioChrome": 21, "StudioEdge": 31}.get(profile, 0)
        win.executable.side_effect = {21: "chrome.exe", 31: "msedge.exe"}.get
        win.enum_callback.side_effect = lambda callback: callback
        win.pid.side_effect = {1: 10, 2: 21, 3: 21, 4: 21, 5: 31, 6: 21}.get
        win.get_owner.side_effect = lambda hwnd, _: hwnd == 3
        win.style.side_effect = lambda hwnd, _: 0 if hwnd == 6 else WS_CAPTION

        def class_name(hwnd, buffer, _length):
            buffer.value = "Chrome_WidgetWin_0" if hwnd == 4 else "Chrome_WidgetWin_1"

        def enumerate_windows(callback, _):
            for hwnd in range(1, 7):
                callback(hwnd, 0)
            return True

        win.get_class.side_effect = class_name
        win.enum_windows.side_effect = enumerate_windows
        self.assertEqual(Win32.profile_windows(win, "StudioChrome", "chrome.exe"), [Window(2, 21)])
        self.assertEqual(Win32.profile_windows(win, "StudioEdge", "msedge.exe"), [Window(5, 31)])
        self.assertEqual(Win32.profile_windows(win, "StudioChrome", "msedge.exe"), [])
        self.assertEqual(Win32.profile_windows(win, "StudioChromeBackup", "chrome.exe"), [])


class Appearance(unittest.TestCase):
    def test_conceal_then_restore_writes_symmetric_styles_alpha_and_rectangle(self):
        win = Mock(spec=Win32)
        win.set_alpha = Mock(return_value=1)
        win.set_pos = Mock(return_value=1)
        original = WindowAppearance(WS_VISIBLE | WS_CAPTION, WS_EX_APPWINDOW | 0x100, (100, 50, 900, 600))
        win.style.return_value = original.ex_style
        Win32.conceal(win, 10, original)
        win.hide_for_style_change.assert_called_once_with(10)
        stealth = STEALTH_STYLE | 0x100
        win.set_style.assert_called_once_with(10, GWL_EXSTYLE, stealth)
        win.set_alpha.assert_called_once_with(10, 0, 1, LWA_ALPHA)
        self.assertEqual(win.set_pos.call_args.args[1], HWND_BOTTOM)
        self.assertTrue(win.set_pos.call_args.args[-1] & SWP_NOACTIVATE)
        win.style.side_effect = lambda hwnd, index: stealth if index == GWL_EXSTYLE else original.style
        Win32.restore(win, 10, original)
        self.assertEqual(win.set_alpha.call_args, call(10, 0, 255, LWA_ALPHA))
        self.assertEqual(win.set_style.call_args_list[-2:], [
            call(10, GWL_EXSTYLE, original.ex_style), call(10, GWL_STYLE, original.style),
        ])
        self.assertEqual(win.set_pos.call_args.args[:6], (10, HWND_TOP, 100, 50, 800, 550))

    def test_original_layered_opacity_is_preserved(self):
        win = Mock(spec=Win32)
        win.set_alpha = Mock(return_value=1)
        win.set_pos = Mock(return_value=1)
        win.style.return_value = STEALTH_STYLE
        original = WindowAppearance(WS_CAPTION | WS_VISIBLE, WS_EX_LAYERED, (0, 0, 800, 600), (7, 192, 3))
        Win32.restore(win, 10, original)
        self.assertEqual(win.set_alpha.call_args, call(10, 7, 192, 3))

    def test_iconic_restore_requests_no_activation(self):
        win = Mock()
        win.is_iconic.side_effect = [True, False]
        win.show_window = Mock()
        self.assertTrue(Win32.normalize(win, 10))
        win.show_window.assert_called_once_with(10, SW_SHOWNOACTIVATE)

    def test_iconic_retry_leaves_window_untouched_until_normalized(self):
        win = Mock(spec=Win32)
        win.normalize.return_value = False
        self.assertIsNone(Win32.snapshot(win, 10))
        Win32.conceal(win, 10, Mock())
        win.style.assert_not_called()
        win.set_style.assert_not_called()


class KeepaliveState(unittest.TestCase):
    def setUp(self):
        self.win = Mock()
        self.first = Window(10, 42)
        self.second = Window(11, 42)
        self.minimized = set()
        self.win.is_iconic.side_effect = lambda hwnd: hwnd in self.minimized
        self.win.is_stealth.side_effect = lambda hwnd: hwnd not in self.minimized
        self.win.is_visible.return_value = True
        self.win.alive.return_value = True
        self.state = Keepalive(self.win, lambda: [self.first, self.second])

    def test_minimize_and_repeated_show_desktop_restore_without_foreground(self):
        self.state.tick()
        self.win.conceal.assert_not_called()
        self.minimized.add(10)
        self.state.tick()
        self.win.conceal.assert_called_once_with(10, self.win.snapshot.return_value)
        self.minimized.clear()
        self.state.tick()
        self.assertEqual(self.win.conceal.call_count, 1)
        self.minimized.add(10)
        self.state.tick()
        self.assertEqual(self.win.conceal.call_count, 2)
        self.win.snapshot.assert_called_once_with(10)
        self.win.foreground.assert_not_called()

    def test_manual_hide_and_show_available_with_auto_disabled(self):
        self.state.auto = False
        self.minimized.add(10)
        self.state.tick()
        self.win.conceal.assert_not_called()
        self.state.stash()
        self.assertEqual(list(self.state.hidden), [self.first, self.second])
        self.state.toggle()
        self.assertFalse(self.state.hidden)
        self.win.foreground.assert_called_once_with(10)

    def test_shell_minimize_still_in_progress_is_retried_on_next_tick(self):
        self.minimized.add(10)
        original = WindowAppearance(WS_VISIBLE | WS_CAPTION, 0, (0, 0, 640, 480))
        self.win.snapshot.side_effect = [None, original]
        self.assertTrue(self.state.tick())
        self.win.conceal.assert_not_called()
        self.assertTrue(self.state.tick())
        self.win.conceal.assert_called_once_with(10, original)

    def test_start_hidden_and_normal_exit_restore_each_live_window(self):
        tray = self.mock_tray(start_hidden=True)
        tray.get_message.side_effect = [1, 0]
        tray.run()
        self.assertEqual(self.win.restore.call_args_list, [
            call(10, self.win.snapshot.return_value), call(11, self.win.snapshot.return_value),
        ])
        self.assertEqual(tray.icon.call_args_list, [call(0), call(2)])
        self.assertFalse(self.state.hidden)

    def test_partial_conceal_is_restored_when_tray_raises(self):
        tray = self.mock_tray(start_hidden=True)
        self.win.conceal.side_effect = RuntimeError("alpha failed")
        with self.assertRaisesRegex(RuntimeError, "alpha failed"):
            tray.run()
        self.win.restore.assert_called_once_with(10, self.win.snapshot.return_value)
        self.assertFalse(self.state.hidden)
        self.assertEqual(tray.icon.call_args_list, [call(0), call(2)])

    def test_cleanup_keeps_failed_restores_for_retry_and_restores_remaining_windows(self):
        self.state.stash()
        self.win.restore.side_effect = [RuntimeError("restore failed"), None, None]
        with self.assertRaisesRegex(RuntimeError, "restore failed"):
            self.state.restore_all()
        self.assertEqual(list(self.state.hidden), [self.first])
        self.state.restore_all()
        self.assertFalse(self.state.hidden)

    def mock_tray(self, start_hidden):
        self.state.hide_all = start_hidden
        tray = Tray.__new__(Tray)
        tray.keepalive = self.state
        tray.name = "Fixture"
        tray.hwnd = None
        tray.error = None
        tray.window_class = type("WindowClass", (ctypes.Structure,), {"_fields_": [("hInstance", ctypes.c_void_p)]})()
        for name in ("register_class", "create_window", "icon", "set_timer", "kill_timer", "destroy_window",
                     "unregister_class", "get_message", "dispatch_message"):
            setattr(tray, name, Mock())
        return tray
