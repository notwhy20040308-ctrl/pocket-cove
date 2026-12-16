package com.lumi.agentpocket

import com.lumi.agentpocket.BacklogModels.BatchTrainItem
import com.lumi.agentpocket.BacklogModels.IdeaItem
import com.lumi.agentpocket.BacklogModels.IssueItem
import com.lumi.agentpocket.BacklogModels.MissionItem
import com.lumi.agentpocket.BacklogModels.ProjectHubState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectHubProjectScopeTest {
    private class FakeBacking : ProjectCoordinatorBacking {
        private val map = LinkedHashMap<String, String>()
        override fun get(key: String, fallback: String): String = map[key] ?: fallback
        override fun put(key: String, value: String) {
            map[key] = value
        }
    }

    private fun registeredCoordinators(): ProjectCoordinators = ProjectCoordinators.parse(
        JSONObject().apply {
            put("workbench", JSONObject().put("provider", "apm"))
            put(
                "coordinators",
                JSONObject().apply {
                    put("available", true)
                    put(
                        "items",
                        JSONArray().apply {
                            put(
                                JSONObject().apply {
                                    put("project", "agent-pocket")
                                    put("sessionId", "antigravity:ap-lead")
                                    put("label", "AgentPocket主统筹")
                                    put("aliases", JSONArray(listOf("AgentPocket", "PROJ-003")))
                                }
                            )
                            put(
                                JSONObject().apply {
                                    put("project", "DreamBubble")
                                    put("sessionId", "antigravity:db-lead")
                                    put("label", "DreamBubble主统筹")
                                    put("aliases", JSONArray(listOf("DreamBubble造景工厂", "db-ue5")))
                                }
                            )
                            put(
                                JSONObject().apply {
                                    put("project", "ContestStudio")
                                    put("sessionId", "antigravity:cs-lead")
                                    put("label", "ContestStudio赛事工坊")
                                    put("aliases", JSONArray())
                                }
                            )
                        }
                    )
                }
            )
        }
    )

    @Test
    fun aliasNormalizationCoversBuiltInAndDynamicCoordinatorAliases() {
        val coordinators = registeredCoordinators()

        assertEquals("agent-pocket", coordinators.canonicalKey("AgentPocket"))
        assertEquals("agent-pocket", coordinators.canonicalKey("PROJ-003"))
        assertEquals("dreambubble", coordinators.canonicalKey("DreamBubble"))
        assertEquals("dreambubble", coordinators.canonicalKey("DreamBubble造景工厂"))
        assertEquals("dreambubble", coordinators.canonicalKey("db-ue5"))
        assertEquals("dreambubble", coordinators.canonicalKey("D:/workspace/dreambubble"))
        assertEquals("DreamBubble", coordinators.canonicalRawName("dreambubble"))
        assertEquals("DreamBubble", coordinators.canonicalRawName("db-ue5"))
        assertEquals("agent-pocket", coordinators.canonicalRawName("PROJ-003"))
    }

    @Test
    fun buildScopeOptionsIncludesZeroIssueRegisteredProjectsWithoutAliasDuplicates() {
        val coordinators = registeredCoordinators()
        val rawHub = ProjectHubState(
            issues = listOf(
                IssueItem(id = "ISS-403", project = "agent-pocket", title = "Gateway stall", status = "open"),
                IssueItem(id = "ISS-426", project = "PROJ-003", title = "Workstation relay", status = "pending_acceptance"),
                IssueItem(id = "ISS-401", project = "AgentPocket", title = "Done item", status = "closed"),
            ),
            ideas = listOf(
                IdeaItem(id = "IDEA-1", project = "DreamBubble造景工厂", title = "Golden dusk mist", status = "inbox"),
            ),
            coordinators = coordinators,
        )
        val projects = listOf(
            TimelineModel.ProjectGroup().apply {
                id = "dreambubble"
                name = "DreamBubble"
            },
            TimelineModel.ProjectGroup().apply {
                id = "cyberlife"
                name = "CyberLife"
            },
        )

        val options = HubProjectScopeStore.buildScopeOptions(rawHub, projects, emptyList())
        val keys = options.map { it.key }
        assertEquals(keys.distinct(), keys)
        assertTrue("dreambubble" in keys)
        assertTrue("conteststudio" in keys)
        assertTrue("cyberlife" in keys)

        val ap = options.first { it.key == "agent-pocket" }
        assertEquals("agent-pocket", ap.submitName)
        assertEquals("AgentPocket", ap.label)
        assertEquals(2, ap.activeIssues)
        assertTrue(ap.hasPendingAcceptance)

        val db = options.first { it.key == "dreambubble" }
        assertEquals("DreamBubble", db.submitName)
        assertEquals("DreamBubble", db.label)
        assertEquals(0, db.activeIssues)
        assertEquals(1, db.activeIdeas)
        assertTrue(db.isRegisteredCoordinator)

        // Active-issue and registered projects surface ahead of empty workspace directories.
        assertEquals("agent-pocket", options.first().key)
        assertTrue(keys.indexOf("dreambubble") < keys.indexOf("cyberlife"))
    }

    @Test
    fun filterHubForScopeIsolatesBacklogByCanonicalProjectAndMergesAliases() {
        val coordinators = registeredCoordinators()
        val rawHub = ProjectHubState(
            issues = listOf(
                IssueItem(id = "ISS-1", project = "PROJ-003", title = "AP issue", status = "open"),
                IssueItem(id = "ISS-2", project = "DreamBubble造景工厂", title = "DB rain lighting", status = "open"),
                IssueItem(id = "ISS-3", project = "db-ue5", title = "DB fog contrast", status = "pending_acceptance"),
            ),
            ideas = listOf(
                IdeaItem(id = "IDEA-1", project = "agent-pocket", title = "AP idea", status = "inbox"),
                IdeaItem(id = "IDEA-2", project = "DreamBubble", title = "DB camera spline", status = "planned"),
            ),
            batches = listOf(
                BatchTrainItem(id = "BATCH-1", project = "AgentPocket", title = "AP batch", status = "developing"),
                BatchTrainItem(id = "BATCH-2", project = "DreamBubble", title = "DB batch", status = "collecting"),
            ),
            missions = listOf(
                MissionItem(missionId = "M-1", title = "AP swarm", project = "agent-pocket"),
                MissionItem(missionId = "M-2", title = "DB swarm", project = "DreamBubble"),
            ),
            coordinators = coordinators,
        )

        val allHub = HubProjectScopeStore.filterHubForScope(rawHub, null)
        assertEquals(3, allHub.issues.size)
        assertEquals(2, allHub.ideas.size)

        val dbHub = HubProjectScopeStore.filterHubForScope(rawHub, "dreambubble")
        assertEquals(listOf("ISS-2", "ISS-3"), dbHub.issues.map { it.id })
        assertEquals(listOf("IDEA-2"), dbHub.ideas.map { it.id })
        assertEquals(listOf("BATCH-2"), dbHub.batches.map { it.id })
        assertEquals(listOf("M-2"), dbHub.missions.map { it.missionId })
        assertEquals(2, dbHub.summary().openIssues)
        assertEquals(1, dbHub.summary().activeIdeas)

        val apHub = HubProjectScopeStore.filterHubForScope(rawHub, "AgentPocket")
        assertEquals(listOf("ISS-1"), apHub.issues.map { it.id })
        assertEquals(1, apHub.summary().openIssues)
    }

    @Test
    fun lastProjectPersistenceRestoresExplicitScopeAllProjectsAndHandlesStaleProjects() {
        val backing = FakeBacking()
        val coordinators = registeredCoordinators()
        val available = setOf("agent-pocket", "dreambubble", "conteststudio")

        // First open with no saved value defaults to All Projects (null).
        assertNull(
            HubProjectScopeStore.resolveInitialScope(
                explicitProject = null,
                rawSavedValue = HubProjectScopeStore.readRawSavedValue(backing),
                availableKeys = available,
                coordinators = coordinators,
            )
        )

        // Saving DreamBubble persists canonical key and restores it on Home reopen.
        HubProjectScopeStore.saveScope(backing, "DreamBubble", coordinators)
        assertEquals("dreambubble", HubProjectScopeStore.readSavedScope(backing, coordinators))
        assertEquals(
            "dreambubble",
            HubProjectScopeStore.resolveInitialScope(
                explicitProject = null,
                rawSavedValue = HubProjectScopeStore.readRawSavedValue(backing),
                availableKeys = available,
                coordinators = coordinators,
            )
        )

        // Explicit entry (e.g., from AgentPocket drawer) overrides saved DreamBubble scope.
        assertEquals(
            "agent-pocket",
            HubProjectScopeStore.resolveInitialScope(
                explicitProject = "PROJ-003",
                rawSavedValue = HubProjectScopeStore.readRawSavedValue(backing),
                availableKeys = available,
                coordinators = coordinators,
            )
        )

        // Selecting All Projects persists sentinel so reopening stays on All Projects.
        HubProjectScopeStore.saveScope(backing, null, coordinators)
        assertEquals(HubProjectScopeStore.ALL_PROJECTS_SENTINEL, HubProjectScopeStore.readRawSavedValue(backing))
        assertNull(HubProjectScopeStore.readSavedScope(backing, coordinators))
        assertNull(
            HubProjectScopeStore.resolveInitialScope(
                explicitProject = null,
                rawSavedValue = HubProjectScopeStore.readRawSavedValue(backing),
                availableKeys = available,
                coordinators = coordinators,
            )
        )

        // Saved stale project is kept during cold-start loading, then falls back safely once synced.
        HubProjectScopeStore.saveScope(backing, "archived-proj", coordinators)
        assertEquals(
            "archived-proj",
            HubProjectScopeStore.resolveInitialScope(
                explicitProject = null,
                rawSavedValue = HubProjectScopeStore.readRawSavedValue(backing),
                availableKeys = available,
                coordinators = coordinators,
                allowUnlisted = true,
            )
        )
        assertNull(
            HubProjectScopeStore.resolveInitialScope(
                explicitProject = null,
                rawSavedValue = HubProjectScopeStore.readRawSavedValue(backing),
                availableKeys = available,
                coordinators = coordinators,
                allowUnlisted = false,
            )
        )
    }

    @Test
    fun composerChoicesAndIssueKeysPreventAliasAndCrossProjectCollisions() {
        val coordinators = registeredCoordinators()
        val rawHub = ProjectHubState(coordinators = coordinators)
        val options = HubProjectScopeStore.buildScopeOptions(rawHub, emptyList(), emptyList())
        val composerChoices = HubProjectScopeStore.toComposerProjectChoices(options)

        assertEquals(
            "DreamBubble",
            HubProjectScopeStore.resolveSubmitProjectName("dreambubble", options, coordinators)
        )
        val resolved = resolveHubProjectChoices(composerChoices, "DreamBubble造景工厂")
        assertEquals(composerChoices.size, resolved.size)
        assertFalse(resolved.any { it.first == "DreamBubble造景工厂" })

        val apIssue = IssueItem(id = "ISS-001", project = "agent-pocket", title = "AP bug")
        val dbIssue = IssueItem(id = "ISS-001", project = "DreamBubble", title = "DB lighting bug")
        assertNotEquals(apIssue.hubKey, dbIssue.hubKey)

        val visitStore = ProjectHubKeepAliveSessionStore()
        visitStore.record(
            "visit-1",
            HubVisitSnapshot(
                navStack = HubBackStack.initial(HubPage.Issues.tabIndex),
                selectedProject = "dreambubble",
            )
        )
        assertEquals("dreambubble", visitStore.resolveOnOpen("visit-1", 0).selectedProject)
    }
}
