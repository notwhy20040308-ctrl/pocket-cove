package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SessionPinTest {
    private fun session(id: String, updated: Long, pinned: Boolean, at: String? = null) =
        PocketModels.SessionItem().apply {
            this.id = id
            agent = "codex"
            projectId = id
            timestampMs = updated
            capabilities.add("pin")
            raw = JSONObject().put("pinned", pinned).put("pinnedAt", at ?: JSONObject.NULL)
        }

    private fun cachedRow(id: String, vararg caps: String) = JSONObject()
        .put("id", id).put("title", "cached title").put("projectId", "cached project")
        .put("capabilities", JSONArray(caps.toList()))

    private fun projection(row: JSONObject, pinned: Boolean) = row
        .put("pinned", pinned).put("pinnedAt", JSONObject.NULL)
        .put("pinSource", if (pinned) "native" else "mobile")

    private fun merge(cached: JSONObject, remote: JSONObject) =
        (mergeDirectoryPins(JSONArray().put(cached), JSONArray().put(remote))
            ?.getJSONObject(0) ?: cached)

    @Test fun legacyDirectoryGainsOnlyThePinCapabilityDuringProjectFailure() {
        val cached = cachedRow("lead", "read", "archive")
        val remote = projection(cachedRow("lead", "read", "steer", "pin"), true)
            .put("projectId", "different project").put("title", "different title")
        val merged = merge(cached, remote)
        assertEquals("""["read","archive","pin"]""", merged.getJSONArray("capabilities").toString())
        assertEquals(true, merged.getBoolean("pinned"))
        assertEquals("cached project", merged.getString("projectId"))
        assertEquals("cached title", merged.getString("title"))
        assertEquals(null, mergeDirectoryPins(JSONArray().put(merged), JSONArray().put(remote)))
    }

    @Test fun heldWritesRevokeOnlyPinEvenWithIdenticalPinProjection() {
        val cached = projection(cachedRow("lead", "read", "send", "pin"), true)
        val remote = projection(cachedRow("lead", "read", "steer"), true)
        val merged = merge(cached, remote)
        assertEquals("""["read","send"]""", merged.getJSONArray("capabilities").toString())
        assertEquals(true, merged.getBoolean("pinned"))
        assertEquals("native", merged.getString("pinSource"))
    }

    @Test fun partialPageKeepsAbsentPinAndAppliesExplicitCancellation() {
        val absent = projection(cachedRow("absent", "pin"), true)
        val present = projection(cachedRow("present", "pin"), true)
        val cached = JSONArray().put(absent).put(present)
        val remote = JSONArray().put(projection(cachedRow("present", "pin"), false))
        val result = mergeDirectoryPins(cached, remote)!!
        val rows = (0 until result.length()).associate { index ->
            val row = result.getJSONObject(index)
            row.getString("id") to row
        }
        assertEquals(setOf("absent", "present"), rows.keys)
        assertEquals(absent.toString(), rows.getValue("absent").toString())
        assertFalse(rows.getValue("present").getBoolean("pinned"))
        assertEquals(null, mergeDirectoryPins(result, JSONArray()))
    }

    @Test fun legacyImplicitReadAndSendSurviveAddingPin() {
        val remote = projection(cachedRow("lead", "pin"), true)
        for (writable in listOf(true, false)) {
            val cached = JSONObject().put("id", "lead").put("writable", writable)
            val result = merge(cached, remote).getJSONArray("capabilities")
            assertEquals(if (writable) """["read","send","pin"]""" else """["read","pin"]""", result.toString())
        }
    }

    @Test fun omittedPinFactsLeaveExistingStateInPlace() {
        val cached = projection(cachedRow("lead", "read", "pin"), true)
            .put("pinnedAt", "2026-11-28T12:00:00.000Z")
        val noCapabilityFact = JSONObject().put("id", "lead").put("pinSource", "mobile")
        val updated = merge(cached, noCapabilityFact)
        assertEquals("""["read","pin"]""", updated.getJSONArray("capabilities").toString())
        assertEquals(true, updated.getBoolean("pinned"))
        assertEquals(cached.getString("pinnedAt"), updated.getString("pinnedAt"))
        assertEquals("mobile", updated.getString("pinSource"))
    }

    @Test fun directChatAndDirectorySharePendingReceiptAndRollback() {
        val direct = session("off-page", 1, false).apply { capabilities.clear() }
        val confirmed = session("off-page", 1, false)
        val optimistic = session("off-page", 1, true)
        val chat = AgentPocketUiState(activeSession = direct, activePinRow = confirmed)
        assertEquals(true, "pin" in chat.chatProjection().activeSession!!.capabilities)
        val pending = chat.copy(pendingPins = mapOf(direct.id to optimistic))
        assertEquals(true, pending.chatProjection().activeSession!!.pinPending)
        assertEquals(true, pending.chatProjection().activeSession!!.pinned)
        assertEquals(true, pending.directoryProjection().sessions.single().pinned)
        assertFalse("pin" in pending.chatProjection().activeSession!!.capabilities)
        assertFalse(pending.copy(pendingPins = emptyMap()).chatProjection().activeSession!!.pinned)
        val committed = chat.copy(sessions = listOf(optimistic))
        assertEquals(true, committed.chatProjection().activeSession!!.pinned)
        assertEquals(true, committed.directoryProjection().sessions.single().pinned)
    }

    @Test fun nativeWriteReceiptReplacesTheOptimisticPinSourceAndTime() {
        val cached = projection(cachedRow("lead", "read", "pin"), true)
            .put("pinSource", "mobile").put("pinnedAt", "2026-11-28T12:00:00.000Z")
        val receipt = JSONObject().put("sessionId", "lead").put("pinned", false)
            .put("pinnedAt", JSONObject.NULL).put("pinSource", "native")
        val confirmed = confirmedSessionPin(cached, receipt)
        assertEquals("lead", confirmed.getString("id"))
        assertEquals("cached project", confirmed.getString("projectId"))
        assertEquals("native", confirmed.getString("pinSource"))
        assertEquals(JSONObject.NULL, confirmed.get("pinnedAt"))
        assertFalse(confirmed.getBoolean("pinned"))
        assertEquals("mobile", cached.getString("pinSource"))
    }

    @Test fun pinsPrecedeRecentWindowAcrossGroupings() {
        val stamp = "2026-11-28T12:00:00.000Z"
        val rows = (1..8).map { session("recent-$it", it.toLong(), false) } +
            listOf(session("b", 1, true, stamp), session("z", 9, true), session("a", 1, true, stamp))
        val expected = listOf("a", "b", "z")
        val sorted = rows.map { it.forTheme() }.sortedWith(sessionDirectoryOrder)
        assertEquals(expected, sorted.take(5).take(3).map { it.id })
        RecentGrouping.entries.forEach { grouping ->
            val groups = recentGroups(sorted, grouping, emptyMap())
            assertEquals(expected, groups.values.first().map { it.id })
            assertEquals(rows.size, groups.values.flatten().distinctBy { it.id }.size)
        }
    }

    @Test fun staleDirectoryUsesPendingChoiceUntilReceiptOrRollback() {
        val row = session("lead", 1, false)
        val pending = session("lead", 1, true)
        val state = AgentPocketUiState(sessions = listOf(row), pendingPins = mapOf("lead" to pending))
        val visible = state.directoryProjection().sessions.single()
        assertEquals(true, visible.pinned)
        assertFalse("pin" in visible.capabilities)
        assertEquals(true, state.copy(sessions = emptyList()).directoryProjection().sessions.single().pinned)
        assertFalse(state.copy(pendingPins = emptyMap()).directoryProjection().sessions.single().pinned)
    }
}
