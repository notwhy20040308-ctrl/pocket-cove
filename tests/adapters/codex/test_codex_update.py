from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import Mock, patch


class CodexUpdateTest(unittest.TestCase):
    def setUp(self):
        script = Path(__file__).resolve().parents[3] / "gateway/tools/codex-desktop-control/codex_installation.py"
        self.resolve = runpy.run_path(str(script))["resolve_codex"]
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.old, self.new = [
            root / f"OpenAI.Codex_{version}_x64__2p2nqsd0c76g0" / "app/ChatGPT.exe"
            for version in ("1.0.9.0", "1.0.10.0")
        ]
        for desktop in (self.old, self.new):
            self.cli(desktop).parent.mkdir(parents=True)
            self.cli(desktop).touch()
            desktop.touch()
        self.register = Mock()
        self.current = Mock(return_value=self.old)
        patcher = patch.dict(self.resolve.__globals__, find_codex=self.current, register_staged=self.register)
        patcher.start()
        self.addCleanup(patcher.stop)

    @staticmethod
    def cli(desktop):
        return desktop.parent / "resources/codex.exe"

    def test_pending_update_uses_new_desktop_and_cli_on_first_launch(self):
        def complete(folder):
            self.assertEqual(folder, self.new.parent.parent)
            self.current.return_value = self.new
        self.register.side_effect = complete
        self.assertEqual(self.resolve(self.old, self.cli(self.old)), (self.new, self.cli(self.new)))
        self.assertEqual(self.resolve(self.old, self.cli(self.old)), (self.new, self.cli(self.new)))
        self.register.assert_called_once()

    def test_not_yet_registered_never_mixes_desktop_and_cli(self):
        self.assertEqual(self.resolve(self.old, self.cli(self.old)), (self.old, self.cli(self.old)))
        self.register.assert_called_once()

    def test_incomplete_package_cannot_replace_working_desktop(self):
        self.cli(self.new).unlink()
        self.assertEqual(self.resolve(self.old, self.cli(self.old)), (self.old, self.cli(self.old)))
        self.register.assert_not_called()


if __name__ == "__main__":
    unittest.main()
