package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDeskTest {
    private val home = HostEntry("a", "PC", gatewayId = "home")
    private val office = HostEntry("b", "PC", gatewayId = "work")
    private val index = HostIndex("a", listOf(home, office))

    @Test fun deviceHeadingDoesNotRepeatTheDefaultNumberOrHideDifferentAliases() {
        assertEquals("PC #1", home.copy(alias = "").deskHeading())
        assertEquals("PC #1", home.copy(alias = "PC #1").deskHeading())
        assertEquals("Studio", home.copy(alias = "Studio", shortLabel = "Studio").deskHeading())
        assertEquals("#3  Office", office.copy(alias = "Office", slotNumber = 3).deskHeading())
    }

    @Test fun olderDesktopPagesUseRawOffsetsAndNeverConfuseSameIdFromAnotherPc() {
        fun row(gateway: String, sid: String) = DeskSession(
            DeviceSessionTarget(gateway, sid),
            PocketModels.SessionItem().apply { id = sid; raw = JSONObject().put("id", sid) },
        )
        val initial = listOf(row("work", "codex:a"), row("work", "codex:pin"))
        val first = DeskPage(initial, true, 1)
        val query = DeviceDirectoryQuery(" R&D + 测试 ", 1, 40)
        assertTrue(query.path.contains("limit=40&offset=1&q=R%26D+%2B+%E6%B5%8B%E8%AF%95"))
        assertEquals(3, query.nextOffset(JSONObject().put("hasMore", true), 2))
        assertNull(query.nextOffset(JSONObject().put("hasMore", true), 0))
        assertNull(query.nextOffset(JSONObject().put("hasMore", false), 40))
        val sparse = JSONObject().put("scope", "directory").put("hasMore", true).put("nextOffset", 501)
        assertEquals(501, query.nextOffset(sparse, 0))
        assertNull(query.nextOffset(sparse.put("nextOffset", 1), 0))
        val legacy = JSONObject().put("hasMore", false).put("partial", true)
        assertEquals(320, DeviceDirectoryQuery("", 280, 40).nextOffset(legacy, 40))
        assertNull(DeviceDirectoryQuery("", 320, 40).nextOffset(legacy, 0))
        val extra = DeskPage(listOf(row("work", "codex:pin"), row("work", "codex:b")), false)
        val joined = first.appendPage(office, extra)
        assertEquals(listOf("codex:a", "codex:pin", "codex:b"), joined.rows.map { it.target.sessionId })
        assertNull(joined.nextOffset)
        assertTrue(runCatching { first.appendPage(office, DeskPage(listOf(row("home", "codex:b")), false)) }.isFailure)
    }


    @Test
    fun pausedComputerIsExcludedFromBothBadgeAndBackgroundUntilSelected() {
        val quiet = office.copy(liveWatch = false, pendingCount = 7, runningCount = 2)
        val hostIndex = index.copy(hosts = listOf(home.copy(liveWatch = false), quiet))
        assertEquals(listOf("a"), hostIndex.watchedHosts().map { it.hostId })
        assertEquals(0, hostIndex.otherHostsPendingCount())
        assertEquals(0, hostIndex.otherHostsAttentionCount())
        assertEquals(listOf(quiet), hostIndex.watchedHosts("b"))
        val watched = index.copy(hosts = listOf(home, quiet.copy(liveWatch = true)))
        assertEquals(7, watched.otherHostsPendingCount())
        assertEquals(9, watched.otherHostsAttentionCount())
    }

    @Test fun samePcDeepPickSuppliesTheActualRowAndSurvivesNeitherRebindNorPaneSwitch() {
        val session = PocketModels.SessionItem().apply {
            id = "codex:deep"
            writable = true
            raw = JSONObject().put("id", id)
        }
        val local = DeskSession(DeviceSessionTarget("home", session.id), session)
        val remote = DeskSession(DeviceSessionTarget("work", session.id), session)
        assertEquals(session, index.secondaryDeskRow(local, session.id)?.item)
        assertNull(index.secondaryDeskRow(local, "codex:other"))
        assertNull(index.secondaryDeskRow(local, null))
        assertNull(index.secondaryDeskRow(remote, session.id))
        assertEquals(remote, index.secondaryDeskRow(remote, null))
        assertNull(index.copy(hosts = listOf(home.copy(gatewayId = "replacement"), office)).secondaryDeskRow(local, session.id))
    }

    @Test
    fun splitKeepsSameSessionIdOnAnotherComputerAndRejectsRepairedSlots() {
        val target = DeviceSessionTarget("work", "codex:same")
        assertEquals(office, index.resolveDeskHost(target))
        assertNull(index.copy(hosts = listOf(home, office.copy(gatewayId = "home"))).resolveDeskHost(target))
        assertNull(index.copy(hosts = listOf(home.copy(gatewayId = "WORK"), office)).resolveDeskHost(target))
        assertNull(index.copy(hosts = listOf(home)).resolveDeskHost(target))
    }

    @Test
    fun pendingAndPinnedSessionsStayVisibleAcrossAnOfflineRefresh() {
        fun row(id: String, pinned: Boolean = false) = DeskSession(
            DeviceSessionTarget("work", id),
            PocketModels.SessionItem().apply {
                this.id = id
                status = if (pinned) "running" else "idle"
                raw = org.json.JSONObject().put("pinned", pinned)
            },
        )
        val card = PendingInteraction(1, "pi_1", 2, "codex:pending", "codex", "approval", "pending")
        val fresh = DeskSnapshot().refresh(
            DeskPage(listOf(row("codex:other"), row("codex:pin", true), row("codex:pending")), false),
            GroupDirectory(3),
            PendingPage("f", 1, listOf(card), null),
        )
        val cache = fresh.refresh(null, null, null)
        assertTrue(cache.cached)
        assertEquals(1, cache.runningCount)
        assertEquals(listOf("codex:pending", "codex:pin", "codex:other"), cache.rows.map { it.target.sessionId })
    }

    @Test
    fun olderSessionPageCannotReplaceNewerTitleOrRunningState() {
        fun page(time: Long, title: String, state: String): DeskPage {
            val item = PocketModels.SessionItem().apply {
                id = "codex:same"
                displayTitle = title
                status = state
                timestampMs = time
            }
            return DeskPage(listOf(DeskSession(DeviceSessionTarget("home", item.id), item)), false)
        }
        val current = DeskSnapshot(page = page(32, "Complete", "idle"))
        val stale = current.refresh(page(18, "In progress", "running"), GroupDirectory(1), PendingPage("f", 1, emptyList(), null))
        assertEquals("Complete", stale.rows.single().projection.displayTitle)
        assertEquals(0, stale.runningCount)
        assertTrue(stale.partial)
    }

    @Test
    fun missingPageStillOpensThePendingSessionOnItsOwnGateway() {
        val card = PendingInteraction(1, "pi_1", 2, "codex:outside", "codex", "approval", "pending")
        val snapshot = DeskSnapshot(pending = PendingPage("feed", 3, listOf(card, card.copy(interactionId = "pi_2")), null))
        val row = snapshot.sessionsFor(office).single()
        assertEquals(DeviceSessionTarget("work", "codex:outside"), row.target)
        assertEquals(office, index.resolveDeskHost(row.target))
        assertEquals("codex:outside", row.item.id)
        assertNull(snapshot.runningCount)
    }

    @Test
    fun missingAndPartialReviewFeedsAreDistinctFromAnEmptyLedger() {
        val unknown = DeskReviewList()
        val empty = unknown.onResponse(JSONObject("""{"ok":true,"items":[],"total":0}"""), "v1")
        assertEquals(0, empty.count)
        assertEquals(ReviewStatus.CURRENT, empty.status)
        assertEquals(ReviewStatus.NOT_CONFIGURED, empty.onFailure(configured = false).status)
        assertNull(empty.onFailure(configured = false).count)
        assertNull(unknown.onResponse(JSONObject("""{"ok":true}"""), null).count)
        assertNull(unknown.onResponse(JSONObject("""{"ok":true,"items":[],"partial":true}"""), null).count)
        val page = JSONObject("""{"ok":true,"total":3,"items":[
            {"id":"ISS-1","status":"pending_acceptance","title":"Sign off"},
            {"id":"ISS-2","status":"open"}
        ]}""")
        val partial = unknown.onResponse(page, "v2")
        assertEquals(1, partial.count)
        assertEquals("ISS-1 Sign off", partial.preview)
        assertEquals(ReviewStatus.PARTIAL, partial.status)
        val cached = partial.onFailure()
        assertEquals(1, cached.count)
        assertEquals(ReviewStatus.CACHED, cached.status)
    }

    @Test
    fun failedAndOlderResponsesRetainNewerGroupsAndPendingItemsWithPartialStatus() {
        val current = DeskSnapshot(groups = GroupDirectory(9), pending = PendingPage("feed", 4, emptyList(), null))
        val result = current.refresh(null, GroupDirectory(7), PendingPage("feed", 3, emptyList(), null))
        assertEquals(9L, result.groups?.revision)
        assertEquals(4L, result.pending?.seq)
        assertTrue(result.partial)
        assertEquals(5L, result.refresh(null, null, PendingPage("feed", 5, emptyList(), null)).pending?.seq)
    }
}
