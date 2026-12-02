package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * ISS-114 + ISS-196: Iconified, dual-state subagent indicator across Liquid Glass (Day/Night)
 * and Paper Journal (Day/Night):
 * - Idle (`active == 0`): ultra-low presence muted cluster icon + compact total (`<icon> 128`),
 *   no `"子代理"` text noise, no `"0/"`, no grey pill box.
 * - Active (`active > 0`): live pulsing emerald dot + highlighted cluster icon + bold active ratio (`1/142`)
 *   lifted by a restrained emerald tint wash.
 */
class SubagentRatioDisplayTest {

    private fun saturation(color: Color): Float {
        val hi = max(color.red, max(color.green, color.blue))
        val lo = min(color.red, min(color.green, color.blue))
        return if (hi <= 0.0001f) 0f else (hi - lo) / hi
    }

    private fun inkFor(night: Boolean, paper: Boolean): Color =
        if (paper) JournalPaper.ink(night) else DreamColors.inkPrimary(night, "sky")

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
                assertEquals(20f, spec.iconWidthDp, 0.001f)
                assertEquals(16.5f, spec.iconHeightDp, 0.001f)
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
    fun paperJournalSubagentTokensTriggerZeroGlassProbeHits() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                val ink = JournalPaper.ink(night)
                for (counts in listOf(SubagentCounts(0, 128), SubagentCounts(3, 128))) {
                    SubagentRatioDisplay.resolveSurfaceSpec(counts, night = night, paper = true, ink = ink)
                    for (hierarchy in SubagentIconHierarchy.entries) {
                        val spec = SubagentRatioDisplay.resolveTextSpec(
                            counts = counts,
                            night = night,
                            paper = true,
                            ink = ink,
                            inMenu = false,
                            hierarchy = hierarchy
                        )
                        SubagentRatioDisplay.buildLabel(spec)
                        resolveSubagentClusterGeometry(hierarchy)
                        resolveSubagentClusterPalette(night = night, paper = true)
                        resolveSubagentLightFlow(hierarchy = hierarchy, active = counts.active > 0, phaseRadians = 1.2f)
                    }
                }
            }
            assertEquals("Paper Journal subagent tokens must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // Static source audit: SubagentRatioText & JournalTelemetryRuleBar stay free of glass/backdrop calls
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        for (relPath in listOf(
            "feature/workbench/SubagentRatioText.kt",
            "feature/journal/chat/JournalTelemetryRuleBar.kt"
        )) {
            val src = File("src/main/kotlin/com/lumi/agentpocket/$relPath").readText().replace(comments, "")
            assertFalse("$relPath must stay free of LiquidGlass / GlassProbe calls", glassCall.containsMatchIn(src))
        }
    }

    @Test
    fun primaryAndSecondaryHierarchiesUseExactF2StackedWingGeometry() {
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

        val primary = resolveSubagentClusterGeometry(SubagentIconHierarchy.PRIMARY)
        assertEquals(34f, primary.viewBoxWidth, 0.001f)
        assertEquals(28f, primary.viewBoxHeight, 0.001f)
        assertEquals(10.0f, primary.leftBack.cx, 0.001f)
        assertEquals(15.6f, primary.leftBack.cy, 0.001f)
        assertEquals(8.0f, primary.leftBack.rx, 0.001f)
        assertEquals(7.8f, primary.leftBack.ry, 0.001f)
        assertEquals(24.0f, primary.rightBack.cx, 0.001f)
        assertEquals(15.6f, primary.rightBack.cy, 0.001f)
        assertEquals(8.0f, primary.rightBack.rx, 0.001f)
        assertEquals(7.8f, primary.rightBack.ry, 0.001f)
        assertEquals(17.0f, primary.centerFront.cx, 0.001f)
        assertEquals(13.0f, primary.centerFront.cy, 0.001f)
        assertEquals(11.4f, primary.centerFront.rx, 0.001f)
        assertEquals(11.4f, primary.centerFront.ry, 0.001f)
        assertTrue("Primary center star must strictly dominate rear wings", primary.centerFront.rx > primary.leftBack.rx)
        assertEquals(primary.leftBack.rx, primary.rightBack.rx, 0.001f)

        val secondary = resolveSubagentClusterGeometry(SubagentIconHierarchy.SECONDARY)
        assertEquals(34f, secondary.viewBoxWidth, 0.001f)
        assertEquals(28f, secondary.viewBoxHeight, 0.001f)
        assertEquals(9.8f, secondary.leftBack.cx, 0.001f)
        assertEquals(14.6f, secondary.leftBack.cy, 0.001f)
        assertEquals(24.2f, secondary.rightBack.cx, 0.001f)
        assertEquals(14.6f, secondary.rightBack.cy, 0.001f)
        assertEquals(17.0f, secondary.centerFront.cx, 0.001f)
        assertEquals(13.4f, secondary.centerFront.cy, 0.001f)
        assertEquals(7.6f, secondary.leftBack.rx, 0.001f)
        assertEquals(secondary.leftBack.rx, secondary.centerFront.rx, 0.001f)
        assertEquals(secondary.leftBack.rx, secondary.rightBack.rx, 0.001f)
        assertEquals(secondary.leftBack.ry, secondary.centerFront.ry, 0.001f)
        assertEquals(secondary.leftBack.ry, secondary.rightBack.ry, 0.001f)
    }

    @Test
    fun lightFlowMaintainsStrictUnityScaleAcrossFullPhaseSweepAndMatchesPhaseContracts() {
        assertEquals(1800, SUBAGENT_LIGHT_FLOW_PERIOD_MS)

        var primaryLeftMin = Float.POSITIVE_INFINITY
        var primaryLeftMax = Float.NEGATIVE_INFINITY
        var secondaryLeftMin = Float.POSITIVE_INFINITY
        var secondaryLeftMax = Float.NEGATIVE_INFINITY

        val steps = 72
        for (i in 0..steps) {
            val phase = (2.0 * PI * i / steps).toFloat()

            for (hierarchy in SubagentIconHierarchy.entries) {
                for (active in listOf(false, true)) {
                    val flow = resolveSubagentLightFlow(hierarchy = hierarchy, active = active, phaseRadians = phase)
                    assertEquals("Left star scale must stay 1f (h=$hierarchy, active=$active, phase=$phase)", 1f, flow.left.scale, 0.0f)
                    assertEquals("Center star scale must stay 1f (h=$hierarchy, active=$active, phase=$phase)", 1f, flow.center.scale, 0.0f)
                    assertEquals("Right star scale must stay 1f (h=$hierarchy, active=$active, phase=$phase)", 1f, flow.right.scale, 0.0f)
                }
            }

            // Idle stays calm and phase-invariant
            val idlePrimary = resolveSubagentLightFlow(SubagentIconHierarchy.PRIMARY, active = false, phaseRadians = phase)
            assertEquals(0.30f, idlePrimary.left.alpha, 0.0001f)
            assertEquals(0.30f, idlePrimary.right.alpha, 0.0001f)
            assertEquals(1f, idlePrimary.center.alpha, 0.0001f)

            val idleSecondary = resolveSubagentLightFlow(SubagentIconHierarchy.SECONDARY, active = false, phaseRadians = phase)
            assertEquals(0.38f, idleSecondary.left.alpha, 0.0001f)
            assertEquals(0.38f, idleSecondary.right.alpha, 0.0001f)
            assertEquals(1f, idleSecondary.center.alpha, 0.0001f)

            // PRIMARY active: steady center star + 180° anti-phase wing breathing (0.42f..0.96f)
            val activePrimary = resolveSubagentLightFlow(SubagentIconHierarchy.PRIMARY, active = true, phaseRadians = phase)
            assertEquals(1.0f, activePrimary.center.alpha, 0.0001f)
            assertTrue(activePrimary.left.alpha in 0.419f..0.961f)
            assertTrue(activePrimary.right.alpha in 0.419f..0.961f)
            assertEquals(
                "Primary rear wings must breathe in exact 180-degree anti-phase",
                0.42f + 0.96f,
                activePrimary.left.alpha + activePrimary.right.alpha,
                0.001f
            )
            primaryLeftMin = min(primaryLeftMin, activePrimary.left.alpha)
            primaryLeftMax = max(primaryLeftMax, activePrimary.left.alpha)

            // SECONDARY active: 120° traveling ripple across all three equal stars (0.45f..1.0f)
            val activeSecondary = resolveSubagentLightFlow(SubagentIconHierarchy.SECONDARY, active = true, phaseRadians = phase)
            assertTrue(activeSecondary.left.alpha in 0.449f..1.001f)
            assertTrue(activeSecondary.center.alpha in 0.449f..1.001f)
            assertTrue(activeSecondary.right.alpha in 0.449f..1.001f)
            // Sum of three 120-degree-separated sinusoids is strictly constant (3 * 0.45 + 1.5 * 0.55 = 2.175)
            assertEquals(
                2.175f,
                activeSecondary.left.alpha + activeSecondary.center.alpha + activeSecondary.right.alpha,
                0.002f
            )
            val shifted = resolveSubagentLightFlow(
                SubagentIconHierarchy.SECONDARY,
                active = true,
                phaseRadians = (phase + (2.0 * PI / 3.0)).toFloat()
            )
            assertTrue(
                "Advancing phase by 120 degrees must propagate left wave to center",
                abs(shifted.center.alpha - activeSecondary.left.alpha) < 0.002f
            )
            secondaryLeftMin = min(secondaryLeftMin, activeSecondary.left.alpha)
            secondaryLeftMax = max(secondaryLeftMax, activeSecondary.left.alpha)
        }

        assertEquals(0.42f, primaryLeftMin, 0.005f)
        assertEquals(0.96f, primaryLeftMax, 0.005f)
        assertEquals(0.45f, secondaryLeftMin, 0.005f)
        assertEquals(1.00f, secondaryLeftMax, 0.005f)
    }

    @Test
    fun activeClusterPalettesMatchExactGlassAndPaperMineralColors() {
        val glassDay = resolveSubagentClusterPalette(night = false, paper = false)
        assertEquals(Color(0xFF0EA5E9), glassDay.left)
        assertEquals(Color(0xFF059669), glassDay.center)
        assertEquals(Color(0xFF6366F1), glassDay.right)

        val glassNight = resolveSubagentClusterPalette(night = true, paper = false)
        assertEquals(Color(0xFF38BDF8), glassNight.left)
        assertEquals(Color(0xFF6EE7B7), glassNight.center)
        assertEquals(Color(0xFF818CF8), glassNight.right)

        val paperDay = resolveSubagentClusterPalette(night = false, paper = true)
        assertEquals(Color(0xFF35628C), paperDay.left)
        assertEquals(Color(0xFF1F634F), paperDay.center)
        assertEquals(Color(0xFF5E5694), paperDay.right)

        val paperNight = resolveSubagentClusterPalette(night = true, paper = true)
        assertEquals(Color(0xFF7DAAD4), paperNight.left)
        assertEquals(Color(0xFF78C7AC), paperNight.center)
        assertEquals(Color(0xFFA198DA), paperNight.right)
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
                assertEquals(
                    6f,
                    SubagentRatioDisplay.resolveHeaderHorizontalPaddingDp(
                        hasActiveEmphasis = true,
                        isIconOnly = true,
                        paper = paper
                    ),
                    0.001f
                )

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
