#!/usr/bin/env python3
"""Automated positive & negative proofs for android-compose/tools/check_structure.py."""
from __future__ import annotations

import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

TOOLS_DIR = pathlib.Path(__file__).resolve().parent
COMPOSE_ROOT = TOOLS_DIR.parent
GATE_SCRIPT = TOOLS_DIR / "check_structure.py"

SKIP_DIRS = {
    "build",
    ".gradle",
    ".kotlin",
    ".cxx",
    "__pycache__",
}


def _copy_source_tree(src_root: pathlib.Path, dst_root: pathlib.Path) -> None:
    """Copy android-compose source & build descriptors without build/ caches."""
    def _ignore(_dirpath: str, names: list[str]) -> set[str]:
        return {name for name in names if name in SKIP_DIRS}

    shutil.copytree(src_root, dst_root, ignore=_ignore)


def _run_gate(root_dir: pathlib.Path) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.executable, "-B", "-X", "utf8", str(GATE_SCRIPT), "--root", str(root_dir)],
        cwd=str(COMPOSE_ROOT.parent),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=60,
    )


class CheckStructureNegativeGateTest(unittest.TestCase):
    """Proves every Phase 2 hard-gate rule actually rejects synthetic violations end-to-end."""

    @classmethod
    def setUpClass(cls) -> None:
        cls._base_tmp = tempfile.TemporaryDirectory(prefix="ap-gate-base-")
        cls.base_mirror = pathlib.Path(cls._base_tmp.name) / "android-compose"
        _copy_source_tree(COMPOSE_ROOT, cls.base_mirror)

    @classmethod
    def tearDownClass(cls) -> None:
        cls._base_tmp.cleanup()

    def _fresh_copy(self) -> tuple[tempfile.TemporaryDirectory[str], pathlib.Path, pathlib.Path]:
        tmp = tempfile.TemporaryDirectory(prefix="ap-gate-case-")
        root = pathlib.Path(tmp.name) / "android-compose"
        shutil.copytree(self.base_mirror, root)
        app_pkg = root / "app" / "src" / "main" / "kotlin" / "com" / "lumi" / "agentpocket"
        return tmp, root, app_pkg

    def test_clean_tree_passes_gate(self) -> None:
        proc = _run_gate(self.base_mirror)
        self.assertEqual(
            proc.returncode,
            0,
            msg=f"Expected clean tree to pass.\nSTDOUT:\n{proc.stdout}\nSTDERR:\n{proc.stderr}",
        )
        self.assertIn("[OK]", proc.stdout)

    def test_rejects_raw_switch_in_feature_file(self) -> None:
        tmp, root, app_pkg = self._fresh_copy()
        try:
            violating = app_pkg / "feature" / "settings" / "screen" / "SyntheticSwitchViolation.kt"
            violating.write_text(
                "package com.lumi.agentpocket\n"
                "import androidx.compose.material3.Switch\n"
                "import androidx.compose.runtime.Composable\n"
                "@Composable fun SyntheticSwitchViolation() { Switch(checked = true, onCheckedChange = {}) }\n",
                encoding="utf-8",
            )
            proc = _run_gate(root)
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("feature/settings/screen/SyntheticSwitchViolation.kt", proc.stdout)
            self.assertIn("PocketSwitch", proc.stdout)
        finally:
            tmp.cleanup()

    def test_rejects_raw_slider_and_alert_dialog_and_feature_dropdown(self) -> None:
        tmp, root, app_pkg = self._fresh_copy()
        try:
            violating = app_pkg / "feature" / "reader" / "SyntheticZeroCeilingViolation.kt"
            violating.write_text(
                "package com.lumi.agentpocket\n"
                "import androidx.compose.runtime.Composable\n"
                "@Composable fun SyntheticZeroCeilingViolation() {\n"
                "    Slider(value = 0.5f, onValueChange = {})\n"
                "    AlertDialog(onDismissRequest = {}, confirmButton = {})\n"
                "    DropdownMenu(expanded = false, onDismissRequest = {}) {}\n"
                "}\n",
                encoding="utf-8",
            )
            proc = _run_gate(root)
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("feature/reader/SyntheticZeroCeilingViolation.kt", proc.stdout)
            self.assertIn("PocketSlider", proc.stdout)
            self.assertIn("LocalizedAlertDialog", proc.stdout)
            self.assertIn("PocketDropdownMenu", proc.stdout)
        finally:
            tmp.cleanup()

    def test_rejects_raw_outlined_text_field_in_new_feature_file(self) -> None:
        tmp, root, app_pkg = self._fresh_copy()
        try:
            violating = app_pkg / "feature" / "groups" / "SyntheticInputViolation.kt"
            violating.write_text(
                "package com.lumi.agentpocket\n"
                "import androidx.compose.runtime.Composable\n"
                "@Composable fun SyntheticInputViolation() { OutlinedTextField(value = \"\", onValueChange = {}) }\n",
                encoding="utf-8",
            )
            proc = _run_gate(root)
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("feature/groups/SyntheticInputViolation.kt", proc.stdout)
            self.assertIn("PocketTextField", proc.stdout)
        finally:
            tmp.cleanup()

    def test_rejects_hardcoded_hex_color_in_new_feature_file(self) -> None:
        tmp, root, app_pkg = self._fresh_copy()
        try:
            violating = app_pkg / "feature" / "chat" / "SyntheticHexColorViolation.kt"
            violating.write_text(
                "package com.lumi.agentpocket\n"
                "import androidx.compose.ui.graphics.Color\n"
                "val SyntheticBadColor = Color(0xFF112233)\n",
                encoding="utf-8",
            )
            proc = _run_gate(root)
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("feature/chat/SyntheticHexColorViolation.kt", proc.stdout)
            self.assertIn("LocalUiSkinTokens", proc.stdout)
        finally:
            tmp.cleanup()

    def test_rejects_if_paper_in_core_update(self) -> None:
        tmp, root, app_pkg = self._fresh_copy()
        try:
            violating = app_pkg / "core" / "update" / "SyntheticCoreUpdatePaperViolation.kt"
            violating.write_text(
                "package com.lumi.agentpocket\n"
                "fun syntheticUpdateCheck(paper: Boolean): Int = if (paper) 1 else 2\n",
                encoding="utf-8",
            )
            proc = _run_gate(root)
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("core/update/SyntheticCoreUpdatePaperViolation.kt", proc.stdout)
            self.assertIn("LocalUiSkinTokens", proc.stdout)
        finally:
            tmp.cleanup()

    def test_rejects_floating_chrome_proxy_branching_in_new_feature_file(self) -> None:
        tmp, root, app_pkg = self._fresh_copy()
        try:
            violating = app_pkg / "feature" / "directory" / "SyntheticFloatingChromeViolation.kt"
            violating.write_text(
                "package com.lumi.agentpocket\n"
                "import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens\n"
                "fun syntheticProxy(skinTokens: UiSkinTokens): Boolean {\n"
                "    val editorial = !skinTokens.capabilities.floatingChrome\n"
                "    return editorial\n"
                "}\n",
                encoding="utf-8",
            )
            proc = _run_gate(root)
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("feature/directory/SyntheticFloatingChromeViolation.kt", proc.stdout)
            self.assertIn("floatingChrome", proc.stdout)
            self.assertIn("LocalUiSurfaceProvider", proc.stdout)
        finally:
            tmp.cleanup()

    def test_rejects_reintroducing_retired_legacy_skin_bridges(self) -> None:
        tmp, root, app_pkg = self._fresh_copy()
        try:
            # 1. Reintroducing any retired legacy bridge file fails immediately
            reintroduced_file = app_pkg / "core" / "theme" / "skin" / "PocketSurfaceProvider.kt"
            reintroduced_file.write_text(
                "package com.lumi.agentpocket\n"
                "internal interface PocketSurfaceProvider\n",
                encoding="utf-8",
            )
            # 2. Referencing retired LocalPocketSurfaceProvider / LocalPocketSkinTokens in app/src/main fails immediately
            violating_caller = app_pkg / "feature" / "chat" / "SyntheticLegacyBridgeCaller.kt"
            violating_caller.write_text(
                "package com.lumi.agentpocket\n"
                "import androidx.compose.runtime.Composable\n"
                "@Composable fun SyntheticLegacyBridgeCaller() {\n"
                "    val p = LocalPocketSurfaceProvider.current\n"
                "    val t = LocalPocketSkinTokens.current\n"
                "    println(p.toString() + t.toString())\n"
                "}\n",
                encoding="utf-8",
            )
            proc = _run_gate(root)
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("Retired legacy skin bridge file must not exist", proc.stdout)
            self.assertIn("core/theme/skin/PocketSurfaceProvider.kt", proc.stdout)
            self.assertIn("LocalPocketSurfaceProvider", proc.stdout)
            self.assertIn("LocalPocketSkinTokens", proc.stdout)
            self.assertIn("feature/chat/SyntheticLegacyBridgeCaller.kt", proc.stdout)
        finally:
            tmp.cleanup()

    def test_rejects_opaque_surface_wrapping_sheet_backdrop(self) -> None:
        tmp, root, app_pkg = self._fresh_copy()
        try:
            violating = app_pkg / "feature" / "settings" / "screen" / "SyntheticOpaqueSheetViolation.kt"
            violating.write_text(
                "package com.lumi.agentpocket\n"
                "import androidx.compose.foundation.layout.Box\n"
                "import androidx.compose.foundation.layout.fillMaxSize\n"
                "import androidx.compose.foundation.shape.RoundedCornerShape\n"
                "import androidx.compose.material3.Surface\n"
                "import androidx.compose.runtime.Composable\n"
                "import androidx.compose.ui.Modifier\n"
                "import androidx.compose.ui.unit.dp\n"
                "import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider\n"
                "import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens\n"
                "@Composable fun SyntheticOpaqueSheetViolation() {\n"
                "    val provider = LocalUiSurfaceProvider.current\n"
                "    val tokens = LocalUiSkinTokens.current\n"
                "    val shape = RoundedCornerShape(28.dp)\n"
                "    val backdropMod = with(provider) {\n"
                "        Modifier.fillMaxSize().sheetBackdropSurface(tokens = tokens, shape = shape, hasWindowBlur = false)\n"
                "    }\n"
                "    Surface(shape = shape, color = tokens.colors.canvasBg) {\n"
                "        Box(modifier = backdropMod)\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            proc = _run_gate(root)
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("Opaque Sheet Backdrop violation", proc.stdout)
            self.assertIn("feature/settings/screen/SyntheticOpaqueSheetViolation.kt", proc.stdout)
            self.assertIn("sheetBackdropSurface", proc.stdout)
        finally:
            tmp.cleanup()

    def test_rejects_unverified_window_blur_claims(self) -> None:
        tmp, root, app_pkg = self._fresh_copy()
        try:
            violating = app_pkg / "core" / "designsystem" / "glass" / "SyntheticWindowBlurViolation.kt"
            violating.write_text(
                "package com.lumi.agentpocket\n"
                "@Composable fun fakeBlur(mod: Modifier, tokens: UiSkinTokens, shape: Shape) {\n"
                "    val policy = LocalRenderPolicy.current.allowWindowBlur\n"
                "    val hasWindowBlur = policy && tokens.capabilities.supportsLiveBackdrop\n"
                "    LocalUiSurfaceProvider.current.run {\n"
                "        mod.sheetBackdropSurface(tokens, shape, hasWindowBlur = policy)\n"
                "        mod.sheetBackdropSurface(tokens, shape, true)\n"
                "        mod.sheetBackdropSurface(tokens, shape, hasWindowBlur = false || policy)\n"
                "        mod.sheetBackdropSurface(tokens, shape, hasWindowBlur = false)\n"
                "    }\n"
                "}\n",
                encoding="utf-8",
            )
            proc = _run_gate(root)
            self.assertNotEqual(proc.returncode, 0, proc.stdout)
            self.assertIn("Unverified window blur", proc.stdout)
            for line in (4, 6, 7, 8):
                self.assertIn(f"SyntheticWindowBlurViolation.kt:{line}:", proc.stdout)
            self.assertNotIn("SyntheticWindowBlurViolation.kt:9:", proc.stdout)
        finally:
            tmp.cleanup()

    def test_rejects_opaque_white_haze_style_background(self) -> None:
        tmp, root, app_pkg = self._fresh_copy()
        try:
            violating = app_pkg / "core" / "designsystem" / "glass" / "SyntheticOpaqueHazeViolation.kt"
            violating.write_text(
                "package com.lumi.agentpocket\n"
                "import androidx.compose.ui.graphics.Color\n"
                "import androidx.compose.ui.unit.dp\n"
                "import dev.chrisbanes.haze.HazeStyle\n"
                "import dev.chrisbanes.haze.HazeTint\n"
                "fun syntheticBadHaze(night: Boolean) {\n"
                "    PocketHazeDefaults.resolveStyle(\n"
                "        night = night,\n"
                "        backgroundColor = if (night) Color.Transparent else Color.White,\n"
                "        tintColor = Color.White.copy(alpha = 0.2f),\n"
                "        blurRadiusDp = 16.dp,\n"
                "    )\n"
                "    HazeStyle(\n"
                "        backgroundColor = Color.White,\n"
                "        tints = listOf(HazeTint(Color.White.copy(alpha = 0.2f))),\n"
                "        blurRadius = 16.dp,\n"
                "    )\n"
                "}\n",
                encoding="utf-8",
            )
            proc = _run_gate(root)
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("Opaque HazeStyle white-backing violation", proc.stdout)
            self.assertIn("SyntheticOpaqueHazeViolation.kt", proc.stdout)
            self.assertIn("Color.Transparent", proc.stdout)
        finally:
            tmp.cleanup()


if __name__ == "__main__":
    unittest.main()
