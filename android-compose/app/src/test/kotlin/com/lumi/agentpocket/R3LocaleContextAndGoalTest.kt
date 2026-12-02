package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.core.theme.AppLanguage
import com.lumi.agentpocket.core.theme.AppLanguageStore
import java.io.File
import java.util.Locale
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Comprehensive unit & contract tests for R3 Android deliverables:
 * - ISS-276: Runtime locale engine (`AppLanguageStore`, Android 13+ Per-App Locale preservation,
 *   `LocaleManager.applicationLocales` sync, `createConfigurationContext` wrapper, manifest `configChanges`)
 * - ISS-277: 2D turn-by-turn context growth bar math, hit-testing, dual-skin palette, and 100% i18n
 * - IDEA-030: Dedicated collapsible `/goal` `GoalTaskStatusCard` state model, zero-duplicate bar
 *   suppression, and dual-skin Paper 0-GlassProbe redlines
 */
class R3LocaleContextAndGoalTest {

    private val mainRoot: File by lazy {
        File("src/main").let { if (it.isDirectory) it else File("app/src/main") }
    }

    private fun readKotlin(relPath: String): String {
        val file = File(mainRoot, "kotlin/com/lumi/agentpocket/$relPath")
        assertTrue("Expected Kotlin source at ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")

    // ── ISS-276: Locale Engine & Per-App Locale Preservation ─────────────────────────────────

    @Test
    fun appLanguageStorePreservesPerAppLocaleAndResolvesDistinctEnZhConfigurations() {
        // Explicit EN and ZH always produce distinct canonical locale tags
        assertEquals(
            listOf("en-US"),
            AppLanguageStore.resolveEffectiveLocaleTags(
                language = AppLanguage.EN,
                perAppLocaleTags = listOf("zh-CN"),
                systemLocaleTags = listOf("zh-CN"),
                fallbackTag = "zh-CN"
            )
        )
        assertEquals(
            listOf("zh-CN"),
            AppLanguageStore.resolveEffectiveLocaleTags(
                language = AppLanguage.ZH,
                perAppLocaleTags = listOf("en-US"),
                systemLocaleTags = listOf("en-US"),
                fallbackTag = "en-US"
            )
        )

        // SYSTEM must honor non-empty Android 13+ Per-App Language instead of clobbering with global OS locale
        assertEquals(
            listOf("en-US"),
            AppLanguageStore.resolveEffectiveLocaleTags(
                language = AppLanguage.SYSTEM,
                perAppLocaleTags = listOf("en-US"),
                systemLocaleTags = listOf("zh-CN"),
                fallbackTag = "zh-CN"
            )
        )

        // SYSTEM falls back to global OS locales when Per-App Language is empty
        assertEquals(
            listOf("zh-CN", "en-US"),
            AppLanguageStore.resolveEffectiveLocaleTags(
                language = AppLanguage.SYSTEM,
                perAppLocaleTags = emptyList(),
                systemLocaleTags = listOf("zh-CN", "en-US"),
                fallbackTag = "fr-FR"
            )
        )

        // SYSTEM falls back to fallback tag when both Per-App and OS locales are empty
        assertEquals(
            listOf("ja-JP"),
            AppLanguageStore.resolveEffectiveLocaleTags(
                language = AppLanguage.SYSTEM,
                perAppLocaleTags = emptyList(),
                systemLocaleTags = emptyList(),
                fallbackTag = "ja-JP"
            )
        )

        // Resolved Locale objects for EN vs ZH must be distinct
        val enLocale = AppLanguageStore.resolveTargetLocale(AppLanguage.EN, Locale.SIMPLIFIED_CHINESE)
        val zhLocale = AppLanguageStore.resolveTargetLocale(AppLanguage.ZH, Locale.US)
        assertEquals("en", enLocale.language)
        assertEquals("US", enLocale.country)
        assertEquals("zh", zhLocale.language)
        assertEquals("CN", zhLocale.country)
        assertNotEquals(enLocale, zhLocale)
    }

    @Test
    fun localeEngineUsesCreateConfigurationContextSyncsLocaleManagerAndDeclaresManifestConfigChanges() {
        val appLangSrc = stripComments(readKotlin("core/theme/AppLanguage.kt"))
        assertTrue(
            "AppLanguage.kt must read Android 13+ LocaleManager.applicationLocales",
            appLangSrc.contains("LocaleManager::class.java") && appLangSrc.contains("applicationLocales")
        )
        assertTrue(
            "AppLanguage.kt must sync EN -> en-US, ZH -> zh-CN, SYSTEM -> empty LocaleList",
            appLangSrc.contains("""LocaleList.forLanguageTags("en-US")""") &&
                appLangSrc.contains("""LocaleList.forLanguageTags("zh-CN")""") &&
                appLangSrc.contains("LocaleList.getEmptyLocaleList()")
        )
        assertTrue(
            "LocaleManager sync must guard against redundant config churn via equality check",
            appLangSrc.contains("localeManager.applicationLocales != desired")
        )
        assertTrue(
            "createLocalizedContext must use base.createConfigurationContext(overrideConfig) + LocalizedActivityContextWrapper",
            appLangSrc.contains("base.createConfigurationContext(overrideConfig)") &&
                appLangSrc.contains("class LocalizedActivityContextWrapper") &&
                appLangSrc.contains("override fun getResources(): Resources = configContext.resources") &&
                appLangSrc.contains("override fun getAssets(): AssetManager = configContext.assets")
        )
        assertFalse(
            "createLocalizedContext must NOT rely on Xiaomi/HyperOS stale ContextThemeWrapper.applyOverrideConfiguration",
            appLangSrc.contains("applyOverrideConfiguration")
        )

        val mainSrc = stripComments(readKotlin("MainActivity.kt"))
        assertTrue(
            "MainActivity must delegate language selection to AppLanguageStore.selectLanguage and observe languageFlow",
            mainSrc.contains("AppLanguageStore.selectLanguage(this@MainActivity, lang)") &&
                mainSrc.contains("AppLanguageStore.languageFlow.collectAsStateWithLifecycle()")
        )
        assertTrue(
            "MainActivity must reconcile platform locale on ON_RESUME and onConfigurationChanged",
            mainSrc.contains("AppLanguageStore.refreshFromPlatform(this@MainActivity)") &&
                mainSrc.contains("override fun onConfigurationChanged")
        )
        assertTrue(
            "AppLanguageStore must use locale-only delta Configuration() and applicationContext-backed cache",
            appLangSrc.contains("Configuration().apply") &&
                appLangSrc.contains("context.applicationContext") &&
                appLangSrc.contains("val languageFlow: StateFlow<AppLanguage>")
        )

        val manifest = File(mainRoot, "AndroidManifest.xml").readText(Charsets.UTF_8)
        assertTrue(
            "MainActivity android:configChanges must declare locale|layoutDirection for seamless in-place LocaleManager sync",
            manifest.contains("locale") && manifest.contains("layoutDirection")
        )

        val themeMountSrc = stripComments(readKotlin("ui/themehost/ThemeMount.kt"))
        assertTrue(
            "ThemeMount isolated ComposeView must re-provide ProvideAppLanguageLocals from LocalAppLanguageContext so Home/Chat/Hub switch live",
            themeMountSrc.contains("LocalAppLanguageContext.current") &&
                themeMountSrc.contains("ProvideAppLanguageLocals(")
        )

        val skinGallerySrc = stripComments(readKotlin("feature/workbench/ThemeSkinGallery.kt"))
        assertTrue(
            "ThemeSkinGallery must localize Liquid Glass & Paper Journal skin titles via stringResource",
            skinGallerySrc.contains("R.string.skin_liquid_glass_title") &&
                skinGallerySrc.contains("R.string.skin_paper_journal_title")
        )
    }

    @Test
    fun api33PerAppLocalePrecedenceNeverOverwritesSystemChangesWithStalePref() {
        // 1. After one-time legacy migration, Android 13+ System Per-App Language (zh-CN) wins over stale stored EN
        assertEquals(
            AppLanguage.ZH,
            AppLanguageStore.resolveAuthoritativeLanguage(
                isApi33Plus = true,
                perAppLocaleTags = listOf("zh-CN"),
                storedLanguage = AppLanguage.EN,
                legacyMigrated = true
            )
        )
        // 2. Clearing Per-App Language to System Default in Android Settings yields SYSTEM even if stale pref was EN
        assertEquals(
            AppLanguage.SYSTEM,
            AppLanguageStore.resolveAuthoritativeLanguage(
                isApi33Plus = true,
                perAppLocaleTags = emptyList(),
                storedLanguage = AppLanguage.EN,
                legacyMigrated = true
            )
        )
        // 3. Before one-time migration completes, empty Per-App Language migrates legacy stored EN once
        assertEquals(
            AppLanguage.EN,
            AppLanguageStore.resolveAuthoritativeLanguage(
                isApi33Plus = true,
                perAppLocaleTags = emptyList(),
                storedLanguage = AppLanguage.EN,
                legacyMigrated = false
            )
        )
        // 4. Non-EN/ZH Per-App Language maps to SYSTEM so resolveEffectiveLocaleTags preserves it verbatim
        assertEquals(
            AppLanguage.SYSTEM,
            AppLanguageStore.resolveAuthoritativeLanguage(
                isApi33Plus = true,
                perAppLocaleTags = listOf("ja-JP"),
                storedLanguage = AppLanguage.EN,
                legacyMigrated = true
            )
        )
        // 5. On API < 33, stored preference remains authoritative
        assertEquals(
            AppLanguage.EN,
            AppLanguageStore.resolveAuthoritativeLanguage(
                isApi33Plus = false,
                perAppLocaleTags = listOf("zh-CN"),
                storedLanguage = AppLanguage.EN,
                legacyMigrated = true
            )
        )
    }

    // ── ISS-277: 2D Turn-by-Turn Context Bar Math, Hit-Testing & Dual-Skin Palette ───────────

    @Test
    fun twoDimensionalTurnBarComputesProportionalMinClampedSlicesAndCategoryRatios() {
        // Gateway delivers reverse chronological order (T3, T2, T1)
        val rounds = listOf(
            UsageRound(
                epochId = "e1",
                turnId = "t3",
                ordinal = 3,
                metrics = mapOf(
                    "userTokens" to RoundMetric(10_000L, "measured"),
                    "intermediateTokens" to RoundMetric(30_000L, "measured"),
                    "outputTokens" to RoundMetric(60_000L, "measured")
                )
            ),
            UsageRound(
                epochId = "e1",
                turnId = "t2",
                ordinal = 2,
                metrics = mapOf(
                    "userTokens" to RoundMetric(100L, "measured"),
                    "toolTokens" to RoundMetric(200L, "measured"),
                    "finalTokens" to RoundMetric(100L, "measured")
                )
            ),
            UsageRound(
                epochId = "e1",
                turnId = "t1",
                ordinal = 1,
                metrics = mapOf(
                    "userTokens" to RoundMetric(5_000L, "measured"),
                    "intermediateTokens" to RoundMetric(5_000L, "measured"),
                    "outputTokens" to RoundMetric(10_000L, "measured")
                )
            )
        )

        val slices = computeRoundContext2DBarSlices(rounds, minSliceFraction = 0.06f)
        assertEquals(3, slices.size)

        // Chronological left-to-right order: T1 -> T2 -> T3
        assertEquals(listOf(1, 2, 3), slices.map { it.ordinal })
        assertEquals(listOf(false, true, false), slices.map { it.isOddTurn })

        // Widths are finite, strictly positive, respect minimum visible floor, and sum to 1.0
        val totalWidth = slices.sumOf { it.widthFraction.toDouble() }
        assertEquals(1.0, totalWidth, 0.0005)
        for (slice in slices) {
            assertFalse(slice.widthFraction.isNaN())
            assertFalse(slice.startFraction.isNaN())
            assertTrue("Width must be positive", slice.widthFraction > 0f)
            assertTrue("Tiny turn T2 must meet minimum visible slice floor", slice.widthFraction >= 0.059f)
            assertTrue(slice.hasMeasuredData)
        }
        // Largest turn (T3) stays wider than T1, which stays wider than tiny T2
        assertTrue(slices[2].widthFraction > slices[0].widthFraction)
        assertTrue(slices[0].widthFraction > slices[1].widthFraction)

        // Category ratios within each turn sum strictly to 1.0
        val t3 = slices[2].shares
        assertEquals(0.10f, t3.userFraction, 0.001f)
        assertEquals(0.30f, t3.writeFraction, 0.001f)
        assertEquals(0.60f, t3.outputFraction, 0.001f)
        assertEquals(1.0f, t3.userFraction + t3.writeFraction + t3.outputFraction, 0.001f)

        // Fallback aggregation (toolTokens + finalTokens) works when intermediateTokens/outputTokens absent
        val t2 = slices[1].shares
        assertEquals(100L, t2.userTokens)
        assertEquals(200L, t2.writeTokens)
        assertEquals(100L, t2.outputTokens)
        assertEquals(0.50f, t2.writeFraction, 0.001f)

        // Hit-testing maps start/middle/end accurately and safely rejects NaN
        assertEquals(1, hitTestRoundContext2DBar(slices, 0.01f)?.ordinal)
        assertEquals(2, hitTestRoundContext2DBar(slices, slices[1].startFraction + slices[1].widthFraction * 0.5f)?.ordinal)
        assertEquals(3, hitTestRoundContext2DBar(slices, 0.99f)?.ordinal)
        assertNull(hitTestRoundContext2DBar(slices, Float.NaN))
    }

    @Test
    fun twoDimensionalTurnBarHandlesEmptyZeroAndPartialTurnsWithoutNaNAndSeparatesEvenOddColors() {
        assertTrue(computeRoundContext2DBarSlices(emptyList()).isEmpty())

        // All-unknown / zero-token turns distribute equally with zero NaN
        val emptyRounds = listOf(
            UsageRound("e1", "t2", 2, metrics = mapOf("outputTokens" to RoundMetric(null, "unknown"))),
            UsageRound("e1", "t1", 1, metrics = mapOf("userTokens" to RoundMetric(0L, "measured")))
        )
        val zeroSlices = computeRoundContext2DBarSlices(emptyRounds)
        assertEquals(2, zeroSlices.size)
        assertEquals(0.5f, zeroSlices[0].widthFraction, 0.001f)
        assertEquals(0.5f, zeroSlices[1].widthFraction, 0.001f)
        assertFalse(zeroSlices[0].hasMeasuredData)
        assertEquals(0f, zeroSlices[0].shares.userFraction, 0.0001f)

        // Dual-skin palette: distinct colors per category AND distinct subtle shift between even & odd turns
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (paper in listOf(false, true)) {
                for (night in listOf(false, true)) {
                    val pal = resolveRoundContextBarPalette(paper = paper, night = night)
                    assertNotEquals(pal.userEven, pal.writeEven)
                    assertNotEquals(pal.writeEven, pal.outputEven)
                    assertNotEquals(pal.userEven, pal.outputEven)
                    assertNotEquals("Even and odd turns must differ subtly for User", pal.userEven, pal.userOdd)
                    assertNotEquals("Even and odd turns must differ subtly for Write", pal.writeEven, pal.writeOdd)
                    assertNotEquals("Even and odd turns must differ subtly for Output", pal.outputEven, pal.outputOdd)
                }
            }
            assertEquals("RoundContextBarPalette resolver must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // Touched telemetry files have zero hardcoded Chinese string literals & zero LocalPaperJournal.current
        val cjkLiteral = Regex("\"[^\"\\n]*[\\u4e00-\\u9fff][^\"\\n]*\"")
        for (rel in listOf(
            "feature/workbench/telemetry/RoundContext2DBar.kt",
            "feature/workbench/telemetry/SessionRoundUsageTab.kt",
            "feature/workbench/telemetry/SessionTelemetryContextTab.kt"
        )) {
            val clean = stripComments(readKotlin(rel))
            assertFalse("$rel must have 0 hardcoded Chinese string literals", cjkLiteral.containsMatchIn(clean))
            assertFalse("$rel must have 0 LocalPaperJournal.current", clean.contains("LocalPaperJournal.current"))
            assertFalse("$rel must have 0 surfaceVariant", clean.contains("surfaceVariant"))
        }
    }

    // ── IDEA-030: Dedicated Collapsible /goal Long-Task Status Component ─────────────────────

    @Test
    fun goalTaskStatusCardStateSuppressesDuplicateBarsAndSupportsReceiptAndRunningGoal() {
        val goalIntent = SlashIntent(
            sid = "antigravity:s1",
            name = "goal",
            body = JSONObject().put("operationId", "op-g1")
        )
        val activeReceipt = SlashReceipt(goalIntent, "running", SlashReceipt.Mode.ACCEPTED, accepted = true)
        val busyReceipt = SlashReceipt(goalIntent, "starting", SlashReceipt.Mode.BUSY)

        // 1. Active via /goal receipt even before runProgress arrives -> active & suppresses duplicate strip + progress bar
        val fromReceipt = resolveGoalTaskCardState(
            sessionId = "antigravity:s1",
            chatStatus = "idle",
            sessionStatus = "idle",
            streamCursorNotice = StreamCursorNoticeKind.NONE,
            runProgress = null,
            planSteps = emptyList(),
            receiptGroups = listOf(listOf(busyReceipt))
        )
        assertTrue(fromReceipt.active)
        assertTrue(fromReceipt.submitting)
        assertTrue(fromReceipt.suppressSeparateGoalStrip)
        assertTrue(fromReceipt.suppressStreamingProgressBar)

        // 2. Active via running runProgress.goal -> steps progress, subagents merged, zero duplicate bars
        val runningSnap = RunProgressModels.RunProgressSnapshot(
            status = "running",
            phase = "implementing",
            focus = "Wire 2D turn bar",
            goal = RunProgressModels.RunGoal(
                title = "Ship R3 Android bundle",
                detail = "Locale engine + 2D context bar + collapsible goal card",
                mode = "long_goal"
            ),
            steps = listOf(
                RunProgressModels.RunStepItem("1", "Locale fix", "done"),
                RunProgressModels.RunStepItem("2", "2D bar", "in_progress"),
                RunProgressModels.RunStepItem("3", "Tests", "pending")
            ),
            subagents = listOf(
                RunProgressModels.RunSubagentItem("sub-1", "Verifier", "running")
            )
        )
        val fromProgress = resolveGoalTaskCardState(
            sessionId = "antigravity:s2",
            chatStatus = "running",
            sessionStatus = "running",
            streamCursorNotice = StreamCursorNoticeKind.NONE,
            runProgress = runningSnap,
            planSteps = emptyList(),
            receiptGroups = listOf(listOf(activeReceipt)),
            sessionSubagentCounts = SubagentCounts(active = 2, total = 4)
        )
        assertTrue(fromProgress.active)
        assertFalse(fromProgress.submitting)
        assertTrue(fromProgress.isRunning)
        assertEquals("Ship R3 Android bundle", fromProgress.goalTitle)
        assertEquals("Ship R3 Android bundle", fromProgress.collapsedHeadline)
        assertEquals(1, fromProgress.doneSteps)
        assertEquals(3, fromProgress.totalSteps)
        assertEquals(1f / 3f, fromProgress.stepProgressFraction!!, 0.001f)
        assertEquals(2, fromProgress.activeSubagentCount)
        assertTrue(fromProgress.suppressSeparateGoalStrip)
        assertTrue(fromProgress.suppressStreamingProgressBar)

        // 3. Urgent pendingApproval allows StreamingProgressBar to surface approval alert without hiding GoalTaskStatusCard
        val withApproval = resolveGoalTaskCardState(
            sessionId = "antigravity:s2",
            chatStatus = "running",
            sessionStatus = "running",
            streamCursorNotice = StreamCursorNoticeKind.NONE,
            runProgress = runningSnap.copy(
                pendingApproval = RunProgressModels.PendingApproval(title = "Approve shell command")
            ),
            planSteps = emptyList(),
            receiptGroups = emptyList()
        )
        assertTrue(withApproval.active)
        assertTrue(withApproval.suppressSeparateGoalStrip)
        assertFalse(withApproval.suppressStreamingProgressBar)

        // 4. Typed StreamCursorNoticeKind unsuppresses StreamingProgressBar in English with zero Chinese strings
        for (notice in listOf(
            StreamCursorNoticeKind.RECONNECTING,
            StreamCursorNoticeKind.CURSOR_RESET,
            StreamCursorNoticeKind.EVENT_SOURCE_CHANGED,
            StreamCursorNoticeKind.MANUAL_REFRESH_REQUIRED,
            StreamCursorNoticeKind.STREAM_ERROR
        )) {
            val withNotice = resolveGoalTaskCardState(
                sessionId = "antigravity:s2",
                chatStatus = "running",
                sessionStatus = "running",
                streamCursorNotice = notice,
                runProgress = runningSnap,
                planSteps = emptyList(),
                receiptGroups = emptyList()
            )
            assertTrue("Goal card stays active for $notice", withNotice.active)
            assertFalse("StreamingProgressBar must unsuppress for $notice", withNotice.suppressStreamingProgressBar)
        }

        // 5. Idle session with completed goal and no active receipt -> short-circuits cleanly to inactive
        val inactive = resolveGoalTaskCardState(
            sessionId = "antigravity:s2",
            chatStatus = "idle",
            sessionStatus = "idle",
            streamCursorNotice = StreamCursorNoticeKind.NONE,
            runProgress = runningSnap.copy(
                status = "completed",
                goal = runningSnap.goal?.copy(status = "completed")
            ),
            planSteps = emptyList(),
            receiptGroups = emptyList()
        )
        assertFalse(inactive.active)
        assertFalse(inactive.suppressSeparateGoalStrip)
        assertFalse(inactive.suppressStreamingProgressBar)
    }

    @Test
    fun twoDimensionalBarSeparatesEpochsPreservesOrdinalParityHonestBasisAndScrollAnchorKeys() {
        // Two compaction epochs (e2 current with T2, T1; e1 earlier with T3, T2, T1)
        val multiEpoch = listOf(
            UsageRound("e2", "t2", 2, metrics = mapOf("userTokens" to RoundMetric(2_000L, "measured"))),
            UsageRound("e2", "t1", 1, metrics = mapOf("userTokens" to RoundMetric(1_000L, "measured"), "outputTokens" to RoundMetric(null, "unknown"))),
            UsageRound("e1", "t3", 3, metrics = mapOf("userTokens" to RoundMetric(3_000L, "measured"))),
            UsageRound("e1", "t2", 2, metrics = mapOf("userTokens" to RoundMetric(2_000L, "measured"))),
            UsageRound("e1", "t1", 1, metrics = mapOf("userTokens" to RoundMetric(1_000L, "measured")))
        )
        val groups = groupRoundsByEpoch(multiEpoch)
        assertEquals(listOf("e2", "e1"), groups.map { it.epochId })
        assertTrue(groups[0].isCurrentEpoch)
        assertFalse(groups[1].isCurrentEpoch)

        // Default 2D bar scopes strictly to current epoch e2 (never mixes two "Turn 1"s)
        val currentSlices = computeRoundContext2DBarSlices(multiEpoch)
        assertEquals(2, currentSlices.size)
        assertTrue(currentSlices.all { it.epochId == "e2" })
        assertEquals(listOf(1, 2), currentSlices.map { it.ordinal })

        // Selecting earlier epoch e1 scopes cleanly to e1
        val earlierSlices = computeRoundContext2DBarSlices(multiEpoch, epochId = "e1")
        assertEquals(3, earlierSlices.size)
        assertTrue(earlierSlices.all { it.epochId == "e1" })

        // Epoch-local ordinal parity stays stable when prepending older turns
        val recentOnly = listOf(
            UsageRound("e1", "t5", 5, metrics = mapOf("userTokens" to RoundMetric(500L, "measured"))),
            UsageRound("e1", "t4", 4, metrics = mapOf("userTokens" to RoundMetric(400L, "measured")))
        )
        val withOlderPrepended = recentOnly + listOf(
            UsageRound("e1", "t3", 3, metrics = mapOf("userTokens" to RoundMetric(300L, "measured"))),
            UsageRound("e1", "t2", 2, metrics = mapOf("userTokens" to RoundMetric(200L, "measured"))),
            UsageRound("e1", "t1", 1, metrics = mapOf("userTokens" to RoundMetric(100L, "measured")))
        )
        val beforeParity = computeRoundContext2DBarSlices(recentOnly).associate { it.ordinal to it.isOddTurn }
        val afterParity = computeRoundContext2DBarSlices(withOlderPrepended).associate { it.ordinal to it.isOddTurn }
        assertEquals(beforeParity[4], afterParity[4])
        assertEquals(beforeParity[5], afterParity[5])

        // Honest basis: unknown never renders as 0, measured 0 renders as 0, estimated has ≈, partial uses formatter
        val t1Shares = currentSlices[0].shares
        assertEquals(RoundCategoryBasis.MEASURED, t1Shares.userBasis)
        assertEquals(RoundCategoryBasis.UNKNOWN, t1Shares.writeBasis)
        assertEquals(RoundCategoryBasis.UNKNOWN, t1Shares.outputBasis)
        assertEquals("—", formatRoundCategoryMetric(t1Shares.writeTokens, t1Shares.writeBasis, { "$it partial" }))
        assertEquals("—", formatRoundCategoryMetric(t1Shares.outputTokens, t1Shares.outputBasis, { "$it partial" }))
        assertEquals("0", formatRoundCategoryMetric(0L, RoundCategoryBasis.MEASURED, { "$it partial" }))
        assertEquals("≈1.0K", formatRoundCategoryMetric(1_000L, RoundCategoryBasis.ESTIMATED, { "$it partial" }))
        assertEquals("1.0K partial", formatRoundCategoryMetric(1_000L, RoundCategoryBasis.PARTIAL, { "$it partial" }))

        // Overflow-safe Long addition
        assertEquals(Long.MAX_VALUE, safeAddTokens(Long.MAX_VALUE - 5L, 100L))
        assertEquals(0L, safeAddTokens(-50L, -10L))

        // Dense 120-turn bar scales gap smoothly to 0 and keeps column hit-testing monotonic
        val denseRounds = (120 downTo 1).map { ord ->
            UsageRound("e1", "t$ord", ord, metrics = mapOf("userTokens" to RoundMetric(100L, "measured")))
        }
        val denseSlices = computeRoundContext2DBarSlices(denseRounds)
        assertEquals(0f, computeAdaptiveBarGapPx(120, 300f, 3f, 8f), 0.0001f)
        val denseCols = computeRoundBarColumnRects(denseSlices, widthPx = 300f, baseGapPx = 3f, minCellWidthPx = 8f)
        assertEquals(120, denseCols.size)
        assertEquals(1, hitTestRoundBarColumns(denseCols, 1f)?.ordinal)
        assertEquals(120, hitTestRoundBarColumns(denseCols, 299f)?.ordinal)

        // Scroll anchor LazyColumn keys align index 0 to round-2d-context-bar when rendered
        val keysWithBar = buildRoundLazyColumnKeys(has2DBar = true, entryKeys = listOf("round:r2", "round:r1"))
        assertEquals(listOf(ROUND_2D_CONTEXT_BAR_KEY, "round:r2", "round:r1"), keysWithBar)
        assertEquals(1, keysWithBar.indexOf("round:r2"))
        val keysWithoutBar = buildRoundLazyColumnKeys(has2DBar = false, entryKeys = listOf("epoch:e1"))
        assertEquals(listOf("epoch:e1"), keysWithoutBar)
    }

    @Test
    fun goalCardAndDirectoryControllerHaveZeroChineseLogicCouplingAndWireStopAndEdit() {
        val cardSrc = stripComments(readKotlin("feature/workbench/progress/GoalTaskStatusCard.kt"))
        val progressSrc = stripComments(readKotlin("feature/workbench/progress/WorkbenchRunProgress.kt"))
        val cjkLiteral = Regex("\"[^\"\\n]*[\\u4e00-\\u9fff][^\"\\n]*\"")
        assertFalse("GoalTaskStatusCard must have 0 hardcoded Chinese literals", cjkLiteral.containsMatchIn(cardSrc))
        assertFalse("WorkbenchRunProgress must not match hardcoded Chinese cursor strings", progressSrc.contains("\"游标\""))
        assertFalse("WorkbenchRunProgress must not match hardcoded Chinese reconnect strings", progressSrc.contains("\"重连\""))
        assertFalse("WorkbenchRunProgress must not match hardcoded Chinese interrupt strings", progressSrc.contains("\"中断\""))
        assertTrue("GoalTaskStatusCard must use FlowRow for expanded actions", cardSrc.contains("FlowRow("))
        assertTrue("GoalTaskStatusCard must isolate elapsed timer composable", cardSrc.contains("GoalCardElapsedTimeText("))

        // Both composers must wire Stop & Re-edit into GoalTaskStatusCard
        for (rel in listOf(
            "feature/map/chat/ArchipelagoChatComposer.kt",
            "feature/journal/chat/JournalChatComposer.kt"
        )) {
            val src = stripComments(readKotlin(rel))
            assertTrue("$rel must wire onStopAndEdit into GoalTaskStatusCard", src.contains("onStopAndEdit = if (canPauseRunningNow) triggerPauseAndEdit else null"))
            assertTrue("$rel must pass streamCursorNotice into GoalTaskStatusCard", src.contains("streamCursorNotice = state.streamCursorNotice"))
        }

        // Signed-out protocol code is preserved and checked without Chinese string comparison
        val signedOut = WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "codex:local",
                "platform" to "codex",
                "status" to "unavailable",
                "loginState" to "signed_out"
            )
        )
        assertEquals("signed_out", signedOut.loginState)
        assertTrue(signedOut.isSignedOut)
        val dirSrc = stripComments(readKotlin("feature/workbench/WorkbenchDirectoryController.kt"))
        assertFalse("WorkbenchDirectoryController must not compare Chinese 未登录", dirSrc.contains("\"未登录\""))
        assertTrue("WorkbenchDirectoryController must use parsed?.isSignedOut", dirSrc.contains("parsed?.isSignedOut"))

        // BacklogEntryActions must pass appContext to PocketErrorHumanizer.format
        val backlogSrc = stripComments(readKotlin("feature/workbench/backlog/BacklogEntryActions.kt"))
        assertFalse(
            "BacklogEntryActions must never omit context in PocketErrorHumanizer.format",
            backlogSrc.contains("""PocketErrorHumanizer.format(err, scene = "workbench")""")
        )
    }

    @Test
    fun goalTaskStatusCardDualSkinSpecsRespectPaperZeroGlassProbeAndReduceMotionRedlines() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val paperSpec = resolveGoalTaskCardVisualSpec(paper = true, night = night, palette = palette)
                    assertTrue(paperSpec.paper)
                    assertNull("Paper GoalTaskStatusCard must never bind GlassMaterialTier", paperSpec.glassTier)
                    assertEquals(JournalPaper.note(night), paperSpec.containerColor)
                    assertEquals(JournalPaper.margin(night), paperSpec.paperLeftRuleColor)
                    assertEquals(JournalPaper.margin(night), paperSpec.beaconColor)
                    assertEquals(Color.Transparent, paperSpec.beaconHaloColor)

                    val glassSpec = resolveGoalTaskCardVisualSpec(paper = false, night = night, palette = palette)
                    assertFalse(glassSpec.paper)
                    assertEquals(GlassMaterialTier.FLOATING_GEM, glassSpec.glassTier)
                    assertTrue(glassSpec.beaconHaloColor.alpha > 0f)
                }
            }
            assertEquals("Paper GoalTaskStatusCard resolver must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        val cardSrc = stripComments(readKotlin("feature/workbench/progress/GoalTaskStatusCard.kt"))
        val emojiRegex = Regex("[\uD83C-\uDBFF][\uDC00-\uDFFF]")
        assertFalse("GoalTaskStatusCard must have 0 LocalPaperJournal.current", cardSrc.contains("LocalPaperJournal.current"))
        assertFalse("GoalTaskStatusCard must have 0 surfaceVariant", cardSrc.contains("surfaceVariant"))
        assertFalse("GoalTaskStatusCard must have 0 emoji", emojiRegex.containsMatchIn(cardSrc))
        assertTrue("GoalTaskStatusCard must honor LocalReduceMotion", cardSrc.contains("LocalReduceMotion.current"))
        assertFalse(
            "Collapsing GoalTaskStatusCard must NEVER dismiss the /goal receipt",
            cardSrc.contains("controller?.dismiss")
        )
    }
}
