package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HostRuntimePoolTest {

    @Test
    fun warmCacheHitsExistingHostWithoutRecreatingAndProtectsActiveHostOnEviction() {
        val cache = HostRuntimeCache<StringBuilder>(maxWarmHosts = 2)
        val created = mutableListOf<String>()
        val evicted = mutableListOf<String>()

        val (home1, createdHome) = cache.getOrCreate(
            hostId = "home",
            protectedHostId = "home",
            factory = { id -> created.add(id); StringBuilder("rt-$id") },
            onEvict = { id, _ -> evicted.add(id) }
        )
        assertTrue(createdHome)

        val (office1, createdOffice) = cache.getOrCreate(
            hostId = "office",
            protectedHostId = "office",
            factory = { id -> created.add(id); StringBuilder("rt-$id") },
            onEvict = { id, _ -> evicted.add(id) }
        )
        assertTrue(createdOffice)

        // Switching back to home must hit warm RAM instance without recreating
        val (home2, createdHomeAgain) = cache.getOrCreate(
            hostId = "home",
            protectedHostId = "home",
            factory = { id -> created.add(id); StringBuilder("rt-$id") },
            onEvict = { id, _ -> evicted.add(id) }
        )
        assertFalse(createdHomeAgain)
        assertSame(home1, home2)
        assertEquals(listOf("home", "office"), created)

        // Adding a 3rd host while "home" is MRU/protected must evict LRU "office", keeping "home" warm
        val (lab1, createdLab) = cache.getOrCreate(
            hostId = "lab",
            protectedHostId = "home",
            factory = { id -> created.add(id); StringBuilder("rt-$id") },
            onEvict = { id, _ -> evicted.add(id) }
        )
        assertTrue(createdLab)
        assertNotNull(lab1)
        assertEquals(listOf("office"), evicted)
        assertNull(cache.peek("office"))
        assertSame(home1, cache.peek("home"))
        assertSame(lab1, cache.peek("lab"))
        assertEquals(2, cache.size())
    }

    @Test
    fun evictAndClearInvokeCleanupExactlyOncePerRuntime() {
        val cache = HostRuntimeCache<String>(maxWarmHosts = 4)
        cache.getOrCreate("h1", factory = { "rt-1" })
        cache.getOrCreate("h2", factory = { "rt-2" })
        cache.getOrCreate("h3", factory = { "rt-3" })

        val closed = mutableListOf<String>()
        assertTrue(cache.evict("h2") { closed.add(it) })
        assertFalse(cache.evict("h2") { closed.add(it) })
        assertEquals(listOf("rt-2"), closed)

        cache.clear { _, rt -> closed.add(rt) }
        assertEquals(listOf("rt-2", "rt-1", "rt-3"), closed)
        assertEquals(0, cache.size())
    }

    @Test
    fun foregroundWatchSchedulerSelectsOnlyDueWatchedSecondaryHosts() {
        val index = HostIndex(
            active = "home",
            hosts = listOf(
                HostEntry(hostId = "home", alias = "Home", slotNumber = 1, liveWatch = true),
                HostEntry(hostId = "office", alias = "Office", slotNumber = 2, liveWatch = true),
                HostEntry(hostId = "spare", alias = "Spare", slotNumber = 3, liveWatch = false),
                HostEntry(hostId = "lab", alias = "Lab", slotNumber = 4, liveWatch = true),
            )
        )
        val now = 1_000_000L
        val lastPolls = mapOf(
            "office" to (now - 65_000L), // due (>= 60s)
            "lab" to (now - 15_000L),    // fresh (< 60s)
        )
        val due = ForegroundWatchScheduler.hostsDueForPrewarm(
            index = index,
            activeHostId = "home",
            lastPollMs = lastPolls,
            nowMs = now,
            intervalMs = 60_000L,
        )
        assertEquals(listOf("office"), due.map { it.hostId })

        // Never-polled watched secondary host is immediately due
        val initialDue = ForegroundWatchScheduler.hostsDueForPrewarm(
            index = index,
            activeHostId = "home",
            lastPollMs = emptyMap(),
            nowMs = now,
            intervalMs = 60_000L,
        )
        assertEquals(listOf("office", "lab"), initialDue.map { it.hostId })
    }
}
