package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

/**
 * Behavioral contract tests for chat top bar overflow menu dismiss policy, port dispatch,
 * subagent count formatting, and header permission shield posture semantics.
 */
class ChatTopBarMenuPolishTest {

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
        val glass = com.lumi.agentpocket.skin.glass.GlassSkinManifest.meta
        val visited = mutableSetOf<String>()
        repeat(glass.nightPalettes.size) {
            ChatTopBarMenuPolicy.dispatchMenuAction(
                action = ChatTopBarMenuAction.CYCLE_PALETTE,
                onSessionMenu = { menuOpen = it }
            ) {
                palette = glass.nextPalette(palette, true)!!.id
            }
            assertTrue(visited.add(palette))
            assertTrue("Overflow menu must remain open after palette cycle tap #${it + 1}", menuOpen)
        }
        assertEquals(glass.nightPalettes.map { it.id }.toSet(), visited)
        assertTrue(visited.contains("star_river"))
        assertEquals("sky", palette)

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
    fun edgeSideMenuDispatchesThroughTheSamePort() {
        val intents = mutableListOf<PocketIntent>()
        var edgeHandleLeft = false
        val actions = ChatPortActions.fromDispatch { intent ->
            intents += intent
            if (intent is PocketIntent.SelectEdgeHandleSide) edgeHandleLeft = intent.left
            true
        }

        repeat(3) {
            ChatTopBarMenuPolicy.dispatchMenuAction(
                action = ChatTopBarMenuAction.TOGGLE_EDGE_HANDLE_SIDE,
                onSessionMenu = actions.shell::sessionMenu
            ) {
                actions.shell.selectEdgeHandleSide(!edgeHandleLeft)
            }
        }

        assertEquals(
            listOf(
                PocketIntent.SelectEdgeHandleSide(true),
                PocketIntent.SelectEdgeHandleSide(false),
                PocketIntent.SelectEdgeHandleSide(true)
            ),
            intents
        )
        assertTrue(edgeHandleLeft)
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
                val ink = if (paper) resolvePaperUiSkinTokens(night = night, palette = "mint").colors.inkPrimary else resolveGlassUiSkinTokens(night = night, palette = "sky").colors.inkPrimary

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
                        val green = if (paper) resolvePaperUiSkinTokens(night = night, palette = palette).colors.live else if (night) SessionDisplayStatusResolver.RunningDark else SessionDisplayStatusResolver.RunningLight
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
