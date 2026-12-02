package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.core.theme.FullscreenModeController
import com.lumi.agentpocket.core.theme.FullscreenModeStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression suite for P-1RZ Item #1:
 * 1. Tight top scroll-edge fade band (`0dp` extra clear + `8dp` fade) and complete DstIn bypass
 *    when fullscreen immersive mode is active or `statusTopDp <= 1.dp`.
 * 2. Fullscreen Immersive Mode preference defaults, MainActivity WindowInsetsControllerCompat
 *    lifecycle / focus persistence, and dual-skin Settings + Chat overflow menu parity.
 * 3. Strict bilingual EN/ZH string parity and visual isolation redlines.
 */
class FullscreenImmersiveModeTest {

    private val kotlinRoot = File("src/main/kotlin/com/lumi/agentpocket")
    private val resRoot = File("src/main/res")
    private val commentRegex = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
    private val emojiRegex = Regex("""[\uD83C-\uDBFF][\uDC00-\uDFFF]""")

    private fun readCode(relPath: String): String {
        val file = File(kotlinRoot, relPath)
        assertTrue("Expected source file at ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8).replace(commentRegex, "")
    }

    @Test
    fun topFadeMaskConstantsAreTightAndBypassCompletelyWhenFullscreenOrZeroStatusBar() {
        assertEquals(0f, ProgressiveScrollEdgeMath.CONTENT_CLEAR_EXTRA_DP, 0.001f)
        assertEquals(8f, ProgressiveScrollEdgeMath.CONTENT_TOP_FADE_DP, 0.001f)
        assertEquals(1f, ProgressiveScrollEdgeMath.MIN_MASK_STATUS_TOP_DP, 0.001f)
        assertEquals(4f, ProgressiveScrollEdgeMath.MIN_FULLSCREEN_TOP_BREATH_DP, 0.001f)

        // Hidden status bar or fullscreen mode must bypass fade mask completely
        assertFalse(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 0f, fullscreenImmersive = false))
        assertFalse(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 1f, fullscreenImmersive = false))
        assertFalse(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 28f, fullscreenImmersive = true))
        assertFalse(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 0f, fullscreenImmersive = true))

        // Visible status bar in normal mode keeps tight DstIn mask active
        assertTrue(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 24f, fullscreenImmersive = false))
        assertTrue(ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask(statusTopDp = 36f, fullscreenImmersive = false))

        // Modifier itself skips offscreen compositing when statusTopDp <= 1.dp
        val base = Modifier
        assertSame("0.dp status bar must bypass DstIn modifier completely", base, base.statusBarContentFadeMask(0.dp))
        assertSame("1.dp status bar must bypass DstIn modifier completely", base, base.statusBarContentFadeMask(1.dp))
        assertNotSame("Visible status bar must attach DstIn fade mask modifier", base, base.statusBarContentFadeMask(28.dp))

        // Top breath gives subtle 4dp cushion when status bar is hidden while keeping normal inset untouched
        assertEquals(4f, ProgressiveScrollEdgeMath.resolveEffectiveTopBreathDp(0f, fullscreenImmersive = true), 0.001f)
        assertEquals(4f, ProgressiveScrollEdgeMath.resolveEffectiveTopBreathDp(0f, fullscreenImmersive = false), 0.001f)
        assertEquals(28f, ProgressiveScrollEdgeMath.resolveEffectiveTopBreathDp(28f, fullscreenImmersive = false), 0.001f)
    }

    @Test
    fun fullscreenPreferenceDefaultsToDisabledAndControllerDispatchesToggle() {
        assertFalse("Fullscreen immersive mode must default to disabled", FullscreenModeStore.DEFAULT_ENABLED)
        val defaultController = FullscreenModeController()
        assertFalse("Default controller must start disabled", defaultController.enabled)

        var toggledTo: Boolean? = null
        val controller = FullscreenModeController(enabled = false, onToggle = { toggledTo = it })
        controller.onToggle(true)
        assertEquals(true, toggledTo)
    }

    @Test
    fun mainActivityWiresWindowInsetsControllerLifecycleAndFocusPersistence() {
        val mainSrc = readCode("MainActivity.kt")
        assertTrue("MainActivity must load FullscreenModeStore", mainSrc.contains("FullscreenModeStore.load("))
        assertTrue("MainActivity must persist toggle via FullscreenModeStore.save", mainSrc.contains("FullscreenModeStore.save("))
        assertTrue(
            "MainActivity must configure BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE",
            mainSrc.contains("WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE")
        )
        assertTrue(
            "MainActivity must hide status bars when enabled",
            mainSrc.contains("hide(WindowInsetsCompat.Type.statusBars())")
        )
        assertTrue(
            "MainActivity must show status bars when disabled",
            mainSrc.contains("show(WindowInsetsCompat.Type.statusBars())")
        )
        assertTrue(
            "MainActivity must re-apply fullscreen state on window focus change",
            mainSrc.contains("override fun onWindowFocusChanged(")
        )
        assertTrue(
            "MainActivity must keep status bar transparent when visible",
            mainSrc.contains("isStatusBarContrastEnforced = false")
        )
        val provideCount = Regex("""LocalFullscreenModeController\s+provides\s+fullscreenModeController""")
            .findAll(mainSrc)
            .count()
        assertTrue("MainActivity must provide LocalFullscreenModeController to root and settings sheet (found $provideCount)", provideCount >= 2)
    }

    @Test
    fun dualSkinSettingsChatMenuAndScreensWireFullscreenCleanlyWithoutRedlineViolations() {
        val chatSrc = readCode("feature/map/ArchipelagoChatScreen.kt")
        val workbenchSrc = readCode("feature/workbench/PlatformWorkbenchScreen.kt")
        val glassSettingsSrc = readCode("feature/workbench/PocketSettingsSheet.kt")
        val paperSettingsSrc = readCode("core/theme/sheet/PaperSettingsPage.kt")
        val overflowMenuSrc = readCode("feature/workbench/chrome/ChatOverflowMenu.kt")

        // Screens bypass statusBarContentFadeMask when fullscreen is active or statusTopDp <= 1.dp
        assertTrue(chatSrc.contains("LocalFullscreenModeController.current"))
        assertTrue(chatSrc.contains("ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask("))
        assertTrue(workbenchSrc.contains("LocalFullscreenModeController.current"))
        assertTrue(workbenchSrc.contains("ProgressiveScrollEdgeMath.shouldApplyStatusBarFadeMask("))

        // Dual-skin Settings toggle parity
        assertTrue(glassSettingsSrc.contains("LocalFullscreenModeController.current"))
        assertTrue(glassSettingsSrc.contains("R.string.fullscreen_settings_toggle_title"))
        assertTrue(glassSettingsSrc.contains("R.string.fullscreen_settings_toggle_subtitle"))
        assertTrue(paperSettingsSrc.contains("LocalFullscreenModeController.current"))
        assertTrue(paperSettingsSrc.contains("R.string.fullscreen_settings_toggle_title"))
        assertTrue(paperSettingsSrc.contains("R.string.fullscreen_settings_toggle_subtitle"))

        // Shared Chat overflow menu 1-tap toggle (serves both Liquid Glass & Paper Journal)
        assertTrue(overflowMenuSrc.contains("LocalFullscreenModeController.current"))
        assertTrue(overflowMenuSrc.contains("R.string.chat_menu_hide_status_bar"))
        assertTrue(overflowMenuSrc.contains("R.string.chat_menu_show_status_bar"))

        // Paper & shared overflow menu strict 0 liquidGlass / 0 GlassProbe isolation
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse("PaperSettingsPage must stay strictly 0 LiquidGlass / GlassProbe", glassCall.containsMatchIn(paperSettingsSrc))
        assertFalse("ChatOverflowMenu must stay strictly 0 LiquidGlass / GlassProbe", glassCall.containsMatchIn(overflowMenuSrc))

        // Global visual & coupling redlines across all touched Kotlin files
        val touchedKotlin = listOf(
            "core/theme/FullscreenPreference.kt",
            "MainActivity.kt",
            "core/designsystem/ProgressiveScrollEdge.kt",
            "feature/map/ArchipelagoChatScreen.kt",
            "feature/workbench/PlatformWorkbenchScreen.kt",
            "feature/workbench/PocketSettingsSheet.kt",
            "core/theme/sheet/PaperSettingsPage.kt",
            "feature/workbench/chrome/ChatOverflowMenu.kt"
        )
        for (rel in touchedKotlin) {
            val raw = File(kotlinRoot, rel).readText(Charsets.UTF_8)
            val code = raw.replace(commentRegex, "")
            assertFalse("$rel must not use surfaceVariant", code.contains("surfaceVariant"))
            assertFalse("$rel must not contain emoji", emojiRegex.containsMatchIn(code))
            assertFalse("$rel must not contain deprecated brand name", raw.contains("\u638c\u6e7e"))
            if (rel.startsWith("feature/")) {
                assertFalse("$rel must not reference LocalPaperJournal.current", raw.contains("LocalPaperJournal.current"))
            }
        }
    }

    @Test
    fun bilingualFullscreenStringsHaveExactParityZeroEmojiAndCleanCopy() {
        val enXml = File(resRoot, "values/strings_fullscreen.xml")
        val zhXml = File(resRoot, "values-zh/strings_fullscreen.xml")
        assertTrue("Expected EN strings_fullscreen.xml", enXml.isFile)
        assertTrue("Expected ZH strings_fullscreen.xml", zhXml.isFile)

        val enText = enXml.readText(Charsets.UTF_8)
        val zhText = zhXml.readText(Charsets.UTF_8)
        for ((label, text) in listOf("values/strings_fullscreen.xml" to enText, "values-zh/strings_fullscreen.xml" to zhText)) {
            assertFalse("$label must contain zero emoji", emojiRegex.containsMatchIn(text))
            assertFalse("$label must not contain deprecated brand name", text.contains("\u638c\u6e7e"))
            for (key in listOf(
                "fullscreen_settings_toggle_title",
                "fullscreen_settings_toggle_subtitle",
                "chat_menu_hide_status_bar",
                "chat_menu_show_status_bar"
            )) {
                assertTrue("$label must define $key", text.contains("name=\"$key\""))
            }
        }
        assertTrue(zhText.contains("全屏沉浸模式"))
        assertTrue(zhText.contains("隐藏系统状态栏"))
        assertTrue(zhText.contains("显示系统状态栏"))
    }
}
