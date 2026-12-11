package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

class HostAndGroupTest {
    @Test fun migrationKeepsOriginalDatabaseAndSwitchUsesIndependentCache() {
        val legacy = HostIndex.decode(null)
        assertEquals("agent-pocket.sqlite3", HostIndex.database(legacy.active))
        val second = "a41e9fd5-5002-45fd-bfa4-e8fe1a663dc1"
        val switched = legacy.copy(hosts = legacy.hosts + HostEntry(second, "工作站")).select(second)
        val restored = HostIndex.decode(switched.encode())
        assertEquals(switched, restored)
        assertNotEquals(HostIndex.database(legacy.active), HostIndex.database(restored.active))
        assertEquals(legacy.active, restored.select(legacy.active).active)
        assertThrows(IllegalArgumentException::class.java) { restored.select("absent") }
    }

    @Test fun pairingPreservesIndependentLanAndTailnetAddresses() {
        val raw = "agentpocket://pair?lan=http://10.0.0.2:8899&tailscale=http://100.66.0.2:8899&key=synthetic-fixture-key"
        val payload = (parseAgentPocketPairingUri(raw) as PairingParseResult.Valid).payload
        assertEquals("http://10.0.0.2:8899", payload.lanBase)
        assertEquals("http://100.66.0.2:8899", payload.tailscaleUrl)
        assertTrue(parseAgentPocketPairingUri(raw.replace("http://100", "file://100")) is PairingParseResult.Invalid)
    }

    @Test fun relaySignsOnlyDeclaredGroupingCommands() {
        for (suffix in listOf("", "/batch-assign", "/ai-plan", "/ai-apply", "/undo"))
            assertTrue(PocketRelay.isAllowedPostTarget(GROUPS_PATH + suffix))
        assertFalse(PocketRelay.isAllowedPostTarget(GROUPS_PATH + "/../stream"))
        assertFalse(PocketRelay.isAllowedPostTarget(GROUPS_PATH + "/undo?extra=1"))
    }

    @Test fun partialDirectoryPreservesCompleteCacheUntilRecovery() {
        fun snapshot(partial: Boolean) = JSONObject().put("revision", 2L).put("groups", org.json.JSONArray())
            .put("assignments", JSONObject()).put("members", JSONObject()).put("canUndo", false).put("partial", partial)
        val cache = mutableMapOf<String, String>()
        val ready = snapshot(false)
        cache.putAll(GroupDirectoryCache.updates(GroupDirectory.parse(ready), ready.toString()))
        val interrupted = snapshot(true)
        cache.putAll(GroupDirectoryCache.updates(GroupDirectory.parse(interrupted), interrupted.toString()))
        assertEquals(ready.toString(), cache[GroupDirectoryCache.complete])
        assertEquals(interrupted.toString(), cache[GroupDirectoryCache.partial])
        val recovered = snapshot(false).put("revision", 3L)
        cache.putAll(GroupDirectoryCache.updates(GroupDirectory.parse(recovered), recovered.toString()))
        assertEquals(recovered.toString(), cache[GroupDirectoryCache.complete])
        assertEquals("", cache[GroupDirectoryCache.partial])
    }

    @Test fun deckReadsOverlappingApprovalAndRunningFacts() {
        val json = JSONObject("""{"revision":7,"canUndo":false,"groups":[{"groupId":"a","name":"Parallel","pinned":false,
          "sortOrder":1,"runningCount":5,"pendingCount":1,"totalCount":5,"leadSessionId":"demo:one","focusPreview":"Review",
          "workerSessionIds":["demo:two"]}],"assignments":{"demo:one":"a","demo:two":"a"},
          "members":{"demo:two":{"id":"demo:two","active":true,"pending":true,"pendingTitle":"Review"}}}""")
        val directory = GroupDirectory.parse(json)
        val group = directory.groups.single()
        assertEquals(5, group.runningCount)
        assertEquals(1, group.pendingCount)
        assertEquals("demo:one", group.leadId)
        assertEquals(setOf("demo:two"), group.workerIds)
        assertTrue(directory.members.getValue("demo:two").pending)
        assertTrue(directory.members.getValue("demo:two").active)
        val path = GROUPS_PATH + "/b16e6aaa-f34d-499d-b65b-15db8a6bfbd1/archive-completed"
        assertTrue(PocketRelay.isAllowedPostTarget(path))
        assertFalse(PocketRelay.isAllowedPostTarget(path + "?confirm=true"))
    }

    @Test fun authoritativeDirectoryProjectsPinsOrderAndAssignments() {
        val snapshot = GroupDirectory.parse(JSONObject("""{"revision":7,"canUndo":true,"groups":[
            {"groupId":"a","name":"备用","pinned":false,"sortOrder":1},
            {"groupId":"b","name":"工作","pinned":true,"sortOrder":2}],
            "assignments":{"demo:one":"b"}}"""))
        assertEquals(listOf("b", "a"), snapshot.groups.map { it.id })
        assertEquals("b", snapshot.assignments["demo:one"])
        assertNull(snapshot.assignments["demo:two"])
        assertTrue(snapshot.canUndo)
        assertEquals(7L, snapshot.revision)
    }

    @Test fun identicalDirectoryPayloadsAreStructurallyEqualAcrossParses() {
        val raw = """{"revision":12,"canUndo":false,"groups":[{"groupId":"g1","name":"核心开发","pinned":true,
          "sortOrder":0,"runningCount":1,"pendingCount":0,"totalCount":2,"leadSessionId":"codex:1","focusPreview":"修复卡顿",
          "workerSessionIds":["codex:2"]}],"assignments":{"codex:1":"g1","codex:2":"g1"},
          "members":{"codex:1":{"id":"codex:1","agent":"codex","title":"主控","summary":"推进中","active":true,"pinned":true,"updatedAt":"2026-12-03T07:00:00Z"}}}"""
        val first = GroupDirectory.parse(JSONObject(raw))
        val second = GroupDirectory.parse(JSONObject(raw))
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        assertEquals("主控", first.members.getValue("codex:1").title)
        assertTrue(first.members.getValue("codex:1").pinned)
    }

    @Test fun groupColorAccentMapsKnownAndFallbackTokensAcrossSkins() {
        for (night in listOf(false, true)) {
            for (paper in listOf(false, true)) {
                val sky = groupColorAccent("sky", "g1", paper, night)
                val cream = groupColorAccent("cream", "g2", paper, night)
                val mint = groupColorAccent("mint", "g3", paper, night)
                // Every mode (including Liquid Glass night) must keep all 3 group swatch/rail colors visually distinct.
                assertEquals("3 distinct group accents for paper=$paper night=$night", 3, setOf(sky, cream, mint).size)
                if (paper) {
                    assertEquals(resolvePaperUiSkinTokens(night = night, palette = "sky").colors.accent, sky)
                    assertEquals(resolvePaperUiSkinTokens(night = night, palette = "cream").colors.accent, cream)
                    assertEquals(resolvePaperUiSkinTokens(night = night, palette = "mint").colors.accent, mint)
                } else if (!night) {
                    assertEquals(resolveGlassUiSkinTokens(night = false, palette = "sky").colors.accent, sky)
                    assertEquals(resolveGlassUiSkinTokens(night = false, palette = "cream").colors.accent, cream)
                    assertEquals(resolveGlassUiSkinTokens(night = false, palette = "mint").colors.accent, mint)
                }
                // Unknown token deterministically maps to one of the 3 palette accents
                val fallback = groupColorAccent("accent", "custom-group", paper, night)
                assertTrue(fallback in setOf(sky, cream, mint))
                assertEquals(fallback, groupColorAccent("accent", "custom-group", paper, night))
            }
        }
    }

    @Test fun deckActionsWireCreateAndEditGroupCallbacks() {
        var created = 0
        var editedId = ""
        val group = SessionGroup(id = "g-1", name = "核心开发", pinned = true, order = 0, colorToken = "mint", runningCount = 1, totalCount = 3)
        val deck = DeckActions(
            initialDirectory = GroupDirectory(revision = 4L, groups = listOf(group)),
            initialHost = "主力 PC",
            initialHostCount = 1,
            initialOnline = true,
            hosts = {},
            organize = {},
            archive = {},
            openMember = {},
            createGroup = { created++ },
            editGroup = { editedId = it.id },
        )
        deck.createGroup()
        deck.editGroup(group)
        assertEquals(1, created)
        assertEquals("g-1", editedId)
    }
}
