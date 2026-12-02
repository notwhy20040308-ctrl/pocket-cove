package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & contract tests for ISS-272 (P-1NG):
 * Mobile local session cache retention policy (7d / 14d default / 30d / unlimited),
 * last-opened touch semantics, relaxed safety caps, and dual-skin Settings wiring.
 */
class SessionCacheRetentionTest {

    @Test
    fun defaultRetentionIs14DaysAndParsingNormalizesAllTiers() {
        assertEquals(SessionCacheRetention.DAYS_14, SessionCacheRetention.DEFAULT)
        assertEquals(14, SessionCacheRetention.DEFAULT.days)
        assertEquals(14, PocketStore.DEFAULT_SESSION_CACHE_RETENTION_DAYS)

        assertEquals(SessionCacheRetention.DAYS_7, SessionCacheRetention.parse("7"))
        assertEquals(SessionCacheRetention.DAYS_14, SessionCacheRetention.parse("14"))
        assertEquals(SessionCacheRetention.DAYS_30, SessionCacheRetention.parse("30"))
        assertEquals(SessionCacheRetention.UNLIMITED, SessionCacheRetention.parse("0"))
        assertEquals(SessionCacheRetention.UNLIMITED, SessionCacheRetention.parse("-1"))
        assertEquals(SessionCacheRetention.DAYS_14, SessionCacheRetention.parse(null))
        assertEquals(SessionCacheRetention.DAYS_14, SessionCacheRetention.parse(""))
        assertEquals(SessionCacheRetention.DAYS_14, SessionCacheRetention.parse("invalid"))
        assertEquals(SessionCacheRetention.DAYS_14, SessionCacheRetention.parse("99"))

        // PocketStore Java normalization matches Kotlin enum identically
        assertEquals(7, PocketStore.normalizeSessionCacheRetentionDays(7))
        assertEquals(14, PocketStore.normalizeSessionCacheRetentionDays(14))
        assertEquals(30, PocketStore.normalizeSessionCacheRetentionDays(30))
        assertEquals(0, PocketStore.normalizeSessionCacheRetentionDays(0))
        assertEquals(0, PocketStore.normalizeSessionCacheRetentionDays(-5))
        assertEquals(14, PocketStore.normalizeSessionCacheRetentionDays(99))
        assertEquals(14, PocketStore.normalizeSessionCacheRetentionDays("bad"))
        assertEquals(30, PocketStore.normalizeSessionCacheRetentionDays(" 30 "))
    }

    @Test
    fun recentlyOpenedSessionsAreNeverEvictedWhileStaleUnopenedSessionsArePruned() {
        val day = SessionCacheRetention.DAY_MS
        val now = 200L * day

        val lastOpened = linkedMapOf(
            "opened_today" to (now - 1_000L),
            "opened_7d_ago" to (now - 7L * day),
            "opened_13d23h_ago" to (now - 14L * day + 60_000L),
            "exact_14d_boundary" to (now - 14L * day),
            "stale_14d_plus_1ms" to (now - 14L * day - 1L),
            "stale_25d_ago" to (now - 25L * day),
            "stale_45d_ago" to (now - 45L * day)
        )

        // Default 14-day retention: sessions opened within 14 days MUST survive; only >14d unused are pruned
        val pruned14 = SessionCacheRetention.selectSessionsToPrune(lastOpened, now, retentionDays = 14)
        assertEquals(setOf("stale_14d_plus_1ms", "stale_25d_ago", "stale_45d_ago"), pruned14)
        assertFalse(SessionCacheRetention.shouldEvictByAge(lastOpened.getValue("opened_13d23h_ago"), now, 14))
        assertTrue(SessionCacheRetention.shouldEvictByAge(lastOpened.getValue("stale_14d_plus_1ms"), now, 14))

        // 7-day retention prunes anything older than 7 days
        val pruned7 = SessionCacheRetention.selectSessionsToPrune(lastOpened, now, retentionDays = 7)
        assertEquals(
            setOf("opened_13d23h_ago", "exact_14d_boundary", "stale_14d_plus_1ms", "stale_25d_ago", "stale_45d_ago"),
            pruned7
        )

        // 30-day retention keeps 25-day session and only prunes 45-day session
        val pruned30 = SessionCacheRetention.selectSessionsToPrune(lastOpened, now, retentionDays = 30)
        assertEquals(setOf("stale_45d_ago"), pruned30)

        // Unlimited (0): skips time-based eviction completely (0 sessions evicted even at 45d old)
        assertNull(SessionCacheRetention.cutoffEpochMs(now, 0))
        assertEquals(-1L, PocketStore.computeSessionCacheCutoffMs(now, 0))
        val prunedUnlimited = SessionCacheRetention.selectSessionsToPrune(lastOpened, now, retentionDays = 0)
        assertTrue("Unlimited retention must not evict sessions by age: $prunedUnlimited", prunedUnlimited.isEmpty())

        // Cutoff math matches between Kotlin and Java
        assertEquals(
            SessionCacheRetention.cutoffEpochMs(now, 14),
            PocketStore.computeSessionCacheCutoffMs(now, 14)
        )
    }

    @Test
    fun relaxedSafetyCapOnlyDropsOldestEntriesBeyondCeiling() {
        assertEquals(300, PocketStore.MAX_SESSION_HEADERS_CACHE)
        assertEquals(500, PocketStore.MAX_SKELETON_CACHE)
        assertEquals(500, PocketStore.MAX_BODY_CACHE)

        val now = 1_000_000_000L
        val entries = (1..505).associate { idx -> "s_$idx" to (now - idx * 1_000L) }
        val pruned = SessionCacheRetention.selectSessionsToPrune(entries, now, retentionDays = 0)
        assertEquals(5, pruned.size)
        assertEquals(setOf("s_501", "s_502", "s_503", "s_504", "s_505"), pruned)
    }

    @Test
    fun pocketStoreAndBothSettingsSkinsWireRetentionCleanly() {
        val mainRoot = File("src/main").let {
            if (it.isDirectory) it else File("app/src/main")
        }
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")

        val pocketStoreSrc = File(mainRoot, "java/com/lumi/agentpocket/PocketStore.java").readText().replace(comments, "")
        val glassSettingsSrc = File(mainRoot, "kotlin/com/lumi/agentpocket/feature/workbench/PocketSettingsSheet.kt").readText().replace(comments, "")
        val paperSettingsSrc = File(mainRoot, "kotlin/com/lumi/agentpocket/core/theme/sheet/PaperSettingsPage.kt").readText().replace(comments, "")

        // PocketStore touches updated_ms on read hits & relaxes limits & exposes retention API
        assertTrue(pocketStoreSrc.contains("touchSessionCacheRow(\"turn_bodies_tbl\""))
        assertTrue(pocketStoreSrc.contains("touchSessionCacheRow(\"turn_skeletons_tbl\""))
        assertTrue(pocketStoreSrc.contains("getSessionCacheRetentionDays()"))
        assertTrue(pocketStoreSrc.contains("setSessionCacheRetentionDays(int days)"))
        assertTrue(pocketStoreSrc.contains("pruneUnusedSessionCaches("))
        assertTrue(pocketStoreSrc.contains("updated_ms < ?"))

        // Both Liquid Glass and Paper Journal expose the retention selector
        assertTrue(glassSettingsSrc.contains("R.string.settings_session_cache_retention"))
        assertTrue(glassSettingsSrc.contains("onSelectSessionCacheRetention"))
        assertTrue(paperSettingsSrc.contains("R.string.settings_session_cache_retention"))
        assertTrue(paperSettingsSrc.contains("onSelectSessionCacheRetention"))

        // Paper Journal strictly preserves 0 GlassProbe & 0 surfaceVariant
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse(glassCall.containsMatchIn(paperSettingsSrc))
        assertFalse(paperSettingsSrc.contains("surfaceVariant"))
    }
}
