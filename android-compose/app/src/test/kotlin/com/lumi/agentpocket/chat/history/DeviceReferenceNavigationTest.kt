package com.lumi.agentpocket

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceReferenceNavigationTest {
    private val home = "11111111-1111-1111-1111-111111111111"
    private val office = "22222222-2222-2222-2222-222222222222"
    private val id = "codex:Same"
    private val anchor = ReadingAnchor("a", listOf("a"), null, 1, 17, false)

    private fun session(key: String) = PocketModels.SessionItem().apply {
        this.id = key
        capabilities.add("read")
        raw = JSONObject()
    }

    private inner class Pairing {
        var currentHost = home
        var errors = 0
        var remote = session(id)
        var resolve: suspend (DeviceSessionTarget) -> PocketModels.SessionItem? = { remote }
        val active = mutableMapOf(home to session(id))
        val stack = mutableMapOf<String, SessionReferenceNavigation>()

        init {
            for (host in listOf(home, office)) {
                stack[host] = SessionReferenceNavigation(
                    active = { active[host] },
                    account = { if (host == home) 5 else 7 },
                    gateway = { host },
                    resolve = { session(it) },
                    resolveQualified = { resolve(it) },
                    switchTo = { target, generation ->
                        stack[target.gatewayId]?.takeIf { it.matchesAccount(generation) }?.also {
                            currentHost = target.gatewayId
                        }
                    },
                    open = { active[host] = it },
                    unavailable = { errors++ },
                )
            }
        }

        val nav get() = stack.getValue(currentHost)

        fun secondary(primary: String, select: (DeviceSessionTarget) -> Unit) = SecondaryReferencePane(
            hosts = {
                HostIndex("a", listOf(HostEntry("a", "PC", gatewayId = home), HostEntry("b", "PC", gatewayId = office)))
            },
            primaryId = { primary },
            runtime = { stack[it.gatewayId] },
            select = { select(it.target) },
            unavailable = { errors++ },
        )
    }

    @Test
    fun secondaryLinkSwitchesOnlyItsOwnPaneAndRestoresReading() = runBlocking {
        val p = Pairing()
        val source = p.nav
        val destination = p.stack.getValue(office)
        val right = mutableListOf<DeviceSessionTarget>()
        source.secondaryPane = p.secondary("codex:Primary") { right += it }
        source.follow(id, "gateway/$office/$id", anchor)
        assertEquals(home, p.currentHost)
        assertEquals(listOf(DeviceSessionTarget(office, id)), right)
        source.secondaryPane = null
        p.active.remove(home)
        destination.secondaryPane = p.secondary("codex:Primary") { right += it }
        assertTrue(destination.back())
        assertEquals(DeviceSessionTarget(home, id), right.last())
        assertSame(anchor, source.takeReading(id))
        assertEquals(home, p.currentHost)
    }

    @Test
    fun remotePaneCannotReplacePrimaryOrFallbackAfterDetach() = runBlocking {
        val p = Pairing()
        val remote = p.stack.getValue(office)
        p.active[office] = p.remote
        remote.secondaryPane = p.secondary(id) { error("Unexpected pane change") }
        remote.follow(id, "gateway/$home/$id", anchor)
        assertEquals(1, p.errors)
        assertEquals(0, remote.depth)
        p.resolve = {
            remote.secondaryPane = null
            session(it.sessionId)
        }
        remote.follow(id, "gateway/$home/codex:Another", anchor)
        assertEquals(id, p.active.getValue(home).id)
        assertEquals(0, p.nav.depth)
        assertEquals(1, p.errors)
    }

    @Test
    fun sameIdOnDifferentDevicesKeepsNestedOrderAndIndependentReading() = runBlocking {
        val p = Pairing()
        val source = p.active[home]
        val remoteAnchor = anchor.copy()
        p.nav.follow(id, "gateway/$office/$id", anchor)
        assertEquals(office, p.currentHost)
        assertSame(p.remote, p.active[office])
        assertEquals(1, p.nav.depth)
        assertNull(p.nav.takeReading(id))
        p.nav.follow(id, "codex:Child", remoteAnchor)
        assertEquals(2, p.nav.depth)
        assertTrue(p.nav.back())
        assertSame(remoteAnchor, p.nav.takeReading(id))
        assertTrue(p.nav.back())
        assertEquals(home, p.currentHost)
        assertSame(source, p.active[home])
        assertSame(anchor, p.nav.takeReading(id))
        assertNull(p.nav.takeReading(id))
        assertFalse(p.nav.back())
    }

    @Test
    fun removedSourceDoesNotRestoreItsAnchorOrSessionIntoDestination() = runBlocking {
        val p = Pairing()
        p.nav.follow(id, "gateway/$office/$id", anchor)
        p.stack.remove(home)
        assertTrue(p.nav.back())
        assertSame(p.remote, p.active[office])
        assertNull(p.nav.takeReading(id))
        assertEquals(office, p.currentHost)
        assertEquals(1, p.errors)
        assertEquals(0, p.nav.depth)
    }

    @Test
    fun unavailableAndMismatchedTargetsKeepSourceAndNeverFallBackToLocal() = runBlocking {
        val p = Pairing()
        val source = p.active[home]
        val rejected = listOf(
            null,
            session(id.lowercase()),
            session(id).apply { capabilities.clear() },
            session(id).apply { raw.put("archived", true) },
        )
        for (target in rejected) {
            p.resolve = { target }
            p.nav.follow(id, "gateway/$office/$id", anchor)
        }
        p.nav.follow(id, "gateway/invalid/$id", anchor)
        assertEquals(5, p.errors)
        assertEquals(home, p.currentHost)
        assertSame(source, p.active[home])
        assertFalse(p.nav.back())
    }

    @Test
    fun lateReplyAfterOtherNavigationCannotSwitchHostEvenAfterReturningToSameId() = runBlocking {
        val p = Pairing()
        p.resolve = {
            p.nav.follow(id, "codex:Child", null)
            assertTrue(p.nav.back())
            p.remote
        }
        p.nav.follow(id, "gateway/$office/$id", anchor)
        assertEquals(home, p.currentHost)
        assertEquals(0, p.nav.depth)
        assertEquals(0, p.errors)
    }

    @Test
    fun qualifiedSelfLinkDoesNotReportUnavailable() = runBlocking {
        val current = session(id)
        var errors = 0
        val nav = SessionReferenceNavigation(
            active = { current },
            gateway = { home },
            account = { 1 },
            resolve = { null },
            open = { error("Unexpected open") },
            unavailable = { errors++ },
        )
        nav.follow(id, "gateway/$home/$id", anchor)
        assertEquals(0, errors)
        assertEquals(0, nav.depth)
    }
}
