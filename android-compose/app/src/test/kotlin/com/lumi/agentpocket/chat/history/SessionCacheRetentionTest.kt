package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & contract tests for ISS-272 (P-1NG) and P-3EI storage tiering & bounded LRU hardening:
 * - Mobile local session cache retention policy (7d / 14d default / 30d / unlimited)
 * - 800-header cap with pinned session protection
 * - Dual row + byte-budget LRU pruning with pinned age exemption & unpinned-first eviction
 * - Latest-80 message persistence cap preserving nextBefore/hasMore without mutating caller JSONObject
 * - Orphan KV fragment recycling, non-empty draft preservation, arch_section 32-entry cap, and terminal op states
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
    fun relaxedSafetyCapAndPinnedHeadersProtectOldPinnedSessionsUpTo800() {
        assertEquals(800, PocketStore.MAX_SESSION_HEADERS_CACHE)
        assertEquals(800, SessionCacheRetention.MAX_SESSION_HEADERS_CACHE)
        assertEquals(500, PocketStore.MAX_SKELETON_CACHE)
        assertEquals(500, PocketStore.MAX_BODY_CACHE)
        assertEquals(48L * 1024L * 1024L, PocketStore.MAX_BODY_CACHE_BYTES)
        assertEquals(16L * 1024L * 1024L, PocketStore.MAX_SKELETON_CACHE_BYTES)
        assertEquals(PocketStore.MAX_BODY_CACHE_BYTES, SessionCacheRetention.MAX_BODY_CACHE_BYTES)
        assertEquals(PocketStore.MAX_SKELETON_CACHE_BYTES, SessionCacheRetention.MAX_SKELETON_CACHE_BYTES)
        assertEquals(80, PocketStore.MAX_PERSISTED_MESSAGES_PER_SESSION)
        assertEquals(32, PocketStore.MAX_ARCH_SECTION_CACHE_ENTRIES)

        val now = 1_000_000_000L
        val entries = (1..505).associate { idx -> "s_$idx" to (now - idx * 1_000L) }
        val pruned = SessionCacheRetention.selectSessionsToPrune(entries, now, retentionDays = 0)
        assertEquals(5, pruned.size)
        assertEquals(setOf("s_501", "s_502", "s_503", "s_504", "s_505"), pruned)

        // 810 sessions: 5 very old pinned sessions + 805 much newer unpinned sessions -> all 5 pinned survive at front!
        val rawHeaders = ArrayList<JSONObject>(810)
        for (i in 1..5) {
            rawHeaders.add(
                JSONObject()
                    .put("id", "pinned_$i")
                    .put("pinned", true)
                    .put("timestampMs", 1_000L + i)
            )
        }
        for (i in 1..805) {
            rawHeaders.add(
                JSONObject()
                    .put("id", "recent_$i")
                    .put("pinned", false)
                    .put("timestampMs", 1_000_000L + i * 10L)
            )
        }
        assertEquals(1, PocketStore.extractSessionPinnedFlag(rawHeaders[0]))
        assertEquals(0, PocketStore.extractSessionPinnedFlag(rawHeaders[5]))
        assertEquals(0, PocketStore.extractSessionPinnedFlag(JSONObject().put("id", "no_flag")))

        val kept = PocketStore.selectProtectedSessionHeaders(rawHeaders, PocketStore.MAX_SESSION_HEADERS_CACHE)
        assertEquals(800, kept.size)
        val keptIds = kept.map { it.getString("id") }
        // First 5 headers are the pinned rows in descending timestamp order
        assertEquals(listOf("pinned_5", "pinned_4", "pinned_3", "pinned_2", "pinned_1"), keptIds.take(5))
        // Newest 795 unpinned rows survive; oldest 10 unpinned rows (recent_1..recent_10) are dropped
        assertTrue(keptIds.contains("recent_805"))
        assertTrue(keptIds.contains("recent_11"))
        assertFalse(keptIds.contains("recent_10"))
        assertFalse(keptIds.contains("recent_1"))
    }

    @Test
    fun boundedDiskLruExemptsPinnedFromAgeEvictionAndEvictsUnpinnedBeforePinnedOnByteCap() {
        val day = SessionCacheRetention.DAY_MS
        val now = 300L * day
        val mib = 1024L * 1024L

        val kotlinEntries = listOf(
            // Stale 40d pinned -> EXEMPT from age eviction
            SessionCacheEntry("pinned_old", lastOpenedMs = now - 40L * day, sizeBytes = 10L * mib, pinned = true),
            // Recent pinned -> kept unless pinned total alone breaches hard byte cap
            SessionCacheEntry("pinned_new", lastOpenedMs = now - 1L * day, sizeBytes = 10L * mib, pinned = true),
            // Stale 20d unpinned -> evicted by 14d age cutoff
            SessionCacheEntry("unpinned_stale", lastOpenedMs = now - 20L * day, sizeBytes = 5L * mib, pinned = false),
            // Within 14d unpinned: oldest gets evicted first when byte budget is exceeded
            SessionCacheEntry("unpinned_mid_old", lastOpenedMs = now - 5L * day, sizeBytes = 15L * mib, pinned = false),
            SessionCacheEntry("unpinned_fresh", lastOpenedMs = now - 1L * day, sizeBytes = 15L * mib, pinned = false)
        )
        val javaEntries = kotlinEntries.map {
            PocketStore.CacheRowMeta(it.sessionId, it.lastOpenedMs, it.sizeBytes, it.pinned)
        }

        // Budget = 40 MiB:
        // 1) Age eviction drops unpinned_stale (leaving 50 MiB total across 4 survivors).
        // 2) Byte budget (40 MiB) drops oldest unpinned (unpinned_mid_old, 15 MiB) -> 35 MiB <= 40 MiB.
        // 3) Both pinned sessions (including 40d-old pinned_old!) and unpinned_fresh survive.
        val expected40 = setOf("unpinned_stale", "unpinned_mid_old")
        assertEquals(
            expected40,
            SessionCacheRetention.selectSessionsToPruneByBudget(
                entries = kotlinEntries,
                nowMs = now,
                retentionDays = 14,
                maxEntries = 10,
                maxBytes = 40L * mib
            )
        )
        assertEquals(
            expected40,
            PocketStore.selectCacheIdsToEvict(javaEntries, now, 14, 10, 40L * mib).toSet()
        )

        // Tighter hard byte cap = 15 MiB:
        // All unpinned rows are evicted first, then oldest pinned (pinned_old) is evicted so total drops to 10 MiB <= 15 MiB.
        val expected15 = setOf("unpinned_stale", "unpinned_mid_old", "unpinned_fresh", "pinned_old")
        assertEquals(
            expected15,
            SessionCacheRetention.selectSessionsToPruneByBudget(
                entries = kotlinEntries,
                nowMs = now,
                retentionDays = 14,
                maxEntries = 10,
                maxBytes = 15L * mib
            )
        )
        assertEquals(
            expected15,
            PocketStore.selectCacheIdsToEvict(javaEntries, now, 14, 10, 15L * mib).toSet()
        )

        // Row cap enforcement with generous bytes: maxEntries = 2 keeps both pinned entries over newer unpinned rows.
        val expectedRowCap = setOf("unpinned_stale", "unpinned_mid_old", "unpinned_fresh")
        assertEquals(
            expectedRowCap,
            SessionCacheRetention.selectSessionsToPruneByBudget(
                entries = kotlinEntries,
                nowMs = now,
                retentionDays = 14,
                maxEntries = 2,
                maxBytes = 100L * mib
            )
        )
        assertEquals(
            expectedRowCap,
            PocketStore.selectCacheIdsToEvict(javaEntries, now, 14, 2, 100L * mib).toSet()
        )
    }

    @Test
    fun latest80MessagePersistenceCapPreservesMetadataAndNeverMutatesCallerPayload() {
        // 1. <= 80 messages: returned as-is without forcing hasMore / truncatedOnDisk
        val smallMsgs = JSONArray()
        for (i in 1..80) smallMsgs.put(JSONObject().put("id", "m$i").put("text", "msg $i"))
        val smallPayload = JSONObject()
            .put("messages", smallMsgs)
            .put("nextBefore", JSONObject.NULL)
            .put("savedAtMs", 12345L)
            .put("gatewayScope", "gw:main")
        val keptSmall = PocketStore.capSessionMessagesPayload(smallPayload)
        assertSame(smallPayload, keptSmall)
        assertEquals(80, keptSmall.getJSONArray("messages").length())
        assertFalse(keptSmall.optBoolean("truncatedOnDisk", false))
        assertTrue(keptSmall.isNull("nextBefore"))

        // 2. > 80 messages with nextBefore=null: takes tail 80, sets hasMore=true & nextBefore=oldestKept.id, zero mutation
        val largeMsgs = JSONArray()
        for (i in 1..120) largeMsgs.put(JSONObject().put("id", "msg-$i").put("text", "body $i"))
        val callerPayload = JSONObject()
            .put("messages", largeMsgs)
            .put("nextBefore", JSONObject.NULL)
            .put("savedAtMs", 99_000L)
            .put("gatewayScope", "gw:main")
            .put("eventSourceId", "src-1")
        val cappedNullCursor = PocketStore.capSessionMessagesPayload(callerPayload)
        assertNotSame(callerPayload, cappedNullCursor)
        // Caller's in-memory JSONObject & messages JSONArray remain completely intact!
        assertEquals(120, callerPayload.getJSONArray("messages").length())
        assertEquals("msg-1", callerPayload.getJSONArray("messages").getJSONObject(0).getString("id"))
        assertTrue(callerPayload.isNull("nextBefore"))
        assertFalse(callerPayload.has("hasMore"))
        assertFalse(callerPayload.has("truncatedOnDisk"))

        // Persisted payload holds exact tail 80 (msg-41..msg-120) with hasMore=true & nextBefore=msg-41
        val persistedTail = cappedNullCursor.getJSONArray("messages")
        assertEquals(80, persistedTail.length())
        assertEquals("msg-41", persistedTail.getJSONObject(0).getString("id"))
        assertEquals("msg-120", persistedTail.getJSONObject(79).getString("id"))
        assertTrue(cappedNullCursor.getBoolean("hasMore"))
        assertTrue(cappedNullCursor.getBoolean("truncatedOnDisk"))
        assertEquals("msg-41", cappedNullCursor.getString("nextBefore"))
        assertEquals(99_000L, cappedNullCursor.getLong("savedAtMs"))
        assertEquals("gw:main", cappedNullCursor.getString("gatewayScope"))
        assertEquals("src-1", cappedNullCursor.getString("eventSourceId"))

        // 3. Oldest kept message has explicit cursor -> nextBefore updated to oldest kept cursor
        val cursorMsgs = JSONArray()
        for (i in 1..95) {
            val m = JSONObject().put("id", "m-$i")
            if (i == 16) m.put("cursor", "opaque-cursor-16")
            cursorMsgs.put(m)
        }
        val payloadWithMsgCursor = JSONObject()
            .put("messages", cursorMsgs)
            .put("nextBefore", "older-cursor-1")
        val cappedWithMsgCursor = PocketStore.capSessionMessagesPayload(payloadWithMsgCursor)
        assertEquals(80, cappedWithMsgCursor.getJSONArray("messages").length())
        assertEquals("m-16", cappedWithMsgCursor.getJSONArray("messages").getJSONObject(0).getString("id"))
        assertEquals("opaque-cursor-16", cappedWithMsgCursor.getString("nextBefore"))
        assertTrue(cappedWithMsgCursor.getBoolean("hasMore"))
        assertEquals("older-cursor-1", payloadWithMsgCursor.getString("nextBefore"))

        // 4. Existing valid gateway nextBefore preserved when oldest kept message has no explicit cursor
        val payloadWithGatewayCursor = JSONObject()
            .put("messages", largeMsgs)
            .put("nextBefore", "abcd1234abcd1234.9001")
        val cappedPreservingGatewayCursor = PocketStore.capSessionMessagesPayload(payloadWithGatewayCursor)
        assertEquals(80, cappedPreservingGatewayCursor.getJSONArray("messages").length())
        assertEquals("abcd1234abcd1234.9001", cappedPreservingGatewayCursor.getString("nextBefore"))
        assertTrue(cappedPreservingGatewayCursor.getBoolean("hasMore"))
        assertTrue(cappedPreservingGatewayCursor.getBoolean("truncatedOnDisk"))
    }

    @Test
    fun orphanKvCleanupTerminalStatesAndArchSectionCapProtectNonEmptyDraftsAndUninitializedStore() {
        // Complete terminal operation state coverage
        val expectedTerminal = listOf("completed", "rejected", "cancelled", "canceled", "expired", "withdrawn", "skipped", " COMPLETED ")
        for (state in expectedTerminal) {
            assertTrue("Expected terminal state: $state", PocketStore.isTerminalOperationState(state))
        }
        val expectedActive = listOf("sending", "accepted", "queued", "applied", "uncertain", "failed", "", null)
        for (state in expectedActive) {
            assertFalse("Active state must never be pruned as terminal: $state", PocketStore.isTerminalOperationState(state))
        }

        val kv = linkedMapOf(
            "send_mode:live_sess" to "steer",
            "send_mode:active_op_sess" to "queue",
            "send_mode:orphan_sess" to "steer",
            "map_cam:live_sess" to "1.0,0,0",
            "map_cam:orphan_sess" to "1.2,40,80",
            "agent_msgs:live_sess" to "{\"messages\":[]}",
            "agent_msgs:orphan_sess" to "{\"messages\":[]}",
            // Non-empty drafts MUST NEVER be deleted even if orphan!
            "draft:orphan_text" to "{\"sessionId\":\"orphan_text\",\"text\":\"important unsent note\",\"revision\":2,\"updatedAtMs\":10}",
            "draft:orphan_raw_text" to "plain unsent draft",
            "draft:orphan_locked_op" to "{\"sessionId\":\"orphan_locked_op\",\"text\":\"\",\"pendingOperationId\":\"op-99\"}",
            // Empty drafts for orphan sessions CAN be recycled; empty drafts for live sessions are kept
            "draft:orphan_empty_str" to "   ",
            "draft:orphan_empty_json" to "{\"sessionId\":\"orphan_empty_json\",\"text\":\"  \",\"revision\":3,\"updatedAtMs\":20}",
            "draft:live_sess" to "{\"sessionId\":\"live_sess\",\"text\":\"\",\"revision\":1,\"updatedAtMs\":5}",
            // Unrelated KV keys are never touched
            "theme_night" to "1",
            "etag_sessions" to "\"abc\""
        )

        // Empty activeSessionIds (uninitialized / empty sessions_tbl) must NEVER wipe any KV key!
        assertTrue(PocketStore.selectOrphanKvKeysToPrune(kv, emptySet()).isEmpty())

        val prunedKeys = PocketStore.selectOrphanKvKeysToPrune(kv, setOf("live_sess", "active_op_sess")).toSet()
        assertEquals(
            setOf(
                "send_mode:orphan_sess",
                "map_cam:orphan_sess",
                "agent_msgs:orphan_sess",
                "draft:orphan_empty_str",
                "draft:orphan_empty_json"
            ),
            prunedKeys
        )

        // Architecture section cache cap (max 32 newest entries across arch_section_v1: and arch_section:)
        val archKeysNewestFirst = (1..40).map { idx ->
            if (idx % 2 == 0) "arch_section_v1:agent-pocket:sec-$idx" else "arch_section:legacy-$idx"
        } + listOf("arch_manifest_v1:agent-pocket:human", "unrelated_key")
        val prunedArch = PocketStore.selectArchSectionKeysToPrune(archKeysNewestFirst, PocketStore.MAX_ARCH_SECTION_CACHE_ENTRIES)
        assertEquals(8, prunedArch.size)
        assertEquals("arch_section:legacy-33", prunedArch.first())
        assertEquals("arch_section_v1:agent-pocket:sec-40", prunedArch.last())
        assertFalse(prunedArch.contains("arch_manifest_v1:agent-pocket:human"))
        assertFalse(prunedArch.contains("unrelated_key"))
    }
}
