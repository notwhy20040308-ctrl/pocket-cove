package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProjectCoordinatorsTest {
    private class Directory : ProjectCoordinatorBacking {
        val slots = mutableMapOf<String, String>()
        override fun get(key: String, fallback: String) = slots[key] ?: fallback
        override fun put(key: String, value: String) { slots[key] = value }
    }

    @Test fun namedHandoffPreservesOtherRolesPrimaryAndIndependentHost() {
        val home = Directory()
        val work = Directory()
        val contacts = LocalCoordinatorRoles(home, "p")
        ProjectCoordinatorStore.save(home, "p", "codex:lead", "Lead")
        val review = contacts.assign(null, "Review", "Check changes", "codex:a", "A").single()
        val pair = contacts.assign(null, "Design", "Layout", "antigravity:b", "B")
        val draft = pair.first().sessionId
        val changed = LocalCoordinatorRoles(home, "P").assign(review.id, "Review", "Verify", "antigravity:c", "C")
        assertEquals(2, changed.size)
        assertEquals("codex:a", draft)
        assertEquals("antigravity:c", changed.first().sessionId)
        assertEquals("Verify", changed.first().duty)
        assertEquals(pair.last(), changed.last())
        assertEquals("codex:lead", ProjectCoordinatorStore.get(home, "p")?.sessionId)
        assertEquals(emptyList<NamedCoordinator>(), LocalCoordinatorRoles(work, "p").read())
        assertEquals(emptyList<NamedCoordinator>(), LocalCoordinatorRoles(home, "other").read())
        assertEquals(listOf(changed.last()), contacts.remove(review.id))
        assertEquals("codex:lead", ProjectCoordinatorStore.get(home, "p")?.sessionId)
    }

    @Test fun duplicateRoleCannotSilentlyReplaceARecipient() {
        val contacts = LocalCoordinatorRoles(Directory(), "p")
        val first = contacts.assign(null, "QA", "Review", "codex:a", "A")
        assertEquals(false, contacts.canAssign(null, "  qa  "))
        assertEquals(true, contacts.canAssign(first.single().id, "qa"))
        assertEquals(true, runCatching { contacts.assign(null, " QA ", "", "codex:b", "") }.isFailure)
        assertEquals(first, contacts.read())
    }

    @Test fun readOnlySessionsCannotReceiveCoordinatorAssignments() {
        val readOnly = PocketModels.SessionItem().apply { id = "codex:read"; writable = false }
        val live = PocketModels.SessionItem().apply { id = "codex:write"; writable = true }
        val candidates = ProjectCoordinatorStore.rankCoordinatorCandidates(listOf(readOnly, live), "p", readOnly.id)
        assertEquals(listOf(live.id), candidates.map { it.session.id })
    }

    @Test fun oneOffHandoffAndUnavailableApmNeverEditTheDefault() {
        assertEquals(false, manageLocalRoles(ProjectCoordinators.Local, pending = true))
        assertEquals(false, manageLocalRoles(ProjectCoordinators.Unavailable, pending = false))
        assertEquals(false, manageLocalRoles(registry(), pending = false))
        assertEquals(false, manageLocalRoles(registry("a"), pending = true))
        assertEquals(true, manageLocalRoles(ProjectCoordinators.Local, pending = false))
    }

    @Test fun bundledLedgerUsesLocalContactsWithoutAnExternalRegistry() {
        assertEquals(ProjectCoordinators.Local, ProjectCoordinators.parse(
            JSONObject("""{"workbench":{"provider":"local-hub"}}""")
        ))
    }

    private val personal = mapOf("p" to ProjectCoordinatorBinding("p", "codex:local", "Personal"))

    private fun apm(vararg rows: String) = ProjectCoordinators.parse(
        JSONObject("""{"workbench":{"provider":"apm"},"coordinators":{"available":true,"items":[${rows.joinToString()}]}}""")
    )

    private fun official(vararg rows: String) = apm(*rows).directoryFor("p")

    private val empty = """{"project":"Real Name","aliases":["P","p"],"sessionId":"codex:lead","roleGatewayId":"pc1","roles":[]}"""

    @Test fun apmUsesRawProjectAndServerRevisionAcrossHandoffs() {
        val directory = requireNotNull(official(empty))
        val create = directory.change(null, "QA", "Verify", "codex:a", "A")
        assertEquals("Real Name", create.getString("project"))
        assertEquals("pc1", create.getString("gatewayId"))
        assertEquals(0L, create.getLong("revision"))
        val role = create.put("revision", 7)
        val updated = directory.updated(JSONObject("""{"ok":true,"roles":[$role]}"""))
        val existing = updated.roles.single()
        assertEquals(true, updated.stillEditing(existing.id, 7L))
        assertEquals(false, updated.stillEditing(existing.id, 6L))
        assertEquals(false, directory.stillEditing(existing.id, 7L))
        val transfer = updated.change(existing, "Review", "Tests", "codex:b", "B")
        assertEquals("assign", transfer.getString("action"))
        assertEquals("codex:b", transfer.getString("sessionId"))
        assertEquals(7L, transfer.getLong("revision"))
        val remove = updated.remove(existing)
        assertEquals("remove", remove.getString("action"))
        assertEquals(create.getString("id"), remove.getString("id"))
        assertEquals(7L, remove.getLong("revision"))
        assertEquals("codex:lead", updated.primary.sessionId)
        assertEquals(true, runCatching {
            directory.updated(JSONObject("""{"ok":true,"roles":[${role.put("gatewayId", "pc2")}]}"""))
        }.isFailure)
    }

    @Test fun unsupportedOrAmbiguousAliasesCannotEditEvenWithTheSameLead() {
        assertNull(official(empty, empty.replace("Real Name", "Other")))
        assertNull(official(empty.replace("roleGatewayId", "legacy")))
        assertNull(official(empty.replace("roles", "legacy")))
        assertNull(official(empty.replace("codex:lead", "")))
        assertNull(official(empty.replace("Real Name", "")))
    }

    @Test fun reloadCannotRedirectAnOpenEditorToANewPcOrProject() {
        val directory = requireNotNull(official(empty))
        assertEquals(directory, directory.refreshed(apm(empty), "p"))
        for (row in listOf(empty.replace("pc1", "pc2"), empty.replace("Real Name", "Other"))) {
            assertEquals(true, runCatching { directory.refreshed(apm(row), "p") }.isFailure)
        }
    }

    private fun recipient(registry: ProjectCoordinators) = ProjectCoordinatorStore.resolveCoordinator(
        projectId = "p",
        bindings = personal,
        sessions = emptyList(),
        fallbackCoordinatorSessionId = "codex:old",
        registry = registry
    )?.sessionId

    private fun registry(vararg sessions: String): ProjectCoordinators {
        val rows = sessions.joinToString(",") {
            """{"project":"project-$it","aliases":["P"],"sessionId":"codex:$it"}"""
        }
        return ProjectCoordinators.parse(
            JSONObject("""{"workbench":{"provider":"apm"},"coordinators":{"available":true,"items":[$rows]}}""")
        )
    }

    @Test
    fun reassignmentOverridesLocalContactAndIssueSnapshotWithoutChangingLocalMode() {
        assertEquals("codex:a", recipient(registry("a")))
        assertEquals("codex:b", recipient(registry("b")))
        val local = ProjectCoordinators.parse(JSONObject("""{"workbench":{"provider":"local-workspace"}}"""))
        assertEquals("codex:local", recipient(local))
    }

    @Test
    fun conflictingMissingOrOfflineRegistriesRequireExplicitSelection() {
        assertNull(recipient(registry("a", "b")))
        assertNull(recipient(registry("b", "a")))
        assertNull(recipient(registry()))
        val offline = ProjectCoordinators.parse(JSONObject("""{"workbench":{"provider":"apm"}}"""))
        assertEquals(ProjectCoordinators.Unavailable, offline)
        assertNull(recipient(offline))
    }
}
