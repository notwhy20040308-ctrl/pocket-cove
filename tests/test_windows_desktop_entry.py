import ctypes
import json
import os
from pathlib import Path
import runpy
import shutil
import socket
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch
from urllib.request import build_opener, ProxyHandler


@unittest.skipUnless(os.name == "nt", "Windows Shell Link integration")
class WindowsDesktopEntryTest(unittest.TestCase):
    def setUp(self):
        sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "gateway/tools/setup"))
        self.addCleanup(sys.path.pop, 0)
        import windows_desktop_entry as entry
        self.entry = entry
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.profile = self.root / "gateway.json"
        self.profile.write_text('{"port":8900,"custom":42}', encoding="utf-8")
        self.desktop = self.root / "Desktop"
        self.desktop.mkdir()
        self.node = Path(shutil.which("node"))

    def test_shortcut_pairs_registered_msix_and_cli_after_update(self):
        from windows_bridge import LAUNCH_FILES, SOURCE

        old = self.root / "OpenAI.Codex_1.0.0.0_x64__2p2nqsd0c76g0"
        current = self.root / "OpenAI.Codex_2.0.0.0_x64__2p2nqsd0c76g0"
        for package in (old, current):
            resources = package / "app/resources"
            resources.mkdir(parents=True)
            (resources.parent / "ChatGPT.exe").touch()
            (resources / "codex.exe").touch()
        cache = self.root / "OpenAI/Codex/bin/current/codex.exe"
        cache.parent.mkdir(parents=True)
        cache.touch()
        bridge = self.root / "codex-desktop"
        bridge.mkdir()
        for name in LAUNCH_FILES:
            shutil.copyfile(SOURCE / name, bridge / name)
        config = {"gatewayConfig": str(self.profile), "desktopExe": str(old / "app/ChatGPT.exe"),
                  "codexExe": str(old / "app/resources/codex.exe"), "codexHome": "profile",
                  "nodeExe": str(self.node), "broker": "broker"}
        desktop_json = bridge / "desktop.json"
        desktop_json.write_text(json.dumps(config), encoding="utf-8")

        def packages(_family, count, names, length, _buffer):
            count._obj.value = 2
            length._obj.value = len(current.name) + len(old.name) + 2
            if names is None:
                return 122
            names[0] = current.name
            names[1] = old.name
            return 0

        def package_path(name, length, path):
            self.assertEqual(name, current.name)
            length._obj.value = len(str(current)) + 1
            if path is None:
                return 122
            path.value = str(current)
            return 0

        kernel = Mock(GetPackagesByPackageFamily=packages, GetPackagePathByFullName=package_path)
        with patch.object(ctypes.windll, "kernel32", kernel), patch.dict(os.environ, LOCALAPPDATA=str(self.root)):
            def verify_launch(desktop, cli):
                before = desktop_json.read_bytes()
                launcher = runpy.run_path(str(bridge / "start-native-desktop.pyw"))
                with patch("subprocess.Popen") as spawn:
                    launcher["start_desktop"]()
                self.assertEqual(spawn.call_args.args[0], [str(desktop)])
                self.assertEqual(spawn.call_args.kwargs["env"]["POCKET_PROBE_CODEX"], str(cli))
                self.assertEqual(desktop_json.read_bytes(), before)

            verify_launch(current / "app/ChatGPT.exe", current / "app/resources/codex.exe")
            (current / "app/resources/codex.exe").unlink()
            verify_launch(current / "app/ChatGPT.exe", cache)

            custom_desktop = self.root / "ChatGPT.exe"
            custom_cli = self.root / "codex.exe"
            custom_desktop.touch()
            custom_cli.touch()
            (current / "app/resources/codex.exe").touch()
            desktop_json.write_text(json.dumps({**config, "codexExe": str(custom_cli)}), encoding="utf-8")
            verify_launch(current / "app/ChatGPT.exe", custom_cli)
            desktop_json.write_text(json.dumps({**config, "codexExe": str(cache)}), encoding="utf-8")
            verify_launch(current / "app/ChatGPT.exe", current / "app/resources/codex.exe")
            desktop_json.write_text(json.dumps({**config, "desktopExe": str(custom_desktop),
                                                "codexExe": str(custom_cli)}), encoding="utf-8")
            verify_launch(custom_desktop, custom_cli)

            # When a verified MSIX AppExecutionAlias exists, launch via executable=alias for
            # Package Identity while keeping argv[0] at native app/ChatGPT.exe so Owl Shell
            # shares the native `Codex/web/Codex` single-instance lock with Windows Toast clicks,
            # and strip leaked parent-turn CODEX_* env vars.
            alias = self.root / "Microsoft/WindowsApps/chatgpt-desktop.exe"
            alias.parent.mkdir(parents=True)
            alias.touch()
            desktop_json.write_text(json.dumps(config), encoding="utf-8")
            launcher = runpy.run_path(str(bridge / "start-native-desktop.pyw"))
            install_ns = runpy.run_path(str(bridge / "codex_installation.py"))
            with patch.dict(install_ns["find_codex_alias"].__globals__,
                            is_codex_app_execution_alias=lambda p: Path(p) == alias):
                self.assertEqual(install_ns["find_codex_alias"](current / "app/ChatGPT.exe"), alias)
                self.assertIsNone(install_ns["find_codex_alias"](custom_desktop))
            real_run_path = runpy.run_path
            def patched_run_path(path, *args, **kwargs):
                ns = real_run_path(path, *args, **kwargs)
                if Path(path).name == "codex_installation.py":
                    ns["find_codex_alias"].__globals__["is_codex_app_execution_alias"] = lambda p: Path(p) == alias
                return ns
            polluted = {
                "CODEX_CI": "1",
                "CODEX_THREAD_ID": "01a25a60-559a-7e10-b138-7ccab06bf03f",
                "CODEX_VERSION": "0.177.4",
                "CODEX_ELECTRON_USER_DATA_PATH": str(self.root / "bad-userdata"),
                "BROWSER_USE_ACCESS_PIPE_PATH": r"\\.\pipe\stale-pipe",
            }
            with patch.dict(os.environ, polluted), patch("runpy.run_path", side_effect=patched_run_path), patch("subprocess.Popen") as spawn:
                launcher["start_desktop"]()
            self.assertEqual(spawn.call_args.args[0], [str(current / "app/ChatGPT.exe")])
            self.assertEqual(spawn.call_args.kwargs["executable"], str(alias))
            self.assertEqual(spawn.call_args.kwargs["cwd"], current / "app")
            spawn_env = spawn.call_args.kwargs["env"]
            self.assertEqual(spawn_env["POCKET_PROBE_CODEX"], str(current / "app/resources/codex.exe"))
            for leaked in polluted:
                self.assertNotIn(leaked, spawn_env)
            breakaway_flag = getattr(subprocess, "CREATE_BREAKAWAY_FROM_JOB", 0x01000000)
            self.assertTrue(spawn.call_args.kwargs["creationflags"] & breakaway_flag)

    def test_create_restore_reuse_and_open_preserve_profile(self):
        # Use the system compiler and Shell Link COM against a temporary
        # profile. Only the desktop application launch itself is intercepted.
        framework = Path(os.environ["SystemRoot"]) / "Microsoft.NET/Framework/v4.0.30319/csc.exe"
        if not framework.is_file():
            self.skipTest("Windows .NET Framework compiler is unavailable")
        launch = Mock()
        def action(name):
            return self.entry.desktop_entry(name, self.profile, self.node, shortcuts=self.desktop,
                                            detector=lambda: Path(sys.executable),
                                            native_tools=(Path(sys.executable),framework), launch=launch)
        original = self.profile.read_bytes()
        self.assertEqual(action("ensure"), "SHORTCUT_READY")
        link = self.desktop / "Codex（Pocket Cove）.lnk"
        before = link.read_bytes()
        root = self.root / "codex-desktop"
        auth = (root / "bridge.auth").read_bytes()
        self.assertTrue((root / "codex-native-dispatch.exe").is_file())
        self.assertEqual(action("ensure"), "SHORTCUT_READY")
        self.assertEqual(link.read_bytes(), before)
        link.unlink()
        self.assertEqual(action("ensure"), "SHORTCUT_READY")
        self.assertTrue(link.is_file())
        launch.assert_not_called()
        self.assertEqual(action("open"), "OPEN_REQUESTED")
        launch.assert_called_once()
        self.assertEqual(launch.call_args.args[0][-1],str(root / "open-native-desktop.pyw"))
        breakaway_flag = getattr(subprocess, "CREATE_BREAKAWAY_FROM_JOB", 0x01000000)
        self.assertTrue(launch.call_args.kwargs["creationflags"] & breakaway_flag)
        self.assertEqual((root / "bridge.auth").read_bytes(), auth)
        self.assertEqual(self.profile.read_bytes(), original)
        link.unlink()
        self.entry.ensure_shortcut(link, Path(sys.executable), "--version", self.root)
        foreign = link.read_bytes()
        with self.assertRaises(self.entry.ShortcutConflict):
            action("ensure")
        self.assertEqual(link.read_bytes(),foreign)

    def test_user_managed_install_restores_original_launcher(self):
        root = self.root / "custom-bridge"
        root.mkdir()
        script = root / "open-native-desktop.pyw"
        script.touch()
        (root / "desktop.json").write_text(json.dumps({"gatewayConfig":str(self.profile),
                                                       "pythonExe":sys.executable}))
        self.profile.write_text(json.dumps({"codexNativeDesktop":{"controlFile":str(root/"bridge-ready.json"),
                                                                 "tokenFile":str(root/"bridge.auth")}}))
        before = self.profile.read_bytes()
        # Older shortcuts quote even a no-space script path.
        self.entry.ensure_shortcut(self.desktop/"Codex（AgentPocket）.lnk",Path(sys.executable).with_name("pythonw.exe"),
                                   '-B "' + str(script) + '"',root)
        result = self.entry.desktop_entry("ensure", self.profile, self.node, shortcuts=self.desktop,
                                          detector=lambda: Path(sys.executable))
        self.assertEqual(result,"SHORTCUT_READY")
        self.assertTrue((self.desktop/"Codex（AgentPocket）.lnk").is_file())
        self.assertFalse((self.root/"codex-desktop").exists())
        self.assertEqual(self.profile.read_bytes(),before)

    def test_app_server_respawn_reads_active_gateway_with_stale_desktop_environment(self):
        framework = Path(os.environ["SystemRoot"]) / "Microsoft.NET/Framework/v4.0.30319/csc.exe"
        if not framework.is_file():
            self.skipTest("Windows .NET Framework compiler is unavailable")
        self.entry.desktop_entry("ensure", self.profile, self.node, shortcuts=self.desktop,
                                 detector=lambda: Path(sys.executable),
                                 native_tools=(Path(sys.executable), framework))
        root = self.root / "codex-desktop"
        launcher = root / "codex-native-dispatch.exe"
        def broker(release):
            entry = self.root / release / "gateway/main.mjs"
            directory = entry.parent / "tools/codex-desktop-control"
            directory.mkdir(parents=True)
            entry.touch()
            module = directory / "stdio-bridge.mjs"
            module.write_text(f'console.log(JSON.stringify([{json.dumps(release)}, ...process.argv.slice(2)]));',
                              encoding="utf-8")
            return entry, module

        old_entry, old_broker = broker("old release")
        new_entry, _ = broker("new release")
        config_file = root / "desktop.json"
        config = json.loads(config_file.read_text(encoding="utf-8"))
        config["broker"] = str(old_broker)
        config_file.write_text(json.dumps(config), encoding="utf-8")
        desktop = runpy.run_path(str(root / "start-native-desktop.pyw"))
        with patch("subprocess.Popen") as spawn:
            desktop["start_desktop"]()
        environment = spawn.call_args.kwargs["env"]
        self.assertEqual(Path(environment["CODEX_CLI_PATH"]), launcher)
        def run(*args):
            return subprocess.run([launcher, *args], env=environment, input=b"",
                                  capture_output=True, check=True, timeout=15).stdout

        self.assertEqual(json.loads(run("app-server")), ["old release", "app-server"])
        self.profile.write_text(json.dumps({"gatewayEntry":str(new_entry.relative_to(self.root))}),
                                encoding="utf-8-sig")
        old_entry.unlink()
        old_broker.unlink()
        self.assertEqual(json.loads(run("app-server", "--test", "quoted arg")),
                         ["new release", "app-server", "--test", "quoted arg"])
        self.profile.write_text(json.dumps({"gatewayEntry":str(new_entry)}), encoding="utf-8")
        self.assertEqual(json.loads(run("app-server")), ["new release", "app-server"])
        self.assertIn(b"Python ", run("--version"))
        # One-shot app-server introspection flags must bypass the bridge and invoke real CLI directly.
        self.assertEqual(run("-c", "import sys; print(sys.argv[1:])", "app-server", "--print-startup-config").strip(),
                         b"['app-server', '--print-startup-config']")
        # Non-UTF8 / raw binary chunks without trailing newline must pass through intact.
        raw_out = run("-c", "import sys; sys.stdout.buffer.write(b'\\x80\\xffraw-chunk')")
        self.assertEqual(raw_out, b"\x80\xffraw-chunk")
        # If POCKET_PROBE_CODEX points to a deleted package path, fallback to cached OpenAI/Codex/bin/*/codex.exe.
        fallback_cli = self.root / "OpenAI/Codex/bin/fallback/codex.exe"
        fallback_cli.parent.mkdir(parents=True)
        shutil.copyfile(sys.executable, fallback_cli)
        stale_env = {**environment, "LOCALAPPDATA": str(self.root),
                     "POCKET_PROBE_CODEX": str(self.root / "deleted/codex.exe")}
        fallback_out = subprocess.run([launcher, "--version"], env=stale_env, input=b"",
                                      capture_output=True, check=True, timeout=15).stdout
        self.assertIn(b"Python ", fallback_out)

        # Store/Start-Menu launch simulation: only CODEX_CLI_PATH is present (no POCKET_PROBE_* env vars).
        # launcher must hydrate bridge config from adjacent desktop.json, strip CODEX_CLI_PATH, and route app-server.
        store_env = {k: v for k, v in os.environ.items() if not k.startswith("POCKET_PROBE_")}
        store_env["CODEX_CLI_PATH"] = str(launcher)
        store_out = subprocess.run([launcher, "app-server", "--from-store"], env=store_env, input=b"",
                                   capture_output=True, check=True, timeout=15).stdout
        self.assertEqual(json.loads(store_out), ["new release", "app-server", "--from-store"])
        stripped_out = subprocess.run(
            [launcher, "-c", "import os; print(os.environ.get('CODEX_CLI_PATH', 'STRIPPED'))"],
            env=store_env, input=b"", capture_output=True, check=True, timeout=15,
        ).stdout.strip()
        self.assertEqual(stripped_out, b"STRIPPED")

        # Fail-open safety: if nodeExe is missing, app-server falls through to real executable instead of bricking Codex.
        broken_cfg = {**config, "nodeExe": str(self.root / "missing-node.exe")}
        config_file.write_text(json.dumps(broken_cfg), encoding="utf-8")
        fail_open_out = subprocess.run(
            [launcher, "-c", "import sys; print('FAIL_OPEN', sys.argv[1:])", "app-server"],
            env=store_env, input=b"", capture_output=True, check=True, timeout=15,
        ).stdout.strip()
        self.assertEqual(fail_open_out, b"FAIL_OPEN ['app-server']")

    def test_dependency_errors_have_json_receipts(self):
        result = subprocess.run([sys.executable, "-B", self.entry.__file__, "ensure", "--node", self.node,
                                 "--config", self.root / "absent.json"],capture_output=True,check=True)
        self.assertEqual(json.loads(result.stdout),{"ok":False,"code":"CONFIG_REQUIRED"})
        with patch.object(self.entry, "prepare_bridge") as prepare:
            self.assertEqual(self.entry.desktop_entry("ensure", self.profile, self.node,
                                                       detector=lambda: None), "CODEX_REQUIRED")
            prepare.assert_not_called()

    def test_shortcut_starts_standalone_gateway_on_owned_port(self):
        source = Path(self.entry.__file__).resolve().parents[1] / "codex-desktop-control"
        fixture = self.root / "up.mjs"
        fixture.write_text("""
          import {createServer} from 'node:http';
          import {writeFileSync,mkdirSync,readFileSync} from 'node:fs';
          import {dirname,join} from 'node:path';
          const file=process.argv[process.argv.indexOf('--config')+1];
          const cfg=JSON.parse(readFileSync(file));
          if (Number(process.argv[process.argv.indexOf('--port')+1])!==cfg.port) process.exit(1);
          const server=createServer((req,res)=>{
            if(req.url==='/fixture-stop'){res.end();server.close();return;}
            if(req.headers['x-pocket-app-key']!==cfg.appKey){res.writeHead(401);res.end();return;}
            res.end(JSON.stringify({ok:true,app:'agent-pocket-gateway',version:'isolated'}));
          });
          server.listen(cfg.port,'127.0.0.1',()=>{
            const dir=join(dirname(file),'gateway-runtime');
            mkdirSync(dir,{recursive:true});
            writeFileSync(join(dir,'control.json'),JSON.stringify({port:cfg.port,pid:process.pid}));
          });
          setTimeout(()=>process.exit(0),10000).unref();
        """)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1",0))
            port = sock.getsockname()[1]
        self.profile.write_text(json.dumps({"port":port,"appKey":"isolated-fixture"}))
        (self.root / "desktop.json").write_text(json.dumps({"gatewayConfig":str(self.profile),
            "service":str(self.root/"missing.py"),"gatewayUp":str(fixture),"nodeExe":str(self.node)}))
        for name in ("start-native-desktop.pyw","launch_connectivity.py"):
            shutil.copyfile(source / name, self.root / name)
        launcher = runpy.run_path(str(self.root / "start-native-desktop.pyw"))
        ensure = runpy.run_path(str(source / "open-native-desktop.pyw"))["ensure_gateway"]
        child = []
        real_spawn = subprocess.Popen
        def capture(*args, **kwargs):
            child.append(real_spawn(*args, **kwargs))
            return child[-1]
        try:
            with patch("subprocess.Popen", side_effect=capture):
                self.assertEqual(ensure(launcher)["version"],"isolated")
            with patch("subprocess.Popen") as spawn:
                self.assertEqual(ensure(launcher)["version"],"isolated")
                spawn.assert_not_called()
        finally:
            try:
                with build_opener(ProxyHandler({})).open(f"http://127.0.0.1:{port}/fixture-stop",timeout=1):
                    pass
            except OSError:
                pass
            for process in child:
                process.wait(timeout=12)


if __name__ == "__main__":
    unittest.main()
