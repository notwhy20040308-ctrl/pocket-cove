package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BacklogIssueKeysTest {
    private val issue = BacklogIssueParser.parseIssue(JSONObject("""
        {"id":"ISS-550","title":"Fix","project":"old","display_id":"AP-457",
         "legacy_id":"ISS-550","key_prefix":"AP","issue_number":457}
    """))!!

    @Test fun aliasAndLegacySearchAndBatch() {
        assertEquals("AP-457", issue.displayKey())
        assertEquals(issue, BacklogIssueParser.parseIssue(BacklogIssueParser.issueToJson(issue)))
        val hub = BacklogModels.ProjectHubState(issues = listOf(issue))
        for (key in listOf("ap-457", "ISS-550")) {
            assertEquals("AP-457", hub.drawerGroups(HubDrawerTab.Issues, key).flatMap { it.entries }.single().id)
        }
        val batch = BacklogModels.BatchTrainItem("B", "new", "Release", "released", listOf(issue.id))
        assertEquals(listOf("AP-457 · Fix"), BacklogModels.hubOverview(hub.issues, emptyList(), listOf(batch)).releases.single().issueTitles)
    }

    @Test fun allPermutationsRespectPrefixNumberAndTieBreak() {
        val rows = listOf(issue, issue.copy(id = "ISS-549", keyPrefix = "ap"),
            BacklogModels.IssueItem("AP-9", "p", "a"), BacklogModels.IssueItem("AP-X", "p", "b"),
            BacklogModels.IssueItem("APM-999", "p", "c"), BacklogModels.IssueItem("ISS-999", "p", "d"))
        fun permute(prefix: List<BacklogModels.IssueItem>, rest: List<BacklogModels.IssueItem>) {
            if (rest.isEmpty()) assertEquals(rows, BacklogIssueParser.filterAndSortIssues(prefix, "all", HubIssueSortMode.NUMBER_DESC))
            rest.forEach { permute(prefix + it, rest - it) }
        }
        permute(emptyList(), rows)
    }

    @Test fun outlineRecognizesLargeNumbersAndSkipsStandards() {
        assertEquals("AP2-123456 · APM-001", distillOutlineTitle("[UTF-8 SHA-256 ISO-1 RFC-9 HTTP-2 ERR-5 AP2-123456 APM-001] title").badge)
    }
}
