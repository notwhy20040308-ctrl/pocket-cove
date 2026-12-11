package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

/**
 * Behavioral contract tests for dual-state subagent indicator labels, visibility, hierarchy, and accessibility.
 */
class SubagentRatioDisplayTest {

    private fun inkFor(night: Boolean, paper: Boolean): Color =
        if (paper) resolvePaperUiSkinTokens(night = night, palette = "mint").colors.inkPrimary else resolveGlassUiSkinTokens(night = night, palette = "sky").colors.inkPrimary

    @Test
    fun activeStateOverwhelmsLargeResidualTotalWithEmeraldClusterIconAndPulseAcrossAllSkins() {
        val counts = SubagentCounts(active = 1, total = 142)

        for (paper in listOf(false, true)) {
            for (night in listOf(false, true)) {
                val ink = inkFor(night, paper)
                val spec = SubagentRatioDisplay.resolveTextSpec(
                    counts = counts,
                    night = night,
                    paper = paper,
                    ink = ink,
                    inMenu = false
                )
                val label = SubagentRatioDisplay.buildLabel(spec)
                val surface = SubagentRatioDisplay.resolveSurfaceSpec(
                    counts = counts,
                    night = night,
                    paper = paper,
                    ink = ink
                )

                assertEquals(SubagentRatioTone.ACTIVE, spec.tone)
                assertTrue("Header active state must render custom cluster icon", spec.showIcon)
                assertTrue("Active cluster icon must be energized", spec.iconActive)
                assertFalse("ISS-239: Header active state must not duplicate green running dot", spec.showPulseDot)
                assertEquals("1/142", label.text)
                assertFalse("Header active label must not carry verbose '子代理' text", label.text.contains("子代理"))

                // Active count must strictly overpower residual /142 in font size, weight, and alpha
                assertTrue(
                    "Active font size (${spec.activeFontSizeSp}) must strictly exceed total (${spec.totalFontSizeSp})",
                    spec.activeFontSizeSp >= spec.totalFontSizeSp + 2.0f
                )
                assertTrue(
                    "Active font weight (${spec.activeFontWeight.weight}) must strictly exceed total (${spec.totalFontWeight.weight})",
                    spec.activeFontWeight.weight > spec.totalFontWeight.weight
                )
                assertEquals(FontWeight.ExtraBold, spec.activeFontWeight)
                assertEquals(FontWeight.Normal, spec.totalFontWeight)
                assertEquals(1.0f, spec.activeColor.alpha, 0.001f)
                assertTrue(
                    "Historical total alpha (${spec.totalColor.alpha}) must recede quietly (<= 0.52f)",
                    spec.totalColor.alpha in 0.44f..0.52f
                )
                assertEquals(
                    "ISS-239: Active count must use neutral primary ink hierarchy (paper=$paper, night=$night)",
                    ink.copy(alpha = 1f),
                    spec.activeColor
                )
                assertEquals(spec.activeColor, spec.iconColor)
                assertFalse("ISS-239: Active state must not draw a green pulse dot halo", spec.showDotHalo)
                assertEquals(0f, spec.dotCoreDp, 0.001f)
                assertEquals(0f, spec.dotHaloDp, 0.001f)

                // ISS-239: Active container stays fill-free and border-free across Glass and Paper
                assertTrue(surface.hasActiveEmphasis)
                assertEquals(SubagentRatioTone.ACTIVE, surface.tone)
                assertEquals(Color.Transparent, surface.containerFill)
                assertEquals(Color.Transparent, surface.borderColor)
                assertEquals(0f, surface.borderWidthDp, 0.001f)

                // AnnotatedString spans match the exact token hierarchy
                val activeSpan = label.spanStyles.first {
                    label.text.substring(it.start, it.end) == "1"
                }
                val totalSpan = label.spanStyles.first {
                    label.text.substring(it.start, it.end) == "/142"
                }
                assertTrue(activeSpan.item.fontSize.value > totalSpan.item.fontSize.value)
                assertTrue(activeSpan.item.fontWeight!!.weight > totalSpan.item.fontWeight!!.weight)
                assertTrue(activeSpan.item.color.alpha > totalSpan.item.color.alpha + 0.45f)
            }
        }
    }

    @Test
    fun idleStateUsesQuietIconAndCompactTotalWithoutPrefixOrContainerBox() {
        val counts = SubagentCounts(active = 0, total = 128)

        for (paper in listOf(false, true)) {
            for (night in listOf(false, true)) {
                val ink = inkFor(night, paper)
                val idleSpec = SubagentRatioDisplay.resolveTextSpec(
                    counts = counts,
                    night = night,
                    paper = paper,
                    ink = ink,
                    inMenu = false
                )
                val activeSpec = SubagentRatioDisplay.resolveTextSpec(
                    counts = SubagentCounts(active = 2, total = 128),
                    night = night,
                    paper = paper,
                    ink = ink,
                    inMenu = false
                )
                val surface = SubagentRatioDisplay.resolveSurfaceSpec(
                    counts = counts,
                    night = night,
                    paper = paper,
                    ink = ink
                )
                val idleLabel = SubagentRatioDisplay.buildLabel(idleSpec).text

                assertEquals(SubagentRatioTone.IDLE, idleSpec.tone)
                assertTrue("Header idle state must show cluster icon", idleSpec.showIcon)
                assertFalse("Idle cluster icon must stay un-energized", idleSpec.iconActive)
                assertFalse("Idle state must not show live pulse dot", idleSpec.showPulseDot)
                assertFalse("Idle dot must not draw an active halo", idleSpec.showDotHalo)
                assertEquals("128", idleLabel)
                assertFalse("Idle header must remove dry '子代理' text", idleLabel.contains("子代理"))
                assertFalse("Idle header must drop redundant '0/' prefix", idleLabel.contains("0/"))
                assertTrue("Idle label size must stay calmer than live active count", idleSpec.totalFontSizeSp < activeSpec.activeFontSizeSp)
                assertTrue("Idle label weight must stay calmer than live active state", idleSpec.totalFontWeight.weight < activeSpec.activeFontWeight.weight)

                // Idle icon stays calmer in opacity/hierarchy than active full-strength ink
                assertTrue(
                    "Idle icon must stay calmer than active icon (paper=$paper, night=$night)",
                    idleSpec.iconColor != activeSpec.iconColor && idleSpec.iconColor.alpha < activeSpec.iconColor.alpha
                )

                // Completely frameless & fill-free in BOTH Liquid Glass and Paper Journal
                assertFalse(surface.hasActiveEmphasis)
                assertEquals(SubagentRatioTone.IDLE, surface.tone)
                assertEquals(0f, surface.borderWidthDp, 0.001f)
                assertEquals(Color.Transparent, surface.containerFill)
            }
        }
    }

    @Test
    fun menuFormattingAndAccessibilityDescriptionsPreserveFullActiveAndTotalSemantics() {
        val activeCounts = SubagentCounts(active = 2, total = 128)
        val idleCounts = SubagentCounts(active = 0, total = 128)

        for (night in listOf(false, true)) {
            val ink = inkFor(night, paper = false)
            val menuActiveSpec = SubagentRatioDisplay.resolveTextSpec(activeCounts, night, paper = false, ink = ink, inMenu = true)
            val menuActiveLabel = SubagentRatioDisplay.buildLabel(menuActiveSpec)
            assertFalse("Menu item already has its own leading icon", menuActiveSpec.showIcon)
            assertEquals("内部子代理 · 2 活跃 / 共 128", menuActiveLabel.text)
            assertTrue(menuActiveSpec.activeFontSizeSp > menuActiveSpec.totalFontSizeSp)
            assertTrue(menuActiveSpec.activeFontWeight.weight > menuActiveSpec.totalFontWeight.weight)
            assertTrue(menuActiveSpec.activeColor.alpha > menuActiveSpec.totalColor.alpha + 0.40f)
            assertEquals("子代理，运行中 2 个，共 128 个，打开执行看板", menuActiveSpec.contentDescription)

            val menuIdleSpec = SubagentRatioDisplay.resolveTextSpec(idleCounts, night, paper = false, ink = ink, inMenu = true)
            val menuIdleLabel = SubagentRatioDisplay.buildLabel(menuIdleSpec)
            assertFalse("Menu item already has its own leading icon", menuIdleSpec.showIcon)
            assertEquals("内部子代理 · 空闲 · 共 128", menuIdleLabel.text)
            assertEquals(SubagentRatioTone.IDLE, menuIdleSpec.tone)
            assertTrue(menuIdleSpec.activeColor.alpha <= 0.65f)
            assertEquals("子代理，当前空闲，共 128 个，打开执行看板", menuIdleSpec.contentDescription)
        }
    }

    @Test
    fun primaryAndSecondaryHierarchiesResolveFromSessionKindAndParent() {
        assertEquals(SubagentIconHierarchy.PRIMARY, resolveSubagentIconHierarchy(isSecondarySession = false))
        assertEquals(SubagentIconHierarchy.SECONDARY, resolveSubagentIconHierarchy(isSecondarySession = true))

        val baseSession = PocketModels.SessionItem().apply {
            id = "sess-main"
            sessionKind = "primary"
        }.forTheme()
        assertEquals(SubagentIconHierarchy.PRIMARY, resolveSubagentIconHierarchy(baseSession))
        assertEquals(
            SubagentIconHierarchy.SECONDARY,
            resolveSubagentIconHierarchy(baseSession.copy(sessionKind = "subagent"))
        )
        assertEquals(
            SubagentIconHierarchy.SECONDARY,
            resolveSubagentIconHierarchy(baseSession.copy(parentSessionId = "parent-1"))
        )
    }

    @Test
    fun leafSecondarySessionAlwaysShowsEqualStarburstBadgeInRunningAndIdleStates() {
        val leafCounts = SubagentCounts(active = 0, total = 0)
        assertTrue(shouldShowSubagentTopBadge(leafCounts, isSecondarySession = true))
        assertFalse(shouldShowSubagentTopBadge(leafCounts, isSecondarySession = false))

        for (paper in listOf(false, true)) {
            for (night in listOf(false, true)) {
                val ink = inkFor(night, paper)

                val runningSpec = SubagentRatioDisplay.resolveTextSpec(
                    counts = leafCounts,
                    night = night,
                    paper = paper,
                    ink = ink,
                    inMenu = false,
                    hierarchy = SubagentIconHierarchy.SECONDARY,
                    secondarySessionRunning = true
                )
                val runningSurface = SubagentRatioDisplay.resolveSurfaceSpec(
                    counts = leafCounts,
                    night = night,
                    paper = paper,
                    ink = ink,
                    secondarySessionRunning = true
                )
                assertEquals(SubagentRatioTone.ACTIVE, runningSpec.tone)
                assertEquals(SubagentIconHierarchy.SECONDARY, runningSpec.hierarchy)
                assertTrue(runningSpec.showIcon)
                assertTrue(runningSpec.iconActive)
                assertFalse("ISS-239: Leaf running badge must not show redundant green dot", runningSpec.showPulseDot)
                assertEquals("", SubagentRatioDisplay.buildLabel(runningSpec).text)
                assertFalse(SubagentRatioDisplay.buildLabel(runningSpec).text.contains("子窗"))
                assertEquals("子代理运行中", runningSpec.contentDescription)
                assertTrue(runningSurface.hasActiveEmphasis)
                assertEquals(Color.Transparent, runningSurface.containerFill)

                val idleSpec = SubagentRatioDisplay.resolveTextSpec(
                    counts = leafCounts,
                    night = night,
                    paper = paper,
                    ink = ink,
                    inMenu = false,
                    hierarchy = SubagentIconHierarchy.SECONDARY,
                    secondarySessionRunning = false
                )
                val idleSurface = SubagentRatioDisplay.resolveSurfaceSpec(
                    counts = leafCounts,
                    night = night,
                    paper = paper,
                    ink = ink,
                    secondarySessionRunning = false
                )
                assertEquals(SubagentRatioTone.IDLE, idleSpec.tone)
                assertEquals(SubagentIconHierarchy.SECONDARY, idleSpec.hierarchy)
                assertTrue(idleSpec.showIcon)
                assertFalse(idleSpec.iconActive)
                assertFalse(idleSpec.showPulseDot)
                assertEquals("", SubagentRatioDisplay.buildLabel(idleSpec).text)
                assertFalse(SubagentRatioDisplay.buildLabel(idleSpec).text.contains("子窗"))
                assertEquals("子代理会话", idleSpec.contentDescription)
                assertFalse(idleSurface.hasActiveEmphasis)
                assertEquals(Color.Transparent, idleSurface.containerFill)

                // Menu items still retain full readable status text
                val menuRunningSpec = SubagentRatioDisplay.resolveTextSpec(
                    counts = leafCounts,
                    night = night,
                    paper = paper,
                    ink = ink,
                    inMenu = true,
                    hierarchy = SubagentIconHierarchy.SECONDARY,
                    secondarySessionRunning = true
                )
                assertEquals("子代理状态 · 运行中", SubagentRatioDisplay.buildLabel(menuRunningSpec).text)
            }
        }
    }
}
