package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProjectClassificationAndroidTest {
    @Test fun optionalProjectServiceNeverHidesLiveSessions() {
        val offline = JSONObject().put("apmAvailable", false)
        val online = JSONObject().put("apmAvailable", true)
        assertFalse(shouldKeepProjectSnapshot(true, offline, null))
        assertFalse(shouldKeepProjectSnapshot(true, offline, offline))
        assertTrue(shouldKeepProjectSnapshot(true, offline, online))
        assertTrue(shouldKeepProjectSnapshot(false, online, online))
        val fresh = org.json.JSONArray("""[{"id":"a","title":"new","projectId":"unknown","pinned":true},{"id":"b","title":"second"}]""")
        val old = org.json.JSONArray("""[{"id":"a","title":"old","projectId":"saved"},{"id":"gone"}]""")
        val rows = sessionsWithCachedProjects(fresh, old)
        assertEquals(2, rows.length())
        assertEquals("new", rows.getJSONObject(0).getString("title"))
        assertTrue(rows.getJSONObject(0).getBoolean("pinned"))
        assertEquals("saved", rows.getJSONObject(0).getString("projectId"))
        assertEquals("b", rows.getJSONObject(1).getString("id"))
    }

    private fun session(key: String, project: String, platform: String, time: Long) =
        PocketModels.SessionItem().apply {
            id = key
            projectId = project
            agent = platform
            timestampMs = time
            status = "idle"
        }

    @Test fun offlineRebuildDropsGuessedGroupsAndKeepsRegisteredZeroes() {
        val raw = JSONObject("""{"id":"codex:extract","title":"apk adb inventory","cwd":"/workspace/guess"}""")
        val sessions = org.json.JSONArray().put(raw)
        val old = JSONObject("""{"projects":[{"id":"workspace-general","entries":[{"kind":"session"}]}]}""")
        old.getJSONArray("projects").getJSONObject(0).getJSONArray("entries").getJSONObject(0).put("_session", raw)
        val catalogue = JSONObject("""{"projects":[{"id":"z","sessionCount":0,"milestoneCount":1}],"partial":true,"projectRevision":"r1"}""")
        val rebuilt = projectGroups(sessions, old, catalogue, null)
        assertEquals(listOf("z", ""), rebuilt.map { it.id })
        assertEquals(listOf(0, 1), rebuilt.map { it.sessionCount })
        assertTrue(rebuilt.first().partial)
        assertEquals(listOf(""), projectGroups(sessions, null, null, null).map { it.id })
    }

    @Test fun recentAndAllUseTheSameProjectPlatformIntersection() {
        val rows = listOf(session("z", "a", "codex", 1), session("b", "b", "codex", 4),
            session("y", "a", "antigravity", 3), session("x", "a", "codex", 1), session("u", "", "codex", 5))
        fun members(id: String, platform: String?) = projectMembers(
            TimelineModel.ProjectGroup().apply { this.id = id }, rows, platform
        ) { error("unexpected extra row") }.map { it.id }
        assertEquals(listOf("y", "x", "z"), members("a", "all"))
        assertEquals(listOf("x", "z"), members("a", "codex"))
        assertEquals(listOf("b"), members("b", null))
        assertEquals(listOf("u"), members("", null))
    }

    @Test fun countsIncludeEmptyRegisteredProjectsAndExcludeMilestones() {
        val group = TimelineModel.ProjectGroup().apply {
            id = "empty"; name = "空项目"; sessionCount = 0; milestoneCount = 1
        }
        assertEquals(0, buildProjectOrbs(listOf(group), emptyList()).single().count)
        group.sessionCount = 16
        group.byPlatform = JSONObject("""{"codex":{"sessionCount":12}}""")
        assertEquals(16, group.visibleCount("all", 6))
        assertEquals(12, group.visibleCount("codex", 6))
    }

    @Test fun legacyGeneralAndModernRegisteredGeneralStayDistinct() {
        val group = JSONObject().put("id", "general")
        assertEquals("", TimelineModel.groupId(JSONObject(), group))
        assertEquals("general", TimelineModel.groupId(JSONObject().put("projectRevision", "r"), group))
        assertEquals("", TimelineModel.groupId(JSONObject(), group.put("id", JSONObject.NULL)))
    }

    @Test fun retryKeepsOperationUntilTheUserChoosesADifferentAction() {
        for ((action, target) in listOf("set" to "z", "clear" to null, "auto" to null)) {
            val op = projectOperation(action, target, "")
            assertEquals(op.getString("operationId"), projectOperation(action, target, op.toString()).getString("operationId"))
            assertNotEquals(op.getString("operationId"), projectOperation("set", "a", op.toString()).getString("operationId"))
        }
        assertTrue(revisionsAgree(listOf("", "r1", "r1")))
        assertFalse(revisionsAgree(listOf("r1", "r2")))
    }

    @Test fun receiptsReplaceOldFieldsAndReplayKeepsTheLaterAssignment() {
        fun receipt(id: Any, source: String, revision: String) = JSONObject()
            .put("sessionId", "s").put("projectId", id).put("projectSource", source).put("projectRevision", revision)
        val original = JSONObject("""{"id":"s","project":{"id":"wrong"},"title":"apk adb inventory extract"}""")
        val set = receipt("b", "manual", "r1")
        val bound = classificationReceipt(original, set)
        val cleared = classificationReceipt(bound, receipt(JSONObject.NULL, "manual", "r2"))
        assertEquals(listOf("", UNASSIGNED_NAME), PocketModels.inferProjectMeta(cleared).toList())
        assertEquals("manual", cleared.getString("projectSource"))
        val auto = classificationReceipt(cleared, receipt("a", "worktree_git_root", "r3"))
        assertSame(auto, classificationReceipt(auto, set.put("replayed", true)))
        assertEquals("a", PocketModels.inferProjectMeta(auto).first())
        assertEquals("r3", auto.getString("projectRevision"))
        assertEquals("wrong", original.getJSONObject("project").getString("id"))
    }
}
