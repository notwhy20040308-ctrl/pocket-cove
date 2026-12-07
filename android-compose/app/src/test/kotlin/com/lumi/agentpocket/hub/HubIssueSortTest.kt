package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HubIssueSortTest {

    private fun issue(
        id: String,
        severity: String = "p1",
        status: String = "open",
        createdAt: String = "2026-11-20T08:00:00Z",
        updatedAt: String = "",
        closedAt: String = ""
    ) = BacklogModels.IssueItem(
        id = id,
        project = "agent-pocket",
        title = "Issue $id",
        severity = severity,
        status = status,
        createdAt = createdAt,
        updatedAt = updatedAt,
        closedAt = closedAt
    )

    @Test
    fun closedTabInRecentModePrioritizesLatestClosedP1OverOlderP0() {
        val issues = listOf(
            issue("ISS-083", severity = "p0", status = "closed", updatedAt = "2026-11-18T12:00:00Z"),
            issue("ISS-101", severity = "p0", status = "closed", updatedAt = "2026-11-22T09:00:00Z"),
            issue("ISS-102", severity = "p0", status = "closed", updatedAt = "2026-11-24T10:00:00Z"),
            issue("ISS-144", severity = "p1", status = "closed", updatedAt = "2026-11-28T16:00:00Z"),
            issue("ISS-151", severity = "p2", status = "closed", updatedAt = "2026-11-28T19:00:00Z"),
            issue("ISS-149", severity = "p1", status = "closed", updatedAt = "2026-11-28T18:00:00Z"),
            issue("ISS-152", severity = "p1", status = "open", updatedAt = "2026-11-28T19:30:00Z"),
            issue("ISS-050", severity = "p0", status = "wontfix", updatedAt = "2026-11-28T20:00:00Z")
        )

        val closedHub = BacklogModels.hubIssues(issues, "closed", HubIssueSortMode.RECENT)
        assertEquals(
            listOf("ISS-151", "ISS-149", "ISS-144", "ISS-102", "ISS-101", "ISS-083"),
            closedHub.map { it.id }
        )

        // Default overload behaves identically to RECENT
        assertEquals(
            closedHub.map { it.id },
            BacklogModels.hubIssues(issues, "closed").map { it.id }
        )
    }

    @Test
    fun closedTabUsesClosedAtBeforeUpdatedAtAndCreatedAtWithTimezoneAccuracy() {
        val issues = listOf(
            // 2026-11-28T10:30:00Z expressed in +08:00 -> 18:30+08:00
            issue(
                id = "ISS-140",
                severity = "p0",
                status = "closed",
                updatedAt = "2026-11-28T18:30:00+08:00"
            ),
            // 2026-11-28T11:00:00Z (strictly newer than 18:30+08:00 despite smaller wall-clock hour)
            issue(
                id = "ISS-145",
                severity = "p1",
                status = "closed",
                updatedAt = "2026-11-28T11:00:00Z"
            ),
            // Explicit closedAt takes precedence over older updatedAt (2026-11-28T12:00:00Z = 07:00-05:00)
            issue(
                id = "ISS-148",
                severity = "p2",
                status = "closed",
                updatedAt = "2026-11-25T00:00:00Z",
                closedAt = "2026-11-28T07:00:00-05:00"
            ),
            // Falls back to createdAt when both closedAt and updatedAt are blank (2026-11-28T10:45:00Z)
            issue(
                id = "ISS-142",
                severity = "p1",
                status = "closed",
                createdAt = "2026-11-28T10:45:00Z",
                updatedAt = ""
            )
        )

        val sorted = BacklogModels.filterAndSortIssues(issues, "closed", HubIssueSortMode.RECENT)
        assertEquals(
            listOf("ISS-148", "ISS-145", "ISS-142", "ISS-140"),
            sorted.map { it.id }
        )
    }

    @Test
    fun equalInstantAcrossTimezonesBreaksTiesByIssueNumberDescending() {
        val issues = listOf(
            issue("ISS-9", severity = "p0", status = "closed", updatedAt = "2026-11-28T18:00:00+08:00"),
            issue("ISS-150", severity = "p2", status = "closed", updatedAt = "2026-11-28T10:00:00Z"),
            issue("ISS-151", severity = "p1", status = "closed", updatedAt = "2026-11-28T05:00:00-05:00"),
            issue("ISS-102", severity = "p0", status = "closed", updatedAt = "2026-11-28T10:00:00.000Z")
        )

        val sorted = BacklogModels.hubIssues(issues, "closed", HubIssueSortMode.RECENT)
        assertEquals(listOf("ISS-151", "ISS-150", "ISS-102", "ISS-9"), sorted.map { it.id })
    }

    @Test
    fun activeAndAllTabsKeepActiveSeverityOrderWhileClosedHalfSortsByTimeOnly() {
        val issues = listOf(
            issue("ISS-101", severity = "p0", status = "closed", updatedAt = "2026-11-20T10:00:00Z"),
            issue("ISS-150", severity = "p2", status = "closed", updatedAt = "2026-11-28T19:00:00Z"),
            issue("ISS-148", severity = "p1", status = "closed", updatedAt = "2026-11-28T17:00:00Z"),
            issue("ISS-155", severity = "p1", status = "open", updatedAt = "2026-11-28T19:30:00Z"),
            issue("ISS-120", severity = "p0", status = "open", updatedAt = "2026-11-27T10:00:00Z"),
            issue("ISS-154", severity = "p0", status = "in_batch", updatedAt = "2026-11-28T12:00:00Z"),
            issue("ISS-153", severity = "p2", status = "open", updatedAt = "2026-11-28T19:40:00Z")
        )

        val active = BacklogModels.hubIssues(issues, "active", HubIssueSortMode.RECENT)
        assertEquals(listOf("ISS-154", "ISS-120", "ISS-155", "ISS-153"), active.map { it.id })

        val all = BacklogModels.hubIssues(issues, "all", HubIssueSortMode.RECENT)
        assertEquals(
            listOf("ISS-154", "ISS-120", "ISS-155", "ISS-153", "ISS-150", "ISS-148", "ISS-101"),
            all.map { it.id }
        )
    }

    @Test
    fun numberDescModeParsesNumericIdsAccuratelyAndFallsBackLexicographically() {
        assertEquals(151L, BacklogIssueParser.extractIssueNumber("ISS-151"))
        assertEquals(9L, BacklogIssueParser.extractIssueNumber("ISS-009"))
        assertEquals(9L, BacklogIssueParser.extractIssueNumber("ISS-9"))
        assertEquals(42L, BacklogIssueParser.extractIssueNumber("iss-42"))
        assertNull(BacklogIssueParser.extractIssueNumber("LOCAL-ISS-ABCD12"))
        assertNull(BacklogIssueParser.extractIssueNumber("custom-note"))

        val issues = listOf(
            issue("ISS-9", severity = "p0", status = "open", updatedAt = "2026-11-28T20:00:00Z"),
            issue("ISS-102", severity = "p1", status = "closed", updatedAt = "2026-11-24T10:00:00Z"),
            issue("ISS-99", severity = "p2", status = "open", updatedAt = "2026-11-21T10:00:00Z"),
            issue("ISS-151", severity = "p1", status = "closed", updatedAt = "2026-11-28T19:00:00Z"),
            issue("LOCAL-ISS-ALPHA", severity = "p0", status = "open", updatedAt = "2026-11-28T21:00:00Z"),
            issue("LOCAL-ISS-ZETA", severity = "p2", status = "open", updatedAt = "2026-11-28T10:00:00Z")
        )

        val allByNum = BacklogModels.hubIssues(issues, "all", HubIssueSortMode.NUMBER_DESC)
        assertEquals(
            listOf("ISS-151", "ISS-102", "ISS-99", "ISS-9", "LOCAL-ISS-ZETA", "LOCAL-ISS-ALPHA"),
            allByNum.map { it.id }
        )

        val activeByNum = BacklogModels.hubIssues(issues, "active", HubIssueSortMode.NUMBER_DESC)
        assertEquals(
            listOf("ISS-99", "ISS-9", "LOCAL-ISS-ZETA", "LOCAL-ISS-ALPHA"),
            activeByNum.map { it.id }
        )

        val closedByNum = BacklogModels.hubIssues(issues, "closed", HubIssueSortMode.NUMBER_DESC)
        assertEquals(listOf("ISS-151", "ISS-102"), closedByNum.map { it.id })
    }

    @Test
    fun parseAndSerializeIssuePreservesClosedAtAndSortModeToggleRoundTrips() {
        val snakeJson = JSONObject()
            .put("id", "ISS-152")
            .put("project", "agent-pocket")
            .put("title", "排序修复")
            .put("status", "closed")
            .put("updated_at", "2026-11-28T18:00:00Z")
            .put("closed_at", "2026-11-28T19:15:00+08:00")
        val parsedSnake = BacklogModels.parseIssue(snakeJson)!!
        assertEquals("2026-11-28T19:15:00+08:00", parsedSnake.closedAt)

        val serialized = BacklogModels.issueToJson(parsedSnake)
        assertEquals("2026-11-28T19:15:00+08:00", serialized.optString("closed_at"))
        assertEquals(parsedSnake.closedAt, BacklogModels.parseIssue(serialized)!!.closedAt)

        val camelJson = JSONObject()
            .put("id", "ISS-153")
            .put("title", "驼峰兼容")
            .put("status", "closed")
            .put("closedAt", "2026-11-28T19:30:00Z")
        assertEquals("2026-11-28T19:30:00Z", BacklogModels.parseIssue(camelJson)!!.closedAt)

        assertEquals(HubIssueSortMode.NUMBER_DESC, HubIssueSortMode.RECENT.toggled())
        assertEquals(HubIssueSortMode.RECENT, HubIssueSortMode.NUMBER_DESC.toggled())
        assertEquals(HubIssueSortMode.NUMBER_DESC, HubIssueSortMode.fromKey("NUMBER_DESC"))
        assertEquals(HubIssueSortMode.RECENT, HubIssueSortMode.fromKey("unknown"))
        assertEquals(HubIssueSortMode.RECENT, HubIssueSortMode.fromKey(null))
    }
}
