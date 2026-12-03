import os
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import Mock, patch
from urllib.error import URLError


@unittest.skipUnless(os.name == "nt", "Windows desktop launcher")
class LauncherTest(unittest.TestCase):
    def setUp(self):
        file = Path(__file__).resolve().parents[1] / "gateway/tools/codex-desktop-control/open-native-desktop.pyw"
        self.api = runpy.run_path(str(file))["open_pocket"]
        self.scope = self.api.__globals__
        self.addCleanup(patch.stopall)
        patch.dict(self.scope, local_host=lambda _: {"localHost": "connected"}).start()
        self.healthy = {"ok": True, "app": "agent-pocket-gateway", "version": "fixture", "codexNativeControl": True}
        self.services = {"gateway_request": Mock(return_value=self.healthy), "desktop_pids": Mock(return_value={99}),
                         "start_desktop": Mock(), "GATEWAY": Path("gateway.json"), "CFG": {"pythonExe": "python", "service": "service.py"},
                         "rjson": Mock(return_value={"port": 8899}), "restore_taskbar": Mock(return_value=True)}

    def test_logon_recovers_gateway_without_opening_desktop(self):
        self.services["gateway_request"].side_effect = [URLError("offline"), self.healthy]
        with patch("subprocess.run") as run, patch.dict(self.scope, report=Mock()):
            self.api(self.services, True)
            self.assertEqual(run.call_args.args[0][-1], "start-managed")
            self.scope["report"].assert_called_once_with("gateway_ready", gateway_only=True, version="fixture")
        self.services["desktop_pids"].assert_not_called()

    def test_ready_desktop_is_reused_and_confirmed(self):
        with patch.dict(self.scope, activate=Mock(return_value=99), is_codex=lambda pid: True, report=Mock()), patch("subprocess.run") as run:
            self.api(self.services, False)
            self.scope["report"].assert_called_once_with("ready", version="fixture", nativeControl=True, localHost="connected")
            self.services["start_desktop"].assert_not_called()
            run.assert_not_called()

    def test_unrelated_chatgpt_process_does_not_block_cold_launch(self):
        with patch.dict(self.scope, activate=Mock(), is_codex=lambda pid: False, report=Mock()):
            self.api(self.services, False)
            self.services["start_desktop"].assert_called_once()
            self.services["restore_taskbar"].assert_called_once_with(self.services["start_desktop"].return_value)
            self.scope["activate"].assert_not_called()

    def test_existing_unbridged_app_reports_offline(self):
        self.services["gateway_request"].return_value = {**self.healthy, "codexNativeControl": False}
        with patch.dict(self.scope, activate=lambda _: 99, is_codex=lambda _: True, report=Mock(), USER=Mock()), patch("time.monotonic", side_effect=[1, 10]):
            self.api(self.services, False)
            self.scope["report"].assert_called_once_with("desktop_bridge_offline", version="fixture", nativeControl=False)
            self.services["start_desktop"].assert_not_called()

    def test_selected_reconnect_waits_for_exit_and_opens_once(self):
        user = Mock()
        user.MessageBoxW.return_value = 6
        self.services["desktop_pids"].side_effect = [{99}, set()]
        wait = Mock(return_value=True)
        with patch.dict(self.scope, activate=lambda _: 99, is_codex=lambda _: True, report=Mock(),
                        USER=user, wait_for_desktop_exit=wait, await_bridge=Mock(side_effect=[False, True])):
            self.api(self.services, False)
            wait.assert_called_once_with({99})
            self.services["start_desktop"].assert_called_once()

    def test_wait_expiry_leaves_the_existing_process_alone(self):
        user = Mock()
        user.MessageBoxW.return_value = 6
        with patch.dict(self.scope, activate=lambda _: 99, is_codex=lambda _: True, report=Mock(),
                        USER=user, wait_for_desktop_exit=lambda _: False, await_bridge=lambda *_: False):
            self.api(self.services, False)
            self.services["start_desktop"].assert_not_called()
            self.scope["report"].assert_called_with("wait_expired")

    def test_first_click_during_desktop_start_does_not_spawn_again(self):
        self.services["gateway_request"].return_value = {**self.healthy, "codexNativeControl": False}
        with patch.dict(self.scope, activate=lambda _: 0, is_codex=lambda _: True, await_bridge=lambda *_: True):
            self.api(self.services, False)
            self.services["start_desktop"].assert_not_called()

    def test_bridge_without_desktop_confirmation_has_a_distinct_receipt(self):
        with patch.dict(self.scope, activate=lambda _: 99, is_codex=lambda _: True, report=Mock(),
                        local_host=lambda _: {"localHost": "unconfirmed"}):
            self.api(self.services, False)
            self.scope["report"].assert_called_once_with("bridge_ready_host_unconfirmed", version="fixture",
                                                         nativeControl=True, localHost="unconfirmed")

    def test_notice_requires_exact_local_error_and_host_stack(self):
        helper = runpy.run_path(str(self.scope["ROOT"] / "desktop_startup.py"))
        match = helper["is_local_error"]
        text = "A JavaScript error occurred in the main process\nUncaught Exception:\nError: Connection for host ID local not found\n at a.getConnection (app)\n at b.createAppHost (app)"
        self.assertTrue(match(text))
        self.assertFalse(match(text.replace("ID local", "ID remote")))
        self.assertFalse(match(text.replace("createAppHost", "otherFunction")))
        self.assertFalse(match("Approve command?"))

    def test_latest_state_of_local_renderer_wins(self):
        helper = runpy.run_path(str(self.scope["ROOT"] / "desktop_startup.py"))
        prefix = "2026-12-01T14:45:53Z info [electron-message-handler] remote_connections."
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "fixture.log"
            body = prefix + "manager_state_set hostId=local nextError=null nextState=connected\n"
            path.write_text(body, encoding="utf-8")
            self.assertTrue(helper["read_host_state"](path))
            path.write_text(body + prefix + "connection_state_changed error=null hostId=local progress=null state=disconnected", encoding="utf-8")
            self.assertFalse(helper["read_host_state"](path))


if __name__ == "__main__":
    unittest.main()
