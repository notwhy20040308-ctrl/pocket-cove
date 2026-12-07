package com.lumi.agentpocket

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubagentLinkTest {
    private val target = "workbench-edge:instance-a.worker-2"
    private val expected = SubagentLink(target, "索引校对", "outbound", "message", "核查索引批次")

    private fun activity() = JSONObject().put("id", "notify").put("title", "联系校对员")
        .put("subagentLink", expected.toJson())

    private fun progress(item: JSONObject, turn: String = "current") = JSONObject()
        .put("turnId", turn).put("activities", JSONArray().put(item))

    @Test fun liveHistoryDetailsAndCacheReadTheSameTarget() {
        val snapshot = RunProgressModels.parseProgressJson(progress(activity()))
        val cached = RunProgressModels.parseProgressJson(RunProgressModels.toJson(snapshot))
        val response = JSONObject().put("sessionId", "remote:parent").put("messageId", "msg")
            .put("availability", "available").put("tools", JSONArray().put(activity()))
        val historical = turnProcessDetail("remote:parent", "msg", response)
        val detail = parseToolActivityDetail(response.put("activity", activity()), "remote:parent", "notify")
        assertEquals(expected, snapshot.activities.single().subagentLink)
        assertEquals(expected, cached.activities.single().subagentLink)
        assertEquals(expected, historical.tools.single().subagentLink)
        assertEquals(expected, detail.subagentLink)
    }

    @Test fun sparseUpdatesKeepLinksOnlyWithinTheSameTurnAndActivity() {
        val snapshot = RunProgressModels.parseProgressJson(progress(activity()))
        val sparse = activity().apply { remove("subagentLink") }
        fun updated(item: JSONObject, turn: String = "current") =
            RunProgressModels.parseProgressJson(progress(item, turn), existing = snapshot).activities.last().subagentLink
        assertEquals(expected, updated(sparse))
        assertNull(updated(sparse, "next"))
        assertNull(updated(JSONObject(sparse.toString()).put("id", "other")))
        assertNull(updated(sparse.put("subagentLink", JSONObject.NULL)))
    }

    @Test fun activityFramesHandleMissingNullAndMalformedLinks() {
        assertEquals(expected, SubagentLink.fromActivity(activity()))
        assertEquals(expected, SubagentLink.fromActivity(JSONObject(), expected))
        assertNull(SubagentLink.fromActivity(JSONObject()))
        for (invalid in listOf(JSONObject.NULL, "text", JSONObject(), JSONObject().put("targetSessionId", 42),
            JSONObject().put("targetSessionId", "  "), JSONObject().put("targetSessionId", "remote:../bad"))) {
            assertNull(SubagentLink.fromActivity(activity().put("subagentLink", invalid), expected))
        }
    }

    @Test fun navigationResolvesTheWireTargetAndRestoresTheParentReadingAnchor() = runBlocking {
        fun session(key: String) = PocketModels.SessionItem().apply {
            id = key
            capabilities.add("read")
        }
        val parent = session("remote:parent")
        var active = parent
        val nav = SessionReferenceNavigation(active = { active }, account = { 1 },
            resolve = { id -> assertEquals(target, id); session(id) }, open = { active = it },
            unavailable = { fail("Target should resolve") })
        val anchor = ReadingAnchor("msg-16", listOf("msg-17", "msg-16"), null, 0, 37, false)
        nav.follow(parent.id, requireNotNull(SubagentLink.fromActivity(activity())).targetSessionId, anchor)
        assertEquals(target, active.id)
        assertTrue(nav.back())
        assertSame(parent, active)
        assertEquals(anchor, nav.takeReading(parent.id))
    }
}
