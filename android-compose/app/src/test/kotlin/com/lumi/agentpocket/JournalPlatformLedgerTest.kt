package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class JournalPlatformLedgerTest {

    private val fixedNowMs = 1_795_600_000_000L
    private val fixedNowSec = fixedNowMs / 1000L

    @Test
    fun singlePoolSingleWindowCodexCleansProLiteBadgeAndFormatsResetCountdown() {
        val account = WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "codex:local",
                "platform" to "codex",
                "status" to "available",
                "plan" to mapOf("type" to "prolite"),
                "quotaPools" to listOf(
                    mapOf(
                        "id" to "codex",
                        "name" to "Codex",
                        "windows" to listOf(
                            mapOf(
                                "durationSeconds" to 604800L,
                                "usedPercent" to 58.0,
                                "resetsAt" to fixedNowSec + 5 * 86400L + 3 * 3600L
                            )
                        )
                    )
                )
            )
        )

        val row = JournalPlatformLedgerModels.buildPlatformRow(
            platform = "codex",
            sessionCount = 42,
            runningCount = 0,
            account = account,
            nowMs = fixedNowMs
        )

        assertEquals(JournalLedgerLayoutMode.SINGLE_POOL_SINGLE_WINDOW, row.layoutMode)
        assertEquals("42 sessions · Pro Lite", row.subtitle)
        assertEquals("Pro Lite", row.accountBadge)
        assertFalse(row.stale)
        assertNull(row.trailingBadge)
        assertEquals(1, row.pools.size)
        val pool = row.pools[0]
        assertFalse(pool.isDualWindow)
        assertNull(pool.secondary)
        assertEquals("7d", pool.primary.label)
        assertEquals(42, pool.primary.roundedPct)
        assertEquals(0.42f, pool.primary.fillFraction, 0.001f)
        assertEquals("5天3h", pool.primary.countdownCompact)
        assertEquals("5天3h后重置", pool.primary.countdownVerbose)
        assertEquals(JournalQuotaSeverity.NORMAL, pool.primary.severity)
    }

    @Test
    fun singlePoolDualWindowProjectsBoth5hAnd7dRailsWithIndependentCountdowns() {
        val account = WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "codex:pro",
                "platform" to "codex",
                "status" to "available",
                "plan" to mapOf("type" to "pro"),
                "quotaPools" to listOf(
                    mapOf(
                        "id" to "main",
                        "name" to "Codex",
                        "windows" to listOf(
                            mapOf(
                                "durationSeconds" to 604800L,
                                "usedPercent" to 80.0,
                                "resetsAt" to fixedNowSec + 4 * 86400L + 18 * 3600L
                            ),
                            mapOf(
                                "durationSeconds" to 18000L,
                                "usedPercent" to 24.0,
                                "resetsAt" to fixedNowSec + 2 * 3600L + 15 * 60L
                            )
                        )
                    )
                )
            )
        )

        val row = JournalPlatformLedgerModels.buildPlatformRow(
            platform = "codex",
            sessionCount = 18,
            runningCount = 1,
            account = account,
            nowMs = fixedNowMs
        )

        assertEquals(JournalLedgerLayoutMode.SINGLE_POOL_DUAL_WINDOW, row.layoutMode)
        assertEquals("18 sessions · Pro", row.subtitle)
        assertEquals(1, row.pools.size)
        val pool = row.pools[0]
        assertTrue(pool.isDualWindow)
        assertEquals("5h", pool.primary.label)
        assertEquals(76, pool.primary.roundedPct)
        assertEquals("2h15m", pool.primary.countdownCompact)
        assertEquals(JournalQuotaSeverity.NORMAL, pool.primary.severity)
        assertFalse(pool.primary.isSecondary)

        val sec = pool.secondary!!
        assertEquals("7d", sec.label)
        assertEquals(20, sec.roundedPct)
        assertEquals("4天18h", sec.countdownCompact)
        assertEquals(JournalQuotaSeverity.WARNING, sec.severity)
        assertTrue(sec.isSecondary)
    }

    @Test
    fun multiPoolAntigravityPreservesGeminiAndClaudeAndGptPoolsWithoutDroppingWindows() {
        val account = WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "agy:main",
                "platform" to "antigravity",
                "status" to "available",
                "plan" to mapOf("type" to "AI 订阅"),
                "quotaPools" to listOf(
                    mapOf(
                        "id" to "Gemini",
                        "name" to "Gemini",
                        "windows" to listOf(
                            mapOf("durationSeconds" to 18000L, "usedPercent" to 21.0, "resetsAt" to fixedNowSec + 2 * 3600L + 15 * 60L),
                            mapOf("durationSeconds" to 604800L, "usedPercent" to 54.0, "resetsAt" to fixedNowSec + 4 * 86400L + 18 * 3600L)
                        )
                    ),
                    mapOf(
                        "id" to "Claude & GPT",
                        "name" to "Claude & GPT",
                        "windows" to listOf(
                            mapOf("durationSeconds" to 18000L, "usedPercent" to 0.0),
                            mapOf("durationSeconds" to 604800L, "usedPercent" to 92.0, "resetsAt" to fixedNowSec + 3 * 86400L)
                        )
                    )
                )
            )
        )

        val row = JournalPlatformLedgerModels.buildPlatformRow(
            platform = "antigravity",
            sessionCount = 14,
            runningCount = 1,
            account = account,
            nowMs = fixedNowMs
        )

        assertEquals(JournalLedgerLayoutMode.MULTI_POOL_GRID, row.layoutMode)
        assertEquals("14 sessions · AI 订阅", row.subtitle)
        assertNull(row.trailingBadge)
        assertEquals(2, row.pools.size)

        val gemini = row.pools[0]
        val geminiSec = gemini.secondary!!
        assertEquals("Gemini", gemini.title)
        assertEquals("5h", gemini.primary.label)
        assertEquals(79, gemini.primary.roundedPct)
        assertEquals("2h15m", gemini.primary.countdownCompact)
        assertEquals("7d", geminiSec.label)
        assertEquals(46, geminiSec.roundedPct)
        assertEquals("4天18h", geminiSec.countdownCompact)

        val claude = row.pools[1]
        val claudeSec = claude.secondary!!
        assertEquals("Claude & GPT", claude.title)
        assertEquals("5h", claude.primary.label)
        assertEquals(100, claude.primary.roundedPct)
        assertEquals(1.0f, claude.primary.fillFraction, 0.0001f)
        assertEquals("满额", claude.primary.countdownCompact)
        assertEquals("7d", claudeSec.label)
        assertEquals(8, claudeSec.roundedPct)
        assertEquals(JournalQuotaSeverity.CRITICAL, claudeSec.severity)
        assertEquals("3天", claudeSec.countdownCompact)

        // Ensure shortPoolLabel contract remains compatible while displayPoolLabel preserves full name
        val gauges = extractPlatformPoolGauges(account)
        assertEquals("Claude", gauges[1].poolName)
        assertEquals("Claude & GPT", gauges[1].displayName)
        assertEquals("Claude & GPT", displayPoolLabel("Claude & GPT 模型池"))
    }

    @Test
    fun noQuotaPlatformsHandlePlanTypeBillingAndEmptyAccountsCleanly() {
        val customUnlimited = WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "custom:1",
                "platform" to "custom",
                "status" to "available",
                "plan" to mapOf("type" to "不限次")
            )
        )
        val customRow = JournalPlatformLedgerModels.buildPlatformRow("custom", 1, 0, customUnlimited, fixedNowMs)
        assertEquals(JournalLedgerLayoutMode.NO_QUOTA, customRow.layoutMode)
        assertEquals("1 session · 不限次", customRow.subtitle)
        assertTrue(customRow.pools.isEmpty())

        val customBilling = WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "custom:2",
                "platform" to "custom",
                "status" to "available",
                "billing" to mapOf("amount" to 3.5, "currency" to "元")
            )
        )
        val billingRow = JournalPlatformLedgerModels.buildPlatformRow("custom", 2, 0, customBilling, fixedNowMs)
        assertEquals(JournalLedgerLayoutMode.NO_QUOTA, billingRow.layoutMode)
        assertEquals("2 sessions · 今日 3.5元", billingRow.subtitle)

        val aiStudioRow = JournalPlatformLedgerModels.buildPlatformRow("aistudio", 3, 0, null, fixedNowMs)
        assertEquals(JournalLedgerLayoutMode.NO_QUOTA, aiStudioRow.layoutMode)
        assertEquals("3 sessions", aiStudioRow.subtitle)
    }

    @Test
    fun fillFractionAndSeverityHandleZeroTinyNonZeroFullAndStaleBoundaries() {
        // Zero and invalid values must remain empty (never falsely drawn)
        assertEquals(0f, JournalPlatformLedgerModels.fillFractionFor(0.0), 0.0f)
        assertEquals(0f, JournalPlatformLedgerModels.fillFractionFor(-5.0), 0.0f)
        assertEquals(0f, JournalPlatformLedgerModels.fillFractionFor(Double.NaN), 0.0f)

        // Tiny positive remaining keeps a minimal visible strip
        assertEquals(0.03f, JournalPlatformLedgerModels.fillFractionFor(0.4), 0.0001f)
        assertEquals(0.03f, JournalPlatformLedgerModels.fillFractionFor(2.0), 0.0001f)
        assertEquals(0.50f, JournalPlatformLedgerModels.fillFractionFor(50.0), 0.0001f)
        assertEquals(1.0f, JournalPlatformLedgerModels.fillFractionFor(100.0), 0.0001f)
        assertEquals(1.0f, JournalPlatformLedgerModels.fillFractionFor(120.0), 0.0001f)

        // Severity tiers
        assertEquals(JournalQuotaSeverity.CRITICAL, JournalPlatformLedgerModels.severityFor(0.0, stale = false))
        assertEquals(JournalQuotaSeverity.CRITICAL, JournalPlatformLedgerModels.severityFor(10.0, stale = false))
        assertEquals(JournalQuotaSeverity.WARNING, JournalPlatformLedgerModels.severityFor(10.1, stale = false))
        assertEquals(JournalQuotaSeverity.WARNING, JournalPlatformLedgerModels.severityFor(25.0, stale = false))
        assertEquals(JournalQuotaSeverity.NORMAL, JournalPlatformLedgerModels.severityFor(25.1, stale = false))
        assertEquals(JournalQuotaSeverity.STALE, JournalPlatformLedgerModels.severityFor(90.0, stale = true))
        assertEquals(JournalQuotaSeverity.STALE, JournalPlatformLedgerModels.severityFor(5.0, stale = true))

        // Primary (5h) and Secondary (7d) normal colors are visually distinct in both day and night
        assertNotEquals(
            JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = false, night = false),
            JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = true, night = false)
        )
        assertNotEquals(
            JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = false, night = true),
            JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = true, night = true)
        )
    }

    @Test
    fun resetHintAvoidsDuplicateResetTextOnImminentResetsAndHandlesStaleMultiPool() {
        assertEquals("即将重置", formatQuotaResetHint(fixedNowSec - 10L, 50.0, fixedNowMs, verbose = false))
        assertEquals("即将重置", formatQuotaResetHint(fixedNowSec - 10L, 50.0, fixedNowMs, verbose = true))
        assertEquals("2h15m", formatQuotaResetHint(fixedNowSec + 2 * 3600L + 15 * 60L, 50.0, fixedNowMs, verbose = false))
        assertEquals("2h15m后重置", formatQuotaResetHint(fixedNowSec + 2 * 3600L + 15 * 60L, 50.0, fixedNowMs, verbose = true))
        assertEquals("满额", formatQuotaResetHint(null, 100.0, fixedNowMs, verbose = false))
        assertEquals("满额", formatQuotaResetHint(null, 100.0, fixedNowMs, verbose = true))
        assertEquals("", formatQuotaResetHint(null, 65.0, fixedNowMs, verbose = true))

        val staleMulti = WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "agy:stale",
                "platform" to "antigravity",
                "status" to "stale",
                "quotaPools" to listOf(
                    mapOf("id" to "p1", "name" to "Gemini", "windows" to listOf(mapOf("durationSeconds" to 18000L, "usedPercent" to 20.0))),
                    mapOf("id" to "p2", "name" to "Claude & GPT", "windows" to listOf(mapOf("durationSeconds" to 18000L, "usedPercent" to 40.0)))
                )
            )
        )
        val row = JournalPlatformLedgerModels.buildPlatformRow("antigravity", 6, 0, staleMulti, fixedNowMs)
        assertEquals(JournalLedgerLayoutMode.MULTI_POOL_GRID, row.layoutMode)
        assertTrue(row.stale)
        assertEquals("Snapshot", row.trailingBadge)
        assertEquals("6 sessions", row.subtitle)
        assertEquals(JournalQuotaSeverity.STALE, row.pools[0].primary.severity)

        val localizedRow = JournalPlatformLedgerModels.buildPlatformRow(
            platform = "antigravity",
            sessionCount = 6,
            runningCount = 0,
            account = staleMulti,
            nowMs = fixedNowMs,
            sessionsLabel = "6 条会话",
            snapshotLabel = "快照"
        )
        assertEquals("快照", localizedRow.trailingBadge)
        assertEquals("6 条会话", localizedRow.subtitle)
    }

    @Test
    fun fiveHourLightGrassGreenAndSevenDayCrispBluePaletteHasNoPurpleAndStrongContrastAcrossBothThemes() {
        // Exact ISS-104 default hex values (P-MU: 浅草绿 5h + 蓝色 7d)
        assertEquals(Color(0xFF52B788), JournalPlatformLedgerModels.DAY_SHORT_WINDOW_INK)
        assertEquals(Color(0xFF6EE7B7), JournalPlatformLedgerModels.NIGHT_SHORT_WINDOW_INK)
        assertEquals(Color(0xFF2B5FC2), JournalPlatformLedgerModels.DAY_LONG_WINDOW_INK)
        assertEquals(Color(0xFF60A5FA), JournalPlatformLedgerModels.NIGHT_LONG_WINDOW_INK)
        assertEquals(Color(0xFF40C48E), LIQUID_GLASS_SHORT_WINDOW_DAY)
        assertEquals(Color(0xFF6EE7B7), LIQUID_GLASS_SHORT_WINDOW_NIGHT)
        assertEquals(Color(0xFF2563EB), LIQUID_GLASS_LONG_WINDOW_DAY)
        assertEquals(Color(0xFF60A5FA), LIQUID_GLASS_LONG_WINDOW_NIGHT)

        val dayTrack = Color(0xFFE4D8C1)
        val nightTrack = Color(0xFF14110E)

        for (night in listOf(false, true)) {
            val journal5h = JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = false, night = night)
            val journal7d = JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = true, night = night)
            val journalWarn = JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.WARNING, isSecondary = false, night = night)
            val journalCrit = JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.CRITICAL, isSecondary = false, night = night)

            assertNotEquals(journal5h, journal7d)
            assertFalse("Paper 5h night=$night must not be purple", isPurple(journal5h))
            assertFalse("Paper 7d night=$night must not be purple", isPurple(journal7d))

            // 5h is fresh light grass green (H ~152..156deg, L >= 0.48)
            assertTrue("Paper 5h night=$night should be light grass green hue, got ${hueOf(journal5h)}", hueOf(journal5h) in 135f..170f)
            assertTrue("Paper 5h night=$night should be light green (L>=0.48), got ${lightnessOf(journal5h)}", lightnessOf(journal5h) >= 0.48f)

            // 7d is crisp pure blue (H ~210..228deg, zero green/purple tint)
            assertTrue("Paper 7d night=$night should be pure blue hue, got ${hueOf(journal7d)}", hueOf(journal7d) in 205f..230f)
            assertTrue("Paper 7d night=$night should be vivid blue (S>=0.55), got ${saturationOf(journal7d)}", saturationOf(journal7d) >= 0.55f)

            // Unmistakable hue + RGB separation between 5h light green and 7d cobalt/sky blue
            assertTrue(
                "Paper 5h vs 7d night=$night hue delta should be >= 55deg, got ${hueDistance(journal5h, journal7d)}",
                hueDistance(journal5h, journal7d) >= 55f
            )
            assertTrue(
                "Paper 5h vs 7d night=$night RGB distance should be >= 0.35, got ${rgbDistance(journal5h, journal7d)}",
                rgbDistance(journal5h, journal7d) >= 0.35f
            )
            // On Day paper, 5h light grass green is noticeably lighter than deeper fountain-pen blue 7d
            if (!night) {
                assertTrue(
                    "Paper Day 5h should be lighter than 7d for dual contrast",
                    lightnessOf(journal5h) > lightnessOf(journal7d)
                )
            }

            // Strong luminance contrast against Paper Journal empty track
            val track = if (night) nightTrack else dayTrack
            assertTrue(
                "Paper 7d night=$night should have >= 0.30 lightness separation from track",
                abs(lightnessOf(journal7d) - lightnessOf(track)) >= 0.30f
            )
            assertTrue(
                "Paper 5h night=$night should have >= 0.28 lightness separation from track",
                abs(lightnessOf(journal5h) - lightnessOf(track)) >= 0.28f
            )

            // Warning amber & critical crimson never collide with light grass green or blue, and override both rails
            assertTrue(hueDistance(journal7d, journalWarn) >= 120f)
            assertTrue(hueDistance(journal7d, journalCrit) >= 120f)
            assertTrue(hueDistance(journal5h, journalWarn) >= 100f)
            assertTrue(hueDistance(journal5h, journalCrit) >= 120f)
            assertEquals(journalWarn, JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.WARNING, isSecondary = true, night = night))
            assertEquals(journalCrit, JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.CRITICAL, isSecondary = true, night = night))

            val glass5h = quotaWindowRingColor(80.0, stale = false, isSecondaryRing = false, night = night)
            val glass7d = quotaWindowRingColor(80.0, stale = false, isSecondaryRing = true, night = night)
            val glassWarn = quotaWindowRingColor(20.0, stale = false, isSecondaryRing = true, night = night)
            val glassCrit = quotaWindowRingColor(8.0, stale = false, isSecondaryRing = true, night = night)

            assertEquals(if (night) LIQUID_GLASS_SHORT_WINDOW_NIGHT else LIQUID_GLASS_SHORT_WINDOW_DAY, glass5h)
            assertEquals(if (night) LIQUID_GLASS_LONG_WINDOW_NIGHT else LIQUID_GLASS_LONG_WINDOW_DAY, glass7d)
            assertNotEquals(glass5h, glass7d)
            assertFalse("Glass 5h night=$night must not be purple", isPurple(glass5h))
            assertFalse("Glass 7d night=$night must not be purple", isPurple(glass7d))
            assertTrue("Glass 5h night=$night should be light grass green hue, got ${hueOf(glass5h)}", hueOf(glass5h) in 135f..170f)
            assertTrue("Glass 5h night=$night should be light green (L>=0.48), got ${lightnessOf(glass5h)}", lightnessOf(glass5h) >= 0.48f)
            assertTrue("Glass 7d night=$night should be pure blue hue, got ${hueOf(glass7d)}", hueOf(glass7d) in 205f..230f)
            assertTrue(
                "Glass 5h vs 7d night=$night hue delta should be >= 55deg, got ${hueDistance(glass5h, glass7d)}",
                hueDistance(glass5h, glass7d) >= 55f
            )
            assertTrue(
                "Glass 5h vs 7d night=$night RGB distance should be >= 0.35, got ${rgbDistance(glass5h, glass7d)}",
                rgbDistance(glass5h, glass7d) >= 0.35f
            )
            assertEquals(DreamColors.Warn, glassWarn)
            assertEquals(DreamColors.Danger, glassCrit)
            assertTrue(hueDistance(glass7d, glassWarn) >= 120f)
            assertTrue(hueDistance(glass7d, glassCrit) >= 120f)
        }
    }

    @Test
    fun singleWindowSevenDayUsesLongWindowBlueToneWhileFiveHourUsesLightGrassGreen() {
        val sevenDaySlice = QuotaWindowSlice(
            label = "7d",
            durationSeconds = 604800L,
            remainingPct = 62.0,
            resetsAtSec = fixedNowSec + 4 * 86400L
        )
        val fiveHourSlice = QuotaWindowSlice(
            label = "5h",
            durationSeconds = 18000L,
            remainingPct = 62.0,
            resetsAtSec = fixedNowSec + 2 * 3600L
        )

        assertTrue(sevenDaySlice.usesLongWindowTone(isSecondarySlot = false))
        assertFalse(fiveHourSlice.usesLongWindowTone(isSecondarySlot = false))
        assertTrue(fiveHourSlice.usesLongWindowTone(isSecondarySlot = true))

        // Liquid Glass single-window 7d ring gets crisp cobalt/sky blue; 5h ring gets fresh light grass green
        assertEquals(LIQUID_GLASS_LONG_WINDOW_DAY, quotaWindowRingColor(sevenDaySlice, stale = false, isSecondarySlot = false, night = false))
        assertEquals(LIQUID_GLASS_LONG_WINDOW_NIGHT, quotaWindowRingColor(sevenDaySlice, stale = false, isSecondarySlot = false, night = true))
        assertEquals(LIQUID_GLASS_SHORT_WINDOW_DAY, quotaWindowRingColor(fiveHourSlice, stale = false, isSecondarySlot = false, night = false))
        assertEquals(LIQUID_GLASS_SHORT_WINDOW_NIGHT, quotaWindowRingColor(fiveHourSlice, stale = false, isSecondarySlot = false, night = true))

        // Paper Journal single-window Codex 7d row uses 7d blue ink when healthy, overrides when low
        val codex7dAccount = WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "codex:7d",
                "platform" to "codex",
                "status" to "available",
                "quotaPools" to listOf(
                    mapOf(
                        "id" to "codex",
                        "name" to "Codex",
                        "windows" to listOf(mapOf("durationSeconds" to 604800L, "usedPercent" to 38.0))
                    )
                )
            )
        )
        val row = JournalPlatformLedgerModels.buildPlatformRow("codex", 5, 0, codex7dAccount, fixedNowMs)
        val win = row.pools.first().primary
        assertFalse(win.isSecondary)
        assertTrue(win.isLongWindow)
        assertEquals(JournalPlatformLedgerModels.DAY_LONG_WINDOW_INK, JournalPlatformLedgerModels.windowColor(win, night = false))
        assertEquals(JournalPlatformLedgerModels.NIGHT_LONG_WINDOW_INK, JournalPlatformLedgerModels.windowColor(win, night = true))

        val lowCodex7d = win.copy(severity = JournalQuotaSeverity.CRITICAL)
        assertEquals(JournalPlatformLedgerModels.DAY_CRITICAL_INK, JournalPlatformLedgerModels.windowColor(lowCodex7d, night = false))
    }

    @Test
    fun uiConfigStoreHotReloadsQuotaColorsIgnoresMalformedHexAndKeepsAlertOverrides() {
        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val rootPair = kpg.generateKeyPair()
        val leafPair = kpg.generateKeyPair()
        val rootPubB64 = b64Url(rootPair.public.encoded)
        val leafPubB64 = b64Url(leafPair.public.encoded)

        val grant = signedEnvelope(
            rootPair.private,
            JSONObject()
                .put("schema", 1)
                .put("packageName", "com.lumi.agentpocket")
                .put("channel", "stable")
                .put("publicKey", leafPubB64)
                .put("expiresAt", "2099-01-01T00:00:00Z")
        )

        // 1. Valid #RRGGBB + #AARRGGBB overrides mixed with malformed / null / non-string values
        val configPayload = JSONObject()
            .put("schema", 1)
            .put("packageName", "com.lumi.agentpocket")
            .put("channel", "stable")
            .put("revision", 7L)
            .put("publishedAt", "2026-11-28T09:00:00Z")
            .put(
                "colors",
                JSONObject()
                    .put("quotaPaper5hDay", "#74C69D")
                    .put("quotaPaper5hNight", " #95D5B2 ")
                    .put("quotaPaper7dDay", "#CC8B7355")
                    .put("quotaPaper7dNight", "not-a-hex")
                    .put("quotaGlass5hDay", "#4ADE80")
                    .put("quotaGlass5hNight", "#123")
                    .put("quotaGlass7dDay", JSONObject.NULL)
                    .put("quotaGlass7dNight", 987654)
            )
        val envelope = JSONObject()
            .put("schema", 1)
            .put("revision", 7L)
            .put("grant", grant)
            .put("config", signedEnvelope(leafPair.private, configPayload))

        val parsed = UiConfigStore.verifyAndParse(rootPubB64, envelope, minRevision = 1L, nowMs = fixedNowMs)
        assertNotNull(parsed)
        val cfg = parsed!!
        assertEquals(7L, cfg.revision)
        assertEquals(0xFF74C69DL, cfg.quotaPaper5hDay)
        assertEquals(0xFF95D5B2L, cfg.quotaPaper5hNight)
        assertEquals(0xCC8B7355L, cfg.quotaPaper7dDay)
        assertNull(cfg.quotaPaper7dNight)
        assertEquals(0xFF4ADE80L, cfg.quotaGlass5hDay)
        assertNull(cfg.quotaGlass5hNight)
        assertNull(cfg.quotaGlass7dDay)
        assertNull(cfg.quotaGlass7dNight)

        // Paper Journal honors valid overrides and falls back cleanly on malformed/null entries
        assertEquals(Color(0xFF74C69D), JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = false, night = false, uiConfig = cfg))
        assertEquals(Color(0xFF95D5B2), JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = false, night = true, uiConfig = cfg))
        assertEquals(Color(0xCC8B7355), JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = true, night = false, uiConfig = cfg))
        assertEquals(JournalPlatformLedgerModels.NIGHT_LONG_WINDOW_INK, JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = true, night = true, uiConfig = cfg))
        // Warning/Critical/Stale alerts are never masked by healthy color overrides
        assertEquals(JournalPlatformLedgerModels.DAY_WARNING_INK, JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.WARNING, isSecondary = false, night = false, uiConfig = cfg))
        assertEquals(JournalPlatformLedgerModels.DAY_CRITICAL_INK, JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.CRITICAL, isSecondary = true, night = false, uiConfig = cfg))
        assertEquals(JournalPlatformLedgerModels.NIGHT_STALE_INK, JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.STALE, isSecondary = false, night = true, uiConfig = cfg))

        // Liquid Glass honors valid overrides and falls back cleanly on invalid entries
        assertEquals(Color(0xFF4ADE80), quotaWindowRingColor(80.0, stale = false, isSecondaryRing = false, night = false, uiConfig = cfg))
        assertEquals(LIQUID_GLASS_SHORT_WINDOW_NIGHT, quotaWindowRingColor(80.0, stale = false, isSecondaryRing = false, night = true, uiConfig = cfg))
        assertEquals(LIQUID_GLASS_LONG_WINDOW_DAY, quotaWindowRingColor(80.0, stale = false, isSecondaryRing = true, night = false, uiConfig = cfg))
        assertEquals(LIQUID_GLASS_LONG_WINDOW_NIGHT, quotaWindowRingColor(80.0, stale = false, isSecondaryRing = true, night = true, uiConfig = cfg))
        assertEquals(DreamColors.Warn, quotaWindowRingColor(20.0, stale = false, isSecondaryRing = false, night = false, uiConfig = cfg))
        assertEquals(DreamColors.Danger, quotaWindowRingColor(8.0, stale = false, isSecondaryRing = false, night = false, uiConfig = cfg))

        // 2. Backward compatibility: envelope without `colors` block verifies cleanly with all built-in defaults
        val legacyPayload = JSONObject()
            .put("schema", 1)
            .put("packageName", "com.lumi.agentpocket")
            .put("channel", "stable")
            .put("revision", 8L)
            .put("publishedAt", "2026-11-28T09:05:00Z")
        val legacyEnvelope = JSONObject()
            .put("schema", 1)
            .put("revision", 8L)
            .put("grant", grant)
            .put("config", signedEnvelope(leafPair.private, legacyPayload))
        val legacyParsed = UiConfigStore.verifyAndParse(rootPubB64, legacyEnvelope, minRevision = 7L, nowMs = fixedNowMs)!!
        assertNull(legacyParsed.quotaPaper5hDay)
        assertNull(legacyParsed.quotaGlass7dNight)
        assertEquals(JournalPlatformLedgerModels.DAY_SHORT_WINDOW_INK, JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.NORMAL, isSecondary = false, night = false, uiConfig = legacyParsed))
        assertEquals(LIQUID_GLASS_LONG_WINDOW_NIGHT, quotaWindowRingColor(80.0, stale = false, isSecondaryRing = true, night = true, uiConfig = legacyParsed))
    }

    @Test
    fun paperJournalBarSpecMatchesTactileThicknessContract() {
        assertEquals(12f, JournalQuotaBarSpec.DUAL_TOTAL_HEIGHT_DP, 0.001f)
        assertEquals(
            JournalQuotaBarSpec.DUAL_TOTAL_HEIGHT_DP,
            JournalQuotaBarSpec.DUAL_TOP_RAIL_DP + JournalQuotaBarSpec.DUAL_GAP_DP + JournalQuotaBarSpec.DUAL_BOTTOM_RAIL_DP,
            0.001f
        )
        assertEquals(5f, JournalQuotaBarSpec.DUAL_TOP_RAIL_DP, 0.001f)
        assertEquals(2f, JournalQuotaBarSpec.DUAL_GAP_DP, 0.001f)
        assertEquals(5f, JournalQuotaBarSpec.DUAL_BOTTOM_RAIL_DP, 0.001f)
        assertEquals(9f, JournalQuotaBarSpec.SINGLE_TOTAL_HEIGHT_DP, 0.001f)
        assertTrue(JournalQuotaBarSpec.SINGLE_TOTAL_HEIGHT_DP < JournalQuotaBarSpec.DUAL_TOTAL_HEIGHT_DP)
        assertTrue(JournalQuotaBarSpec.LEGEND_DOT_DP in 7f..8f)
        assertTrue(JournalQuotaBarSpec.GRID_LEGEND_DOT_DP in 7f..8f)
    }

    private fun hueOf(color: Color): Float {
        val r = color.red
        val g = color.green
        val b = color.blue
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        if (delta == 0f) return 0f
        val raw = when (maxC) {
            r -> ((g - b) / delta) % 6f
            g -> ((b - r) / delta) + 2f
            else -> ((r - g) / delta) + 4f
        } * 60f
        return if (raw < 0f) raw + 360f else raw
    }

    private fun hueDistance(a: Color, b: Color): Float {
        val diff = abs(hueOf(a) - hueOf(b))
        return min(diff, 360f - diff)
    }

    private fun lightnessOf(color: Color): Float {
        val maxC = max(color.red, max(color.green, color.blue))
        val minC = min(color.red, min(color.green, color.blue))
        return (maxC + minC) * 0.5f
    }

    private fun saturationOf(color: Color): Float {
        val maxC = max(color.red, max(color.green, color.blue))
        val minC = min(color.red, min(color.green, color.blue))
        val delta = maxC - minC
        if (delta == 0f) return 0f
        val l = (maxC + minC) * 0.5f
        return delta / (1f - abs(2f * l - 1f))
    }

    private fun rgbDistance(a: Color, b: Color): Float {
        val dr = a.red - b.red
        val dg = a.green - b.green
        val db = a.blue - b.blue
        return sqrt(dr * dr + dg * dg + db * db)
    }

    private fun isPurple(color: Color): Boolean =
        saturationOf(color) >= 0.15f && hueOf(color) in 255f..315f

    private fun b64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun signedEnvelope(privateKey: PrivateKey, payload: JSONObject): JSONObject {
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(privateKey)
            update(bytes)
        }.sign()
        return JSONObject()
            .put("payload", b64Url(bytes))
            .put("signature", b64Url(sig))
    }
}
