package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pre-Launch Dual-Skin Visual Craft & Accessibility regression suite (P1-1 through P1-7):
 * Locks status-bar scrims, Home dock clearance & calm masthead, dark-mode dropdown legibility &
 * menu icons, Hub filter horizontal scrolling, session status reroute deduplication & Paper ink,
 * compact Home session card height & unified remaining quota polarity, Paper Night contrast,
 * 4 Paper-safe sheets, >= 44dp touch hitboxes, and fontScale-safe heightIn(min).
 */
class PreLaunchVisualCraftTest {

    private val kotlinRoot = File("src/main/kotlin/com/lumi/agentpocket")
    private val resRoot = File("src/main/res")
    private val commentRegex = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")

    private fun readCode(relPath: String): String {
        val file = File(kotlinRoot, relPath)
        assertTrue("Expected source file at ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8).replace(commentRegex, "")
    }

    private fun linearize(c: Float): Double =
        if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun relativeLuminance(color: Color): Double =
        0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun p1_1_statusBarScrimProtectsTopBandAcrossGlassHomeAndPurePaperScreens() {
        // 1. ProgressiveScrollEdgeMath + statusBarContentFadeMask + MainActivity keep top status bar 100% pure transparent
        assertEquals(0.54f, ProgressiveScrollEdgeMath.TOP_STATUS_BAND_END_FRACTION, 0.001f)
        for (night in listOf(false, true)) {
            for (blur in listOf(false, true)) {
                for (compact in listOf(false, true)) {
                    val spec = ProgressiveScrollEdgeMath.resolveTopSpec(compact = compact, night = night, hasOpticalBlur = blur)
                    assertEquals("Top scroll edge must not apply status-bar blur smear", 0f, spec.blurRadiusDp, 0.001f)
                    assertEquals("Top status bar must keep 0.0 pure transparent veil (zero black/tinted bar)", 0f, spec.peakVeilAlpha, 0.0001f)
                    assertTrue("All top stops must remain pure 0.0 transparent", spec.stopAlphas.all { it == 0f })
                }
            }
        }
        val mainActivitySrc = readCode("MainActivity.kt")
        assertTrue("MainActivity must disable system status-bar contrast scrim", mainActivitySrc.contains("isStatusBarContrastEnforced = false"))

        // 2. Liquid Glass Home & Chat apply Layer-B statusBarContentFadeMask and mount ProgressiveScrollEdgeTop below header
        val workbenchSrc = readCode("feature/workbench/PlatformWorkbenchScreen.kt")
        assertTrue("PlatformWorkbenchScreen must apply statusBarContentFadeMask to scrolling Layer B", workbenchSrc.contains("statusBarContentFadeMask("))
        val chatSrc = readCode("feature/map/ArchipelagoChatScreen.kt")
        assertTrue("ArchipelagoChatScreen must apply statusBarContentFadeMask to scrolling Layer B", chatSrc.contains("statusBarContentFadeMask("))
        val topEdgeIdx = workbenchSrc.indexOf("ProgressiveScrollEdgeTop(")
        val headerIdx = workbenchSrc.indexOf("WorkbenchTopChromeOverlay(")
        assertTrue("PlatformWorkbenchScreen must mount ProgressiveScrollEdgeTop", topEdgeIdx > 0)
        assertTrue("ProgressiveScrollEdgeTop must render below WorkbenchTopChromeOverlay", topEdgeIdx < headerIdx)

        // 3. Paper Journal directory & chat mount pure-Paper top fade masks with ZERO GlassProbe
        val glassCall = Regex("""\b(ProgressiveScrollEdge\w*|liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        for (paperRel in listOf(
            "feature/journal/JournalDirectoryScreen.kt",
            "feature/journal/JournalChatScreen.kt"
        )) {
            val src = readCode(paperRel)
            assertTrue("$paperRel must mount Brush.verticalGradient top fade mask", src.contains("Brush.verticalGradient("))
            assertTrue("$paperRel top fade mask must sample JournalPaper.page(night)", src.contains("JournalPaper.page(night)"))
            assertTrue("$paperRel top fade mask must hold solid paper through 0.65f", src.contains("0.65f to"))
            assertFalse("$paperRel must trigger ZERO GlassProbe / LiquidGlass calls", glassCall.containsMatchIn(src))
        }
    }

    @Test
    fun p1_2_homeBottomDockScrimClearanceAndCalmMastheadWithoutHealthyMsNoise() {
        val workbenchSrc = readCode("feature/workbench/PlatformWorkbenchScreen.kt")
        assertTrue("Home LazyColumn bottom padding must include navBottomDp", workbenchSrc.contains("bottom = navBottomDp + 104.dp"))
        val bottomEdgeIdx = workbenchSrc.indexOf("ProgressiveScrollEdgeBottom(")
        val bottomNavIdx = workbenchSrc.indexOf("bottomNav(Modifier.align(Alignment.BottomCenter))")
        assertTrue("PlatformWorkbenchScreen must mount ProgressiveScrollEdgeBottom", bottomEdgeIdx > 0)
        assertTrue("ProgressiveScrollEdgeBottom must render beneath bottomNav", bottomEdgeIdx < bottomNavIdx)

        val live = WorkbenchModels.FixtureScenario.LIVE
        for (healthyRtt in listOf(0L, 12L, 180L, 491L, 999L, 1_499L)) {
            assertEquals(
                "Healthy RTT ${healthyRtt}ms must stay hidden in brand capsule",
                "",
                HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = healthyRtt)
            )
        }
        assertEquals("1.5s", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 1_500L))
        assertEquals("1.8s", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 1_800L))
        assertEquals("离线", HomeHeaderMetrics.formatTinyStatus(live, offline = true, rttMs = 42L))
        assertEquals("示例", HomeHeaderMetrics.formatTinyStatus(live, offline = false, rttMs = 42L, offlineDemoMode = true))
    }

    @Test
    fun p1_3_darkDropdownMenuHighOpacityAndProjectIdeasMenuHasIcons() {
        for (palette in listOf("mint", "sky", "cream")) {
            val darkSpec = AdaptiveMenuTokens.resolve(paper = false, night = true, palette = palette)
            val minAlpha = 0xF2 / 255f - 0.001f
            assertTrue("Dark menu top opacity >= 0xF2", darkSpec.containerTopColor.alpha >= minAlpha)
            assertTrue("Dark menu mid opacity >= 0xF2", darkSpec.containerMidColor.alpha >= minAlpha)
            assertTrue("Dark menu bottom opacity >= 0xF2", darkSpec.containerBottomColor.alpha >= minAlpha)
        }

        val ideasHostSrc = readCode("feature/workbench/ideas/ProjectIdeasHost.kt")
        val chatMenuBlock = ideasHostSrc.substringAfter("internal fun ProjectIdeaChatMenu(")
        assertTrue("Capture Idea menu item must provide leadingIcon", chatMenuBlock.contains("Icons.Rounded.Edit"))
        assertTrue("Open Engineering Hub menu item must provide leadingIcon", chatMenuBlock.contains("Icons.Rounded.Build"))
        assertTrue("ProjectIdeaChatMenu must wire leadingIcon parameter", chatMenuBlock.contains("leadingIcon ="))
    }

    @Test
    fun p1_4_hubFilterRowUsesHorizontalScrollWithoutRigidWeightTruncation() {
        val hubSrc = readCode("feature/workbench/hub/HubDetailCards.kt")
        val filterBlock = hubSrc
            .substringAfter("internal fun HubFilterRow(")
            .substringBefore("internal fun HubStatusBadge(")
        assertTrue("HubFilterRow must enable horizontalScroll", filterBlock.contains("horizontalScroll(rememberScrollState())"))
        assertTrue("HubFilterRow tab text must keep softWrap = false", filterBlock.contains("softWrap = false"))
        assertFalse("HubFilterRow must not use rigid Modifier.weight(1f)", filterBlock.contains(".weight(1f)"))
    }

    @Test
    fun p1_5_quotaContextSheetDeduplicatesSameRouteUsesPaperColorsAndPlainRoundCopy() {
        fun ctx(requested: String?, actual: String?, label: String? = null) =
            WorkbenchModels.SessionContextSnapshot(
                status = WorkbenchModels.ObservationStatus.AVAILABLE,
                source = "test",
                observedAt = "2026-12-02T00:00:00Z",
                modelLabel = label,
                requestedModelId = requested,
                actualModelId = actual
            )

        // Identical normalized model variants MUST suppress duplicate "Actual Route" chip
        assertFalse(
            "Same model with case/separator diff must hide route chip",
            shouldShowContextRerouteChip("Gemini 4 Neon", ctx("gemini-4-neon", "Gemini 4 Neon", "Gemini 4 Neon"))
        )
        assertFalse(
            "Same model with effort suffix must hide route chip",
            shouldShowContextRerouteChip("Gemini 4 Neon · 高", ctx("gemini-4-neon-high", "Gemini 4 Neon", "Gemini 4 Neon · High"))
        )
        assertFalse(
            "Same model matching header display label must hide route chip",
            shouldShowContextRerouteChip("Gemini 4 Neon", ctx("MODEL_PLACEHOLDER_M26", "gemini-4-neon", null))
        )
        // Genuinely rerouted model MUST display
        assertTrue(
            "Genuinely different routed model must display route chip",
            shouldShowContextRerouteChip("Gemini 4 Neon", ctx("gemini-4-neon", "gemini-3-flash", "Gemini 4 Neon"))
        )

        val sheetSrc = readCode("feature/workbench/WorkbenchQuotaContextSheet.kt")
        assertTrue("Quota sheet must gate reroute chip with shouldShowContextRerouteChip", sheetSrc.contains("shouldShowContextRerouteChip("))
        assertTrue("Quota sheet must resolve Paper warn ink via JournalPaper.warn(night)", sheetSrc.contains("JournalPaper.warn(night)"))
        assertTrue("Quota sheet must resolve Paper danger ink via JournalPaper.margin(night)", sheetSrc.contains("JournalPaper.margin(night)"))

        val zhRound = File(resRoot, "values-zh/round_usage_strings.xml").readText(Charsets.UTF_8)
        val enRound = File(resRoot, "values/round_usage_strings.xml").readText(Charsets.UTF_8)
        assertTrue(zhRound.contains("部分统计"))
        assertTrue(zhRound.contains("未命名轮次"))
        assertTrue(zhRound.contains("部分轮次暂无用量数据"))
        assertFalse(zhRound.contains("无标题轮次"))
        assertFalse(zhRound.contains("轮次统计暂有缺口"))
        assertTrue(enRound.contains("Partial"))
        assertTrue(enRound.contains("Untitled turn"))
        assertTrue(enRound.contains("Some turns lack usage data"))
    }

    @Test
    fun p1_6_homeSessionCardScalesCompactlyAndQuotaLabelsRemainingConsistently() {
        for (paper in listOf(false, true)) {
            val hFull = resolveHomeSessionsCompactBodyHeightDp(fontScale = 1.0f, paper = paper, itemCount = 5)
            val h2 = resolveHomeSessionsCompactBodyHeightDp(fontScale = 1.0f, paper = paper, itemCount = 2)
            val h1 = resolveHomeSessionsCompactBodyHeightDp(fontScale = 1.0f, paper = paper, itemCount = 1)
            val h0 = resolveHomeSessionsCompactBodyHeightDp(fontScale = 1.0f, paper = paper, itemCount = 0)
            assertTrue("1-item card ($h1) must be strictly more compact than 5-row height ($hFull)", h1 < hFull)
            assertTrue("2-item card ($h2) must be strictly more compact than 5-row height ($hFull)", h2 < hFull)
            assertTrue("Empty card ($h0) must be strictly more compact than 5-row height ($hFull)", h0 < hFull)
            assertEquals(resolveHomeSessionsFixedBodyHeightDp(1.0f, paper, 5), hFull, 0.01f)
        }

        val widgetsSrc = readCode("feature/workbench/directory/HomeDirectoryWidgets.kt")
        assertTrue("Antigravity dual-ring legend must label remaining quota", widgetsSrc.contains("R.string.home_quota_remaining_short"))
        assertTrue("Dual-ring pool tile must show remaining caption", widgetsSrc.contains("R.string.home_quota_remaining_caption"))

        val ledgerSrc = readCode("feature/journal/directory/JournalPlatformLedger.kt")
        assertTrue("Paper ledger pool legend must label remaining quota", ledgerSrc.contains("R.string.home_quota_remaining_short"))
        assertTrue("Paper ledger pool header must show remaining caption", ledgerSrc.contains("R.string.home_quota_remaining_caption"))

        val ledgerModelsSrc = readCode("feature/journal/directory/JournalPlatformLedgerModels.kt")
        val cjkLiteral = Regex("\"[^\"\\n]*[\\u4e00-\\u9fff][^\"\\n]*\"")
        assertFalse(
            "JournalPlatformLedgerModels.kt must contain zero hardcoded Chinese string literals",
            cjkLiteral.containsMatchIn(ledgerModelsSrc)
        )
    }

    @Test
    fun p1_7_paperNightContrastFourPaperSafeSheetsTouchTargetsAndFontScaleSafety() {
        // 1. Paper Night offline CTA uses JournalPaper.onSeal(night) with high WCAG contrast
        val journalDirSrc = readCode("feature/journal/JournalDirectoryScreen.kt")
        val offlineActionsBlock = journalDirSrc.substringAfter("private fun PaperOfflineDemoEmptyActions(")
        assertTrue("Offline CTA text must use JournalPaper.onSeal(night)", offlineActionsBlock.contains("JournalPaper.onSeal(night)"))
        assertFalse("Offline CTA must not hardcode JournalPaper.page(false)", offlineActionsBlock.contains("JournalPaper.page(false)"))

        for (night in listOf(false, true)) {
            for (palette in listOf("mint", "sky", "cream")) {
                val ratio = contrastRatio(JournalPaper.onSeal(night), JournalPaper.stamp(palette, night))
                assertTrue(
                    "JournalPaper.onSeal($night) on stamp($palette, $night) contrast ($ratio) must be >= 4.5:1",
                    ratio >= 4.5
                )
            }
        }

        // 2. All 4 Paper-leaking sheets branch cleanly on tokens.paper with 0 unconditional DreamColors.glass*
        val fourSheets = listOf(
            "feature/workbench/UsageHeatmapSheet.kt",
            "core/update/AppUpdateUi.kt",
            "feature/workbench/ArchitectureViewerSheet.kt"
        )
        for (relPath in fourSheets) {
            val src = readCode(relPath)
            assertTrue("$relPath must read rememberAdaptiveSheetTokens", src.contains("rememberAdaptiveSheetTokens("))
            assertTrue("$relPath must branch on paper corners RoundedCornerShape", src.contains("RoundedCornerShape("))
            assertFalse("$relPath must not directly call DreamColors.glassCard", src.contains("DreamColors.glassCard("))
            assertFalse("$relPath must not directly call DreamColors.glassPillIdle", src.contains("DreamColors.glassPillIdle("))
            assertFalse("$relPath must not directly call DreamColors.glassInset", src.contains("DreamColors.glassInset("))
        }

        // 3. All 4 tiny touch targets upgraded to >= 44.dp hitboxes & no duplicate contentDescription on AppUpdateUi
        val pendingSrc = readCode("feature/pending/PendingInteractionCard.kt")
        val pagerBlock = pendingSrc.substringAfter("private fun PendingCardPagerPill(").substringBefore("private fun PendingCardSurface(")
        assertTrue("PendingCardPagerPill arrows must enforce >= 44.dp minimum touch target", pagerBlock.contains("minWidth = 44.dp, minHeight = 44.dp"))

        val updateSrc = readCode("core/update/AppUpdateUi.kt")
        val bannerBlock = updateSrc.substringAfter("fun AppUpdateBanner(").substringBefore("fun AppUpdateSheet(")
        assertTrue("AppUpdateBanner dismiss button must use 44.dp hitbox", bannerBlock.contains(".size(44.dp)"))
        assertFalse("AppUpdateBanner must not use old 24.dp hitbox", bannerBlock.contains(".size(24.dp)"))
        assertFalse("AppUpdateBanner must not announce duplicate closeHintCd on Icon", bannerBlock.contains("closeHintCd"))

        val journalSessionsSrc = readCode("feature/journal/directory/JournalDirectorySessions.kt")
        val updateNoticeBlock = journalSessionsSrc.substringAfter("internal fun JournalUpdateNotice(").substringBefore("internal fun JournalSectionHeader(")
        assertTrue("JournalUpdateNotice dismiss IconButton must use 44.dp hitbox", updateNoticeBlock.contains(".size(44.dp)"))
        assertFalse("JournalUpdateNotice must not use old 26.dp hitbox", updateNoticeBlock.contains(".size(26.dp)"))

        val xmlRuleSrc = readCode("feature/chat/XmlTagRuleRow.kt")
        assertTrue("XmlTagRuleRow delete button must use 44.dp hitbox", xmlRuleSrc.contains(".size(44.dp)"))
        assertFalse("XmlTagRuleRow must not use old 28.dp hitbox", xmlRuleSrc.contains(".size(28.dp)"))

        // 4. Font-scale safety: heightIn(min = ...) instead of rigid height(...) on telemetry strip pills
        val chatChromeSrc = readCode("feature/workbench/WorkbenchChatChrome.kt")
        assertTrue("WorkbenchChatChrome must use heightIn(min = pillHeight)", chatChromeSrc.contains(".heightIn(min = pillHeight)"))
        assertFalse("WorkbenchChatChrome must not rigidly lock .height(pillHeight)", chatChromeSrc.contains(".height(pillHeight)"))

        val paperRuleBarSrc = readCode("feature/journal/chat/JournalTelemetryRuleBar.kt")
        assertTrue("JournalTelemetryRuleBar must use heightIn(min = slotHeight)", paperRuleBarSrc.contains(".heightIn(min = slotHeight)"))
        assertFalse("JournalTelemetryRuleBar must not rigidly lock .height(slotHeight)", paperRuleBarSrc.contains(".height(slotHeight)"))

        // 5. Global redlines across all edited files
        val emojiPattern = Regex("[\\uD83C-\\uDBFF][\\uDC00-\\uDFFF]")
        val allTouched = listOf(
            "core/designsystem/ProgressiveScrollEdge.kt",
            "core/designsystem/AdaptiveDropdownMenu.kt",
            "core/update/AppUpdateUi.kt",
            "feature/workbench/PlatformWorkbenchScreen.kt",
            "feature/workbench/WorkbenchQuotaContextSheet.kt",
            "feature/workbench/UsageHeatmapSheet.kt",
            "feature/workbench/ArchitectureViewerSheet.kt",
            "feature/workbench/WorkbenchChatChrome.kt",
            "feature/chat/XmlTagRuleRow.kt",
            "feature/workbench/directory/WorkbenchHomeHeader.kt",
            "feature/workbench/directory/HomeRecentSessionsCard.kt",
            "feature/workbench/directory/HomeDirectoryWidgets.kt",
            "feature/workbench/directory/HomePlatformQuotaCards.kt",
            "feature/workbench/ideas/ProjectIdeasHost.kt",
            "feature/workbench/hub/HubDetailCards.kt",
            "feature/pending/PendingInteractionCard.kt",
            "feature/journal/JournalDirectoryScreen.kt",
            "feature/journal/JournalChatScreen.kt",
            "feature/journal/directory/JournalDirectorySessions.kt",
            "feature/journal/directory/JournalPlatformLedger.kt",
            "feature/journal/directory/JournalPlatformLedgerModels.kt",
            "feature/journal/chat/JournalTelemetryRuleBar.kt"
        )
        for (rel in allTouched) {
            val raw = File(kotlinRoot, rel).readText(Charsets.UTF_8)
            val code = raw.replace(commentRegex, "")
            assertFalse("$rel must not use surfaceVariant", code.contains("surfaceVariant"))
            assertFalse("$rel must not contain emoji in code", emojiPattern.containsMatchIn(code))
            if (rel.startsWith("feature/")) {
                assertFalse("$rel must not reference LocalPaperJournal.current", raw.contains("LocalPaperJournal.current"))
            }
        }
    }
}
