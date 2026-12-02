package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ISS-223: Chat top bar overflow menu polish across Liquid Glass and Paper Journal:
 * 1. Cyclic preview toggles (palette & stream pace) keep the overflow menu open for consecutive taps,
 *    while navigational / modal actions dismiss the menu immediately.
 * 2. Subagent menu row uses a two-line title + status layout with tabular numerals and soft-wrap safety
 *    so 3-digit and 4-digit counts (`1 活跃 / 共 105`, `12 活跃 / 共 1024`) never clip trailing digits.
 * 3. Strict dual-skin parity, sleek menu bounds, and zero GlassProbe / surfaceVariant / coupling regressions.
 */
class ChatTopBarMenuPolishTest {

    private fun readMainSource(relPath: String): String {
        val file = File("src/main/kotlin/com/lumi/agentpocket/$relPath")
        assertTrue("Expected source file at ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")

    @Test
    fun cyclicMenuActionsKeepOverflowMenuOpenWhileOtherActionsDismiss() {
        assertFalse(
            "Cycling theme palette must keep overflow menu open for consecutive preview",
            ChatTopBarMenuPolicy.shouldDismissOnSelect(ChatTopBarMenuAction.CYCLE_PALETTE)
        )
        assertFalse(
            "Cycling stream pace must keep overflow menu open for consecutive preview",
            ChatTopBarMenuPolicy.shouldDismissOnSelect(ChatTopBarMenuAction.CYCLE_STREAM_PACE)
        )
        assertFalse(
            "Toggling edge handle side must keep overflow menu open so user sees handle flip live",
            ChatTopBarMenuPolicy.shouldDismissOnSelect(ChatTopBarMenuAction.TOGGLE_EDGE_HANDLE_SIDE)
        )
        assertTrue(
            "Opening appearance & interaction settings must dismiss overflow menu",
            ChatTopBarMenuPolicy.shouldDismissOnSelect(ChatTopBarMenuAction.OPEN_APPEARANCE_SETTINGS)
        )
        assertTrue(
            "Back to Home must dismiss overflow menu",
            ChatTopBarMenuPolicy.shouldDismissOnSelect(ChatTopBarMenuAction.BACK_TO_HOME)
        )
        assertEquals("侧边把手 · 左侧", ChatTopBarMenuPolicy.edgeHandleSideLabel(edgeHandleLeft = true))
        assertEquals("侧边把手 · 右侧", ChatTopBarMenuPolicy.edgeHandleSideLabel(edgeHandleLeft = false))
        assertEquals("外观与交互设置…", ChatTopBarMenuPolicy.APPEARANCE_SETTINGS_LABEL)
        assertEquals(R.string.chat_menu_appearance_settings, ChatTopBarMenuPolicy.APPEARANCE_SETTINGS_LABEL_RES)
        assertEquals(R.string.chat_menu_pill_handle_left, ChatTopBarMenuPolicy.compactEdgeHandleSideLabelRes(true))
        assertEquals(R.string.chat_menu_pill_handle_right, ChatTopBarMenuPolicy.compactEdgeHandleSideLabelRes(false))
        assertEquals(R.string.settings_pace_gentle_label, ChatTopBarMenuPolicy.streamPaceLabelRes(StreamingRenderPacer.PacePreset.GENTLE))
        assertEquals(R.string.settings_pace_balanced_label, ChatTopBarMenuPolicy.streamPaceLabelRes(StreamingRenderPacer.PacePreset.BALANCED))
        assertEquals(R.string.settings_pace_fast_label, ChatTopBarMenuPolicy.streamPaceLabelRes(StreamingRenderPacer.PacePreset.FAST))
        assertEquals(R.string.settings_pace_raw_label, ChatTopBarMenuPolicy.streamPaceLabelRes(StreamingRenderPacer.PacePreset.RAW))
        assertEquals(R.string.settings_palette_mint, ChatTopBarMenuPolicy.paletteNameRes("mint"))
        assertEquals(R.string.settings_palette_sky, ChatTopBarMenuPolicy.paletteNameRes("sky"))
        assertEquals(R.string.settings_palette_cream, ChatTopBarMenuPolicy.paletteNameRes("cream"))

        val dismissingActions = ChatTopBarMenuAction.entries.filter {
            it != ChatTopBarMenuAction.TOGGLE_NIGHT &&
                it != ChatTopBarMenuAction.CYCLE_PALETTE &&
                it != ChatTopBarMenuAction.CYCLE_STREAM_PACE &&
                it != ChatTopBarMenuAction.TOGGLE_EDGE_HANDLE_SIDE
        }
        assertTrue(dismissingActions.isNotEmpty())
        for (action in dismissingActions) {
            assertTrue("Non-cyclic action $action must dismiss overflow menu", ChatTopBarMenuPolicy.shouldDismissOnSelect(action))
        }

        // Simulate consecutive palette, pace & edge-handle-side cycling while menu stays open
        var menuOpen = true
        var palette = "sky"
        var paceIndex = 0
        var edgeHandleLeft = false
        val paces = StreamingRenderPacer.PacePreset.entries
        repeat(4) {
            ChatTopBarMenuPolicy.dispatchMenuAction(
                action = ChatTopBarMenuAction.CYCLE_PALETTE,
                onSessionMenu = { menuOpen = it }
            ) {
                palette = DreamColors.nextDayPalette(palette)
            }
            assertTrue("Overflow menu must remain open after palette cycle tap #${it + 1}", menuOpen)
        }
        assertEquals("cream", palette)

        repeat(paces.size) {
            ChatTopBarMenuPolicy.dispatchMenuAction(
                action = ChatTopBarMenuAction.CYCLE_STREAM_PACE,
                onSessionMenu = { menuOpen = it }
            ) {
                paceIndex = (paceIndex + 1) % paces.size
            }
            assertTrue("Overflow menu must remain open after stream pace tap #${it + 1}", menuOpen)
        }

        repeat(3) {
            ChatTopBarMenuPolicy.dispatchMenuAction(
                action = ChatTopBarMenuAction.TOGGLE_EDGE_HANDLE_SIDE,
                onSessionMenu = { menuOpen = it }
            ) {
                edgeHandleLeft = !edgeHandleLeft
            }
            assertTrue("Overflow menu must remain open after edge handle side toggle #${it + 1}", menuOpen)
        }
        assertTrue("Odd number of toggles from right must land on left", edgeHandleLeft)

        // Opening appearance settings must dismiss immediately
        var openedAppearanceSettings = false
        ChatTopBarMenuPolicy.dispatchMenuAction(
            action = ChatTopBarMenuAction.OPEN_APPEARANCE_SETTINGS,
            onSessionMenu = { menuOpen = it }
        ) {
            openedAppearanceSettings = true
        }
        assertFalse("Appearance settings entry must close overflow menu", menuOpen)
        assertTrue(openedAppearanceSettings)

        // Back to Home must dismiss immediately and invoke home navigation
        menuOpen = true
        var returnedHome = false
        ChatTopBarMenuPolicy.dispatchMenuAction(
            action = ChatTopBarMenuAction.BACK_TO_HOME,
            onSessionMenu = { menuOpen = it }
        ) {
            returnedHome = true
        }
        assertFalse("Back to Home action must close overflow menu", menuOpen)
        assertTrue(returnedHome)

        // Navigating to a sheet / dialog must dismiss immediately
        menuOpen = true
        var openedOutline = false
        ChatTopBarMenuPolicy.dispatchMenuAction(
            action = ChatTopBarMenuAction.OUTLINE,
            onSessionMenu = { menuOpen = it }
        ) {
            openedOutline = true
        }
        assertFalse("Navigational action must close overflow menu", menuOpen)
        assertTrue(openedOutline)
    }

    @Test
    fun subagentMenuRowPreservesFullThreeAndFourDigitCountsAcrossAllSkins() {
        val activeCases = listOf(
            SubagentCounts(active = 1, total = 105) to "1 活跃 / 共 105",
            SubagentCounts(active = 12, total = 1024) to "12 活跃 / 共 1024",
            SubagentCounts(active = 99, total = 9999) to "99 活跃 / 共 9999"
        )
        val idleCases = listOf(
            SubagentCounts(active = 0, total = 105) to "空闲 · 共 105",
            SubagentCounts(active = 0, total = 1024) to "空闲 · 共 1024"
        )

        for (paper in listOf(false, true)) {
            for (night in listOf(false, true)) {
                val ink = if (paper) JournalPaper.ink(night) else DreamColors.inkPrimary(night, "sky")

                for ((counts, expectedStatus) in activeCases) {
                    val spec = SubagentRatioDisplay.resolveTextSpec(
                        counts = counts,
                        night = night,
                        paper = paper,
                        ink = ink,
                        inMenu = true
                    )
                    assertEquals("内部子代理", SubagentRatioDisplay.resolveMenuTitle(spec))
                    val statusLabel = SubagentRatioDisplay.buildMenuStatusLabel(spec)
                    assertEquals(expectedStatus, statusLabel.text)
                    assertTrue(
                        "Status label '${statusLabel.text}' must preserve exact total '${counts.total}'",
                        statusLabel.text.endsWith("共 ${counts.total}")
                    )
                    val activeSpan = statusLabel.spanStyles.first {
                        statusLabel.text.substring(it.start, it.end) == counts.active.toString()
                    }
                    val totalSpan = statusLabel.spanStyles.first {
                        statusLabel.text.substring(it.start, it.end) == " / 共 ${counts.total}"
                    }
                    assertTrue(
                        "Active count font size (${activeSpan.item.fontSize.value}) must exceed total (${totalSpan.item.fontSize.value})",
                        activeSpan.item.fontSize.value > totalSpan.item.fontSize.value
                    )
                    assertTrue(
                        "Active count weight must exceed historical total weight",
                        activeSpan.item.fontWeight!!.weight > totalSpan.item.fontWeight!!.weight
                    )
                }

                for ((counts, expectedStatus) in idleCases) {
                    val spec = SubagentRatioDisplay.resolveTextSpec(
                        counts = counts,
                        night = night,
                        paper = paper,
                        ink = ink,
                        inMenu = true
                    )
                    assertEquals("内部子代理", SubagentRatioDisplay.resolveMenuTitle(spec))
                    assertEquals(expectedStatus, SubagentRatioDisplay.buildMenuStatusLabel(spec).text)
                }

                val leafRunning = SubagentRatioDisplay.resolveTextSpec(
                    counts = SubagentCounts(0, 0),
                    night = night,
                    paper = paper,
                    ink = ink,
                    inMenu = true,
                    hierarchy = SubagentIconHierarchy.SECONDARY,
                    secondarySessionRunning = true
                )
                assertEquals("子代理状态", SubagentRatioDisplay.resolveMenuTitle(leafRunning))
                assertEquals("运行中", SubagentRatioDisplay.buildMenuStatusLabel(leafRunning).text)

                val leafIdle = SubagentRatioDisplay.resolveTextSpec(
                    counts = SubagentCounts(0, 0),
                    night = night,
                    paper = paper,
                    ink = ink,
                    inMenu = true,
                    hierarchy = SubagentIconHierarchy.SECONDARY,
                    secondarySessionRunning = false
                )
                assertEquals("子代理状态", SubagentRatioDisplay.resolveMenuTitle(leafIdle))
                assertEquals("空闲", SubagentRatioDisplay.buildMenuStatusLabel(leafIdle).text)
            }
        }
    }

    @Test
    fun overflowMenuWidthBoundsStaySleekAndFitFourDigitSubagentRowUnderLargeFontScale() {
        val minW = ChatTopBarMenuPolicy.OVERFLOW_MENU_MIN_WIDTH_DP
        val maxW = ChatTopBarMenuPolicy.OVERFLOW_MENU_MAX_WIDTH_DP
        assertEquals(228f, minW, 0.001f)
        assertEquals(272f, maxW, 0.001f)
        assertEquals(54f, ChatTopBarMenuPolicy.QUICK_TILE_MIN_HEIGHT_DP, 0.001f)
        assertEquals(34f, ChatTopBarMenuPolicy.LIVE_CONTROL_ROW_MIN_HEIGHT_DP, 0.001f)
        assertTrue("Overflow menu minWidth ($minW) must stay sleek >= 212dp", minW >= 212f)
        assertTrue("Overflow menu maxWidth ($maxW) must stay sleek <= 272dp", maxW <= 272f)
        assertTrue("Overflow menu + 18dp popup shadow margin must fit inside 320dp narrow phones", maxW + 18f <= 320f)

        val contentBudgetDp = ChatTopBarMenuPolicy.availableContentWidthDp(maxW)
        assertTrue("Content width budget ($contentBudgetDp dp) must be >= 204dp", contentBudgetDp >= 204f)

        // Conservative width estimate for "12 活跃 / 共 1024" at 1.35x system font scale:
        // 3 CJK glyphs (~11.5sp each) + 6 digits (~7.2sp each) + 5 spaces/slash (~4.5sp each) = ~100.2dp * 1.35 = ~135.3dp
        val estimatedFourDigitStatusAt135xDp = (3 * 11.5f + 6 * 7.2f + 5 * 4.5f) * 1.35f
        assertTrue(
            "4-digit status line ($estimatedFourDigitStatusAt135xDp dp at 1.35x) must fit well inside $contentBudgetDp dp",
            estimatedFourDigitStatusAt135xDp + 40f <= contentBudgetDp
        )
    }

    @Test
    fun bothSkinsWireMenuPolicyAndTwoLineSubagentLayoutWithStrictIsolation() {
        val policySrc = stripComments(readMainSource("feature/workbench/chrome/ChatTopBarPolicy.kt"))
        val overflowMenuRaw = readMainSource("feature/workbench/chrome/ChatOverflowMenu.kt")
        val overflowMenu = stripComments(overflowMenuRaw)
        val glassTopBar = stripComments(readMainSource("feature/map/chat/ArchipelagoChatTopBar.kt"))
        val paperTopBar = stripComments(readMainSource("feature/journal/chat/JournalChatTopBar.kt"))
        val glassChat = stripComments(readMainSource("feature/map/ArchipelagoChatScreen.kt"))
        val paperChat = stripComments(readMainSource("feature/journal/JournalChatScreen.kt"))
        val nativePages = stripComments(readMainSource("core/theme/NativePages.kt"))
        val nativeEngine = stripComments(readMainSource("core/theme/NativeThemeEngine.kt"))
        val subagentText = stripComments(readMainSource("feature/workbench/SubagentRatioText.kt"))
        val journalTelemetry = stripComments(readMainSource("feature/journal/chat/JournalTelemetryRuleBar.kt"))
        val forbiddenSkinToken = "LocalPaperJournal" + ".current"
        val constValResRegex = Regex("""\bconst\s+val\b[^\n=]*=\s*R\.""")

        // ISS-245 regression guard: zero `const val ... = R.*` in policy or overflow menu
        assertFalse("ChatTopBarPolicy.kt must never assign R.* to const val", constValResRegex.containsMatchIn(policySrc))
        assertFalse("ChatOverflowMenu.kt must never assign R.* to const val", constValResRegex.containsMatchIn(overflowMenu))

        // Shared 3-zone ChatOverflowMenu.kt checks (ISS-245 + ISS-246)
        assertTrue("ChatOverflowMenu must style via rememberAdaptiveSheetTokens", overflowMenu.contains("rememberAdaptiveSheetTokens(night, palette)"))
        assertTrue("ChatOverflowMenu must pass OVERFLOW_MENU_MIN_WIDTH_DP", overflowMenu.contains("ChatTopBarMenuPolicy.OVERFLOW_MENU_MIN_WIDTH_DP"))
        assertTrue("ChatOverflowMenu must pass OVERFLOW_MENU_MAX_WIDTH_DP", overflowMenu.contains("ChatTopBarMenuPolicy.OVERFLOW_MENU_MAX_WIDTH_DP"))
        assertTrue("ChatOverflowMenu must implement Zone 1 3-tile quick row", overflowMenu.contains("OverflowQuickTile("))
        assertTrue("ChatOverflowMenu must implement Zone 2 palette live row", overflowMenu.contains("OverflowPaletteLiveRow("))
        assertTrue("ChatOverflowMenu must implement Zone 2 side-by-side 2-pill strip", overflowMenu.contains("OverflowLivePill("))
        assertTrue("ChatOverflowMenu must route CYCLE_PALETTE via ChatTopBarMenuPolicy", overflowMenu.contains("ChatTopBarMenuAction.CYCLE_PALETTE"))
        assertTrue("ChatOverflowMenu must route CYCLE_STREAM_PACE via ChatTopBarMenuPolicy", overflowMenu.contains("ChatTopBarMenuAction.CYCLE_STREAM_PACE"))
        assertTrue("ChatOverflowMenu must route TOGGLE_EDGE_HANDLE_SIDE via ChatTopBarMenuPolicy", overflowMenu.contains("ChatTopBarMenuAction.TOGGLE_EDGE_HANDLE_SIDE"))
        assertTrue("ChatOverflowMenu must route BACK_TO_HOME via ChatTopBarMenuPolicy", overflowMenu.contains("ChatTopBarMenuAction.BACK_TO_HOME"))
        assertTrue("ChatOverflowMenu must route OUTLINE via ChatTopBarMenuPolicy", overflowMenu.contains("ChatTopBarMenuAction.OUTLINE"))
        assertTrue("ChatOverflowMenu must route RENAME_SESSION via ChatTopBarMenuPolicy", overflowMenu.contains("ChatTopBarMenuAction.RENAME_SESSION"))
        assertTrue("ChatOverflowMenu must route OPEN_SETTINGS via ChatTopBarMenuPolicy", overflowMenu.contains("ChatTopBarMenuAction.OPEN_SETTINGS"))
        assertTrue("ChatOverflowMenu must localize stream pace via streamPaceLabelRes", overflowMenu.contains("ChatTopBarMenuPolicy.streamPaceLabelRes("))
        assertFalse("ChatOverflowMenu must not leak raw streamPacePreset.label", overflowMenu.contains("streamPacePreset.label"))
        assertTrue("ChatOverflowMenu must localize edge handle pill via compactEdgeHandleSideLabelRes", overflowMenu.contains("ChatTopBarMenuPolicy.compactEdgeHandleSideLabelRes("))
        assertTrue("ChatOverflowMenu must preserve two-line SubagentRatioText", overflowMenu.contains("SubagentRatioText("))
        assertTrue("ChatOverflowMenu must preserve two-line JournalSubagentRatio", overflowMenu.contains("JournalSubagentRatio("))
        assertTrue("ChatOverflowMenu must read LocalSessionNavigationController", overflowMenu.contains("LocalSessionNavigationController.current"))
        assertFalse("ChatOverflowMenu must not use Material surfaceVariant", overflowMenu.contains("surfaceVariant"))
        assertFalse("ChatOverflowMenu must have zero $forbiddenSkinToken (including comments)", overflowMenuRaw.contains(forbiddenSkinToken))
        assertFalse("ChatOverflowMenu must never attach onDoubleClick", overflowMenu.contains("onDoubleClick"))

        for ((name, src) in listOf(
            "ArchipelagoChatTopBar.kt" to glassTopBar,
            "JournalChatTopBar.kt" to paperTopBar
        )) {
            assertTrue("$name must delegate overflow popover to ChatOverflowMenu", src.contains("ChatOverflowMenu("))
            assertTrue("$name must read LocalSessionNavigationController for long-press Back -> Home", src.contains("LocalSessionNavigationController.current"))
            assertTrue("$name must wire combinedClickable for long-press Back -> Home", src.contains("combinedClickable("))
            assertTrue("$name must invoke sessionNav.onBackToHome() on Back long-press", src.contains("sessionNav.onBackToHome()"))
            assertFalse("$name must never attach onDoubleClick (causes ~300ms tap delay)", src.contains("onDoubleClick"))
            assertTrue("$name must forward onSelectEdgeHandleSide", src.contains("onSelectEdgeHandleSide"))
            assertTrue("$name must preserve vc206 ChatTopBarMetrics", src.contains("ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_SIZE_DP"))
            assertTrue("$name must preserve vc206 AgentPresenceIndicator", src.contains("AgentPresenceIndicator("))
            assertFalse("$name must not use Material surfaceVariant", src.contains("surfaceVariant"))
            assertFalse("$name must have zero $forbiddenSkinToken", src.contains(forbiddenSkinToken))
        }
        for ((name, src) in listOf(
            "ArchipelagoChatScreen.kt" to glassChat,
            "JournalChatScreen.kt" to paperChat,
            "NativePages.kt" to nativePages,
            "NativeThemeEngine.kt" to nativeEngine,
        )) {
            assertTrue("$name must forward onSelectEdgeHandleSide", src.contains("onSelectEdgeHandleSide"))
        }

        // Verify neither top bar nor overflow menu calls onSessionMenu(false) directly alongside onCyclePalette / onCycleStreamPace
        val directDismissCycle = Regex("""onSessionMenu\s*\(\s*false\s*\)\s*[;\n\r\s]*onCycle(Palette|StreamPace)\s*\(\s*\)""")
        assertFalse("ArchipelagoChatTopBar must not close menu on cycle actions", directDismissCycle.containsMatchIn(glassTopBar))
        assertFalse("JournalChatTopBar must not close menu on cycle actions", directDismissCycle.containsMatchIn(paperTopBar))
        assertFalse("ChatOverflowMenu must not close menu on cycle actions", directDismissCycle.containsMatchIn(overflowMenu))

        // Verify both Glass and Paper subagent menu rows use two-line title + status with softWrap & tnum
        for ((name, src) in listOf(
            "SubagentRatioText.kt" to subagentText,
            "JournalTelemetryRuleBar.kt" to journalTelemetry
        )) {
            assertTrue("$name must resolve menu title separately", src.contains("SubagentRatioDisplay.resolveMenuTitle("))
            assertTrue("$name must build dedicated menu status label", src.contains("SubagentRatioDisplay.buildMenuStatusLabel("))
            assertTrue("$name must enable softWrap = true for menu status safety", src.contains("softWrap = true"))
            assertTrue("$name must apply tabular figures (tnum) in menu status", src.contains("fontFeatureSettings = \"tnum\""))
            assertFalse("$name must not use surfaceVariant", src.contains("surfaceVariant"))
        }

        // Strict Paper & shared ChatOverflowMenu 0 GlassProbe / 0 LiquidGlass isolation
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse("ChatOverflowMenu must remain strictly 0 GlassProbe / LiquidGlass", glassCall.containsMatchIn(overflowMenu))
        assertFalse("JournalChatTopBar must remain strictly 0 GlassProbe / LiquidGlass", glassCall.containsMatchIn(paperTopBar))
        assertFalse("JournalTelemetryRuleBar must remain strictly 0 GlassProbe / LiquidGlass", glassCall.containsMatchIn(journalTelemetry))

        // Runtime 0 GlassProbe check for Paper menu subagent formatting
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            val spec = SubagentRatioDisplay.resolveTextSpec(
                counts = SubagentCounts(active = 12, total = 1024),
                night = false,
                paper = true,
                ink = Color(0xFF1E1A16),
                inMenu = true
            )
            SubagentRatioDisplay.resolveMenuTitle(spec)
            SubagentRatioDisplay.buildMenuStatusLabel(spec)
            assertEquals("Paper menu subagent formatting must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }
    }

    @Test
    fun headerPermissionShieldUsesSecurityPostureSemanticsAcrossBothSkins() {
        val highPrivilegeCases = listOf(
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "full"),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "full", sandbox = "danger-full-access", approvalPolicy = "never"),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "full", "eager", "always"),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "full", "eager", "turbo")
        )
        for (spec in highPrivilegeCases) {
            assertEquals("High-privilege mode must use SHIELD_ALERT glyph", PermissionGlyphKind.SHIELD_ALERT, spec.glyph)
            assertTrue(
                "High-privilege posture must be FULL_AUTO or FULL_HIGH_RISK",
                spec.posture == PermissionPostureTone.FULL_AUTO || spec.posture == PermissionPostureTone.FULL_HIGH_RISK
            )
            for (paper in listOf(false, true)) {
                for (night in listOf(false, true)) {
                    for (palette in listOf("mint", "sky", "cream")) {
                        val tint = resolvePermissionPostureTint(spec.posture, paper, night, palette)
                        val green = if (paper) JournalPaper.pine(night) else DreamColors.presenceMint(night)
                        assertFalse(
                            "High-privilege header icon must NEVER be green (paper=$paper, night=$night, $palette)",
                            tint == green
                        )
                    }
                }
            }
        }

        val guardedCases = listOf(
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "workspace"),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "approval"),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "workspace", "sandbox", "always"),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "approval", "auto", "always")
        )
        for (spec in guardedCases) {
            assertEquals("Guarded mode must use SHIELD glyph", PermissionGlyphKind.SHIELD, spec.glyph)
        }

        val lockedCases = listOf(
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "readonly"),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "readonly", "off", "always")
        )
        for (spec in lockedCases) {
            assertEquals("Strict read-only/off mode must use LOCK glyph", PermissionGlyphKind.LOCK, spec.glyph)
            assertTrue(spec.isLocked)
        }
    }
}
